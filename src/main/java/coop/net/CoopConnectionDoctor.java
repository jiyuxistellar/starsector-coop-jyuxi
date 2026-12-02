package coop.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;

/**
 * Formats the "why can't we connect" log block for both ends of a coop session.
 *
 * <p>The whole point is that one glance at either side's log answers the question. The host block
 * names the addresses the machine actually has, what the port mapper managed, whether the ISP is
 * doing carrier-grade NAT, the reachability tier that leaves them on, and the single next thing to
 * do. The guest block says whether TCP came up, whether UDP got through, and what the round trip is.
 *
 * <p>No engine dependency and no state: this class only reads {@link NetworkInterface} and formats
 * strings, so it is callable from anywhere and testable without a game or a socket.
 *
 * <p><strong>What it cannot tell you.</strong> A VPN pseudo-LAN (Tailscale, ZeroTier, Radmin) looks
 * exactly like an ordinary private LAN address from inside the process — there is no reliable way to
 * distinguish a Tailscale 100.x address from a CGNAT one, and no way to know the peer is on the same
 * overlay. So when mapping is off or failed and all we have is a private address, the tier is
 * reported as "0/unknown" rather than guessed: a working VPN session and a broken direct one produce
 * the same evidence.
 */
public final class CoopConnectionDoctor {
    private static final String HEADER = "联机连接诊断：";
    private static final String INDENT = "  ";

    private CoopConnectionDoctor() {
    }

    /** What the machine's interfaces say about it. Split out so the formatting is unit-testable. */
    public record LocalAddresses(List<String> ipv4, List<String> globalIpv6) {
        public LocalAddresses {
            ipv4 = List.copyOf(Objects.requireNonNull(ipv4, "ipv4"));
            globalIpv6 = List.copyOf(Objects.requireNonNull(globalIpv6, "globalIpv6"));
        }

        public boolean hasGlobalIpv6() {
            return !globalIpv6.isEmpty();
        }

        /** True when one of the bound IPv4 addresses is itself Internet-routable (no NAT in front). */
        public boolean hasPublicIpv4() {
            return ipv4.stream().anyMatch(address -> !CoopPortMapper.isUnroutableExternalAddress(address));
        }
    }

    /** Host-side block, enumerating this machine's addresses. */
    public static String hostReport(int port, CoopPortMapper.Result result,
                                    boolean passwordRequired, int peerCapacity) {
        return hostReport(port, result, enumerateLocalAddresses(), passwordRequired, peerCapacity);
    }

    static String hostReport(int port, CoopPortMapper.Result result, LocalAddresses addresses) {
        return hostReport(port, result, addresses, false, 1);
    }

    static String hostReport(int port, CoopPortMapper.Result result, LocalAddresses addresses,
                             boolean passwordRequired, int peerCapacity) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(addresses, "addresses");

        boolean mapped = result.mapped();
        int tier = reachedTier(result, addresses);

        StringBuilder report = new StringBuilder(HEADER);
        line(report, "角色", "房主，正在监听端口 " + port + "（TCP + UDP）");
        // Phase 20.4/20.5. Two facts a host on an Internet-open port needs at a glance, and the two
        // most common "why won't my partner connect" answers: the gate is on and they do not know
        // the password, or the slot is already taken.
        line(report, "大厅密码", passwordRequired
                ? "需要密码（加入者启动时须使用 -Dcoop.password=房主提供的相同密码）"
                : "未设置密码，任何能连接此端口的人都可能加入");
        line(report, "访客名额", peerCapacity + (peerCapacity == 1
                ? " 名加入者（v1；额外连接将被拒绝）"
                : " 名加入者"));
        line(report, "本地 IPv4", addresses.ipv4().isEmpty() ? "无" : String.join(", ", addresses.ipv4()));
        line(report, "公网 IPv6", addresses.hasGlobalIpv6()
                ? String.join(", ", addresses.globalIpv6())
                : "无（未检测到 IPv6，或只有链路本地/私有地址）");
        line(report, "端口映射", describeMapping(result));
        line(report, "运营商级 NAT", describeCgnat(result));
        line(report, "可用连接级别", describeTier(tier, result));
        line(report, "提供给加入者的地址", mapped && !result.cgnat() && !result.externalEndpoint().isEmpty()
                ? result.externalEndpoint()
                : shareFallback(addresses, port));
        line(report, "建议下一步", nextStep(tier, result, addresses, port));
        return report.toString();
    }

    /**
     * Guest-side block, written once the connection attempt has settled. Address-and-verdict shape
     * only; use {@link #guestReport(String, int, boolean, boolean, CoopLinkQuality.Snapshot,
     * CoopDatagramStats)} when the link measurements and transport counters are available, which on
     * the pump's path they always are.
     */
    public static String guestReport(String host, int port, boolean tcpUp, boolean udpPathUp, long rttMillis) {
        return guestReport(host, port, tcpUp, udpPathUp, rttMillis < 0 ? null : (int) rttMillis,
                null, 0, null);
    }

    /**
     * Guest-side block with everything the pump knows: the link snapshot (RTT, p95, loss, silence) and
     * the transport's own counters (validated send target, path validations, probes, drops,
     * keepalives, ICMP transients).
     *
     * <p>Those counters are the half that answers "why". "UDP blocked" plus "0 probes echoed, 12
     * datagrams dropped for token mismatch" is a diagnosis; "UDP blocked" on its own is a symptom. The
     * validated send target in particular is the one line that distinguishes a path that never
     * validated from one that validated and then went quiet.
     */
    public static String guestReport(String host, int port, boolean tcpUp, boolean udpPathUp,
                                     CoopLinkQuality.Snapshot link, CoopDatagramStats stats) {
        return guestReport(host, port, tcpUp, udpPathUp,
                link == null ? null : link.rttMillis(),
                link == null ? null : link.p95RttMillis(),
                link == null ? 0 : link.lossPercent(),
                stats);
    }

    private static String guestReport(String host, int port, boolean tcpUp, boolean udpPathUp,
                                      Integer rttMillis, Integer p95Millis, int lossPercent,
                                      CoopDatagramStats stats) {
        Objects.requireNonNull(host, "host");

        StringBuilder report = new StringBuilder(HEADER);
        line(report, "角色", "加入者，正在连接 " + host + ":" + port);
        line(report, "TCP", tcpUp ? "已连接" : "未连接 - 无法连接到房主");
        line(report, "UDP 路径", !tcpUp
                ? "未知（TCP 尚未连接）"
                : udpPathUp
                        ? "已连通 - 舰队状态通过 UDP 同步"
                        : "受阻 - 舰队状态改为通过 TCP 同步，舰队移动可能不够平滑");
        line(report, "往返延迟", rttMillis == null ? "尚未测量" : rttMillis + " 毫秒"
                + (p95Millis == null ? "" : "，P95 " + p95Millis + " 毫秒")
                + "，丢包 " + lossPercent + "%");
        if (stats != null) {
            line(report, "UDP 发送目标", (stats.validatedRemote().isEmpty() ? "无" : stats.validatedRemote())
                    + "（路径验证 " + stats.pathValidations()
                    + "，探测已发送 " + stats.probesSent()
                    + "，探测回包 " + stats.probeEchoesReceived() + "）");
            line(report, "已丢弃的入站包", "令牌不匹配 " + stats.droppedTokenMismatch()
                    + "，来源不符 " + stats.droppedForeignSource()
                    + "，格式错误 " + stats.droppedMalformed()
                    + "，缺少令牌 " + stats.droppedNoToken());
            line(report, "保活数据包", "已发送 " + stats.keepalivesSent()
                    + "，已接收 " + stats.keepalivesReceived()
                    + "；ICMP 短暂错误 " + stats.icmpTransients());
            // Phase 20.4. On the guest these are almost always zero; a non-zero invalid-frame count
            // is the one line that separates "the host is not answering" from "something on this
            // port is answering and it is not a coop host".
            line(report, "异常流量计数", "连接尝试 " + stats.connectionAttempts()
                    + "，已限流 " + stats.connectionsThrottled()
                    + "，无效帧 " + stats.invalidFrames()
                    + "，垃圾连接已丢弃 " + stats.connectionsDroppedForGarbage());
        }
        line(report, "建议下一步", guestNextStep(host, port, tcpUp, udpPathUp));
        return report.toString();
    }

    /**
     * Tier the host ended up on. See {@code docs/player/CONNECT.md} for what each one means; 0 is the
     * honest "we cannot tell from here" answer, which includes a working VPN.
     */
    static int reachedTier(CoopPortMapper.Result result, LocalAddresses addresses) {
        if (result.mapped()) {
            return 3;
        }
        if (addresses.hasPublicIpv4()) {
            return 2;
        }
        if (addresses.hasGlobalIpv6()) {
            return 1;
        }
        return 0;
    }

    private static String describeMapping(CoopPortMapper.Result result) {
        if (result.mapped()) {
            String gateway = result.gatewayAddress().isEmpty() ? "" : "，网关 " + result.gatewayAddress();
            String name = result.gatewayName().isEmpty() ? "" : " \"" + result.gatewayName() + "\"";
            return "已通过 " + CoopPortMapper.describeTier(result.tier()) + " 建立映射" + gateway + name
                    + (result.externalEndpoint().isEmpty()
                    ? " - 尚未获知公网地址"
                    : " - 公网端点 " + result.externalEndpoint());
        }
        if (!result.finished()) {
            return "正在与路由器协商端口映射";
        }
        return "未映射（" + displayMappingFailure(result.failureText()) + "）";
    }

    private static String describeCgnat(CoopPortMapper.Result result) {
        if (result.cgnat()) {
            return "是 - 路由器报告的“公网”地址 " + result.externalAddress()
                    + " 实际是私有地址。运营商还进行了一层 NAT；仅靠 IPv4，任何端口转发都无法让外部访问。";
        }
        if (result.externalAddress().isEmpty()) {
            return "未知（未能检测到公网地址）";
        }
        return "否 - " + result.externalAddress() + " 是公网地址";
    }

    private static String describeTier(int tier, CoopPortMapper.Result result) {
        return switch (tier) {
            case 3 -> "3 - 自动端口映射（" + CoopPortMapper.describeTier(result.tier()) + "）"
                    + (result.cgnat() ? "，但运营商级 NAT 会导致映射端口无法从外部访问" : "");
            case 2 -> "2 - 本机拥有公网 IPv4 地址；请在路由器上转发端口，或开放防火墙规则";
            case 1 -> "1 - 当前可通过 IPv6 直连";
            default -> "0 / 未知 - 只有私有地址且未建立端口映射。"
                    + " VPN 虚拟局域网（第 0 级）从这里看起来相同；如果使用 Tailscale/ZeroTier，这是正常情况。";
        };
    }

    private static String shareFallback(LocalAddresses addresses, int port) {
        if (addresses.hasGlobalIpv6()) {
            return addresses.globalIpv6().get(0) + "，端口 " + port + "（IPv6；加入者应将 coop.connectHost"
                    + " 设置为不带方括号的地址）";
        }
        if (addresses.hasPublicIpv4()) {
            return publicIpv4(addresses) + ":" + port;
        }
        return "暂时没有可共享的地址，请查看 docs/player/CONNECT.md";
    }

    private static String nextStep(int tier, CoopPortMapper.Result result, LocalAddresses addresses, int port) {
        if (tier == 3 && !result.cgnat()) {
            return "无需其他操作：将 " + result.externalEndpoint() + " 提供给加入者，然后开始会话。";
        }
        if (result.cgnat()) {
            return addresses.hasGlobalIpv6()
                    ? "由于运营商级 NAT，IPv4 无法直接连接。请开放防火墙中的 TCP + UDP " + port
                    + " 端口，并将 IPv6 地址 " + addresses.globalIpv6().get(0) + " 提供给加入者。"
                    : "由于运营商级 NAT，IPv4 无法直接连接，而且本机没有可用 IPv6。"
                    + " 请使用 VPN 虚拟局域网（例如 Tailscale），参阅 docs/player/CONNECT.md 的第 0 级说明。";
        }
        if (tier == 2) {
            return "在路由器上将 TCP + UDP " + port + " 转发到 " + publicIpv4(addresses)
                    + "；如果网络中没有 NAT，则允许此端口通过本机防火墙。";
        }
        if (tier == 1) {
            return "请允许 IPv6 的 TCP + UDP " + port + " 端口通过防火墙，并将 "
                    + addresses.globalIpv6().get(0) + " 提供给加入者。";
        }
        return "自动端口映射未成功。请在路由器上手动转发 TCP + UDP " + port
                + " 端口（参阅 docs/player/CONNECT.md 的第 2 级说明），或使用 VPN 虚拟局域网（第 0 级）。";
    }

    private static String guestNextStep(String host, int port, boolean tcpUp, boolean udpPathUp) {
        if (!tcpUp) {
            return "无法连接到房主端口。请确认房主提供的地址与此处一致（"
                    + host + ":" + port + "），并确认房主的连接级别不是 0；参阅 docs/player/CONNECT.md。";
        }
        if (!udpPathUp) {
            return "两台电脑之间的某处网络正在丢弃 UDP 数据包。当前会话会回退到 TCP；"
                    + "如果舰队镜像移动不流畅，请双方尝试使用 VPN 虚拟局域网（第 0 级）。";
        }
        return "无需其他操作：连接状态正常。";
    }

    private static String displayMappingFailure(String failureText) {
        if (failureText == null || failureText.isBlank()) return "尚未尝试";
        if (failureText.equals("automatic port mapping disabled (coop.portMapping=off)")) {
            return "已在设置中关闭自动端口映射";
        }
        if (failureText.startsWith("no UPnP gateway answered")) {
            return "UPnP 网关没有响应";
        }
        if (failureText.startsWith("NAT-PMP gateway ") && failureText.endsWith(" did not answer")) {
            return "NAT-PMP 网关没有响应";
        }
        if (failureText.equals("not attempted")) return "尚未尝试";
        if (failureText.startsWith("UPnP descriptor fetch failed:")) {
            return "获取 UPnP 路由器描述失败：" + failureText.substring(failureText.indexOf(':') + 1).trim();
        }
        if (failureText.startsWith("NAT-PMP mapping request timed out")) return "NAT-PMP 映射请求超时";
        return failureText;
    }

    private static String publicIpv4(LocalAddresses addresses) {
        for (String address : addresses.ipv4()) {
            if (!CoopPortMapper.isUnroutableExternalAddress(address)) {
                return address;
            }
        }
        return "";
    }

    private static void line(StringBuilder report, String label, String value) {
        report.append('\n').append(INDENT).append(pad(label)).append(' ').append(value);
    }

    private static String pad(String label) {
        StringBuilder padded = new StringBuilder(label);
        int width = label.codePoints().map(codePoint -> isWide(codePoint) ? 2 : 1).sum();
        while (width < 18) {
            padded.append(' ');
            width++;
        }
        return padded.toString();
    }

    private static boolean isWide(int codePoint) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(codePoint);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS;
    }

    /**
     * Reads the machine's own addresses. Excludes loopback, link-local and IPv6 unique-local
     * ({@code fc00::/7}) — none of those are anything a guest on another network could dial.
     */
    public static LocalAddresses enumerateLocalAddresses() {
        List<String> ipv4 = new ArrayList<>();
        List<String> ipv6 = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nic = interfaces.nextElement();
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = nic.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address.isLoopbackAddress() || address.isLinkLocalAddress()) {
                        continue;
                    }
                    if (address instanceof Inet4Address) {
                        ipv4.add(address.getHostAddress());
                    } else if (address instanceof Inet6Address ipv6Address && isGlobalIpv6(ipv6Address)) {
                        ipv6.add(stripScope(ipv6Address.getHostAddress()));
                    }
                }
            }
        } catch (Exception ignored) {
            // A machine we cannot enumerate reports as "none", which the tier logic already handles.
        }
        return new LocalAddresses(ipv4, ipv6);
    }

    static boolean isGlobalIpv6(Inet6Address address) {
        if (address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        // fc00::/7 unique-local: routable inside one site, never across the Internet.
        int firstByte = address.getAddress()[0] & 0xFF;
        return (firstByte & 0xFE) != 0xFC;
    }

    static String stripScope(String hostAddress) {
        int percent = hostAddress.indexOf('%');
        return percent < 0 ? hostAddress : hostAddress.substring(0, percent);
    }
}
