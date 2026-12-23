package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.missions.SurplusShipHull;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeFinancedContactHullTest {
    final SectorAPI oldSector=Global.getSector();
    final SettingsAPI oldSettings=Global.getSettings();final FactoryAPI oldFactory=Global.getFactory();
    @AfterEach void restore(){Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
    @Test void nativeContactConsumesTheOriginalOfferOnceAndPreservesItsExactMemberAcrossReload()throws Exception {
        Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(CareerEngineFixture.factory());
        var save=new HashMap<String,Object>();var memory=ApiProxies.memory(new HashMap<>());
        var faction=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"hegemony":null);
        var marketRef=new AtomicReference<MarketAPI>();var person=proxy(PersonAPI.class,(n,a)->switch(n){
            case "getId"->"seller";case "getMemoryWithoutUpdate","getMemory"->memory;case "getName"->new FullName("Stock","Seller",FullName.Gender.MALE);
            case "getGender"->FullName.Gender.MALE;case "getMarket"->marketRef.get();case "getFaction"->faction;case "getNameString"->"Stock Seller";default->null;});
        var site=proxy(SectorEntityToken.class,(n,a)->switch(n){case "getActivePerson"->person;case "getMarket"->marketRef.get();default->null;});
        var market=proxy(MarketAPI.class,(n,a)->switch(n){
            case "getId"->"port";case "isInEconomy"->true;case "getSize"->7;
            case "getPrimaryEntity"->site;case "getPeopleCopy"->List.of(person);default->null;});
        marketRef.set(market);
        var economy=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")?market:null);
        var people=proxy(ImportantPeopleAPI.class,(n,a)->n.equals("getPerson")?person:null);
        var dialog=proxy(InteractionDialogAPI.class,(n,a)->n.equals("getInteractionTarget")?site:null);
        var ui=proxy(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")?dialog:null);
        var clock=proxy(CampaignClockAPI.class,(n,a)->n.equals("getTimestamp")?1000L:null);
        var sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData"->save;case "getCampaignUI"->ui;case "getImportantPeople"->people;case "getEconomy"->economy;
            case "getClock"->clock;case "getMemoryWithoutUpdate"->memory;default->null;});Global.setSector(sector);
        var mission=new SurplusShipHull();mission.setMissionId("sShip");mission.setRepPersonChangesVeryLow();mission.setRepFactionChangesTiny();
        var hub=new BaseMissionHub(person);memory.set(BaseMissionHub.KEY,hub);memory.set("$sShip_ref",mission);mission.setHub(hub);
        mission.setCreator(proxy(HubMissionCreator.class,(n,a)->switch(n){case "getSpecId"->"sShip";case "getAcceptedTimeoutDuration"->50f;default->null;}));
        hub.getOfferedMissions().add(mission);
        var hull=proxy(ShipHullSpecAPI.class,(n,a)->n.equals("getHullId")?"wolf":n.startsWith("getHullName")?"Wolf":null);
        var variant=proxy(ShipVariantAPI.class,(n,a)->switch(n){case "getSMods"->new LinkedHashSet<>();case "getHullMods"->Set.of();
            case "getNonBuiltInWeaponSlots","getWeaponGroups","getWings"->List.of();case "getHullSpec"->hull;default->null;});
        var status=proxy(FleetMemberStatusAPI.class,(n,a)->n.equals("getHullFraction")?.78f:null);
        var tracker=proxy(RepairTrackerAPI.class,(n,a)->n.equals("getBaseCR") || n.equals("getCR")?.67f:null);
        var member=proxy(FleetMemberAPI.class,(n,a)->switch(n){case "getId"->"the-original-hull";case "getShipName"->"Certainty";
            case "getHullSpec"->hull;case "getVariant"->variant;case "getStatus"->status;case "getRepairTracker"->tracker;default->null;});
        var mf=SurplusShipHull.class.getDeclaredField("member");mf.setAccessible(true);mf.set(mission,member);
        var price=SurplusShipHull.class.getDeclaredField("price");price.setAccessible(true);price.setInt(mission,100);
        var room=Map.of("H","H","A","A","B","B","C","C");var tx=new CareerTransfers(save,"H");var orders=new CareerOrders(save,tx);
        var shop=new CareerContactHulls(sector,"H",orders,tx,(p,m)->true,()->room);
        var offered=shop.cards("H").get(0);assertEquals(4,offered.choices().size());
        assertTrue(shop.execute("H",offered,"FOR."+CareerBoard.hash("C")).contains("保留"));
        assertTrue(shop.locked(mission));assertTrue(shop.cards("H").isEmpty());
        var order=orders.orders().get(0);assertEquals(Map.of("C",1),order.allocations());
        var receipts=CareerBoard.table(save,"contactHullReceipts");String originalReceipt=receipts.remove(order.id());
        hub.getOfferedMissions().remove(mission);
        assertDoesNotThrow(shop::advance);
        assertThrows(CareerOrders.UncertainPurchase.class,()->shop.purchase(order));
        receipts.put(order.id(),"{broken");
        assertDoesNotThrow(shop::advance);
        assertThrows(CareerOrders.UncertainPurchase.class,()->shop.purchase(order));
        receipts.put(order.id(),originalReceipt);hub.getOfferedMissions().add(mission);
        for(String id:room.keySet())assertTrue(orders.pledge(orders.get(order.id()),id,25));
        var yard=new NativeCareerYard(sector,"H",orders,()->room);yard.attach(shop);orders.advance(1,yard);
        for(String id:room.keySet())for(var debit:tx.pending(id))tx.acknowledge(id,debit.id(),"APPLIED");
        orders.advance(2,yard);assertFalse(hub.getOfferedMissions().contains(mission));assertNotNull(mission.getCurrentStage());
        orders=new CareerOrders(save,tx);orders.advance(3,yard);orders.collect(orders.get(order.id()),"B");orders.collect(orders.get(order.id()),"C");
        orders.advance(4,yard);var delivery=tx.pending("C").stream().filter(e->e.kind().equals("SHIP")).findFirst().orElseThrow();
        assertEquals("the-original-hull",delivery.item());assertEquals(coop.rewards.CoopSharedRewardService.encodeCareerShip(member),delivery.payload());
        tx.acknowledge("C",delivery.id(),"APPLIED");orders.advance(5,yard);shop.advance();
        assertFalse(shop.locked(mission));assertEquals("已交付",orders.get(order.id()).state());assertTrue(tx.pending("C").isEmpty());
    }
}
