package coop.campaign;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopCampaignMarketSession307Test {
    record Tx(String market, int sequence) { }
    private CoopCampaignMarketSession<Tx> session() {
        return new CoopCampaignMarketSession<>(Tx::market, 256, 512);
    }

    @Test void boundedHoldRetainsOrderAndMatchesBothCurrentAndRebuiltMarketIds() {
        var state = session();
        for (int n = 0; n < 257; n++) state.hold(new Tx(n == 5 ? "other" : n % 2 == 0 ? "old" : "new", n));
        var ready = state.takeHeldFor("new", "old");
        assertEquals(255, ready.size());
        assertEquals(0, ready.get(0).sequence());
        assertEquals(255, ready.get(ready.size() - 1).sequence());
        assertTrue(ready.stream().noneMatch(tx -> tx.sequence() == 5 || tx.sequence() == 256));
        assertEquals(List.of(new Tx("other", 5)), state.takeHeldFor("other", null));
        state.hold(new Tx("new", 300));
        assertEquals(List.of(new Tx("new", 300)), state.takeHeldFor("new", null));
    }

    @Test void matchingBatchIsRemovedBeforeCallersCanReholdIt() {
        var state = session();
        state.hold(new Tx("old", 1)); state.hold(new Tx("other", 2)); state.hold(new Tx("new", 3));
        var batch = state.takeHeldFor("new", "old");
        assertEquals(List.of(new Tx("old", 1), new Tx("new", 3)), batch);
        for (Tx tx : batch) state.hold(new Tx("new", tx.sequence()));
        assertEquals(List.of(new Tx("new", 1), new Tx("new", 3)), state.takeHeldFor("new", null));
        assertEquals(List.of(new Tx("other", 2)), state.takeHeldFor("other", null));
    }

    @Test void transactionDedupKeepsOneGlobalFifoWindowWithSenderIsolation() {
        var state = session();
        assertTrue(state.recordApplied("a", 1)); assertTrue(state.recordApplied("b", 1));
        for (int n = 0; n < 510; n++) assertTrue(state.recordApplied("fill", n));
        assertFalse(state.recordApplied("a", 1), "a duplicate does not refresh its insertion position");
        assertTrue(state.recordApplied("fill", 510));
        assertTrue(state.recordApplied("a", 1), "the oldest key expires after 512 distinct transactions");
    }

    @Test void unstampedTransactionsKeepTheExistingEmptySenderKey() {
        var state = session();
        assertTrue(state.recordApplied(null, 7));
        assertFalse(state.recordApplied("", 7));
        assertTrue(state.recordApplied("a", 7));
    }

    @Test void unlockFlushRemovesOnlyAttemptedEntriesWhenSendingFails() {
        var state = session(); var delivered = new ArrayList<String>();
        state.noteUnlock("waiting"); state.noteUnlock("fails"); state.noteUnlock("later");
        assertThrows(IllegalStateException.class, () -> state.flushUnlocks("waiting"::equals, id -> {
            delivered.add(id); throw new IllegalStateException("injected send failure");
        }));
        assertEquals(List.of("fails"), delivered);
        state.flushUnlocks(id -> false, delivered::add);
        assertEquals(List.of("fails", "waiting", "later"), delivered,
                "the attempted report stays consumed; unattempted and deferred reports remain in order");
    }

    @Test void stagedTeardownClearsTrafficAndStateWithoutDiscardingMappingsEarlyOrClosingOwner() {
        var state = session(); var sync = state.sync(); var ids = state.ids(); var gate = state.gate();
        assertTrue(ids.learn("host", "local"));
        state.hold(new Tx("local", 1)); state.noteUnlock("local");
        state.openedFor("local"); state.recordApplied("p", 1);
        state.putHireBaseline("local", Map.of("officer", CoopMarketSync.ItemKind.OFFICER));
        sync.applySnapshot("local", "storage", List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY, "ore", 4, 0)));
        state.reportAndClearUnflushed();
        assertTrue(state.takeHeldFor("local", null).isEmpty());
        state.flushUnlocks(id -> { fail("reported traffic must have been cleared"); return false; }, id -> fail());
        assertEquals("host", ids.toWire("local"));
        state.resetMarketState();
        assertSame(sync, state.sync()); assertSame(ids, state.ids()); assertSame(gate, state.gate());
        assertEquals("host", ids.toWire("local"), "narrow state reset does not remove base mappings");
        assertNull(state.openRequestedFor()); assertNull(state.hireBaseline("local"));
        assertTrue(sync.contents("local", "storage").isEmpty()); assertTrue(state.recordApplied("p", 1));
        state.clearMappings(); assertEquals("local", ids.toWire("local"));
        state.hold(new Tx("local", 2)); state.openedFor("local");
        assertEquals(List.of(new Tx("local", 2)), state.takeHeldFor("local", null));
        assertEquals("local", state.openRequestedFor());
    }

    @Test void nativeOptionsAreRestoredWhileTheOriginalGateIsStillPresent() {
        var state = session(); var restored = new ArrayList<String>();
        state.gate().onOpenRequested("market", 100);
        state.releaseGateForTeardown(() -> restored.add(state.gate().pendingMarketId()));
        assertEquals(List.of("market"), restored); assertNull(state.gate().pendingMarketId());
        state.releaseGateForTeardown(() -> fail("an absent gate must not invoke native UI"));
    }

    @Test void failedNativeRestorationDoesNotForgetTheGateBeforeRetry() {
        var state = session(); state.gate().onOpenRequested("market", 100);
        assertThrows(IllegalStateException.class, () -> state.releaseGateForTeardown(() -> {
            throw new IllegalStateException("injected restore failure");
        }));
        assertEquals("market", state.gate().pendingMarketId());
        state.releaseGateForTeardown(() -> {}); assertNull(state.gate().pendingMarketId());
    }
}
