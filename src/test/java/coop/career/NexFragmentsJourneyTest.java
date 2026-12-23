package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.missions.remnant.RemnantFragments;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static exerelin.campaign.intel.missions.remnant.RemnantFragments.Stage;
import static org.junit.jupiter.api.Assertions.*;

class NexFragmentsJourneyTest {
    @Test void originalContactApproachAndSettledRoundAllowExactlyOneHandoffIncludingHost() throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try {
            var world = new NexScientistJourneyTest.World();
            var prepared = prepare(world);
            var d = world.dissonant();
            var mission = prepared.mission();
            var point = prepared.point();
            var hull = prepared.hull();
            var patrol = prepared.patrol();
            var field = field(world);
            var authority = field;
            var offers = new NexPrivateOffers(world.sector, "H", world.book(), world::docked,
                    (actor, offer, originalHub) -> authority.accept(actor, (RemnantFragments) offer, originalHub));
            var contact = Map.<String,Object>of("dockMarket", "prism", "nexContact", d.getId(),
                    "nexContactOffers", List.of(NexMissionWork.REMNANT_FRAGMENTS));
            offers.contact("A", contact);
            offers.contact("B", contact);
            assertTrue(offers.cards("A").isEmpty());
            world.global.set(NexFragmentsField.REF, mission);
            assertTrue(offers.cards("B").isEmpty());
            var quote = offers.cards("A").get(0);
            assertTrue(offers.execute("A", quote, "accept").contains("已接取"));
            assertFalse(offers.execute("A", quote, "accept").contains("已接取"));
            assertTrue(world.intel.contains(mission));
            assertEquals(Stage.GO_TO_SYSTEM, mission.getCurrentStage());
            assertTrue(field.managed(mission));
            String id = world.references().entrySet().stream().filter(row -> row.getValue() == mission).findFirst().orElseThrow().getKey();
            assertEquals("A", world.owners.get(id));
            assertTrue(field.cards("A").isEmpty());
            world.go("A", world.remoteSystem, 40);
            assertTrue(field.choose("A", action(field, "A", "TRACK"), "TRACK").contains("已登记"));
            assertEquals(Stage.FOLLOW_MOTHERSHIP, mission.getCurrentStage());
            assertTrue(point.hasTag(com.fs.starfarer.api.impl.campaign.ids.Tags.FADING_OUT_AND_EXPIRING));
            assertTrue(field.choose("A", action(field, "A", "PATH"), "PATH").contains("已登记"));
            assertEquals(Stage.BATTLE, mission.getCurrentStage());
            field.advance();
            finishRound(world, "B", true);
            field.advance();
            assertEquals(Stage.BATTLE, mission.getCurrentStage());
            String round = finishRound(world, "A", false);
            field.advance();
            assertEquals(Stage.BATTLE, mission.getCurrentStage());
            assertNotNull(CoopEncounterRounds.settleDefeatReturn(world.save, round, "A", patrol.getId()));
            field = field(world);
            field.advance();
            assertEquals(Stage.SALVAGE_MOTHERSHIP, mission.getCurrentStage());
            assertTrue(hull.getMemoryWithoutUpdate().getBoolean("$nex_remFragments_canSalvage"));
            world.go("B", world.remoteSystem, 80);
            world.go("H", world.remoteSystem, 80);
            assertTrue(field.cards("B").isEmpty());
            assertTrue(field.choose("A", action(field, "A", "PASS.H"), "PASS.H").contains("已登记"));
            world.salvageSpec = new SalvageEntityGenDataSpec(new JSONObject().put("id", Entities.DERELICT_MOTHERSHIP).put("stationRole", ""));
            Global.setFactory(proxy(FactoryAPI.class, (method, args) -> "createCargo".equals(method) ? cargo(0) : null));
            var extra = new BaseSalvageSpecial.ExtraSalvage(cargo(1400));
            hull.getMemoryWithoutUpdate().set(BaseSalvageSpecial.EXTRA_SALVAGE, extra);
            installSalvager(world);
            var resumed = new NexPrivateMissions(world.sector, "H", world.book(), world::docked,
                    () -> Map.of("H", "Host", "A", "A", "B", "B"), null, a -> true, () -> 200L, () -> 30L);
            var grant = resumed.cards("H").stream().filter(card -> card.id().equals(NexFragmentsField.PREFIX + id))
                    .filter(card -> card.choices().stream().anyMatch(c -> "SALVAGE".equals(c.id()))).findFirst().orElseThrow();
            assertTrue(field(world).cards("B").isEmpty());
            assertTrue(resumed.execute("H", grant, "SALVAGE").contains("已登记"));
            assertFalse(resumed.execute("H", grant, "SALVAGE").contains("已登记"));
            assertEquals(Stage.RETURN, mission.getCurrentStage());
            assertEquals("H", world.owners.get(id));
            assertFalse(hull.getMemoryWithoutUpdate().getBoolean("$nex_remFragments_canSalvage"));
            field(world).advance();
            assertTrue(world.book().isQueued(id + ".fragments.loot.credits"));
            assertTrue(world.book().pending("A").isEmpty());
            assertTrue(world.book().pending("B").isEmpty());
            world.go("H", world.sourceSystem, 0);
            world.docks.put("H", "prism");
            var endings = world.closures();
            var report = endings.cards("H").get(0);
            assertFalse(endings.execute("B", report, "fragments").contains("已登记完成"));
            endings.execute("H", report, "fragments");
            assertEquals(Stage.COMPLETED, mission.getCurrentStage());
            world.closures().advance();
            assertTrue(world.book().isQueued(id + ".remnant.credits"));
            assertTrue(world.book().isQueued(id + ".remnant.story"));
            assertEquals(id, CareerBoard.table(world.save, "personalRemnantChapters").get(CareerBoard.hash("H") + ".fragments"));
            assertTrue(world.book().pending("H").stream().noneMatch(e -> "nex_remnant1".equals(e.item())));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedControlRoomKeepsTheFailureAndThisActorsEvacuationOrSupport(boolean evacuate) throws Exception {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var oldFactory = Global.getFactory();
        try {
            var world = new NexScientistJourneyTest.World();
            var prepared = prepare(world);
            var mission = prepared.mission();
            world.global.set(NexFragmentsField.REF, mission);
            var field = field(world);
            assertTrue(field.accept("A", mission, prepared.hub()).contains("已接取"));
            world.go("A", world.remoteSystem, 80);
            world.go("B", world.remoteSystem, 80);
            choose(field, "A", "TRACK");
            choose(field, "A", "TT_CONTROL");
            choose(field, "A", "TECH");
            var check = world.book().pending("A").get(0);
            assertEquals(NexFragmentsSupport.CHECK, check.kind());
            world.book().acknowledge("B", check.id(), NexFragmentsSupport.TECH_FAILED);
            assertEquals("PENDING", world.book().status(check.id()));
            world.book().acknowledge("A", check.id(), NexFragmentsSupport.TECH_FAILED);
            field = field(world);
            field.advance();
            assertEquals(List.of("THREAT", "EVAC"), action(field, "A", "THREAT").choices().stream().map(CareerBoard.Choice::id).toList());
            assertTrue(field.cards("B").isEmpty());
            if (evacuate) {
                Global.setFactory(proxy(FactoryAPI.class, (method, args) -> "createCircularOrbit".equals(method)
                        ? proxy(OrbitAPI.class, (key, data)->null) : null));
                var page = action(field, "A", "EVAC");
                choose(field, "A", "EVAC");
                assertFalse(field(world).choose("A", page, "EVAC").contains("已登记"));
                assertEquals(Stage.RETURN, mission.getCurrentStage());
                assertEquals(1, world.debris.size());
                assertTrue(prepared.hull().hasTag(com.fs.starfarer.api.impl.campaign.ids.Tags.FADING_OUT_AND_EXPIRING));
                assertTrue(world.book().pending("A").isEmpty());
                return;
            }

            choose(field, "A", "THREAT");
            var debit = world.book().pending("A").get(0);
            assertEquals(NativeStoryPointReceipt.KIND, debit.kind());
            assertEquals(-1, debit.quantity());
            field = field(world);
            field.advance();
            assertTrue(field.cards("A").isEmpty());
            world.book().acknowledge("A", debit.id(), "APPLIED");
            field.advance();
            assertEquals(1, world.book().pending("A").stream().filter(e -> NexFragmentsSupport.TRAIT.equals(e.kind())).count());
            choose(field, "A", "GAMMA");
            assertEquals(Stage.BATTLE, mission.getCurrentStage());
            choose(field, "A", "DEPLOY");
            var permit = world.book().pending("A").stream().filter(e -> NexFragmentsSupport.SUPPORT.equals(e.kind())).findFirst().orElseThrow();
            assertEquals("gamma_core", NexFragmentsSupport.Order.read(permit.payload()).core());
            world.book().acknowledge("A", permit.id(), "REFUSED");
            field = field(world);
            field.advance();
            choose(field, "A", "DEPLOY");
            var retry = world.book().pending("A").stream().filter(e -> NexFragmentsSupport.SUPPORT.equals(e.kind())).findFirst().orElseThrow();
            assertNotEquals(permit.id(), retry.id());
            world.book().acknowledge("A", retry.id(), "APPLIED");
            var target = prepared.patrol().getId();
            CoopEncounterRounds.seal(world.save, "wrong-pilot", "", "B", "B", Set.of("A", "B"), Set.of(target));
            field.state("A", coop.compat.CoopNexCommandLedger.json(List.of("A", "wrong-pilot", target)));
            assertFalse(world.global.getBoolean("$nex_remFragments_deployedShards"));
            CoopEncounterRounds.seal(world.save, "support-round", "", "A", "A", Set.of("A", "B"), Set.of(target));
            field.state("A", coop.compat.CoopNexCommandLedger.json(List.of("A", "support-round", target)));
            assertTrue(world.global.getBoolean("$nex_remFragments_deployedShards"));
            prepared.hull().getMemoryWithoutUpdate().set("$fixture_expired", true);
            prepared.patrol().getMemoryWithoutUpdate().set("$fixture_expired", true);
            field(world).advance();
            assertEquals(Stage.FAILED, mission.getCurrentStage());
            assertFalse(prepared.hull().getMemoryWithoutUpdate().getBoolean("$nex_remFragments_canSalvage"));
            assertTrue(world.book().pending("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }

    private record Prepared(RemnantFragments mission, BaseMissionHub hub, SectorEntityToken point,
                            SectorEntityToken hull, CampaignFleetAPI patrol) {}

    private static Prepared prepare(NexScientistJourneyTest.World world) throws Exception {
        var d = world.dissonant();
        var hub = new BaseMissionHub(d);
        BaseMissionHub.set(d, hub);
        var spec = new PersonMissionSpec(new JSONObject().put("mission id", NexMissionWork.REMNANT_FRAGMENTS)
                .put("plugin", RemnantFragments.class.getName()));
        var mission = new RemnantFragments();
        mission.setMissionId(NexMissionWork.REMNANT_FRAGMENTS);
        mission.setPersonOverride(d);
        mission.setHub(hub);
        mission.setGenRandom(new Random(8));
        mission.setCreator(proxy(HubMissionCreator.class, (method, args) -> switch (method) {
            case "getSpecId" -> NexMissionWork.REMNANT_FRAGMENTS;
            case "getSpec" -> spec;
            default -> null;
        }));
        mission.setStartingStage(Stage.GO_TO_SYSTEM);
        mission.setCreditReward(80000);
        mission.setXPReward(2000);
        mission.setRepFactionChangesHigh();
        mission.setRepPersonChangesVeryHigh();
        mission.addSuccessStages(Stage.COMPLETED);
        mission.addFailureStages(Stage.FAILED);
        mission.makeImportant(d, "$nex_remFragments_return", Stage.RETURN);
        var point = entity(world, "first-node", Entities.MISSION_LOCATION, 40);
        var hull = entity(world, "quest-mothership", Entities.DERELICT_MOTHERSHIP, 80);
        var patrolFlags = NexScientistJourneyTest.World.memory();
        var patrol = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId", "getName" -> "stock-attacker";
            case "getContainingLocation", "getStarSystem" -> world.remoteSystem;
            case "getMemoryWithoutUpdate", "getMemory" -> patrolFlags;
            case "getFaction" -> proxy(FactionAPI.class, (key, data) -> "getId".equals(key) ? Factions.LUDDIC_PATH : null);
            case "getLocation" -> new Vector2f(81, 0);
            case "isAlive" -> !patrolFlags.getBoolean("$fixture_expired");
            default -> null;
        });
        hull.getMemoryWithoutUpdate().set("$nex_remFragments_mothership", true);
        NexMissionSite.field(RemnantFragments.class, "point1", SectorEntityToken.class).set(mission, point);
        NexMissionSite.field(RemnantFragments.class, "mothership", SectorEntityToken.class).set(mission, hull);
        NexMissionSite.field(RemnantFragments.class, "attacker", CampaignFleetAPI.class).set(mission, patrol);
        mission.makeImportant(point, "$nex_remFragments_target", Stage.GO_TO_SYSTEM);
        hub.getOfferedMissions().add(mission);
        return new Prepared(mission, hub, point, hull, patrol);
    }

    private static CargoAPI cargo(float amount) {
        var credits = new MutableValue(amount);
        return proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getCredits" -> credits;
            case "getCommodityQuantity" -> 100000f;
            case "getStacksCopy" -> List.of();
            case "addAll" -> { credits.add(((CargoAPI) args[0]).getCredits().get()); yield null; }
            default -> null;
        });
    }

    private static void installSalvager(NexScientistJourneyTest.World world) {
        var dynamic = proxy(DynamicStatsAPI.class, (method, args) -> switch (method) {
            case "getStat" -> new MutableStat(1);
            case "getValue" -> 1f;
            default -> null;
        });
        var stats = proxy(MutableFleetStatsAPI.class, (method, args) -> "getDynamic".equals(method) ? dynamic : null);
        var fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> "H";
            case "isAlive" -> true;
            case "getCargo" -> cargo(0);
            case "getContainingLocation" -> world.places.get("H");
            case "getLocation" -> world.positions.get("H");
            case "getFleetData" -> proxy(FleetDataAPI.class, (m, a) -> "getMembersListCopy".equals(m) ? List.of() : null);
            case "getStats" -> stats;
            default -> null;
        });
        world.fleets.put("H", fleet);
    }

    private static NexFragmentsField field(NexScientistJourneyTest.World world) {
        return new NexFragmentsField(world.sector, "H", world.book(), world.references(), world.owners,
                () -> Map.of("H", "Host", "A", "A", "B", "B"), a -> !world.offline.contains(a), () -> world.now, () -> 30L);
    }

    private static CareerBoard.Card action(NexFragmentsField field, String actor, String id) {
        return field.cards(actor).stream().filter(card -> card.choices().stream().anyMatch(c -> c.id().equals(id)))
                .findFirst().orElseThrow();
    }

    private static void choose(NexFragmentsField field, String actor, String action) {
        assertTrue(field.choose(actor, action(field, actor, action), action).contains("已登记"), action);
    }

    private static String finishRound(NexScientistJourneyTest.World world, String actor, boolean settled) {
        var target = "stock-attacker";
        var round = CoopEncounterRounds.seal(world.save, "round-" + actor, "", actor, actor, Set.of("A", "B"), Set.of(target));
        assertNotNull(CoopEncounterRounds.confirmDefeat(world.save, round.id(), actor, target, 10));
        if (settled) assertNotNull(CoopEncounterRounds.settleDefeatReturn(world.save, round.id(), actor, target));
        return round.id();
    }

    private static SectorEntityToken entity(NexScientistJourneyTest.World world, String id, String type, float x) {
        var flags = NexScientistJourneyTest.World.memory();
        var tags = new HashSet<String>();
        return proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getId", "getName" -> id;
            case "getCustomEntityType" -> type;
            case "getLocation" -> new Vector2f(x, 0);
            case "getContainingLocation", "getStarSystem" -> world.remoteSystem;
            case "isAlive" -> !flags.getBoolean("$fixture_expired");
            case "getMemoryWithoutUpdate", "getMemory" -> flags;
            case "getDropValue", "getDropRandom" -> List.of();
            case "hasTag" -> tags.contains(args[0]);
            case "addTag" -> { tags.add((String) args[0]); yield null; }
            default -> null;
        });
    }
}
