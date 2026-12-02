package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopNexMarketCompat;
import coop.net.*;
import coop.seed.CoopWorldIdentityRegistry;
import coop.session.CoopPlayerInfo;
import coop.testing.ProxyDefaults;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import java.lang.reflect.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiFunction;
import coop.time.CoopNativeFixtureCompiler297;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Same existing private/API entry points on 108 and 109 JARs, in isolated JVMs.
 * All markers retain ordered native calls and outgoing messages; no new production helper is used.
 */
class CoopMarketApplyEquivalence309Test {
    @TempDir static Path temporary;
    static Class<?> prismClass;
    static final String SPECIAL = CoopMarketSync.specialItemId("alpha_core", null);
    static final String MODSPEC = CoopMarketSync.specialItemId("modspec", "converted_hangar");

    @BeforeAll static void prismFixture() throws Exception {
        Path file=temporary.resolve("exerelin/campaign/submarkets/PrismMarket.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file,"""
            package exerelin.campaign.submarkets;
            public class PrismMarket extends com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin {
                public java.util.List<String> trace=new java.util.ArrayList<>();
                public String label="prism";
                private final java.util.Set<String> history=new java.util.TreeSet<>();
                public java.util.List<String> getAlreadyBoughtShips(){return new java.util.ArrayList<>(history);}
                public void setAlreadyBoughtShips(java.util.Collection<String> ids){history.clear();history.addAll(ids);}
                public void addAlreadyBoughtShip(String id){trace.add(label+".purchase("+id+")");history.add(id);}
                public void updateCargoPrePlayerInteraction(){trace.add(label+".stock");}
            }
            """);
        Path api=Path.of(BaseSubmarketPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        CoopNativeFixtureCompiler297.compile(temporary, api.toString(), file);
        var loader=new URLClassLoader(new URL[]{temporary.toUri().toURL()},CoopMarketApplyEquivalence309Test.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException {
                if(name.equals("exerelin.campaign.submarkets.PrismMarket")) {
                    Class<?> value=findLoadedClass(name);if(value==null)value=findClass(name);
                    if(resolve)resolveClass(value);return value;
                }
                return super.loadClass(name,resolve);
            }
        };
        prismClass=loader.loadClass("exerelin.campaign.submarkets.PrismMarket");
    }

    @AfterEach void cleanup() {
        Global.setSector(null);Global.setFactory(null);Global.setSettings(null);CoopWorldIdentityRegistry.invalidate();
    }

    @TestFactory List<DynamicTest> signedTransactionsKeepEveryNativeKindAndDirection() {
        var tests=new ArrayList<DynamicTest>();
        for(String sub:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_STORAGE))
            for(var kind:CoopMarketSync.ItemKind.values())for(int qty:new int[]{-2,0,2}) {
                String name="delta/"+sub+"/"+kind+"/"+qty;
                tests.add(DynamicTest.dynamicTest(name,()->{
                    var rig=new Rig(sub);String id=kind==CoopMarketSync.ItemKind.SPECIAL?SPECIAL:"existing";
                    boolean result=rig.delta(kind,id,qty,rig.detail("new",.4f));
                    assertTrue(result);assertFalse(rig.replicator.replayGuard().isReplaying());
                    emit(name,rig.result(result));
                }));
            }
        return tests;
    }

    @TestFactory List<DynamicTest> boundaryTransactionsRetainZeroOverflowAndFailurePolicies() {
        var tests=new ArrayList<DynamicTest>();
        for(String scenario:List.of("min-commodity","max-weapon","min-special","modspec","missing-cargo","missing-market","delta-throws","malformed-ship"))
            tests.add(DynamicTest.dynamicTest(scenario,()->{
                var rig=new Rig(Submarkets.SUBMARKET_STORAGE);
                var kind=CoopMarketSync.ItemKind.COMMODITY;String id="existing";int qty=-2;String detail=rig.detail("new",.4f);
                switch(scenario) {
                    case "min-commodity" -> qty=Integer.MIN_VALUE;
                    case "max-weapon" -> {kind=CoopMarketSync.ItemKind.WEAPON;qty=Integer.MAX_VALUE;}
                    case "min-special" -> {kind=CoopMarketSync.ItemKind.SPECIAL;id=SPECIAL;qty=Integer.MIN_VALUE;}
                    case "modspec" -> {kind=CoopMarketSync.ItemKind.SPECIAL;id=MODSPEC;}
                    case "missing-cargo" -> rig.noCargo=true;
                    case "missing-market" -> rig.noMarket=true;
                    case "delta-throws" -> rig.fail="cargo.addCommodity";
                    case "malformed-ship" -> {kind=CoopMarketSync.ItemKind.SHIP;detail="malformed";}
                    default -> fail(scenario);
                }
                boolean result=rig.delta(kind,id,qty,detail);
                assertEquals(!Set.of("missing-cargo","missing-market","delta-throws").contains(scenario),result);
                assertFalse(rig.replicator.replayGuard().isReplaying());emit("delta-edge/"+scenario,rig.result(result));
            }));
        return tests;
    }

    @TestFactory List<DynamicTest> fullSnapshotsKeepStoreAndLockerOrderAndFailures() {
        var tests=new ArrayList<DynamicTest>();
        for(String sub:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_STORAGE))
            for(String scenario:List.of("mixed","sum-overflow","lazy-cargo","missing-market","missing-submarket","stack-size-fails","stack-copy-fails","item-fails","commodity-fails","malformed-ship","kept-hull","rebuild-fails")) {
                String name="snapshot/"+sub+"/"+scenario;
                tests.add(DynamicTest.dynamicTest(name,()->{
                    var rig=new Rig(sub);var items=new ArrayList<>(rig.items());
                    switch(scenario) {
                        case "sum-overflow" -> {items.clear();items.add(row(CoopMarketSync.ItemKind.COMMODITY,"existing",Integer.MAX_VALUE,""));items.add(row(CoopMarketSync.ItemKind.COMMODITY,"existing",1,""));}
                        case "lazy-cargo" -> rig.lazyCargo=true;
                        case "missing-market" -> rig.noMarket=true;
                        case "missing-submarket" -> rig.noSubmarket=true;
                        case "stack-size-fails" -> rig.fail="stack/COMMODITY/existing.getSize";
                        case "stack-copy-fails" -> rig.fail="cargo.getStacksCopy";
                        case "item-fails" -> rig.fail="cargo.addWeapons";
                        case "commodity-fails" -> rig.fail="cargo.getCommodityQuantity";
                        case "malformed-ship" -> {items.removeIf(item->item.kind()==CoopMarketSync.ItemKind.SHIP);items.add(row(CoopMarketSync.ItemKind.SHIP,"new",1,"malformed"));}
                        case "kept-hull" -> {items.removeIf(item->item.kind()==CoopMarketSync.ItemKind.SHIP);items.add(row(CoopMarketSync.ItemKind.SHIP,"existing",1,rig.detail("existing",.7f)));}
                        case "rebuild-fails" -> rig.fail="factory.createFleetMember";
                        default -> { }
                    }
                    rig.trace.clear();boolean result=rig.snapshot(items);
                    boolean expected=!Set.of("missing-market","missing-submarket","stack-size-fails","stack-copy-fails").contains(scenario);
                    assertEquals(expected,result);assertFalse(rig.replicator.replayGuard().isReplaying());
                    emit(name,rig.result(result));
                }));
            }
        return tests;
    }

    @TestFactory List<DynamicTest> prismChecksStayBeforeMutationAndHistoryUsesTheFreshMarket() {
        var tests=new ArrayList<DynamicTest>();
        for(String scenario:List.of("wing","wing-too-many","ship","ship-quantity","ship-missing","ship-null-base","people-mismatch","people-valid","deposit-mismatch","zero-mismatch","replace-market"))
            tests.add(DynamicTest.dynamicTest(scenario,()->{
                var rig=new Rig(CoopNexMarketCompat.PRISM_ID);var kind=CoopMarketSync.ItemKind.FIGHTER;
                String id="existing";int qty=1;
                switch(scenario) {
                    case "wing-too-many" -> qty=30;
                    case "ship" -> kind=CoopMarketSync.ItemKind.SHIP;
                    case "ship-quantity" -> {kind=CoopMarketSync.ItemKind.SHIP;qty=2;}
                    case "ship-missing" -> {kind=CoopMarketSync.ItemKind.SHIP;id="absent";}
                    case "ship-null-base" -> {kind=CoopMarketSync.ItemKind.SHIP;rig.hulls.get(0).baseHull=null;rig.hulls.add(rig.new Hull("existing",.9f));}
                    case "people-mismatch" -> {kind=CoopMarketSync.ItemKind.ADMIN;rig.prismMismatch=true;}
                    case "people-valid" -> kind=CoopMarketSync.ItemKind.OFFICER;
                    case "deposit-mismatch" -> {rig.prismMismatch=true;qty=-1;}
                    case "zero-mismatch" -> {rig.prismMismatch=true;qty=0;}
                    case "replace-market" -> rig.replaceMarketAfterMutation=true;
                    default -> { }
                }
                boolean result=rig.delta(kind,id,qty,rig.detail("new",.4f));
                assertEquals(!Set.of("wing-too-many","ship-quantity","ship-missing","ship-null-base","people-mismatch").contains(scenario),result);
                assertFalse(rig.replicator.replayGuard().isReplaying());emit("prism/"+scenario,rig.result(result));
            }));
        return tests;
    }

    @TestFactory List<DynamicTest> canonicalTransactionsKeepRegisteredPeerRoutingAndDedup() {
        var tests=new ArrayList<DynamicTest>();
        for(int players:List.of(3,4))tests.add(DynamicTest.dynamicTest(players+" registered players",()->{
            var rig=new Rig(Submarkets.SUBMARKET_OPEN,players-1);
            for(int i=2;i<players;i++) {
                String id="peer-"+i;rig.session.hostAcceptGuest(new CoopPlayerInfo(id,id),players-1);
                rig.session.hostAcceptHandshakeForPeer(id);rig.session.peerRegistry().recordSeedLock(id,TestSessions.SEED,"seed-a","fingerprint-a");rig.net.connectedPeerIds.add(id);
            }
            rig.net.connectedPeerIds.add("guest-player");assertEquals(players,1+rig.session.peerRegistry().size());
            var message=CoopMessages.marketTxn("session-a",77,100, "market",Submarkets.SUBMARKET_OPEN,
                    "COMMODITY","existing",2,7,"guest-player","").withSenderId("guest-player");
            rig.trace.clear();rig.replicator.handle(message);rig.replicator.handle(message);
            assertEquals(8,rig.commodities.get("existing"));assertEquals(players-2,rig.net.sent.size());
            assertFalse(rig.replicator.replayGuard().isReplaying());emit("routing/players-"+players,rig.result(true));
        }));
        return tests;
    }

    static CoopMarketSync.StockItem row(CoopMarketSync.ItemKind kind,String id,int quantity,String detail) {
        return new CoopMarketSync.StockItem(kind,id,quantity,0,detail);
    }
    static void emit(String name,String data) {
        System.out.println("COOP_EQUIVALENCE market/"+name+" "+Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)));
    }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,String label,List<String> trace,BiFunction<String,Object[],Object> behavior) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,arguments)->{
            Object[] args=arguments==null?new Object[0]:arguments;
            if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
            if(method.getName().equals("equals"))return proxy==args[0];
            if(method.getName().equals("toString"))return label;
            trace.add(label+"."+method.getName()+"("+arguments(args)+")");
            Object result=behavior.apply(method.getName(),args);
            return result==null?ProxyDefaults.defaultValue(method.getReturnType()):result;
        });
    }
    static String arguments(Object[] args) {
        var values=new ArrayList<String>();
        for(Object value:args)values.add(value instanceof SpecialItemData data?"special:"+data.getId()+":"+data.getData():String.valueOf(value));
        return String.join(",",values);
    }

    static final class Net extends RecordingNetService {
        final List<String> trace;
        Net(int guests,List<String> trace){super(CoopConnectionRole.HOST,guests);this.trace=trace;}
        @Override public boolean sendToPeerIfConnected(String id,CoopMessages.Message message){trace.add("sendTo/"+id+"/"+wire(message));return super.sendToPeerIfConnected(id,message);}
    }
    static String wire(CoopMessages.Message message){return message.type()+"/"+message.sessionId()+"/"+message.senderId()+"/"+message.seq()+"/"+message.sentAtMillis()+"/"+message.payloadJson();}

    static final class Rig {
        final List<String> trace=new ArrayList<>();
        final LinkedHashMap<String,Integer> commodities=new LinkedHashMap<>(),weapons=new LinkedHashMap<>(),fighters=new LinkedHashMap<>(),specials=new LinkedHashMap<>();
        final MutableValue playerCredits=new MutableValue(123456);
        final LinkedHashMap<String,Integer> playerCargo=new LinkedHashMap<>(Map.of("supplies",7));
        final List<Hull> hulls=new ArrayList<>();final Map<String,Object> saved=new LinkedHashMap<>();
        final coop.session.CoopSessionState session=TestSessions.activeHostSession();
        final Net net;final CoopCampaignReplicator replicator;final String submarket;
        final CargoAPI cargo;final FleetDataAPI roster;final MarketAPI firstMarket,secondMarket;final SectorAPI sector;
        final BaseSubmarketPlugin prism,secondPrism;final SubmarketPlugin ordinary;
        String fail="";boolean noCargo,noMarket,noSubmarket,lazyCargo,prismMismatch,replaceMarketAfterMutation,secondActive;int made;
        Rig(String submarket)throws Exception{this(submarket,1);}
        Rig(String submarket,int guests)throws Exception {
            this.submarket=submarket;net=new Net(guests,trace);replicator=new CoopCampaignReplicator(net,session,()->100L);
            commodities.put("existing",10);commodities.put("obsolete",3);weapons.put("existing",4);fighters.put("existing",5);specials.put(SPECIAL,2);specials.put(MODSPEC,1);
            roster=api(FleetDataAPI.class,"roster",trace,(name,args)->{fault("roster."+name);return switch(name){
                case "getMembersListCopy"->hulls.stream().map(h->h.member).toList();
                case "removeFleetMember"->{hulls.removeIf(h->h.member==args[0]);yield null;}
                case "addFleetMember"->{Hull value=allCreated.get(args[0]);if(value==null)throw new AssertionError("unknown fixture hull");hulls.add(value);yield null;}
                default->null;
            };});
            cargo=api(CargoAPI.class,"cargo",trace,(name,args)->{fault("cargo."+name);return switch(name){
                case "getMothballedShips"->roster;case "getStacksCopy"->stacks();
                case "getCommodityQuantity"->commodities.getOrDefault((String)args[0],0).floatValue();
                case "getNumFighters"->fighters.getOrDefault((String)args[0],0);
                case "addCommodity"->{change(commodities,args,1);yield null;}case "removeCommodity"->{change(commodities,args,-1);yield null;}
                case "addWeapons"->{change(weapons,args,1);yield null;}case "removeWeapons"->{change(weapons,args,-1);yield null;}
                case "addFighters"->{change(fighters,args,1);yield null;}case "removeFighters"->{change(fighters,args,-1);if(replaceMarketAfterMutation)secondActive=true;yield null;}
                case "addSpecial"->{specials.merge(key((SpecialItemData)args[0]),((Number)args[1]).intValue(),Integer::sum);yield null;}
                case "removeItems"->{specials.merge(key((SpecialItemData)args[1]),-((Number)args[2]).intValue(),Integer::sum);yield null;}
                default->null;
            };});
            prism=(BaseSubmarketPlugin)prismClass.getConstructor().newInstance();secondPrism=(BaseSubmarketPlugin)prismClass.getConstructor().newInstance();
            for(var pair:List.of(Map.entry(prism,"prism-first"),Map.entry(secondPrism,"prism-second"))) {
                prismClass.getField("trace").set(pair.getKey(),trace);prismClass.getField("label").set(pair.getKey(),pair.getValue());
                pair.getKey().setCargo(cargo);
            }
            ordinary=api(SubmarketPlugin.class,"ordinary",trace,(name,args)->{if(name.equals("updateCargoPrePlayerInteraction"))lazyCargo=false;return null;});
            firstMarket=market("market-first",false);secondMarket=market("market-second",true);
            var economy=api(EconomyAPI.class,"economy",trace,(name,args)->name.equals("getMarket")&&!noMarket?(secondActive?secondMarket:firstMarket):null);
            var personal=api(CargoAPI.class,"player-cargo",trace,(name,args)->switch(name){
                case "getCredits"->playerCredits;case "getCommodityQuantity"->playerCargo.getOrDefault((String)args[0],0).floatValue();
                case "addCommodity"->{change(playerCargo,args,1);yield null;}case "removeCommodity"->{change(playerCargo,args,-1);yield null;}
                default->null;
            });
            var player=api(CampaignFleetAPI.class,"player-fleet",trace,(name,args)->name.equals("getCargo")?personal:null);
            sector=api(SectorAPI.class,"sector",trace,(name,args)->switch(name){case "getEconomy"->economy;case "getPersistentData"->saved;case "getPlayerFleet"->player;default->null;});
            Global.setSector(sector);CoopWorldIdentityRegistry.invalidate();
            Global.setSettings(api(SettingsAPI.class,"settings",trace,(name,args)->name.equals("doesVariantExist")?true:null));
            Global.setFactory(api(FactoryAPI.class,"factory",trace,(name,args)->{fault("factory."+name);return name.equals("createFleetMember")?new Hull("rebuilt-"+(++made),1f).member:null;}));
            hulls.add(new Hull("existing",.7f));trace.clear();
        }
        final Map<FleetMemberAPI,Hull> allCreated=new IdentityHashMap<>();
        MarketAPI market(String label,boolean second) {
            var sub=api(SubmarketAPI.class,label+"/sub",trace,(name,args)->switch(name){
                case "getCargo"->noCargo?null:cargo;case "getCargoNullOk"->noCargo||lazyCargo?null:cargo;
                case "getSpecId"->submarket;case "getPlugin"->submarket.equals(CoopNexMarketCompat.PRISM_ID)&&!prismMismatch?(second?secondPrism:prism):ordinary;
                default->null;
            });
            return api(MarketAPI.class,label,trace,(name,args)->switch(name){
                case "getId"->"market";case "hasSubmarket"->!noSubmarket&&submarket.equals(args[0]);case "getSubmarket"->sub;
                case "getSubmarketsCopy"->List.of(sub);default->null;
            });
        }
        void fault(String point){if(fail.equals(point))throw new IllegalStateException("injected:"+point);}
        void change(Map<String,Integer> target,Object[] args,int direction){target.merge((String)args[0],direction*((Number)args[1]).intValue(),Integer::sum);}
        static String key(SpecialItemData data){return CoopMarketSync.specialItemId(data.getId(),data.getData());}
        List<CargoStackAPI> stacks() {
            var result=new ArrayList<CargoStackAPI>();
            for(var pair:List.of(Map.entry(CoopMarketSync.ItemKind.COMMODITY,commodities),Map.entry(CoopMarketSync.ItemKind.WEAPON,weapons),Map.entry(CoopMarketSync.ItemKind.FIGHTER,fighters),Map.entry(CoopMarketSync.ItemKind.SPECIAL,specials)))
                for(var entry:pair.getValue().entrySet())result.add(stack(pair.getKey(),entry.getKey(),entry.getValue()));
            return result;
        }
        CargoStackAPI stack(CoopMarketSync.ItemKind kind,String id,int quantity) {
            var special=kind==CoopMarketSync.ItemKind.SPECIAL?new SpecialItemData(CoopMarketSync.specialId(id),CoopMarketSync.specialData(id)):null;
            var weapon=api(WeaponSpecAPI.class,"weapon/"+id,trace,(name,args)->name.equals("getWeaponId")?id:null);
            var fighter=api(FighterWingSpecAPI.class,"fighter/"+id,trace,(name,args)->name.equals("getId")?id:null);
            String label="stack/"+kind+"/"+id;
            return api(CargoStackAPI.class,label,trace,(name,args)->{fault(label+"."+name);return switch(name){
                case "isSpecialStack"->kind==CoopMarketSync.ItemKind.SPECIAL;case "getSpecialDataIfSpecial"->special;
                case "isCommodityStack"->kind==CoopMarketSync.ItemKind.COMMODITY;case "getCommodityId"->id;
                case "isWeaponStack"->kind==CoopMarketSync.ItemKind.WEAPON;case "getWeaponSpecIfWeapon"->weapon;
                case "isFighterWingStack"->kind==CoopMarketSync.ItemKind.FIGHTER;case "getFighterWingSpecIfWing"->fighter;
                case "getSize"->(float)quantity;default->null;
            };});
        }
        List<CoopMarketSync.StockItem> items() {
            return List.of(row(CoopMarketSync.ItemKind.WEAPON,"new",3,""),row(CoopMarketSync.ItemKind.COMMODITY,"existing",7,""),
                    row(CoopMarketSync.ItemKind.FIGHTER,"new",2,""),row(CoopMarketSync.ItemKind.SPECIAL,SPECIAL,4,""),
                    row(CoopMarketSync.ItemKind.COMMODITY,"existing",5,""),row(CoopMarketSync.ItemKind.SPECIAL,MODSPEC,0,""),
                    row(CoopMarketSync.ItemKind.SHIP,"new",0,detail("new",.4f)),row(CoopMarketSync.ItemKind.ADMIN,"admin",1,""));
        }
        String detail(String id,float hull){return new CoopShipDetail(id,"ship-"+id,"hound_Standard","hound",.5f,0,0,List.of(),List.of(),List.of(),List.of(),List.of(),Map.of(),Map.of(),List.of(),hull,"",Map.of()).encode();}
        boolean delta(CoopMarketSync.ItemKind kind,String id,int qty,String detail)throws Exception {
            trace.clear();return invoke("applyItemDeltaToEngine",new Class<?>[]{String.class,String.class,CoopMarketSync.ItemKind.class,String.class,int.class,String.class},"market",submarket,kind,id,qty,detail);
        }
        boolean snapshot(List<CoopMarketSync.StockItem> items)throws Exception {
            return invoke("applySnapshotToEngine",new Class<?>[]{String.class,String.class,List.class},"market",submarket,items);
        }
        boolean invoke(String name,Class<?>[] types,Object...args)throws Exception {
            try{return (Boolean)coop.testing.OwnedState.invoke(replicator,name,types,args);}
            catch(Throwable error){throw new AssertionError(error);}
        }
        String result(boolean returned) {
            assertEquals(123456f,playerCredits.get());assertEquals(Map.of("supplies",7),playerCargo);
            var assets=new ArrayList<String>();for(var hull:hulls)assets.add(hull.label+":"+hull.id+":"+hull.fraction+":"+hull.cr);
            String history;
            try{history=String.valueOf(prismClass.getMethod("getAlreadyBoughtShips").invoke(prism))+"/"+prismClass.getMethod("getAlreadyBoughtShips").invoke(secondPrism);}catch(Exception error){throw new AssertionError(error);}
            return "returned="+returned+"\nreplay="+replicator.replayGuard().isReplaying()+"\ntrace="+trace+"\ncommodities="+commodities+"\nweapons="+weapons+"\nfighters="+fighters+"\nspecials="+specials+"\nhulls="+assets+"\nhistory="+history+"\nplayerCredits="+playerCredits.get()+"\nplayerCargo="+playerCargo+"\nmessages="+net.sent.stream().map(CoopMarketApplyEquivalence309Test::wire).toList();
        }
        final class Hull {
            final String label;String id,baseHull="hound";float fraction,cr=.5f;final FleetMemberAPI member;
            Hull(String id,float fraction) {
                this.id=id;this.label="hull/"+id;this.fraction=fraction;
                var spec=api(ShipHullSpecAPI.class,label+"/spec",trace,(name,args)->switch(name){case "getHullId"->"hound";case "getBaseHullId"->baseHull;default->null;});
                var variant=new ShipVariantAPI[1];variant[0]=api(ShipVariantAPI.class,label+"/variant",trace,(name,args)->switch(name){
                    case "getHullVariantId"->"hound_Standard";case "getHullSpec"->spec;case "clone"->variant[0];default->null;
                });
                var repair=api(RepairTrackerAPI.class,label+"/repair",trace,(name,args)->switch(name){case "getBaseCR"->cr;case "setCR"->{cr=((Number)args[0]).floatValue();yield null;}default->null;});
                var status=api(FleetMemberStatusAPI.class,label+"/status",trace,(name,args)->switch(name){case "getHullFraction"->this.fraction;case "setHullFraction"->{this.fraction=((Number)args[0]).floatValue();yield null;}default->null;});
                member=api(FleetMemberAPI.class,label,trace,(name,args)->switch(name){
                    case "getId"->this.id;case "setId"->{this.id=(String)args[0];yield null;}case "getShipName"->"ship-"+this.id;
                    case "getHullSpec"->spec;case "getVariant"->variant[0];case "getRepairTracker"->repair;case "getStatus"->status;default->null;
                });allCreated.put(member,this);
            }
        }
    }
}
