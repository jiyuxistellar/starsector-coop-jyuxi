package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.SetStoryOption;
import com.fs.starfarer.api.plugins.LevelupPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.combat.CoopBattleResult;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyProbeTest {
    private FactoryAPI priorFactory;
    private SettingsAPI priorSettings;
    private SectorAPI priorSector;

    @BeforeEach
    void enterCampaign() {
        priorFactory = Global.getFactory();
        priorSettings = Global.getSettings();
        priorSector = Global.getSector();
        Global.setFactory(controlled(FactoryAPI.class, (name, args) ->
                name.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
        var levels = proxy(LevelupPlugin.class, Map.of("getMaxLevel", 15));
        Global.setSettings(controlled(SettingsAPI.class, (name, args) -> switch (name) {
            case "getBonusXP" -> "gaProbe_confront".equals(args[0]) ? 1f : 0f;
            case "getLevelupPlugin" -> levels;
            case "getFloat" -> 10_000f;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
    }

    @AfterEach
    void leaveCampaign() {
        CoopGuestMirrorHandle.clear();
        Global.setFactory(priorFactory);
        Global.setSettings(priorSettings);
        Global.setSector(priorSector);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void authenticPickupRestoresItsCarrierAndTheOfflineEscrowRecipientEarnsStockPaymentOnce(boolean legacyReceipt) {
        var f = new Fixture();
        assertFalse(f.take(f.atAcademy, "A"));
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.take(f.atProbe, "A"));
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertTrue(CoopAcademyProbe.pending(f.sector, "probe"));
        assertEquals(0, f.fadeScripts);
        f.mission.interrupt = false;
        var reopened = new CareerTransfers(f.save, "room");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertEquals(1, f.fadeScripts);
        assertTrue(f.probeTags.contains(Tags.FADING_OUT_AND_EXPIRING));
        assertEquals("A", f.custody.get("probe").holder());
        assertFalse(f.take(f.atProbe, "C"));
        var absent = f.custody.presence("probe", false, 10);
        assertFalse(f.custody.take("probe", absent.version(), "B", 12, 5));
        assertTrue(f.custody.take("probe", absent.version(), "B", 20, 5));
        assertFalse(f.custody.take("probe", absent.version(), "C", 20, 5));
        assertFalse(f.deliver(f.atAcademy, "A", "ga_market"));
        assertFalse(f.deliver(f.atAcademy, "B", "port_tse"));
        var restoredCustody = new ResearchCustody(f.save);
        absent = restoredCustody.presence("probe", false, 21);
        assertTrue(restoredCustody.take("probe", absent.version(), "C", 26, 5));
        assertFalse(f.deliver(f.atAcademy, "B", "ga_market"));
        assertFalse(f.deliver(f.atAcademy, "H", "ga_market"));
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.deliver(f.atAcademy, "C", "ga_market"));
        assertSame(GAProbePackage.Stage.COMPLETED, f.mission.getCurrentStage());
        assertNull(f.global.get("$gaProbe_ref"));
        assertTrue(f.custody.deliveryPending("probe"));
        assertEquals(0f, f.hostCredits.get());
        assertTrue(f.reputation.isEmpty());
        var deliveries = CareerBoard.table(f.save, "academyProbeDeliveries");
        assertNotNull(deliveries.get("probe"));
        if (legacyReceipt) deliveries.put("probe", CoopNexCommandLedger.json(Map.of("player", "C", "credits", 47_000)));
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertEquals("DELIVERED", f.custody.get("probe").state());
        assertTrue(reopened.pending("A").isEmpty());
        assertTrue(reopened.pending("B").isEmpty());
        assertTrue(reopened.pending("H").isEmpty());
        assertEquals(3, reopened.pending("C").size());
        var actorSave = new HashMap<String, Object>();
        Global.setSector(f.sectorFor(f.atAcademy));
        for (var effect : reopened.pending("C")) {
            var actor = new CareerTransfers(actorSave, "guest-C");
            assertEquals("REFUSED", actor.apply("A", effect, f.atAcademy));
            assertEquals("REFUSED", actor.apply("B", effect, f.atAcademy));
            assertEquals("APPLIED", actor.apply("C", effect, f.atAcademy));
            assertEquals("APPLIED", new CareerTransfers(actorSave, "guest-C").apply("C", effect, f.atAcademy));
        }
        assertEquals(47_000f, f.actorCredits.get());
        assertEquals(List.of(new RepChange(f.officer, RepRewards.VERY_HIGH),
                new RepChange(Factions.INDEPENDENT, RepRewards.MEDIUM)), f.reputation);
    }

    @Test
    void anotherVariantOrUnconfirmedOldPackageCannotUseTheNewGuestAction() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        assertFalse(f.take(f.atProbe, "A"));
        assertSame(GAProbePackage.Stage.GO_TO_PROBE, f.mission.getCurrentStage());
        f.mission.variationIs(GAProbePackage.Variation.BASIC);
        f.global.set("$gaProbe_canReturn", true);
        f.mission.checkStageChangesAndTriggers(null, null);
        var unknown = new ResearchCustody(new HashMap<>());
        assertEquals("UNKNOWN", unknown.observe("missing", "RETURN_TO_ACADEMY", true, false, "H").state());
        assertFalse(CoopAcademyProbe.canDeliver(f.sector, f.mission, f.atAcademy, "missing", "A",
                CoopAcademyProbe.DELIVER, "ga_market"::equals, unknown));
        CareerBoard.table(f.save, "owners").put("probe", "A");
        var stockGuard = new CoopAcademyProbe();
        assertTrue(stockGuard.execute("greeting", null, List.of(), Map.of()));
        CareerBoard.table(f.save, "owners").put("probe", "H");
        assertFalse(stockGuard.execute("greeting", null, List.of(), Map.of()));
    }

    @ParameterizedTest
    @EnumSource(GAProbePackage.Variation.class)
    void originalProbeCreationAndAcceptanceKeepTheActionForEachNativeRoll(GAProbePackage.Variation branch) {
        var f = new Fixture();
        float oldExplosion = GAProbePackage.PROB_IT_BLEW_UP;
        float oldMissing = GAProbePackage.PROB_MISSING;
        float oldScavengers = GAProbePackage.PROB_SCAVENGER;
        float oldPathers = GAProbePackage.PROB_PATHERS;
        try {
            GAProbePackage.PROB_IT_BLEW_UP = branch == GAProbePackage.Variation.IT_BLEW_UP ? 1f : 0f;
            GAProbePackage.PROB_MISSING = branch == GAProbePackage.Variation.PACKAGE_MISSING ? 1f : 0f;
            GAProbePackage.PROB_SCAVENGER = branch == GAProbePackage.Variation.SCAVENGER ? 1f : 0f;
            GAProbePackage.PROB_PATHERS = 1f;
            var system = proxy(StarSystemAPI.class, Map.of("getNameWithNoType", "original probe system",
                    "getNameWithLowercaseTypeShort", "original probe system", "getLocation", new Vector2f(160_000f, 0f)));
            var terrain = proxy(CampaignTerrainAPI.class, Map.of("getStarSystem", system,
                    "getContainingLocation", f.probeLocation, "getLocation", new Vector2f(10, 0),
                    "getLocationInHyperspace", system.getLocation()));
            var nativeMission = new GAProbePackage() {
                @Override public CampaignTerrainAPI pickTerrain() { return terrain; }
                @Override public SectorEntityToken spawnEntity(String id, LocData data) {
                    assertEquals(Entities.GENERIC_PROBE, id);
                    return f.probe;
                }
                @Override public SectorEntityToken spawnDebrisField(float radius, float density, LocData data) { return null; }
                @Override public void spawnShipGraveyard(String faction, int min, int max, LocData data) { }
                @Override protected String getObjectNameWithType() { return "an asteroid field"; }
                @Override protected boolean shouldSendUpdateForStage(Object id) { return false; }
            };
            nativeMission.setMissionId("gaProbe");
            nativeMission.setGenRandom(new Random(93L));
            nativeMission.setPersonOverride(f.officer);
            f.global.unset("$gaProbe_ref");
            nativeMission.createAndAbortIfFailed(f.academy.getMarket(), false);
            assertFalse(nativeMission.isMissionCreationAborted());
            assertSame(nativeMission, f.global.get("$gaProbe_ref"));
            assertTrue(CoopAcademyProbe.supported(nativeMission));
            String action = switch (branch) {
                case BASIC -> CoopAcademyProbe.TAKE;
                case SCAVENGER -> CoopAcademyProbe.TRACE_SCAVENGER;
                case IT_BLEW_UP -> CoopAcademyProbe.TAKE_DAMAGED;
                case PACKAGE_MISSING -> CoopAcademyProbe.INSPECT;
            };
            assertEquals(action, CoopAcademyProbe.pickupChoice(nativeMission));
            f.save.put(NativeCareerMissions.REFERENCES, Map.of("probe", nativeMission));
            CareerBoard.table(f.save, "owners").put("probe", "A");
            nativeMission.accept(null, null);
            assertEquals(GAProbePackage.Stage.GO_TO_PROBE, nativeMission.getCurrentStage());
            assertTrue(CoopAcademyProbe.assignmentSupported(f.sector, nativeMission));
            assertTrue(f.targetMemory.getBoolean("$gaProbe_probe"));
            assertEquals(branch == GAProbePackage.Variation.IT_BLEW_UP,
                    CoopAcademyProbePather.authentic(nativeMission));
        } finally {
            GAProbePackage.PROB_IT_BLEW_UP = oldExplosion;
            GAProbePackage.PROB_MISSING = oldMissing;
            GAProbePackage.PROB_SCAVENGER = oldScavengers;
            GAProbePackage.PROB_PATHERS = oldPathers;
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theExplosionWithoutPathersPaysTheExactStockChoiceToTheCarrier(boolean claimsBonus) {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.IT_BLEW_UP);
        f.mission.setCreditReward(47_001);
        f.mission.hazardPayIs(23_500);
        CareerBoard.table(f.save, "owners").put("probe", "A");
        assertTrue(CoopAcademyProbe.supported(f.mission));
        assertEquals(CoopAcademyProbe.TAKE_DAMAGED, CoopAcademyProbe.pickupChoice(f.mission));
        assertTrue(new CoopAcademyProbe().execute("gaProbe_blewUp4", null, List.of(), Map.of()));
        assertFalse(f.take(f.atProbe, "A"));
        assertTrue(f.take(f.atProbe, "A", CoopAcademyProbe.TAKE_DAMAGED));
        assertEquals(1, f.fadeScripts);
        assertEquals("A", f.custody.get("probe").holder());
        assertFalse(f.deliver(f.atAcademy, "B", "ga_market", CoopAcademyProbe.DELIVER_HAZARD));
        assertFalse(f.deliver(f.atAcademy, "A", "elsewhere", CoopAcademyProbe.DELIVER_HAZARD));
        f.mission.hazardPayIs(23_501);
        assertFalse(f.deliver(f.atAcademy, "A", "ga_market", CoopAcademyProbe.DELIVER_HAZARD));
        f.mission.hazardPayIs(23_500);
        String choice = claimsBonus ? CoopAcademyProbe.DELIVER_HAZARD : CoopAcademyProbe.DELIVER;
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.deliver(f.atAcademy, "A", "ga_market", choice));
        f.mission.interrupt = false;
        for (int i = 0; i < 2; i++) CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers);
        assertSame(GAProbePackage.Stage.COMPLETED, f.mission.getCurrentStage());
        assertEquals("DELIVERED", f.custody.get("probe").state());
        assertEquals(0f, f.hostCredits.get());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertTrue(f.transfers.pending("C").isEmpty());
        assertEquals(3, f.transfers.pending("A").size());
        var actorSave = new HashMap<String, Object>();
        Global.setSector(f.sectorFor(f.atAcademy));
        for (var effect : f.transfers.pending("A")) {
            assertEquals("APPLIED", new CareerTransfers(actorSave, "guest-A").apply("A", effect, f.atAcademy));
            assertEquals("APPLIED", new CareerTransfers(actorSave, "guest-A").apply("A", effect, f.atAcademy));
        }
        assertEquals(claimsBonus ? 70_501f : 47_001f, f.actorCredits.get());
    }

    @Test
    void aPendingOrAlreadySpawnedPatherEncounterCannotUseTheExplosionShortcut() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.IT_BLEW_UP);
        f.mission.beginStageTrigger(GAProbePackage.Stage.GO_TO_PROBE);
        f.mission.triggerFleetMakeImportant("$gaProbe_patherMissionInProgress", GAProbePackage.Stage.GO_TO_PROBE);
        f.mission.endTrigger();
        assertFalse(CoopAcademyProbe.supported(f.mission));
        assertFalse(f.take(f.atProbe, "A", CoopAcademyProbe.TAKE_DAMAGED));
        var trigger = f.mission.getTriggers().remove(0);
        var context = new MissionTrigger.TriggerActionContext(f.mission);
        context.fleet = f.scavenger;
        for (var action : trigger.getActions()) action.doAction(context);
        assertFalse(CoopAcademyProbe.supported(f.mission));
        assertFalse(f.take(f.atProbe, "A", CoopAcademyProbe.TAKE_DAMAGED));
        assertSame(GAProbePackage.Stage.GO_TO_PROBE, f.mission.getCurrentStage());
    }

    @Test
    void missingInstrumentUsesOnlyTheOriginalObserversEvidenceAndNativePayout() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.PACKAGE_MISSING);
        assertEquals(CoopAcademyProbe.INSPECT, CoopAcademyProbe.pickupChoice(f.mission));
        assertFalse(f.take(f.atProbe, "A"));
        assertFalse(f.take(f.atAcademy, "A", CoopAcademyProbe.INSPECT));
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.take(f.atProbe, "A", CoopAcademyProbe.INSPECT));
        f.mission.interrupt = false;
        var reopened = new CareerTransfers(f.save, "room");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertEquals(1, f.fadeScripts);
        assertEquals("A", CareerBoard.table(f.save, "academyProbeObservations").get("probe"));
        assertFalse(CoopAcademyProbe.carrying(f.sector, f.mission, f.custody.get("probe")),
                "telemetry does not become a transferable instrument package");
        assertFalse(f.deliver(f.atAcademy, "A", "ga_market"));
        assertFalse(f.deliver(f.atAcademy, "B", "ga_market", CoopAcademyProbe.REPORT));
        assertFalse(f.deliver(f.atAcademy, "A", "port_tse", CoopAcademyProbe.REPORT));
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.deliver(f.atAcademy, "A", "ga_market", CoopAcademyProbe.REPORT));
        assertSame(GAProbePackage.Stage.COMPLETED, f.mission.getCurrentStage());
        assertEquals(0f, f.hostCredits.get());
        assertTrue(f.reputation.isEmpty());
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"));
        assertTrue(reopened.pending("B").isEmpty());
        var planned = reopened.pending("A");
        assertEquals(3, planned.size());
        assertEquals(47_000, planned.stream().filter(effect -> "CREDITS".equals(effect.kind())).findFirst().orElseThrow().quantity());
        assertTrue(planned.stream().allMatch(effect -> "CREDITS".equals(effect.kind())
                || CoopAcademyProbe.REPUTATION_EFFECT.equals(effect.kind())));
    }

    @Test
    void roomPossessionWithoutARecordedInspectionDoesNotProveTheReport() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.PACKAGE_MISSING);
        f.global.set("$gaProbe_canReturn", true);
        f.mission.checkStageChangesAndTriggers(null, null);
        assertEquals("HELD", f.custody.observe("probe", "RETURN_TO_ACADEMY", true, true, "A").state());
        assertFalse(f.deliver(f.atAcademy, "A", "ga_market", CoopAcademyProbe.REPORT));
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertTrue(f.transfers.pending("A").isEmpty());
    }

    @Test
    void onlyTheAuthenticStockScavengerQuietlyReturnsThePackageToTheOriginalGuest() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        CareerBoard.table(f.save, "owners").put("probe", "A");
        var stock = f.scavengerTrigger();
        assertFalse(stock.getCondition().conditionsMet(), "the host is outside the original search radius");
        CoopAcademyProbe.bindScavengerRange(f.sector, f.mission, "probe", "H");
        CoopGuestMirrorHandle.publish("B", f.atProbe);
        assertFalse(stock.getCondition().conditionsMet());
        CoopGuestMirrorHandle.publish("A", f.atProbe);
        assertTrue(stock.getCondition().conditionsMet(), "the real stock spawn is now keyed to the owner");
        assertFalse(f.take(f.atProbe, "A", CoopAcademyProbe.TRACE_SCAVENGER));
        f.spawnScavenger(stock);

        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.take(f.atProbe, "A", CoopAcademyProbe.TRACE_SCAVENGER));
        assertSame(GAProbePackage.Stage.FIND_SCAVENGER, f.mission.getCurrentStage());
        assertFalse(f.global.getBoolean("$gaProbe_canReturn"));
        assertTrue(CoopAcademyProbe.traceLocked(f.sector, f.mission, "probe"));
        f.mission.interrupt = false;
        var reopened = new CareerTransfers(f.save, "room");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertEquals(1, f.fadeScripts);
        f.probePresent = false;
        assertFalse(f.contact(f.atProbe, "B"));
        assertFalse(f.contact(f.atAcademy, "A"));
        var decoy = f.scavenger(ApiProxies.memory(new HashMap<>(Map.of("$gaProbe_scavenger", true,
                MemFlags.MEMORY_KEY_LOW_REP_IMPACT + "_gaProbe", true, Misc.DEFEAT_TRIGGERS, List.of("gaProbeScavengerDefeated")))));
        f.probeFleets.set(0, decoy);
        assertFalse(f.contact(f.atProbe, "A"), "the same ID and the stock flags do not prove the original fleet");
        f.probeFleets.set(0, f.scavenger);

        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> f.contact(f.atProbe, "A"));
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertTrue(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        f.mission.interrupt = false;
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertEquals("A", f.custody.get("probe").holder());
        assertTrue(CoopAcademyProbe.carrying(f.sector, f.mission, f.custody.get("probe")));
        assertFalse(f.contact(f.atProbe, "A"));
        assertTrue(f.deliver(f.atAcademy, "A", "ga_market"));
        assertEquals("DELIVERED", f.custody.get("probe").state());
        assertEquals(3, reopened.pending("A").size());
        assertTrue(reopened.pending("B").isEmpty());
        assertEquals(0f, f.hostCredits.get());
    }

    @Test
    void theOriginalGuestCanRecoverFromTheScavengerOnlyAfterAnAuthenticatedFullDefeat() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        CareerBoard.table(f.save, "owners").put("probe", "A");
        f.spawnScavenger(f.scavengerTrigger());
        assertTrue(f.take(f.atProbe, "A", CoopAcademyProbe.TRACE_SCAVENGER));
        String target = f.scavenger.getId();
        CoopEncounterRounds.seal(f.save, "older", "", "A", "A", Set.of("A"), Set.of(target));
        CoopEncounterRounds.confirmCasualties(f.save, "older", "A", target, 99L, Set.of("recorded-ship"));
        CoopEncounterRounds.confirmDefeat(f.save, "older", "A", target, 99L);
        CoopEncounterRounds.seal(f.save, "other", "", "B", "B", Set.of("A", "B"), Set.of(target));
        CoopEncounterRounds.confirmCasualties(f.save, "other", "B", target, 101L, Set.of("recorded-ship"));
        CoopEncounterRounds.confirmDefeat(f.save, "other", "B", target, 101L);
        CoopEncounterRounds.seal(f.save, "first", "", "A", "A", Set.of("A", "B"), Set.of(target));
        CoopEncounterRounds.confirmCasualties(f.save, "first", "A", target, 102L, Set.of("recorded-ship"));
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers);
        assertSame(GAProbePackage.Stage.FIND_SCAVENGER, f.mission.getCurrentStage());
        assertFalse(f.global.getBoolean("$gaProbe_canReturn"));

        CoopEncounterRounds.seal(f.save, "next", "first", "B", "A", Set.of("A", "B"), Set.of(target));
        CoopEncounterRounds.confirmCasualties(f.save, "next", "A", target, 103L, Set.of("recorded-ship"));
        CoopEncounterRounds.confirmDefeat(f.save, "next", "A", target, 103L);
        f.probeFleets.clear();
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers));
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertFalse(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        assertTrue(CoopAcademyProbe.pending(f.sector, "probe"));
        f.mission.interrupt = false;
        var reloaded = new ResearchCustody(f.save);
        for (int i = 0; i < 2; i++) CoopAcademyProbe.advance(f.sector, f.mission, "probe", reloaded, f.transfers);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"));
        assertEquals("A", reloaded.get("probe").holder());
        assertFalse(f.deliver(f.atAcademy, "B", "ga_market"));
        assertTrue(f.deliver(f.atAcademy, "A", "ga_market"));
        assertEquals(3, f.transfers.pending("A").size());
        assertTrue(f.transfers.pending("B").isEmpty());
        assertEquals(0f, f.hostCredits.get());
    }

    @Test
    void aSettledGuestVictoryMustRemoveAnOriginalScavengerShipFromTheExactHostRoster() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        CareerBoard.table(f.save, "owners").put("probe", "A");
        f.spawnScavenger(f.scavengerTrigger());
        assertTrue(f.take(f.atProbe, "A", CoopAcademyProbe.TRACE_SCAVENGER));
        String target = f.scavenger.getId();
        CoopEncounterRounds.seal(f.save, "battle", "", "A", "A", Set.of("A", "B"), Set.of(target));
        CoopEncounterRounds.confirmCasualties(f.save, "battle", "A", target, 105L, Set.of("recorded-ship"));
        var journal = new HashMap<String, String>(Map.of("battle:phase", "CLOSED", "battle:settlement", "READY", "battle:outcome", "LOSS"));
        f.save.put("coop.delegatedBattleJournal.v1", journal);
        var reported = List.of(new CoopFleetSnapshot.Member("surviving-ship", "hull", "variant", "Survivor", "", 0.5f, 0.5f));
        var exact = List.of(new CoopBattleResult.SurvivingFleet(target, reported, true));
        var victory = new CoopBattleResult("battle", "A", "WIN", 4, List.of(), exact);
        assertTrue(f.scavengerMembers.removeIf(member -> "recorded-ship".equals(member.getId())));

        CoopAcademyProbe.reconciledScavengerCombat(f.sector, victory);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"));
        CoopEncounterRounds.settleCasualtyReturn(f.save, "battle", "A", target);
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, victory);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"), "a loss cannot fire the stock winning-path effects");
        journal.put("battle:outcome", "WIN");
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, new CoopBattleResult("battle", "B", "WIN", 2, List.of(), exact));
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, new CoopBattleResult("battle", "A", "WIN", 4, List.of(),
                List.of(new CoopBattleResult.SurvivingFleet(target, reported))));
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"), "a foreign player or variant-only result cannot record the loss");
        f.scavengerMembers.add(proxy(FleetMemberAPI.class, Map.of("getId", "recorded-ship")));
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, victory);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"), "a tactical disable without a campaign removal cannot record the loss");
        assertSame(GAProbePackage.Stage.FIND_SCAVENGER, f.mission.getCurrentStage());

        assertTrue(f.scavengerMembers.removeIf(member -> "recorded-ship".equals(member.getId())));
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, victory);
        assertTrue(CoopAcademyProbe.pending(f.sector, "probe"));
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers));
        f.mission.interrupt = false;
        var reloaded = new ResearchCustody(f.save);
        for (int i = 0; i < 2; i++) CoopAcademyProbe.advance(f.sector, f.mission, "probe", reloaded, f.transfers);
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertEquals("A", reloaded.get("probe").holder());
        assertEquals(List.of(f.scavenger), f.probeFleets);
        assertFalse(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        assertFalse(Misc.getDefeatTriggers(f.scavenger, false).contains("gaProbeScavengerDefeated"));
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void guestCombatBeforeInspectingTheProbeUsesTheOriginalCampaignTarget(boolean entireFleetLost) {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        var owners = CareerBoard.table(f.save, "owners");
        owners.put("probe", "A");
        f.spawnScavenger(f.scavengerTrigger());
        String target = f.scavenger.getId();
        String round = "early-guest";
        CoopEncounterRounds.seal(f.save, round, "", "A", "A", Set.of("A", "B", "C"), Set.of(target));
        var reported = List.of(new CoopFleetSnapshot.Member("surviving-ship", "hull", "variant", "Survivor", "", 0.5f, 0.5f));
        var result = new CoopBattleResult(round, "A", "WIN", 4, entireFleetLost ? List.of(target) : List.of(),
                entireFleetLost ? List.of() : List.of(new CoopBattleResult.SurvivingFleet(target, reported, true)));
        var journal = new HashMap<String, String>(Map.of(round + ":phase", "CLOSED", round + ":settlement", "READY", round + ":outcome", "WIN"));
        f.save.put("coop.delegatedBattleJournal.v1", journal);
        CoopEncounterRounds.confirmCasualties(f.save, round, "A", target, 105L,
                entireFleetLost ? Set.of("recorded-ship", "surviving-ship") : Set.of("recorded-ship"));
        CoopEncounterRounds.settleCasualtyReturn(f.save, round, "A", target);
        if (entireFleetLost) {
            journal.put(round + ":targetDefeated", target);
            CoopEncounterRounds.confirmDefeat(f.save, round, "A", target, 105L);
            CoopEncounterRounds.settleDefeatReturn(f.save, round, "A", target);
        }
        CoopAcademyProbe.bindEarlyScavengerCombat(f.sector, round, "B", target);
        CoopAcademyProbe.bindEarlyScavengerCombat(f.sector, round, "A", "wrong-fleet");
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, result);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"), "the stock target and battle owner must match at commitment");
        CoopAcademyProbe.bindEarlyScavengerCombat(f.sector, round, "A", target);
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, result);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"), "an intact host fleet cannot award the package");

        assertTrue(f.scavengerMembers.removeIf(member -> "recorded-ship".equals(member.getId())));
        if (entireFleetLost) f.scavengerAlive = false;
        owners.put("probe", "C");
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, result);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"), "the campaign executor must still own the mission");
        owners.put("probe", "A");
        CoopAcademyProbe.reconciledScavengerCombat(f.sector, result);
        assertTrue(CoopAcademyProbe.pending(f.sector, "probe"));
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers));
        f.mission.interrupt = false;
        var restored = new ResearchCustody(f.save);
        for (int i = 0; i < 2; i++) CoopAcademyProbe.advance(f.sector, f.mission, "probe", restored, f.transfers);
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertFalse(f.global.getBoolean("$gaProbe_scavengerTookIt"));
        assertFalse(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        assertEquals(1, f.fadeScripts);
        assertEquals("A", restored.get("probe").holder());
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"));
    }

    @Test
    void theEarlyStockConfrontationChargesTheNearbyGuestAndSurvivesBothReceipts() {
        var f = new Fixture();
        var nativeOption = new SetStoryOption.BaseOptionStoryPointActionDelegate(null,
                new SetStoryOption.StoryOptionParams("gaProbe_confront", 1, "gaProbe_confront", "general", ""));
        assertEquals(1, nativeOption.getRequiredStoryPoints());
        assertEquals(1f, nativeOption.getBonusXPFraction());
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        CareerBoard.table(f.save, "owners").put("probe", "A");
        f.spawnScavenger(f.scavengerTrigger());
        var existing = f.custody.get("probe");
        assertTrue(CoopAcademyProbeEarly.choice(f.sector, f.mission, "probe", "B", f.atProbe, existing).isEmpty());
        assertTrue(CoopAcademyProbeEarly.choice(f.sector, f.mission, "probe", "A", f.atAcademy, existing).isEmpty());
        String choice = CoopAcademyProbeEarly.choice(f.sector, f.mission, "probe", "A", f.atProbe, existing);
        assertFalse(choice.isEmpty());
        assertTrue(CoopAcademyProbeEarly.begin(f.sector, f.mission, "probe", "A", f.atProbe, choice, f.custody, f.transfers));
        var fee = f.transfers.pending("A").get(0);
        var guestSave = new HashMap<String, Object>();
        Global.setSector(f.sectorFor(f.atProbe));
        assertEquals("WAIT", new CareerTransfers(guestSave, "A").apply("A", fee, f.atAcademy));
        assertEquals("REFUSED", new CareerTransfers(new HashMap<>(), "A").apply("A", fee, f.atProbe),
                "the authoritative fleet lacks the local mirror identity");
        var mirrorMemory = ApiProxies.memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, f.scavenger.getId())));
        f.probeFleets.set(0, f.scavenger(mirrorMemory));
        f.interruptSpend = true;
        assertThrows(IllegalStateException.class, () -> new CareerTransfers(guestSave, "A").apply("A", fee, f.atProbe));
        f.interruptSpend = false;
        assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", fee, f.atProbe));
        assertEquals("APPLIED", new CareerTransfers(guestSave, "A").apply("A", fee, f.atProbe));
        assertEquals(1, f.points);
        assertEquals(70L, f.bonus);
        assertEquals(60L, f.deferred);

        Global.setSector(f.sector);
        f.probeFleets.set(0, f.scavenger);
        f.transfers.acknowledge("B", fee.id(), "APPLIED");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers);
        assertSame(GAProbePackage.Stage.GO_TO_PROBE, f.mission.getCurrentStage());
        assertFalse(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        f.transfers.acknowledge("A", fee.id(), "APPLIED");
        f.mission.interrupt = true;
        assertThrows(IllegalStateException.class, () -> CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers));
        assertSame(GAProbePackage.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
        assertTrue(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        assertFalse(f.global.getBoolean("$gaProbe_scavengerTookIt"));
        f.mission.interrupt = false;
        var reconstructed = new CareerTransfers(f.save, "room");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reconstructed);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reconstructed);
        assertEquals(1, f.fadeScripts);
        assertEquals("A", f.custody.get("probe").holder());
        assertTrue(f.deliver(f.atAcademy, "A", "ga_market"));
        assertEquals(3, reconstructed.pending("A").size());
        assertTrue(reconstructed.pending("B").isEmpty());
    }

    private record RepChange(Object target, float delta) { }

    @Test
    void aLateScavengerSpendAfterTheOriginalFailureRefundsOnlyThatGuestsPointAndExperience() {
        var f = new Fixture();
        f.mission.variationIs(GAProbePackage.Variation.SCAVENGER);
        CareerBoard.table(f.save, "owners").put("probe", "A");
        f.spawnScavenger(f.scavengerTrigger());
        var entry = f.custody.get("probe");
        var option = CoopAcademyProbeEarly.choice(f.sector, f.mission, "probe", "A", f.atProbe, entry);
        assertTrue(CoopAcademyProbeEarly.begin(f.sector, f.mission, "probe", "A", f.atProbe, option, f.custody, f.transfers));
        var debit = f.transfers.pending("A").get(0);
        var guest = new HashMap<String, Object>();
        var mirror = ApiProxies.memory(new HashMap<>(Map.of(CoopMirrorTags.NPC_MIRROR_TAG, f.scavenger.getId())));
        f.probeFleets.set(0, f.scavenger(mirror));
        Global.setSector(f.sectorFor(f.atProbe));
        assertEquals("APPLIED", new CareerTransfers(guest, "A").apply("A", debit, f.atProbe));
        assertEquals(1, f.points);
        assertEquals(70L, f.bonus);
        assertEquals(60L, f.deferred);

        Global.setSector(f.sector);
        f.probeFleets.set(0, f.scavenger);
        f.mission.addFailureStages(GAProbePackage.Stage.FAILED);
        f.mission.setCurrentStage(GAProbePackage.Stage.FAILED, null, null);
        assertFalse(f.mission.getResult().success);
        f.transfers.acknowledge("B", debit.id(), "APPLIED");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, f.transfers);
        assertEquals(List.of(debit), f.transfers.pending("A"));
        f.transfers.acknowledge("A", debit.id(), "APPLIED");
        var reopened = new CareerTransfers(f.save, "room");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        var refunds = reopened.pending("A");
        assertEquals(List.of(debit.id() + ".refund"), refunds.stream().map(CareerTransfers.Effect::id).toList());
        var refund = refunds.get(0);
        assertEquals(1, refund.quantity());
        assertTrue(reopened.pending("B").isEmpty());
        assertTrue(reopened.pending("H").isEmpty());
        Global.setSector(f.sectorFor(f.atAcademy));
        assertEquals("REFUSED", new CareerTransfers(guest, "A").apply("B", refund, f.atAcademy));
        assertEquals("APPLIED", new CareerTransfers(guest, "A").apply("A", refund, f.atAcademy));
        assertEquals("APPLIED", new CareerTransfers(guest, "A").apply("A", refund, f.atAcademy));
        assertEquals(2, f.points);
        assertEquals(10L, f.bonus);
        assertEquals(20L, f.deferred);
        Global.setSector(f.sector);
        reopened.acknowledge("A", refund.id(), "APPLIED");
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        CoopAcademyProbe.advance(f.sector, f.mission, "probe", f.custody, reopened);
        assertFalse(CoopAcademyProbe.pending(f.sector, "probe"));
        assertTrue(reopened.pending("A").isEmpty());
        assertFalse(f.scavengerMemory.getBoolean("$gavePackageToPlayer"));
        assertEquals("BEFORE", f.custody.get("probe").state());
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final MemoryAPI targetMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI officerMemory = ApiProxies.memory(new HashMap<>());
        final MutableValue hostCredits = new MutableValue();
        final MutableValue actorCredits = new MutableValue();
        final HashSet<Object> probeTags = new HashSet<>();
        final List<RepChange> reputation = new ArrayList<>();
        final List<CampaignFleetAPI> probeFleets = new ArrayList<>();
        final LocationAPI probeLocation = proxy(LocationAPI.class, Map.of("getFleets", probeFleets, "getId", "probe-system"));
        final LocationAPI academyLocation = proxy(LocationAPI.class, Map.of("getFleets", List.of()));
        final CampaignFleetAPI atProbe = fleet(probeLocation, new MutableValue());
        final CampaignFleetAPI atAcademy = fleet(academyLocation, actorCredits);
        final CampaignFleetAPI host = fleet(academyLocation, hostCredits);
        final ResearchCustody custody = new ResearchCustody(save);
        final CareerTransfers transfers = new CareerTransfers(save, "room");
        final Probe mission = new Probe();
        final PersonAPI officer;
        final FactionAPI independent = proxy(FactionAPI.class, Map.of("getId", Factions.INDEPENDENT));
        final MemoryAPI scavengerMemory = ApiProxies.memory(new HashMap<>());
        final List<FleetMemberAPI> scavengerMembers = new ArrayList<>(List.of(
                proxy(FleetMemberAPI.class, Map.of("getId", "recorded-ship")),
                proxy(FleetMemberAPI.class, Map.of("getId", "surviving-ship"))));
        final CampaignFleetAPI scavenger = scavenger(scavengerMemory);
        final SectorEntityToken probe;
        final SectorEntityToken academy;
        final SectorAPI sector;
        int fadeScripts;
        boolean probePresent = true;
        boolean scavengerAlive = true;
        boolean interruptSpend;
        int points = 2;
        long bonus = 10L;
        long deferred = 20L;
        final MutableCharacterStatsAPI stats = controlled(MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
            case "isPlayerStats" -> true;
            case "getStoryPoints" -> points;
            case "getLevel" -> 10;
            case "getBonusXp" -> bonus;
            case "getDeferredBonusXp" -> deferred;
            case "getTotalBonusAndDeferredXPForStoryPoint" -> 100L;
            case "getBonusXPForSpendingStoryPointBeforeSpendingIt" -> 60L;
            case "setStoryPoints" -> { points = (int) args[0]; yield null; }
            case "setBonusXp" -> { bonus = (long) args[0]; yield null; }
            case "setDeferredBonusXp" -> { deferred = (long) args[0]; yield null; }
            case "spendStoryPoints" -> {
                assertEquals(1, args[0]);
                assertEquals(1f, args[4]);
                points--;
                bonus += 60;
                deferred += 40;
                if (interruptSpend) throw new IllegalStateException("interrupted after the stock point and experience change");
                yield null;
            }
            default -> null;
        });

        Fixture() {
            probe = controlled(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> "gaProbe_probe";
                case "getContainingLocation" -> probePresent ? probeLocation : null;
                case "getLocation" -> new Vector2f(10f, 0f);
                case "getMemoryWithoutUpdate" -> targetMemory;
                case "isAlive" -> probePresent;
                case "hasTag" -> probeTags.contains(args[0]);
                case "addTag" -> { probeTags.add(args[0]); yield null; }
                case "addScript" -> { fadeScripts++; yield null; }
                default -> null;
            });
            var dir = proxy(CommDirectoryAPI.class, Map.of("getEntryForPerson", proxy(CommDirectoryEntryAPI.class, Map.of())));
            var marketData = new HashMap<String, Object>();
            marketData.put("getId", "ga_market");
            marketData.put("getLocationInHyperspace", new Vector2f());
            marketData.put("getCommDirectory", dir);
            var market = proxy(MarketAPI.class, marketData);
            academy = proxy(SectorEntityToken.class, Map.of("getContainingLocation", academyLocation,
                    "getLocation", new Vector2f(10f, 0f), "getMarket", market));
            marketData.put("getPrimaryEntity", academy);
            officer = proxy(PersonAPI.class, Map.of("getId", People.SEBESTYEN, "getMarket", market,
                    "getMemoryWithoutUpdate", officerMemory, "getFaction", independent,
                    "getRelToPlayer", proxy(com.fs.starfarer.api.characters.RelationshipAPI.class, Map.of("getRel", 0f)),
                    "getImportance", com.fs.starfarer.api.campaign.PersonImportance.MEDIUM));
            sector = sectorFor(host);
            Global.setSector(sector);
            mission.setMissionId("gaProbe");
            mission.setGlobalReference("$gaProbe_ref");
            mission.setPersonOverride(officer);
            mission.setCreditReward(47_000);
            mission.setDefaultGARepRewards();
            mission.makeImportant(probe, "$gaProbe_probe", GAProbePackage.Stage.GO_TO_PROBE);
            mission.makeImportant(officer, "$gaProbe_returnHere", GAProbePackage.Stage.RETURN_TO_ACADEMY);
            mission.connectWithGlobalFlag(GAProbePackage.Stage.GO_TO_PROBE, GAProbePackage.Stage.FIND_SCAVENGER, "$gaProbe_scavengerTookIt");
            mission.setStageOnGlobalFlag(GAProbePackage.Stage.RETURN_TO_ACADEMY, "$gaProbe_canReturn");
            mission.connectWithGlobalFlag(GAProbePackage.Stage.RETURN_TO_ACADEMY, GAProbePackage.Stage.COMPLETED, "$gaProbe_finished");
            mission.addSuccessStages(GAProbePackage.Stage.COMPLETED);
            mission.setCurrentStage(GAProbePackage.Stage.GO_TO_PROBE, null, null);
            save.put(NativeCareerMissions.REFERENCES, Map.of("probe", mission));
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            custody.observe("probe", "GO_TO_PROBE", false, true, "A");
        }

        CampaignFleetAPI scavenger(MemoryAPI memory) {
            var cargo = proxy(FleetDataAPI.class, Map.of("getMembersListCopy", scavengerMembers));
            return controlled(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> scavengerAlive;
                case "getId" -> "native-scavenger";
                case "getContainingLocation" -> probeLocation;
                case "getLocation" -> new Vector2f(10f, 0f);
                case "getMemoryWithoutUpdate" -> memory;
                case "getFaction" -> independent;
                case "getFleetData" -> cargo;
                case "isVisibleToPlayerFleet" -> true;
                default -> null;
            });
        }

        MissionTrigger scavengerTrigger() {
            var site = proxy(CampaignTerrainAPI.class, Map.of("getContainingLocation", probeLocation,
                    "getLocationInHyperspace", new Vector2f()));
            mission.beginWithinHyperspaceRangeTrigger(site, 1f, false, GAProbePackage.Stage.GO_TO_PROBE);
            mission.triggerMakeLowRepImpact();
            mission.triggerSpawnFleetAtPickedLocation("$gaProbe_scavenger", null);
            mission.triggerFleetMakeImportant("$gaProbe_scavenger", GAProbePackage.Stage.FIND_SCAVENGER);
            mission.triggerFleetAddDefeatTrigger("gaProbeScavengerDefeated");
            mission.endTrigger();
            return mission.getTriggers().get(0);
        }

        void spawnScavenger(MissionTrigger trigger) {
            var context = new MissionTrigger.TriggerActionContext(mission);
            context.fleet = scavenger;
            for (var action : trigger.getActions()) {
                if (!(action instanceof HubMissionWithTriggers.SpawnFleetAtPickedLocationAction)) action.doAction(context);
            }
            mission.getTriggers().remove(trigger);
            probeFleets.add(scavenger);
        }

        SectorAPI sectorFor(CampaignFleetAPI local) {
            var people = proxy(ImportantPeopleAPI.class, Map.of("getPerson", officer));
            var manager = proxy(IntelManagerAPI.class, Map.of("getIntel", List.of()));
            return controlled(SectorAPI.class, (name, args) -> switch (name) {
                case "getEntityById" -> "gaProbe_probe".equals(args[0]) ? probe : CoopKallichoreAction.ACADEMY.equals(args[0]) ? academy : null;
                case "getMemoryWithoutUpdate" -> global;
                case "getPersistentData" -> save;
                case "getClock" -> proxy(CampaignClockAPI.class, Map.of("getTimestamp", 100L));
                case "getImportantPeople" -> people;
                case "getFaction" -> independent;
                case "getPlayerFleet" -> local;
                case "getPlayerStats" -> local == atProbe || local == atAcademy ? stats : null;
                case "getIntelManager" -> manager;
                case "adjustPlayerReputation" -> {
                    var delta = ((MissionCompletionRep) ((RepActionEnvelope) args[0]).param).successDelta;
                    reputation.add(new RepChange(args[1], delta));
                    yield new ReputationAdjustmentResult(delta);
                }
                default -> null;
            });
        }

        boolean take(CampaignFleetAPI actor, String player) {
            return take(actor, player, CoopAcademyProbe.TAKE);
        }

        boolean take(CampaignFleetAPI actor, String player, String choice) {
            return CoopAcademyProbe.take(sector, mission, actor, "probe", player, choice, custody);
        }

        boolean deliver(CampaignFleetAPI actor, String player, String dock) {
            return deliver(actor, player, dock, CoopAcademyProbe.DELIVER);
        }

        boolean deliver(CampaignFleetAPI actor, String player, String dock, String choice) {
            return CoopAcademyProbe.deliver(sector, mission, actor, "probe", player, choice, dock::equals, custody, transfers);
        }

        boolean contact(CampaignFleetAPI actor, String player) {
            return CoopAcademyProbe.contactScavenger(sector, mission, actor, "probe", player, custody);
        }
    }

    private static final class Probe extends GAProbePackage {
        boolean interrupt;
        Probe() { variation = Variation.BASIC; }
        void variationIs(Variation value) { variation = value; }
        void hazardPayIs(int credits) { hazardPay = credits; }
        @Override protected void updateInteractionDataImpl() {
            set("$gaProbe_variation", variation);
            set("$gaProbe_hazardPay", Misc.getWithDGS(hazardPay));
        }
        @Override protected boolean shouldSendUpdateForStage(Object id) { return false; }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            super.checkStageChangesAndTriggers(dialog, memory);
            if (interrupt) throw new IllegalStateException("interrupted after the native stage change");
        }
    }

    private static CampaignFleetAPI fleet(LocationAPI location, MutableValue credits) {
        var cargo = proxy(CargoAPI.class, Map.of("getCredits", credits));
        return proxy(CampaignFleetAPI.class, Map.of("isAlive", true, "getContainingLocation", location,
                "getLocation", new Vector2f(10f, 0f), "getCargo", cargo, "getFleetData", proxy(FleetDataAPI.class, Map.of()),
                "getLocationInHyperspace", "probe-system".equals(location.getId()) ? new Vector2f() : new Vector2f(100_000f, 0)));
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> values) {
        return controlled(type, (name, args) -> values.get(name));
    }

    private static <T> T controlled(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            var value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
