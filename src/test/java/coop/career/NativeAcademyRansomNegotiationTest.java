package coop.career;

import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyRansomReserved;
import com.fs.starfarer.api.util.Misc;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;

import static coop.career.NativeAcademyPurchaseLifecycleTest.has;
import static org.junit.jupiter.api.Assertions.*;

class NativeAcademyRansomNegotiationTest {
    private static final String OFFER = "MISSION_FIELD.gaRR.GO_TO_MARKET";
    private static final String DECLINE = OFFER + ".DECLINE.0";
    private static final String REPORT = "MISSION_FIELD.gaRR.RETURN_TO_ACADEMY.0";

    @ParameterizedTest @EnumSource(GARansomResearcher.Variation.class)
    void originalCaptorOffersItsOwnStoryPointRelease(GARansomResearcher.Variation variant) {
        try (var world = world(variant)) {
            var mission = accept(world, variant);
            world.visit(world.seller);
            var card = world.card(world.authority(), "A");
            assertTrue(has(card, OFFER + "." + price(mission, "costNormal")));
            assertTrue(has(card, bluff(mission, variant)), "the native story-point release must be available to the executor");
            assertTrue(has(card, DECLINE));
            assertEquals(variant == GARansomResearcher.Variation.PIRATE, has(card, opening(mission)));
            assertEquals(variant == GARansomResearcher.Variation.PIRATE, has(card, "MISSION_FIELD.RAID.RESCUE_PIRATE"));
            world.board.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            var guard = new CoopAcademyRansomReserved();
            assertTrue(guard.execute("greeting", null, List.of(), Map.of()));
            for (String option : List.of("gaRR_acceptPirate2", "gaRR_negotiateChurch3", "gaRR_preRaidPirate"))
                assertTrue(guard.execute("older button", null, List.of(new Misc.Token(option, Misc.TokenType.LITERAL)), Map.of()));
            assertFalse(guard.execute("other", null, List.of(new Misc.Token("trade", Misc.TokenType.LITERAL)), Map.of()));
        }
    }

    @ParameterizedTest @EnumSource(GARansomResearcher.Variation.class)
    void guestNegotiatesWithOwnStoryPointAndDeliversTheSameResearcherAfterReload(GARansomResearcher.Variation variant) {
        try (var world = world(variant)) {
            var mission = accept(world, variant);
            var original = researcher(mission);
            int advance = price(mission, "costNormal");
            world.complete("A", world.pending("A", "academy.advance."));
            handOver(world);
            world.visit(world.seller);
            var authority = world.authority();
            var card = world.card(authority, "B");
            assertTrue(authority.execute("B", card, DECLINE).contains("已拒绝"));
            assertTrue(world.board.ledger.pending("B").isEmpty());
            assertFalse(authority.execute("A", card, bluff(mission, variant)).contains("已登记"));
            assertTrue(authority.execute("B", card, bluff(mission, variant)).contains("已登记"));
            world.authority().scan();
            int fee = variant == GARansomResearcher.Variation.PIRATE ? price(mission, "costVeryLow") : 0;
            if (fee > 0) {
                var payment = world.pending("B", "field.fee.");
                assertEquals(-fee, payment.quantity());
                world.complete("B", payment);
                world.authority().scan();
            }
            assertTrue(world.board.ledger.pending("B").stream().noneMatch(effect -> effect.kind().equals("CREDITS")));
            assertEquals(GARansomResearcher.Stage.GO_TO_MARKET, mission.getCurrentStage());
            var point = world.pending("B", "", NativeStoryPointReceipt.KIND);
            assertEquals(fee > 0 ? "gaRR_bluffPirate" : "gaRR_negotiateChurch", point.item());
            world.complete("B", point);
            world.authority().scan();
            assertSame(original, researcher(mission));
            assertEquals(GARansomResearcher.Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            assertEquals("B", new ResearchCustody(world.board.save).get(world.id).executor());
            assertEquals(100_000 + advance, world.a.wallet.get());
            assertEquals(100_000 - fee, world.b.wallet.get());
            assertEquals(2, world.a.points);
            assertEquals(1, world.b.points);
            assertEquals(66L, world.b.bonus);
            assertEquals(155L, world.b.deferred);
            world.visit(world.board.academy);
            authority = world.authority();
            assertFalse(has(world.card(authority, "A"), REPORT));
            var report = world.card(authority, "B");
            assertTrue(authority.execute("B", report, REPORT).contains("已确认"));
            assertFalse(authority.execute("B", report, REPORT).contains("已确认"));
            assertSame(original, researcher(mission));
            assertTrue(mission.getResult().success);
            assertEquals(mission.getCreditsReward(), world.board.hostCredits.get());
            assertTrue(world.board.ledger.pending("A").isEmpty());
            assertEquals(2, world.board.ledger.pending("B").stream()
                    .filter(effect -> effect.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).count());
        }
    }

    @Test void pirateOpeningPricePaysTheActualQuotedSurchargeOnce() {
        var variant = GARansomResearcher.Variation.PIRATE;
        try (var world = world(variant)) {
            var mission = accept(world, variant);
            world.complete("A", world.pending("A", "academy.advance."));
            world.visit(world.seller);
            var authority = world.authority();
            var card = world.card(authority, "A");
            assertTrue(authority.execute("A", card, opening(mission)).contains("已登记"));
            authority.scan();
            var payment = world.pending("A", "field.fee.");
            assertEquals(-price(mission, "costHigh"), payment.quantity());
            world.complete("A", payment);
            world.authority().scan();
            assertEquals(100_000 + price(mission, "costNormal") - price(mission, "costHigh"), world.a.wallet.get());
            assertEquals(GARansomResearcher.Stage.RETURN_TO_ACADEMY, mission.getCurrentStage());
            assertTrue(world.board.ledger.pending("A").isEmpty());
        }
    }

    @ParameterizedTest @EnumSource(GARansomResearcher.Variation.class)
    void originalFailureRefundsTheNegotiatorAndRecoversTheAdvanceFromItsRecipient(GARansomResearcher.Variation variant) {
        try (var world = world(variant)) {
            var mission = accept(world, variant);
            int advance = price(mission, "costNormal");
            world.complete("A", world.pending("A", "academy.advance."));
            handOver(world);
            world.visit(world.seller);
            var authority = world.authority();
            authority.execute("B", world.card(authority, "B"), bluff(mission, variant));
            authority.scan();
            boolean pirate = variant == GARansomResearcher.Variation.PIRATE;
            if (pirate) {
                world.complete("B", world.pending("B", "field.fee."));
                world.authority().scan();
            }
            var story = world.pending("B", "", NativeStoryPointReceipt.KIND);
            world.complete("B", story);
            assertEquals(1, world.b.points);
            world.board.memory.set("$gaRR_failed", true);
            mission.setRepPersonChangesNone();
            mission.setRepFactionChangesNone();
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(GARansomResearcher.Stage.FAILED, mission.getCurrentStage());
            assertFalse(mission.getResult().success);
            assertEquals(Misc.getWithDGS(advance), world.board.memory.getString("$gaRR_failedCredits"));
            world.authority().scan();
            if (pirate) world.complete("B", world.pending("B", "field.refund."));
            var refund = world.pending("B", "", NativeStoryPointReceipt.KIND);
            assertEquals(story.id() + ".refund", refund.id());
            world.complete("B", refund);
            assertEquals(100_000f, world.b.wallet.get());
            assertEquals(2, world.b.points);
            assertEquals(6L, world.b.bonus);
            assertEquals(5L, world.b.deferred);
            world.visit(world.board.academy);
            authority = world.authority();
            authority.scan();
            assertTrue(authority.cards("B").stream().noneMatch(c -> c.id().startsWith("academy.advance.")));
            var debt = authority.cards("A").stream().filter(c -> c.id().startsWith("academy.advance.")).findFirst().orElseThrow();
            assertFalse(authority.execute("B", debt, "REPAY").contains("已登记"));
            assertTrue(authority.execute("A", debt, "REPAY").contains("已登记"));
            world.authority().scan();
            world.complete("A", world.pending("A", "academy.advance."));
            world.authority().scan();
            assertEquals(100_000f, world.a.wallet.get());
            assertEquals(100_000f, world.b.wallet.get());
            assertTrue(world.board.ledger.pending("A").isEmpty());
            assertTrue(world.board.ledger.pending("B").isEmpty());
        }
    }

    private static PersonAPI researcher(GARansomResearcher mission) {
        return (PersonAPI) NativeIndependentStory.field(GARansomResearcher.class, "researcher", PersonAPI.class).get(mission);
    }

    private static void handOver(NativeAcademyPurchaseLifecycleTest.World world) {
        var authority = world.authority();
        assertTrue(authority.execute("A", world.card(authority, "A"), "RELEASE").contains("已处理"));
        assertTrue(authority.execute("B", world.card(authority, "B"), "TAKE").contains("已处理"));
    }

    private static String opening(GARansomResearcher mission) { return OFFER + ".OPENING." + price(mission, "costHigh"); }

    private static String bluff(GARansomResearcher mission, GARansomResearcher.Variation variant) {
        int amount = variant == GARansomResearcher.Variation.PIRATE ? price(mission, "costVeryLow") : 0;
        return OFFER + ".BLUFF." + amount;
    }

    private static int price(GARansomResearcher mission, String field) {
        return (int) NativeIndependentStory.field(GARansomResearcher.class, field, int.class).get(mission);
    }

    private static NativeAcademyPurchaseLifecycleTest.World world(GARansomResearcher.Variation variant) {
        return new NativeAcademyPurchaseLifecycleTest.World(variant == GARansomResearcher.Variation.PIRATE
                ? Factions.PIRATES : Factions.LUDDIC_CHURCH);
    }

    private static GARansomResearcher accept(NativeAcademyPurchaseLifecycleTest.World world,
                                             GARansomResearcher.Variation variant) {
        float oldRoll = GARansomResearcher.PROB_PIRATE_VARIATION;
        try {
            GARansomResearcher.PROB_PIRATE_VARIATION = variant == GARansomResearcher.Variation.PIRATE ? 1f : 0f;
            var mission = new GARansomResearcher();
            world.accept(mission, "gaRR");
            assertEquals(GARansomResearcher.Stage.GO_TO_MARKET, mission.getCurrentStage());
            assertEquals(variant, NativeIndependentStory.field(GARansomResearcher.class, "variation",
                    GARansomResearcher.Variation.class).get(mission));
            return mission;
        } finally {
            GARansomResearcher.PROB_PIRATE_VARIATION = oldRoll;
        }
    }
}
