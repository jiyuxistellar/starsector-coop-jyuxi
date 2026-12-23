package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.impl.campaign.abilities.BaseToggleAbility;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import exerelin.campaign.MiningHelperLegacy;
import exerelin.campaign.abilities.AutoMineAbility;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import java.awt.Color;
import java.util.*;
import java.util.stream.Stream;
import static coop.career.NativeContactProductionLifecycleTest.field;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMiningHarassmentTest {
    private static final List<String> SEATS=FourPlayerCareerOrdersTest.ROOM;
    private static final String NATIVE_COUNTER="$nex_mining_harass";
    private final SectorAPI savedSector=Global.getSector();
    private final SettingsAPI savedSettings=Global.getSettings();

    @BeforeEach void selectNexData() throws Exception {
        var nexConfig=new JSONObject().put("builtInFactions",new JSONArray());
        Global.setSettings(proxy(SettingsAPI.class,(n,args)->switch(n){
            case "loadJSON","getMergedJSON","getMergedJSONForMod"->"exerelin_config.json".equals(args[0])
                    ?nexConfig:new JSONObject();
            case "getMergedSpreadsheetDataForMod"->new JSONArray();
            case "getColor"->Color.WHITE;
            case "getString"->"Mining";
            case "getCommoditySpec"->commoditySpec((String)args[0]);
            case "getAbilitySpec"->proxy(AbilitySpecAPI.class,(key,unused)->null);
            default->null;
        }));
    }
    @AfterEach void restore() {
        CoopGuestMirrorHandle.clear();Global.setSector(savedSector);Global.setSettings(savedSettings);
    }

    @Test void nativeCachePressureIsCapturedAndLocalThresholdIsRestored() throws Exception {
        var world=new World();Global.setSector(world.sector);
        try(var settings=new NexSettings()) {
            var relay=new NexMiningHarassment(world.sector);
            world.memory.set(NATIVE_COUNTER,2f);
            relay.attach();
            try {
                assertEquals(Float.POSITIVE_INFINITY,NexSettings.threshold());
                world.memory.set(NATIVE_COUNTER,6f);
                assertEquals(4,relay.takeRecordedPressure());
                assertEquals(2f,world.memory.getFloat(NATIVE_COUNTER));
                assertEquals(0,relay.takeRecordedPressure());
            } finally {relay.release();}
            assertEquals(100f,NexSettings.threshold());
            assertEquals(2f,world.memory.getFloat(NATIVE_COUNTER));
        }
    }

    @Test void pressureResetsOnlyForTheActualMiner() {
        var data=new HashMap<String,Object>();
        var pressure=CareerBoard.table(data,"nexMiningHarassPressure");
        for(String player:SEATS)assertFalse(NexMiningHarassment.advancePressure(pressure,player,3,8,0));
        for(String player:SEATS) {
            assertTrue(NexMiningHarassment.advancePressure(pressure,player,4,8,1));
            assertEquals("0",pressure.get(player));
            assertFalse(NexMiningHarassment.advancePressure(pressure,player,3,8,0));
            assertTrue(pressure.values().stream().allMatch("3"::equals));
        }
    }

    @TestFactory Stream<DynamicTest> fourSeatsResumePursuitWithTheExactSameOwner(){
        return SEATS.stream().map(owner->DynamicTest.dynamicTest(owner+" original mining target",()->{
            var world=new World();Global.setSector(world.sector);
            for(String guest:SEATS.subList(1,4))CoopGuestMirrorHandle.publish(guest,world.seats.get(guest));
            var target=world.seats.get(owner);
            assertTrue(CoopMissionPursuit.bindMining(world.patrol,owner));
            assertTrue(CoopMissionPursuit.bindMining(world.patrol,owner));assertEquals(1,world.scripts.size());
            assertOrder(world,0,FleetAssignment.ATTACK_LOCATION,target,0.5f);
            assertOrder(world,1,FleetAssignment.INTERCEPT,target,15f);
            for(String seat:SEATS)assertEquals(seat.equals(owner),CoopKallichorePatrol.canFollow(world.patrol,world.seats.get(seat)));
            if(owner.equals("H"))return;
            CoopGuestMirrorHandle.clearIfSame(owner,target);
            world.scripts.get(0).advance(1f);
            assertEquals(1,world.orders.size());assertEquals(FleetAssignment.HOLD,world.orders.get(0).getAssignment());
            var reconnected=world.miner();CoopGuestMirrorHandle.publish(owner,reconnected);
            world.scripts.get(0).advance(1f);
            assertEquals(1,world.orders.size());assertOrder(world,0,FleetAssignment.INTERCEPT,reconnected,13.5f);
            assertFalse(CoopKallichorePatrol.canFollow(world.patrol,target));
            assertTrue(CoopKallichorePatrol.canFollow(world.patrol,reconnected));
        }));
    }

    @TestFactory Stream<DynamicTest> planetAndAsteroidReceiptsCannotRollTwice(){
        return SEATS.subList(1,4).stream().flatMap(actor->Stream.of(false,true).flatMap(rock->Stream.of(false,true).map(manual->
                DynamicTest.dynamicTest(actor+" asteroid="+rock+" manual="+manual,()->{
            var world=new World();Global.setSector(world.sector);
            try(var settings=new NexSettings()) {
                var relay=new NexMiningDepletion(world.sector,"room");
                relay.observeLocal("H",false);
                try {
                    if(rock&&!manual)world.asteroidPosition.set(10f,0);
                    CoopGuestMirrorHandle.publish(actor,world.seats.get(actor));
                    String id=UUID.randomUUID().toString();
                    var row=Map.<String,Object>of("id",id,"mode",manual?"manual":"auto","site",rock?"asteroid":"planet",
                            "entity",rock?"mining-system":"planet-id","strength","15","machinery","0","pressure",3L,"player","otherSeat");
                    assertEquals(Map.of(),relay.authority("unknown",Map.of("miningCycle",row)));
                    assertEquals(id,relay.authority(actor,Map.of("miningCycle",row)).get("miningAck"));
                    float exhaustion=MiningHelperLegacy.getExhaustion(world.planet);
                    assertEquals(!rock,exhaustion>0);
                    assertEquals(0,MiningHelperLegacy.getExhaustion(world.asteroid));
                    var pressure=CareerBoard.table(world.save,"nexMiningHarassPressure");
                    assertEquals(Map.of(actor,"3"),pressure);
                    world.day=2;relay.authority(actor,Map.of("miningCycle",row));
                    assertEquals(Map.of(actor,"3"),pressure);
                    assertEquals(exhaustion,MiningHelperLegacy.getExhaustion(world.planet));
                } finally {relay.release();}
            }
        }))));
    }

    @Test void automaticAndManualNativeMiningKeepBothLocalCargosAndQueuedHostCyclesAfterRejoin() throws Exception {
        var a=new World();
        var b=new World();
        var authority=new World();
        var first=new LinkedHashMap<String,Object>();
        var requestB=new LinkedHashMap<String,Object>();
        Global.setSector(a.sector);
        try(var settings=new NexSettings()) {
            var localA=new NexMiningDepletion(a.sector,"offline-room");
            var localB=new NexMiningDepletion(b.sector,"offline-room");
            var host=new NexMiningDepletion(authority.sector,"offline-room");
            try {
                a.activeSeat="A";
                a.ability=new AutoMineAbility();
                a.ability.init("nex_auto_mine",a.seats.get("A"));
                field(BaseToggleAbility.class,a.ability,"turnedOn",true);
                var mine=AutoMineAbility.class.getDeclaredMethod("applyEffect",float.class,float.class);
                mine.setAccessible(true);
                localA.observeLocal("A",true);
                mine.invoke(a.ability,1f,1f);
                localA.observeLocal("A",true);
                localA.writeGuest(first);
                assertEquals("auto",cycle(first).get("mode"));
                var oreA=a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE);
                assertTrue(oreA>0);
                mine.invoke(a.ability,1f,1f);
                assertEquals(oreA,a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE));
                a.day++;
                mine.invoke(a.ability,1f,1f);
                localA.observeLocal("A",true);
                assertTrue(a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE)>oreA);

                Global.setSector(b.sector);
                b.activeSeat="B";
                localB.observeLocal("B",true);
                var dialog=proxy(InteractionDialogAPI.class,(key,args) -> switch (key) {
                    case "getInteractionTarget" -> b.planet;
                    case "getTextPanel" -> proxy(TextPanelAPI.class,(method,unused) -> null);
                    case "getOptionPanel" -> proxy(OptionPanelAPI.class,(method,unused) -> null);
                    default -> null;
                });
                assertTrue(localB.manual(dialog,Map.of(),true));
                assertFalse(localB.manual(dialog,Map.of(),true));
                localB.writeGuest(requestB);
                assertEquals("manual",cycle(requestB).get("mode"));
                assertTrue(b.seats.get("B").getCargo().getCommodityQuantity(Commodities.ORE)>0);
                assertEquals(0,b.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE));

                Global.setSector(authority.sector);
                host.observeLocal("H",false);
                CoopGuestMirrorHandle.publish("A",authority.seats.get("A"));
                CoopGuestMirrorHandle.publish("B",authority.seats.get("B"));
                var firstAck=host.authority("A",first);
                var bAck=host.authority("B",requestB);
                assertEquals(cycle(first).get("id"),firstAck.get("miningAck"));
                assertEquals(cycle(requestB).get("id"),bAck.get("miningAck"));
                assertEquals(Map.of("A","1","B","1"),CareerBoard.table(authority.save,"nexMiningHarassPressure"));
                Global.setSector(a.sector);
                float atReconnect=a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE);
                localA.apply(firstAck);
                var second=new LinkedHashMap<String,Object>();
                localA.writeGuest(second);
                assertNotEquals(cycle(first).get("id"),cycle(second).get("id"));

                Global.setSector(authority.sector);
                var original=authority.seats.get("A");
                CoopGuestMirrorHandle.clearIfSame("A",original);
                assertTrue(host.authority("A",second).isEmpty());
                CoopGuestMirrorHandle.publish("A",authority.miner());
                var restored=new NexMiningDepletion(authority.sector,"offline-room");
                restored.observeLocal("H",false);
                try {
                    float afterFirst=MiningHelperLegacy.getExhaustion(authority.planet);
                    assertFalse(restored.authority("A",second).containsKey("miningAck"));
                    assertEquals(afterFirst,MiningHelperLegacy.getExhaustion(authority.planet));
                    MiningHelperLegacy.getExhaustionMap().put(authority.planet,MiningHelperLegacy.MAX_EXHAUSTION-.001f);
                    authority.day++;
                    var secondAck=restored.authority("A",second);
                    assertEquals(cycle(second).get("id"),secondAck.get("miningAck"));
                    assertEquals(MiningHelperLegacy.MAX_EXHAUSTION,MiningHelperLegacy.getExhaustion(authority.planet));
                    assertEquals(Map.of("A","2","B","1"),CareerBoard.table(authority.save,"nexMiningHarassPressure"));
                    restored.authority("A",second);
                    restored.authority("B",requestB);
                    assertEquals(Map.of("A","2","B","1"),CareerBoard.table(authority.save,"nexMiningHarassPressure"));
                    MiningHelperLegacy.renewResources(1f);
                    assertTrue(MiningHelperLegacy.getExhaustion(authority.planet)<MiningHelperLegacy.MAX_EXHAUSTION);
                    Global.setSector(a.sector);
                    localA.apply(secondAck);
                    assertEquals(MiningHelperLegacy.MAX_EXHAUSTION,MiningHelperLegacy.getExhaustion(a.planet));
                    assertEquals(atReconnect,a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE));
                    var confirmed=new LinkedHashMap<String,Object>();
                    new NexMiningDepletion(a.sector,"offline-room").writeGuest(confirmed);
                    assertFalse(confirmed.containsKey("miningCycle"));

                    a.day++;
                    a.ability.deactivate();
                    assertFalse(a.ability.isActive());
                    float lastOre=a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE);
                    assertTrue(lastOre>atReconnect);
                    localA.observeLocal("A",true);
                    var lastRoll=new LinkedHashMap<String,Object>();
                    localA.writeGuest(lastRoll);
                    assertEquals("auto",cycle(lastRoll).get("mode"));
                    Global.setSector(authority.sector);
                    authority.day++;
                    float previousLevel=MiningHelperLegacy.getExhaustion(authority.planet);
                    var lastAck=restored.authority("A",lastRoll);
                    assertEquals(cycle(lastRoll).get("id"),lastAck.get("miningAck"));
                    float lastLevel=MiningHelperLegacy.getExhaustion(authority.planet);
                    assertTrue(lastLevel>previousLevel);
                    assertEquals(lastAck,restored.authority("A",lastRoll));
                    assertEquals(lastLevel,MiningHelperLegacy.getExhaustion(authority.planet));
                    int nativePressure=((Number)cycle(lastRoll).get("pressure")).intValue();
                    assertEquals(Map.of("A",Integer.toString(2+nativePressure),"B","1"),
                            CareerBoard.table(authority.save,"nexMiningHarassPressure"));
                    Global.setSector(a.sector);
                    localA.apply(lastAck);
                    a.day++;
                    a.ability.advance(1f);
                    localA.observeLocal("A",true);
                    assertEquals(lastOre,a.seats.get("A").getCargo().getCommodityQuantity(Commodities.ORE));
                    confirmed.clear();
                    localA.writeGuest(confirmed);
                    assertFalse(confirmed.containsKey("miningCycle"));
                } finally { restored.release(); }
            } finally { host.release();localB.release();localA.release(); }
        }
    }

    @Test void harassmentReacquiresTheSameMinerWhenNativeBattleClearsItsAssignments() {
        var world=new World();Global.setSector(world.sector);
        var a=world.seats.get("A");
        var b=world.seats.get("B");
        CoopGuestMirrorHandle.publish("A",a);
        CoopGuestMirrorHandle.publish("B",b);
        assertTrue(CoopMissionPursuit.bindMining(world.patrol,"A"));
        assertOrder(world,0,FleetAssignment.ATTACK_LOCATION,a,.5f);
        world.patrolBattle=proxy(BattleAPI.class,(key,args) -> null);
        world.orders.clear();
        var pursuit=world.scripts.get(0);
        pursuit.advance(2f);
        assertTrue(world.orders.isEmpty());
        world.patrolBattle=null;
        pursuit.advance(.75f);
        assertOrder(world,0,FleetAssignment.INTERCEPT,a,14.75f);
        assertFalse(CoopKallichorePatrol.canFollow(world.patrol,b));
        pursuit.advance(.25f);
        assertEquals(1,world.orders.size());
    }

    private static Map<?,?> cycle(Map<String,Object> packet) { return assertInstanceOf(Map.class,packet.get("miningCycle")); }

    private static CommoditySpecAPI commoditySpec(String id) {
        return proxy(CommoditySpecAPI.class,(method,args) -> switch (method) {
            case "getName", "getId" -> id;
            case "getIconName" -> "mineral";
            default -> null;
        });
    }

    private static void assertOrder(World world,int i,FleetAssignment assignment,CampaignFleetAPI target,float days) {
        var order=world.orders.get(i);
        assertEquals(assignment,order.getAssignment());assertSame(target,order.getTarget());assertEquals(days,order.getMaxDurationInDays());
    }

    private static final class NexSettings extends MiningHelperLegacy implements AutoCloseable {
        private final float before=miningHarassThreshold;
        private final boolean enabled=enableMiningHarass;
        private final Float priorStrength=miningShips.put("coop-test-miner",20f);
        private final Map<String,Float> priorOre=miningConditions.put(Conditions.ORE_MODERATE,Map.of(Commodities.ORE,1f));
        private final float priorCache=baseCacheChance;
        NexSettings(){miningHarassThreshold=100f;enableMiningHarass=true;baseCacheChance=0;}
        static float threshold(){return miningHarassThreshold;}
        @Override public void close(){
            miningHarassThreshold=before;enableMiningHarass=enabled;baseCacheChance=priorCache;
            if(priorStrength==null)miningShips.remove("coop-test-miner");else miningShips.put("coop-test-miner",priorStrength);
            if(priorOre==null)miningConditions.remove(Conditions.ORE_MODERATE);else miningConditions.put(Conditions.ORE_MODERATE,priorOre);
        }
    }

    private static final class World {
        final Map<String,Object> save=new HashMap<>(Map.of(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"H"));
        final Map<String,CampaignFleetAPI> seats=new HashMap<>();
        final List<com.fs.starfarer.api.EveryFrameScript> scripts=new ArrayList<>();
        final List<FleetAssignmentDataAPI> orders=new ArrayList<>();
        long day=1;
        String activeSeat="H";
        AutoMineAbility ability;
        BattleAPI patrolBattle;
        final Vector2f minerPosition=new Vector2f(),asteroidPosition=new Vector2f(90,0);
        final Map<String,Object> values=new HashMap<>();
        final Map<String,Float> expiry=new HashMap<>();
        final MemoryAPI memory=proxy(MemoryAPI.class,(n,a)->switch(n){
            case "get" -> values.get(a[0]);case "getBoolean" -> Boolean.TRUE.equals(values.get(a[0]));
            case "getFloat" -> ((Number)values.getOrDefault(a[0],0)).floatValue();
            case "contains" -> values.containsKey(a[0]) && expiry.getOrDefault(a[0],Float.POSITIVE_INFINITY)>day;
            case "getExpire" -> Math.max(0,expiry.getOrDefault(a[0],0f)-day);
            case "set" -> {values.put((String)a[0],a[1]);if(a.length==3)expiry.put((String)a[0],day+(float)a[2]);yield null;}
            case "unset" -> {values.remove(a[0]);expiry.remove(a[0]);yield null;}
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,this::sector);
        final LocationAPI location=proxy(LocationAPI.class,this::location);
        final MarketConditionAPI ore=proxy(MarketConditionAPI.class,(n,a)->switch(n){
            case "getId" -> Conditions.ORE_MODERATE;case "isSurveyed" -> true;default -> null;
        });
        final MarketAPI oreLand=proxy(MarketAPI.class,(n,a)->switch(n){
            case "getConditions" -> List.of(ore);case "isPlanetConditionMarketOnly" -> true;
            case "getHazardValue" -> 1f;default -> null;
        });
        final PlanetAPI planet=proxy(PlanetAPI.class,(n,a)->switch(n){
            case "getId", "getName" -> "planet-id";case "getLocation" -> new Vector2f(50,0);
            case "getContainingLocation" -> location;case "getMarket" -> oreLand;default -> null;
        });
        final AsteroidAPI asteroid=proxy(AsteroidAPI.class,(n,a)->switch(n){
            case "getLocation" -> asteroidPosition;case "getContainingLocation" -> location;default -> null;
        });
        final CampaignFleetAPI patrol=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "getAI" -> proxy(CampaignFleetAIAPI.class,(method,args)->null);
            case "getBattle" -> patrolBattle;
            case "isAlive" -> true;case "getContainingLocation" -> location;case "getLocation" -> minerPosition;
            case "getMemoryWithoutUpdate" -> memory;case "addScript" -> {scripts.add((com.fs.starfarer.api.EveryFrameScript)a[0]);yield null;}
            case "getCurrentAssignment" -> orders.isEmpty()?null:orders.get(0);
            case "removeFirstAssignment" -> {orders.remove(0);yield null;}
            case "addAssignmentAtStart" -> {orders.add(0,proxy(FleetAssignmentDataAPI.class,(key,args)->switch(key){
                case "getAssignment" -> a[0];case "getTarget" -> a[1];case "getMaxDurationInDays" -> a[2];default -> null;
            }));yield null;}
            default -> null;
        });

        World(){for(String player:SEATS)seats.put(player,miner());}

        Object sector(String n,Object[] a){return switch(n){
            case "getPersistentData" -> save;case "getPlayerFleet" -> seats.get(activeSeat);case "getMemoryWithoutUpdate" -> memory;
            case "getCharacterData" -> proxy(CharacterDataAPI.class,(method,args) -> "getMemoryWithoutUpdate".equals(method) ? memory : null);
            case "getIntelManager" -> proxy(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class,(method,args) -> null);
            case "getEntityById" -> "planet-id".equals(a[0])?planet:null;
            case "getEconomy" -> proxy(EconomyAPI.class,(method,args)->switch(method){
                case "getMarkets","getMarketsCopy" -> List.of();case "getCommoditySpec" -> commoditySpec((String)args[0]);default -> null;
            });
            case "getClock" -> proxy(CampaignClockAPI.class,(method,args)->switch(method){
                case "getTimestamp" -> day;case "getElapsedDaysSince" -> (float)(day-(Long)args[0]);case "convertToDays" -> args[0];default -> null;
            });
            default -> null;
        };}

        Object location(String n,Object[] a){return switch(n){
            case "getId" -> "mining-system";case "getPlanets" -> List.of(planet);case "getAsteroids" -> List.of(asteroid);
            case "createToken" -> proxy(SectorEntityToken.class,(method,args)->null);default -> null;
        };}

        CampaignFleetAPI miner(){
            var hull=proxy(ShipHullSpecAPI.class,(n,a)->"coop-test-miner");
            var variant=proxy(ShipVariantAPI.class,(n,a)->n.equals("getHullSpec")?hull:List.of());
            var member=proxy(FleetMemberAPI.class,(n,a)->switch(n){
                case "getVariant" -> variant;case "getRepairTracker" -> proxy(RepairTrackerAPI.class,(method,args)->0.7f);
                default -> null;
            });
            var fleet=proxy(FleetDataAPI.class,(n,a)->n.equals("getMembersListCopy") || n.equals("getCombatReadyMembersListCopy") ? List.of(member):null);
            var stock=new HashMap<>(Map.of(Commodities.HEAVY_MACHINERY,20f));
            var cargo=proxy(CargoAPI.class,(n,a)->switch(n){
                case "getCommodityQuantity" -> stock.getOrDefault(a[0],0f);
                case "addCommodity" -> {stock.merge((String)a[0],(float)a[1],Float::sum);yield null;}
                case "getMaxCapacity" -> 10000f;
                default -> null;
            });
            var faction=proxy(FactionAPI.class,(n,a)->switch(n){
                case "getId" -> Factions.PLAYER;case "isPlayerFaction" -> true;default -> null;
            });
            var commander=proxy(PersonAPI.class,(n,a) -> "getStats".equals(n)?proxy(MutableCharacterStatsAPI.class,(method,args)->null):null);
            return proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                case "isAlive" -> true;case "getFleetData" -> fleet;case "getLocation" -> minerPosition;case "getContainingLocation" -> location;
                case "getCargo" -> cargo;case "getFaction" -> faction;case "getCommander" -> commander;case "getAbility" -> ability;
                default -> null;
            });
        }
    }
}
