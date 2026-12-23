package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.LuddicShrineIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class NativePilgrimBeholderTest {
    @Test
    void nativeHesperusRefusalUnlocksOnlyTheRecordedAlternativesAndWaitingIsNotRenewedOnReplay() {
        fixture(f -> {
            f.dockAtHesperus();
            var shrine = NativePilgrimVisits.Shrine.HESPERUS;
            f.visit.rememberGuestHesperus("mission", f.mission, f.site, "DENIED");
            assertFalse(f.visit.matchesHesperusBribe("mission", f.mission));
            f.visit.rememberGuestHesperus("mission", f.mission, f.planet, "WAIT");
            assertTrue(f.global.getBoolean("$lpp_hesperusWait"));
            assertTrue(f.visit.matchesHesperusBribe("mission", f.mission));
            f.visit.rememberGuestHesperus("mission", f.mission, f.planet, "ALLOWED");
            assertFalse(f.planetMemory.getBoolean("$allowedToVisitShrine"));
            f.global.unset("$lpp_hesperusWait");
            var loaded = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            loaded.rememberGuestHesperus("mission", f.mission, f.planet, "WAIT");
            assertFalse(f.global.getBoolean("$lpp_hesperusWait"));
            loaded.rememberGuestHesperus("mission", f.mission, f.planet, "DENIED");
            assertTrue(f.global.getBoolean("$lpp_deniedHesperusShrineAccess"));
            assertTrue(loaded.matchesHesperusBribe("mission", f.mission));
            loaded.rememberGuestVisit("mission", f.mission, "visitor", f.planet, "lpp_hesperusShrineWrapUp");
            assertFalse(loaded.permits("mission", f.mission, null, shrine, "visitor"));
            loaded.rememberGuestHesperus("mission", f.mission, f.planet, "ALLOWED");
            loaded.rememberGuestVisit("mission", f.mission, "visitor", f.planet, "lpp_hesperusShrineWrapUp");
            assertFalse(loaded.matchesHesperusBribe("mission", f.mission));
            assertTrue(loaded.permits("mission", f.mission, null, shrine, "visitor"));
            assertFalse(loaded.permits("mission", f.mission, null, shrine, "host"));
        });
    }

    @Test
    void guestBeholderSelectionAllowsTheExactVisitAfterTheHostClosesTheirDialog() {
        fixture(f -> {
            var shrine = NativePilgrimVisits.Shrine.BEHOLDER;
            f.visit.rememberGuestVisit("mission", f.mission, "visitor", f.planet, "lpp_beholderShrineVisit");
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));
            f.visit.rememberGuestVisit("mission", f.mission, "visitor", f.site, "someOtherOption");
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));
            f.visit.rememberGuestVisit("mission", f.mission, "visitor", f.site, "lpp_beholderShrineVisit");
            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertFalse(restored.permits("mission", f.mission, null, shrine, "host"));
            assertTrue(restored.begin("mission", f.mission, "visitor", null, shrine, false));
            assertFalse(restored.begin("mission", f.mission, "visitor", null, shrine, false));
            assertEquals(1, f.entitlements.cards("visitor").size());
        });
    }

    @Test
    void sixthNativeShrineVisitAwardsTheActorAndPreservesTheSharedCounter() {
        fixture(f -> {
            assertTrue(f.visit.begin("mission", f.mission, "visitor", f.dialog, NativePilgrimVisits.Shrine.BEHOLDER, false));
            assertEquals(3, f.mission.rewardCount());
            assertEquals(LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD, f.mission.stage);
            assertEquals(true, f.flags.get("$lpp_visitedShrineBeholderStation"));
            assertTrue(LuddicShrineIntel.isVisited(f.site));
            assertTrue(f.entitlements.cards("host").isEmpty());
            var card = f.entitlements.cards("visitor").get(0);
            f.entitlements.execute("visitor", card, "CLAIM");
            var award = f.transfers.pending("visitor").get(0);
            assertEquals(16000, award.quantity());
            assertEquals("XP", award.kind());
            assertFalse(f.visit.begin("mission", f.mission, "visitor", f.dialog, NativePilgrimVisits.Shrine.BEHOLDER, false));
        });
    }

    @Test
    void acceptedVisitResumesWithoutDialogOrSecondNativeRewardIncrement() {
        fixture(f -> {
            f.mission.interrupt = true;
            assertThrows(IllegalStateException.class, () -> f.visit.begin("mission", f.mission, "visitor", f.dialog, NativePilgrimVisits.Shrine.BEHOLDER, false));
            assertEquals(3, f.mission.rewardCount());
            assertTrue(f.entitlements.cards("visitor").isEmpty());
            f.mission.interrupt = false;
            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertTrue(restored.advance("mission", f.mission));
            assertEquals(3, f.mission.rewardCount());
            assertFalse(restored.advance("mission", f.mission));
            assertEquals(1, f.entitlements.cards("visitor").size());
        });
    }

    @Test
    void savedNativeShrineMarkerResumesAVisitBeforeItsRewardCounterWasWritten() {
        fixture(f -> {
            f.interruptVisitFlag = true;
            var shrine = NativePilgrimVisits.Shrine.BEHOLDER;
            assertThrows(IllegalStateException.class, () -> f.visit.begin("mission", f.mission, "visitor", f.dialog, shrine, false));
            assertTrue(LuddicShrineIntel.isVisited(f.site));
            assertTrue(f.global.getBoolean(shrine.flag));
            assertEquals(2, f.mission.rewardCount());
            assertTrue(f.entitlements.cards("visitor").isEmpty());

            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            f.siteFlags.remove(LuddicShrineIntel.VISITED);
            assertFalse(restored.advance("mission", f.mission), "the completion flag by itself is insufficient");
            assertEquals(2, f.mission.rewardCount());

            f.siteFlags.put(LuddicShrineIntel.VISITED, true);
            assertTrue(restored.advance("mission", f.mission));
            assertFalse(restored.advance("mission", f.mission));
            assertEquals(3, f.mission.rewardCount());
            assertEquals(1, f.intel.size());
            assertEquals(1, f.entitlements.cards("visitor").size());
            assertTrue(f.entitlements.cards("host").isEmpty());
        });
    }

    @Test
    void experienceUsesExactLongBalanceAndNativeLocalBonusOnce() {
        fixture(f -> {
            var effect = new CareerTransfers.Effect("pilgrim-xp", "visitor", "XP", "", "", 16000);
            assertEquals("REFUSED", f.transfers.apply("host", effect, f.fleet));
            assertEquals("WAIT", f.transfers.apply("visitor", effect, proxy(CampaignFleetAPI.class, (m, a) -> null)));
            assertEquals("APPLIED", f.transfers.apply("visitor", effect, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", effect, f.fleet));
            assertEquals(25_016_501L, f.xp);
            assertEquals(1, f.levelUps);
        });
    }

    @Test
    void jangalaBindsTheExactInteriorChoiceToItsOwnerAcrossSequentialDocking() {
        fixture(f -> {
            var shrine = NativePilgrimVisits.Shrine.JANGALA;
            f.marketId = "gilead";
            f.shownTarget = f.planet;
            f.option = "lpp_jangalaVisitShrine2";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));
            f.marketId = "jangala";
            f.option = "lpp_jangalaOutsideMaskOn2";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));
            assertTrue(NativePilgrimVisits.isNativeInput(f.option));
            f.option = "lpp_jangalaVisitShrine2";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertFalse(restored.permits("mission", f.mission, null, shrine, "host"));
            assertTrue(restored.begin("mission", f.mission, "visitor", null, shrine, false));
            assertEquals(true, f.flags.get("$lpp_visitedShrineJangala"));
            assertFalse(f.flags.containsKey("$lpp_visitedShrineBeholderStation"));
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
        });
    }

    @Test
    void volturnUsesTheExactStockExitOptionAndItsOwnSavedOwner() {
        fixture(f -> {
            var shrine = NativePilgrimVisits.Shrine.VOLTURN;
            f.marketId = "volturn";
            f.shownTarget = f.planet;
            f.option = "lpp_volturnOfficialCommission2";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));

            f.option = "lpp_volturnShrineFirstLeave1";
            assertTrue(NativePilgrimVisits.isNativeInput(f.option));
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            var reload = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertFalse(reload.permits("mission", f.mission, null, shrine, "host"));
            assertTrue(reload.begin("mission", f.mission, "visitor", null, shrine, false));
            assertFalse(reload.begin("mission", f.mission, "visitor", null, shrine, false));
            assertEquals(true, f.flags.get("$lpp_visitedShrineVolturn"));
            assertEquals(3, f.mission.rewardCount());
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
            assertEquals(1, f.entitlements.cards("visitor").size());
            assertTrue(f.entitlements.cards("host").isEmpty());
        });
    }

    @Test
    void killaRequiresTheRealShrineAndTheNativeReturnToShuttleOption() {
        fixture(f -> {
            var shrine = NativePilgrimVisits.Shrine.KILLA;
            String option = "lpp_killaShrineFirstLeaveStart";
            f.option = option;
            assertFalse(f.visit.begin("mission", f.mission, "visitor", f.dialog, shrine, false));
            f.shownTarget = f.killa;
            f.option = "lpp_hookCurateSeeya";
            assertFalse(f.visit.begin("mission", f.mission, "visitor", f.dialog, shrine, false));
            f.option = option;
            assertTrue(NativePilgrimVisits.isNativeInput(option));
            assertTrue(f.visit.begin("mission", f.mission, "visitor", f.dialog, shrine, false));
            assertEquals(true, f.flags.get("$lpp_visitedShrineKilla"));
            assertTrue(LuddicShrineIntel.isVisited(f.killa));
            assertFalse(LuddicShrineIntel.isVisited(f.site));
            assertFalse(f.visit.begin("mission", f.mission, "rival", f.dialog, shrine, false));
            assertEquals(3, f.mission.rewardCount());
        });
    }

    @Test
    void gileadFirstVisitQueuesTheBookDecisionForItsActualPlayer() {
        fixture(f -> {
            var shrine = NativePilgrimVisits.Shrine.GILEAD;
            f.marketId = "gilead";
            f.shownTarget = f.planet;
            f.option = "lpp_gileadShrineCottonBook";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));
            f.option = "lpp_gileadShrineVisit3";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            assertFalse(f.visit.begin("mission", f.mission, "host", null, shrine, true));
            assertTrue(f.visit.begin("mission", f.mission, "visitor", null, shrine, true));
            assertFalse(f.visit.begin("mission", f.mission, "visitor", null, shrine, true));
            assertEquals(true, f.flags.get("$lpp_visitedShrineGilead"));
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
            assertEquals(3, f.mission.rewardCount());
            assertTrue(f.transfers.pending("host").isEmpty());
            var effect = f.transfers.pending("visitor").get(0);
            assertEquals(NativeGileadBook.KIND, effect.kind());
            assertEquals(NativeGileadBook.OFFER, effect.item());
            assertEquals(1, f.entitlements.cards("visitor").size());
        });
    }

    @Test
    void hesperusNeedsOriginalApprovalAtObservationAndAtTheOwnersVisit() {
        fixture(f -> {
            var shrine = NativePilgrimVisits.Shrine.HESPERUS;
            f.marketId = "hesperus";
            f.shownTarget = f.planet;
            f.option = "lpp_hesperusShrineWrapUp";
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            assertFalse(f.visit.permits("mission", f.mission, null, shrine, "visitor"));
            f.planetMemory.set("$allowedToVisitShrine", true);
            f.visit.rememberMarketVisits("mission", f.mission, "visitor", f.dialog);
            f.flags.put("$lpp_hesperusWait", true);
            assertFalse(f.visit.begin("mission", f.mission, "visitor", null, shrine, false));
            f.flags.remove("$lpp_hesperusWait");
            f.flags.put("$lpp_didHesperusShrineBribe", true);
            assertFalse(f.visit.begin("mission", f.mission, "visitor", null, shrine, false));
            f.flags.remove("$lpp_didHesperusShrineBribe");
            f.planetMemory.set("$snuckIntoHesperus", true);
            assertFalse(f.visit.begin("mission", f.mission, "visitor", null, shrine, false));
            f.planetMemory.set("$snuckIntoHesperus", false);
            assertFalse(f.visit.begin("mission", f.mission, "host", null, shrine, false));
            assertTrue(f.visit.begin("mission", f.mission, "visitor", null, shrine, false));
            assertEquals(true, f.flags.get("$lpp_visitedShrineHesperus"));
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
            assertEquals(1, f.entitlements.cards("visitor").size());
        });
    }

    @ParameterizedTest
    @MethodSource("originalHesperusReplies")
    void hesperusStealthRequiresTheOriginalAttemptAndResumesTheActorsReplyBeforeNativeCompletion(
            NativeHesperusReply reply, String attitude, int before, int after) {
        fixture(f -> {
            String id = "mission";
            var shrine = NativePilgrimVisits.Shrine.HESPERUS;
            f.playerFlags.put(attitude, before);
            f.marketId = "hesperus";
            f.shownTarget = f.planet;
            f.flags.put("$lpp_hesperusWait", true);
            assertTrue(NativePilgrimVisits.isNativeInput("lpp_hesperusSneakStart"));
            assertFalse(f.visit.beginHesperusStealth(id, f.mission, "visitor", f.fleet, reply));
            f.flags.put("$lpp_didHesperusFirstShrineAttempt", true);
            f.transponder = true;
            assertFalse(f.visit.beginHesperusStealth(id, f.mission, "visitor", f.fleet, reply));
            f.transponder = false;
            f.inBattle = true;
            assertFalse(f.visit.beginHesperusStealth(id, f.mission, "visitor", f.fleet, reply));
            f.inBattle = false;
            assertTrue(f.visit.beginHesperusStealth(id, f.mission, "visitor", f.fleet, reply));
            assertFalse(f.visit.beginHesperusStealth(id, f.mission, "host", f.fleet, reply));
            assertFalse(f.global.getBoolean(shrine.flag));
            assertFalse(f.global.getBoolean("$lpp_snuckIntoHesperusShrine"));
            assertTrue(f.transfers.pending("host").isEmpty());

            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertFalse(restored.advance(id, f.mission));
            var effect = f.transfers.pending("visitor").get(0);
            assertEquals(NativeHesperusReply.KIND, effect.kind());
            assertEquals("REFUSED", f.transfers.apply("host", effect, f.fleet));
            f.transfers.acknowledge("host", effect.id(), "APPLIED");
            assertFalse(restored.advance(id, f.mission));
            f.inBattle = true;
            assertEquals("WAIT", f.transfers.apply("visitor", effect, f.fleet));
            assertEquals(before, f.playerFlags.get(attitude));
            f.inBattle = false;

            assertEquals("APPLIED", f.transfers.apply("visitor", effect, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", effect, f.fleet));
            assertEquals(Map.of(attitude, after), f.playerFlags);
            f.transfers.acknowledge("visitor", effect.id(), "APPLIED");
            assertTrue(restored.advance(id, f.mission));
            assertTrue(f.global.getBoolean("$lpp_snuckIntoHesperusShrine"));
            assertFalse(f.global.getBoolean("$lpp_hesperusWait"));
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
            assertEquals(3, f.mission.rewardCount());
            assertTrue(f.entitlements.cards("host").isEmpty());
            assertEquals(1, f.entitlements.cards("visitor").size());
            assertFalse(restored.advance(id, f.mission));
        });
    }

    private static Stream<Arguments> originalHesperusReplies() {
        return Stream.of(
                Arguments.of(NativeHesperusReply.AGNOSTIC, "$luddicAttitudeAgnostic", 0, 1),
                Arguments.of(NativeHesperusReply.FAITHFUL, "$luddicAttitudeFaithful", 2, 3),
                Arguments.of(NativeHesperusReply.ATHEISTIC, "$luddicAttitudeAtheistic", 0, 1),
                Arguments.of(NativeHesperusReply.CYNICAL, "$luddicAttitudeCynical", 1, 2),
                Arguments.of(NativeHesperusReply.PATHER, "$luddicAttitudePather", 1, 2),
                Arguments.of(NativeHesperusReply.PATHER_APPROVE, "$luddicAttitudePather", 1, 3),
                Arguments.of(NativeHesperusReply.PATHER_REJECT, "$luddicAttitudePather", 1, 1));
    }

    @Test
    void refusingAnIneligibleHesperusReplyLetsTheSamePilgrimMakeANewChoiceAfterReload() {
        fixture(f -> {
            String id = "mission";
            f.marketId = "hesperus";
            f.shownTarget = f.planet;
            f.flags.put("$lpp_didHesperusFirstShrineAttempt", true);
            assertTrue(f.visit.beginHesperusStealth(id, f.mission, "visitor", f.fleet, NativeHesperusReply.PATHER_APPROVE));
            var first = f.transfers.pending("visitor").get(0);
            assertEquals("REFUSED", f.transfers.apply("visitor", first, f.fleet));
            f.transfers.acknowledge("visitor", first.id(), "REFUSED");
            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertFalse(restored.advance(id, f.mission));
            assertFalse(restored.hasPendingVisit(id));
            assertTrue(f.playerFlags.isEmpty());
            assertFalse(LuddicShrineIntel.isVisited(f.planet));

            assertTrue(restored.beginHesperusStealth(id, f.mission, "visitor", f.fleet, NativeHesperusReply.ATHEISTIC));
            var second = f.transfers.pending("visitor").get(0);
            assertNotEquals(first.id(), second.id());
            assertEquals("REFUSED", f.transfers.apply("visitor", first, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", second, f.fleet));
            f.transfers.acknowledge("visitor", second.id(), "APPLIED");
            assertTrue(restored.advance(id, f.mission));
            assertEquals(Map.of("$luddicAttitudeAtheistic", 1), f.playerFlags);
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
        });
    }

    @Test
    void theOlderHesperusSaveRetainsItsOriginalReplyReceiptAcrossTheUpgrade() {
        fixture(f -> {
            String id = "mission";
            f.marketId = "hesperus";
            f.shownTarget = f.planet;
            f.flags.put("$lpp_didHesperusFirstShrineAttempt", true);
            var reader = NativePilgrimVisits.rewards();
            var reply = NativeHesperusReply.FAITHFUL.choice();
            CareerBoard.table(f.save, "pilgrimageBeholder").put(id, coop.compat.CoopNexCommandLedger.json(Map.of(
                    "actor", "visitor", "shrine", "HESPERUS", "previous", reader.visits(f.mission),
                    "xp", reader.nextXP(f.mission), "reply", reply, "bribed", 0)));
            var receipt = new CareerTransfers.Effect("hesperus-reply." + CareerBoard.hash(id), "visitor",
                    NativeHesperusReply.KIND, reply, "", 1);
            f.transfers.queue(receipt);
            assertEquals("APPLIED", f.transfers.apply("visitor", receipt, f.fleet));

            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            assertFalse(restored.advance(id, f.mission));
            assertEquals(List.of(receipt), f.transfers.pending("visitor"));
            assertEquals("APPLIED", f.transfers.apply("visitor", receipt, f.fleet));
            f.transfers.acknowledge("visitor", receipt.id(), "APPLIED");
            assertTrue(restored.advance(id, f.mission));
            assertEquals(Map.of("$luddicAttitudeFaithful", 1), f.playerFlags);
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
        });
    }

    @Test
    void hesperusBribeDebitsAndChangesOnlyTheApprovedPlayersAttitudeBeforeVisit() {
        fixture(f -> {
            String id = "mission";
            var shrine = NativePilgrimVisits.Shrine.HESPERUS;
            f.dockAtHesperus();
            assertTrue(NativePilgrimVisits.isNativeInput("lpp_hesperusShrineSneakBribe"));
            assertFalse(f.visit.matchesHesperusBribe(id, f.mission));
            f.flags.put("$lpp_madeToWaitForHesperus", true);
            f.flags.put("$lpp_hesperusWait", true);
            assertTrue(f.visit.matchesHesperusBribe(id, f.mission));
            assertTrue(f.visit.bribes.begin(id, "visitor"));
            assertFalse(f.visit.bribes.begin(id, "other"));
            var allowed = (java.util.function.Predicate<String>) actor -> actor.equals("visitor")
                    && f.visit.matchesHesperusBribe(id, f.mission);
            java.util.function.Predicate<String> docked = actor -> f.localDocked && allowed.test(actor);
            f.visit.bribes.advance(id, docked, allowed);
            var debit = f.transfers.pending("visitor").get(0);
            assertEquals(-2000, debit.quantity());
            assertEquals("REFUSED", f.transfers.apply("other", debit, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", debit, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", debit, f.fleet));
            assertEquals(3000f, f.credits.get());
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            f.transfers.acknowledge("visitor", debit.id(), "APPLIED");

            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            restored.bribes.advance(id, docked, allowed);
            var attitude = f.transfers.pending("visitor").get(0);
            assertEquals(NativeHesperusReply.BRIBE, attitude.item());
            assertEquals(1, attitude.quantity());
            assertEquals("REFUSED", f.transfers.apply("other", attitude, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", attitude, f.fleet));
            f.localDocked = false;
            assertEquals("APPLIED", f.transfers.apply("visitor", attitude, f.fleet));
            assertEquals(1, f.playerFlags.get("$luddicAttitudeCynical"));
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            f.transfers.acknowledge("visitor", attitude.id(), "APPLIED");
            f.interruptHesperusBribeMarker = true;
            assertThrows(IllegalStateException.class, () -> restored.bribes.advance(id, docked, allowed));
            assertTrue(f.global.getBoolean(NativeHesperusBribes.MARKER));
            restored.bribes.advance(id, docked, allowed);
            assertTrue(restored.permitsHesperusPaidVisit(id, f.mission, "visitor"));
            assertFalse(restored.permitsHesperusPaidVisit(id, f.mission, "other"));
            assertTrue(restored.pending(id));
            assertFalse(restored.hasPendingVisit(id));
            assertFalse(f.planetMemory.getBoolean("$bribedIntoHesperus"));
            assertFalse(f.global.getBoolean(shrine.flag));
            f.localDocked = true;
            assertTrue(restored.beginHesperusPaidVisit(id, f.mission, "visitor", NativeHesperusReply.FAITHFUL));
            assertTrue(restored.hasPendingVisit(id));
            var reply = f.transfers.pending("visitor").get(0);
            assertEquals("APPLIED", f.transfers.apply("visitor", reply, f.fleet));
            f.transfers.acknowledge("visitor", reply.id(), "APPLIED");
            assertTrue(restored.advance(id, f.mission));
            assertFalse(restored.hasPendingVisit(id));
            assertTrue(f.global.getBoolean(shrine.flag));
            assertTrue(LuddicShrineIntel.isVisited(f.planet));
            assertFalse(f.global.getBoolean("$lpp_hesperusWait"));
            assertFalse(f.global.getBoolean("$lpp_snuckIntoHesperusShrine"));
            assertEquals(1, f.playerFlags.get("$luddicAttitudeCynical"));
            assertEquals(1, f.playerFlags.get("$luddicAttitudeFaithful"));
            assertEquals(3, f.mission.rewardCount());
            assertEquals(1, f.entitlements.cards("visitor").size());
            assertTrue(f.entitlements.cards("other").isEmpty());
            assertFalse(restored.advance(id, f.mission));
        });
    }

    @Test
    void expiredHesperusBribeWaitsForAnInFlightDebitThenRefundsItsOriginalPayer() {
        fixture(f -> {
            String id = "mission";
            f.marketId = "hesperus";
            f.flags.put("$lpp_deniedHesperusShrineAccess", true);
            var allowed = (java.util.function.Predicate<String>) actor -> actor.equals("visitor")
                    && f.visit.matchesHesperusBribe(id, f.mission);
            assertTrue(f.visit.bribes.begin(id, "visitor"));
            f.visit.bribes.advance(id, allowed, allowed);
            var debit = f.transfers.pending("visitor").get(0);
            f.planetMemory.set("$allowedToVisitShrine", true);
            f.visit.bribes.advance(id, allowed, allowed);
            assertEquals(List.of(debit), f.transfers.pending("visitor"));
            assertEquals("APPLIED", f.transfers.apply("visitor", debit, f.fleet));
            f.transfers.acknowledge("visitor", debit.id(), "APPLIED");
            assertEquals(3000f, f.credits.get());

            var restored = new NativePilgrimVisits(f.sector, f.entitlements, f.transfers);
            restored.bribes.advance(id, allowed, allowed);
            var refund = f.transfers.pending("visitor").get(0);
            assertEquals(2000, refund.quantity());
            assertEquals("REFUSED", f.transfers.apply("other", refund, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", refund, f.fleet));
            assertEquals("APPLIED", f.transfers.apply("visitor", refund, f.fleet));
            f.transfers.acknowledge("visitor", refund.id(), "APPLIED");
            restored.bribes.advance(id, allowed, allowed);
            assertEquals(5000f, f.credits.get());
            assertFalse(f.playerFlags.containsKey("$luddicAttitudeCynical"));
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            assertTrue(restored.bribes.available(id));
            assertTrue(f.transfers.pending("visitor").isEmpty());
        });
    }

    @Test
    void undockingBeforeThePrivateHesperusEffectRefusesItAndRefundsOnlyTheOriginalPayer() {
        fixture(f -> {
            String id = "mission";
            f.dockAtHesperus();
            f.flags.put("$lpp_deniedHesperusShrineAccess", true);
            var allowed = (java.util.function.Predicate<String>) actor -> actor.equals("visitor")
                    && f.visit.matchesHesperusBribe(id, f.mission);
            assertTrue(f.visit.bribes.begin(id, "visitor"));
            f.visit.bribes.advance(id, allowed, allowed);
            var debit = f.transfers.pending("visitor").get(0);
            assertEquals("APPLIED", f.transfers.apply("visitor", debit, f.fleet));
            f.transfers.acknowledge("visitor", debit.id(), "APPLIED");
            f.visit.bribes.advance(id, allowed, allowed);
            var attitude = f.transfers.pending("visitor").get(0);
            f.localDocked = false;
            assertEquals("REFUSED", f.transfers.apply("visitor", attitude, f.fleet));
            f.localDocked = true;
            var restoredTransfers = new CareerTransfers(f.save, "fixture");
            assertEquals("REFUSED", restoredTransfers.apply("visitor", attitude, f.fleet));
            f.transfers.acknowledge("visitor", attitude.id(), "REFUSED");

            var restored = new NativePilgrimVisits(f.sector, f.entitlements, restoredTransfers);
            restored.bribes.advance(id, allowed, allowed);
            var refund = restoredTransfers.pending("visitor").get(0);
            assertEquals(2000, refund.quantity());
            assertEquals("REFUSED", restoredTransfers.apply("other", refund, f.fleet));
            assertEquals("APPLIED", restoredTransfers.apply("visitor", refund, f.fleet));
            assertEquals("APPLIED", restoredTransfers.apply("visitor", refund, f.fleet));
            restoredTransfers.acknowledge("visitor", refund.id(), "APPLIED");
            restored.bribes.advance(id, allowed, allowed);
            assertTrue(restored.bribes.available(id));
            assertTrue(restoredTransfers.pending("visitor").isEmpty());
            assertEquals(5000f, f.credits.get());
            assertFalse(f.playerFlags.containsKey("$luddicAttitudeCynical"));
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
        });
    }

    @Test
    void unresolvedPrivateHesperusEffectCannotBeRefundedWhileItsReceiptIsUnknown() {
        fixture(f -> {
            String id = "mission";
            f.marketId = "hesperus";
            f.flags.put("$lpp_deniedHesperusShrineAccess", true);
            var allowed = (java.util.function.Predicate<String>) actor -> actor.equals("visitor")
                    && f.visit.matchesHesperusBribe(id, f.mission);
            assertTrue(f.visit.bribes.begin(id, "visitor"));
            f.visit.bribes.advance(id, allowed, allowed);
            var debit = f.transfers.pending("visitor").get(0);
            assertEquals("APPLIED", f.transfers.apply("visitor", debit, f.fleet));
            f.transfers.acknowledge("visitor", debit.id(), "APPLIED");
            f.visit.bribes.advance(id, allowed, allowed);
            var attitude = f.transfers.pending("visitor").get(0);
            f.flags.remove("$lpp_deniedHesperusShrineAccess");
            f.visit.bribes.advance(id, allowed, allowed);
            assertEquals(List.of(attitude), f.transfers.pending("visitor"));
            f.transfers.acknowledge("visitor", attitude.id(), "REVIEW");
            f.visit.bribes.advance(id, allowed, allowed);
            assertEquals(3000f, f.credits.get());
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            assertTrue(f.transfers.pending("visitor").isEmpty());
            assertFalse(f.visit.bribes.available(id));
        });
    }

    @Test
    void hesperusCardAcceptsOnlyThePayerAndReplaysTheOriginalRequest() {
        fixture(f -> {
            var entrance = new BribeEntrance(f);
            var card = entrance.card("visitor");
            assertTrue(card.choices().contains(new CareerBoard.Choice(NativeHesperusReply.BRIBE,
                    "支付 2,000 信用点贿赂交通管制员")));
            assertFalse(entrance.offersBribe("other"));
            f.localDocked = false;
            assertEquals("可用操作已变化，请刷新", entrance.click("visitor", card, "undocked"));
            assertEquals("贿赂条件、停靠或任务执行权已变化", entrance.career.execute("visitor", card, NativeHesperusReply.BRIBE));
            f.localDocked = true;
            assertEquals("可用操作已变化，请刷新", entrance.click("other", card, "other"));
            assertEquals("已登记贿赂，等待本人信用点及性格变化回执", entrance.click("visitor", card, "pay"));
            var debit = entrance.queued(".debit", -2000);
            assertEquals("可用操作已变化，请刷新", entrance.click("visitor", card, "new"));
            entrance.deliver(debit, "APPLIED");
            var attitude = entrance.queued(".attitude", 1);
            assertEquals(3000f, f.credits.get());
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            entrance.deliver(attitude, "APPLIED");
            assertEquals("已登记贿赂，等待本人信用点及性格变化回执", entrance.click("visitor", card, "pay"));
            assertTrue(f.global.getBoolean(NativeHesperusBribes.MARKER));
            assertEquals(1, f.playerFlags.get("$luddicAttitudeCynical"));
            assertTrue(entrance.card("visitor").choices().stream().anyMatch(c -> NativeHesperusReply.forPaidChoice(c.id()) != null));
            assertFalse(entrance.card("other").choices().stream().anyMatch(c -> NativeHesperusReply.forPaidChoice(c.id()) != null));
            entrance.verifyTrace("paid", List.of("credits=3000.0", "attitude=1", "marker=true"));
        });
    }

    @Test
    void hesperusCardRefundsOnceToTheOriginalPayerAfterUndocking() {
        fixture(f -> {
            var entrance = new BribeEntrance(f);
            entrance.click("visitor", entrance.card("visitor"), "pay");
            var debit = entrance.queued(".debit", -2000);
            entrance.deliver(debit, "APPLIED");
            var attitude = entrance.queued(".attitude", 1);
            f.localDocked = false;
            entrance.deliver(attitude, "REFUSED");
            var refund = entrance.queued(".refund", 2000);
            entrance.restore();
            assertEquals(refund, entrance.queued(".refund", 2000));
            entrance.deliver(refund, "APPLIED");
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            assertFalse(f.playerFlags.containsKey("$luddicAttitudeCynical"));
            f.localDocked = true;
            assertTrue(entrance.offersBribe("visitor"));
            entrance.verifyTrace("refund", List.of("credits=3000.0", "credits=5000.0"));
        });
    }

    @Test
    void hesperusCardRestoresTheUnacknowledgedPersonalEffectBeforeItGrantsAccess() {
        fixture(f -> {
            var entrance = new BribeEntrance(f);
            entrance.click("visitor", entrance.card("visitor"), "pay");
            entrance.deliver(entrance.queued(".debit", -2000), "APPLIED");
            var attitude = entrance.queued(".attitude", 1);
            assertEquals("APPLIED", entrance.visitor.apply("visitor", attitude, f.fleet));
            f.localDocked = false;
            CoopGuestMirrorHandle.clearIfSame("visitor", f.fleet);
            entrance.restore();
            assertEquals(attitude, entrance.queued(".attitude", 1));
            assertFalse(f.global.getBoolean(NativeHesperusBribes.MARKER));
            assertFalse(entrance.offersBribe("visitor"));
            CoopGuestMirrorHandle.publish("visitor", f.fleet);
            entrance.deliver(attitude, "APPLIED");
            assertTrue(f.global.getBoolean(NativeHesperusBribes.MARKER));
            entrance.verifyTrace("restored", List.of("credits=3000.0", "attitude=1", "marker=true"));
        });
    }

    private static final class BribeEntrance {
        private static final String ID = "pilgrimage-fixture";
        private final Fixture f;
        private final String other = "other";
        private final Map<String, Object> playerSave = new HashMap<>();
        private final CampaignFleetAPI otherFleet;
        private final MutableValue otherCredits = new MutableValue(7000);
        private CareerTransfers room;
        private CareerTransfers visitor;
        private CareerTransfers bystander;
        private NativeCareerMissions career;
        private CareerBoard board;

        BribeEntrance(Fixture f) {
            this.f = f;
            f.dockAtHesperus();
            f.flags.put("$lpp_deniedHesperusShrineAccess", true);
            var nativeMission = new LuddicPilgrimsPath();
            nativeMission.setCurrentStage(LuddicPilgrimsPath.Stage.VISIT_SHRINES, null, null);
            f.flags.put(NativePilgrimVisits.REF, nativeMission);
            f.intel.add(nativeMission);
            f.save.put(NativeCareerMissions.REFERENCES, new HashMap<>(Map.of(ID, nativeMission)));
            CareerBoard.table(f.save, "owners").put(ID, "visitor");
            CargoAPI otherCargo = proxy(CargoAPI.class, (method, args) -> method.equals("getCredits") ? otherCredits : null);
            otherFleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> otherCargo;
                case "getFleetData" -> f.fleetData;
                case "getContainingLocation" -> f.location;
                case "getLocation" -> f.position;
                case "isAlive" -> true;
                default -> null;
            });
            f.bystanderFleet = otherFleet;
            CoopGuestMirrorHandle.publish("visitor", f.fleet);
            CoopGuestMirrorHandle.publish(other, otherFleet);
            restore();
        }

        void restore() {
            room = new CareerTransfers(f.save, "hesperus-room");
            visitor = new CareerTransfers(playerSave, "hesperus-room");
            bystander = new CareerTransfers(new HashMap<>(), "hesperus-room");
            var entitlements = new CareerEntitlements(f.save, room, null);
            career = new NativeCareerMissions(f.sector, "host", player -> CoopGuestMirrorHandle.current(player) != null,
                    () -> 1000L, () -> 30_000L, room, entitlements,
                    (player, place) -> "visitor".equals(player) && "hesperus".equals(place) && f.localDocked);
            board = new CareerBoard(f.save, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String player) { return career.cards(player); }
                @Override public String execute(String player, CareerBoard.Card card, String choice) {
                    return career.execute(player, card, choice);
                }
            });
            career.scan();
        }

        CareerBoard.Card card(String player) {
            return board.view(player).stream().filter(card -> card.id().equals(ID)).findFirst().orElseThrow();
        }

        boolean offersBribe(String player) {
            return card(player).choices().stream().anyMatch(c -> NativeHesperusReply.BRIBE.equals(c.id()));
        }

        String click(String player, CareerBoard.Card card, String request) {
            return board.apply(player, request, card.id(), card.revision(), NativeHesperusReply.BRIBE);
        }

        CareerTransfers.Effect queued(String suffix, int quantity) {
            var pending = room.pending("visitor");
            assertEquals(1, pending.size());
            var effect = pending.get(0);
            assertTrue(effect.id().startsWith("hesperus-bribe."));
            assertTrue(effect.id().endsWith(suffix));
            assertEquals(quantity, effect.quantity());
            assertTrue(room.pending(other).isEmpty());
            return effect;
        }

        void deliver(CareerTransfers.Effect effect, String receipt) {
            assertEquals("REFUSED", bystander.apply(other, effect, otherFleet));
            room.acknowledge(other, effect.id(), "APPLIED");
            assertEquals("PENDING", room.status(effect.id()));
            assertEquals(receipt, visitor.apply("visitor", effect, f.fleet));
            assertEquals(receipt, visitor.apply("visitor", effect, f.fleet));
            room.acknowledge("visitor", effect.id(), receipt);
            room.acknowledge("visitor", effect.id(), receipt);
            career.scan();
        }

        void verifyTrace(String scenario, List<String> expected) {
            assertEquals(expected, f.hesperusTrace);
            assertTrue(room.pending("visitor").isEmpty());
            assertTrue(room.pending(other).isEmpty());
            assertEquals(7000f, otherCredits.get());
            System.out.println("HESPERUS_TRACE " + scenario + " " + f.hesperusTrace + " otherCredits=" + otherCredits.get());
        }
    }

    @Test
    void cottonBookIsLocalAndAnInterruptedOfferIncrementsAttitudeOnlyOnce() {
        fixture(f -> {
            var effect = new CareerTransfers.Effect("gilead", "visitor", "GILEAD_BOOK", "OFFER", "", 1);
            f.playerFlags.put("$gotBookOfLuddFromCotton", true);
            assertTrue(NativeGileadBook.canOffer(f.sector));
            assertEquals("REFUSED", f.transfers.apply("host", effect, f.fleet));
            f.interruptBook = true;
            assertThrows(IllegalStateException.class, () -> f.transfers.apply("visitor", effect, f.fleet));
            assertEquals(1, f.playerFlags.get("$luddicAttitudePather"));
            assertFalse(f.playerFlags.containsKey("$leftCottonBookInGilead"));
            var afterReload = new CareerTransfers(f.save, "fixture");
            assertEquals("APPLIED", afterReload.apply("visitor", effect, f.fleet));
            assertEquals("APPLIED", afterReload.apply("visitor", effect, f.fleet));
            assertEquals(1, f.playerFlags.get("$luddicAttitudePather"));
            assertEquals(true, f.playerFlags.get("$leftCottonBookInGilead"));
            assertFalse(NativeGileadBook.canOffer(f.sector));
        });
    }

    @Test
    void passingTheOfferingWithoutGivingItStillClosesTheRealBookBranch() {
        fixture(f -> {
            f.playerFlags.put("$gotBookOfLuddFromCotton", true);
            f.playerFlags.put("$luddicAttitudePather", 2);
            var decline = new CareerTransfers.Effect("gilead", "visitor", "GILEAD_BOOK", "CONTINUE", "", 1);
            assertEquals("APPLIED", f.transfers.apply("visitor", decline, f.fleet));
            assertEquals(true, f.playerFlags.get("$leftCottonBookInGilead"));
            assertEquals(2, f.playerFlags.get("$luddicAttitudePather"));
            var other = new CareerTransfers.Effect("late", "visitor", "GILEAD_BOOK", "OFFER", "", 1);
            assertEquals("REFUSED", f.transfers.apply("visitor", other, f.fleet));
            assertEquals(2, f.playerFlags.get("$luddicAttitudePather"));
        });
    }

    private static void fixture(Consumer<Fixture> callback) {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        Global.setFactory(proxy(FactoryAPI.class, (m, a) -> null));
        var fixture = new Fixture();
        try {
            Global.setSector(fixture.sector);
            callback.accept(fixture);
        } finally {
            CoopGuestMirrorHandle.clearIfSame("visitor", fixture.fleet);
            if (fixture.bystanderFleet != null) CoopGuestMirrorHandle.clearIfSame("other", fixture.bystanderFleet);
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
        }
    }

    private static final class Fixture {
        final Map<String, Object> flags = new HashMap<>();
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Object> siteFlags = new HashMap<>();
        final Map<String, Object> playerFlags = new HashMap<>();
        boolean interruptBook;
        boolean interruptVisitFlag;
        boolean transponder;
        boolean inBattle;
        boolean interruptHesperusBribeMarker;
        boolean localDocked;
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        long xp = 25_000_001L;
        int levelUps;
        CampaignFleetAPI bystanderFleet;
        final List<String> hesperusTrace = new ArrayList<>();
        final MutableValue credits = new MutableValue(5000) {
            @Override public void add(float amount) {
                super.add(amount);
                hesperusTrace.add("credits=" + get());
            }
        };
        final LocationAPI location = proxy(LocationAPI.class, (m, a) -> null);
        final Vector2f position = new Vector2f(100f, 100f);
        final CargoAPI cargo = proxy(CargoAPI.class, (m, a) -> "getCredits".equals(m) ? credits : null);
        final FleetDataAPI fleetData = proxy(FleetDataAPI.class, (m, a) -> null);
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
            case "isAlive" -> true;
            case "isTransponderOn" -> transponder;
            case "getBattle" -> inBattle ? proxy(BattleAPI.class, (name, values) -> null) : null;
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            case "getContainingLocation" -> location;
            case "getLocation" -> position;
            default -> null;
        });
        final MemoryAPI global = proxy(MemoryAPI.class, (m, args) -> switch (m) {
            case "get" -> flags.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(flags.get(args[0]));
            case "contains" -> flags.containsKey(args[0]);
            case "getExpire" -> -1f;
            case "unset" -> flags.remove(args[0]);
            case "set" -> {
                flags.put((String) args[0], args[1]);
                if (NativeHesperusBribes.MARKER.equals(args[0])) hesperusTrace.add("marker=" + args[1]);
                if (interruptHesperusBribeMarker && NativeHesperusBribes.MARKER.equals(args[0])) {
                    interruptHesperusBribeMarker = false;
                    throw new IllegalStateException("interrupted after native Hesperus marker was written");
                }
                if (interruptVisitFlag && NativePilgrimVisits.Shrine.BEHOLDER.flag.equals(args[0])) {
                    interruptVisitFlag = false;
                    throw new IllegalStateException("interrupted after the native shrine flag was written");
                }
                yield null;
            }
            default -> null;
        });
        final MemoryAPI playerMemory = proxy(MemoryAPI.class, (m, args) -> switch (m) {
            case "getBoolean" -> Boolean.TRUE.equals(playerFlags.get(args[0]));
            case "getInt" -> playerFlags.getOrDefault(args[0], 0);
            case "set" -> {
                if (interruptBook && "$leftCottonBookInGilead".equals(args[0])) {
                    interruptBook = false;
                    throw new IllegalStateException("fixture interrupted after attitude update");
                }
                playerFlags.put((String) args[0], args[1]);
                if ("$luddicAttitudeCynical".equals(args[0])) hesperusTrace.add("attitude=" + args[1]);
                yield null;
            }
            default -> null;
        });
        final MemoryAPI siteMemory = memory(siteFlags);
        final MemoryAPI killaMemory = memory(new HashMap<>());
        final SectorEntityToken killa = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
            case "getMemoryWithoutUpdate" -> killaMemory;
            case "hasTag" -> Tags.LUDDIC_SHRINE.equals(a[0]);
            case "isAlive" -> true;
            case "getId" -> "killa";
            default -> null;
        });
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (m, args) -> switch (m) {
            case "getXP" -> xp;
            case "getBonusXPUsed" -> 500L;
            case "addXP" -> { xp += ((Long) args[0]) + 500L; yield null; }
            case "levelUpIfNeeded" -> { levelUps++; yield null; }
            default -> null;
        });
        final IntelManagerAPI intelManager = proxy(IntelManagerAPI.class, (m, args) -> switch (m) {
            case "getIntel" -> List.copyOf(intel);
            case "addIntel" -> intel.add((IntelInfoPlugin) args[0]);
            default -> null;
        });
        final SectorEntityToken site = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
            case "getMemoryWithoutUpdate" -> siteMemory;
            case "hasTag" -> Tags.LUDDIC_SHRINE.equals(a[0]);
            case "isAlive" -> true;
            default -> null;
        });
        String marketId;
        String option = "lpp_beholderShrineVisit";
        SectorEntityToken shownTarget = site;
        final MemoryAPI planetMemory = memory(new HashMap<>());
        final PlanetAPI planet = proxy(PlanetAPI.class, (m, a) -> switch (m) {
            case "getMemoryWithoutUpdate" -> planetMemory;
            case "getMarket" -> market();
            case "getContainingLocation" -> location;
            case "getLocation" -> position;
            default -> null;
        });
        final MarketAPI market = proxy(MarketAPI.class, (m, a) -> switch (m) {
            case "getPlanetEntity" -> planet;
            case "getId" -> marketId;
            case "isInEconomy" -> true;
            case "hasTag" -> Tags.LUDDIC_SHRINE.equals(a[0]);
            case "getMemoryWithoutUpdate" -> planetMemory;
            default -> null;
        });
        private MarketAPI market() { return market; }
        final EconomyAPI economy = proxy(EconomyAPI.class,
                (m, a) -> m.equals("getMarket") && a[0].equals(marketId) ? market : null);
        final SectorAPI sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
            case "getPlayerFleet" -> fleet;
            case "getEconomy" -> economy;
            case "getCampaignUI" -> campaignUI();
            case "getPlayerStats" -> stats;
            case "getPlayerMemoryWithoutUpdate" -> playerMemory;
            case "getEntityById" -> switch ((String) a[0]) {
                case "beholder_station" -> site;
                case "killa" -> killa;
                default -> null;
            };
            case "getPersistentData" -> save;
            case "getIntelManager" -> intelManager;
            case "getMemoryWithoutUpdate" -> global;
            default -> null;
        });
        final OptionPanelAPI panel = proxy(OptionPanelAPI.class,
                (m, a) -> m.equals("hasOption") ? option.equals(a[0]) : null);
        final InteractionDialogPlugin plugin = (InteractionDialogPlugin) Proxy.newProxyInstance(
                InteractionDialogPlugin.class.getClassLoader(),
                new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class}, (self, method, args) -> null);
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (m, a) -> switch (m) {
            case "getInteractionTarget" -> shownTarget;
            case "getOptionPanel" -> panel;
            case "getPlugin" -> plugin;
            default -> null;
        });
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class,
                (m, a) -> "getCurrentInteractionDialog".equals(m) && localDocked ? dialog : null);
        final CareerTransfers transfers = new CareerTransfers(save, "fixture");
        final CareerEntitlements entitlements = new CareerEntitlements(save, transfers, null);
        final NativePilgrimVisits visit = new NativePilgrimVisits(sector, entitlements, transfers);
        final Mission mission = new Mission();

        Fixture() {
            flags.put(NativePilgrimVisits.REF, mission);
            flags.put("$lpp_inProgress", true);
        }

        private CampaignUIAPI campaignUI() { return ui; }

        void dockAtHesperus() {
            marketId = "hesperus";
            shownTarget = planet;
            localDocked = true;
            planetMemory.set("$tradeMode", "OPEN");
        }

        private final class Mission extends LuddicPilgrimsPath {
            Stage stage = Stage.VISIT_SHRINES;
            boolean interrupt;
            Mission() { num_rewards_given = 2; }
            int rewardCount() { return num_rewards_given; }
            @Override public Object getCurrentStage() { return stage; }
            @Override public int getNumberOfShrinesVisited() { return intel.size() + 5; }
            @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
                if (interrupt) throw new IllegalStateException("interrupted stage transition");
                if (Boolean.TRUE.equals(Fixture.this.flags.get("$lpp_visitedAllShrines"))) stage = Stage.RETURN_TO_GILEAD;
            }
        }
    }

    private static MemoryAPI memory(Map<String, Object> fields) {
        return proxy(MemoryAPI.class, (m, args) -> switch (m) {
            case "get" -> fields.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(fields.get(args[0]));
            case "set" -> fields.put((String) args[0], args[1]);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, m, args) -> {
            var value = result.apply(m.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(m.getReturnType()) : value;
        }));
    }
}
