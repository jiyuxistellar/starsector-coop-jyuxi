package coop.career;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.io.IOException;

import static coop.career.NativeDiktatHandoverLedger.Choice.COMMISSIONED;
import static coop.career.NativeDiktatHandoverLedger.Choice.DIRECT;
import static coop.career.NativeDiktatHandoverLedger.Stage.CANCELLED;
import static coop.career.NativeDiktatHandoverLedger.Stage.COMMITTED;
import static coop.career.NativeDiktatHandoverLedger.Stage.COMMITTING;
import static coop.career.NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED;
import static coop.career.NativeDiktatHandoverLedger.Stage.OWNER_AUTHORIZED;
import static coop.career.NativeDiktatHandoverLedger.Stage.OWNER_TERMINAL;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatHandoverLedgerTest {
    private static final String CAMPAIGN = "campaign";

    @Test void readsLatestDecisionAfterReopenAndCannotRollbackHalfAppliedHandover() {
        var save = new LinkedHashMap<String, Object>();
        var host = new NativeDiktatHandoverLedger(save, CAMPAIGN);
        var offer = offer("first", "guest", "patrol", "ziggurat");
        var escrow = NativeDiktatHandoverLedger.Escrow.capture(offer, "ship-proof");
        assertTrue(host.offer(offer));
        assertFalse(host.beginCommit("guest", escrow));
        assertFalse(host.escrow("guest", escrow));
        assertTrue(host.approve("guest", escrow));
        assertFalse(host.beginCommit("guest", escrow));
        assertTrue(host.escrow("guest", escrow));
        assertTrue(host.beginCommit("guest", escrow));
        var reopened = new NativeDiktatHandoverLedger(save, CAMPAIGN);
        assertEquals(COMMITTING, reopened.entry("guest", "first").stage());
        assertFalse(reopened.cancel("guest", "first"));
        assertTrue(reopened.escrow("guest", NativeDiktatHandoverLedger.Escrow.read(escrow.wire())));
        assertTrue(reopened.committed("guest", escrow));
        assertTrue(reopened.committed("guest", escrow));
        assertEquals(COMMITTED, host.entry("guest", "first").stage());
        assertFalse(host.beginCommit("guest", escrow));
        assertNull(new NativeDiktatHandoverLedger(save, "different-campaign").entry("guest", "first"));
    }

    @Test void awaitingNativeCaptainAssignmentSurvivesOlderRoomSaveWithoutHoldingFleetOrDetachingHull() {
        var disk = new MemoryStore();
        var host = durable(new LinkedHashMap<>(), disk, "host");
        var offer = offer("shift","guest","patrol","ziggurat");
        assertTrue(host.offer(offer));
        var former = NativeDiktatHandoverLedger.Escrow.capture(offer, "original-person-at-helm");
        assertFalse(host.awaitCaptain("observer",offer));
        assertTrue(host.awaitCaptain("guest",offer));
        assertFalse(host.holds("patrol"));
        assertFalse(host.escrow("guest",former));
        var resumed = durable(new LinkedHashMap<>(), disk, "host");
        assertEquals(NativeDiktatHandoverLedger.Stage.AWAITING_CAPTAIN,resumed.entry("guest","shift").stage());
        assertNull(resumed.entry("guest","shift").escrow());
        var now = NativeDiktatHandoverLedger.Escrow.capture(offer,"vacant-command-berth");
        assertTrue(resumed.approve("guest",now));
        assertTrue(resumed.holds("patrol"));
        assertFalse(resumed.escrow("guest",former));
        assertFalse(resumed.awaitCaptain("guest",offer));
        assertTrue(resumed.escrow("guest",now));
        assertTrue(resumed.beginCommit("guest",now));
        assertTrue(resumed.committed("guest",now));
    }

    @Test void refusesForgedSenderChangedConditionAndCompetingOffer() {
        var host = new NativeDiktatHandoverLedger(new LinkedHashMap<>(), CAMPAIGN);
        var offer = offer("first", "guest", "patrol", "ziggurat");
        assertTrue(host.offer(offer));
        assertFalse(host.offer(offer("new", "guest", "another-patrol", "ziggurat")));
        assertFalse(host.offer(offer("new", "other", "patrol", "other-hull")));
        var escrow = NativeDiktatHandoverLedger.Escrow.capture(offer, "first-proof");
        var replacement = NativeDiktatHandoverLedger.Escrow.capture(offer, "changed-proof");
        assertFalse(host.approve("other", escrow));
        assertFalse(host.cancel("other", "first"));
        var changed = new NativeDiktatHandoverLedger.Offer("first", "guest", "patrol", "commander", "ziggurat", COMMISSIONED);
        assertFalse(host.approve("guest", NativeDiktatHandoverLedger.Escrow.capture(changed, "first-proof")));
        assertTrue(host.approve("guest", escrow));
        assertTrue(host.escrow("guest", escrow));
        assertFalse(host.escrow("guest", replacement));
        assertFalse(host.beginCommit("guest", replacement));
        assertTrue(host.cancel("guest", "first"));
        assertEquals(CANCELLED, host.entry("guest", "first").stage());
        assertFalse(host.beginCommit("guest", escrow));
        assertFalse(host.offer(offer));
        assertTrue(host.offer(offer("new", "guest", "patrol", "ziggurat")));
    }

    @Test void rejectsCorruptedOrOversizeConditionPayloads() {
        var offer = offer("first", "guest", "patrol", "ziggurat");
        var escrow = NativeDiktatHandoverLedger.Escrow.capture(offer, "actual-contents");
        Map<String, Object> forged = new LinkedHashMap<>(escrow.wire());
        forged.put("condition", "corrupt-contents");
        assertThrows(IllegalArgumentException.class, () -> NativeDiktatHandoverLedger.Escrow.read(forged));
        assertThrows(IllegalArgumentException.class,
                () -> NativeDiktatHandoverLedger.Escrow.capture(offer, "船".repeat(20_000)));
    }

    @Test void olderHostSaveKeepsDurableDecisionButReappliesItsNativeCommit() {
        var store = new MemoryStore();
        var save = new LinkedHashMap<String, Object>();
        var host = durable(save, store, "host");
        var offer = offer("transfer", "guest", "patrol", "ziggurat");
        var proof = NativeDiktatHandoverLedger.Escrow.capture(offer, "owned-hull");
        assertTrue(host.offer(offer));
        assertTrue(host.approve("guest", proof));
        var earlier = new LinkedHashMap<String, Object>();
        assertTrue(host.escrow("guest", proof));
        assertTrue(host.beginCommit("guest", proof));
        assertTrue(host.committed("guest", proof));
        assertNull(durable(earlier, store, "other-host").entry("guest", "transfer"));
        var restored = durable(earlier, store, "host");
        assertEquals(COMMITTING, restored.entry("guest", "transfer").stage());
        assertFalse(restored.cancel("guest", "transfer"));
        assertEquals(proof, restored.entry("guest", "transfer").escrow());
        assertTrue(restored.beginCommit("guest", proof));
        assertTrue(restored.committed("guest", proof));
        assertEquals(COMMITTED, durable(earlier, store, "host").entry("guest", "transfer").stage());
    }

    @Test void durableCancellationCannotBeReopenedByOldHostAndUncertainWritePublishesNoDecision() {
        var store = new MemoryStore();
        var save = new LinkedHashMap<String, Object>();
        var host = durable(save, store, "host");
        var offer = offer("transfer", "guest", "patrol", "ziggurat");
        var proof = NativeDiktatHandoverLedger.Escrow.capture(offer, "owned-hull");
        assertTrue(host.offer(offer));
        assertTrue(host.approve("guest", proof));
        assertTrue(host.cancel("guest", "transfer"));
        var oldHost = durable(new LinkedHashMap<>(), store, "host");
        assertEquals(CANCELLED, oldHost.entry("guest", "transfer").stage());
        assertFalse(oldHost.approve("guest", proof));
        assertFalse(oldHost.escrow("guest", proof));
        store.fail = true;
        assertFalse(oldHost.offer(offer("replacement", "guest", "patrol", "ziggurat")));
        assertTrue(oldHost.decisions("guest").isEmpty());
        store.fail = false;
        store.files.replaceAll((file, previous) -> "broken");
        var uncertain = durable(new LinkedHashMap<>(), store, "host");
        assertNull(uncertain.entry("guest", "transfer"));
        assertFalse(uncertain.offer(offer("replacement", "guest", "patrol", "ziggurat")));
    }

    @Test void ownerLocalCustodyBindsExactlyOneTerminalAndSurvivesOlderHostSave() {
        var store = new MemoryStore();
        var host = durable(new LinkedHashMap<>(), store, "host");
        var offer = offer("transfer", "guest", "patrol", "ziggurat");
        var proof = NativeDiktatHandoverLedger.Escrow.capture(offer, "original-ship");
        var route = new NativeDiktatRecipientRoute("sindria", "sindria", "askonia",
                new NativeKantaParley.Contact("commander", "", "", "MALE", "sindrian_diktat", "", "", ""));
        var reached = new NativeDiktatHandoverLedger.OwnerTerminal("REACHED_DESTINATION", "sindria");
        var destroyed = new NativeDiktatHandoverLedger.OwnerTerminal("DESTROYED_BY_BATTLE", "");
        assertTrue(host.offer(offer));
        assertTrue(host.approve("guest", proof, route));
        assertTrue(host.escrow("guest", proof));
        assertNull(host.authorizeOwner("other", proof, route));
        assertEquals(OWNER_AUTHORIZED, host.authorizeOwner("guest", proof, route).stage());
        assertTrue(host.holds("patrol"));
        assertFalse(host.cancel("guest", "transfer"));
        assertFalse(host.beginCommit("guest", proof));
        assertNull(host.ownerTerminal("guest", proof, reached));
        assertEquals(OWNER_ATTACHED, host.ownerAttached("guest", proof).stage());
        assertNull(host.ownerTerminal("guest", proof,
                new NativeDiktatHandoverLedger.OwnerTerminal("REACHED_DESTINATION", "other-market")));
        assertEquals(OWNER_TERMINAL, host.ownerTerminal("guest", proof, reached).stage());
        assertNull(host.ownerTerminal("guest", proof, destroyed));
        assertTrue(host.committed("guest", proof));
        assertFalse(host.holds("patrol"));
        var restored = durable(new LinkedHashMap<>(), store, "host");
        var terminal = restored.entry("guest", offer.token());
        assertEquals(OWNER_TERMINAL, terminal.stage());
        assertEquals(reached, terminal.ownerTerminal());
        assertEquals(route, terminal.ownerRoute());
        assertTrue(restored.holds("patrol"));
        assertFalse(restored.cancel("guest", "transfer"));
        assertTrue(restored.committed("guest", proof));
        assertEquals(COMMITTED, restored.entry("guest", offer.token()).stage());
    }

    private static NativeDiktatHandoverLedger durable(Map<String, Object> save, MemoryStore store, String authority) {
        return new NativeDiktatHandoverLedger(save, CAMPAIGN + "/" + authority, new NativeDiktatCommitJournal(store, CAMPAIGN, authority));
    }

    private static final class MemoryStore implements NativeDiktatCommitJournal.Store {
        final Map<String, String> files = new LinkedHashMap<>();
        boolean fail;
        @Override public String read(String file) { return files.get(file); }
        @Override public void write(String file, String body) throws IOException {
            if (fail) throw new IOException("indeterminate save IO");
            files.put(file, body);
        }
    }

    private static NativeDiktatHandoverLedger.Offer offer(String token, String owner, String patrol, String member) {
        return new NativeDiktatHandoverLedger.Offer(token, owner, patrol, "commander", member, DIRECT);
    }
}
