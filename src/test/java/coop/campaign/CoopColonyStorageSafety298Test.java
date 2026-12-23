package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.util.MutableValue;
import coop.colony.CoopColonyManagement;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import static coop.campaign.ColonyRecoveryFixtures298.*;
import static org.junit.jupiter.api.Assertions.*;

/** DRAFT, NOT EXECUTED. Calls actual Replicator register/handle/tick/native World adapter.
 * Reuses handshake/transport/management fixture primitives, but supplies independent real API
 * storage handles. It never instantiates Recovery.World or calls private Recovery methods.
 * No Pump, socket, vanilla colony simulation, full ship codec or renderer claim. */
class CoopColonyStorageSafety298Test {
    static final String PLANET="Dagon:planet_3_0", MARKET="market_"+PLANET;
    SettingsAPI settings;SectorAPI sector;FactoryAPI factory;
    @BeforeEach void before(){settings=Global.getSettings();sector=Global.getSector();factory=Global.getFactory();Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(api(FactoryAPI.class,(m,a)->null));}
    @AfterEach void after(){Global.setSector(sector);Global.setSettings(settings);Global.setFactory(factory);}

    record Unsafe(String label,Consumer<Stock> configure){}
    @TestFactory Collection<DynamicTest> nonemptyOrUnreadableNativeStorageIsNotAnEmptyLegacyProposal(){
        List<Unsafe> inputs=List.of(
                new Unsafe("fractional commodity must not round down to empty",s->s.stack("supplies",.25f,false)),
                new Unsafe("unknown mod stack must not disappear in classify",s->s.stack("opaque",1f,true)),
                new Unsafe("stored hull must not be erased by an empty host listing",s->s.members.add(api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"parked-hull":null))),
                new Unsafe("CargoAPI credits are not encoded in StockItem",s->s.credits.set(1f)),
                new Unsafe("stack read failure is not empty",s->s.failStacks=true),
                new Unsafe("missing cargo is not empty",s->s.missingCargo=true),
                new Unsafe("NaN quantity is not empty",s->s.stack("supplies",Float.NaN,false)));
        List<DynamicTest> tests=new ArrayList<>();
        for(var input:inputs)tests.add(DynamicTest.dynamicTest(input.label(),()->{
            try(var r=new Rig()){
                var g=r.guest();g.model.nativeFounded("旧档本地基地");input.configure().accept(g.locker);
                r.tick(r.g());
                assertEquals(0,r.sent(r.g(),"LEGACY"),"strict native empty scan must happen before proposing migration");
                var originalStacks=new ArrayList<>(g.locker.stacks);var originalMembers=new ArrayList<>(g.locker.members);float credits=g.locker.credits.get();
                r.g().replicator.marketSync().applySnapshot(MARKET,Submarkets.SUBMARKET_STORAGE,List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY,"sentinel",7,0f)));
                r.snapshot(List.of());
                assertEquals(originalStacks,g.locker.stacks);assertEquals(originalMembers,g.locker.members);assertEquals(credits,g.locker.credits.get(),0f);
                assertEquals(0,g.locker.writes,"unmerged storage must be fenced before Phase12 native writes");
                assertEquals(7,r.g().replicator.marketSync().contents(MARKET,Submarkets.SUBMARKET_STORAGE).get(0).quantity(),"the Phase12 stock model must not accept a blocked snapshot either");
                var state=new CoopColonyManagement.State("blocked-management",MARKET,r.h().id(),true,true,true,true,List.of(),List.of());
                r.deliver(CoopMessages.colonyMgmt(r.g().session.sessionId(),900,r.room.now.get(),state.encode()).withSenderId(r.h().id()));
                assertFalse(g.model.freePort);assertFalse(g.model.immigrationClosed);assertFalse(g.model.immigrationIncentives);assertFalse(g.model.useStockpiles);
                assertFalse(r.g().replicator.colonyMgmtLedger().isApplied("blocked-management"),"blocked MGMT is not marked applied before the native fence");
                r.deliver(CoopMessages.marketTxn(r.g().session.sessionId(),901,r.room.now.get(),MARKET,Submarkets.SUBMARKET_STORAGE,"COMMODITY","supplies",-4,0f,r.h().id(),"").withSenderId(r.h().id()));
                assertEquals(0,g.locker.writes,"authoritative inventory deltas must not bypass the same fence");
                r.localStorageTransaction();assertEquals(0,r.typeSent(r.g(),CoopMessages.Type.MARKET_TXN),"unmerged source storage must not overwrite H by outbound trade");
                r.guest().use();r.g().replicator.onPlayerOpenedMarket(g.market,false);g.model.freePort=true;r.g().replicator.onPlayerClosedMarket(g.market);
                assertEquals(0,r.typeSent(r.g(),CoopMessages.Type.COLONY_MGMT),"local management must also stay isolated before ledger/send");
            }
        }));
        return tests;
    }

    @Test void aCompletelyEmptyNativeLockerMayProposeAfterMaterializingItsInitiallyNullShipRoster(){
        try(var r=new Rig()){
            r.guest().model.nativeFounded("可证空仓储旧殖民");r.guest().locker.rosterPresent=false;
            r.tick(r.g());
            assertEquals(1,r.sent(r.g(),"LEGACY"));assertEquals(1,r.guest().locker.rosterInitializations);
            assertTrue(r.guest().locker.members.isEmpty());assertEquals(0,r.guest().locker.writes);
        }
    }

    @Test void anAlreadyMatchingColonyWithAProvenEmptyGuestLockerAcceptsSharedStorageAndManagement(){
        try(var r=new Rig()){
            r.host().model.nativeFounded("原有共享殖民");r.guest().model.nativeFounded("原有共享殖民");
            r.host().locker.stack("supplies",12f,false);
            r.tick(r.h());r.route();r.tick(r.g());r.route();
            assertEquals(0,r.sent(r.g(),"LEGACY"),"the matching colony is already recognized by the host");
            r.snapshot(List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY,"supplies",37,0f)));
            assertEquals(37f,r.guest().locker.quantity("supplies"),0f,"matching H STATE must release the initial safety wait");
            assertTrue(r.guest().locker.writes>0);
            var mgmt=new CoopColonyManagement.State("normal-management",MARKET,r.h().id(),true,false,false,false,List.of(),List.of());
            r.deliver(CoopMessages.colonyMgmt(r.g().session.sessionId(),902,r.room.now.get(),mgmt.encode()).withSenderId(r.h().id()));
            assertTrue(r.guest().model.freePort);assertTrue(r.g().replicator.colonyMgmtLedger().isApplied("normal-management"));
            r.localStorageTransaction();assertEquals(1,r.typeSent(r.g(),CoopMessages.Type.MARKET_TXN),"ordinary storage transfers still publish after metadata acceptance");
        }
    }

    @Test void theSameCommodityCountInAnUnverifiedOldLockerStillRequiresIsolation() {
        try (var r = new Rig()) {
            r.host().model.nativeFounded("同名殖民地");
            r.guest().model.nativeFounded("同名殖民地");
            r.host().locker.stack("supplies", 12.5f, false);
            r.guest().locker.stack("supplies", 12.5f, false);
            r.tick(r.h());
            r.route();
            r.snapshot(List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY, "supplies", 37, 0f)));
            assertEquals(12.5f, r.guest().locker.quantity("supplies"));
            assertEquals(0, r.guest().locker.writes);
            assertTrue(r.guest().notices.stream().anyMatch(text -> text.contains("旧仓")));
        }
    }

    @Test void aBlockedStorageSnapshotIsRequestedOnceAfterMetadataAndKeepsTheOriginalBatchCountWithoutRefreshingAfterTimeout(){
        // Both bounded orders matter: retry first must not release a 3-part gate early, while
        // two ordinary parts received first must allow the storage retry to complete it.
        for(int ordinaryAlreadyResolved:List.of(0,2))try(var r=new Rig()){
            r.host().model.nativeFounded("原有共享殖民");r.guest().model.nativeFounded("原有共享殖民");
            r.host().locker.stack("supplies",37f,false);
            r.guest().use();r.g().replicator.onPlayerOpenedMarket(r.guest().market,false);
            var gate=r.g().replicator.marketSyncGate();gate.onOpenRequested(MARKET,r.room.now.get());
            r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),960,r.room.now.get(),MARKET,Submarkets.SUBMARKET_STORAGE,3,
                    CoopMarketSync.encodeStock(List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY,"supplies",99,0f)))).withSenderId(r.h().id()));
            assertEquals(0f,r.guest().locker.quantity("supplies"),0f);assertTrue(gate.isBlocking(r.room.now.get()));
            assertTrue(r.g().replicator.marketSync().contents(MARKET,Submarkets.SUBMARKET_STORAGE).isEmpty(),"the blocked payload is neither applied nor cached as canonical stock");
            if(ordinaryAlreadyResolved==2)for(var shop:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_BLACK))
                r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),961,r.room.now.get(),MARKET,shop,3,CoopMarketSync.encodeStock(List.of())).withSenderId(r.h().id()));
            assertEquals(ordinaryAlreadyResolved,gate.appliedSubmarketCount());assertTrue(gate.isBlocking(r.room.now.get()));
            r.tick(r.h());
            var authority=r.h().net.take().stream().map(Wire::message).filter(m->CoopMessages.payload(m).optionalString("colonyRecovery","").equals("STATE")).findFirst().orElseThrow();
            r.deliver(authority);r.deliver(authority);r.tick(r.g());
            var requests=r.g().net.take().stream().map(Wire::message).filter(m->m.type()==CoopMessages.Type.MARKET_OPEN
                    &&CoopMessages.payload(m).requiredString("submarketId").equals(Submarkets.SUBMARKET_STORAGE)).toList();
            assertEquals(1,requests.size(),"metadata acceptance requests only the blocked storage once, including duplicate STATE/tick");
            assertEquals(MARKET,CoopMessages.payload(requests.get(0)).requiredString("marketId"));
            r.host().use();assertTrue(r.h().replicator.handle(requests.get(0)));
            var retry=r.h().net.take().stream().map(Wire::message).filter(m->m.type()==CoopMessages.Type.MARKET_SNAPSHOT
                    &&CoopMessages.payload(m).requiredString("submarketId").equals(Submarkets.SUBMARKET_STORAGE)).findFirst().orElseThrow();
            assertEquals(1,CoopMessages.payload(retry).requiredLong("submarketCount"),"a genuine targeted H response describes one submarket");
            r.deliver(retry);assertEquals(37f,r.guest().locker.quantity("supplies"),0f,"only a fresh H snapshot is used, never the obsolete blocked 99 payload");
            if(ordinaryAlreadyResolved==0){
                assertTrue(gate.isBlocking(r.room.now.get()),"storage retry count=1 must retain the original count=3");assertEquals(1,gate.appliedSubmarketCount());
                for(var shop:List.of(Submarkets.SUBMARKET_OPEN,Submarkets.SUBMARKET_BLACK))
                    r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),962,r.room.now.get(),MARKET,shop,3,CoopMarketSync.encodeStock(List.of())).withSenderId(r.h().id()));
            }
            assertFalse(gate.isBlocking(r.room.now.get()));assertNull(gate.pendingMarketId());
        }
        try(var r=new Rig()){
            r.host().model.nativeFounded("原有共享殖民");r.guest().model.nativeFounded("原有共享殖民");
            r.host().locker.stack("supplies",37f,false);
            r.guest().use();r.g().replicator.onPlayerOpenedMarket(r.guest().market,false);
            var gate=r.g().replicator.marketSyncGate();gate.onOpenRequested(MARKET,r.room.now.get());
            r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),970,r.room.now.get(),MARKET,Submarkets.SUBMARKET_STORAGE,3,CoopMarketSync.encodeStock(List.of())).withSenderId(r.h().id()));
            r.room.now.addAndGet(CoopMarketSyncGate.TIMEOUT_MILLIS+1);
            assertFalse(gate.isBlocking(r.room.now.get()));
            r.tick(r.h());var authority=r.h().net.take().stream().map(Wire::message).filter(m->CoopMessages.payload(m).optionalString("colonyRecovery","").equals("STATE")).findFirst().orElseThrow();
            r.deliver(authority);r.tick(r.g());r.deliver(authority);
            r.guest().locker.change("supplies",16f);
            assertEquals(0,r.g().net.wire.stream().map(Wire::message).filter(m->m.type()==CoopMessages.Type.MARKET_OPEN
                    &&CoopMessages.payload(m).requiredString("submarketId").equals(Submarkets.SUBMARKET_STORAGE)).count(),"after timeout metadata must not request a late inventory replacement under trading");
            assertEquals(16f,r.guest().locker.quantity("supplies"),0f);assertEquals(0,r.guest().locker.writes);
            assertTrue(r.guest().notices.stream().anyMatch(t->t.contains("重新停靠")),"the player is told to redock instead of silently resetting live stock");
        }
    }

    @Test void closingOneDockCannotCarryItsBlockedThreePartCountIntoTheNextTwoPartDock(){
        try(var r=new Rig()){
            r.host().model.nativeFounded("既有共享殖民");r.guest().model.nativeFounded("既有共享殖民");
            r.host().locker.stack("supplies",37f,false);
            r.guest().use();r.g().replicator.onPlayerOpenedMarket(r.guest().market,false);
            r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),980,r.room.now.get(),MARKET,Submarkets.SUBMARKET_STORAGE,3,CoopMarketSync.encodeStock(List.of())).withSenderId(r.h().id()));
            r.guest().use();r.g().replicator.onPlayerClosedMarket(r.guest().market);
            r.tick(r.h());var state=r.h().net.take().stream().map(Wire::message).filter(m->CoopMessages.payload(m).optionalString("colonyRecovery","").equals("STATE")).findFirst().orElseThrow();
            r.deliver(state);r.guest().use();r.g().replicator.onPlayerOpenedMarket(r.guest().market,false);
            var gate=r.g().replicator.marketSyncGate();assertTrue(gate.isBlocking(r.room.now.get()));
            r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),981,r.room.now.get(),MARKET,Submarkets.SUBMARKET_OPEN,2,CoopMarketSync.encodeStock(List.of())).withSenderId(r.h().id()));
            r.deliver(CoopMessages.marketSnapshot(r.g().session.sessionId(),982,r.room.now.get(),MARKET,Submarkets.SUBMARKET_STORAGE,2,CoopMarketSync.encodeStock(List.of(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.COMMODITY,"supplies",37,0f)))).withSenderId(r.h().id()));
            assertFalse(gate.isBlocking(r.room.now.get()));assertNull(gate.pendingMarketId());assertEquals(37f,r.guest().locker.quantity("supplies"),0f);
        }
    }

    static final class Stack {
        final String id;final boolean unknown;float amount;final CargoStackAPI api;
        Stack(String id,float amount,boolean unknown){this.id=id;this.amount=amount;this.unknown=unknown;
            api=api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->this.amount;case "isCommodityStack"->!unknown;case "getCommodityId"->unknown?null:id;default->null;});}
    }
    static final class Stock {
        final List<Stack> stacks=new ArrayList<>();final List<FleetMemberAPI> members=new ArrayList<>();final MutableValue credits=new MutableValue(0f);
        boolean failStacks,missingCargo,rosterPresent=true;int writes,rosterInitializations;final CargoAPI api;
        Stock(){
            var fleet=api(FleetDataAPI.class,(m,a)->switch(m){case "getMembersListCopy"->new ArrayList<>(members);case "removeFleetMember"->{writes++;members.remove(a[0]);yield null;}case "getSnapshot"->new ArrayList<>(members);default->null;});
            api=api(CargoAPI.class,(m,a)->switch(m){
                case "getStacksCopy"->{if(failStacks)throw new IllegalStateException("injected storage read failure");yield stacks.stream().map(x->x.api).toList();}
                case "getCredits"->credits;case "getMothballedShips"->rosterPresent?fleet:null;
                case "initMothballedShips"->{rosterInitializations++;rosterPresent=true;yield null;}
                case "getCommodityQuantity"->quantity((String)a[0]);
                case "addCommodity"->{writes++;change((String)a[0],((Number)a[1]).floatValue());yield null;}
                case "removeCommodity"->{writes++;change((String)a[0],-((Number)a[1]).floatValue());yield null;}
                case "removeWeapons","removeFighters","removeItems","addWeapons","addFighters","addItems"->{writes++;yield null;}
                default->null;
            });
        }
        void stack(String id,float qty,boolean unknown){stacks.add(new Stack(id,qty,unknown));}
        float quantity(String id){float out=0f;for(var x:stacks)if(!x.unknown&&x.id.equals(id))out+=x.amount;return out;}
        void change(String id,float delta){for(var x:stacks)if(!x.unknown&&x.id.equals(id)){x.amount+=delta;return;}stack(id,delta,false);}
    }
    static final Object ORIGINAL=new Object();
    @SuppressWarnings("unchecked") static <T>T wrapped(Class<T> type,T original,BiFunction<Method,Object[],Object> override){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            Object result=override.apply(m,a==null?new Object[0]:a);if(result!=ORIGINAL)return result;
            try{return m.invoke(original,a);}catch(InvocationTargetException e){throw e.getCause();}
        });
    }
    static final class NativeWorld {
        final World base;final Market model;final Stock locker=new Stock();final SubmarketAPI storage;final List<String> notices=new ArrayList<>();
        final MarketAPI market;final PlanetAPI planet;final EconomyAPI economy;final SectorAPI sector;
        NativeWorld(World base){this.base=base;model=base.add(PLANET);
            var plugin=new StoragePlugin();plugin.setPlayerPaidToUnlock(true);
            storage=api(SubmarketAPI.class,(m,a)->switch(m){case "getSpecId"->Submarkets.SUBMARKET_STORAGE;case "getCargo","getCargoNullOk"->locker.missingCargo?null:locker.api;case "getPlugin"->plugin;default->null;});
            final PlanetAPI[] p={null};
            market=wrapped(MarketAPI.class,model.api,(m,a)->switch(m.getName()){
                case "getSubmarketsCopy"->new ArrayList<>(List.of(storage));case "hasSubmarket"->Submarkets.SUBMARKET_STORAGE.equals(a[0]);
                case "getSubmarket"->Submarkets.SUBMARKET_STORAGE.equals(a[0])?storage:null;
                case "getPrimaryEntity","getPlanetEntity"->p[0];case "getConnectedEntities"->new LinkedHashSet<>(List.of(p[0]));default->ORIGINAL;
            });
            planet=p[0]=wrapped(PlanetAPI.class,model.planet,(m,a)->m.getName().equals("getMarket")?market:ORIGINAL);
            economy=wrapped(EconomyAPI.class,base.sector.getEconomy(),(m,a)->switch(m.getName()){
                case "getMarket"->model.inEconomy&&MARKET.equals(a[0])?market:null;
                case "getMarketsCopy"->model.inEconomy?List.of(market):List.of();
                case "addMarket"->{if(a[0]==market)model.inEconomy=true;yield null;}
                case "removeMarket"->{if(a[0]==market)model.inEconomy=false;yield null;}
                default->ORIGINAL;
            });
            var ui=wrapped(CampaignUIAPI.class,base.sector.getCampaignUI(),(m,a)->{if(m.getName().equals("addMessage")){if(a.length>0)notices.add(Objects.toString(a[0]));return null;}return ORIGINAL;});
            sector=wrapped(SectorAPI.class,base.sector,(m,a)->switch(m.getName()){
                case "getEntityById"->PLANET.equals(a[0])?planet:null;case "getEconomy"->economy;case "getCampaignUI"->ui;default->ORIGINAL;
            });
        }
        void use(){Global.setSector(sector);}
    }
    static final class Rig implements AutoCloseable {
        final Room room=new Room(2);final Map<End,NativeWorld> worlds=new IdentityHashMap<>();
        Rig(){for(var e:room.ends){var w=new NativeWorld(e.world);worlds.put(e,w);w.use();CoopSeedSync.storeCampaignId("campaign298");e.replicator.registerOn(w.sector);}}
        End h(){return room.host;}End g(){return room.ends.get(1);}NativeWorld host(){return worlds.get(h());}NativeWorld guest(){return worlds.get(g());}
        void tick(End e){worlds.get(e).use();e.replicator.tickColonyLifecycle();}
        void route(){for(int n=0;n<12;n++){int delivered=0;for(var from:room.ends)for(var wire:from.net.take()){
            var targets=wire.to().isBlank()?(from==h()?List.of(g()):List.of(h())):room.ends.stream().filter(e->e.id().equals(wire.to())).toList();
            for(var to:targets){worlds.get(to).use();assertTrue(to.replicator.handle(wire.message()));delivered++;}
        }if(delivered==0)return;}fail("finite Replicator exchange did not quiesce");}
        long sent(End e,String action){return e.net.wire.stream().filter(w->CoopMessages.payload(w.message()).optionalString("colonyRecovery","").equals(action)).count();}
        long typeSent(End e,CoopMessages.Type type){return e.net.wire.stream().filter(w->w.message().type()==type).count();}
        void deliver(CoopMessages.Message message){guest().use();assertTrue(g().replicator.handle(message));}
        void snapshot(List<CoopMarketSync.StockItem> stock){deliver(CoopMessages.marketSnapshot(g().session.sessionId(),950,room.now.get(),MARKET,Submarkets.SUBMARKET_STORAGE,1,CoopMarketSync.encodeStock(stock)).withSenderId(h().id()));}
        void localStorageTransaction(){guest().use();var txn=new PlayerMarketTransaction(guest().market,guest().storage,CampaignUIAPI.CoreUITradeMode.OPEN);var bought=new Stock();bought.stack("supplies",1f,false);txn.setBought(bought.api);g().replicator.onPlayerMarketTransaction(txn);}
        @Override public void close(){for(var e:room.ends){worlds.get(e).use();e.replicator.dispose(worlds.get(e).sector);}room.close();}
    }
}
