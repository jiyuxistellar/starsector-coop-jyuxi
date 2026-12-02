package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.ConstructionQueue;
import com.fs.starfarer.api.util.MutableValue;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonySync;
import coop.net.*;
import coop.seed.CoopSeedSync;
import coop.session.*;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import org.junit.jupiter.api.*;
import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

/** Runs unchanged against the archived 297 JAR and the repaired JAR. Only old public types are
 * referenced, including in helpers. Direct Replicator API coverage; no socket/Pump replay claim. */
class RawCoopColonyRetry298Test {
    static final String PLANET="Dagon:planet_3_0", MARKET="market_"+PLANET;
    static final String CAMPAIGN="campaign-298", SEED="MN-298-colony-world", TERRAIN="terrain298";
    SettingsAPI oldSettings;SectorAPI oldSector;
    @BeforeEach void before(){oldSettings=Global.getSettings();oldSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(oldSector);Global.setSettings(oldSettings);}

    @TestFactory Collection<DynamicTest> missingTargetCanRecoverWithTheSameEventAndSequence(){
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++){
            int participants=count,actor=seat;
            cases.add(DynamicTest.dynamicTest(participants+"p live founding by "+"HABC".charAt(actor)+", missing target then same envelope",()->{
                var room=new Room(participants);var world=new NativeWorld();Global.setSector(world.sector);
                world.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,CAMPAIGN);
                var clock=new AtomicLong(10_000);var replicator=new CoopCampaignReplicator(room.net,room.host,clock::get);
                var counted=new ArrayList<String>();replicator.setStatsSink(new CoopCampaignReplicator.StatsSink(){
                    public void onTrade(String p,String m,long c){}public void onMissionClaimed(String p){}public void onSalvageConsumed(){}
                    public void onColonyFounded(String p){counted.add(p);}
                });
                replicator.registerOn(world.sector);
                try{
                    var guest=room.guests.get(actor-1);String nonce="live-298-"+actor;
                    var event=new CoopColonySync.Event("founding-298-"+actor,CoopColonySync.Kind.FOUNDED,PLANET,MARKET,
                            guest.localPlayerId(),"正常新殖民","player",3,false,"FULL",false,
                            List.of(new CoopColonySync.ConditionState("population_3",true)),List.of(),List.of(),List.of());
                    var mgmt=new CoopColonyManagement.State("management-298-"+actor,MARKET,guest.localPlayerId(),false,false,false,false,List.of(),List.of());
                    var message=live(room.host,guest,event,mgmt,nonce,77L,clock.get());
                    assertEquals(0L,CoopMessages.payload(message).optionalLong("baseRevision",-1));
                    assertTrue(replicator.handle(message)); // Entity genuinely does not resolve yet.
                    clock.addAndGet(2_001);replicator.tickColonyLifecycle();
                    var target=world.addPlanet();
                    // Identical event, operation nonce, sequence and authenticated sender; no new
                    // founding is invented to work around a prematurely consumed event ledger.
                    assertTrue(replicator.handle(message));clock.addAndGet(2_001);replicator.tickColonyLifecycle();
                    assertTrue(target.owned,"the original pending founding must create the real resolved market");
                    assertFalse(target.conditionOnly);assertEquals(3,target.size);assertTrue(target.inEconomy);
                    assertEquals("正常新殖民",target.name);assertEquals("player",target.faction);
                    assertEquals(List.of(guest.localPlayerId()),counted,"a successful remote LIVE counts once, after apply");
                    assertEquals(1,world.addMarketCalls);assertEquals(1,target.sizeWrites);
                    assertEquals(100_000f,world.credits.get(),.0001f);assertTrue(world.cargoDebits.isEmpty());
                    assertTrue(replicator.handle(message));clock.addAndGet(2_001);replicator.tickColonyLifecycle();
                    assertEquals(1,world.addMarketCalls);assertEquals(1,target.sizeWrites);assertEquals(1,counted.size());
                }finally{replicator.dispose(world.sector);}
            }));
        }
        return cases;
    }

    static CoopMessages.Message live(CoopSessionState host,CoopSessionState guest,CoopColonySync.Event event,
                                     CoopColonyManagement.State mgmt,String nonce,long seq,long now){
        String world=CAMPAIGN+'\n'+host.seedString()+'\n'+host.sectorFingerprint();
        String body="{\"colonyRecovery\":\"LIVE\",\"worldKey\":\""+CoopJson.escape(world)+"\",\"revision\":0,\"baseRevision\":0,\"nonce\":\""+CoopJson.escape(nonce)
                +"\",\"colony\":\""+CoopJson.escape(event.encode())+"\",\"mgmt\":\""+CoopJson.escape(mgmt.encode())+"\",\"reason\":\"\"}";
        return new CoopMessages.Message(CoopMessages.Type.COLONY_FOUNDED,host.sessionId(),seq,now,body).withSenderId(guest.localPlayerId());
    }
    static final class Room {
        final CoopSessionState host=new CoopSessionState();final List<CoopSessionState> guests=new ArrayList<>();
        final RecordingNetService net;
        Room(int count){
            host.startHost("H");net=new RecordingNetService(CoopConnectionRole.HOST,count-1);
            for(int seat=1;seat<count;seat++){
                var guest=new CoopSessionState();guest.startGuest(""+"HABC".charAt(seat));
                host.hostAcceptGuest(new CoopPlayerInfo(guest.localPlayerId(),guest.localName()),3);
                String sid=host.hostAcceptHandshakeForPeer(guest.localPlayerId());var accepted=host.peerRegistry().find(guest.localPlayerId()).orElseThrow();
                host.peerRegistry().recordSeedLock(guest.localPlayerId(),298,SEED,TERRAIN);
                guest.guestAcceptLobby(host.provisionalLobbyId(),new CoopPlayerInfo(host.localPlayerId(),host.localName()));
                guest.guestAcceptHandshake(sid,accepted.peerSessionId());guest.recordSeedLock(298,SEED,TERRAIN);
                net.connectedPeerIds.add(guest.localPlayerId());guests.add(guest);
            }
            host.recordSeedLock(298,SEED,TERRAIN);
        }
    }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,BiFunction<String,Object[],Object> body){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            Object[] args=a==null?new Object[0]:a;
            return switch(m.getName()){
                case "equals"->p==args[0];case "hashCode"->System.identityHashCode(p);case "toString"->type.getSimpleName()+"@"+System.identityHashCode(p);
                default->{Object value=body.apply(m.getName(),args);yield value==null?defaultValue(m.getReturnType()):value;}
            };
        });
    }
    static final class NativeWorld {
        final Map<String,Object> saved=new LinkedHashMap<>();final Map<String,NativeMarket> planets=new LinkedHashMap<>();
        final List<Object> listeners=new ArrayList<>();final List<String> cargoDebits=new ArrayList<>();
        final MutableValue credits=new MutableValue(100_000);final SectorAPI sector;final StarSystemAPI system;int addMarketCalls;
        NativeWorld(){
            system=api(StarSystemAPI.class,(m,a)->switch(m){case "getId","getName"->"Dagon";case "getPlanets"->planets.values().stream().map(x->x.planet).toList();case "getAllEntities"->new ArrayList<SectorEntityToken>(planets.values().stream().map(x->x.planet).toList());default->null;});
            var economy=api(EconomyAPI.class,(m,a)->switch(m){
                case "getMarket"->planets.values().stream().filter(x->x.inEconomy&&MARKET.equals(a[0])).map(x->x.market).findFirst().orElse(null);
                case "getMarketsCopy"->planets.values().stream().filter(x->x.inEconomy).map(x->x.market).toList();
                case "addMarket"->{addMarketCalls++;planets.values().stream().filter(x->x.market==a[0]).forEach(x->x.inEconomy=true);yield null;}
                default->null;
            });
            var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->new ArrayList<>();case "removeCommodity","removeCrew","removeSupplies","removeFuel"->{cargoDebits.add(m);yield null;}default->null;});
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"player";case "getCargo"->cargo;case "getContainingLocation"->system;case "getFleetData"->api(FleetDataAPI.class,(n,b)->n.equals("getMembersListCopy")||n.equals("getSnapshot")?new ArrayList<>():null);default->null;});
            var memory=ApiProxies.memory(new LinkedHashMap<>());var lm=ApiProxies.listenerManager(listeners);
            sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPersistentData"->saved;case "getSeedString"->SEED;case "getMemory","getMemoryWithoutUpdate"->memory;
                case "getPlayerFleet"->fleet;case "getEconomy"->economy;case "getListenerManager"->lm;
                case "getEntityById"->{var p=planets.get(a[0]);yield p==null?null:p.planet;}
                case "getStarSystems","getAllLocations"->List.of(system);case "getCampaignUI"->api(CampaignUIAPI.class,(n,b)->null);
                default->null;
            });
        }
        NativeMarket addPlanet(){var value=new NativeMarket(system);planets.put(PLANET,value);return value;}
    }
    static final class NativeMarket {
        final MarketAPI market;final PlanetAPI planet;final ConstructionQueue queue=new ConstructionQueue();
        final MemoryAPI memory=ApiProxies.memory(new LinkedHashMap<>());final Set<String> conditions=new LinkedHashSet<>(),surveyed=new LinkedHashSet<>();
        boolean conditionOnly=true,owned,inEconomy;int size=1,sizeWrites;String name=PLANET,faction="neutral";
        MarketAPI.SurveyLevel survey=MarketAPI.SurveyLevel.NONE;
        NativeMarket(StarSystemAPI system){
            final MarketAPI[] holder=new MarketAPI[1];
            planet=api(PlanetAPI.class,(m,a)->switch(m){case "getId"->PLANET;case "getName"->name;case "getMarket"->holder[0];case "getStarSystem","getContainingLocation"->system;case "setFaction"->{faction=(String)a[0];yield null;}default->null;});
            market=holder[0]=api(MarketAPI.class,(m,a)->switch(m){
                case "getId"->MARKET;case "getName"->name;case "setName"->{name=(String)a[0];yield null;}
                case "getFactionId"->faction;case "setFactionId"->{faction=(String)a[0];yield null;}
                case "getSize"->conditionOnly?1:size;case "setSize"->{sizeWrites++;if(!conditionOnly)size=(int)a[0];yield null;}
                case "isPlanetConditionMarketOnly"->conditionOnly;case "setPlanetConditionMarketOnly"->{conditionOnly=(boolean)a[0];yield null;}
                case "isPlayerOwned"->owned;case "setPlayerOwned"->{owned=(boolean)a[0];yield null;}case "isInEconomy"->inEconomy;
                case "getPrimaryEntity","getPlanetEntity"->planet;case "getConnectedEntities"->new LinkedHashSet<>(List.of(planet));case "getStarSystem","getContainingLocation"->system;
                case "getMemory","getMemoryWithoutUpdate"->memory;case "getConstructionQueue"->queue;
                case "getIndustries","getSubmarketsCopy","getPeopleCopy"->new ArrayList<>();
                case "getConditions"->conditions.stream().map(id->api(MarketConditionAPI.class,(n,b)->switch(n){case "getId"->id;case "isSurveyed"->surveyed.contains(id);case "setSurveyed"->{if((boolean)b[0])surveyed.add(id);else surveyed.remove(id);yield null;}default->null;})).toList();
                case "hasCondition"->conditions.contains(a[0]);case "addCondition"->{conditions.add((String)a[0]);yield a[0];}case "removeCondition"->{conditions.remove(a[0]);yield null;}
                case "getSurveyLevel"->survey;case "setSurveyLevel"->{survey=(MarketAPI.SurveyLevel)a[0];yield null;}
                case "getCommDirectory"->api(CommDirectoryAPI.class,(n,b)->null);
                default->null;
            });
        }
    }
}
