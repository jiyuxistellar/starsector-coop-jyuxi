package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MarketConditionSpecAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.ConstructionQueue;
import com.fs.starfarer.api.impl.campaign.population.PopulationComposition;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.net.*;
import coop.session.*;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

/** Finite campaign API boundary only. No native economy, socket or graphical scene is fabricated. */
final class ColonyRecoveryFixtures298 {
    private ColonyRecoveryFixtures298(){}
    @SuppressWarnings("unchecked")
    static <T>T api(Class<T> type,BiFunction<String,Object[],Object> body){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            Object[] args=a==null?new Object[0]:a;
            return switch(m.getName()){
                case "equals"->p==args[0];case "hashCode"->System.identityHashCode(p);
                case "toString"->type.getSimpleName()+"@"+System.identityHashCode(p);
                default->{Object value=body.apply(m.getName(),args);yield value==null?defaultValue(m.getReturnType()):value;}
            };
        });
    }
    record Wire(String to,CoopMessages.Message message){}
    static final class Transport extends RecordingNetService {
        final String local;final List<Wire> wire=new ArrayList<>();int cursor;
        Transport(CoopConnectionRole role,String local,int capacity){super(role,capacity);this.local=local;}
        CoopMessages.Message stamp(CoopMessages.Message m){return m.withSenderId(local);}
        @Override public void send(CoopMessages.Message m){wire.add(new Wire("",stamp(m)));}
        @Override public void sendTo(String to,CoopMessages.Message m){wire.add(new Wire(to==null?"":to,stamp(m)));}
        @Override public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){
            if(!isPeerConnected(to))return false;wire.add(new Wire(to,stamp(m)));return true;
        }
        List<Wire> take(){var out=new ArrayList<>(wire.subList(cursor,wire.size()));cursor=wire.size();return out;}
    }
    static final class Market {
        final String id,planetId;final MarketAPI api;final PlanetAPI planet;
        final ConstructionQueue queue=new ConstructionQueue();
        final PopulationComposition population=new PopulationComposition();
        final Map<String,Object> memoryData=new LinkedHashMap<>();final MemoryAPI memory=ApiProxies.memory(memoryData);
        final Map<String,Industry> industries=new LinkedHashMap<>();
        final Map<String,IndustryData> industryData=new LinkedHashMap<>();
        final Set<String> conditions=new LinkedHashSet<>(),surveyed=new LinkedHashSet<>();
        boolean conditionOnly=true,owned,inEconomy,freePort,immigrationClosed,immigrationIncentives,useStockpiles,discoverable;int size=1,industryAdds,failSizeWrites;
        String name,faction="neutral";StarSystemAPI location;MarketAPI.SurveyLevel survey=MarketAPI.SurveyLevel.NONE;
        Market(String planetId,String id){
            this.id=id;this.planetId=planetId;name=planetId;
            final MarketAPI[] market=new MarketAPI[1];
            planet=api(PlanetAPI.class,(m,a)->switch(m){
                case "getId"->planetId;case "getName"->name;case "getMarket"->market[0];
                case "getStarSystem","getContainingLocation"->location;
                case "isDiscoverable"->discoverable;
                case "getMemoryWithoutUpdate","getMemory"->memory;
                case "setName"->{name=(String)a[0];yield null;}
                case "setFaction"->{faction=(String)a[0];yield null;}
                default->null;
            });
            api=market[0]=api(MarketAPI.class,(m,a)->switch(m){
                case "getId"->id;case "getName"->name;case "setName"->{name=(String)a[0];yield null;}
                case "getFactionId"->faction;case "setFactionId"->{faction=(String)a[0];yield null;}
                case "getSize"->conditionOnly?1:size;
                case "setSize"->{if(failSizeWrites>0){failSizeWrites--;throw new IllegalStateException("temporary native size apply failure");}if(!conditionOnly)size=(int)a[0];yield null;}
                case "isPlanetConditionMarketOnly"->conditionOnly;case "setPlanetConditionMarketOnly"->{conditionOnly=(boolean)a[0];yield null;}
                case "isPlayerOwned"->owned;case "setPlayerOwned"->{owned=(boolean)a[0];yield null;}
                case "isInEconomy"->inEconomy;case "isFreePort"->freePort;case "setFreePort"->{freePort=(boolean)a[0];yield null;}
                case "isImmigrationClosed"->immigrationClosed;case "setImmigrationClosed"->{immigrationClosed=(boolean)a[0];yield null;}
                case "isImmigrationIncentivesOn"->immigrationIncentives;case "setImmigrationIncentivesOn"->{immigrationIncentives=(boolean)a[0];yield null;}
                case "isUseStockpilesForShortages"->useStockpiles;case "setUseStockpilesForShortages"->{useStockpiles=(boolean)a[0];yield null;}
                case "getSurveyLevel"->survey;case "setSurveyLevel"->{survey=(MarketAPI.SurveyLevel)a[0];yield null;}
                case "getPrimaryEntity","getPlanetEntity"->planet;case "getConnectedEntities"->new LinkedHashSet<>(List.of(planet));
                case "getStarSystem","getContainingLocation"->location;
                case "getMemoryWithoutUpdate","getMemory"->memory;
                case "getConstructionQueue"->queue;case "getIndustries"->new ArrayList<>(industries.values());
                case "getIndustry"->industries.get(a[0]);case "hasIndustry"->industries.containsKey(a[0]);
                case "addIndustry"->{addIndustry((String)a[0]);yield null;}
                case "removeIndustry"->{industries.remove(a[0]);industryData.remove(a[0]);yield null;}
                case "getPopulation"->population;
                case "getConditions"->conditions.stream().map(this::condition).toList();
                case "hasCondition"->conditions.contains(a[0]);case "addCondition"->{conditions.add((String)a[0]);yield a[0];}
                case "removeCondition","removeSpecificCondition"->{conditions.remove(a[0]);surveyed.remove(a[0]);yield null;}
                case "getSubmarketsCopy","getPeopleCopy"->new ArrayList<>();
                case "getCommDirectory"->api(CommDirectoryAPI.class,(n,b)->null);
                default->null;
            });
        }
        private MarketConditionAPI condition(String id) {
            var spec=api(MarketConditionSpecAPI.class,(method,args)->switch(method){
                case "getId"->id;
                case "isDecivRemove"->id.startsWith("population_");
                default->null;
            });
            return api(MarketConditionAPI.class,(method,args)->switch(method){
                case "getId","getIdForPluginModifications"->id;
                case "getSpec"->spec;
                case "isSurveyed"->surveyed.contains(id);
                case "setSurveyed"->{if((boolean)args[0])surveyed.add(id);else surveyed.remove(id);yield null;}
                default->null;
            });
        }
        void nativeFounded(String label){name=label;faction="player";conditionOnly=false;owned=true;inEconomy=true;size=3;survey=MarketAPI.SurveyLevel.FULL;conditions.add("population_3");surveyed.add("population_3");}
        IndustryData addIndustry(String id){
            if(industryData.containsKey(id))return industryData.get(id);
            industryAdds++;var value=new IndustryData(id);industryData.put(id,value);industries.put(id,value.api);return value;
        }
    }
    static final class IndustryData {
        final String id;final Industry api;boolean building,upgrading,improved;String core,upgradeTarget;SpecialItemData special;int starts,finishes;
        float disruptedDays;
        IndustryData(String id){
            this.id=id;var spec=api(IndustrySpecAPI.class,(m,a)->switch(m){case "getId"->id;case "getUpgrade"->upgradeTarget;default->null;});
            api=api(Industry.class,(m,a)->switch(m){
                case "getId"->id;case "getSpec"->spec;case "isBuilding"->building;case "isUpgrading"->upgrading;
                case "canUpgrade"->upgradeTarget!=null;
                case "startBuilding"->{starts++;building=true;upgrading=false;yield null;}
                case "startUpgrading"->{starts++;upgrading=true;building=false;yield null;}
                case "cancelUpgrade"->{upgrading=false;yield null;}
                case "getDisruptedDays"->disruptedDays;
                case "setDisrupted"->{disruptedDays=(float)a[0];yield null;}
                case "finishBuildingOrUpgrading"->{finishes++;building=false;upgrading=false;yield null;}
                case "getAICoreId"->core;case "setAICoreId"->{core=(String)a[0];yield null;}
                case "isImproved"->improved;case "setImproved"->{improved=(boolean)a[0];yield null;}
                case "getSpecialItem"->special;case "setSpecialItem"->{special=(SpecialItemData)a[0];yield null;}
                default->null;
            });
        }
    }
    static final class World {
        final Map<String,Object> saved;final Map<String,Market> planets=new LinkedHashMap<>();
        final List<Object> listeners=new ArrayList<>();final Map<String,Object> memoryData=new LinkedHashMap<>();
        final MemoryAPI memory=ApiProxies.memory(memoryData);final MutableValue credits=new MutableValue(100_000);
        final List<String> debitCalls=new ArrayList<>(),text=new ArrayList<>();
        final List<Menu> menus=new ArrayList<>();final SectorAPI sector;final StarSystemAPI system;
        final Map<String,Float> stock=new LinkedHashMap<>(Map.of("supplies",100f,"crew",2000f));
        final Map<String,Market> indexedMarkets=new LinkedHashMap<>();
        InteractionDialogAPI current;
        World(){this(new LinkedHashMap<>());}
        World(Map<String,Object> saved){
            this.saved=saved;
            system=api(StarSystemAPI.class,(m,a)->switch(m){case "getId"->"Dagon";case "getName"->"Dagon";case "getPlanets"->planets.values().stream().map(x->x.planet).toList();case "getAllEntities"->new ArrayList<SectorEntityToken>(planets.values().stream().map(x->x.planet).toList());case "getTerrainCopy"->List.of();default->null;});
            var cargo=api(CargoAPI.class,(m,a)->switch(m){
                case "getCredits"->credits;case "getStacksCopy"->new ArrayList<>();
                case "removeCommodity"->{debitCalls.add(a[0]+":"+a[1]);stock.merge((String)a[0],-((Number)a[1]).floatValue(),Float::sum);yield null;}
                case "removeCrew","removeSupplies","removeFuel"->{debitCalls.add(m+":"+a[0]);yield null;}
                default->null;
            });
            var fleetData=api(FleetDataAPI.class,(m,a)->m.equals("getSnapshot")?new ArrayList<>():m.equals("getMembersListCopy")?List.of():null);
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"player";case "getCargo"->cargo;case "getFleetData"->fleetData;case "getContainingLocation"->system;default->null;});
            var economy=api(EconomyAPI.class,(m,a)->switch(m){
                case "getMarket"->indexedMarkets.containsKey(a[0])?indexedMarkets.get(a[0]).api
                        :planets.values().stream().filter(x->x.inEconomy&&x.id.equals(a[0])).map(x->x.api).findFirst().orElse(null);
                case "getMarketsCopy"->planets.values().stream().filter(x->x.inEconomy).map(x->x.api).toList();
                case "addMarket"->{planets.values().stream().filter(x->x.api==a[0]).forEach(x->x.inEconomy=true);yield null;}
                case "removeMarket"->{planets.values().stream().filter(x->x.api==a[0]).forEach(x->x.inEconomy=false);yield null;}
                default->null;
            });
            var ui=api(CampaignUIAPI.class,(m,a)->switch(m){
                case "getCurrentInteractionDialog"->current;case "isShowingDialog"->current!=null;
                case "showInteractionDialog"->{if(!(a[0] instanceof InteractionDialogPlugin plugin))yield false;var menu=new Menu(this,plugin);menus.add(menu);current=menu.dialog;plugin.init(current);yield true;}
                default->null;
            });
            ListenerManagerAPI lm=api(ListenerManagerAPI.class,(m,a)->switch(m){
                case "addListener"->{listeners.add(a[0]);yield null;}
                case "removeListener"->{listeners.remove(a[0]);yield null;}
                case "hasListener"->listeners.contains(a[0]);
                case "getListeners"->listeners.stream().filter(((Class<?>)a[0])::isInstance).toList();
                default->null;
            });
            var intel=api(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class,(m,a)->m.equals("getIntel")?List.of():null);
            var clock=api(CampaignClockAPI.class,(m,a)->m.equals("getTimestamp")?10_000L:null);
            sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPersistentData"->saved;case "getMemoryWithoutUpdate","getMemory"->memory;
                case "getSeedString"->"MN-298-colony-world";case "getPlayerFleet"->fleet;
                case "getCampaignUI"->ui;case "getEconomy"->economy;case "getListenerManager"->lm;
                case "getIntelManager"->intel;case "getClock"->clock;
                case "getEntityById"->{var planet=planets.get(a[0]);yield planet==null?null:planet.planet;}
                case "getStarSystems"->List.of(system);case "getAllLocations"->List.of(system);
                default->null;
            });
        }
        Market add(String planetId){var m=new Market(planetId,"market_"+planetId);m.location=system;planets.put(planetId,m);return m;}
        void use(){Global.setSector(sector);}
    }
    static final class Menu {
        final World world;final InteractionDialogPlugin plugin;InteractionDialogAPI dialog;
        final LinkedHashMap<Object,String> options=new LinkedHashMap<>();Object escape;
        Menu(World world,InteractionDialogPlugin plugin){
            this.world=world;this.plugin=plugin;
            var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.put(a[1],(String)a[0]);yield null;}case "hasOption"->options.containsKey(a[0]);case "getSavedOptionList"->new ArrayList<>(options.keySet());default->null;});
            var text=api(TextPanelAPI.class,(m,a)->{if(m.equals("addPara")&&a.length>0)world.text.add((String)a[0]);return null;});
            dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin;case "getOptionPanel"->panel;case "getTextPanel"->text;case "setOptionOnEscape"->{escape=a[1];yield null;}case "dismiss"->{if(world.current==dialog)world.current=null;yield null;}default->null;});
        }
        void click(Predicate<String> label){world.use();var entry=options.entrySet().stream().filter(e->label.test(e.getValue())).findFirst().orElseThrow();plugin.optionSelected(entry.getValue(),entry.getKey());}
        void escape(){world.use();assertNotNull(escape);plugin.optionSelected("Escape",escape);}
    }
    static final class End {
        final CoopSessionState session;final Transport net;final World world;final CoopCampaignReplicator replicator;
        End(CoopSessionState session,Transport net,World world,AtomicLong clock){this.session=session;this.net=net;this.world=world;replicator=new CoopCampaignReplicator(net,session,clock::get);}
        String id(){return session.localPlayerId();}void use(){world.use();}
        void register(){use();replicator.registerOn(world.sector);}void tick(){use();replicator.tickColonyLifecycle();}
    }
    static final class Room implements AutoCloseable {
        final SectorAPI previous=Global.getSector();final AtomicLong now=new AtomicLong(10_000);final List<End> ends=new ArrayList<>();final End host;
        Room(int count){
            assertTrue(count>=2&&count<=4);var h=new CoopSessionState();h.startHost("H");
            host=new End(h,new Transport(CoopConnectionRole.HOST,h.localPlayerId(),count-1),new World(),now);ends.add(host);
            for(int seat=1;seat<count;seat++){
                var g=new CoopSessionState();g.startGuest(""+"HABC".charAt(seat));h.hostAcceptGuest(new CoopPlayerInfo(g.localPlayerId(),g.localName()),3);
                String sid=h.hostAcceptHandshakeForPeer(g.localPlayerId());var peer=h.peerRegistry().find(g.localPlayerId()).orElseThrow();h.peerRegistry().recordSeedLock(g.localPlayerId(),298,"MN-298-colony-world","terrain298");
                g.guestAcceptLobby(h.provisionalLobbyId(),new CoopPlayerInfo(h.localPlayerId(),h.localName()));g.guestAcceptHandshake(sid,peer.peerSessionId());g.recordSeedLock(298,"MN-298-colony-world","terrain298");
                var e=new End(g,new Transport(CoopConnectionRole.GUEST,g.localPlayerId(),1),new World(),now);ends.add(e);host.net.connectedPeerIds.add(e.id());e.net.connectedPeerIds.add(host.id());
            }
            h.recordSeedLock(298,"MN-298-colony-world","terrain298");
        }
        int route(){
            int n=0;for(var from:ends)for(var wire:from.net.take()){
                var targets=wire.to().isBlank()?(from==host?ends.subList(1,ends.size()):List.of(host)):ends.stream().filter(e->e.id().equals(wire.to())).toList();
                for(var to:targets){if(!to.net.connected)continue;to.use();to.replicator.handle(wire.message());n++;}
            }return n;
        }
        void settle(){for(int step=0;step<12;step++)if(route()==0)return;fail("finite message exchange did not quiesce");}
        @Override public void close(){for(var end:ends){end.use();end.replicator.dispose(end.world.sector);}Global.setSector(previous);}
    }
}
