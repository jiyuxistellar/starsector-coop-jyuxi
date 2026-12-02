package coop.net;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopConnectionDoctorTest {
    private static final CoopConnectionDoctor.LocalAddresses PRIVATE_ONLY =
            new CoopConnectionDoctor.LocalAddresses(List.of("192.168.1.5"), List.of());
    private static final CoopConnectionDoctor.LocalAddresses WITH_GLOBAL_IPV6 =
            new CoopConnectionDoctor.LocalAddresses(List.of("192.168.1.5"), List.of("2001:db8::5"));
    private static final CoopConnectionDoctor.LocalAddresses PUBLIC_IPV4 =
            new CoopConnectionDoctor.LocalAddresses(List.of("203.0.113.9"), List.of());

    private static CoopPortMapper.Result mapped(String externalAddress) {
        return new CoopPortMapper.Result(CoopPortMapper.Tier.UPNP, "192.168.1.1", "Test Router (TR-9000)",
                externalAddress, 27015, CoopPortMapper.isUnroutableExternalAddress(externalAddress), "", true);
    }

    private static CoopPortMapper.Result failed(String failureText) {
        return new CoopPortMapper.Result(CoopPortMapper.Tier.NONE, "", "", "", 0, false, failureText, true);
    }

    @Test
    void everyReportStartsWithTheSameSearchableHeaderLine() {
        assertTrue(CoopConnectionDoctor.hostReport(27015, mapped("203.0.113.7"), PRIVATE_ONLY)
                .startsWith("联机连接诊断：\n"));
        assertTrue(CoopConnectionDoctor.guestReport("203.0.113.7", 27015, true, true, 42)
                .startsWith("联机连接诊断：\n"));
    }

    @Test
    void successfulMappingReportsTierThreeAndAShareableEndpoint() {
        String report = CoopConnectionDoctor.hostReport(27015, mapped("203.0.113.7"), PRIVATE_ONLY);

        assertEquals(3, CoopConnectionDoctor.reachedTier(mapped("203.0.113.7"), PRIVATE_ONLY));
        assertTrue(report.contains("3 - 自动端口映射（UPnP IGD）"), report);
        assertTrue(report.contains("203.0.113.7:27015"), report);
        assertTrue(report.contains("Test Router (TR-9000)"), report);
        assertTrue(report.contains("无需其他操作：将 203.0.113.7:27015 提供给加入者"), report);
        assertTrue(report.contains("否 - 203.0.113.7 是公网地址"), report);
    }

    @Test
    void carrierGradeNatIsNamedAndSendsTheHostToIpv6WhenThereIsIpv6() {
        String report = CoopConnectionDoctor.hostReport(27015, mapped("100.71.4.9"), WITH_GLOBAL_IPV6);

        assertTrue(report.contains("是 - 路由器报告的“公网”地址"), report);
        assertTrue(report.contains("还进行了一层 NAT"), report);
        assertTrue(report.contains("运营商级 NAT 会导致映射端口无法从外部访问"), report);
        assertTrue(report.contains("IPv6 地址"), report);
        assertTrue(report.contains("2001:db8::5"), report);
        assertTrue(report.contains("提供给加入者的地址 2001:db8::5"), report);
    }

    @Test
    void carrierGradeNatWithoutIpv6SendsTheHostToAVpn() {
        String report = CoopConnectionDoctor.hostReport(27015, mapped("100.71.4.9"), PRIVATE_ONLY);

        assertTrue(report.contains("Tailscale"), report);
        assertTrue(report.contains("docs/player/CONNECT.md"), report);
    }

    @Test
    void aPublicIpv4WithoutMappingIsTierTwo() {
        CoopPortMapper.Result result = failed("no UPnP gateway answered");

        assertEquals(2, CoopConnectionDoctor.reachedTier(result, PUBLIC_IPV4));
        String report = CoopConnectionDoctor.hostReport(27015, result, PUBLIC_IPV4);
        assertTrue(report.contains("2 - 本机拥有公网 IPv4 地址"), report);
        assertTrue(report.contains("在路由器上将 TCP + UDP 27015 转发到 203.0.113.9"), report);
        assertTrue(report.contains("203.0.113.9:27015"), report);
    }

    @Test
    void aGlobalIpv6WithoutMappingOrPublicIpv4IsTierOne() {
        CoopPortMapper.Result result = failed("no UPnP gateway answered");

        assertEquals(1, CoopConnectionDoctor.reachedTier(result, WITH_GLOBAL_IPV6));
        String report = CoopConnectionDoctor.hostReport(27015, result, WITH_GLOBAL_IPV6);
        assertTrue(report.contains("1 - 当前可通过 IPv6 直连"), report);
        assertTrue(report.contains("不带方括号的地址"), report);
        assertTrue(report.contains("请允许 IPv6 的 TCP + UDP 27015 端口通过防火墙"), report);
    }

    @Test
    void privateAddressesWithNoMappingReportTierZeroUnknownAndMentionTheVpnBlindSpot() {
        CoopPortMapper.Result result = failed("automatic port mapping disabled (coop.portMapping=off)");

        assertEquals(0, CoopConnectionDoctor.reachedTier(result, PRIVATE_ONLY));
        String report = CoopConnectionDoctor.hostReport(27015, result, PRIVATE_ONLY);
        assertTrue(report.contains("0 / 未知 - 只有私有地址"), report);
        assertTrue(report.contains("Tailscale/ZeroTier，这是正常情况"), report);
        assertTrue(report.contains("已在设置中关闭自动端口映射"), report);
        assertTrue(report.contains("暂时没有可共享的地址"), report);
    }

    @Test
    void anUnfinishedMapperReadsAsStillNegotiating() {
        CoopPortMapper.Result pending =
                new CoopPortMapper.Result(CoopPortMapper.Tier.NONE, "", "", "", 0, false, "", false);

        assertTrue(CoopConnectionDoctor.hostReport(27015, pending, PRIVATE_ONLY)
                .contains("正在与路由器协商端口映射"));
    }

    @Test
    void guestReportNamesTheHealthyCase() {
        String report = CoopConnectionDoctor.guestReport("203.0.113.7", 27015, true, true, 48);

        assertTrue(report.contains("正在连接 203.0.113.7:27015"), report);
        assertTrue(report.contains("已连接"), report);
        assertTrue(report.contains("已连通 - 舰队状态通过 UDP 同步"), report);
        assertTrue(report.contains("48 毫秒"), report);
        assertTrue(report.contains("无需其他操作：连接状态正常。"), report);
    }

    @Test
    void guestReportNamesABlockedUdpPathAsTheTcpFallbackCase() {
        String report = CoopConnectionDoctor.guestReport("203.0.113.7", 27015, true, false, 120);

        assertTrue(report.contains("受阻 - 舰队状态改为通过 TCP 同步"), report);
        assertTrue(report.contains("正在丢弃 UDP 数据包"), report);
    }

    @Test
    void guestReportWithoutTcpDoesNotClaimToKnowAnythingAboutUdp() {
        String report = CoopConnectionDoctor.guestReport("203.0.113.7", 27015, false, false, -1);

        assertTrue(report.contains("未连接 - 无法连接到房主"), report);
        assertTrue(report.contains("未知（TCP 尚未连接）"), report);
        assertTrue(report.contains("尚未测量"), report);
        assertTrue(report.contains("无法连接到房主端口"), report);
    }

    // ---- guest block with the transport counters (moved from CoopLinkQualityTest, Phase 20.3) -----

    @Test
    void theGuestBlockNamesTheBlockedPathItsCauseAndTheDropCounters() {
        CoopLinkQuality link = new CoopLinkQuality();
        link.reset(0L);
        link.notePingSent(1L, 0L);
        link.notePongReceived(1L, 80L);
        CoopDatagramStats stats = new CoopDatagramStats(0L, 2L, 3L, 0L, 4L, 0L, 0L, 5L, 0L, 1L, 0L,
                0L, 0L, 0L, 0L, 0L, 0L, "");

        String report = CoopConnectionDoctor.guestReport("203.0.113.7", 27015, true, false,
                link.snapshot(15_000L), stats);

        assertTrue(report.startsWith("联机连接诊断：\n"), report);
        assertTrue(report.contains("受阻 - 舰队状态改为通过 TCP 同步"), report);
        assertTrue(report.contains("80 毫秒，P95 80 毫秒，丢包 0%"), report);
        assertTrue(report.contains("令牌不匹配 2"), report);
        assertTrue(report.contains("来源不符 3"), report);
        assertTrue(report.contains("UDP 发送目标"), report);
        assertTrue(report.contains("已发送 5，已接收 0"), report);
        assertTrue(report.contains("正在丢弃 UDP 数据包"), report);
    }

    @Test
    void theGuestBlockReportsAWorkingPathWithItsValidatedTarget() {
        CoopLinkQuality link = new CoopLinkQuality();
        link.reset(0L);
        link.noteUdpInbound(1_000L);
        CoopDatagramStats stats = new CoopDatagramStats(0L, 0L, 0L, 0L, 1L, 1L, 1L, 2L, 2L, 0L, 0L,
                0L, 0L, 0L, 0L, 0L, 1_000L, "/203.0.113.9:7890");

        String report = CoopConnectionDoctor.guestReport("203.0.113.7", 27015, true, true,
                link.snapshot(2_000L), stats);

        assertTrue(report.contains("已连通 - 舰队状态通过 UDP 同步"), report);
        assertTrue(report.contains("/203.0.113.9:7890"), report);
        assertTrue(report.contains("路径验证 1"), report);
        assertTrue(report.contains("无需其他操作：连接状态正常。"), report);
        assertTrue(report.contains("无需其他操作：连接状态正常。"), report);
    }

    @Test
    void theGuestBlockWithNoStatsOmitsTheCounterLinesEntirely() {
        String report = CoopConnectionDoctor.guestReport("203.0.113.7", 27015, true, true, null, null);

        assertTrue(report.contains("尚未测量"), report);
        assertFalse(report.contains("UDP 发送目标"), report);
        assertFalse(report.contains("已丢弃的入站包"), report);
    }

    @Test
    void enumeratingThisMachineNeverThrowsAndNeverReportsLoopback() {
        CoopConnectionDoctor.LocalAddresses addresses = CoopConnectionDoctor.enumerateLocalAddresses();

        assertFalse(addresses.ipv4().contains("127.0.0.1"));
        assertFalse(addresses.globalIpv6().contains("::1"));
        for (String address : addresses.globalIpv6()) {
            assertFalse(address.contains("%"), "scope id must be stripped: " + address);
        }
    }

    @Test
    void publicIpv4DetectionUsesTheSameTableAsTheCgnatVerdict() {
        assertTrue(PUBLIC_IPV4.hasPublicIpv4());
        assertFalse(PRIVATE_ONLY.hasPublicIpv4());
        assertTrue(WITH_GLOBAL_IPV6.hasGlobalIpv6());
        assertFalse(PRIVATE_ONLY.hasGlobalIpv6());
    }
}
