package coop.career;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CareerOrderRefundTest {
    @Test
    void cancellationBeforeFirstAdvanceDoesNotDebitEitherContributor() {
        Fixture f = new Fixture();
        f.pledge("A", 600_000);
        f.pledge("B", 400_000);
        f.orders.cancel(f.order(), "B");

        f.reload();
        f.advance();

        assertEquals("已退款", f.order().state());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertTrue(f.transfers.pending("B").isEmpty());
    }

    @Test
    void cancellationRefundsAnAlreadyQueuedDebitWithoutChargingANewContributor() {
        Fixture f = new Fixture();
        f.pledge("A", 600_000);
        f.advance();
        var debit = f.onlyPending("A", -600_000);
        f.pledge("B", 400_000);
        f.orders.cancel(f.order(), "B");

        f.reload();
        f.advance();
        assertEquals("退款中", f.order().state());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertEquals(debit, f.onlyPending("A", -600_000));

        f.transfers.acknowledge("A", debit.id(), "APPLIED");
        f.advance();
        var refund = f.onlyPending("A", 600_000);
        f.reload();
        f.advance();
        assertEquals(refund, f.onlyPending("A", 600_000));
        assertEquals("退款中", f.order().state());

        f.transfers.acknowledge("A", refund.id(), "APPLIED");
        f.advance();
        assertEquals("已退款", f.order().state());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertTrue(f.transfers.pending("B").isEmpty());
    }

    @Test
    void refusalFromOneContributorRefundsTheOtherAfterReload() {
        Fixture f = new Fixture();
        f.pledge("A", 600_000);
        f.pledge("B", 400_000);
        f.advance();
        var debitA = f.onlyPending("A", -600_000);
        var debitB = f.onlyPending("B", -400_000);
        f.transfers.acknowledge("A", debitA.id(), "APPLIED");
        f.transfers.acknowledge("B", debitB.id(), "REFUSED");

        f.reload();
        f.advance();
        assertEquals("退款中", f.order().state());
        f.advance();
        var refundA = f.onlyPending("A", 600_000);
        assertTrue(f.transfers.pending("B").isEmpty());

        f.transfers.acknowledge("B", refundA.id(), "APPLIED");
        f.advance();
        assertEquals("退款中", f.order().state());
        f.transfers.acknowledge("A", refundA.id(), "APPLIED");
        f.transfers.acknowledge("A", refundA.id(), "APPLIED");
        f.reload();
        f.advance();
        assertEquals("已退款", f.order().state());
        assertTrue(f.transfers.pending("A").isEmpty());
        assertTrue(f.transfers.pending("B").isEmpty());
    }

    private static final class Fixture {
        private static final CareerOrders.Yard YARD = new CareerOrders.Yard() {
            @Override
            public CareerOrders.Manifest produce(CareerOrders.Order order) {
                throw new AssertionError("Canceled order entered native production");
            }

            @Override
            public boolean ready(long start) {
                throw new AssertionError("Canceled order entered native production");
            }
        };

        final Map<String, Object> save = new LinkedHashMap<>();
        final String id;
        CareerTransfers transfers;
        CareerOrders orders;
        long now = 1;

        Fixture() {
            reload();
            id = orders.open("yard", "SHIP", "hull", "Ship", 1, 1_000_000, "B", now).id();
        }

        void reload() {
            transfers = new CareerTransfers(save, "refund-test");
            orders = new CareerOrders(save, transfers);
        }

        CareerOrders.Order order() {
            return orders.get(id);
        }

        void pledge(String player, int amount) {
            assertTrue(orders.pledge(order(), player, amount));
        }

        void advance() {
            orders.advance(++now, YARD);
        }

        CareerTransfers.Effect onlyPending(String player, int amount) {
            List<CareerTransfers.Effect> effects = transfers.pending(player);
            assertEquals(1, effects.size());
            var effect = effects.get(0);
            assertEquals(player, effect.player());
            assertEquals("CREDITS", effect.kind());
            assertEquals(amount, effect.quantity());
            return effect;
        }
    }
}
