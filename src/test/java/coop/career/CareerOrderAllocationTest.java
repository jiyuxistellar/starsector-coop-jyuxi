package coop.career;

import coop.compat.CoopNexCommandLedger;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CareerOrderAllocationTest {
    @Test
    void creatorCanFundShipForAnotherPlayerWithNoSecondRecipient() {
        var f = new Fixture("SHIP", 1, Map.of("B", 1));
        assertThrows(IllegalArgumentException.class,
                () -> f.orders.open("yard", "SHIP", "ship", "Hull", 2, 1_000_000, "A", Map.of("A", 1, "B", 1), 0));
        f.fund();
        f.ready();
        assertEquals(1, f.builds);
        assertEquals("A", f.order().creator());
        assertEquals(Map.of("B", 1), f.order().allocations());
        assertFalse(f.order().canClaim("A"));
        f.orders.collect(f.order(), "A");
        f.advance();
        assertTrue(f.transfers.pending("A").isEmpty());

        f.orders.collect(f.order(), "B");
        f.reload();
        f.advance();
        var ship = f.only("B", "SHIP", 1);
        assertEquals("native-member", ship.item());
        f.transfers.acknowledge("A", ship.id(), "APPLIED");
        f.advance();
        assertEquals(ship, f.only("B", "SHIP", 1));
        f.ack(ship, "APPLIED");
        f.reload();
        f.advance();
        assertEquals("已交付", f.order().state());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertEquals(1, f.builds);
    }

    @Test
    void partialDeliverySurvivesReloadAndOfflineRecipient() {
        var f = new Fixture("FIGHTER", 7, Map.of("B", 2, "C", 5));
        f.fund();
        f.ready();

        f.orders.collect(f.order(), "B");
        f.advance();
        var b = f.only("B", "FIGHTER", 2);
        f.ack(b, "APPLIED");
        f.reload();
        f.advance();
        assertEquals("APPLIED", f.orders.receipt(f.order(), "B"));
        assertTrue(f.order().canClaim("C"));
        assertTrue(f.transfers.pending("C").isEmpty());

        f.orders.collect(f.order(), "C");
        f.advance();
        var c = f.only("C", "FIGHTER", 5);
        assertNotEquals(b.id(), c.id());
        f.reload();
        f.advance();
        assertEquals(c, f.only("C", "FIGHTER", 5));
        assertTrue(f.transfers.pending("B").isEmpty());
        f.ack(c, "APPLIED");
        f.advance();
        assertEquals("已交付", f.order().state());
        assertEquals(1, f.builds);
    }

    @Test
    void creatorCancellationReturnsOnlyActuallyDebitedAmountsToOriginalPayers() {
        var f = new Fixture("WEAPON", 2, Map.of("C", 2));
        assertTrue(f.orders.pledge(f.order(), "A", 600_000));
        assertTrue(f.orders.pledge(f.order(), "B", 400_000));
        f.advance();
        f.ack(f.only("A", "CREDITS", -600_000), "APPLIED");
        f.ack(f.only("B", "CREDITS", -400_000), "APPLIED");
        f.orders.cancel(f.order(), "C");
        assertEquals("认购中", f.order().state());
        f.orders.cancel(f.order(), "A");
        f.reload();
        f.advance();
        var refundA = f.only("A", "CREDITS", 600_000);
        var refundB = f.only("B", "CREDITS", 400_000);
        assertEquals(new CareerOrders.Payment(600_000, 600_000, 600_000, 0), f.orders.payment(f.order(), "A"));
        assertTrue(f.transfers.pending("C").isEmpty());

        f.ack(refundA, "APPLIED");
        f.ack(refundB, "APPLIED");
        f.reload();
        f.advance();
        assertEquals("已退款", f.order().state());
        assertEquals(new CareerOrders.Payment(400_000, 400_000, 0, 400_000), f.orders.payment(f.order(), "B"));
        assertEquals(0, f.builds);
    }

    @Test
    void unresolvedContributorDoesNotBlockKnownPayerRefund() {
        var f = new Fixture("SHIP", 1, Map.of("B", 1));
        assertTrue(f.orders.pledge(f.order(), "A", 600_000));
        assertTrue(f.orders.pledge(f.order(), "B", 400_000));
        f.advance();
        f.ack(f.only("A", "CREDITS", -600_000), "APPLIED");
        f.ack(f.only("B", "CREDITS", -400_000), "REVIEW");
        f.advance();
        f.advance();
        f.ack(f.only("A", "CREDITS", 600_000), "APPLIED");
        f.advance();
        assertEquals("须核对扣款", f.order().state());
        assertEquals(600_000, f.orders.payment(f.order(), "A").refunded());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertEquals(0, f.builds);
    }

    @Test
    void pendingLegacyDeliveryDoesNotMintANewReceipt() {
        var f = new Fixture("SHIP", 1, Map.of("B", 1));
        var old = new LinkedHashMap<>(f.order().wire());
        old.remove("creator");
        old.remove("allocations");
        old.remove("claims");
        old.put("recipient", "B");
        old.put("state", "交付中");
        old.put("member", "old-member");
        old.put("ship", "old-manifest");
        CareerBoard.table(f.save, "orders").put(f.id, CoopNexCommandLedger.json(old));
        var legacyEffect = new CareerTransfers.Effect(f.id + ".delivery", "B", "SHIP",
                "old-member", "old-manifest", 1);
        f.transfers.queue(legacyEffect);

        f.reload();
        f.advance();
        assertEquals(legacyEffect, f.only("B", "SHIP", 1));
        f.ack(legacyEffect, "APPLIED");
        f.advance();
        assertEquals("已交付", f.order().state());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertEquals(0, f.builds);
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final String id;
        CareerOrders orders;
        CareerTransfers transfers;
        long now = 1;
        int builds;
        final CareerOrders.Yard yard = new CareerOrders.Yard() {
            @Override public CareerOrders.Manifest produce(CareerOrders.Order order) {
                builds++;
                return "SHIP".equals(order.type())
                        ? new CareerOrders.Manifest("native-member", "native-serialized-ship")
                        : new CareerOrders.Manifest("", "");
            }
            @Override public boolean ready(long start) {
                return now - start >= 60;
            }
        };

        Fixture(String type, int units, Map<String, Integer> allocation) {
            reload();
            id = orders.open("yard", type, "item", "Lot", units, 1_000_000, "A", allocation, now).id();
        }
        void reload() {
            transfers = new CareerTransfers(save, "same-campaign");
            orders = new CareerOrders(save, transfers);
        }
        CareerOrders.Order order() {
            return orders.get(id);
        }
        void advance() {
            orders.advance(++now, yard);
        }
        CareerTransfers.Effect only(String player, String kind, int amount) {
            List<CareerTransfers.Effect> pending = transfers.pending(player);
            assertEquals(1, pending.size());
            var effect = pending.get(0);
            assertEquals(kind, effect.kind());
            assertEquals(amount, effect.quantity());
            return effect;
        }
        void ack(CareerTransfers.Effect effect, String result) {
            transfers.acknowledge(effect.player(), effect.id(), result);
        }
        void fund() {
            var initial = order();
            assertTrue(orders.pledge(initial, "A", 600_000));
            assertFalse(orders.pledge(initial, "B", 400_000));
            assertTrue(orders.pledge(order(), "B", 400_000));
            advance();
            ack(only("A", "CREDITS", -600_000), "APPLIED");
            ack(only("B", "CREDITS", -400_000), "APPLIED");
            reload();
            advance();
            assertEquals("生产中", order().state());
        }

        void ready() {
            advance();
            assertEquals("生产中", order().state());
            now += 60;
            reload();
            advance();
            assertEquals("待领取", order().state());
        }
    }
}
