package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarEvent;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import coop.testing.ApiProxies;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopBarMissionSession307Test {
    static final class Pool implements CoopBarAcceptanceWatcher.Probe {
        List<String> ids = List.of("a", "b");
        public List<String> poolIds() { return ids; }
        public boolean acceptedLocally(String id) { return true; }
        public void commit() { }
    }
    private static CoopMissionBoardSync.Entry offer(String id) {
        return CoopMissionBoardSync.Entry.barOffer(id, id, 1, "", 30);
    }

    @Test void pendingAcceptancePrecedesNativeRewriteAndTheRewriteDoesNotLookLikeAnotherAcceptance() {
        var pool = new Pool(); var order = new ArrayList<String>();
        var rewritten = new ArrayList<List<CoopMissionBoardSync.Entry>>();
        var state = new CoopBarMissionSession(offers -> {
            order.add("rewrite"); rewritten.add(offers); pool.ids = List.of("replacement");
        });
        state.board().applySnapshot(List.of(offer("a"), offer("b")));
        var offers = state.board().visibleEntriesFor("p");
        assertTrue(state.acceptance().poll(pool).isEmpty());
        pool.ids = List.of("b");
        state.rebuildOffers(offers, () -> {
            order.add("accept");
            assertEquals(List.of("a"), state.acceptance().poll(pool));
            assertTrue(state.board().arbitrate("a", "p").accepted());
        });
        assertEquals(List.of("accept", "rewrite"), order);
        assertSame(offers, rewritten.get(0), "the caller's pre-acceptance offer selection is retained");
        assertEquals(List.of("a", "b"), rewritten.get(0).stream().map(CoopMissionBoardSync.Entry::missionId).toList());
        assertTrue(state.acceptance().poll(pool).isEmpty(), "bulk removals must only establish a new baseline");
    }

    @Test void failedAcceptanceDoesNotRewriteOrSilentlyRebaseline() {
        var pool = new Pool(); var writes = new ArrayList<String>();
        var state = new CoopBarMissionSession(offers -> writes.add("unexpected"));
        state.acceptance().poll(pool); pool.ids = List.of("a");
        assertThrows(IllegalStateException.class, () -> state.rebuildOffers(List.of(), () -> {
            throw new IllegalStateException("injected acceptance failure");
        }));
        assertTrue(writes.isEmpty()); assertEquals(List.of("b"), state.acceptance().poll(pool));
    }

    @Test void failedNativeRewriteDoesNotRebaselineBeforeTheFailure() {
        var pool = new Pool();
        var state = new CoopBarMissionSession(offers -> { throw new IllegalStateException("injected native writer failure"); });
        state.acceptance().poll(pool); pool.ids = List.of("a");
        assertThrows(IllegalStateException.class, () -> state.rebuildOffers(List.of(), () -> {}));
        assertEquals(List.of("b"), state.acceptance().poll(pool));
    }

    @Test void registrationRearmsCaptureAndAcceptanceWithoutForgettingClaims() {
        var pool = new Pool(); var state = new CoopBarMissionSession(offers -> {});
        var board = state.board(); board.applySnapshot(List.of(offer("a")));
        assertTrue(board.arbitrate("a", "p").accepted());
        var entries = List.of(offer("a")); assertTrue(state.capture().markChanged(entries, 7));
        assertFalse(state.capture().markChanged(entries, 7));
        state.acceptance().poll(pool); pool.ids = List.of();
        state.resetPoolForRegistration();
        assertSame(board, state.board()); assertEquals("p", board.claimHolder("a"));
        assertTrue(state.capture().markChanged(entries, 7)); assertTrue(state.acceptance().poll(pool).isEmpty());
    }

    @Test void forcedResendRetainsPendingAcceptanceAndMissionClaims() {
        var pool = new Pool(); var state = new CoopBarMissionSession(offers -> {});
        state.board().applySnapshot(List.of(offer("a"))); state.board().arbitrate("a", "p");
        var entries = List.of(offer("a")); state.capture().markChanged(entries, 7);
        state.acceptance().poll(pool); pool.ids = List.of("b");
        state.forceResendPool();
        assertTrue(state.capture().markChanged(entries, 7));
        assertEquals(List.of("a"), state.acceptance().poll(pool));
        assertEquals("p", state.board().claimHolder("a"));
    }

    @Test void stagedFullResetAllowsTheSameRuntimeToServeAnotherSession() {
        var state = new CoopBarMissionSession(offers -> {}); var board = state.board();
        var capture = state.capture(); var acceptance = state.acceptance();
        board.applySnapshot(List.of(offer("a"))); board.arbitrate("a", "old");
        state.resetPoolForTeardown();
        assertEquals("old", board.claimHolder("a"), "the later claim-clear phase has not run yet");
        state.clearClaimsForSessionEnd();
        assertNull(board.claimHolder("a")); assertTrue(board.pool().isEmpty());
        state.resetPoolForRegistration(); board.applySnapshot(List.of(offer("a")));
        assertTrue(board.arbitrate("a", "new").accepted());
        assertSame(board, state.board()); assertSame(capture, state.capture()); assertSame(acceptance, state.acceptance());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, PortsideBarEvent> handles(CoopBarMissionSession state) throws Exception {
        var probe = CoopBarAcceptanceWatcher.class.getDeclaredField("engineProbe"); probe.setAccessible(true);
        var engine = probe.get(state.acceptance());
        var handles = engine.getClass().getDeclaredField("rollbackHandles"); handles.setAccessible(true);
        return (Map<String, PortsideBarEvent>) handles.get(engine);
    }

    @Test void rewardObserverReplacementAndConfigurationSurviveSessionReset() throws Exception {
        var old = Global.getSettings();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            var state = new CoopBarMissionSession(offers -> {}); var observed = new ArrayList<String>();
            var handle = new HubMissionBarEventWrapper("a"); handles(state).put("a", handle);
            state.setAcceptedObserver(mission -> observed.add("first")); state.observeAcceptedMission("a");
            state.setAcceptedObserver(mission -> { throw new IllegalStateException("injected observer failure"); });
            assertDoesNotThrow(() -> state.observeAcceptedMission("a"));
            state.setAcceptedObserver(mission -> observed.add("replacement"));
            state.resetPoolForTeardown(); state.clearClaimsForSessionEnd(); state.resetPoolForRegistration();
            assertNull(state.acceptance().rollbackHandle("a")); handles(state).put("a", handle);
            state.observeAcceptedMission("a");
            assertEquals(List.of("first", "replacement"), observed);
        } finally { Global.setSettings(old); }
    }

    @Test void poolAndBountyClocksRetainTheirDifferentBoundaryRules() {
        var state = new CoopBarMissionSession(offers -> {});
        assertFalse(state.poolPollDue(1999, 2000)); assertTrue(state.poolPollDue(2000, 2000));
        assertFalse(state.poolPollDue(3999, 2000)); assertTrue(state.poolPollDue(4000, 2000));
        assertFalse(state.poolPollDue(1000, 2000), "bar polling retains the original rollback suppression");
        state.forceResendPool(); assertFalse(state.poolPollDue(1999, 2000)); assertTrue(state.poolPollDue(2000, 2000));
        assertTrue(state.bountyPollDue(0)); assertFalse(state.bountyPollDue(4999)); assertTrue(state.bountyPollDue(5000));
        state.rearmBountyPoll(); assertTrue(state.bountyPollDue(0));
    }
}
