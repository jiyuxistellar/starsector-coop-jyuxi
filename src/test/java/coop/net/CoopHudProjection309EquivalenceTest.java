package coop.net;

import com.fs.starfarer.api.Global;
import coop.combat.CoopBattleBridge;
import coop.session.CoopLobbyState;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.time.CoopClockReconciler;
import coop.time.CoopSharedPauseCoordinator;
import coop.time.CoopTimeLock;
import coop.ui.CoopHudState;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static org.junit.jupiter.api.Assertions.*;

/** The same compiled fixture is replayed with the frozen 108 and candidate production JARs.
 * No new helper type or copied implementation participates in this behavioral oracle.
 */
class CoopHudProjection309EquivalenceTest {
    @AfterEach void clearGlobals() {
        Global.setSector(null);
        coop.ui.CoopSessionIntelFeed.uninstall();
        coop.fleet.CoopGuestMirrorHandle.clear();
    }

    @TestFactory Stream<DynamicTest> hudProjectionScenarios() {
        return scenarios().stream().map(c -> DynamicTest.dynamicTest(c.id, () -> {
            Global.setSettings(ApiProxies.whiteSettings());
            try (var rig = new Rig(c)) {
                CoopHudState state = null;
                RuntimeException failure = null;
                try { state = rig.pump.hudState(c.paused); }
                catch (RuntimeException error) { failure = error; }
                if (c.expectedFailure == null) assertNull(failure, "valid projection must return a HUD");
                else {
                    assertNotNull(failure);
                    assertEquals(c.expectedFailure, failure.getMessage());
                }
                assertTrue(rig.net.sent.isEmpty(), "HUD capture cannot send control or asset messages");
                assertTrue(rig.net.flushed.isEmpty(), "HUD capture cannot flush the transport");
                JSONArray result = new JSONArray();
                if (failure == null) {
                    assertNotNull(state);
                    result.put("state").put(stateData(state));
                    result.put(CoopHudState.formatLine(state, CoopHudState.SEPARATOR_DOT));
                    result.put(CoopHudState.formatLine(state, CoopHudState.SEPARATOR_PIPE));
                    result.put(CoopHudState.formatNetFaultLine(state));
                } else {
                    result.put("exception").put(failure.getClass().getName()).put(failure.getMessage());
                }
                result.put(new JSONArray(rig.trace));
                result.put(new JSONArray(rig.net.sent.stream().map(m -> m.type().name()).toList()));
                String encoded = Base64.getEncoder().encodeToString(result.toString().getBytes(StandardCharsets.UTF_8));
                System.out.println("COOP_EQUIVALENCE hud/" + c.id + " " + encoded);
            }
        }));
    }

    private static JSONArray stateData(CoopHudState state) {
        var fault = state.netFault();
        Object faultData = fault == null ? JSONObject.NULL : new JSONArray(Arrays.asList(
                fault.mode(), fault.seconds(), fault.armed(), fault.startsInSeconds(), fault.remainingSeconds()));
        return new JSONArray(Arrays.asList(state.roleBadge(), state.status(), state.paused(), state.pauseHolder(),
                state.clockDriftGameHours(), state.rttMillis(), state.lossPercent(), state.transport(),
                state.cadenceHz(), faultData));
    }

    private static List<Scenario> scenarios() {
        var cases = new ArrayList<Scenario>();
        // A transport role and the session record can briefly disagree at a lifecycle edge.
        // The connected lobby must match that role; NONE does not erase an already-active record.
        for (var role : CoopConnectionRole.values()) for (var lobby : CoopLobbyState.values()) {
            for (int stage = 0; stage < 4; stage++) {
                var c = new Scenario("status-" + role + "-" + lobby + "-" + stage, role, lobby);
                c.handshake = stage > 0; c.seeded = stage > 1; c.released = stage == 3;
                c.paused = stage % 2 == 0;
                cases.add(c);
            }
        }
        for (var role : List.of(CoopConnectionRole.HOST, CoopConnectionRole.GUEST)) {
            var grace = active("grace-" + role, role);
            grace.setup = rig -> {
                Object reconnect = read(rig.pump, "reconnect");
                write(reconnect, "state", role == CoopConnectionRole.HOST
                        ? CoopReconnectCoordinator.State.HOST_WAIT : CoopReconnectCoordinator.State.GUEST_RECONNECTING);
                rig.pause.setReconnectHold(true);
            };
            cases.add(grace);
            var disconnected = active("disconnected-" + role, role);
            disconnected.connected = false;
            cases.add(disconnected);
            var dropped = new Scenario("previously-dropped-" + role, role,
                    role == CoopConnectionRole.HOST ? CoopLobbyState.HOST_WAITING : CoopLobbyState.GUEST_CONNECTING);
            dropped.setup = rig -> write(rig.pump, "peerDroppedAfterLiveSession", true);
            cases.add(dropped);
            var rejected = new Scenario("password-rejected-" + role, role, CoopLobbyState.REJECTED);
            rejected.rejectReason = "wrong password";
            cases.add(rejected);
            var handshakeRejected = new Scenario("handshake-rejected-" + role, role, CoopLobbyState.REJECTED);
            handshakeRejected.handshakeRejectReason = "mod list mismatch";
            cases.add(handshakeRejected);
        }
        for (int mask : List.of(1, 2, 4, 8, 16, 31)) {
            var c = active("host-holder-mask-" + mask, CoopConnectionRole.HOST);
            c.setup = rig -> {
                rig.pause.setHostPauseIntent((mask & 1) != 0);
                rig.pause.setHostScreenPauseIntent((mask & 2) != 0);
                rig.pause.applyGuestKeyPauseIntent((mask & 4) != 0, 1L);
                rig.pause.applyGuestScreenPauseIntent((mask & 8) != 0, 2L);
                rig.pause.setEitherInCombat((mask & 16) != 0);
            };
            cases.add(c);
        }
        for (String holder : Arrays.asList(null, "", " ", "host", "guest", "guest screen", "reconnect", "custom holder")) {
            var c = active("guest-holder-" + cases.size(), CoopConnectionRole.GUEST);
            c.setup = rig -> {
                rig.pause.setObservedPaused(true);
                write(rig.pump, "latestTimeSnapshot", new CoopTimeLock.TimeSnapshot(true, false, 123L, 1L, 1000L, holder));
            };
            cases.add(c);
        }
        for (long drift : new long[]{0, 1_799_999, 1_800_000, -1_800_000, -1_800_001, 7_200_000, Long.MAX_VALUE, Long.MIN_VALUE}) {
            var c = active("guest-drift-" + drift, CoopConnectionRole.GUEST);
            c.setup = rig -> rig.drift(drift);
            cases.add(c);
        }
        var noSamples = active("guest-no-clock-samples", CoopConnectionRole.GUEST);
        noSamples.setup = rig -> {
            write(read(rig.pump, "clockReconciler"), "driftEstimateMillis", 7_200_000L);
            write(read(rig.pump, "clockReconciler"), "sampleCount", 0);
        };
        cases.add(noSamples);
        for (var tier : CoopCadenceTier.values()) {
            var c = active("measured-link-" + tier, CoopConnectionRole.GUEST);
            c.setup = rig -> { rig.measureLink(); write(rig.pump, "stateStreamTier", tier); write(rig.pump, "stateStreamFallbackActive", true); };
            cases.add(c);
        }
        for (boolean armed : List.of(false, true)) {
            var c = new Scenario("fault-outside-session-" + armed, CoopConnectionRole.NONE, CoopLobbyState.NONE);
            c.setup = rig -> write(rig.pump, "netFaultStatus", new CoopNetService.NetFaultStatus(
                    !armed, "loss", 7L, 8000L, 0L, 0L, armed, 3L, 10));
            cases.add(c);
        }
        var observer = active("remote-battle-observer", CoopConnectionRole.HOST);
        observer.setup = rig -> write(read(rig.pump, "battleBridge"), "remoteBattleActive", true);
        cases.add(observer);
        for (String name : Arrays.asList(null, "", " ")) {
            var c = active("remote-battle-name-" + cases.size(), CoopConnectionRole.GUEST);
            c.remoteName = name;
            c.setup = rig -> write(read(rig.pump, "battleBridge"), "remoteBattleActive", true);
            cases.add(c);
        }
        var noSnapshot = active("guest-observed-pause-without-snapshot", CoopConnectionRole.GUEST);
        noSnapshot.setup = rig -> rig.pause.setObservedPaused(true);
        cases.add(noSnapshot);
        var inactiveHolder = new Scenario("none-active-reconnect-holder", CoopConnectionRole.NONE, CoopLobbyState.NONE);
        inactiveHolder.handshake = inactiveHolder.seeded = true;
        inactiveHolder.setup = rig -> rig.pause.setReconnectHold(true);
        cases.add(inactiveHolder);

        for (var role : List.of(CoopConnectionRole.HOST, CoopConnectionRole.GUEST)) {
            var c = active("poll-updates-presence-pause-and-link-" + role, role);
            c.poll = rig -> {
                rig.c.remoteName = "polled partner";
                rig.c.handshake = rig.c.seeded = false; // active is intentionally captured before probing.
                write(read(rig.pump, "battleBridge"), "remoteBattleActive", true);
                rig.pause.setHostPauseIntent(true);
                write(rig.pump, "latestTimeSnapshot", new CoopTimeLock.TimeSnapshot(true, false, 123L, 1L, 1000L, "guest"));
                rig.drift(7_200_000L);
                rig.measureLink(); write(rig.pump, "stateStreamTier", CoopCadenceTier.FLOOR);
                write(rig.pump, "stateStreamFallbackActive", true);
            };
            cases.add(c);
        }
        var clockChangesLink = active("clock-query-precedes-link-fields", CoopConnectionRole.GUEST);
        clockChangesLink.clock = rig -> {
            rig.measureLink(); write(rig.pump, "stateStreamFallbackActive", true);
            write(rig.pump, "stateStreamTier", CoopCadenceTier.FLOOR);
            write(rig.pump, "netFaultStatus", new CoopNetService.NetFaultStatus(true, "discard", 5L, 6000L, 0L, 0L, false, 0L, 8));
        };
        cases.add(clockChangesLink);
        var connectedFails = active("connected-query-failure", CoopConnectionRole.HOST);
        connectedFails.poll = rig -> { throw new IllegalStateException("hud-connected-query"); };
        connectedFails.expectedFailure = "hud-connected-query";
        cases.add(connectedFails);
        var clockFails = active("clock-query-failure", CoopConnectionRole.GUEST);
        clockFails.clock = rig -> { throw new IllegalStateException("hud-clock-query"); };
        clockFails.expectedFailure = "hud-clock-query";
        cases.add(clockFails);
        return cases;
    }

    private static Scenario active(String id, CoopConnectionRole role) {
        var c = new Scenario(id, role, role == CoopConnectionRole.HOST
                ? CoopLobbyState.HOST_CONNECTED : CoopLobbyState.GUEST_CONNECTED);
        c.handshake = c.seeded = c.released = true;
        return c;
    }

    private static final class Scenario {
        final String id;
        final CoopConnectionRole role;
        final CoopLobbyState lobby;
        boolean handshake, seeded, released, paused, connected = true;
        String remoteName = "partner", rejectReason = "", handshakeRejectReason = "", expectedFailure;
        Consumer<Rig> setup = rig -> {}, poll = rig -> {}, clock = rig -> {};
        Scenario(String id, CoopConnectionRole role, CoopLobbyState lobby) { this.id = id; this.role = role; this.lobby = lobby; }
    }

    private static final class Rig implements AutoCloseable {
        final Scenario c;
        final List<String> trace = new ArrayList<>();
        final TraceSession session;
        final TraceNet net;
        final CoopNetPump pump;
        final CoopSharedPauseCoordinator pause;
        boolean enabled;
        Rig(Scenario scenario) {
            c = scenario;
            session = new TraceSession(c, trace);
            if (c.role == CoopConnectionRole.HOST) {
                session.startHost("Host"); session.hostAcceptGuest(new CoopPlayerInfo("guest", "Guest"));
                session.hostAcceptHandshake(); session.recordSeedLock(123L, "seed", "fingerprint");
            } else if (c.role == CoopConnectionRole.GUEST) {
                session.startGuest("Guest"); session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
                session.guestAcceptHandshake("session"); session.recordSeedLock(123L, "seed", "fingerprint");
            }
            net = new TraceNet(this);
            LongSupplier clock = () -> {
                if (enabled) { trace.add("clock"); c.clock.accept(this); }
                return 1000L;
            };
            pump = new CoopNetPump(net, session, clock);
            pause = pump.pauseCoordinatorForBridge();
            c.setup.accept(this);
            trace.clear(); session.enabled = enabled = true;
        }
        void drift(long value) {
            var clock = (CoopClockReconciler) read(pump, "clockReconciler");
            write(clock, "driftEstimateMillis", value); write(clock, "sampleCount", 1);
        }
        void measureLink() {
            var link = (CoopLinkQuality) read(pump, "linkQuality");
            link.notePingSent(99L, 100L); link.notePongReceived(99L, 350L);
            link.noteInboundDatagram("peer", 1L, 100L); link.noteInboundDatagram("peer", 3L, 200L);
        }
        @Override public void close() { enabled = session.enabled = false; pump.close(); }
    }

    /** Existing recording transport plus observable query boundaries; no socket is opened. */
    private static final class TraceNet extends RecordingNetService {
        final Rig rig;
        TraceNet(Rig rig) { super(rig.c.role); this.rig = rig; }
        @Override public CoopConnectionRole role() {
            if (rig.enabled) rig.trace.add("role");
            return rig.c.role;
        }
        @Override public boolean isConnected() {
            if (rig.enabled) { rig.trace.add("isConnected"); rig.c.poll.accept(rig); }
            return rig.c.connected;
        }
        @Override public void send(CoopMessages.Message message) {
            if (rig.enabled) rig.trace.add("send:" + message.type());
            super.send(message);
        }
        @Override public void flushOutbound() {
            if (rig.enabled) rig.trace.add("flush");
            super.flushOutbound();
        }
    }

    /** Scripted read projection over a genuinely initialized host/guest session. */
    private static final class TraceSession extends CoopSessionState {
        final Scenario c;
        final List<String> trace;
        boolean enabled;
        TraceSession(Scenario c, List<String> trace) {
            super(new ArrayDeque<>(List.of("lobby", "host", "session"))::removeFirst);
            this.c = c; this.trace = trace;
        }
        @Override public synchronized CoopLobbyState connectionState() {
            if (!enabled) return super.connectionState(); trace.add("lobby"); return c.lobby;
        }
        @Override public synchronized boolean handshakeValidated() {
            if (!enabled) return super.handshakeValidated(); trace.add("handshake"); return c.handshake;
        }
        @Override public synchronized Long seedLong() {
            if (!enabled) return super.seedLong(); trace.add("seed"); return c.seeded ? 123L : null;
        }
        @Override public synchronized boolean lobbyReleased() {
            if (!enabled) return super.lobbyReleased(); trace.add("released"); return c.released;
        }
        @Override public synchronized String remoteName() {
            if (!enabled) return super.remoteName(); trace.add("remoteName"); return c.remoteName;
        }
        @Override public synchronized String rejectReason() {
            if (!enabled) return super.rejectReason(); trace.add("rejectReason"); return c.rejectReason;
        }
        @Override public synchronized String handshakeRejectReason() {
            if (!enabled) return super.handshakeRejectReason(); trace.add("handshakeRejectReason"); return c.handshakeRejectReason;
        }
    }

    private static Object read(Object owner, String name) {
        return coop.testing.OwnedState.get(owner, name);
    }
    private static void write(Object owner, String name, Object value) {
        coop.testing.OwnedState.set(owner, name, value);
    }
}
