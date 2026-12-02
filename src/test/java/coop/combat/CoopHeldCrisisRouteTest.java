package coop.combat;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.Script;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.DebugFlags;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.OptionalFleetData;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.SindrianDiktatPunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIActionStage;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PEActionStage;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.ActionStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.BombardType;
import exerelin.campaign.intel.Nex_PunitiveExpeditionIntel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;

import static com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus.FAILURE;
import static com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus.ONGOING;
import static com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel.PunExOutcome.TASK_FORCE_DEFEATED;
import static org.junit.jupiter.api.Assertions.*;

class CoopHeldCrisisRouteTest {
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;

    @BeforeEach void rememberGlobals() {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
    }

    @AfterEach void restoreGlobals() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void singletonPunitiveFleetDefersNativeActionOnlyUntilAuthenticatedLossWasApplied() throws Exception {
        var f = new Fixture();
        var held = f.raid(PunitiveExpeditionIntel.class, "held");
        var unrelated = f.raid(HegemonyInspectionIntel.class, "unrelated");
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "held", held.fleet.api));
        assertFalse(f.scripts.contains(held.raid));
        assertTrue(f.scripts.contains(unrelated.raid));
        assertFalse(held.ai.getDelegate().canRaid(held.fleet.api, held.market));
        assertSame(unrelated.stage, unrelated.ai.getDelegate());

        f.tick(8f);
        assertEquals(0f, held.stage.getElapsed());
        assertEquals(8f, unrelated.stage.getElapsed());
        assertEquals(ONGOING, held.stage.getStatus());
        assertFalse(held.raid.isFailed());

        // The host applies the authenticated tactical result and removes this exact native route.
        held.fleet.alive = false;
        f.routes.removeRoute(held.route);
        holds.release("encounter");
        assertSame(held.stage, held.ai.getDelegate());
        f.tick(1f);
        assertEquals(9f, held.stage.getElapsed());
        assertEquals(FAILURE, held.stage.getStatus());
        assertTrue(held.raid.isFailed());
        assertEquals(TASK_FORCE_DEFEATED, ((PunitiveExpeditionIntel) held.raid).getOutcome());
        assertTrue(f.scripts.contains(held.raid));
        f.tick(1f);
        assertEquals(9f, held.stage.getElapsed());
        assertEquals(10f, unrelated.stage.getElapsed());
    }

    @Test void stockArrivalCallbackSettlesSurvivingInspectionOnlyAfterTheHoldReleases() throws Exception {
        var f = new Fixture();
        var arrival = f.raid(HegemonyInspectionIntel.class, "arriving");
        var inspection = (HegemonyInspectionIntel) arrival.raid;
        inspection.setOrders(HegemonyInspectionIntel.AntiInspectionOrders.BRIBE);
        arrival.ai.giveRaidOrder(arrival.market);
        var queuedNativeArrival = arrival.fleet.raidArrival;
        assertNotNull(queuedNativeArrival);

        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "arriving", arrival.fleet.api));
        queuedNativeArrival.run();
        assertNull(inspection.getOutcome());
        assertFalse(f.mem.containsKey(MemFlags.RECENTLY_PERFORMED_RAID));
        f.tick(30f);
        assertNull(inspection.getOutcome());

        holds.release("encounter");
        // Stock AI can reissue its assignment when the surviving fleet resumes movement.
        arrival.ai.giveRaidOrder(arrival.market);
        arrival.fleet.raidArrival.run();
        f.tick(1f);
        assertEquals(HegemonyInspectionIntel.HegemonyInspectionOutcome.BRIBED, inspection.getOutcome());
        assertEquals(RaidIntel.RaidStageStatus.SUCCESS, arrival.stage.getStatus());
        assertTrue(f.mem.containsKey(MemFlags.RECENTLY_PERFORMED_RAID));
        assertFalse(arrival.ai.getDelegate().canRaid(arrival.fleet.api, arrival.market));
    }

    @Test void clearingAHoldFromTheLoadedSaveResumesOriginalInspectionOnce() throws Exception {
        var f = new Fixture();
        var held = f.raid(HegemonyInspectionIntel.class, "load");
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "load", held.fleet.api));
        f.tick(4f);
        CoopEncounterTargetHolds.clearSavedHolds(f.sector);
        CoopEncounterTargetHolds.clearSavedHolds(f.sector);
        assertSame(held.stage, held.ai.getDelegate());
        assertFalse(held.fleet.noDespawn);

        f.tick(1f);
        f.tick(1f);
        assertEquals(6f, held.stage.getElapsed());
        assertEquals(ONGOING, held.stage.getStatus());
        assertSame(held.raid, f.scripts.get(0));
        assertTrue(f.saved.isEmpty());
    }

    @Test void sharedNativeActionWithAnotherRouteKeepsItsClockAndOtherFleetDelegate() throws Exception {
        var f = new Fixture();
        var held = f.raid(PunitiveExpeditionIntel.class, "multi");
        var sibling = new Fleet("sibling", f.memory);
        f.route(held.raid, sibling);
        var siblingAi = new NativeAssign(sibling.api, (BaseAssignmentAI.FleetActionDelegate) held.stage);
        sibling.scripts.add(siblingAi);
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "multi", held.fleet.api));
        assertFalse(f.scripts.contains(held.raid));
        assertFalse(held.ai.getDelegate().canRaid(held.fleet.api, held.market));
        assertSame(held.stage, siblingAi.getDelegate());
        assertTrue(siblingAi.getDelegate().canRaid(sibling.api, held.market));
        f.tick(2f);
        assertEquals(2f, held.stage.getElapsed());
        holds.release("encounter");
        assertSame(held.stage, held.ai.getDelegate());
        f.tick(1f);
        assertEquals(List.of(held.raid), f.scripts);
        assertEquals(3f, held.stage.getElapsed());
    }

    @Test void losingAnIndependentSiblingWhileHeldKeepsTheNativeStageAdvancing() throws Exception {
        var f = new Fixture();
        var held = f.raid(HegemonyInspectionIntel.class, "remaining");
        var siblingRoute = f.route(held.raid, new Fleet("sibling", f.memory));
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "remaining", held.fleet.api));
        holds.refresh(500);
        assertFalse(f.scripts.contains(held.raid));
        f.tick(2f);
        assertEquals(2f, held.stage.getElapsed());

        f.routes.removeRoute(siblingRoute);
        holds.refresh(1000);
        holds.refresh(1500);
        assertFalse(f.scripts.contains(held.raid));
        f.tick(2f);
        assertEquals(4f, held.stage.getElapsed());

        holds.release("encounter");
        f.tick(1f);
        assertSame(held.stage, held.ai.getDelegate());
        assertSame(held.raid, f.scripts.get(0));
        assertEquals(5f, held.stage.getElapsed());
    }

    @Test void actualPunitiveAutoresolveWaitsForAllHeldRoutesWhileAnUnrelatedRaidAdvances() throws Exception {
        var f = new Fixture();
        f.player.hyperspaceX = 1_000_000f;
        var held = f.raid(PunitiveExpeditionIntel.class, "multi-expired");
        var sibling = new Fleet("independently-held", f.memory);
        sibling.location = held.market.getStarSystem();
        sibling.faction = held.raid.getFaction();
        f.route(held.raid, sibling);
        var unrelated = f.raid(HegemonyInspectionIntel.class, "world-clock");
        field(PEActionStage.class, held.stage, "untilAutoresolve", -1f);
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "team-a", "multi-expired", held.fleet.api));
        assertTrue(holds.hold(f.sector, "team-b", "independently-held", sibling.api));

        f.tick(1.5f);
        assertEquals(ONGOING, held.stage.getStatus());
        assertNull(((PunitiveExpeditionIntel) held.raid).getOutcome());
        assertEquals(-2.5f, clock(held.stage));
        assertEquals(1.5f, unrelated.stage.getElapsed());
        holds.release("team-a");
        f.tick(1.25f);
        assertEquals(ONGOING, held.stage.getStatus());
        assertEquals(-3.75f, clock(held.stage));
        assertEquals(2.75f, unrelated.stage.getElapsed());

        holds.release("team-b");
        f.tick(1f);
        assertEquals(FAILURE, held.stage.getStatus());
        assertEquals(TASK_FORCE_DEFEATED, ((PunitiveExpeditionIntel) held.raid).getOutcome());
        assertEquals(-4.75f, clock(held.stage));
        assertEquals(3.75f, held.stage.getElapsed());
        assertEquals(3.75f, unrelated.stage.getElapsed());
        assertTrue(f.scripts.contains(held.raid));
        f.tick(1f);
        assertEquals(3.75f, held.stage.getElapsed());
        assertEquals(4.75f, unrelated.stage.getElapsed());
    }

    @Test void anotherPhysicalFleetCanCompleteTheOriginalInspectionDuringAHold() throws Exception {
        var f = new Fixture();
        f.player.hyperspaceX = 1_000_000f;
        var held = f.raid(HegemonyInspectionIntel.class, "sibling-arrives");
        var inspection = (HegemonyInspectionIntel) held.raid;
        inspection.setOrders(HegemonyInspectionIntel.AntiInspectionOrders.BRIBE);
        f.hostile = true;
        field(HIActionStage.class, held.stage, "untilAutoresolve", -1f);
        var sibling = new Fleet("sibling", f.memory);
        sibling.location = held.market.getStarSystem();
        f.route(inspection, sibling);
        var ai = new NativeAssign(sibling.api, (BaseAssignmentAI.FleetActionDelegate) held.stage);
        sibling.scripts.add(ai);
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "sibling-arrives", held.fleet.api));
        f.tick(1f);
        assertNull(inspection.getOutcome());
        assertEquals(-2f, clock(held.stage));
        assertSame(held.stage, ai.getDelegate());

        // Negotiation can change the orders' hostile path while the two fleets remain independent.
        f.hostile = false;
        ai.giveRaidOrder(held.market);
        assertNotNull(sibling.raidArrival);
        sibling.raidArrival.run();
        assertEquals(HegemonyInspectionIntel.HegemonyInspectionOutcome.BRIBED, inspection.getOutcome());
        assertEquals(RaidIntel.RaidStageStatus.SUCCESS, held.stage.getStatus());
        f.tick(1f);
        assertTrue(f.scripts.contains(inspection));
        holds.release("encounter");
        assertSame(held.stage, held.ai.getDelegate());
    }

    @Test void clearingSavedAggregateHoldRestoresNativeExpiryWithItsExactElapsedTime() throws Exception {
        var f = new Fixture();
        f.player.hyperspaceX = 1_000_000f;
        var held = f.raid(PunitiveExpeditionIntel.class, "multi-save");
        f.route(held.raid, new Fleet("sibling", f.memory));
        field(PEActionStage.class, held.stage, "untilAutoresolve", -0.125f);
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "multi-save", held.fleet.api));
        boolean fastRaids = DebugFlags.FAST_RAIDS;
        try {
            DebugFlags.FAST_RAIDS = true;
            f.tick(0.375f);
            assertEquals(ONGOING, held.stage.getStatus());
            assertEquals(-38f, clock(held.stage));
        } finally {
            DebugFlags.FAST_RAIDS = fastRaids;
        }

        CoopEncounterTargetHolds.clearSavedHolds(f.sector);
        CoopEncounterTargetHolds.clearSavedHolds(f.sector);
        assertTrue(f.saved.isEmpty());
        assertFalse(held.fleet.noDespawn);
        assertSame(held.stage, held.ai.getDelegate());
        f.tick(1f);
        assertTrue(held.raid.isFailed());
        assertSame(held.raid, f.scripts.get(0));
        assertEquals(1.375f, held.stage.getElapsed());
    }

    private static float clock(ActionStage action) throws ReflectiveOperationException {
        var field = action.getClass().getDeclaredField("untilAutoresolve");
        field.setAccessible(true);
        return field.getFloat(action);
    }

    @Test void aNativeReturningSiblingDoesNotOwnTheHeldRaidsRemainingAction() throws Exception {
        var f = new Fixture();
        var held = f.raid(PunitiveExpeditionIntel.class, "arriving");
        var returning = new Fleet("returning", f.memory);
        var returnRoute = f.route(held.raid, returning);
        returnRoute.setCustom(BaseRaidStage.STRAGGLER);
        var returnAi = new NativeAssign(returning.api, (BaseAssignmentAI.FleetActionDelegate) held.stage);
        returning.scripts.add(returnAi);
        assertEquals(List.of(held.route), held.stage.getRoutes());
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "arriving", held.fleet.api));
        assertFalse(f.scripts.contains(held.raid));
        assertSame(held.stage, returnAi.getDelegate());
        assertFalse(returning.noDespawn);
        f.tick(8f);
        assertEquals(0f, held.stage.getElapsed());

        held.fleet.alive = false;
        f.routes.removeRoute(held.route);
        holds.release("encounter");
        f.tick(1f);
        assertEquals(TASK_FORCE_DEFEATED, ((PunitiveExpeditionIntel) held.raid).getOutcome());
        assertEquals(9f, held.stage.getElapsed());
        assertEquals(List.of(returnRoute), f.routes.getRoutesForSource(held.raid.getRouteSourceId()));
    }

    @Test void replacementNativeRouteKeepsItsOwnClockWhenTheHeldFleetWasLost() throws Exception {
        var f = new Fixture();
        var held = f.raid(PunitiveExpeditionIntel.class, "arriving");
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "arriving", held.fleet.api));
        f.tick(8f);
        held.fleet.alive = false;
        f.routes.removeRoute(held.route);
        f.route(held.raid, new Fleet("replacement", f.memory));
        holds.release("encounter");
        f.tick(1f);
        assertEquals(1f, held.stage.getElapsed());
        assertEquals(ONGOING, held.stage.getStatus());
    }

    @Test void physicalSingleMarketGroupWaitsThenNativeActionAbortsForConfirmedFleetLoss() throws Exception {
        var f = new Fixture();
        var raid = f.group("remnant", false);
        var unrelated = f.raid(HegemonyInspectionIntel.class, "unrelated");
        var holds = new CoopEncounterTargetHolds();
        assertTrue(raid.ai.getDelegate().canRaid(raid.fleet.api, raid.market));
        assertTrue(holds.hold(f.sector, "encounter", "remnant", raid.fleet.api));
        assertFalse(f.scripts.contains(raid.group));
        assertFalse(raid.ai.getDelegate().canRaid(raid.fleet.api, raid.market));
        f.tick(8f);
        assertEquals(3f, raid.action.getDurDays());
        assertFalse(raid.group.isAborted());
        assertEquals(8f, unrelated.stage.getElapsed());

        raid.fleet.alive = false;
        holds.release("encounter");
        assertSame(raid.action, raid.ai.getDelegate());
        f.tick(1f);
        assertTrue(raid.group.isAborted());
        assertTrue(raid.action.isActionFinished());
        assertTrue(raid.group.getFleets().isEmpty());
        assertEquals(9f, raid.group.getElapsed());
        assertEquals(9f, unrelated.stage.getElapsed());
    }

    @Test void diktatSingleSurvivingBombardmentFleetUsesItsNativeAbortAfterLoss() throws Exception {
        var f = new Fixture();
        var nativeIntel = new SindrianDiktatPunitiveExpedition(null);
        var held = f.group("diktat", false, nativeIntel);
        assertTrue(held.action.getParams().allowedTargets.contains(held.market));
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "diktat", held.fleet.api));
        assertFalse(f.scripts.contains(nativeIntel));
        f.tick(8f);
        assertEquals(3f, held.action.getDurDays());
        assertFalse(nativeIntel.isAborted());
        assertFalse(held.action.isActionFinished());

        held.fleet.alive = false;
        holds.release("encounter");
        f.tick(1f);
        assertTrue(nativeIntel.isAborted());
        assertTrue(held.action.isActionFinished());
        assertEquals(9f, nativeIntel.getElapsed());
    }

    @Test void nexPunitiveUsesStockSingleRouteClockAndNativeReturnAfterConfirmedLoss() throws Exception {
        var f = new Fixture();
        var observed = f.raid(Nex_PunitiveExpeditionIntel.class, "nex-held");
        var imperial = (Nex_PunitiveExpeditionIntel) observed.raid;
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "nex-held", observed.fleet.api));
        assertFalse(f.scripts.contains(imperial));
        assertFalse(observed.ai.getDelegate().canRaid(observed.fleet.api, observed.market));
        f.tick(24f);
        assertEquals(0f, observed.stage.getElapsed());
        assertNull(imperial.getOutcome());

        observed.fleet.alive = false;
        f.routes.removeRoute(observed.route);
        holds.release("encounter");
        f.tick(1f);
        assertEquals(TASK_FORCE_DEFEATED, imperial.getOutcome());
        assertTrue(imperial.isFailed());
        assertEquals(25f, observed.stage.getElapsed());
        assertSame(imperial, f.scripts.get(0));
    }

    @Test void groupWithIndependentSecondMarketDoesNotFreezeItsClock() throws Exception {
        var f = new Fixture();
        var raid = f.group("multi-market", true);
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "encounter", "multi-market", raid.fleet.api));
        assertTrue(f.scripts.contains(raid.group));
        assertFalse(raid.ai.getDelegate().canRaid(raid.fleet.api, raid.market));
        holds.release("encounter");
        assertTrue(raid.ai.getDelegate().canRaid(raid.fleet.api, raid.market));
    }

    private record NativeRaid(RaidIntel raid, ActionStage stage, MarketAPI market,
                              RouteManager.RouteData route, Fleet fleet, NativeAssign ai) {}
    private record NativeGroup(GenericRaidFGI group, FGRaidAction action, MarketAPI market, Fleet fleet, NativeAssign ai) {}

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, Object> mem = new LinkedHashMap<>();
        final ArrayList<EveryFrameScript> scripts = new ArrayList<>();
        final RouteManager routes = new RouteManager();
        final MemoryAPI memory = proxy(MemoryAPI.class, (method, args) -> switch (method) {
            case "get" -> mem.get(args[0]);
            case "set" -> { mem.put((String) args[0], args[1]); yield null; }
            case "getFloat" -> 1f;
            case "getBoolean", "contains" -> false;
            default -> null;
        });
        final SectorAPI sector;
        final Fleet player = new Fleet("player", memory);
        boolean hostile;
        final SectorEntityToken routeHome = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getLocation", "getLocationInHyperspace" -> new Vector2f();
            case "isSystemCenter", "isInHyperspace" -> false;
            default -> null;
        });

        Fixture() {
            var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "convertToDays" -> args[0];
                case "getTimestamp" -> 0L;
                default -> null;
            });
            var intel = proxy(IntelManagerAPI.class, (method, args) -> false);
            var hyperspace = proxy(LocationAPI.class, (method, args) -> method.equals("createToken") ? routeHome : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> memory;
                case "getPersistentData" -> saved;
                case "getScripts" -> scripts;
                case "getClock" -> clock;
                case "getHyperspace" -> hyperspace;
                case "getPlayerFleet" -> player.api;
                case "getIntelManager" -> intel;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getFloat", "getFloatFromArray", "getAngleInDegreesFast" -> 1f;
                case "getInt" -> 1;
                case "getBoolean", "isDevMode" -> false;
                default -> null;
            }));
            mem.put(RouteManager.KEY, routes);
            new PunitiveExpeditionManager();
        }

        NativeRaid raid(Class<? extends RaidIntel> kind, String id) throws Exception {
            // Stock RC8 action and raid advancement, with a minimal campaign interface fixture.
            var raid = allocate(kind);
            field(RaidIntel.class, raid, "failStage", -1);
            field(RaidIntel.class, raid, "stages", new ArrayList<RaidIntel.RaidStage>());
            field(RaidIntel.class, raid, "sid", "raid_" + id);
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "hegemony";
                case "isHostileTo" -> hostile;
                default -> null;
            });
            field(RaidIntel.class, raid, "faction", faction);
            if (raid instanceof PunitiveExpeditionIntel expedition) field(RaidIntel.class, raid, "delegate", expedition);
            var planet = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getLocationInHyperspace", "getLocation" -> new Vector2f();
                case "getRadius" -> 1f;
                case "hasTag" -> false;
                default -> null;
            });
            var location = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "createToken" -> planet;
                case "getFleets" -> List.of();
                default -> null;
            });
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> "market-" + id;
                case "getFaction" -> faction;
                case "getContainingLocation", "getStarSystem" -> location;
                case "getFactionId" -> "player";
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getPrimaryEntity" -> planet;
                default -> null;
            });
            if (raid instanceof PunitiveExpeditionIntel) {
                field(PunitiveExpeditionIntel.class, raid, "target", market);
                field(PunitiveExpeditionIntel.class, raid, "from", proxy(MarketAPI.class,
                        (method, args) -> method.equals("getFaction") ? faction : null));
            } else {
                field(HegemonyInspectionIntel.class, raid, "target", market);
            }
            ActionStage action = raid instanceof PunitiveExpeditionIntel expedition ? new PEActionStage(expedition, market)
                    : new HIActionStage((HegemonyInspectionIntel) raid, market);
            action.setAbortFP(5f);
            raid.addStage(action);
            scripts.add(raid);
            var fleet = new Fleet(id, memory);
            fleet.location = location;
            fleet.faction = faction;
            var route = route(raid, fleet);
            var ai = new NativeAssign(fleet.api, (BaseAssignmentAI.FleetActionDelegate) action);
            fleet.scripts.add(ai);
            return new NativeRaid(raid, action, market, route, fleet, ai);
        }

        RouteManager.RouteData route(RaidIntel spawner, Fleet fleet) throws Exception {
            var data = new OptionalFleetData();
            data.fp = 50f;
            var from = proxy(MarketAPI.class, (method, args) -> method.equals("getPrimaryEntity") ? routeHome : null);
            var route = routes.addRoute(spawner.getRouteSourceId(), from, 0L, data, spawner, null);
            field(RouteManager.RouteData.class, route, "activeFleet", fleet.api);
            return route;
        }

        NativeGroup group(String id, boolean secondMarket) throws Exception {
            return group(id, secondMarket, new GenericRaidFGI(null));
        }

        NativeGroup group(String id, boolean secondMarket, GenericRaidFGI group) throws Exception {
            var system = proxy(StarSystemAPI.class, (method, args) -> method.equals("getEntitiesWithTag") ? List.of() : null);
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "remnants";
                case "isHostileTo" -> true;
                default -> null;
            });
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getFactionId" -> "player";
                case "getFaction" -> faction;
                default -> null;
            });
            var params = new GenericRaidFGI.GenericRaidParams(new Random(1L), true);
            params.raidParams.where = system;
            params.raidParams.tryToCaptureObjectives = false;
            params.raidParams.allowedTargets.add(market);
            if (secondMarket) params.raidParams.allowedTargets.add(proxy(MarketAPI.class, (method, args) -> null));
            if (group instanceof SindrianDiktatPunitiveExpedition) {
                params.raidParams.type = FGRaidAction.FGRaidType.SEQUENTIAL;
                params.raidParams.allowNonHostileTargets = true;
                params.raidParams.setBombardment(BombardType.SATURATION);
            }
            field(GenericRaidFGI.class, group, "params", params);
            field(FleetGroupIntel.class, group, "faction", faction);
            field(FleetGroupIntel.class, group, "totalFPSpawned", 50f);
            var action = new FGRaidAction(params.raidParams, 3f);
            field(GenericRaidFGI.class, group, "raidAction", action);
            group.addAction(action, GenericRaidFGI.PAYLOAD_ACTION);
            group.setRoute(new RouteManager.RouteData(id, null, 2L, new OptionalFleetData()));
            group.setSpawnedFleets(true);
            var fleet = new Fleet(id, memory);
            group.getFleets().add(fleet.api);
            var ai = new NativeAssign(fleet.api, action);
            fleet.scripts.add(ai);
            return new NativeGroup(group, action, market, fleet, ai);
        }

        void tick(float amount) { for (EveryFrameScript script : List.copyOf(scripts)) script.advance(amount); }
    }

    private static final class Fleet {
        boolean alive = true, noDespawn;
        Boolean noAi;
        StarSystemAPI location;
        FactionAPI faction;
        float hyperspaceX;
        Script raidArrival;
        final ArrayList<EveryFrameScript> scripts = new ArrayList<>();
        final CampaignFleetAPI api;

        Fleet(String id, MemoryAPI memory) {
            var ai = proxy(CampaignFleetAIAPI.class, (method, args) -> method.equals("getAssignmentsCopy") ? List.of() : null);
            api = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getFleetPoints" -> 50;
                case "getLocationInHyperspace" -> new Vector2f(hyperspaceX, 0f);
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getFaction" -> faction;
                case "getRadius" -> 1f;
                case "getAI" -> ai;
                case "addAssignmentAtStart" -> { raidArrival = (Script) args[4]; yield null; }
                case "isAlive" -> alive;
                case "getScripts" -> scripts;
                case "getMemoryWithoutUpdate" -> memory;
                case "isNoAutoDespawn" -> noDespawn;
                case "isDespawning", "isPlayerFleet", "isStationMode" -> false;
                case "isDoNotAdvanceAI" -> noAi;
                case "setNoAutoDespawn" -> { noDespawn = Boolean.TRUE.equals(args[0]); yield null; }
                case "setDoNotAdvanceAI" -> { noAi = (Boolean) args[0]; yield null; }
                default -> null;
            });
        }
    }

    private static final class NativeAssign extends BaseAssignmentAI {
        NativeAssign(CampaignFleetAPI fleet, FleetActionDelegate delegate) { this.fleet = fleet; setDelegate(delegate); }
        @Override protected void giveInitialAssignments() {}
        @Override protected void pickNext() {}
        @Override protected void giveRaidOrder(MarketAPI market) { super.giveRaidOrder(market); }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(instance);
                    case "equals" -> instance == args[0];
                    default -> handler.apply(method.getName(), args);
                }));
    }

    private static <T> T allocate(Class<T> kind) throws Exception {
        var access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        access.setAccessible(true);
        return kind.cast(((sun.misc.Unsafe) access.get(null)).allocateInstance(kind));
    }

    private static void field(Class<?> kind, Object instance, String name, Object value) throws Exception {
        var field = kind.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }
}
