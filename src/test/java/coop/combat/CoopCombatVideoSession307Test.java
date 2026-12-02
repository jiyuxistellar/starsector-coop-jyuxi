package coop.combat;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.field;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** Finite protocol and owner-lifecycle regressions; no GL capture or network load is performed. */
class CoopCombatVideoSession307Test {
    static CoopCombatVideoSession.Context context(boolean local, boolean remote) {
        return new CoopCombatVideoSession.Context(true, "s", "g", "h", local, "local", local, remote, "remote");
    }
    static CoopCombatVideoFrame frame(String session, String battle, String player, long sequence) {
        return new CoopCombatVideoFrame(session, battle, player, sequence, 0, 16, 9, "AQ==");
    }
    static final class Harness<V> {
        boolean enabled, connected = true, failControl, failFrame, throwConnected, throwOption;
        int connectionChecks, controlAttempts, captures, polls, resets, closes, installs, clears;
        final AtomicLong now = new AtomicLong(100);
        final List<Boolean> controls = new ArrayList<>();
        final List<String> shown = new ArrayList<>(), captureScopes = new ArrayList<>(), diagnostics = new ArrayList<>();
        final List<CoopCombatVideoFrame> sent = new ArrayList<>(), offered = new ArrayList<>();
        final Deque<CoopCombatVideoFrame> ready = new ArrayDeque<>();
        V scope;
        long receivedAt;
        final CoopCombatVideoSession<V> video;
        Harness(V scope) {
            this.scope = scope;
            video = new CoopCombatVideoSession<>(() -> {
                if (throwOption) throw new IllegalStateException("option unavailable");
                return enabled;
            }, now::get, new CoopCombatVideoSession.Transport() {
                public boolean connected() {
                    connectionChecks++;
                    if (throwConnected) throw new IllegalStateException("must not poll network here");
                    return connected;
                }
                public void control(String session, long at, boolean enabled) {
                    controlAttempts++;
                    if (failControl) throw new IllegalStateException("send failed");
                    controls.add(enabled);
                }
                public void frame(String session, long at, CoopCombatVideoFrame frame) {
                    if (failFrame) throw new IllegalStateException("send failed");
                    sent.add(frame);
                }
            }, new CoopCombatVideoSession.Capture() {
                public boolean capture(String session, String battle, String player, long at) {
                    captures++; captureScopes.add(session + "/" + battle + "/" + player); return false;
                }
                public CoopCombatVideoFrame pollEncoded() { polls++; return ready.pollFirst(); }
                public void reset() { resets++; ready.clear(); }
                public void close() { closes++; ready.clear(); }
            }, new CoopCombatVideoSession.Presentation<V>() {
                public V currentScope() { return Harness.this.scope; }
                public void install(V scope) { installs++; }
                public void showBattle(String battle) { shown.add(battle); }
                public void offer(CoopCombatVideoFrame frame, long received) { offered.add(frame); receivedAt = received; }
                public void clear() { clears++; }
            }, diagnostics::add);
        }
        void optIn() { video.handleControl(context(false, true), "s", "h", () -> true); }
    }

    @Test void disabledDefaultIsQuietAndExplicitChangesRespectTwoSecondRefresh() {
        var h = new Harness<>(new Object()); var c = context(false, true);
        h.video.updateControl(c, 0); h.video.updateControl(c, 2000);
        assertTrue(h.controls.isEmpty());
        h.enabled = true; h.video.updateControl(c, 10); h.video.updateControl(c, 2009);
        assertEquals(List.of(true), h.controls);
        h.video.updateControl(c, 2010); h.enabled = false; h.video.updateControl(c, 2011);
        h.video.updateControl(c, 8000);
        assertEquals(List.of(true, true, false), h.controls);
    }

    @Test void failedAdvertisementCanRetryWithoutAdvancingTheSuccessfulDeadline() {
        var h = new Harness<>(new Object()); h.enabled = true; h.failControl = true;
        h.video.updateControl(context(false, true), 100);
        assertEquals(1, h.controlAttempts); assertTrue(h.controls.isEmpty());
        h.failControl = false; h.video.updateControl(context(false, true), 101);
        assertEquals(2, h.controlAttempts); assertEquals(List.of(true), h.controls);
    }

    @Test void networkPollingStaysAtItsOriginalLazyShortCircuitPositions() {
        var h = new Harness<>(new Object()); var c = context(false, true); h.throwConnected = true;
        h.video.handleControl(c, "s", "h", () -> true);
        h.video.handleFrame(c, "s", "h", () -> frame("s", "remote", "h", 1));
        h.video.updateView(c); h.video.driveCapture(context(true, false), 100);
        var inactive = new CoopCombatVideoSession.Context(false, "s", "g", "h", false, "", false, false, "");
        h.video.updateControl(inactive, 100);
        assertEquals(0, h.connectionChecks, "video receive/view and disabled capture cannot poll transport");
        h.throwConnected = false; h.video.updateControl(c, 100);
        assertEquals(1, h.connectionChecks, "active control checks connection even when local option is off");
        h.enabled = true; h.video.driveCapture(context(false, true), 100);
        assertEquals(1, h.connectionChecks, "non-local scene exits before transport polling");
        h.video.driveCapture(context(true, false), 100);
        assertEquals(2, h.connectionChecks); assertEquals(1, h.captures);
    }

    @Test void controlAuthenticatesBeforeParsingAndOnlyCurrentPartnerCanOptInOrOut() {
        var h = new Harness<>(new Object()); h.enabled = true; int[] parsed = {0};
        h.video.handleControl(context(false, true), "wrong", "h", () -> { parsed[0]++; return true; });
        h.video.handleControl(context(false, true), "s", "another-peer", () -> { parsed[0]++; return true; });
        assertEquals(0, parsed[0]); h.optIn();
        h.video.handleControl(context(false, true), "s", "another-peer", () -> false);
        h.video.updateView(context(false, true)); assertEquals(List.of("remote"), h.shown);
        h.video.handleControl(context(false, true), "s", " h ", () -> false);
        assertEquals(1, h.clears);
    }

    @Test void framesRequireMatchingEnvelopePlayerBattleAndIncreasingSequence() {
        var h = new Harness<>(new Object()); h.enabled = true; h.optIn(); var c = context(false, true);
        h.video.handleFrame(c, "s", "another-peer", () -> frame("s", "remote", "another-peer", 7));
        h.video.handleFrame(c, "s", "h", () -> frame("wrong", "remote", "h", 7));
        h.video.handleFrame(c, "s", "h", () -> frame("s", "old-battle", "h", 7));
        h.video.handleFrame(c, "s", "h", () -> frame("s", "remote", "another-peer", 7));
        assertTrue(h.offered.isEmpty());
        var accepted = frame("s", "remote", "h", 7);
        h.video.handleFrame(c, "s", "h", () -> accepted);
        h.video.handleFrame(c, "s", "h", () -> accepted);
        h.video.handleFrame(c, "s", "h", () -> frame("s", "remote", "h", 6));
        assertEquals(List.of(accepted), h.offered); assertEquals(100, h.receivedAt);
    }

    @Test void receiveGatesAndMalformedFramesCannotCreatePresentationWork() {
        var h = new Harness<>(new Object()); int[] parsed = {0}; var c = context(false, true);
        h.video.handleFrame(c, "s", "h", () -> { parsed[0]++; return frame("s", "remote", "h", 1); });
        h.enabled = true;
        h.video.handleFrame(c, "s", "h", () -> { parsed[0]++; return frame("s", "remote", "h", 1); });
        h.optIn();
        h.video.handleFrame(context(true, true), "s", "h", () -> { parsed[0]++; return frame("s", "remote", "h", 1); });
        assertEquals(0, parsed[0]);
        h.video.handleFrame(c, "s", "h", () -> { throw new IllegalArgumentException("bad wire frame"); });
        assertTrue(h.offered.isEmpty()); assertEquals(0, h.installs);
    }

    @Test void captureUsesFourHundredMillisecondCadenceAndPollsAnEarlierCompletedFrame() {
        var h = new Harness<>(new Object()); h.enabled = true; h.optIn();
        var frame = frame("s", "local", "g", 1); h.ready.add(frame);
        h.video.driveCapture(context(true, false), 100);
        h.video.driveCapture(context(true, false), 499);
        h.video.driveCapture(context(true, false), 500);
        assertEquals(2, h.captures); assertEquals(2, h.polls);
        assertEquals(List.of("s/local/g", "s/local/g"), h.captureScopes);
        assertEquals(List.of(frame), h.sent, "a busy capture can still expose an earlier encoded frame");
    }

    @Test void failedVideoSendDropsFrameWithoutTurningIntoAnImmediateRetryLoop() {
        var h = new Harness<>(new Object()); h.enabled = true; h.optIn(); h.failFrame = true;
        h.ready.add(frame("s", "local", "g", 1));
        h.video.driveCapture(context(true, false), 100); h.video.driveCapture(context(true, false), 101);
        assertEquals(1, h.captures); assertTrue(h.sent.isEmpty()); assertEquals(1, h.diagnostics.size());
    }

    @Test void remoteSequenceAndCaptureResetPreserveTheInstalledViewIdentity() {
        var scope = new Object(); var h = new Harness<>(scope); h.enabled = true; h.optIn();
        h.video.handleFrame(context(false, true), "s", "h", () -> frame("s", "remote", "h", 9));
        h.video.resetRemoteSequence(); h.video.presentRemoteBattle("remote");
        h.video.handleFrame(context(false, true), "s", "h", () -> frame("s", "remote", "h", 1));
        assertEquals(2, h.offered.size()); assertEquals(1, h.installs);
        h.video.reset(); h.video.ensureViewInstalled(scope);
        assertEquals(1, h.resets); assertEquals(1, h.installs);
        h.video.driveCapture(context(true, false), 1000);
        assertEquals(0, h.captures, "reset requires a fresh remote opt-in");
        h.video.ensureViewInstalled(new Object()); assertEquals(2, h.installs);
    }

    @Test void closedOwnerCannotReopenCaptureSendOrClearAnotherOwnersView() {
        var h = new Harness<>(new Object()); h.enabled = true; h.optIn();
        h.video.close(false); h.video.close(true);
        h.video.reset(); h.video.clearView(); h.video.presentRemoteBattle("remote");
        h.video.updateControl(context(false, true), 100);
        h.video.driveCapture(context(true, false), 100);
        h.video.handleControl(context(false, true), "s", "h", () -> true);
        h.video.handleFrame(context(false, true), "s", "h", () -> frame("s", "remote", "h", 1));
        assertEquals(1, h.closes); assertEquals(0, h.clears); assertEquals(0, h.resets);
        assertEquals(0, h.captures); assertTrue(h.controls.isEmpty()); assertTrue(h.offered.isEmpty());
        var owner = new Harness<>(new Object()); owner.video.close(true); owner.video.close(true);
        assertEquals(1, owner.clears); assertEquals(1, owner.closes);
    }

    static CoopSessionState guestSession() {
        var session = new CoopSessionState(() -> "g"); session.startGuest("G");
        session.guestAcceptLobby("lobby", new CoopPlayerInfo("h", "H"));
        session.guestAcceptHandshake("s", "lease"); session.recordSeedLock(1, "seed", "fingerprint");
        return session;
    }

    @Test void realBridgeAssemblyPreservesEnvelopeChecksAndBattleSequenceReset() throws Exception {
        var h = new Harness<SectorAPI>(api(SectorAPI.class, (m, a) -> null)); h.enabled = true;
        var bridge = new CoopBattleBridge(new RecordingNetService(CoopConnectionRole.GUEST), guestSession(),
                h.now::get, new CoopSharedPauseCoordinator(), h.video);
        try {
            field(bridge, "remoteBattleActive", true); field(bridge, "remoteBattleId", "remote");
            bridge.handle(CoopMessages.combatVideoControl("s", 1, 0, true).withSenderId("h"));
            bridge.handle(CoopMessages.combatVideoFrame("s", 2, 0, frame("s", "remote", "h", 9)).withSenderId("h"));
            var bad = new CoopMessages.Message(CoopMessages.Type.COMBAT_VIDEO_FRAME, "s", 3, 0,
                    new org.json.JSONObject().put("body", frame("other", "remote", "h", 10).encodeBody()).toString(), "h");
            bridge.handle(bad); assertEquals(1, h.offered.size());
            invoke(bridge, "resetOptionalCombatFeatures", new Class<?>[]{});
            bridge.handle(CoopMessages.combatVideoControl("s", 4, 0, true).withSenderId("h"));
            bridge.handle(CoopMessages.combatVideoFrame("s", 5, 0, frame("s", "remote", "h", 1)).withSenderId("h"));
            assertEquals(2, h.offered.size()); assertEquals(1, h.installs);
        } finally { bridge.close(); }
    }

    @Test void lateOldBridgeDisposalClosesOnlyItsOwnCaptureAndKeepsNewPresentation() {
        var oldIo = new Harness<SectorAPI>(null); var newIo = new Harness<SectorAPI>(null);
        var old = new CoopBattleBridge(new RecordingNetService(CoopConnectionRole.GUEST), guestSession(),
                () -> 0L, new CoopSharedPauseCoordinator(), oldIo.video);
        var current = new CoopBattleBridge(new RecordingNetService(CoopConnectionRole.GUEST), guestSession(),
                () -> 0L, new CoopSharedPauseCoordinator(), newIo.video);
        old.close(); old.close();
        assertEquals(1, oldIo.closes); assertEquals(0, oldIo.clears);
        assertSame(current, CoopBattleBridge.active());
        current.close(); assertEquals(1, newIo.closes); assertEquals(1, newIo.clears);
    }
}
