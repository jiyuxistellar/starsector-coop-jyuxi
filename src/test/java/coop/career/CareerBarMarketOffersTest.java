package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.impl.campaign.missions.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.loading.BarEventSpec;
import coop.campaign.CoopBarAcceptanceWatcher;
import coop.campaign.CoopStoryChainGate;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;

import java.util.*;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerBarMarketOffersTest {
    private static final Map<String,String> ROOM=Map.of("H","Host","A","A","B","B","C","C");
    private static final long SEED=201791239L;
    final SectorAPI prior=Global.getSector();
    final SettingsAPI settings=Global.getSettings();
    final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();
    @AfterEach void restore(){
        CoopGuestMirrorHandle.clear(); Global.setSector(prior); Global.setSettings(settings); Global.setFactory(factory);
    }

    @TestFactory Stream<DynamicTest> authenticBarProductionBelongsToOneOrderAcrossFourSeats() {
        return List.of("A","B","C").stream().map(actor -> DynamicTest.dynamicTest(actor,()->{
            var world=new Port("cpc");
            var other=actor.equals("C")?"A":"C";
            var report=Map.<String,Object>of("dockMarket","port","careerBarStock",
                    List.of("cpc",Long.toString(SEED), ContactProductionCrossTest.MIX.wire()));
            var shop=world.shop();
            shop.observe(actor,report);shop.observe(other,report);
            var card=shop.cards(actor).get(0);
            var competing=shop.cards(other).get(0);
            assertEquals("港口、酒馆或原生报价已变化",shop.execute(other,card,card.choices().get(0).id()));
            assertTrue(shop.execute(actor,card,choice(other)).contains("保留"));
            assertNull(world.event.getMission(),"leaving the bar cannot abort a pooled order");
            assertTrue(shop.cards(other).isEmpty());
            assertEquals("港口、酒馆或原生报价已变化",shop.execute(other,competing,choice(other)));
            assertEquals(1,world.orders.orders().size());
            var order=world.orders.orders().get(0);
            assertEquals(Map.of(other,1),order.allocations());
            var reloaded=world.shop();
            world.fund(order,reloaded);
            assertFalse(world.data.getEvents().contains(world.event));
            assertEquals(1,world.intel.size());
            assertSame(world.shipment,world.intel.get(0));
            assertEquals(1,world.shipment.acceptances);
            assertEquals(CustomProductionContract.Stage.WAITING,world.shipment.getCurrentStage());
            reloaded.production.purchase(world.orders.get(order.id()));
            assertEquals(1,world.shipment.acceptances);
            assertEquals(1,world.scripts.size());
        }));
    }

    @TestFactory Stream<DynamicTest> eachNativeHullRetainsItsMemberAndDoesNotConsumeTheWrongEvent() {
        return List.of("hmdf","sShip","hijack").stream().map(spec -> DynamicTest.dynamicTest(spec,()->{
            var world=new Port(spec);
            var m=world.hullMission();
            var shop=world.shop();
            var original=shop.cards("H").get(0);
            assertTrue(shop.execute("H",original,choice("C")).contains("保留"));
            var order=world.orders.orders().get(0);
            assertNull(world.event.getMission());
            world.dialog=null;
            var loaded=world.shop();
            world.fund(order,loaded);
            assertNotNull(m.getCurrentStage());
            assertFalse(world.data.getEvents().contains(world.event));
            world.orders.collect(world.orders.get(order.id()),"B");
            world.orders.collect(world.orders.get(order.id()),"C");
            world.orders.advance(7,world.yard(loaded));
            assertTrue(world.transfers.pending("B").stream().noneMatch(e->"SHIP".equals(e.kind())));
            var delivery=world.transfers.pending("C").stream().filter(e->"SHIP".equals(e.kind())).findFirst().orElseThrow();
            assertEquals("native-hull",delivery.item());
            assertEquals(coop.rewards.CoopSharedRewardService.encodeCareerShip(world.member),delivery.payload());
        }));
    }

    @TestFactory Stream<DynamicTest> eachOriginalHijackThresholdChecksTheOrganizerAndPreservesTheOneHull() {
        return List.of(10, 20, 50, 100).stream().flatMap(limit -> Stream.of(true, false).map(qualified ->
                DynamicTest.dynamicTest(limit + " marines, meets requirement " + qualified,
                        () -> verifyHijack(limit, qualified, false))));
    }

    @Test void aHijackOfferCannotCompleteAfterTheOriginalPortBecomesPlayerOwned() throws Exception {
        verifyHijack(50, true, true);
    }

    private void verifyHijack(int limit, boolean qualified, boolean capturedPort) throws Exception {
        var world = new Port("hijack");
        var mission = world.hullMission();
        NativeContactProductionLifecycleTest.field(HijackingMission.class, mission, "marines", limit);
        var shop = world.shop();
        var original = world.advertisement();
        shop.observe("A", original);
        shop.observe("B", original);
        var offer = shop.cards("A").get(0);
        assertTrue(shop.execute("A", offer, choice("C")).contains("保留"));
        assertTrue(shop.cards("B").isEmpty());
        var order = world.orders.orders().get(0);
        var organizer = new CareerAssetCheckpointTest.Assets("A", 512);
        var contributor = new CareerAssetCheckpointTest.Assets("B", 512);
        var recipient = new CareerAssetCheckpointTest.Assets("C", 100);
        organizer.marines = qualified ? limit : limit - 1;
        contributor.marines = limit + 100;
        assertTrue(world.orders.pledge(order, "A", 56));
        assertTrue(world.orders.pledge(world.orders.get(order.id()), "B", 72));
        world.orders.advance(2, world.yard(shop));
        settle(world.transfers, organizer, world.transfers.pending("A").get(0));
        settle(world.transfers, contributor, world.transfers.pending("B").get(0));
        var recipientMirror = CoopGuestMirrorHandle.current("C");
        CoopGuestMirrorHandle.clearIfSame("C", recipientMirror);
        world.dialog = null;

        var transfers = new CareerTransfers(world.save, "H");
        var orders = new CareerOrders(world.save, transfers);
        var restored = new CareerContactHulls(world.sector, "H", orders, transfers, (seat, market) -> "port".equals(market), () -> ROOM);
        var yard = new NativeCareerYard(world.sector, "H", orders, () -> ROOM);
        yard.attach(restored);
        orders.advance(3, yard);
        var proof = transfers.pending("A").get(0);
        assertEquals(limit, proof.quantity());
        assertEquals(CareerContactHulls.MARINE_PROOF, proof.kind());
        assertEquals("REFUSED", contributor.transfers.apply("B", proof, contributor.fleet));
        transfers.acknowledge("B", proof.id(), "APPLIED");
        orders.advance(4, yard);
        assertNull(mission.getCurrentStage());
        assertEquals(List.of(proof), transfers.pending("A"));
        String result = organizer.transfers.apply("A", proof, organizer.fleet);
        assertEquals(qualified ? "APPLIED" : "REFUSED", result);
        transfers.acknowledge("A", proof.id(), result);
        world.playerOwned = capturedPort;
        orders.advance(5, yard);
        orders.advance(6, yard);
        assertEquals(qualified ? limit : limit - 1, organizer.cargo.getMarines());
        assertEquals(limit + 100, contributor.cargo.getMarines());
        if (!qualified || capturedPort) {
            assertNull(mission.getCurrentStage());
            settle(transfers, organizer, transfers.pending("A").get(0));
            settle(transfers, contributor, transfers.pending("B").get(0));
            orders.advance(7, yard);
            restored.advance();
            assertEquals("已退款", orders.get(order.id()).state());
            assertEquals(512f, organizer.wallet.get());
            assertEquals(512f, contributor.wallet.get());
            assertTrue(transfers.pending("C").isEmpty());
        } else {
            assertNotNull(mission.getCurrentStage());
            assertTrue(world.intel.isEmpty());
            assertEquals(456f, organizer.wallet.get());
            assertEquals(440f, contributor.wallet.get());
            orders.collect(orders.get(order.id()), "B");
            assertTrue(transfers.pending("C").isEmpty());
            CoopGuestMirrorHandle.publish("C", recipientMirror);
            orders.collect(orders.get(order.id()), "C");
            orders.advance(7, yard);
            var delivery = transfers.pending("C").get(0);
            assertEquals(world.member.getId(), delivery.item());
            assertEquals(coop.rewards.CoopSharedRewardService.encodeCareerShip(world.member), delivery.payload());
            verifyShipDelivery(world.member, delivery, recipient, contributor);
            transfers.acknowledge("C", delivery.id(), "APPLIED");
            orders.advance(8, yard);
            assertEquals("已交付", orders.get(order.id()).state());
            assertTrue(transfers.pending("C").isEmpty());
            assertEquals(100f, recipient.wallet.get());
        }
        assertTrue(transfers.pending("H").isEmpty());
    }

    @Test void twoGuestsCompeteForTheSameNativeUsedFreighterAndOnlyThePurchaserReceivesIt() throws Exception {
        var world = new Port("hmdf");
        var mission = world.hullMission();
        var quote = new LinkedHashMap<String, Object>(Map.of("dockMarket", "port"));
        CareerBarMarketOffers.advertise(world.sector, quote);
        var shop = world.shop();
        shop.observe("A", quote);
        shop.observe("B", quote);
        var buyer = shop.cards("A").get(0);
        var rival = shop.cards("B").get(0);
        assertEquals(buyer.id(), rival.id());
        assertTrue(shop.execute("A", buyer, choice("A")).contains("保留"));
        assertTrue(shop.execute("B", rival, choice("B")).contains("报价已变化"));
        assertEquals(1, world.orders.orders().size());
        world.dialog = null;
        world.event.abortMission();
        assertNull(world.event.getMission());
        assertNull(mission.getCurrentStage());

        var transfers = new CareerTransfers(world.save, "H");
        var orders = new CareerOrders(world.save, transfers);
        var reloaded = new CareerContactHulls(world.sector, "H", orders, transfers, (actor, port) -> "port".equals(port), () -> ROOM);
        var yard = new NativeCareerYard(world.sector, "H", orders, () -> ROOM);
        yard.attach(reloaded);
        var order = orders.orders().get(0);
        assertTrue(orders.pledge(order, "A", order.price()));
        assertFalse(orders.pledge(orders.get(order.id()), "B", 1));
        orders.advance(2, yard);
        var buyerAssets = new CareerAssetCheckpointTest.Assets("A", 512);
        var rivalAssets = new CareerAssetCheckpointTest.Assets("B", 512);
        var payment = transfers.pending("A").get(0);
        assertEquals(-128, payment.quantity());
        assertEquals("REVIEW", rivalAssets.transfers.applyHosted("B", payment, ticket(transfers, payment), rivalAssets.fleet));
        settle(transfers, buyerAssets, payment);
        assertEquals(384f, buyerAssets.wallet.get());
        assertEquals(512f, rivalAssets.wallet.get());
        orders.advance(3, yard);
        orders.advance(4, yard);
        assertFalse(world.data.getEvents().contains(world.event));
        orders.collect(orders.get(order.id()), "B");
        orders.collect(orders.get(order.id()), "A");
        orders.advance(5, yard);
        assertTrue(transfers.pending("B").isEmpty());
        var delivery = transfers.pending("A").stream().filter(effect -> "SHIP".equals(effect.kind())).findFirst().orElseThrow();
        assertEquals(world.member.getId(), delivery.item());
        assertEquals(coop.rewards.CoopSharedRewardService.encodeCareerShip(world.member), delivery.payload());
        verifyShipDelivery(world.member, delivery, buyerAssets, rivalAssets);
        transfers.acknowledge("A", delivery.id(), "APPLIED");
        orders.advance(6, yard);
        assertEquals("APPLIED", orders.receipt(orders.get(order.id()), "A"));
    }

    @Test void reopeningTheSurplusOfferKeepsIdenticalHullsAndTheirPaymentsSeparate() throws Exception {
        var world=new Port("sShip");
        var first=world.hullMission();
        var secondShip=proxy(FleetMemberAPI.class,(n,a)->switch(n){
            case "getId" -> "second-native-hull";
            case "getShipName" -> world.member.getShipName();
            case "getHullSpec" -> world.member.getHullSpec();
            case "getVariant" -> world.member.getVariant();
            case "getStatus" -> world.member.getStatus();
            case "getRepairTracker" -> world.member.getRepairTracker();
            default -> null;
        });
        var secondEvent=new HubMissionBarEventWrapper("sShip");
        assertTrue(coop.campaign.CoopBarSync.writeEventSeed(secondEvent,SEED+1));
        world.data.addEvent(secondEvent);
        var second=world.hullMission(secondEvent,secondShip);
        var shop=world.shop();
        var firstVisit=world.advertisement();
        shop.observe("A",firstVisit);
        shop.observe("B",firstVisit);
        var aOffer=shop.cards("A").get(0);
        var bOldOffer=shop.cards("B").get(0);
        assertEquals(aOffer.id(),bOldOffer.id());
        assertTrue(shop.execute("A",aOffer,choice("A")).contains("保留"));
        assertTrue(shop.execute("B",bOldOffer,choice("B")).contains("报价已变化"));
        var firstOrder=world.orders.orders().get(0);

        var reopened=world.dialog;
        world.dialog=null;
        world.event.abortMission();
        assertNull(first.getCurrentStage());
        assertNull(second.getCurrentStage());
        world.shownEvent=secondEvent;
        world.dialog=reopened;
        var secondVisit=world.advertisement();
        assertEquals(CareerContactHulls.barQuote(first),CareerContactHulls.barQuote(second));
        shop.observe("B",secondVisit);
        var fresh=shop.cards("B").get(0);
        assertNotEquals(bOldOffer.id(),fresh.id());
        assertTrue(shop.execute("B",bOldOffer,choice("B")).contains("报价已变化"));
        assertTrue(shop.execute("B",fresh,choice("B")).contains("保留"));
        var secondOrder=world.orders.orders().stream().filter(o->o.creator().equals("B")).findFirst().orElseThrow();
        world.dialog=null;
        secondEvent.abortMission();

        assertTrue(world.orders.pledge(firstOrder,"A",128));
        assertTrue(world.orders.pledge(secondOrder,"B",128));
        world.orders.advance(2,world.yard(shop));
        var a=new CareerAssetCheckpointTest.Assets("A",512);
        var b=new CareerAssetCheckpointTest.Assets("B",512);
        var aDebit=world.transfers.pending("A").get(0);
        var bDebit=world.transfers.pending("B").get(0);
        assertNotEquals(aDebit.id(),bDebit.id());
        assertEquals("APPLIED",a.transfers.applyHosted("A",aDebit,ticket(world.transfers,aDebit),a.fleet));
        settle(world.transfers,b,bDebit);

        var ledger=new CareerTransfers(world.save,"H");
        var orders=new CareerOrders(world.save,ledger);
        var loaded=new CareerContactHulls(world.sector,"H",orders,ledger,(p,m)->"port".equals(m),()->ROOM);
        var yard=new NativeCareerYard(world.sector,"H",orders,()->ROOM);
        yard.attach(loaded);
        orders.advance(3,yard);
        assertNull(first.getCurrentStage());
        assertNotNull(second.getCurrentStage());
        var proof=CareerAssetCheckpoint.portableLedger(a.sector,"A");
        assertEquals(0,ledger.acceptCheckpoint("B",proof));
        assertEquals(1,ledger.acceptCheckpoint("A",proof));
        assertEquals(0,ledger.acceptCheckpoint("A",proof));
        orders.advance(4,yard);
        orders.advance(5,yard);
        assertNotNull(first.getCurrentStage());
        assertFalse(world.data.getEvents().contains(world.event));
        assertFalse(world.data.getEvents().contains(secondEvent));

        orders.collect(orders.get(firstOrder.id()),"B");
        orders.collect(orders.get(secondOrder.id()),"A");
        assertTrue(orders.get(firstOrder.id()).claims().isEmpty());
        assertTrue(orders.get(secondOrder.id()).claims().isEmpty());
        orders.collect(orders.get(firstOrder.id()),"A");
        orders.collect(orders.get(secondOrder.id()),"B");
        orders.advance(6,yard);
        var aDelivery=ledger.pending("A").stream().filter(e->e.kind().equals("SHIP")).findFirst().orElseThrow();
        var bDelivery=ledger.pending("B").stream().filter(e->e.kind().equals("SHIP")).findFirst().orElseThrow();
        assertEquals(world.member.getId(),aDelivery.item());
        assertEquals(secondShip.getId(),bDelivery.item());
        verifyShipDelivery(world.member,aDelivery,a,b);
        verifyShipDelivery(secondShip,bDelivery,b,a);
        ledger.acknowledge("A",aDelivery.id(),"APPLIED");
        ledger.acknowledge("B",bDelivery.id(),"APPLIED");
        orders.advance(7,yard);
        loaded.advance();
        assertEquals("已交付",orders.get(firstOrder.id()).state());
        assertEquals("已交付",orders.get(secondOrder.id()).state());
        assertEquals(384,a.wallet.get());
        assertEquals(384,b.wallet.get());
        for (var seat:ROOM.keySet()) assertFalse(ledger.pending(seat).stream().anyMatch(e->e.kind().equals("CREDITS")||e.kind().equals("SHIP")));
    }

    @Test void surplusAtASmallMilitaryMarketRefundsIfTheNativeMarketNoLongerQualifies() throws Exception {
        var world=new Port("sShip");
        world.marketSize=6;
        world.market.getMemoryWithoutUpdate().set("$military",true);
        var mission=world.hullMission();
        var shop=world.shop();
        var card=shop.cards("H").get(0);
        assertTrue(shop.execute("H",card,choice("C")).contains("保留"));
        var order=world.orders.orders().get(0);
        var a=new CareerAssetCheckpointTest.Assets("A",512);
        assertTrue(world.orders.pledge(order,"A",order.price()));
        var yard=world.yard(shop);
        world.orders.advance(2,yard);
        settle(world.transfers,a,world.transfers.pending("A").get(0));
        world.market.getMemoryWithoutUpdate().unset("$military");
        shop.advance();
        world.orders.advance(3,yard);
        var refund=world.transfers.pending("A").get(0);
        assertEquals(128,refund.quantity());
        settle(world.transfers,a,refund);
        world.orders.advance(4,yard);
        shop.advance();
        assertEquals(512,a.wallet.get());
        assertEquals("已退款",world.orders.get(order.id()).state());
        assertNull(mission.getCurrentStage());
        assertNull(CareerBarMarketOffers.reserved(world.sector,order.id()));
        assertTrue(world.transfers.pending("C").isEmpty());
        assertTrue(world.transfers.pending("H").isEmpty());
    }

    static void verifyShipDelivery(FleetMemberAPI original, CareerTransfers.Effect delivery,
                                   CareerAssetCheckpointTest.Assets recipient, CareerAssetCheckpointTest.Assets rival) {
        var hull = original.getHullSpec();
        var memberId = new java.util.concurrent.atomic.AtomicReference<String>();
        var hullFraction = new com.fs.starfarer.api.util.MutableValue();
        var readiness = new com.fs.starfarer.api.util.MutableValue();
        var status = proxy(FleetMemberStatusAPI.class, (method, args) -> switch (method) {
            case "getHullFraction" -> hullFraction.get();
            case "setHullFraction" -> { hullFraction.set(((Number) args[args.length - 1]).floatValue()); yield null; }
            default -> null;
        });
        var repairs = proxy(RepairTrackerAPI.class, (method, args) -> switch (method) {
            case "getCR", "getBaseCR" -> readiness.get();
            case "setCR" -> { readiness.set(((Number) args[0]).floatValue()); yield null; }
            default -> null;
        });
        var received = proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getId" -> memberId.get();
            case "setId" -> { memberId.set((String) args[0]); yield null; }
            case "getStatus" -> status;
            case "getVariant" -> emptyDeliveryVariant(hull);
            case "getRepairTracker" -> repairs;
            default -> null;
        });
        var settings=Global.getSettings();
        var factory=Global.getFactory();
        var oldRivalRoster=List.copyOf(rival.ships);
        try {
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "createEmptyVariant" -> emptyDeliveryVariant(hull);
                case "getHullSpec" -> hull;
                default -> null;
            }));
            Global.setFactory(proxy(com.fs.starfarer.api.FactoryAPI.class, (method, args) ->
                    "createFleetMember".equals(method) ? received : null));
            assertEquals("REFUSED", rival.transfers.apply(rival.owner, delivery, rival.fleet));
            assertEquals("APPLIED", recipient.transfers.apply(recipient.owner, delivery, recipient.fleet));
            assertEquals("APPLIED", new CareerTransfers(recipient.save, "local").apply(recipient.owner, delivery, recipient.fleet));
            assertEquals(List.of(received),recipient.ships.stream().filter(ship->original.getId().equals(ship.getId())).toList());
            assertEquals(original.getStatus().getHullFraction(),received.getStatus().getHullFraction());
            assertEquals(original.getRepairTracker().getCR(),received.getRepairTracker().getCR());
            assertEquals(oldRivalRoster,rival.ships);
        } finally {
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static ShipVariantAPI emptyDeliveryVariant(ShipHullSpecAPI hull) {
        return proxy(ShipVariantAPI.class, (method, args) -> switch (method) {
            case "clone" -> emptyDeliveryVariant(hull);
            case "getHullSpec" -> hull;
            case "getNonBuiltInWeaponSlots" -> List.of();
            case "getWeaponGroups" -> new ArrayList<>();
            default -> null;
        });
    }

    @Test void expiryRefundsThePaidShareAndFreesOnlyTheCorrespondingReservation()throws Exception {
        var world=new Port("sShip");
        var mission=world.hullMission();
        var shop=world.shop();
        var card=shop.cards("H").get(0);
        assertTrue(shop.execute("H",card,choice("C")).contains("保留"));
        var order=world.orders.orders().get(0);
        assertTrue(world.orders.pledge(order,"B",32));
        world.orders.advance(2,world.yard(shop));
        world.ack("B");
        world.data.getEvents().remove(world.event);
        shop.advance();
        world.orders.advance(3,world.yard(shop));
        var refund=world.transfers.pending("B").stream().filter(e->e.quantity()==32).findFirst().orElseThrow();
        assertEquals("CREDITS",refund.kind());
        world.ack("B");world.orders.advance(4,world.yard(shop));shop.advance();
        assertEquals("已退款",world.orders.get(order.id()).state());
        assertNull(mission.getCurrentStage());
        assertNull(CareerBarMarketOffers.reserved(world.sector,order.id()));
    }

    @Test void sameNativeCommodityQuoteSettlesOnceForItsBuyerAfterReloading() throws Exception {
        var world = new Port("cheapCom");
        var original = world.commodityOffer(CheapCommodityMission.Variation.LOCAL);
        var a = new CareerAssetCheckpointTest.Assets("A", 2400);
        var b = new CareerAssetCheckpointTest.Assets("B", 2400);
        var watcher = new CoopBarAcceptanceWatcher();
        assertTrue(watcher.poll().isEmpty());
        var shop = world.shop();
        var quote = CheapCommodityTrade.localQuote(original);
        var report = world.report(quote);
        shop.observe("A", report);
        shop.observe("B", report);
        var buyer = shop.cards("A").get(0);
        var competitor = shop.cards("B").get(0);
        assertEquals(List.of("BUY"), buyer.choices().stream().map(CareerBoard.Choice::id).toList());
        assertEquals("港口、酒馆或原生报价已变化", shop.execute("B", buyer, "BUY"));
        assertTrue(shop.execute("A", buyer, "BUY").contains("已保留"));
        assertEquals("港口、酒馆或原生报价已变化", shop.execute("B", competitor, "BUY"));
        assertNull(world.event.getMission());
        assertNull(original.getCurrentStage());
        assertTrue(world.transfers.pending("B").isEmpty());
        assertTrue(world.transfers.pending("H").isEmpty());
        world.dialog = null;
        world.event.abortMission();

        var hostAfterLoad = new CareerTransfers(world.save, "H");
        var reloadedShop = world.shop(hostAfterLoad);
        var debit = hostAfterLoad.pending("A").get(0);
        assertEquals(-quote.cost(), debit.quantity());
        assertEquals("REVIEW", b.transfers.applyHosted("B", debit, ticket(hostAfterLoad, debit), b.fleet));
        settle(hostAfterLoad, a, debit);
        reloadedShop.advance();
        assertNotNull(original.getCurrentStage());
        assertFalse(world.data.getEvents().contains(world.event));
        assertTrue(watcher.poll().isEmpty(), "brokered acceptance is not a second host mission claim");

        var hostAtReconnect = new CareerTransfers(world.save, "H");
        reloadedShop = world.shop(hostAtReconnect);
        var cargo = hostAtReconnect.pending("A").get(0);
        assertEquals("COMMODITY", cargo.kind());
        assertEquals(quote.goods(), cargo.item());
        assertEquals(quote.count(), cargo.quantity());
        settle(hostAtReconnect, a, cargo);
        reloadedShop.advance();
        assertEquals(2400 - quote.cost(), a.cargo.getCredits().get());
        assertEquals(quote.count(), a.cargo.getCommodityQuantity(quote.goods()));
        assertEquals(2400, b.cargo.getCredits().get());
        assertEquals(0, b.cargo.getCommodityQuantity(quote.goods()));
        assertTrue(hostAtReconnect.pending("A").stream().allMatch(effect -> CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())));
        assertFalse(hostAtReconnect.pending("A").isEmpty(), "the native relationship gain belongs to the buyer");
        assertTrue(hostAtReconnect.pending("B").isEmpty());
        assertTrue(reloadedShop.cards("A").isEmpty());
        world.data.addEvent(world.event);
        world.commodityOffer(CheapCommodityMission.Variation.LOCAL);
        reloadedShop.observe("A", report);
        reloadedShop.observe("B", report);
        assertTrue(reloadedShop.cards("A").isEmpty());
        assertTrue(reloadedShop.cards("B").isEmpty());
    }

    @Test void unpayableAndExpiredLocalCommodityOffersCannotAwardCargo() throws Exception {
        var world = new Port("cheapCom");
        var offer = world.commodityOffer(CheapCommodityMission.Variation.LOCAL);
        var quote = CheapCommodityTrade.localQuote(offer);
        var report = world.report(quote);
        var shop = world.shop();
        var a = new CareerAssetCheckpointTest.Assets("A", 50);
        var b = new CareerAssetCheckpointTest.Assets("B", 2000);
        shop.observe("A", world.report(new CheapCommodityTrade.Quote("fuel", quote.count(), 12)));
        assertFalse(shop.execute("A", shop.cards("A").get(0), "BUY").contains("已保留"));
        assertTrue(world.transfers.pending("A").isEmpty());

        shop.observe("A", report);
        assertTrue(shop.execute("A", shop.cards("A").get(0), "BUY").contains("已保留"));
        var debit = world.transfers.pending("A").get(0);
        assertEquals("REFUSED", a.transfers.applyHosted("A", debit, ticket(world.transfers, debit), a.fleet));
        world.transfers.acknowledge("A", debit.id(), "REFUSED");
        shop.advance();
        assertTrue(offer.isMissionCreationAborted());
        assertFalse(CheapCommodityTrade.roomBarPurchase(world.sector, world.event));

        var next = world.commodityOffer(CheapCommodityMission.Variation.LOCAL);
        shop.observe("B", report);
        assertTrue(shop.execute("B", shop.cards("B").get(0), "BUY").contains("已保留"));
        settle(world.transfers, b, world.transfers.pending("B").get(0));
        world.data.getEvents().remove(world.event);
        shop.advance();
        var restored = new CareerTransfers(world.save, "H");
        var refund = restored.pending("B").get(0);
        assertEquals(quote.cost(), refund.quantity());
        settle(restored, b, refund);
        world.shop(restored).advance();
        assertEquals(2000, b.cargo.getCredits().get());
        assertEquals(0, b.cargo.getCommodityQuantity(quote.goods()));
        assertTrue(restored.pending("B").isEmpty());
        assertNull(next.getCurrentStage());
    }

    @Test void disconnectedGuestStillRoutesTheNativeBarAcceptOptionToRejoin() throws Exception {
        var world = new Port("cheapCom");
        var local = ApiProxies.memory(new HashMap<>());
        local.set("$missionId", "cheapCom");
        var scopes = Map.of(MemKeys.LOCAL, local);
        var localOffer = world.commodityOffer(CheapCommodityMission.Variation.LOCAL);
        assertFalse(CoopCareerIntel.barHullCheckout(world.sector, world.dialog, scopes, "contact_acceptBar", false));
        world.sector.getMemoryWithoutUpdate().set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
        assertTrue(CoopCareerIntel.barHullCheckout(world.sector, world.dialog, scopes, "contact_acceptBar", false));
        assertTrue(CoopCareerIntel.barHullCheckout(world.sector, world.dialog, scopes, "contact_acceptBar", true));
        assertSame(localOffer, world.event.getMission());
        assertNull(localOffer.getCurrentStage());
        var remote = world.commodityOffer(CheapCommodityMission.Variation.REMOTE);
        assertTrue(CoopCareerIntel.barHullCheckout(world.sector, world.dialog, scopes, "contact_acceptBar", false));
        assertSame(remote, world.event.getMission());
        assertNull(remote.getCurrentStage());
    }

    private enum RemoteOutcome {
        SUCCESS, NEW_FACTION, SELLER_REMOVED, EXPIRED_IN_FLIGHT, EXPIRED_AFTER_COMMIT, REPLAY_NATIVE_FLAG, LEGACY_NATIVE_FLAG
    }

    @TestFactory Stream<DynamicTest> guestRemoteCommodityKeepsTheOriginalCargoAndDestinationAcrossReload() {
        return Arrays.stream(RemoteOutcome.values()).map(outcome -> DynamicTest.dynamicTest(outcome.name(), () -> {
            var world = new Port("cheapCom");
            var mission = world.commodityOffer(CheapCommodityMission.Variation.REMOTE);
            var report = world.remoteReport("destination");
            var shop = world.shop();
            shop.observe("A", report);
            assertEquals(1, shop.cards("A").size(), "the original REMOTE offer must reach the guest career page");
            shop.observe("A", world.remoteReport("false-destination"));
            assertFalse(shop.execute("A", shop.cards("A").get(0), "ACCEPT_REMOTE").contains("已接取"));
            shop.observe("A", report);
            shop.observe("B", report);
            var preview = shop.cards("A").get(0);
            var competing = shop.cards("B").get(0);
            assertTrue(preview.detail().contains("destination"));
            assertFalse(shop.execute("B", preview, "ACCEPT_REMOTE").contains("已接取"));
            assertTrue(shop.execute("A", preview, "ACCEPT_REMOTE").contains("已接取"));
            assertFalse(shop.execute("B", competing, "ACCEPT_REMOTE").contains("已接取"));
            assertSame(mission, world.intel.get(0));
            assertEquals(List.of(mission), world.scripts);
            assertFalse(world.data.getEvents().contains(world.event));
            assertEquals(CheapCommodityMission.Stage.TALK_TO_PERSON, mission.getCurrentStage());
            assertTrue(world.transfers.pending("A").isEmpty());

            var id = NativeCareerMissions.savedIdentity(world.sector, mission);
            var owners = CareerBoard.table(world.save, "owners");
            assertEquals("A", owners.get(id));
            assertEquals("A", CareerBoard.table(world.save, "personalNativeMissions").get(id));
            world.save.put(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            var stockDialog = proxy(InteractionDialogAPI.class, (m, a) -> m.equals("getInteractionTarget") ? world.destinationToken : null);
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(world.sector, stockDialog,
                    Map.of(MemKeys.LOCAL, world.sellerMemory), "cheapCom_pickup"));

            var intel = Map.<String,com.fs.starfarer.api.campaign.comm.IntelInfoPlugin>of(id, mission);
            var fields = world.fields(world.transfers);
            assertTrue(fields.choices(id, mission, "A", "A", null).isEmpty());
            world.arrive();
            assertTrue(fields.choices(id, mission, "A", "B", null).isEmpty());
            var pickup = fields.choices(id, mission, "A", "A", stockDialog).get(0);
            fields.execute(id, mission, "A", "B", pickup.id(), null);
            assertFalse(fields.pending(id));
            fields.execute(id, mission, "A", "A", pickup.id(), stockDialog);
            fields.reconcile(intel, owners, null);
            var buyer = new CareerAssetCheckpointTest.Assets("A", 2000);
            var debit = world.transfers.pending("A").get(0);
            assertEquals(-1170, debit.quantity());
            if (outcome != RemoteOutcome.EXPIRED_IN_FLIGHT) settle(world.transfers, buyer, debit);
            if (outcome == RemoteOutcome.NEW_FACTION || outcome == RemoteOutcome.SELLER_REMOVED) world.owningFaction = "hegemony";
            if (outcome == RemoteOutcome.SELLER_REMOVED) world.destinationPeople.clear();
            if (outcome == RemoteOutcome.EXPIRED_IN_FLIGHT) {
                mission.advance(61f);
                settle(world.transfers, buyer, debit);
            }
            if (outcome == RemoteOutcome.EXPIRED_AFTER_COMMIT || outcome == RemoteOutcome.REPLAY_NATIVE_FLAG
                    || outcome == RemoteOutcome.LEGACY_NATIVE_FLAG) {
                var payments = CareerBoard.table(world.save, "fieldContractPayments");
                var journal = coop.net.CoopJson.parseObject(payments.get(id));
                journal.put("phase", "APPLY");
                if (outcome == RemoteOutcome.LEGACY_NATIVE_FLAG) journal.remove("remote");
                payments.put(id, coop.compat.CoopNexCommandLedger.json(journal));
                if (outcome == RemoteOutcome.EXPIRED_AFTER_COMMIT) mission.advance(61f);
                else {
                    if (outcome != RemoteOutcome.LEGACY_NATIVE_FLAG)
                        world.sellerMemory.set("$coop_cheapCom_pickupReceipt", journal.get("transaction"));
                    world.sellerMemory.set("$cheapCom_completed", true);
                    world.leave();
                }
            }
            var restored = new CareerTransfers(world.save, "H");
            fields = world.fields(restored);
            fields.reconcile(intel, owners, null);
            fields.reconcile(intel, owners, null);
            boolean expired = outcome == RemoteOutcome.EXPIRED_IN_FLIGHT || outcome == RemoteOutcome.EXPIRED_AFTER_COMMIT;
            boolean refund = expired || outcome == RemoteOutcome.SELLER_REMOVED;
            var result = restored.pending("A");
            var asset = result.stream().filter(effect -> !effect.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).findFirst().orElseThrow();
            assertEquals(refund ? 1170 : 130, asset.quantity());
            assertEquals(refund ? "CREDITS" : "COMMODITY", asset.kind());
            assertEquals(outcome == RemoteOutcome.SELLER_REMOVED ? 1 : 3, result.size());
            var standings = result.stream().filter(effect -> CoopGuestMilitaryBountyStanding.KIND.equals(effect.kind())).toList();
            if (expired) assertTrue(standings.stream().allMatch(effect -> effect.id().endsWith(".2") || effect.id().endsWith(".3")));
            else assertTrue(standings.stream().allMatch(effect -> effect.id().endsWith(".0") || effect.id().endsWith(".1")));
            if (outcome == RemoteOutcome.LEGACY_NATIVE_FLAG) {
                assertEquals("APPLIED", new CareerTransfers(buyer.save, "local").apply("A", asset, buyer.fleet));
                assertEquals("APPLIED", new CareerTransfers(buyer.save, "local").apply("A", asset, buyer.fleet));
                restored.acknowledge("A", asset.id(), "APPLIED");
            } else settle(restored, buyer, asset);
            fields.reconcile(intel, owners, null);
            assertFalse(fields.pending(id));
            assertEquals(refund ? 2000 : 830, buyer.cargo.getCredits().get());
            assertEquals(refund ? 0 : 130, buyer.cargo.getCommodityQuantity("fuel"));
            assertEquals(expired ? CheapCommodityMission.Stage.FAILED
                    : refund ? CheapCommodityMission.Stage.TALK_TO_PERSON : CheapCommodityMission.Stage.COMPLETED, mission.getCurrentStage());
            assertTrue(restored.pending("B").isEmpty());
            assertTrue(restored.pending("H").isEmpty());
        }));
    }

    private static String ticket(CareerTransfers host, CareerTransfers.Effect effect) {
        return (String) host.transport(effect).get("assetAuthority");
    }

    static void settle(CareerTransfers host, CareerAssetCheckpointTest.Assets buyer, CareerTransfers.Effect effect) {
        var ticket = ticket(host, effect);
        assertNotNull(ticket);
        assertEquals("APPLIED", new CareerTransfers(buyer.save, "local").applyHosted(buyer.owner, effect, ticket, buyer.fleet));
        var proof = CareerAssetCheckpoint.portableLedger(buyer.sector, buyer.owner);
        assertEquals(0, host.acceptCheckpoint("other", proof));
        assertEquals(1, host.acceptCheckpoint(buyer.owner, proof));
        assertEquals(0, host.acceptCheckpoint(buyer.owner, proof));
        assertEquals("APPLIED", new CareerTransfers(buyer.save, "local").applyHosted(buyer.owner, effect, ticket, buyer.fleet));
    }

    private static String choice(String seat){return "FOR."+CareerBoard.hash(seat);}

    private static final class Port {
        final Map<String,Object> save=new HashMap<>();
        final CareerTransfers transfers=new CareerTransfers(save,"H");
        final CareerOrders orders=new CareerOrders(save,transfers);
        final List<Object> intel=new ArrayList<>(),scripts=new ArrayList<>();
        final String spec;
        final MarketAPI market;
        final MarketAPI destination;
        final PersonAPI seller;
        final SectorEntityToken destinationToken;
        final MemoryAPI sellerMemory=ApiProxies.memory(new HashMap<>());
        final List<PersonAPI> destinationPeople=new ArrayList<>();
        final Vector2f shipLocation=new Vector2f(44,3);
        boolean atDestination;
        String owningFaction="independent";
        final PersonAPI person;
        final SectorAPI sector;
        final PortsideBarData data;
        final HubMissionBarEventWrapper event;
        HubMissionBarEventWrapper shownEvent;
        int marketSize=7;
        boolean playerOwned;
        final FleetMemberAPI member;
        InteractionDialogAPI dialog;
        TestProduction shipment;

        Port(String spec)throws Exception{
            this.spec=spec;
            Global.setFactory(CareerEngineFixture.factory());
            var memory=ApiProxies.memory(new HashMap<>());
            var at=new Vector2f(44,3);
            var location=proxy(LocationAPI.class,(n,a)->n.equals("getFleets")?List.of():null);
            var token=proxy(SectorEntityToken.class,(n,a)->switch(n){
                case "getActivePerson"->this.person();case "getMarket"->this.port();case "getLocation"->at;
                case "getContainingLocation"->location;case "getMemoryWithoutUpdate"->memory;default->null;});
            market=proxy(MarketAPI.class,(n,a)->switch(n){
                case "getId"->"port";case "isInEconomy"->true;case "getPrimaryEntity"->token;
                case "getContainingLocation"->location;case "getSize"->marketSize;
                case "isPlayerOwned"->playerOwned;
                case "getMemoryWithoutUpdate"->memory;default->null;});
            var faction=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"independent":null);
            destinationToken=proxy(SectorEntityToken.class,(n,a)->switch(n) {
                case "getMarket"->destination(); case "getActivePerson"->seller();
                case "getLocation"->new Vector2f(655,3); case "getContainingLocation"->location;
                case "getMemoryWithoutUpdate"->sellerMemory; case "isAlive"->true; default->null;
            });
            destination=proxy(MarketAPI.class,(n,a)->switch(n) {
                case "getId"->"destination"; case "isInEconomy"->true; case "getPrimaryEntity"->destinationToken;
                case "getPeopleCopy"->new ArrayList<>(destinationPeople); case "getFactionId"->owningFaction;
                case "getContainingLocation"->location; default->null;
            });
            seller=proxy(PersonAPI.class,(n,a)->switch(n) {
                case "getId"->"native-remote-seller"; case "getMarket"->destination; case "getFaction"->faction;
                case "getName"->new FullName("Remote","Trader",FullName.Gender.FEMALE);
                case "getMemoryWithoutUpdate"->sellerMemory; default->null;
            });
            destinationPeople.add(seller);
            person=proxy(PersonAPI.class,(n,a)->switch(n){
                case "getId"->"native-bar-seller";case "getMarket"->market;case "getFaction"->faction;
                case "getName"->new FullName("Native","Seller",FullName.Gender.FEMALE);
                case "getGender"->FullName.Gender.FEMALE;case "getMemoryWithoutUpdate"->memory;default->null;});
            var wallet=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                case "getLocation"->shipLocation;case "getContainingLocation"->location;case "isAlive"->true;
                case "getCargo"->throw new AssertionError("native acceptance must not debit the room host");
                default->null;});
            for(String guest:List.of("A","B","C"))CoopGuestMirrorHandle.publish(guest,wallet);
            var counts=new HashMap<String,Integer>();
            FactionProductionAPI[] plan=new FactionProductionAPI[1];
            plan[0]=proxy(FactionProductionAPI.class,(n,a)->switch(n){
                case "clone"->plan[0];case "clear"->{counts.clear();yield null;}
                case "addItem"->{counts.put((String)a[1],(Integer)a[2]);yield true;}
                case "getCount"->counts.getOrDefault((String)a[1],0);case "getTotalCurrentCost"->counts.size()==2?400:0;default->null;});
            var facilities=proxy(FactionAPI.class,(n,a)->n.equals("getProduction")?plan[0]:null);
            var clock=proxy(CampaignClockAPI.class,(n,a)->switch(n) {
                case "getTimestamp"->100L; case "convertToDays"->a[0]; default->null;
            });
            var economy=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket") ? switch((String)a[0]) {
                case "port"->market;case "destination"->destination;default->null;
            } : null);
            var ui=proxy(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")?dialog:null);
            var manager=proxy(IntelManagerAPI.class,(n,a)->switch(n) {
                case "addIntel"->{intel.add(a[0]);yield null;}
                case "hasIntel"->intel.contains(a[0]);
                case "getIntel"->List.copyOf(intel); default->null;
            });
            sector=proxy(SectorAPI.class,(n,a)->switch(n){
                case "getPersistentData"->save;case "getMemoryWithoutUpdate"->memory;case "getEconomy"->economy;
                case "getPlayerFleet"->wallet;case "getPlayerFaction"->facilities;case "getClock"->clock;case "getCampaignUI"->ui;
                case "getIntelManager"->manager;case "addScript"->{scripts.add(a[0]);yield null;}
                case "getScripts"->List.copyOf(scripts);
                case "adjustPlayerReputation"->throw new AssertionError("the room host must not receive guest standing");
                default->null;});
            Global.setSector(sector);
            var nativeSpec=new BarEventSpec(new JSONObject().put("bar event id",spec).put("plugin","test")){
                @Override public HubMissionWithBarEvent createMission(){return shipment=new TestProduction(person);}
            };
            Global.setSettings(proxy(SettingsAPI.class,(n,a)->switch(n){
                case "getBarEventSpec"->nativeSpec;case "getAllBarEventSpecs"->List.of();case "getColor"->java.awt.Color.WHITE;default->null;}));
            new BarEventManager();data=new PortsideBarData();event=new HubMissionBarEventWrapper(spec);
            assertTrue(coop.campaign.CoopBarSync.writeEventSeed(event,SEED));
            data.addEvent(event);
            shownEvent=event;
            var hull=proxy(ShipHullSpecAPI.class,(n,a)->n.equals("getHullId")?"wolf":n.startsWith("getHullName")?"Wolf":null);
            var variant=proxy(ShipVariantAPI.class,(n,a)->switch(n){
                case "getSMods"->new LinkedHashSet<String>();case "getHullMods"->Set.of();
                case "getWings","getWeaponGroups","getNonBuiltInWeaponSlots"->List.of();
                default->null;});
            var health=proxy(FleetMemberStatusAPI.class,(n,a)->n.equals("getHullFraction")?.7f:null);
            var readiness=proxy(RepairTrackerAPI.class,(n,a)->n.equals("getCR")||n.equals("getBaseCR")?.64f:null);
            member=proxy(FleetMemberAPI.class,(n,a)->switch(n){
                case "getId"->"native-hull";case "getHullSpec"->hull;case "getVariant"->variant;
                case "getShipName"->"Reserve";case "getStatus"->health;case "getRepairTracker"->readiness;default->null;});
            memory.set("$BarCMD",new BarCMD(){
                @Override public HubMissionBarEventWrapper getWrapperFor(String id){return spec.equals(id)?shownEvent:null;}
            });
            var local=proxy(MemoryAPI.class,(n,a)->n.equals("getString")?spec:null);
            var plugin=proxy(InteractionDialogPlugin.class,(n,a)->n.equals("getMemoryMap")?Map.of(MemKeys.LOCAL,local):null);
            dialog=proxy(InteractionDialogAPI.class,(n,a)->switch(n){
                case "getInteractionTarget"->token;case "getPlugin"->plugin;default->null;});
        }
        private PersonAPI person(){return person;}
        private MarketAPI port(){return market;}
        private MarketAPI destination(){return destination;}
        private PersonAPI seller(){return seller;}
        CareerContactHulls shop(){return shop(transfers);}
        CareerContactHulls shop(CareerTransfers ledger){
            return new CareerContactHulls(sector,"H",orders,ledger,(actor,port)->"port".equals(port),()->ROOM);
        }
        Map<String,Object> advertisement(){
            var result=new LinkedHashMap<String,Object>(Map.of("dockMarket","port"));
            CareerBarMarketOffers.advertise(sector,result);
            return result;
        }
        Map<String, Object> report(CheapCommodityTrade.Quote quote) {
            return Map.of("dockMarket", "port", "careerBarStock", List.of("cheapCom", Long.toString(SEED), quote.wire()));
        }
        Map<String, Object> remoteReport(String port) {
            var quote = new CheapCommodityTrade.Quote("fuel", 130, 1170);
            return Map.of("dockMarket", "port", "careerBarStock", List.of("cheapCom", Long.toString(SEED),
                    coop.compat.CoopNexCommandLedger.json(List.of(quote.wire(), port))));
        }
        void arrive() { shipLocation.set(655, 3); atDestination = true; }
        void leave() { shipLocation.set(44, 3); atDestination = false; }
        NativeFieldContracts fields(CareerTransfers ledger) {
            return new NativeFieldContracts(sector, "H", ledger, CoopGuestMirrorHandle::current,
                    (actor, port) -> atDestination && "destination".equals(port));
        }
        CheapCommodityMission commodityOffer(CheapCommodityMission.Variation variation) throws Exception {
            var mission = new CheapCommodityMission();
            mission.setMissionId("cheapCom");
            mission.setRepFactionChangesVeryLow();
            mission.setRepPersonChangesMedium();
            FourPlayerFieldReviewTest.field(mission, "personOverride", person);
            FourPlayerFieldReviewTest.field(mission, "isBarEvent", true);
            NativeContactProductionLifecycleTest.field(CheapCommodityMission.class, mission, "variation", variation);
            NativeContactProductionLifecycleTest.field(CheapCommodityMission.class, mission, "commodityId", "fuel");
            NativeContactProductionLifecycleTest.field(CheapCommodityMission.class, mission, "quantity", 130);
            NativeContactProductionLifecycleTest.field(CheapCommodityMission.class, mission, "pricePerUnit", 9);
            if (variation == CheapCommodityMission.Variation.REMOTE) {
                NativeContactProductionLifecycleTest.field(CheapCommodityMission.class, mission, "remoteMarket", destination);
                NativeContactProductionLifecycleTest.field(CheapCommodityMission.class, mission, "remoteContact", seller);
                mission.setStartingStage(CheapCommodityMission.Stage.TALK_TO_PERSON);
                mission.setSuccessStage(CheapCommodityMission.Stage.COMPLETED);
                mission.setFailureStage(CheapCommodityMission.Stage.FAILED);
                mission.setTimeLimit(CheapCommodityMission.Stage.FAILED, 60f, null);
                mission.makeImportant(seller, "$cheapCom_hasCommodity", CheapCommodityMission.Stage.TALK_TO_PERSON);
                mission.setStageOnMemoryFlag(CheapCommodityMission.Stage.COMPLETED, seller, "$cheapCom_completed");
                sellerMemory.set("$cheapCom_ref", mission);
            }
            NativeContactProductionLifecycleTest.field(HubMissionBarEventWrapper.class, event, "mission", mission);
            return mission;
        }
        NativeCareerYard yard(CareerContactHulls shop){var yard=new NativeCareerYard(sector,"H",orders,()->ROOM);yard.attach(shop);return yard;}
        void ack(String actor){for(var effect:transfers.pending(actor))transfers.acknowledge(actor,effect.id(),"APPLIED");}
        void fund(CareerOrders.Order original,CareerContactHulls shop){
            for(String actor:ROOM.keySet())assertTrue(orders.pledge(orders.get(original.id()),actor,original.price()/4));
            var yard=yard(shop);orders.advance(2,yard);ROOM.keySet().forEach(this::ack);
            orders.advance(3,yard);ROOM.keySet().forEach(this::ack);
            orders.advance(4,yard);orders.advance(5,yard);
        }
        BaseHubMission hullMission()throws Exception{
            return hullMission(event,member);
        }
        BaseHubMission hullMission(HubMissionBarEventWrapper wrapper,FleetMemberAPI ship)throws Exception{
            BaseHubMission m=switch(spec){case "hmdf"->new HandMeDownFreighter();case "hijack"->new HijackingMission();default->new SurplusShipHull();};
            m.setMissionId(spec);m.setRepFactionChangesTiny();m.setRepPersonChangesVeryLow();
            FourPlayerFieldReviewTest.field(m,"personOverride",person);
            FourPlayerFieldReviewTest.field(m,"isBarEvent",true);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"member",ship);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"price",128);
            if(m instanceof HijackingMission)NativeContactProductionLifecycleTest.field(m.getClass(),m,"marines",50);
            NativeContactProductionLifecycleTest.field(HubMissionBarEventWrapper.class,wrapper,"mission",m);
            return m;
        }
    }

    private static final class TestProduction extends CustomProductionContract implements ContactProduction.Stock {
        private final PersonAPI supplier;
        private ContactProduction.Selection chosen;
        private String order;
        int acceptances;
        TestProduction(PersonAPI supplier){this.supplier=supplier;}
        @Override public boolean shouldShowAtMarket(MarketAPI market){return market==supplier.getMarket();}
        @Override protected boolean create(MarketAPI at,boolean bar){
            try { FourPlayerFieldReviewTest.field(this,"personOverride",supplier); }
            catch (Exception error) { throw new AssertionError(error); }
            market=at;setStartingStage(Stage.WAITING);setRepFactionChangesTiny();setRepPersonChangesVeryLow();return true;
        }
        @Override public void acceptImpl(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes){acceptances++;}
        @Override public ContactProduction.Selection selected(){return chosen;}
        @Override public boolean acceptsPersonal(){return false;}
        @Override public int capacity(){return 500;}
        @Override public float multiplier(){return 1f;}
        @Override public boolean knows(ContactProduction.Product p){return true;}
        @Override public void build(FactionProductionAPI plan,boolean personal){chosen=ContactProductionCrossTest.MIX;data=ContactProductionCrossTest.output(3,2);}
        @Override public ProductionData output(){return data;}
        @Override public void escrow(String order){this.order=order;}
        @Override public String escrow(){return order;}
    }
}
