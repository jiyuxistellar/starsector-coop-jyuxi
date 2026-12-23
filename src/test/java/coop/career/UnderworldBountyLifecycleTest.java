package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.Stage;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBMercUW;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBPatrol;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBTrader;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class UnderworldBountyLifecycleTest {
    @ParameterizedTest
    @EnumSource(DifficultyChoice.class)
    void barAndContactTargetsPayForTheExactFlagshipInPursuit(DifficultyChoice tier) {
        try (var world = world()) {
            var event = world.newBarEvent();
            var bar = world.east.barRequest(event, tier);
            var contact = world.west.request(DifficultyChoice.values()[(tier.ordinal() + 1) % 3]);
            assertTrue(bar.bar());
            assertFalse(contact.bar());
            assertEquals(List.of("CBTrader", "CBPatrol", "CBMercUW").get(tier.ordinal()), bar.creator());
            var barCard = world.prepare(world.east, bar);
            var contactCard = world.prepare(world.west, contact);
            world.accept(world.east, bar, barCard);
            assertFalse(world.bar.getEvents().contains(event));
            world.accept(world.west, contact, contactCard);

            finishPursuit(world, world.east);
            finishPursuit(world, world.west);
            assertEquals(Stage.COMPLETED, world.intel.stream().filter(BaseCustomBounty.class::isInstance)
                    .map(BaseCustomBounty.class::cast).filter(mission -> mission.isBarEvent()).findFirst().orElseThrow().getCurrentStage());
            var book = new CareerTransfers(world.save, "host");
            assertEquals(List.of(MilitaryContactBountyLifecycleTest.World.creditAmount(tier)), credits(book, "A"));
            assertEquals(List.of(MilitaryContactBountyLifecycleTest.World.creditAmount(contact.difficulty())), credits(book, "B"));
            assertTrue(book.pending("C").isEmpty());
            assertTrue(book.pending("host").isEmpty());
            assertEquals(0f, world.credits.get());
        }
    }

    @Test
    void originalBarEventCanOnlyBeAcceptedOnceAcrossTwoMarkets() {
        try (var world = world()) {
            var event = world.newBarEvent();
            var east = world.east.barRequest(event, DifficultyChoice.LOW);
            var west = world.west.barRequest(event, DifficultyChoice.HIGH);
            var eastCard = world.prepare(world.east, east);
            var westCard = world.prepare(world.west, west);
            world.accept(world.east, east, eastCard);
            assertFalse(world.bar.getEvents().contains(event));
            assertEquals("原版报价已变化，请刷新", world.offers.select("B", westCard, "ACCEPT_MCB"));
            world.offers.advance();
            assertTrue(CoopGuestMilitaryBounty.contracts(world.sector, "B").isEmpty());
            assertFalse(world.west.personMemory.contains(west.ref()));
            assertEquals(Set.of(eastCard.target()), world.fleets.keySet());
        }
    }

    @Test
    void originalBarEventExpiryInvalidatesAnOpenQuote() {
        try (var world = world()) {
            var event = world.newBarEvent();
            var request = world.east.barRequest(event, DifficultyChoice.NORMAL);
            var card = world.prepare(world.east, request);
            world.bar.removeEvent(event);
            assertEquals("原版报价已变化，请刷新", world.offers.select("A", card, "ACCEPT_MCB"));
            world.offers.advance();
            assertTrue(world.fleets.isEmpty());
            assertTrue(world.offers.cards("A").isEmpty());
        }
    }

    @Test
    void theNativeTradeEscortRespondsToTheContractOwnerAndAnExpiredContractDoesNotPay() {
        try (var world = world()) {
            var request = world.east.request(DifficultyChoice.LOW);
            world.accept(world.east, request, world.prepare(world.east, request));
            var mission = (BaseCustomBounty) world.east.personMemory.get(request.ref());
            assertEquals(1, mission.getTriggers().size());
            var escort = mission.getTriggers().get(0);
            assertTrue(escort.getCondition().conditionsMet());
            world.east.fleetCoordinates.set(world.hostHyperspace);
            assertFalse(escort.getCondition().conditionsMet());
            CoopGuestMirrorHandle.clearIfSame("A", world.east.actor);
            world.east.fleetCoordinates.set(world.east.coordinates);
            assertFalse(escort.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish("A", world.east.actor);
            assertTrue(escort.getCondition().conditionsMet());

            // Move away before advancing native time. The game still owns escort spawning and expiry.
            world.east.fleetCoordinates.set(world.hostHyperspace);
            mission.advance(CoopVanillaRemnantBounty.timeLimit(mission).days + 1f);
            CoopGuestMilitaryBounty.reconcile(world.sector, "host");
            assertEquals(Stage.FAILED, mission.getCurrentStage());
            assertEquals("FAILED", CoopGuestMilitaryBounty.contracts(world.sector, "A").get(0).state());
            assertTrue(credits(new CareerTransfers(world.save, "host"), "A").isEmpty());
        }
    }

    private static MilitaryContactBountyLifecycleTest.World world() {
        return new MilitaryContactBountyLifecycleTest.World("ucb", List.of(new CBTrader(), new CBPatrol(), new CBMercUW()));
    }

    private static void finishPursuit(MilitaryContactBountyLifecycleTest.World world,
            MilitaryContactBountyLifecycleTest.World.Port port) {
        String actor = port.player;
        var contract = CoopGuestMilitaryBounty.contracts(world.sector, actor).get(0);
        String opening = "opening-" + actor;
        String pursuit = "pursuit-" + actor;
        CoopEncounterRounds.seal(world.save, opening, "", actor, actor, Set.of(actor, "C"), Set.of(contract.target()));
        CoopEncounterRounds.confirmCasualties(world.save, opening, actor, contract.target(), 315, Set.of("escort"));
        CoopGuestMilitaryBounty.recordWinningCasualty(world.sector, "host", opening, actor, contract.target());
        assertEquals("ACTIVE", CoopGuestMilitaryBounty.contracts(world.sector, actor).get(0).state());
        CoopEncounterRounds.seal(world.save, pursuit, opening, actor, actor, Set.of(actor), Set.of(contract.target()));
        CoopEncounterRounds.confirmCasualties(world.save, pursuit, actor, contract.target(), 316, Set.of(contract.flagship()));
        CoopGuestMilitaryBounty.recordWinningCasualty(world.sector, "host", pursuit, actor, contract.target());
        assertTrue(credits(new CareerTransfers(world.save, "host"), actor).isEmpty());
        for (var entry : List.copyOf(world.save.entrySet())) {
            if (entry.getValue() instanceof Map<?, ?> saved) entry.setValue(new HashMap<>(saved));
        }
        CoopEncounterRounds.settleCasualtyReturn(world.save, pursuit, actor, contract.target());
        CoopGuestMilitaryBounty.confirmWinningReturn(world.sector, "host", pursuit, actor, contract.target());
        CoopGuestMilitaryBounty.reconcile(world.sector, "host");
        CoopGuestMilitaryBounty.reconcile(world.sector, "host");
        assertEquals("PAID", CoopGuestMilitaryBounty.contracts(world.sector, actor).get(0).state());
        assertEquals(pursuit, CoopGuestMilitaryBounty.contracts(world.sector, actor).get(0).round());
    }

    private static List<Integer> credits(CareerTransfers book, String actor) {
        return book.pending(actor).stream().filter(effect -> effect.kind().equals("CREDITS"))
                .map(CareerTransfers.Effect::quantity).toList();
    }
}
