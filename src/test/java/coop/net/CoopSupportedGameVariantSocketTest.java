package coop.net;

import com.fs.starfarer.api.Global;
import coop.build.CoopBuildInfo;
import coop.build.CoopForksBuildInfo;
import coop.handshake.CoopChecksum;
import coop.handshake.CoopGameVersionCheck;
import coop.handshake.CoopHandshakeDiff;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSectorFingerprint;
import coop.seed.CoopSeedSync;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.time.CoopTimeLock;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Real loopback TCP plus the final production service/pump, with synthetic engine API state.
 *
 * The four profiles vary absolute install prefixes, path separators, mod enumeration and logical
 * sector enumeration. They do not execute four native operating systems or game engines. Exact
 * supported engine-JAR fingerprints and Java/native boot checks are independent local tests.
 * No engine hash, OS exception, protocol bypass, seed override or gameplay change is introduced.
 *
 * Intended location after the preceding stage passes: src/test/java/coop/net/. Compile using final
 * JARs plus the existing compiled coop.testing test helpers and original game API dependencies.
 * Invoke main explicitly; output property: -Dcoop.cross269.output=reports/CROSS269/matrix.json.
 */
public final class CoopSupportedGameVariantSocketTest {
    private static final String GAME = "0.98a-RC8";
    private static final String SEED = "cross269-shared-sector";
    private static final String PASSWORD = "cross269-fixture-room-password";
    private static final String FIXTURE_MOD = "cross269-fixture";
    private static final String FORKS = CoopForksBuildInfo.version() + "/" + CoopForksBuildInfo.gitCommit();
    private static int assertions;
    private static String coopInfoChecksum;
    private static String coopJarChecksum;

    private enum Profile {
        WINDOWS_STOCK("Windows stock", "C:\\Games\\Starsector host\\starsector-core\\..", true),
        WINDOWS_CN_LATEST("Windows CN / latest optimized upload", "D:\\远行星号 优化版\\starsector-core\\..", true),
        LINUX("Linux", "/home/player/游戏/starsector", false),
        MACOS("macOS", "/Applications/Starsector.app", false);
        final String label, root;
        final boolean windows;
        Profile(String label, String root, boolean windows) {
            this.label = label; this.root = root; this.windows = windows;
        }
        String modPath(String id) { return root + (windows ? "\\mods\\" : "/mods/") + id; }
        String jarPath(String jar) { return windows ? "jars\\" + jar : "jars/" + jar; }
    }

    private enum Refusal {
        GAME_VERSION("gameVersion"), CORE_BUILD("coopBuildVersion"), CORE_COMMIT("coopGitCommit"),
        FORKS_BUILD("coopForksBuild"), MOD_CHECKSUM("checksum"), CORE_JAR_CHECKSUM("checksum jars/coop.jar"),
        MISSING_MOD("missing on guest"),
        SEED_STRING("seedString"), WORLD_FINGERPRINT("sectorFingerprint"), CAMPAIGN_ID("campaignId");
        final String reason;
        Refusal(String reason) { this.reason = reason; }
    }

    private static List<CoopSectorFingerprint.Entry> world(Profile profile, boolean different) {
        var entries = new ArrayList<>(List.of(
                CoopSectorFingerprint.entry("alpha", "a-market", 5, "independent", 123, -456),
                CoopSectorFingerprint.entry("beta", "b-market", 4, "hegemony", -300, 200),
                CoopSectorFingerprint.entry("gamma", "", 0, "", 900, different ? 701 : 700)));
        Collections.rotate(entries, profile.ordinal());
        if (profile.ordinal() % 2 == 1) Collections.reverse(entries);
        return entries;
    }

    private static CoopHandshakeManifest manifest(Profile profile, Refusal refusal) {
        var checksums = new LinkedHashMap<String, String>();
        checksums.put("mod_info.json", coopInfoChecksum);
        String jarChecksum = refusal == Refusal.CORE_JAR_CHECKSUM
                ? (coopJarChecksum.charAt(0) == '0' ? "1" : "0") + coopJarChecksum.substring(1)
                : coopJarChecksum;
        checksums.put(profile.jarPath("coop.jar"), jarChecksum);
        var coop = new CoopHandshakeManifest.ModEntry("coop", "Starsector Coop", CoopBuildInfo.VERSION,
                GAME, profile.modPath("coop"), List.of(profile.jarPath("coop.jar")), checksums);
        var fixtureChecksums = Map.of("mod_info.json", refusal == Refusal.MOD_CHECKSUM
                ? CoopChecksum.sha256Text("different fixture metadata") : CoopChecksum.sha256Text("same fixture metadata"));
        var fixture = new CoopHandshakeManifest.ModEntry(FIXTURE_MOD, "Cross269 fixture", "1.0", GAME,
                profile.modPath(FIXTURE_MOD), List.of(profile.jarPath("fixture.jar")), fixtureChecksums);
        var mods = new ArrayList<>(List.of(coop, fixture));
        if (profile.ordinal() % 2 == 1) Collections.reverse(mods);
        if (refusal == Refusal.MISSING_MOD) mods.removeIf(entry -> entry.id().equals(FIXTURE_MOD));
        return new CoopHandshakeManifest(refusal == Refusal.GAME_VERSION ? "0.98a-RC9" : GAME,
                refusal == Refusal.CORE_BUILD ? "old-incompatible-coop-fixture" : CoopBuildInfo.VERSION,
                refusal == Refusal.CORE_COMMIT ? CoopBuildInfo.GIT_COMMIT + "-different" : CoopBuildInfo.GIT_COMMIT,
                refusal == Refusal.FORKS_BUILD ? FORKS + "-different" : FORKS, mods);
    }

    private static final class Endpoint implements AutoCloseable {
        final CoopSessionState state = new CoopSessionState();
        final CoopNetService service = new CoopNetService(3);
        final AtomicReference<String> campaign = new AtomicReference<>();
        final CoopHandshakeManifest manifest;
        final CoopSectorFingerprint.Snapshot world;
        final String localSeed;
        final CoopNetPump pump;
        Endpoint(boolean host, Profile profile, Refusal refusal) {
            if (host) state.startHost("Host " + profile.name()); else state.startGuest("Guest " + profile.name());
            manifest = manifest(profile, refusal);
            world = CoopSectorFingerprint.snapshotFromEntries(world(profile, refusal == Refusal.WORLD_FINGERPRINT));
            localSeed = refusal == Refusal.SEED_STRING ? SEED + "-different" : SEED;
            if (refusal == Refusal.CAMPAIGN_ID) campaign.set("different-existing-guest-campaign");
            service.setLocalSenderId(state.localPlayerId());
            pump = new CoopNetPump(service, state, System::currentTimeMillis, () -> manifest, () -> false,
                    () -> CoopSeedSync.seedDataFromSeedString(SEED).withFingerprint(world.fingerprint()),
                    world::fingerprint, () -> localSeed, new CoopTimeLock(), campaign::get, campaign::set,
                    () -> false, world::canonical, () -> false);
            pump.setLobbyPasswordForTest(PASSWORD);
            pump.setPortMapperFactory(port -> CoopPortMapper.startOffline(port, System::currentTimeMillis));
        }
        @Override public void close() { service.shutdown(); pump.close(); }
    }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }

    private static int port() throws Exception {
        try (var reservation = ServerSocketChannel.open()) {
            reservation.bind(new InetSocketAddress("127.0.0.1", 0));
            return ((InetSocketAddress) reservation.getLocalAddress()).getPort();
        }
    }

    private static void tick(Endpoint host, Endpoint guest) {
        host.pump.advance(.016f);
        guest.pump.advance(.016f);
    }

    private static void await(Endpoint host, Endpoint guest, BooleanSupplier complete) throws Exception {
        long until = System.nanoTime() + 8_000_000_000L;
        while (System.nanoTime() < until) {
            tick(host, guest);
            if (complete.getAsBoolean()) return;
            Thread.sleep(2);
        }
        throw new AssertionError("real TCP lobby did not reach expected state; host="
                + reason(host) + " guest=" + reason(guest));
    }

    private static String reason(Endpoint endpoint) {
        String reason = endpoint.state.handshakeRejectReason();
        return reason != null ? reason : endpoint.state.rejectReason();
    }

    private static boolean locked(Endpoint host, Endpoint guest) {
        var peer = host.state.peerRegistry().find(guest.state.localPlayerId()).orElse(null);
        return peer != null && peer.handshakeValidated() && peer.seedLocked()
                && guest.state.handshakeValidated() && guest.state.seedLong() != null;
    }

    private static void success(Profile hostProfile, Profile guestProfile) throws Exception {
        try (var host = new Endpoint(true, hostProfile, null); var guest = new Endpoint(false, guestProfile, null)) {
            check(CoopHandshakeDiff.compare(host.manifest, guest.manifest).isEmpty(), "equivalent current manifests must match");
            check(host.world.fingerprint().equals(guest.world.fingerprint()), "world enumeration differences must canonicalize");
            check(host.manifest.enabledMods().stream().allMatch(mod -> mod.path().equals("mods/" + mod.id())), "host paths must normalize");
            check(guest.manifest.enabledMods().stream().allMatch(mod -> mod.path().equals("mods/" + mod.id())), "guest paths must normalize");
            int port = port(); host.service.startHost(port); guest.service.connect("127.0.0.1", port);
            await(host, guest, () -> locked(host, guest));
            var peer = host.state.peerRegistry().find(guest.state.localPlayerId()).orElseThrow();
            check(host.service.isPeerConnected(guest.state.localPlayerId()), "host must retain actual guest socket");
            check(guest.service.isConnected(), "guest must retain actual host socket");
            check(host.state.peerRegistry().size() == 1, "exactly one admitted peer");
            check(host.state.handshakeValidated() && guest.state.handshakeValidated(), "both handshakes accepted");
            check(peer.seedLocked(), "host records that peer's own seed-lock ACK");
            check(Objects.equals(host.state.sessionId(), guest.state.sessionId()), "canonical session must match");
            check(peer.peerSessionId() != null && peer.peerSessionId().equals(guest.state.peerSessionId()), "peer-scoped lease must match");
            check(SEED.equals(guest.state.seedString()), "guest locks the original seed string");
            check(host.world.fingerprint().equals(guest.state.sectorFingerprint()), "guest locks actual production canonical digest");
            check(host.campaign.get() != null && host.campaign.get().equals(guest.campaign.get()), "campaign birth identity is persisted on both endpoints");
            check(reason(host) == null && reason(guest) == null, "matching supported profiles must not be rejected");
            for (int i = 0; i < 12; i++) { tick(host, guest); Thread.sleep(2); }
            check(host.service.isPeerConnected(guest.state.localPlayerId()) && guest.service.isConnected(),
                    "both actual sockets remain connected after settling");
            check(locked(host, guest), "handshake and peer-specific seed ACK remain valid after settling");
            check(reason(host) == null && reason(guest) == null, "no deferred rejection after settling");
            check(host.pump.frameFailureCount() == 0 && guest.pump.frameFailureCount() == 0,
                    "accepted profile must not conceal caught pump runtime/linkage failures");
            check(host.service.connectionGeneration() == 1 && guest.service.connectionGeneration() == 1,
                    "steady socket must not reconnect or replace another profile");
        }
    }

    private static void refusal(Refusal refusal) throws Exception {
        try (var host = new Endpoint(true, Profile.WINDOWS_CN_LATEST, null);
             var guest = new Endpoint(false, Profile.LINUX, refusal)) {
            if (refusal == Refusal.CAMPAIGN_ID) host.campaign.set("existing-host-campaign");
            int port = port(); host.service.startHost(port); guest.service.connect("127.0.0.1", port);
            await(host, guest, () -> reason(guest) != null);
            // The rejecting guest is ticked after the host. Allow its reliable reject to reach
            // the host before inspecting host admission, rather than checking a pre-reject frame.
            for (int i = 0; i < 20; i++) { tick(host, guest); Thread.sleep(2); }
            check(reason(guest).contains(refusal.reason), "refusal must name unchanged guard: " + refusal.reason);
            check(guest.state.seedLong() == null, "rejected guest cannot obtain a seed-locked session");
            check(guest.state.rejectTerminal(), "deterministic mismatch retains the terminal-rejection flag");
            check(host.state.peerRegistry().snapshot().stream().noneMatch(peer -> peer.seedLocked()),
                    "host cannot mark the rejected peer seed-locked");
            check(host.pump.frameFailureCount() == 0 && guest.pump.frameFailureCount() == 0,
                    "refusal must use protocol guards rather than concealed pump failures");
            if (refusal == Refusal.CAMPAIGN_ID)
                check("different-existing-guest-campaign".equals(guest.campaign.get()), "wrong-save identity cannot be silently adopted");
        }
    }

    private static JSONObject jarProof(Class<?> type) throws Exception {
        Path path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        check(Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar"),
                "production class must execute from final JAR: " + type.getName());
        return new JSONObject().put("class", type.getName()).put("jar", path.toString())
                .put("sha256", java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
    }

    @FunctionalInterface private interface Case { void run() throws Exception; }
    private static void runCase(JSONArray cases, String name, Profile host, Profile guest, Case task) throws Exception {
        var entry = new JSONObject().put("case", name).put("hostProfile", host.name()).put("guestProfile", guest.name());
        int before = assertions;
        Global.setSettings(ApiProxies.whiteSettings()); Global.setSector(null); CoopGameVersionCheck.forget();
        try { task.run(); entry.put("passed", true); }
        catch (Throwable failure) { entry.put("passed", false).put("errorType", failure.getClass().getName())
                .put("message", String.valueOf(failure.getMessage())); }
        finally { Global.setSector(null); coop.ui.CoopSessionIntelFeed.uninstall(); CoopGameVersionCheck.forget(); }
        entry.put("assertions", assertions - before); cases.put(entry);
    }

    public static void main(String[] args) throws Exception {
        Path project = Path.of(System.getProperty("coop.cross269.project", ".")).toAbsolutePath().normalize();
        Path output = Path.of(System.getProperty("coop.cross269.output", "reports/CROSS269/cross-profile-socket-matrix.json"));
        String modInfo = Files.readString(project.resolve("mod_info.json"), StandardCharsets.UTF_8);
        check(CoopBuildInfo.VERSION.equals(new JSONObject(modInfo).getString("version")), "metadata and executing core build must match");
        coopInfoChecksum = CoopChecksum.sha256Text(modInfo.replace("\r\n", "\n").replace('\r', '\n'));
        var proofs = new JSONArray();
        for (Class<?> type : List.of(CoopNetService.class, CoopNetPump.class, CoopHandshakeManifest.class,
                CoopMessages.class, CoopBuildInfo.class, CoopForksBuildInfo.class)) proofs.put(jarProof(type));
        coopJarChecksum = proofs.getJSONObject(0).getString("sha256");
        check(coopJarChecksum.matches("[0-9a-f]{64}"), "test manifests must use the actual executing final core JAR SHA256");
        var cases = new JSONArray();
        for (Profile host : Profile.values()) for (Profile guest : Profile.values())
            runCase(cases, "matching-profile-pair", host, guest, () -> success(host, guest));
        for (Refusal refusal : Refusal.values())
            runCase(cases, "reject-" + refusal.name(), Profile.WINDOWS_CN_LATEST, Profile.LINUX, () -> refusal(refusal));
        int passed = 0;
        for (int i = 0; i < cases.length(); i++) if (cases.getJSONObject(i).getBoolean("passed")) passed++;
        var report = new JSONObject().put("suite", "supported-game-profile-real-TCP-matrix")
                .put("kind", "real-final-JAR-network-service-and-pump; synthetic-engine-state-and-path-profiles")
                .put("coreVersion", CoopBuildInfo.VERSION).put("coreCommit", CoopBuildInfo.GIT_COMMIT).put("forksBuild", FORKS)
                .put("gameVersion", GAME).put("positiveOrderedProfilePairs", 16).put("negativeGuardCases", Refusal.values().length)
                .put("nativeHostOS", System.getProperty("os.name")).put("javaVersion", System.getProperty("java.version"))
                .put("engineFingerprintCheck", "separate local exact-profile audit; differing engine hashes are not network handshake fields")
                .put("fixtures", "same current Coop and nonempty synthetic common modpack; production canonical sector digest")
                .put("jarChecksumScope", "external test reads actual final core JAR SHA256; in-game capture still uses its existing sandbox-unavailable JAR sentinel")
                .put("tests", cases.length()).put("passed", passed).put("failed", cases.length() - passed)
                .put("assertions", assertions).put("productionJarProof", proofs).put("cases", cases)
                .put("nativeCrossPlatformGameAccepted", false).put("fourPlayerSameBattleAccepted", false);
        Path parent = output.toAbsolutePath().getParent(); if (parent != null) Files.createDirectories(parent);
        Files.writeString(output, report.toString(2) + "\n", StandardCharsets.UTF_8);
        System.out.println((passed == cases.length() ? "PASS " : "FAIL ") + assertions + " assertions; "
                + passed + "/" + cases.length() + " real-TCP profile/guard cases; native cross-platform game NOT tested");
        if (passed != cases.length()) throw new AssertionError("cross-profile socket matrix failed; see " + output);
    }
}
