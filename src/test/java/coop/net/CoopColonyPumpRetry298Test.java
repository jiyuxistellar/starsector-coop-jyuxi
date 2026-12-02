package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.PlayerColonizationListener;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.ConstructionQueue;
import com.fs.starfarer.api.util.MutableValue;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.*;
import coop.testing.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** UNEXECUTED S57 integration draft. The business entry points are an actual registered native
 * colonization listener and public NetPump.advance. No recovery-service handle/tick/onLocal or
 * substituted World is called. Real production Replicator/native adapter, reliable ACK/dedup and
 * pending tick must compose correctly. API proxies expose engine state/cost boundaries; this is
 * not native colony simulation, a game renderer or multiple running game processes.
 */
class CoopColonyPumpRetry298Test {
    static final String PLANET="Dagon:planet_3_0",MARKET="market_"+PLANET;
    static final String CAMPAIGN="campaign-298",SEED="MN-298-colony-world",TERRAIN="terrain298";
    SettingsAPI previousSettings;SectorAPI previousSector;
    @BeforeEach void before(){previousSettings=Global.getSettings();previousSector=Global.getSector();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(previousSector);Global.setSettings(previousSettings);
        coop.save.CoopSaveCheckpoint.setActive(null);CoopStallNotice.setActive(null);
        coop.ui.CoopSessionIntelFeed.uninstall();coop.campaign.CoopCreditTransfer.uninstall();}

    @ParameterizedTest @ValueSource(ints={2,3,4})
    void anAcknowledgedReliableFoundingRepairsOnOrdinaryPumpFramesWithoutAnotherBusinessDelivery(int players){
        try(var room=new Room(players)){
            var host=room.host;var actor=room.ends.get(players-1);
            // Normal frames register real production listeners and establish empty colony baselines.
            for(var end:room.ends)end.frame();
            room.discardTransportSetup();
            var missing=host.world.planets.remove(PLANET);
            actor.world.target.nativeFounded("客机"+players+"人场原生殖民");
            actor.world.use();
            var listener=actor.world.listeners.stream().filter(PlayerColonizationListener.class::isInstance)
                    .map(PlayerColonizationListener.class::cast).findFirst().orElseThrow();
            listener.reportPlayerColonizedPlanet(actor.world.target.planet);
            actor.frame();
            var live=actor.net.wire.stream().map(Wire::message).filter(m->colony(m)&&action(m).equals("LIVE"))
                    .findFirst().orElseThrow(); // This is the actual producer's wire, nonce and durable outbox.
            assertEquals(actor.id(),live.senderId());assertEquals(host.session.sessionId(),live.sessionId());
            assertEquals(CAMPAIGN+'\n'+SEED+'\n'+TERRAIN,CoopMessages.payload(live).requiredString("worldKey"));
            assertEquals(0,CoopMessages.payload(live).optionalLong("baseRevision",-1));
            room.route();host.frame(); // H's actual reliable receiver accepts and ACKs before engine target resolves.
            assertEquals(1,host.pump.appliedReliableSeqCount(actor.id()));
            assertTrue(host.acks().contains(live.seq()),"transport receipt must be visible even while application is pending");
            assertEquals(0,revision(host));assertEquals(0,host.pump.sessionStatsForTest().coloniesFoundedTeam());
            assertEquals(0,host.world.addMarketCalls);assertFalse(missing.owned);assertTrue(host.states().isEmpty());

            // Exactly the same reliable seq is genuinely suppressed by the pump, not sent directly
            // into the Replicator. It cannot be the mechanism which later fixes native state.
            host.net.inbound.add(live);host.frame();
            assertEquals(1,host.pump.reliableDuplicatesDropped());
            assertEquals(1,host.pump.appliedReliableSeqCount(actor.id()));assertEquals(0,revision(host));
            assertEquals(2,host.acks().stream().filter(seq->seq==live.seq()).count());
            assertTrue(host.net.inbound.isEmpty());

            // Make only the native target resolvable. Do not tick the actor/outbox, route another
            // LIVE, invoke the service, or invoke Replicator.handle/tick. Public pump advance must
            // reach tickColonyLifecycle and its own pending application retry.
            host.world.planets.put(PLANET,missing);room.now.addAndGet(2_001);host.frame();
            assertTrue(missing.owned);assertFalse(missing.conditionOnly);assertTrue(missing.inEconomy);
            assertEquals(3,missing.size);assertEquals(actor.world.target.name,missing.name);
            assertEquals(1,host.world.addMarketCalls);assertEquals(1,missing.sizeWrites);assertEquals(1,revision(host));
            assertEquals(1,host.pump.sessionStatsForTest().coloniesFoundedTeam());
            assertEquals(1,host.pump.sessionStatsForTest().player(actor.id()).coloniesFounded());
            assertEquals(1,actor.net.wire.stream().filter(w->colony(w.message())&&action(w.message()).equals("LIVE")).count(),
                    "the sender has produced no second LIVE to conceal a missing pump retry connection");
            assertEquals(new LinkedHashSet<>(room.ends.subList(1,players).stream().map(End::id).toList()),
                    new LinkedHashSet<>(host.states().stream().map(Wire::to).toList()),"H publishes actual STATE to every admitted guest");

            room.route(); // H's real broadcasts enter each actual guest pump's inbound queue.
            for(var guest:room.ends.subList(1,players))guest.frame();
            for(var end:room.ends){
                assertTrue(end.world.target.owned);assertTrue(end.world.target.inEconomy);assertEquals(3,end.world.target.size);
                assertEquals(actor.world.target.name,end.world.target.name);assertEquals(1,revision(end));
                assertEquals(100_000f,end.world.credits.get());assertTrue(end.world.cargoDebits.isEmpty());
                if(end==actor){assertEquals(0,end.world.addMarketCalls);assertEquals(0,end.world.target.sizeWrites,
                        "an originator's matching STATE ACK saves metadata without replaying native founding");}
                else{assertEquals(1,end.world.addMarketCalls);assertEquals(1,end.world.target.sizeWrites);}
                if(end!=actor)assertEquals(0,host.pump.sessionStatsForTest().player(end.id()).coloniesFounded());
            }
            room.route();host.frame();room.now.addAndGet(2_001);host.frame();
            assertEquals(1,host.pump.sessionStatsForTest().coloniesFoundedTeam());
            assertEquals(1,host.world.addMarketCalls);assertEquals(1,missing.sizeWrites);assertEquals(1,revision(host));
            assertEquals(1,actor.net.wire.stream().filter(w->colony(w.message())&&action(w.message()).equals("LIVE")).count());
        }
    }

    static boolean colony(CoopMessages.Message m){return m.type()==CoopMessages.Type.COLONY_FOUNDED||m.type()==CoopMessages.Type.COLONY_ABANDONED;}
    static String action(CoopMessages.Message m){return CoopMessages.payload(m).optionalString("colonyRecovery","");}
    static long revision(End e){
        Object root=e.world.saved.get("coop.colonyRecovery.v1");if(!(root instanceof Map<?,?> rows))return 0;
        Object scoped=rows.get(CAMPAIGN+'\n'+SEED+'\n'+TERRAIN);if(!(scoped instanceof Map<?,?> scope))return 0;
        Object p=scope.get("planets");if(!(p instanceof Map<?,?> planets))return 0;
        Object raw=planets.get(PLANET);if(!(raw instanceof Map<?,?> row))return 0;
        return Long.parseLong(Objects.toString(row.get("revision"),"0"));
    }
    record Wire(String to,CoopMessages.Message message){}
    static final class Net extends RecordingNetService {
        final String local;final List<Wire> wire=new ArrayList<>();int cursor;
        Net(CoopConnectionRole role,String local,int capacity){super(role,capacity);this.local=local;}
        void emit(String to,CoopMessages.Message message){var stamped=message.withSenderId(local);super.send(stamped);wire.add(new Wire(to,stamped));}
        @Override public void send(CoopMessages.Message m){emit("",m);}
        @Override public void sendTo(String to,CoopMessages.Message m){emit(to==null?"":to,m);}
        @Override public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){if(!isPeerConnected(to))return false;emit(to,m);return true;}
        List<Wire> take(){var out=new ArrayList<>(wire.subList(cursor,wire.size()));cursor=wire.size();return out;}
    }
    static final class End {
        final CoopSessionState session;final Net net;final World world;final CoopNetPump pump;
        End(CoopSessionState session,Net net,AtomicLong now){
            this.session=session;this.net=net;world=new World();world.use();
            world.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,CAMPAIGN);
            pump=new CoopNetPump(net,session,now::get,
                    ()->new CoopHandshakeManifest("0.98a-RC8","0.2.98","fixture",List.of()),()->false,
                    ()->new CoopSeedSync.SeedData(298,SEED,TERRAIN),()->TERRAIN,()->SEED);
        }
        String id(){return session.localPlayerId();}
        void frame(){world.use();pump.advance(0f);}
        List<Long> acks(){return net.wire.stream().map(Wire::message).filter(m->m.type()==CoopMessages.Type.RELIABLE_ACK)
                .flatMap(m->CoopMessages.parseReliableAckSeqs(m).stream()).toList();}
        List<Wire> states(){return net.wire.stream().filter(w->colony(w.message())&&action(w.message()).equals("STATE")).toList();}
    }
    static final class Room implements AutoCloseable {
        final AtomicLong now=new AtomicLong(10_000);final List<End> ends=new ArrayList<>();final End host;
        Room(int players){
            var h=new CoopSessionState();h.startHost("H");var guests=new ArrayList<CoopSessionState>();
            for(int seat=1;seat<players;seat++){
                var g=new CoopSessionState();g.startGuest(""+"HABC".charAt(seat));
                h.hostAcceptGuest(new CoopPlayerInfo(g.localPlayerId(),g.localName()),3);
                String session=h.hostAcceptHandshakeForPeer(g.localPlayerId());var peer=h.peerRegistry().find(g.localPlayerId()).orElseThrow();
                h.recordHostSeedLockOfferForPeer(g.localPlayerId(),298,SEED,TERRAIN);assertTrue(h.confirmPeerSeedLock(g.localPlayerId()));
                g.guestAcceptLobby(h.provisionalLobbyId(),new CoopPlayerInfo(h.localPlayerId(),h.localName()));
                g.guestAcceptHandshake(session,peer.peerSessionId());g.recordSeedLock(298,SEED,TERRAIN);g.releaseLobby();guests.add(g);
            }
            h.releaseLobby();host=new End(h,new Net(CoopConnectionRole.HOST,h.localPlayerId(),players-1),now);ends.add(host);
            for(var g:guests){var end=new End(g,new Net(CoopConnectionRole.GUEST,g.localPlayerId(),1),now);
                ends.add(end);host.net.connectedPeerIds.add(end.id());end.net.connectedPeerIds.add(host.id());end.net.remoteSenderId=host.id();}
            host.net.remoteSenderId=guests.get(0).localPlayerId();
        }
        void discardTransportSetup(){for(var end:ends)end.net.cursor=end.net.wire.size();}
        void route(){for(var from:ends)for(var wire:from.net.take()){
            var m=wire.message();if(!colony(m)&&m.type()!=CoopMessages.Type.RELIABLE_ACK)continue;
            var targets=wire.to().isBlank()?(from==host?ends.subList(1,ends.size()):List.of(host)):
                    ends.stream().filter(e->e.id().equals(wire.to())).toList();
            for(var to:targets)to.net.inbound.add(m);
        }}
        @Override public void close(){for(var end:ends){end.world.use();end.pump.close();end.net.shutdown();}}
    }
    static final class World {
        final Map<String,Object> saved=new LinkedHashMap<>(),memoryData=new LinkedHashMap<>();
        final Map<String,Market> planets=new LinkedHashMap<>();final List<Object> listeners=new ArrayList<>();
        final List<String> cargoDebits=new ArrayList<>();final MutableValue credits=new MutableValue(100_000);
        final SectorAPI sector;final StarSystemAPI system;final Market target;int addMarketCalls;
        World(){
            system=api(StarSystemAPI.class,(m,a)->switch(m){case "getId","getName"->"Dagon";
                case "getPlanets"->planets.values().stream().map(p->p.planet).toList();
                case "getAllEntities"->new ArrayList<SectorEntityToken>(planets.values().stream().map(p->p.planet).toList());
                case "getLocation"->new org.lwjgl.util.vector.Vector2f();default->null;});
            target=new Market(system);planets.put(PLANET,target);
            var economy=api(EconomyAPI.class,(m,a)->switch(m){
                case "getMarket"->planets.values().stream().filter(p->p.inEconomy&&MARKET.equals(a[0])).map(p->p.market).findFirst().orElse(null);
                case "getMarketsCopy"->planets.values().stream().filter(p->p.inEconomy).map(p->p.market).toList();
                case "addMarket"->{addMarketCalls++;planets.values().stream().filter(p->p.market==a[0]).forEach(p->p.inEconomy=true);yield null;}default->null;});
            var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->new ArrayList<>();
                case "removeCommodity","removeCrew","removeSupplies","removeFuel"->{cargoDebits.add(m);yield null;}default->null;});
            var data=api(FleetDataAPI.class,(m,a)->switch(m){case "getMembersListCopy","getSnapshot"->new ArrayList<>();default->null;});
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"player";case "getCargo"->cargo;
                case "getFleetData"->data;case "getContainingLocation","getStarSystem"->system;
                case "getLocation"->new org.lwjgl.util.vector.Vector2f();default->null;});
            var mem=memory(memoryData);var lm=ApiProxies.listenerManager(listeners);
            sector=api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->saved;case "getSeedString"->SEED;
                case "getMemory","getMemoryWithoutUpdate"->mem;case "getPlayerFleet"->fleet;case "getEconomy"->economy;
                case "getListenerManager"->lm;case "getEntityById"->{var p=planets.get(a[0]);yield p==null?null:p.planet;}
                case "getStarSystems","getAllLocations"->List.of(system);case "getScripts","getTransientScripts","getAllFactions"->List.of();
                case "getCampaignUI"->api(CampaignUIAPI.class,(n,b)->null);default->null;});
        }
        void use(){Global.setSector(sector);}
    }
    static final class Market {
        final MarketAPI market;final PlanetAPI planet;final ConstructionQueue queue=new ConstructionQueue();
        final MemoryAPI memory=memory(new LinkedHashMap<>());final Set<String> conditions=new LinkedHashSet<>(),surveyed=new LinkedHashSet<>();
        boolean conditionOnly=true,owned,inEconomy,freePort,closed,incentives,stockpiles;int size=1,sizeWrites;
        String name=PLANET,faction="neutral";MarketAPI.SurveyLevel survey=MarketAPI.SurveyLevel.NONE;
        Market(StarSystemAPI system){
            final MarketAPI[] holder=new MarketAPI[1];
            planet=api(PlanetAPI.class,(m,a)->switch(m){case "getId"->PLANET;case "getName"->name;case "getMarket"->holder[0];
                case "getStarSystem","getContainingLocation"->system;case "setName"->{name=(String)a[0];yield null;}
                case "setFaction"->{faction=(String)a[0];yield null;}case "getMemory","getMemoryWithoutUpdate"->memory;default->null;});
            market=holder[0]=api(MarketAPI.class,(m,a)->switch(m){case "getId"->MARKET;case "getName"->name;
                case "setName"->{name=(String)a[0];yield null;}case "getFactionId"->faction;case "setFactionId"->{faction=(String)a[0];yield null;}
                case "getSize"->conditionOnly?1:size;case "setSize"->{sizeWrites++;if(!conditionOnly)size=(int)a[0];yield null;}
                case "isPlanetConditionMarketOnly"->conditionOnly;case "setPlanetConditionMarketOnly"->{conditionOnly=(boolean)a[0];yield null;}
                case "isPlayerOwned"->owned;case "setPlayerOwned"->{owned=(boolean)a[0];yield null;}case "isInEconomy"->inEconomy;
                case "isFreePort"->freePort;case "setFreePort"->{freePort=(boolean)a[0];yield null;}
                case "isImmigrationClosed"->closed;case "setImmigrationClosed"->{closed=(boolean)a[0];yield null;}
                case "isImmigrationIncentivesOn"->incentives;case "setImmigrationIncentivesOn"->{incentives=(boolean)a[0];yield null;}
                case "isUseStockpilesForShortages"->stockpiles;case "setUseStockpilesForShortages"->{stockpiles=(boolean)a[0];yield null;}
                case "getPrimaryEntity","getPlanetEntity"->planet;case "getConnectedEntities"->new LinkedHashSet<>(List.of(planet));
                case "getStarSystem","getContainingLocation"->system;case "getMemory","getMemoryWithoutUpdate"->memory;
                case "getConstructionQueue"->queue;case "getIndustries","getSubmarketsCopy","getPeopleCopy"->new ArrayList<>();
                case "getConditions"->conditions.stream().map(id->api(MarketConditionAPI.class,(n,b)->switch(n){case "getId"->id;
                    case "isSurveyed"->surveyed.contains(id);case "setSurveyed"->{if((boolean)b[0])surveyed.add(id);else surveyed.remove(id);yield null;}default->null;})).toList();
                case "hasCondition"->conditions.contains(a[0]);case "addCondition"->{conditions.add((String)a[0]);yield a[0];}
                case "removeCondition"->{conditions.remove(a[0]);yield null;}case "getSurveyLevel"->survey;
                case "setSurveyLevel"->{survey=(MarketAPI.SurveyLevel)a[0];yield null;}
                case "getCommDirectory"->api(CommDirectoryAPI.class,(n,b)->null);default->null;});
        }
        void nativeFounded(String label){name=label;faction="player";conditionOnly=false;owned=true;inEconomy=true;size=3;
            survey=MarketAPI.SurveyLevel.FULL;conditions.add("population_3");surveyed.add("population_3");}
    }
    static MemoryAPI memory(Map<String,Object> values){return api(MemoryAPI.class,(m,a)->switch(m){
        case "set"->{values.put((String)a[0],a[1]);yield null;}case "unset"->{values.remove(a[0]);yield null;}
        case "get"->values.get(a[0]);case "getString"->values.get(a[0]) instanceof String s?s:null;
        case "getBoolean"->Boolean.TRUE.equals(values.get(a[0]));case "contains"->values.containsKey(a[0]);default->null;});}
    static <T>T api(Class<T> type,BiFunction<String,Object[],Object> body){return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
        Object[] args=a==null?new Object[0]:a;return switch(m.getName()){
            case "equals"->p==args[0];case "hashCode"->System.identityHashCode(p);case "toString"->type.getSimpleName();
            default->{Object value=body.apply(m.getName(),args);yield value==null?ProxyDefaults.defaultValue(m.getReturnType()):value;}};}));}
}
