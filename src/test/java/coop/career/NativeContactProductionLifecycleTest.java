package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FactionProductionAPI.ProductionItemType;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.rewards.CoopSharedRewardService;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeContactProductionLifecycleTest {
    private static final Map<String,String> SEATS=Map.of("H","H","A","A","B","B","C","C");
    private static final ContactProduction.Selection WOLF=new ContactProduction.Selection(false,400,List.of(
            new ContactProduction.Product(ProductionItemType.SHIP,"wolf",1)));
    final SectorAPI prev=Global.getSector();final SettingsAPI settings=Global.getSettings();final FactoryAPI factory=Global.getFactory();
    @AfterEach void restore(){Global.setSettings(settings);Global.setFactory(factory);Global.setSector(prev);}
    static void field(Class<?> type,Object obj,String name,Object value)throws Exception{
        var f=type.getDeclaredField(name);f.setAccessible(true);f.set(obj,value);
    }
    void contract(CustomProductionContract m,String id) throws Exception{
        var spec=ContactProductionCrossTest.MIX;
        var test=new Fixture(m,id,spec,ContactProductionCrossTest.output(3,2));
        var shop=test.shop.production;
        assertTrue(shop.reserve("A","C",m,spec,"remotePort").contains("保留"));
        assertTrue(test.hub.getOfferedMissions().isEmpty());test.hub.doCleanup(null,null);
        test.reload();
        shop=test.shop.production;
        var order=test.orders.orders().get(0);
        if("nex_cpcRem".equals(id)){
            var log=CareerBoard.table(test.save,"contactProductionReceipts");
            var entry=coop.net.CoopJson.parseObject(log.get(order.id()));entry.put("state","ACCEPTING");
            log.put(order.id(),coop.compat.CoopNexCommandLedger.json(entry));
        }
        var delivery=shop.purchase(order);
        assertEquals(CustomProductionContract.Stage.WAITING,m.getCurrentStage());
        assertTrue(test.active.contains(m));assertTrue(test.scripts.contains(m));assertFalse(shop.delivered(order.id()));
        assertEquals(delivery,shop.purchase(order));
        assertEquals(1,test.scripts.stream().filter(obj->obj==m).count());assertEquals(1,test.active.stream().filter(obj->obj==m).count());
        assertTrue(test.tx.pending("H").isEmpty());assertTrue(test.tx.pending("C").isEmpty());assertFalse(test.tx.pending("A").isEmpty());
        assertEquals(Map.of("C",1),order.allocations());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void twoGuestsFundTheStockQuoteAndOnlyTheDesignatedGuestCanCollect(boolean cancel) throws Exception {
        setup();
        fundStockQuote(new CoopProductionContract(), "cpc", cancel);
    }

    void fundStockQuote(CustomProductionContract mission, String type, boolean cancel) throws Exception {
        var ship=ship("order-wolf");
        var test=new Fixture(mission,type,WOLF,manifest(ship));
        var a=new CareerAssetCheckpointTest.Assets("A",1000);
        var b=new CareerAssetCheckpointTest.Assets("B",1000);
        CoopGuestMirrorHandle.publish("A",test.atContact);
        try {
            var visit=new LinkedHashMap<String,Object>();
            visit.put("dockMarket","remotePort");
            test.dialogOpen=true;
            CareerContactHulls.advertise(test.sector,visit);
            test.dialogOpen=false;
            test.shop.observe("A",visit);
            var quote=test.shop.cards("A").get(0);
            assertEquals("联系人定制生产",quote.title());
            assertTrue(test.shop.execute("A",quote,"FOR."+CareerBoard.hash("C")).contains("已保留"));
            String id=test.orders.orders().get(0).id();
            assertTrue(test.orders.pledge(test.orders.get(id),"A",140));
            assertTrue(test.orders.pledge(test.orders.get(id),"B",260));
            test.advance(101);
            test.pay(a,-140,true);
            test.pay(b,-260,false);
            assertEquals(860,a.wallet.get());
            assertEquals(740,b.wallet.get());
            test.reload();
            test.advance(102);
            assertNull(mission.getCurrentStage());
            assertEquals(140,test.orders.payment(test.orders.get(id),"A").locked());
            assertEquals(0,test.orders.payment(test.orders.get(id),"B").locked());
            if (cancel) {
                test.orders.cancel(test.orders.get(id),"B");
                assertTrue(test.orders.get(id).canFund());
                test.orders.cancel(test.orders.get(id),"A");
                test.advance(103);
                test.pay(a,140,true);
                assertTrue(test.tx.pending("B").stream().allMatch(e->e.quantity()<0));
                test.reconnect(b);
                test.advance(104);
                test.pay(b,260,true);
                test.reload();
                test.advance(105);
                assertEquals("已退款",test.orders.get(id).state());
                assertEquals(1000,a.wallet.get());
                assertEquals(1000,b.wallet.get());
                assertEquals(140,test.orders.payment(test.orders.get(id),"A").refunded());
                assertEquals(260,test.orders.payment(test.orders.get(id),"B").refunded());
                assertTrue(mission.isMissionCreationAborted());
                assertTrue(test.scripts.isEmpty());
                assertFalse(test.shop.locked(mission));
            } else {
                test.reconnect(b);
                test.advance(103);
                assertEquals(CustomProductionContract.Stage.WAITING,mission.getCurrentStage());
                assertEquals("生产中",test.orders.get(id).state());
                assertEquals(1,test.scripts.stream().filter(it->it==mission).count());
                test.orders.collect(test.orders.get(id),"C");
                assertTrue(test.tx.pending("C").isEmpty());
                var hostStorageAction=test.storage.getOnClickAction(null);
                mission.setCurrentStage(CustomProductionContract.Stage.DELIVERED,null,null);
                assertTrue(mission.getResult().success);
                assertEquals(hostStorageAction,test.storage.getOnClickAction(null));
                test.reload();
                test.advance(104);
                var standing=test.tx.pending("A");
                assertFalse(standing.isEmpty());
                assertTrue(standing.stream().allMatch(it->it.kind().equals(CoopGuestMilitaryBountyStanding.KIND)));
                standing.forEach(it->test.tx.acknowledge("A",it.id(),"APPLIED"));
                for (var other:List.of("H","A","B")) test.orders.collect(test.orders.get(id),other);
                assertTrue(test.orders.get(id).claims().isEmpty());
                test.orders.collect(test.orders.get(id),"C");
                test.advance(105);
                var delivery=test.tx.pending("C");
                assertEquals(2,delivery.size());
                var hull=delivery.stream().filter(it->it.kind().equals("SHIP")).findFirst().orElseThrow();
                assertEquals("order-wolf",hull.item());
                assertEquals(CoopSharedRewardService.encodeCareerShip(ship),hull.payload());
                assertEquals(1,hull.quantity());
                test.tx.acknowledge("B",hull.id(),"APPLIED");
                assertEquals("PENDING",test.tx.status(hull.id()));
                test.reload();
                test.advance(106);
                assertEquals(delivery,test.tx.pending("C"));
                var recipient=new CareerAssetCheckpointTest.Assets("C",1000);
                CareerBarMarketOffersTest.verifyShipDelivery(ship,hull,recipient,b);
                var unlock=delivery.stream().filter(it->it.kind().equals(ContactProduction.STORAGE)).findFirst().orElseThrow();
                verifyLocalStorage(test.sector,recipient,unlock,"remotePort");
                for (var item:delivery) test.tx.acknowledge("C",item.id(),"APPLIED");
                test.advance(107);
                assertEquals("已交付",test.orders.get(id).state());
                assertFalse(test.shop.locked(mission));
                assertEquals(860,a.wallet.get());
                assertEquals(740,b.wallet.get());
                assertEquals(1000,recipient.wallet.get());
            }
            test.advance(108);
            SEATS.keySet().forEach(seat->assertTrue(test.tx.pending(seat).isEmpty(),seat));
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A",test.atContact);
        }
    }

    static void verifyLocalStorage(SectorAPI host,CareerAssetCheckpointTest.Assets recipient,CareerTransfers.Effect unlock,
                                   String marketId) {
        var stock=new StoragePlugin();
        var sub=proxy(SubmarketAPI.class,(n,a)->n.equals("getPlugin")?stock:null);
        var market=proxy(MarketAPI.class,(n,a)->n.equals("getSubmarket")?sub:null);
        var ports=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")&&marketId.equals(a[0])?market:null);
        try {
            Global.setSector(proxy(SectorAPI.class,(n,a)->n.equals("getEconomy")?ports:null));
            var locked=stock.getOnClickAction(null);
            assertEquals("APPLIED",recipient.transfers.apply(recipient.owner,unlock,recipient.fleet));
            assertNotEquals(locked,stock.getOnClickAction(null));
        } finally {
            Global.setSector(host);
        }
    }

    static FleetMemberAPI ship(String id) {
        var hull=proxy(ShipHullSpecAPI.class,(n,a)->n.equals("getHullId")?"wolf":null);
        var variant=proxy(ShipVariantAPI.class,(n,a)->switch(n){
            case "getSMods"->new LinkedHashSet<String>();case "getHullMods"->Set.of();
            case "getNonBuiltInWeaponSlots","getWeaponGroups","getWings"->List.of();
            case "getHullSpec"->hull;default->null;});
        var status=proxy(FleetMemberStatusAPI.class,(n,a)->n.equals("getHullFraction")?.89f:null);
        var repair=proxy(RepairTrackerAPI.class,(n,a)->n.equals("getCR")||n.equals("getBaseCR")?.71f:null);
        return proxy(FleetMemberAPI.class,(n,a)->switch(n){
            case "getId"->id;case "getShipName"->"Order Wolf";case "getHullSpec"->hull;case "getVariant"->variant;
            case "getStatus"->status;case "getRepairTracker"->repair;default->null;});
    }

    static ProductionData manifest(FleetMemberAPI ship) {
        var group=proxy(FleetDataAPI.class,(n,a)->n.equals("getMembersListCopy")?List.of(ship):null);
        var out=new ProductionData();
        out.data.put("Commissioned hull",proxy(CargoAPI.class,(n,a)->switch(n){
            case "getMothballedShips"->group;case "getStacksCopy"->List.of();default->null;}));
        return out;
    }

    private static final class Fixture {
        final Map<String,Object> save=new HashMap<>();
        final List<IntelInfoPlugin> active=new ArrayList<>();
        final List<Object> scripts=new ArrayList<>();
        final SectorAPI sector;
        final BaseMissionHub hub;
        final CampaignFleetAPI atContact;
        final StoragePlugin storage=new StoragePlugin() {
            @Override public CargoAPI getCargo() {
                return proxy(CargoAPI.class,(n,a)->{
                    if (n.equals("addAll")) throw new AssertionError("stock delivery deposited pooled goods in host storage");
                    return null;
                });
            }
        };
        boolean dialogOpen;
        CareerTransfers tx;
        CareerOrders orders;
        CareerContactHulls shop;
        NativeCareerYard yard;

        Fixture(CustomProductionContract mission,String id,ContactProduction.Selection spec,ProductionData goods) throws Exception {
            var memory=ApiProxies.memory(new HashMap<>());
            var location=proxy(LocationAPI.class,(n,a)->null);
            var point=new Vector2f(12,15);
            atContact=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                case "getLocation"->point;case "getContainingLocation"->location;case "isAlive"->true;default->null;});
            var manager=CareerEngineFixture.sector(save,active).getIntelManager();
            var planRef=new AtomicReference<FactionProductionAPI>();
            var counts=new HashMap<String,Integer>();
            var plan=proxy(FactionProductionAPI.class,(n,a)->switch(n){
                case "clone"->planRef.get();case "clear"->{counts.clear();yield null;}
                case "addItem"->{counts.put((String)a[1],(Integer)a[2]);yield true;}
                case "getCount"->counts.getOrDefault((String)a[1],0);
                case "getTotalCurrentCost"->counts.size()==spec.products().size()?spec.price():0;
                default->null;
            });
            planRef.set(plan);
            var producer=proxy(FactionAPI.class,(n,a)->n.equals("getProduction")?plan:null);
            String issuerId = "nex_cpcRem".equals(id) ? "remnant" : "independent";
            var issuer=proxy(FactionAPI.class,(n,a)->n.equals("getId")?issuerId:null);
            var submarket=proxy(SubmarketAPI.class,(n,a)->n.equals("getPlugin")?storage:null);
            var marketRef=new AtomicReference<MarketAPI>();
            var person=proxy(PersonAPI.class,(n,a)->switch(n){
                case "getId"->"native-contact";case "getMarket"->marketRef.get();case "getFaction"->issuer;
                case "getName"->new FullName("Stock","Supplier",FullName.Gender.MALE);case "getNameString"->"Stock Supplier";
                case "getGender"->FullName.Gender.MALE;case "getMemoryWithoutUpdate","getMemory"->memory;default->null;});
            var site=proxy(SectorEntityToken.class,(n,a)->switch(n){
                case "getActivePerson"->person;case "getMarket"->marketRef.get();case "getLocation"->point;
                case "getContainingLocation"->location;default->null;});
            var market=proxy(MarketAPI.class,(n,a)->switch(n){
                case "getId"->"remotePort";case "isInEconomy"->true;case "getFaction"->issuer;case "getPrimaryEntity"->site;
                case "getPeopleCopy"->List.of(person);case "getSubmarket"->submarket;default->null;});
            marketRef.set(market);
            var economy=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")&&"remotePort".equals(a[0])?market:null);
            var people=proxy(ImportantPeopleAPI.class,(n,a)->n.equals("getPerson")&&"native-contact".equals(a[0])?person:null);
            var dialog=proxy(InteractionDialogAPI.class,(n,a)->n.equals("getInteractionTarget")?site:null);
            var ui=proxy(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")&&dialogOpen?dialog:null);
            var clock=proxy(CampaignClockAPI.class,(n,a)->n.equals("getTimestamp")?100L:null);
            sector=proxy(SectorAPI.class,(n,a)->switch(n){
                case "getPersistentData"->save;case "getPlayerFaction"->producer;case "getClock"->clock;
                case "getIntelManager"->manager;case "getCampaignUI"->ui;case "getMemoryWithoutUpdate"->memory;
                case "getEconomy"->economy;case "getImportantPeople"->people;
                case "addScript"->{scripts.add(a[0]);yield null;}case "getScripts"->scripts;
                case "getPlayerFleet"->throw new AssertionError("native checkout touched the host wallet");
                default->null;});
            Global.setSector(sector);
            hub=new BaseMissionHub(person);
            BaseMissionHub.set(person,hub);
            mission.setMissionId(id);
            mission.setStartingStage(CustomProductionContract.Stage.WAITING);
            mission.setSuccessStage(CustomProductionContract.Stage.DELIVERED);
            mission.setHub(hub);
            mission.setCreator(proxy(HubMissionCreator.class,(n,a)->n.equals("getSpecId")?id:n.equals("getAcceptedTimeoutDuration")?40f:null));
            mission.setRepFactionChangesTiny();
            mission.setRepPersonChangesVeryLow();
            hub.getOfferedMissions().add(mission);
            memory.set("$cpc_ref",mission);
            field(CustomProductionContract.class,mission,"ships",Set.of("wolf"));
            field(CustomProductionContract.class,mission,"weapons",Set.of("lightmg"));
            field(CustomProductionContract.class,mission,"fighters",Set.of("talon_wing"));
            field(CustomProductionContract.class,mission,"costMult",1f);
            field(CustomProductionContract.class,mission,"maxCapacity",500);
            field(CustomProductionContract.class,mission,"cost",spec.price());
            field(CustomProductionContract.class,mission,"market",market);
            field(CustomProductionContract.class,mission,"data",goods);
            field(mission.getClass(),mission,"selection",spec.wire());
            reload();
        }

        void reload() {
            tx=new CareerTransfers(save,"H");
            orders=new CareerOrders(save,tx);
            shop=new CareerContactHulls(sector,"H",orders,tx,(p,m)->"remotePort".equals(m),()->SEATS);
            yard=new NativeCareerYard(sector,"H",orders,()->SEATS);
            yard.attach(shop);
        }

        void advance(long now) {
            orders.advance(now,yard);
            shop.advance();
        }

        void pay(CareerAssetCheckpointTest.Assets wallet,int amount,boolean acknowledge) {
            var row=tx.pending(wallet.owner).stream().filter(it->it.kind().equals("CREDITS")&&it.quantity()==amount).findFirst().orElseThrow();
            var ticket=(String)tx.transport(row).get("assetAuthority");
            assertNotNull(ticket);
            assertEquals("APPLIED",new CareerTransfers(wallet.save,"local").applyHosted(wallet.owner,row,ticket,wallet.fleet));
            if (acknowledge) reconnect(wallet);
        }

        void reconnect(CareerAssetCheckpointTest.Assets wallet) {
            var proof=CareerAssetCheckpoint.portableLedger(wallet.sector,wallet.owner);
            assertEquals(0,tx.acceptCheckpoint("C",proof));
            assertEquals(1,tx.acceptCheckpoint(wallet.owner,proof));
            assertEquals(0,tx.acceptCheckpoint(wallet.owner,proof));
        }
    }
    void setup(){Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(CareerEngineFixture.factory());}
    @Test void nativeOriginalAcceptsTheHeldOfferOnlyOnce() throws Exception {setup();contract(new CoopProductionContract(),"cpc");}
}
