package coop.career;

import coop.testing.ApiProxies;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

import static coop.career.NativeDiktatDialogue.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatDialogueTest {
    private final HashMap<String, Object> saved = new HashMap<>();
    private final NativeDiktatDialogue.Contact owner = new Contact("A", "lions-guard", "officer", "recovered-zig");

    @Test void onlyCorrectStockPhaseAndProvenCustodyExposeAnAcceptance() {
        var memory = ApiProxies.memory(saved);
        var hub = read(memory, owner);
        assertEquals(List.of(COMPENSATION), choices(hub, "", false));
        assertEquals(List.of(COMMISSION, COMPENSATION, DIRECT_ACCEPT), choices(hub, "contract-a", true));
        assertEquals(Acceptance.DIRECT, hub.acceptance(DIRECT_ACCEPT, "contract-a", true));
        assertNull(hub.acceptance(COMMISSION_ACCEPT, "contract-a", true));
        assertNull(hub.acceptance(AFTER_RESIGNATION_ACCEPT, "", true));
        assertNull(select(memory, hub, COMMISSION, ""));
        assertFalse(hub.finalRefusal(FINAL_REFUSE));

        var discussion = select(memory, hub, COMMISSION, "contract-a");
        assertNotNull(discussion);
        assertEquals(List.of(COMMISSION_REFUSE, COMMISSION_COMPENSATION), choices(discussion, "contract-a", false));
        assertEquals(List.of(COMMISSION_REFUSE, COMMISSION_COMPENSATION, COMMISSION_ACCEPT), choices(discussion, "contract-a", true));
        assertTrue(choices(discussion, "contract-b", true).isEmpty());
        assertNull(discussion.acceptance(DIRECT_ACCEPT, "contract-a", true));
        assertEquals(Acceptance.COMMISSIONED, discussion.acceptance(COMMISSION_ACCEPT, "contract-a", true));
        assertNull(select(memory, hub, COMPENSATION, "contract-a"));
        assertNull(read(memory, new Contact("B", "lions-guard", "officer", "recovered-zig")));
        assertNull(read(memory, new Contact("A", "lions-guard", "different-officer", "recovered-zig")));
        assertNull(read(memory, new Contact("A", "lions-guard", "officer", "other-member")));
    }

    @Test void ordinaryCompensationNeverResignsAnActiveCommission() {
        var memory = ApiProxies.memory(saved);
        var noPayment = select(memory, read(memory, owner), COMPENSATION, "contract-a");
        assertNotNull(noPayment);
        assertEquals(Phase.COMPENSATION, noPayment.phase());
        assertEquals(List.of(FINAL_REFUSE), choices(noPayment, "contract-a", false));
        assertEquals(List.of(FINAL_REFUSE, DIRECT_ACCEPT), choices(noPayment, "contract-a", true));
        assertTrue(noPayment.finalRefusal(FINAL_REFUSE));
        assertNull(select(memory, noPayment, COMMISSION_REFUSE, "contract-a"));
        assertNull(confirmResignation(memory, noPayment, "contract-a", true));
        assertTrue(close(memory, noPayment));
        assertFalse(close(memory, noPayment));
        assertTrue(choices(read(memory, owner), "contract-a", true).isEmpty());
    }

    @Test void bothCommissionRefusalOptionsWaitForTheExactAcknowledgedResignationAcrossReload() {
        for (var option : List.of(COMMISSION_REFUSE, COMMISSION_COMPENSATION)) {
            var gameSave = new HashMap<String, Object>();
            var memory = ApiProxies.memory(gameSave);
            var discussion = select(memory, read(memory, owner), COMMISSION, "contract-a");
            assertNull(select(memory, discussion, option, "contract-b"));
            var pending = select(memory, discussion, option, "contract-a");
            assertNotNull(pending);
            assertEquals(option, pending.resignationOption());
            assertEquals(Phase.RESIGNING, pending.phase());
            assertTrue(choices(pending, "", true).isEmpty());
            assertNull(select(memory, discussion, option, "contract-a"));
            assertNull(confirmResignation(memory, pending, "contract-a", false));
            assertNull(confirmResignation(memory, pending, "contract-b", true));

            var loaded = ApiProxies.memory(new HashMap<>(gameSave));
            assertEquals(pending, read(loaded, owner));
            var ultimatum = confirmResignation(loaded, pending, "contract-a", true);
            assertNotNull(ultimatum);
            assertEquals(Phase.ULTIMATUM, ultimatum.phase());
            assertNull(confirmResignation(loaded, pending, "contract-a", true));
            assertEquals(ultimatum, confirmResignation(loaded, read(loaded, owner), "contract-a", true));
            assertNull(confirmResignation(loaded, read(loaded, owner), "contract-b", true));
            assertEquals(List.of(FINAL_REFUSE), choices(ultimatum, "", false));
            assertEquals(List.of(FINAL_REFUSE, AFTER_RESIGNATION_ACCEPT), choices(ultimatum, "", true));
            assertEquals(List.of(FINAL_REFUSE), choices(ultimatum, "new-contract", true));
            assertTrue(ultimatum.finalRefusal(FINAL_REFUSE));
            assertEquals(Acceptance.AFTER_RESIGNATION, ultimatum.acceptance(AFTER_RESIGNATION_ACCEPT, "", true));
            assertNull(ultimatum.acceptance(COMMISSION_ACCEPT, "", true));
            assertNull(ultimatum.acceptance(DIRECT_ACCEPT, "", true));
        }
    }

    private static List<String> choices(Scene scene, String contract, boolean custody) {
        return scene.options(contract, custody).stream().map(CareerBoard.Choice::id).toList();
    }
}
