package coop.career;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CareerLongSaveTest {
    @Test void oldPaymentAndRequestLimitsDoNotPreventNewOrdersOrLoseReceipts() {
        var save = new HashMap<String, Object>();
        var oldRequests = CareerBoard.table(save, "requests");
        var oldPayments = CareerBoard.table(save, "effects");
        var oldResults = CareerBoard.table(save, "effectResults");
        for (int i = 0; i < 32768; i++) oldRequests.put("old." + i, "settled");
        for (int i = 0; i < 65536; i++) {
            oldPayments.put("agent.fee.archive." + i, "legacy effect " + i);
            oldResults.put("agent.fee.archive." + i, "APPLIED");
        }
        var transfers = new CareerTransfers(save, "H");
        assertTrue(oldPayments.get("agent.fee.archive.123").startsWith("#"));
        for (String actor : List.of("A", "B", "C")) {
            var payment = new CareerTransfers.Effect("agent.fee.current." + actor, actor, "CREDITS", "", "", -100);
            assertTrue(transfers.canQueue(payment));
            transfers.queue(payment);
            transfers.acknowledge("H", payment.id(), "APPLIED");
            assertEquals("PENDING", transfers.status(payment.id()));
            assertEquals(List.of(payment), transfers.pending(actor));
            transfers.acknowledge(actor, payment.id(), "APPLIED");
            assertEquals("APPLIED", transfers.status(payment.id()));
            var reopened = new CareerTransfers(save, "H");
            reopened.queue(payment);
            assertTrue(reopened.isQueued(payment.id()));
            assertTrue(reopened.pending(actor).isEmpty());
            assertFalse(reopened.canQueue(new CareerTransfers.Effect(payment.id(), actor, "CREDITS", "", "", -200)));
        }
        var calls = new AtomicInteger();
        var board = new CareerBoard(save, new CareerBoard.Actions() {
            @Override public List<CareerBoard.Card> view(String actor) {
                return List.of(CareerBoard.Card.of("operation", 1, "Operation", "", actor, "", "OPEN", "v1",
                        List.of(new CareerBoard.Choice("OK", "Confirm"))));
            }
            @Override public String execute(String actor, CareerBoard.Card card, String option) {
                calls.incrementAndGet();
                return actor;
            }
        });
        for (String actor : List.of("H", "A", "B", "C")) {
            var card = board.view(actor).get(0);
            assertEquals(actor, board.apply(actor, "new", card.id(), card.revision(), "OK"));
            assertEquals(actor, board.apply(actor, "new", card.id(), card.revision(), "OK"));
        }
        assertEquals(4, calls.get());
    }
}
