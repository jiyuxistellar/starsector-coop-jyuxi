package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrisisRefundReceiptTest {
    private static final String OWNER = "player-a";
    private static final String WRONG_PLAYER = "player-b";
    private static final String EXPEDITION = "expedition-one";
    private static final int COST = 50_000;
    private static final String PREFIX = "crisis." + EXPEDITION;

    @Test
    void expiredBribeWaitsForBothOwnerRefundReceiptsAcrossReload() {
        Fixture f = new Fixture();
        f.inFlightDebits("APPLIED", "APPLIED");
        f.advance();

        assertEquals("REFUND", f.state());
        var refunds = f.pending();
        assertEquals(Set.of(f.effect("refundCredits", "CREDITS", COST), f.effect("refundPoint", "STORY", 1)), refunds);
        assertTrue(f.transfers.pending(WRONG_PLAYER).isEmpty());

        f.transfers.acknowledge(WRONG_PLAYER, PREFIX + ".refundCredits", "APPLIED");
        f.advance();
        assertEquals(refunds, f.pending());
        f.acknowledge("refundCredits", "APPLIED");
        f.reload();
        f.advance();
        assertEquals("REFUND", f.state());
        assertEquals(Set.of(f.effect("refundPoint", "STORY", 1)), f.pending());

        f.acknowledge("refundPoint", "APPLIED");
        f.advance();
        f.reload();
        f.advance();
        assertEquals("REFUNDED", f.state());
        assertTrue(f.pending().isEmpty());
        assertEquals(4, CareerBoard.table(f.save, "effects").size());
    }

    @Test
    void previousSaveReopensUnconfirmedRefundAndKeepsItsOriginalEffect() {
        Fixture f = new Fixture();
        f.inFlightDebits("APPLIED", "REFUSED");
        var refund = f.effect("refundCredits", "CREDITS", COST);
        f.transfers.queue(refund);
        f.saveState("REFUNDED");
        f.reload();
        f.advance();

        assertEquals("REFUND", f.state());
        assertEquals(Set.of(refund), f.pending());
        f.acknowledge("refundCredits", "REFUSED");
        f.advance();
        assertEquals("REVIEW", f.state());
        assertTrue(f.pending().isEmpty());
        assertEquals(3, CareerBoard.table(f.save, "effects").size());
    }

    @Test
    void expiredBribeDoesNotSendNewDebits() {
        Fixture f = new Fixture();
        f.advance();
        assertTrue(f.pending().isEmpty());
        assertTrue(CareerBoard.table(f.save, "effects").isEmpty());
    }

    @Test
    void expiryAwaitsAQueuedDebitWithoutChargingAnUnqueuedLeg() {
        Fixture f = new Fixture();
        var debit = f.effect("credits", "CREDITS", -COST);
        f.transfers.queue(debit);
        f.advance();
        assertEquals(Set.of(debit), f.pending());

        f.acknowledge("credits", "APPLIED");
        f.advance();
        assertEquals("REFUND", f.state());
        assertEquals(Set.of(f.effect("refundCredits", "CREDITS", COST)), f.pending());
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        CareerTransfers transfers;
        CrisisActions actions;

        Fixture() {
            saveState("PAY");
            reload();
        }

        void reload() {
            var sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class}, (proxy, method, args) -> {
                        if (method.getName().equals("getPersistentData")) return save;
                        throw new AssertionError("Unexpected native operation: " + method.getName());
                    });
            transfers = new CareerTransfers(save, "refund-test");
            actions = new CrisisActions(sector, transfers);
        }

        void saveState(String state) {
            var row = Map.of("owner", OWNER, "cost", COST, "state", state);
            CareerBoard.table(save, "crisis").put(EXPEDITION, CoopNexCommandLedger.json(row));
        }

        String state() {
            return (String) CoopJson.parseObject(CareerBoard.table(save, "crisis").get(EXPEDITION)).get("state");
        }

        void inFlightDebits(String credits, String point) {
            transfers.queue(effect("credits", "CREDITS", -COST));
            transfers.queue(effect("point", "STORY", -1));
            acknowledge("credits", credits);
            acknowledge("point", point);
        }

        void acknowledge(String suffix, String state) {
            transfers.acknowledge(OWNER, PREFIX + "." + suffix, state);
        }

        CareerTransfers.Effect effect(String suffix, String kind, int quantity) {
            return new CareerTransfers.Effect(PREFIX + "." + suffix, OWNER, kind, "", "", quantity);
        }

        Set<CareerTransfers.Effect> pending() {
            return transfers.pending(OWNER).stream().collect(Collectors.toUnmodifiableSet());
        }

        void advance() {
            actions.advance(Map.of());
        }
    }
}
