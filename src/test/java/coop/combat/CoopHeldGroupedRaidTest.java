package coop.combat;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.MutableShipStatsAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.OptionalFleetData;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteSegment;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FleetGroupIntel;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.PerseanLeaguePunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.intel.group.SindrianDiktatPunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryAttack;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryReversedAttack;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class CoopHeldGroupedRaidTest {
    private final SectorAPI oldSector = Global.getSector();
    private final SettingsAPI oldSettings = Global.getSettings();

    @BeforeEach void initializeSettings() {
        Global.setSettings(proxy(SettingsAPI.class, (m, a) -> switch (m) {
            case "getFloat", "getFloatFromArray" -> 1f;
            case "getInt" -> 1;
            default -> null;
        }));
    }

    @AfterEach void restoreGlobals() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void physicalArrivalContinuesButStockSharedLossesUseActualPostBattleStrength() throws Exception {
        var f = new Fixture();
        f.firstStationIndustry = true;
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "delegated", "held", f.held.fleet));
        FGRaidAction guarded = assertInstanceOf(CoopHeldGroupRaid.class, f.group.getRaidAction());
        assertSame(guarded, f.group.getCurrentAction());
        assertSame(guarded, f.group.getRoute().getSegments().get(0).custom);
        assertTrue(f.scripts.contains(f.group));
        assertFalse(f.held.ai.getDelegate().canRaid(f.held.fleet, f.second));
        assertFalse(guarded.canRaid(f.held.fleet, f.second));
        guarded.performRaid(f.held.fleet, f.second);
        assertEquals(0, guarded.getRaidCount().getTotal());
        assertTrue(f.sibling.ai.getDelegate().canRaid(f.sibling.fleet, f.first));

        f.tick(1.5f);
        assertEquals(1.5f, guarded.getElapsed());
        assertFalse(guarded.isActionFinished());
        assertEquals(0, guarded.getRaidCount().getTotal());

        // The separate physical fleet can still commit its usual native market callback.
        f.sibling.ai.getDelegate().performRaid(f.sibling.fleet, f.first);
        assertEquals(1, guarded.getRaidCount().getCount(f.first));
        assertTrue(Misc.flagHasReason(f.first.getMemoryWithoutUpdate(), MemFlags.RECENTLY_RAIDED, "invader"));
        f.held.ai.getDelegate().performRaid(f.held.fleet, f.second);
        assertEquals(0, guarded.getRaidCount().getCount(f.second));

        f.tick(28f);
        assertFalse(guarded.isActionFinished());
        assertSame(guarded, f.group.getCurrentAction());
        assertEquals(6, f.held.members.size());
        assertEquals(6, f.sibling.members.size());
        assertFalse(f.sibling.ai.getDelegate().canRaid(f.sibling.fleet, f.second));

        // Actual delegated result leaves the group's attack strength at 110. The first market's
        // defense reduces it to 80, so the second market with defense 90 survives.
        f.held.members.subList(4, f.held.members.size()).clear();
        f.held.effective = 10f;
        holds.release("delegated");
        f.tick(.1f);
        assertTrue(guarded.isActionFinished());
        assertEquals(1, guarded.getRaidCount().getCount(f.first));
        assertEquals(0, f.stationDisruptions);
        assertEquals(0, guarded.getRaidCount().getCount(f.second));
        assertEquals(1, f.held.members.size());
        assertEquals(2, f.sibling.members.size());
        assertFalse(Misc.flagHasReason(f.second.getMemoryWithoutUpdate(), MemFlags.RECENTLY_RAIDED, "invader"));
        f.tick(.1f);
        assertEquals(1, guarded.getRaidCount().getCount(f.first));
        assertEquals(2, f.sibling.members.size());
    }

    @Test void nativeGroupPowerAboveTheThresholdUsesTheOriginalMarketOrderAfterTheHold() throws Exception {
        var stock = new Fixture();
        stock.held.members.subList(4, stock.held.members.size()).clear();
        stock.held.effective = 10f;
        var stockAction = (FGRaidAction) stock.group.getRaidAction();
        stock.tick(1.5f);
        assertTrue(stockAction.isActionFinished());

        var held = new Fixture();
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(held.sector, "delegated", "held", held.held.fleet));
        var action = (FGRaidAction) held.group.getRaidAction();
        held.tick(1.5f);
        held.held.members.subList(4, held.held.members.size()).clear();
        held.held.effective = 10f;
        holds.release("delegated");
        held.tick(.5f);
        assertTrue(action.isActionFinished());
        assertEquals(stockAction.getRaidCount().getCount(stock.first), action.getRaidCount().getCount(held.first));
        assertEquals(stockAction.getRaidCount().getCount(stock.second), action.getRaidCount().getCount(held.second));
        assertEquals(stock.held.members.size(), held.held.members.size());
        assertEquals(stock.sibling.members.size(), held.sibling.members.size());
    }

    @Test void nativeFleetGroupAbortCancelsAnUncommittedAggregate() throws Exception {
        var f = new Fixture();
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "delegated", "held", f.held.fleet));
        var action = (FGRaidAction) f.group.getRaidAction();
        f.tick(1.5f);
        f.sibling.members.clear();
        f.held.members.subList(3, f.held.members.size()).clear();
        f.tick(.5f);
        assertTrue(f.group.isAborted());
        assertTrue(action.isActionFinished());
        assertEquals(0, action.getRaidCount().getTotal());
        assertEquals(3, f.held.members.size());
        holds.release("delegated");
        f.tick(.5f);
        assertEquals(0, action.getRaidCount().getTotal());
    }

    @Test void nativeTotalDeadlineWithoutAutoResolveNeverInventsAnAggregateResult() throws Exception {
        var f = new Fixture();
        f.player.hyperspace = 0f;
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "delegated", "held", f.held.fleet));
        var action = (FGRaidAction) f.group.getRaidAction();
        f.tick(27f);
        assertSame(action, f.group.getCurrentAction());
        assertFalse(action.isActionFinished());
        assertEquals(0, action.getRaidCount().getTotal());
        f.player.hyperspace = 1_000_000f;
        holds.release("delegated");
        f.tick(.5f);
        assertTrue(action.isActionFinished());
        assertEquals(0, action.getRaidCount().getTotal());
        assertEquals(6, f.held.members.size());
        assertEquals(6, f.sibling.members.size());
    }

    @Test void releasingOneOfTwoHoldsCannotCommitTheSharedNativeDamage() throws Exception {
        var f = new Fixture();
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "round-a", "held", f.held.fleet));
        assertTrue(holds.hold(f.sector, "round-b", "sibling", f.sibling.fleet));
        var action = (FGRaidAction) f.group.getRaidAction();
        f.tick(1.5f);
        holds.release("round-a");
        f.tick(.5f);
        assertEquals(0, action.getRaidCount().getTotal());
        assertEquals(6, f.held.members.size());
        assertFalse(action.isActionFinished());
        CoopEncounterTargetHolds.clearSavedHolds(f.sector);
        f.tick(.5f);
        assertTrue(action.isActionFinished());
        assertEquals(2, action.getRaidCount().getTotal());
        int ships = f.held.members.size() + f.sibling.members.size();
        f.tick(.5f);
        assertEquals(ships, f.held.members.size() + f.sibling.members.size());
        assertEquals(2, action.getRaidCount().getTotal());
    }

    @Test void resumedRaidRechecksNativeSpawnRangeBeforeCommitting() throws Exception {
        var f = new Fixture();
        var holds = new CoopEncounterTargetHolds();
        assertTrue(holds.hold(f.sector, "delegated", "held", f.held.fleet));
        var action = (FGRaidAction) f.group.getRaidAction();
        f.tick(1.5f);
        f.player.hyperspace = 0f;
        holds.release("delegated");
        f.tick(.5f);
        assertEquals(0, action.getRaidCount().getTotal());
        assertEquals(6, f.held.members.size());
        assertFalse(action.isActionFinished());
        f.player.hyperspace = 1_000_000f;
        f.tick(.5f);
        assertTrue(action.isActionFinished());
        assertEquals(2, action.getRaidCount().getTotal());
    }

    @Test void allStockRaidGroupVariantsKeepTheirOwnIntelAndTheirNativePayloadLinks() throws Exception {
        var types = List.<Supplier<GenericRaidFGI>>of(() -> new SindrianDiktatPunitiveExpedition(null),
                () -> new PerseanLeaguePunitiveExpedition(null), () -> new TTMercenaryAttack(null),
                () -> new TTMercenaryReversedAttack(null));
        for (var create : types) {
            var f = new Fixture(create);
            var holds = new CoopEncounterTargetHolds();
            assertTrue(holds.hold(f.sector, "delegated", "held", f.held.fleet));
            FGRaidAction action = assertInstanceOf(CoopHeldGroupRaid.class, f.group.getRaidAction());
            assertSame(f.group, action.getIntel());
            assertSame(action, f.group.getCurrentAction());
            assertSame(action, f.group.getRoute().getSegments().get(0).custom);
            assertSame(action, f.sibling.ai.getDelegate());
            holds.release("delegated");
        }
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI world = ApiProxies.memory(new HashMap<>());
        final RouteManager routes = new RouteManager();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<CampaignFleetAPI> systemFleets = new ArrayList<>();
        final SectorEntityToken center = token(null, null, 0f);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (m, a) -> switch (m) {
            case "getCenter" -> center;
            case "getFleets" -> systemFleets;
            case "getEntitiesWithTag", "getScripts" -> List.of();
            default -> null;
        });
        final FactionAPI attackers = faction("invader", false);
        final FactionAPI defenders = faction("player", true);
        final MarketAPI first = market("first", 0f);
        final MarketAPI second = market("second", 10_000f);
        final Fleet player = new Fleet("player", defenders, null, false, 0f, 0f);
        final Fleet held = new Fleet("held", attackers, system, false, 0f, 100f);
        final Fleet sibling = new Fleet("sibling", attackers, system, false, 0f, 100f);
        final Fleet defense = new Fleet("defense", defenders, system, false, 0f, 60f);
        final Fleet station = new Fleet("station", defenders, system, true, 10_000f, 30f);
        final GenericRaidFGI group;
        final SectorAPI sector;
        boolean firstStationIndustry;
        int stationDisruptions;

        Fixture() throws Exception {
            this(() -> new GenericRaidFGI(null));
        }

        Fixture(Supplier<GenericRaidFGI> create) throws Exception {
            var clock = proxy(CampaignClockAPI.class, (m, a) -> "convertToDays".equals(m) ? a[0] : null);
            var manager = proxy(IntelManagerAPI.class, (m, a) -> null);
            var economy = proxy(EconomyAPI.class, (m, a) -> "getMarkets".equals(m) ? List.of(first, second) : null);
            var hyperspace = proxy(LocationAPI.class, (m, a) -> "createToken".equals(m) ? center : null);
            world.set(RouteManager.KEY, routes);
            player.hyperspace = 1_000_000f;
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getClock" -> clock;
                case "getMemoryWithoutUpdate" -> world;
                case "getScripts" -> scripts;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> player.fleet;
                case "getEconomy" -> economy;
                case "getHyperspace" -> hyperspace;
                case "getIntelManager" -> manager;
                case "getPlayerFaction" -> defenders;
                default -> null;
            });
            Global.setSector(sector);
            group = create.get();
            systemFleets.addAll(List.of(held.fleet, sibling.fleet, defense.fleet, station.fleet));
            var params = new GenericRaidFGI.GenericRaidParams(new Random(9), true);
            params.raidParams.where = system;
            params.raidParams.allowNonHostileTargets = true;
            params.raidParams.tryToCaptureObjectives = false;
            params.raidParams.doNotGetSidetracked = false;
            params.raidParams.raidsPerColony = 1;
            params.raidParams.allowedTargets.addAll(List.of(first, second));
            var action = new FGRaidAction(params.raidParams, 1f);
            action.setDurDays(25f);
            var stage = new FGRaidAction.RaidSubstage();
            stage.maxDuration = 200f;
            stage.markets.addAll(List.of(first.getPrimaryEntity(), second.getPrimaryEntity()));
            set(FGRaidAction.RaidSubstage.class, stage, "started", true);
            set(FGRaidAction.class, action, "stages", new ArrayList<>(List.of(stage)));
            set(FGRaidAction.class, action, "computedSubstages", true);
            set(GenericRaidFGI.class, group, "params", params);
            set(GenericRaidFGI.class, group, "raidAction", action);
            set(FleetGroupIntel.class, group, "totalFPSpawned", 120f);
            group.setFaction(attackers);
            group.addAction(action, GenericRaidFGI.PAYLOAD_ACTION);
            var data = new OptionalFleetData();
            data.strength = 10f;
            group.setRoute(new RouteManager.RouteData("native-group", null, 0L, data));
            var segment = new RouteSegment(10f, center);
            segment.custom = action;
            group.getRoute().addSegment(segment);
            group.setApproximateNumberOfFleets(2);
            group.setSpawnedFleets(true);
            group.getFleets().addAll(List.of(held.fleet, sibling.fleet));
            held.ai.setDelegate(action);
            sibling.ai.setDelegate(action);
            scripts.add(group);
        }

        void tick(float amount) {
            for (var script : List.copyOf(scripts)) script.advance(amount);
        }

        private MarketAPI market(String id, float x) {
            var memory = ApiProxies.memory(new HashMap<>());
            var markets = new MarketAPI[1];
            var target = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId", "getName" -> id;
                case "getLocation" -> new Vector2f(x, 0f);
                case "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation", "getStarSystem" -> system;
                case "getMarket" -> markets[0];
                case "getFaction" -> defenders;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            var ground = new StatBonus();
            ground.modifyFlat("fixture", 100_000f);
            var dynamic = proxy(DynamicStatsAPI.class, (m, a) -> "getMod".equals(m) ? ground : null);
            var stats = proxy(MutableMarketStatsAPI.class, (m, a) -> "getDynamic".equals(m) ? dynamic : null);
            var spec = proxy(IndustrySpecAPI.class, (m, a) -> switch (m) {
                case "hasTag" -> Industries.TAG_STATION.equals(a[0]);
                case "getBuildTime" -> 60f;
                default -> null;
            });
            var stationIndustry = proxy(Industry.class, (m, a) -> switch (m) {
                case "getSpec" -> spec;
                case "setDisrupted" -> { stationDisruptions++; yield null; }
                default -> null;
            });
            var market = proxy(MarketAPI.class, (m, a) -> switch (m) {
                case "getId", "getName" -> id;
                case "getSize" -> 4;
                case "getFaction" -> defenders;
                case "getFactionId" -> defenders.getId();
                case "getPrimaryEntity" -> target;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getMemoryWithoutUpdate" -> memory;
                case "isPlayerOwned", "isInEconomy" -> true;
                case "getIndustries" -> firstStationIndustry && "first".equals(id) ? List.of(stationIndustry) : List.of();
                case "getStats" -> stats;
                default -> null;
            });
            markets[0] = market;
            return market;
        }
    }

    private static final class Fleet {
        final List<FleetMemberAPI> members = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final CampaignFleetAPI fleet;
        final Assignment ai;
        boolean frozen, noDespawn;
        float hyperspace, effective;

        Fleet(String id, FactionAPI faction, StarSystemAPI system, boolean station, float x, float str) {
            effective = str;
            var statsMod = proxy(DynamicStatsAPI.class, (m, a) -> switch (m) {
                case "getMod" -> new StatBonus();
                case "getValue" -> 0f;
                default -> null;
            });
            var shipStats = proxy(MutableShipStatsAPI.class, (m, a) -> "getDynamic".equals(m) ? statsMod : null);
            for (int i = 0; i < 6; i++) members.add(proxy(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getFleetPointCost" -> 10;
                case "getStats" -> shipStats;
                default -> null;
            }));
            var data = proxy(FleetDataAPI.class, (m, a) -> switch (m) {
                case "getMembersListCopy" -> List.copyOf(members);
                case "removeFleetMember" -> { members.remove(a[0]); yield null; }
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (m, a) -> "getMaxPersonnel".equals(m) ? 100f : null);
            var fleetStats = proxy(MutableFleetStatsAPI.class, (m, a) -> "getDynamic".equals(m) ? statsMod : null);
            var memory = ApiProxies.memory(new HashMap<>());
            fleet = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "getFleetPoints" -> members.size() * 10;
                case "getEffectiveStrength" -> effective;
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                case "getStats" -> fleetStats;
                case "getFaction" -> faction;
                case "getLocation" -> new Vector2f(x, 0f);
                case "getLocationInHyperspace" -> new Vector2f(hyperspace, 0f);
                case "getContainingLocation" -> system;
                case "getScripts" -> scripts;
                case "getMemoryWithoutUpdate" -> memory;
                case "isPlayerFleet" -> "player".equals(id);
                case "isStationMode" -> station;
                case "isAlive" -> true;
                case "isDoNotAdvanceAI" -> frozen;
                case "isNoAutoDespawn" -> noDespawn;
                case "setDoNotAdvanceAI" -> { frozen = Boolean.TRUE.equals(a[0]); yield null; }
                case "setNoAutoDespawn" -> { noDespawn = Boolean.TRUE.equals(a[0]); yield null; }
                default -> null;
            });
            ai = new Assignment(fleet);
            scripts.add(ai);
        }
    }

    private static final class Assignment extends BaseAssignmentAI {
        Assignment(CampaignFleetAPI fleet) { this.fleet = fleet; }
        @Override protected void giveInitialAssignments() { }
        @Override protected void pickNext() { }
    }

    private static FactionAPI faction(String id, boolean player) {
        return proxy(FactionAPI.class, (m, a) -> switch (m) {
            case "getId", "getPersonNamePrefix" -> id;
            case "isPlayerFaction" -> player;
            case "isHostileTo" -> true;
            default -> null;
        });
    }

    private static SectorEntityToken token(StarSystemAPI system, FactionAPI faction, float x) {
        return proxy(SectorEntityToken.class, (m, a) -> switch (m) {
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(x, 0f);
            case "getFaction" -> faction;
            case "getContainingLocation" -> system;
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (obj, method, args) -> {
            if (method.getName().equals("equals")) return obj == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(obj);
            var value = answers.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }

    private static void set(Class<?> type, Object target, String name, Object value) throws Exception {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
