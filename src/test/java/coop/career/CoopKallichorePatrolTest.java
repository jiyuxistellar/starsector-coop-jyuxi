package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import coop.campaign.CoopStoryChainGate;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopNetStartupConfig;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CoopKallichorePatrolTest {
    private SettingsAPI settings;
    private SectorAPI sector;
    private FactoryAPI factory;
    private String hostPort;

    @BeforeEach
    void enterHostCampaign() {
        settings = Global.getSettings();
        sector = Global.getSector();
        factory = Global.getFactory();
        hostPort = System.getProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY);
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(controlled(SettingsAPI.class, (name, args) -> switch (name) {
            case "getFloat" -> 10000f;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
        System.setProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY, "19125");
    }

    @AfterEach
    void leaveHostCampaign() {
        Global.setSettings(settings);
        Global.setSector(sector);
        Global.setFactory(factory);
        CoopGuestMirrorHandle.clear();
        if (hostPort == null) System.clearProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY);
        else System.setProperty(CoopNetStartupConfig.HOST_PORT_PROPERTY, hostPort);
    }

    @Test
    void existingNativeTriggersKeepTheirActionListsExceptForPlayerSpecificParts() {
        var f = new Fixture();
        var unchanged = List.copyOf(f.delayed.getActions());
        var plan = CoopKallichorePatrol.plan(f.sector, f.mission, "A");
        assertNotNull(plan);
        plan.bind("A");
        assertSame(unchanged.get(1), f.delayed.getActions().get(1), "keep the stock spawn operation");
        assertEquals(unchanged.size(), f.delayed.getActions().size());
        assertNull(CoopKallichorePatrol.plan(f.sector, f.mission, "B"));
        assertNotNull(CoopKallichorePatrol.plan(f.sector, f.mission, "A"));
        assertFalse(f.delayed.getCondition().conditionsMet(), "host proximity cannot trigger the guest archive pursuit");
        assertFalse(plan.localPatrol().getCondition().conditionsMet(), "saved local patrol must wait for the original guest");
        var rival = fleet(f.hyper, 0, true);
        var docking = fleet(f.hyper, 0, false);
        CoopGuestMirrorHandle.publish("B", rival);
        CoopGuestMirrorHandle.publish("A", docking);
        assertFalse(f.delayed.getCondition().conditionsMet());
        assertTrue(plan.localPatrol().getCondition().conditionsMet());
        var returned = fleet(f.hyper, 100, true);
        CoopGuestMirrorHandle.publish("A", returned);
        assertTrue(f.delayed.getCondition().conditionsMet());
        f.global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        assertFalse(f.delayed.getCondition().conditionsMet());
        assertFalse(plan.localPatrol().getCondition().conditionsMet());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"owner","priorCallback","foreignMarker","duplicate"})
    void kaReturnTriggerBindsTheCarrierAndRefusesObsoleteAssignments(String event){
        var f=new Fixture();var a=fleet(f.hyper,500,true);var b=fleet(f.hyper,200,true);
        var plan=CoopKallichorePatrol.plan(f.sector,f.mission,"A");assertNotNull(plan);plan.bind("A");
        f.global.set("$gaKA_ref",f.mission);
        f.mission.setCurrentStage(GAKallichore.Stage.RETURN_TO_ACADEMY,null,null);
        CoopGuestMirrorHandle.publish("A",a);CoopGuestMirrorHandle.publish("B",b);
        assertEquals(GAKallichore.Stage.RETURN_TO_ACADEMY,f.mission.getCurrentStage());
        assertTrue(f.delayed.getCondition().conditionsMet());
        var ctx=new MissionTrigger.TriggerActionContext(f.mission);
        var mem=ApiProxies.memory(new HashMap<>());mem.set("$gaKA_patrol",true);
        var assigned=new ArrayList<CampaignFleetAPI>();var ai=proxy(CampaignFleetAIAPI.class,Map.of());
        ctx.fleet=controlled(CampaignFleetAPI.class,(m,args)->switch(m){
            case "getId"->"ka1";case "getAI"->ai;case "isAlive"->true;case "getMemoryWithoutUpdate"->mem;
            case "addAssignmentAtStart"->{assertEquals(FleetAssignment.INTERCEPT,args[0]);assigned.add((CampaignFleetAPI)args[1]);yield null;}
            case "getCurrentAssignment"->assigned.isEmpty()?null:proxy(com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI.class,
                    Map.of("getAssignment",FleetAssignment.INTERCEPT,"getTarget",assigned.get(0)));
            default->null;
        });
        var old=f.delayed.getActions().get(2);
        if(event.equals("priorCallback")){
            CoopKallichorePatrol.follow(f.mission,"B");
            assertEquals("B",CoopKallichorePatrol.boundRunner(f.mission));
            old.doAction(ctx);
            assertTrue(assigned.isEmpty());assertNull(mem.get(CoopKallichorePatrol.OWNER));
        }
        if(event.equals("foreignMarker")){
            mem.set(CoopKallichorePatrol.OWNER,"B");
            old.doAction(ctx);assertEquals("B",mem.get(CoopKallichorePatrol.OWNER));assertTrue(assigned.isEmpty());return;
        }
        f.delayed.getActions().get(0).doAction(ctx);assertSame(f.hyper,ctx.containingLocation);
        f.delayed.getActions().get(2).doAction(ctx);
        if(event.equals("duplicate"))old.doAction(ctx);
        f.mission.makeImportant(ctx.fleet,null,GAKallichore.Stage.RETURN_TO_ACADEMY);
        assertSame(ctx.fleet,CoopKallichorePatrol.originalPursuit(f.sector,"ka1"));
        assertEquals(1,assigned.size());assertSame(event.equals("priorCallback")?b:a,assigned.get(0));
        assertTrue(CoopKallichorePatrol.canFollow(ctx.fleet,assigned.get(0)));
        assertFalse(CoopKallichorePatrol.canFollow(ctx.fleet,f.host));
    }

    @Test
    void nativeInterceptActionAssignsOnlyTheRegisteredGuestFleetAndKeepsAutoDespawn() {
        var f = new Fixture();
        var runner = fleet(f.hyper, 500, true);
        var other = fleet(f.hyper, -500, true);
        CoopGuestMirrorHandle.publish("A", runner);
        CoopGuestMirrorHandle.publish("B", other);
        var plan = CoopKallichorePatrol.plan(f.sector, f.mission, "A");
        assertNotNull(plan);
        plan.bind("A");
        var context = new MissionTrigger.TriggerActionContext(f.mission);
        var commands = new ArrayList<Object>();
        var memory = ApiProxies.memory(new HashMap<>());
        var ai = proxy(CampaignFleetAIAPI.class, Map.of());
        var fleet = controlled(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getAI" -> ai;
            case "getMemoryWithoutUpdate" -> memory;
            case "addAssignmentAtStart" -> {
                commands.add(args[0]);
                commands.add(args[1]);
                yield null;
            }
            case "addScript" -> { commands.add(args[0]); yield null; }
            default -> null;
        });
        context.fleet = fleet;
        f.delayed.getActions().get(0).doAction(context);
        assertNotNull(context.coordinates);
        assertSame(f.hyper, context.containingLocation);
        f.delayed.getActions().get(2).doAction(context);
        assertEquals(FleetAssignment.INTERCEPT, commands.get(0));
        assertSame(runner, commands.get(1));
        assertInstanceOf(MissionFleetAutoDespawn.class, commands.get(2));
        assertEquals("A", memory.get(CoopKallichorePatrol.OWNER));
        assertEquals(runner.getLocation(), memory.get(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET));
        assertTrue(CoopKallichorePatrol.canFollow(fleet, runner));
        assertFalse(CoopKallichorePatrol.canFollow(fleet, other));
        assertFalse(CoopKallichorePatrol.canFollow(fleet, f.host));
        assertTrue(CoopKallichorePatrol.canFollow(f.host, other), "ordinary fleets remain unchanged");
    }

    @Test
    void unrecognizedOrAmbiguousNativeTriggerLayoutDoesNotOfferARetrievalBinding() {
        var f = new Fixture();
        f.delayed.getActions().add(new HubMissionWithTriggers.OrderFleetInterceptPlayerAction(false));
        assertNull(CoopKallichorePatrol.plan(f.sector, f.mission, "A"));
        assertInstanceOf(BaseHubMission.InHyperRangeOfEntityChecker.class, f.delayed.getCondition());
    }

    @Test
    void nativeVipAmbushKeepsThePirateAndMercenaryRangeRulesAndOnlyInterceptsTheCarrier() {
        var f = new Fixture();
        var carrier = fleet(f.hyper, 1000, false);
        var partner = fleet(f.hyper, 0, true);
        CoopGuestMirrorHandle.publish("B", partner);
        for (boolean mercenary : List.of(false, true)) {
            CoopGuestMirrorHandle.clearIfSame("A", CoopGuestMirrorHandle.current("A"));
            var mission = vip(f, mercenary);
            var trigger = mission.getTriggers().get(0);
            var original = List.copyOf(trigger.getActions());
            var spawn = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.SpawnFleetAtPickedLocationAction.class);
            var position = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.PickLocationTowardsPlayerAction.class);
            var intercept = CoopKallichorePatrol.uniqueAction(trigger, HubMissionWithTriggers.OrderFleetInterceptPlayerAction.class);
            CoopAcademyVipAmbush.prepare(mission, "A");
            assertTrue(assertInstanceOf(CoopKallichorePatrol.GuestRange.class, trigger.getCondition()).follows("A"));
            assertSame(original.get(spawn), trigger.getActions().get(spawn));
            assertEquals(original.size(), trigger.getActions().size());
            assertFalse(trigger.getCondition().conditionsMet(), "host and nearby partner do not trigger the stock ambush");
            CoopGuestMirrorHandle.publish("A", carrier);
            assertEquals(!mercenary, trigger.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish("A", fleet(f.hyper, 32_000, true));
            assertFalse(trigger.getCondition().conditionsMet());
            var travelling = fleet(f.hyper, 3000, true);
            CoopGuestMirrorHandle.publish("A", travelling);
            assertTrue(trigger.getCondition().conditionsMet());
            var context = new MissionTrigger.TriggerActionContext(mission);
            var applied = new ArrayList<Object>();
            var memory = ApiProxies.memory(new HashMap<>());
            var ai = proxy(CampaignFleetAIAPI.class, Map.of());
            context.fleet = controlled(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getAI" -> ai;
                case "getMemoryWithoutUpdate" -> memory;
                case "addAssignmentAtStart" -> {
                    applied.add(args[0]);
                    applied.add(args[1]);
                    yield null;
                }
                case "addScript" -> { applied.add(args[0]); yield null; }
                default -> null;
            });
            trigger.getActions().get(position).doAction(context);
            assertNotNull(context.coordinates);
            assertSame(f.hyper, context.containingLocation);
            trigger.getActions().get(intercept).doAction(context);
            assertEquals(FleetAssignment.INTERCEPT, applied.get(0));
            assertSame(travelling, applied.get(1));
            assertInstanceOf(MissionFleetAutoDespawn.class, applied.get(2));
            assertEquals("A", memory.get(CoopAcademyVipAmbush.OWNER));
            assertTrue(CoopKallichorePatrol.canFollow(context.fleet, travelling));
            assertFalse(CoopKallichorePatrol.canFollow(context.fleet, f.host));
            assertFalse(CoopKallichorePatrol.canFollow(context.fleet, partner));
        }
    }

    @Test
    void ambiguousOrAbsentNativeVipAmbushRemainsStock() {
        var f = new Fixture();
        var mission = vip(f, false);
        var stock = mission.getTriggers().get(0);
        mission.getTriggers().add(vip(f, true).getTriggers().get(0));
        CoopAcademyVipAmbush.prepare(mission, "A");
        assertInstanceOf(BaseHubMission.InHyperRangeOfEntityChecker.class, stock.getCondition());
        mission.getTriggers().clear();
        CoopAcademyVipAmbush.prepare(mission, "A");
        assertTrue(mission.getTriggers().isEmpty());
    }

    private static GADeliverVIP vip(Fixture f, boolean mercenary) {
        var vip = new GADeliverVIP();
        vip.setGenRandom(new Random(42));
        var market = proxy(MarketAPI.class, Map.of("getPrimaryEntity", f.port, "getStarSystem", f.academySystem,
                "getMemoryWithoutUpdate", ApiProxies.memory(new HashMap<>())));
        vip.makeImportant(market, "$gaVIP_target", GADeliverVIP.Stage.DELIVER_VIP);
        vip.beginWithinHyperspaceRangeTrigger(market, 3f, mercenary, GADeliverVIP.Stage.DELIVER_VIP);
        vip.triggerPickLocationTowardsPlayer(f.anchor, 90f, BaseHubMission.getUnits(1.5f));
        vip.triggerSpawnFleetAtPickedLocation(mercenary ? "$gaVIP_merc" : "$gaVIP_pirate", null);
        vip.triggerOrderFleetInterceptPlayer();
        vip.endTrigger();
        return vip;
    }

    private static final class Fixture {
        final LocationAPI hyper = proxy(LocationAPI.class, Map.of());
        final CampaignFleetAPI host = fleet(hyper, 0, true);
        final SectorEntityToken port = entity(hyper, 0);
        final SectorEntityToken anchor = entity(hyper, 20000);
        final StarSystemAPI academySystem = proxy(StarSystemAPI.class, Map.of("getHyperspaceAnchor", anchor));
        final SectorEntityToken academy = proxy(SectorEntityToken.class, Map.of("getStarSystem", academySystem));
        final MarketAPI market = proxy(MarketAPI.class, Map.of("getPrimaryEntity", port));
        final EconomyAPI economy = proxy(EconomyAPI.class, Map.of("getMarket", market));
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final SectorAPI sector = proxy(SectorAPI.class, Map.of("getEconomy", economy, "getEntityById", academy,
                "getPlayerFleet", host, "getMemoryWithoutUpdate", global));
        final GAKallichore mission = new GAKallichore();
        final MissionTrigger delayed = new MissionTrigger();

        Fixture() {
            Global.setSector(sector);
            mission.setGenRandom(new Random(42));
            var local = new MissionTrigger();
            local.getStages().add(GAKallichore.Stage.RETURN_TO_ACADEMY);
            local.setCondition(new BaseHubMission.AlwaysTrueChecker());
            local.getActions().add(new HubMissionWithTriggers.PickLocationAtClosestToEntityJumpPointAction(null, port, 4000f));
            local.getActions().add(new HubMissionWithTriggers.PickLocationTowardsEntityAction(null, 30f, 5000f, 5000f, 3000f));
            local.getActions().add(new HubMissionWithTriggers.SpawnFleetAtPickedLocationAction(200f));
            delayed.getStages().add(GAKallichore.Stage.RETURN_TO_ACADEMY);
            delayed.setCondition(new BaseHubMission.InHyperRangeOfEntityChecker(port, 1f, true));
            delayed.getActions().add(new HubMissionWithTriggers.PickLocationTowardsEntityAction(anchor, 90f, 5000f, 5000f, 3000f));
            delayed.getActions().add(new HubMissionWithTriggers.SpawnFleetAtPickedLocationAction(200f));
            delayed.getActions().add(new HubMissionWithTriggers.OrderFleetInterceptPlayerAction(false));
            mission.getTriggers().add(local);
            mission.getTriggers().add(delayed);
        }
    }

    private static SectorEntityToken entity(LocationAPI loc, int x) {
        var coordinates = new Vector2f(x, 0);
        return proxy(SectorEntityToken.class, Map.of("getContainingLocation", loc, "getLocation", coordinates,
                "getLocationInHyperspace", coordinates));
    }

    private static CampaignFleetAPI fleet(LocationAPI loc, int x, boolean inHyperspace) {
        var coordinates = new Vector2f(x, 0);
        return proxy(CampaignFleetAPI.class, Map.of("getContainingLocation", loc, "getLocation", coordinates,
                "getLocationInHyperspace", coordinates, "isAlive", true, "isInHyperspace", inHyperspace));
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
