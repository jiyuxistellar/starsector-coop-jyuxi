package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponSize;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.missions.remnant.OmegaWeapons;
import exerelin.campaign.intel.missions.remnant.RemnantSurplusShipHull;
import exerelin.campaign.intel.missions.remnant.SellAICore;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexContactPurchaseTest {
    @Test void eitherOriginalRemnantContactCanSellAnExactOneOrThreeWeaponBasket() throws Exception {
        try (var scene=new Scene()) {
            for (String actor:List.of("A","B")) {
                String other="A".equals(actor)?"B":"A";
                var seller="A".equals(actor)?scene.world.dissonant():scene.extraContact();
                var mission=scene.nativeOffer(seller,"nex_omegaWep",new OmegaWeapons());
                @SuppressWarnings("unchecked")
                var weapons=(List<String>)NexMissionSite.WEAPONS.get(mission);
                assertEquals(3,weapons.size());
                var shop=scene.shop();
                var message=scene.visit(seller,"nex_omegaWep","",weapons);
                shop.contact(actor,message);
                shop.contact(other,message);
                var quote=proposal(shop,actor);
                var stale=proposal(shop,other);
                assertEquals(7,quote.choices().size());
                assertFalse(shop.execute(actor,quote,"buy.0.0").contains("已登记"));
                int mask="A".equals(actor)?1:7;
                var selected=mask==1?List.of(weapons.get(0)):List.copyOf(weapons);
                int price=(int)(selected.stream().map(scene.world.weaponSpecs::get).mapToDouble(WeaponSpecAPI::getBaseValue).sum()*OmegaWeapons.COST_MULT);
                if (mask==1) {
                    assertTrue(shop.execute(actor,quote,"buy.1."+price).contains("已登记"));
                    shop.advance();
                    scene.local(actor).apply(scene.book,scene.book.pending(actor).get(0));
                    shop=scene.shop();
                    shop.advance();
                    var refund=scene.book.pending(actor).get(0);
                    assertEquals(price,refund.quantity());
                    scene.local(actor).apply(scene.book,refund);
                    shop.advance();
                    assertNull(mission.getCurrentStage());
                    assertEquals(200000,scene.local(actor).credits.get());
                    shop.contact(actor,message);
                    shop.contact(other,message);
                    quote=proposal(shop,actor);
                    stale=proposal(shop,other);
                }
                assertTrue(shop.execute(actor,quote,"buy."+mask+"."+price).contains("已登记"));
                assertFalse(shop.execute(other,stale,stale.choices().get(0).id()).contains("已登记"));
                shop.advance();
                var debit=scene.book.pending(actor).get(0);
                assertEquals(-price,debit.quantity());
                scene.local(actor).apply(scene.book,debit);
                shop.advance();
                assertNotNull(mission.getCurrentStage());
                var reopened=scene.shop();
                reopened.advance();
                assertEquals(selected.stream().sorted().toList(),scene.book.pending(actor).stream().map(CareerTransfers.Effect::item).sorted().toList());
                for (var item:scene.book.pending(actor)) scene.local(actor).apply(scene.book,item);
                reopened.advance();
                reopened.advance();
                assertEquals(200000-price,scene.local(actor).credits.get());
                assertEquals(selected.size(),scene.local(actor).weapons.size());
                for (var weapon:selected) assertEquals(1,scene.local(actor).weapons.get(weapon));
                assertTrue(scene.book.pending(other).isEmpty());
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"COOPERATIVE,alpha_core", "WELCOMING,beta_core", "FRIENDLY,beta_core+gamma_core"})
    void nativeCorePriceRefundAndExactCoreDeliveryAreBoundToTheActualBuyer(RepLevel relationship,String kinds) throws Exception {
        try (var scene=new Scene()) {
            scene.world.quoteStanding=relationship;
            var seller=scene.world.dissonant();
            var mission=scene.nativeOffer(seller,"nex_sellAICore",new SellAICore());
            var terms=NexCoreSale.read(mission);
            assertNotNull(terms);
            assertEquals(List.of(kinds.split("\\+")),terms.items());
            var message=scene.visit(seller,"nex_sellAICore",terms.fingerprint(),List.of());
            var shop=scene.shop();
            shop.contact("A",message);
            var original=proposal(shop,"A");
            assertTrue(shop.execute("A",original,"cores."+terms.fingerprint()).contains("已按"));
            shop=scene.shop();
            shop.advance();
            assertTrue(scene.book.pending("A").isEmpty());
            assertNull(mission.getCurrentStage());

            shop.contact("A",message);
            assertTrue(shop.execute("A",proposal(shop,"A"),"cores."+terms.fingerprint()).contains("已按"));
            shop.advance();
            var debit=scene.book.pending("A").get(0);
            assertEquals(-terms.credits(),debit.quantity());
            scene.a.apply(scene.book,debit);
            assertEquals(200000-terms.credits(),scene.a.credits.get());
            shop=scene.shop();
            shop.advance();
            var refund=scene.book.pending("A").get(0);
            assertEquals(terms.credits(),refund.quantity());
            scene.a.apply(scene.book,refund);
            shop.advance();
            assertEquals(200000,scene.a.credits.get());
            assertNull(mission.getCurrentStage());

            shop.contact("A",message);
            shop.contact("B",message);
            var stale=proposal(shop,"A");
            assertTrue(shop.execute("B",proposal(shop,"B"),"cores."+terms.fingerprint()).contains("已按"));
            assertFalse(shop.execute("A",stale,"cores."+terms.fingerprint()).contains("已按"));
            shop.advance();
            scene.b.apply(scene.book,scene.book.pending("B").get(0));
            shop.advance();
            assertNotNull(mission.getCurrentStage());
            var resumed=scene.shop();
            resumed.advance();
            for (var item:scene.book.pending("B")) scene.b.apply(scene.book,item);
            resumed.advance();
            resumed.advance();
            assertEquals(200000-terms.credits(),scene.b.credits.get());
            assertEquals(terms.quantities().keySet(),scene.b.commodities.keySet());
            for (var type:terms.items()) assertEquals(1f,scene.b.commodities.get(type));
            assertTrue(scene.a.commodities.isEmpty());
            assertTrue(scene.book.pending("H").isEmpty());
        }
    }

    @Test void separateOriginalSurplusHullsSurviveCompetingOrdersAndAnUnconfirmedDebit() throws Exception {
        try (var scene=new Scene()) {
            var sellerA=scene.world.dissonant();
            var sellerB=scene.extraContact();
            var hullA=scene.surplusHull("glimmer-original-A");
            var hullB=scene.surplusHull("glimmer-original-B");
            var first=scene.surplus(sellerA,hullA);
            var second=scene.surplus(sellerB,hullB);
            var orders=new CareerOrders(scene.world.save,scene.book);
            var shop=scene.hullShop(scene.book,orders);
            var visitA=hullVisit(sellerA);
            shop.observe("A",visitA);
            shop.observe("B",visitA);
            var quoteA=hullQuote(shop,"A");
            var stale=hullQuote(shop,"B");
            assertEquals(quoteA.id(),stale.id());
            assertTrue(shop.execute("A",quoteA,recipient("A")).contains("已保留"));
            assertFalse(shop.execute("B",stale,recipient("B")).contains("已保留"));
            shop.observe("B",hullVisit(sellerB));
            var quoteB=hullQuote(shop,"B");
            assertNotEquals(quoteA.id(),quoteB.id());
            assertFalse(shop.execute("B",stale,recipient("B")).contains("已保留"));
            assertTrue(shop.execute("B",quoteB,recipient("B")).contains("已保留"));
            var aOrder=orderBy(orders,"A");
            var bOrder=orderBy(orders,"B");
            assertEquals(20000,aOrder.price());
            assertEquals(aOrder.price(),bOrder.price());
            assertTrue(orders.pledge(aOrder,"A",aOrder.price()));
            assertTrue(orders.pledge(bOrder,"B",bOrder.price()));
            orders.advance(2,scene.yard(orders,shop));
            var a=new CareerAssetCheckpointTest.Assets("A",50000);
            var b=new CareerAssetCheckpointTest.Assets("B",50000);
            var aDebit=scene.book.pending("A").get(0);
            assertEquals("APPLIED",a.transfers.applyHosted("A",aDebit,(String)scene.book.transport(aDebit).get("assetAuthority"),a.fleet));
            CareerBarMarketOffersTest.settle(scene.book,b,scene.book.pending("B").get(0));
            var ledger=scene.world.book();
            var restored=new CareerOrders(scene.world.save,ledger);
            var reopened=scene.hullShop(ledger,restored);
            var yard=scene.yard(restored,reopened);
            restored.advance(3,yard);
            assertNull(first.getCurrentStage());
            assertNotNull(second.getCurrentStage());
            var proof=CareerAssetCheckpoint.portableLedger(a.sector,"A");
            assertEquals(0,ledger.acceptCheckpoint("B",proof));
            assertEquals(1,ledger.acceptCheckpoint("A",proof));
            restored.advance(4,yard);
            restored.advance(5,yard);
            assertNotNull(first.getCurrentStage());
            restored.collect(restored.get(aOrder.id()),"B");
            restored.collect(restored.get(bOrder.id()),"A");
            assertTrue(restored.get(aOrder.id()).claims().isEmpty());
            assertTrue(restored.get(bOrder.id()).claims().isEmpty());
            restored.collect(restored.get(aOrder.id()),"A");
            restored.collect(restored.get(bOrder.id()),"B");
            restored.advance(6,yard);
            var aDelivery=ledger.pending("A").stream().filter(e->"SHIP".equals(e.kind())).findFirst().orElseThrow();
            var bDelivery=ledger.pending("B").stream().filter(e->"SHIP".equals(e.kind())).findFirst().orElseThrow();
            assertEquals(hullA.getId(),aDelivery.item());
            assertEquals(hullB.getId(),bDelivery.item());
            CareerBarMarketOffersTest.verifyShipDelivery(hullA,aDelivery,a,b);
            CareerBarMarketOffersTest.verifyShipDelivery(hullB,bDelivery,b,a);
            ledger.acknowledge("A",aDelivery.id(),"APPLIED");
            ledger.acknowledge("B",bDelivery.id(),"APPLIED");
            restored.advance(7,yard);
            assertEquals("已交付",restored.get(aOrder.id()).state());
            assertEquals("已交付",restored.get(bOrder.id()).state());
            assertEquals(30000,a.wallet.get());
            assertEquals(30000,b.wallet.get());
        }
    }

    @Test void aRemovedOriginalSurplusSellerCannotFinishAPaidOrder() throws Exception {
        try (var scene=new Scene()) {
            var seller=scene.extraContact();
            var mission=scene.surplus(seller,scene.surplusHull("glimmer-withdrawn"));
            var orders=new CareerOrders(scene.world.save,scene.book);
            var shop=scene.hullShop(scene.book,orders);
            var yard=scene.yard(orders,shop);
            shop.observe("A",hullVisit(seller));
            assertTrue(shop.execute("A",hullQuote(shop,"A"),recipient("A")).contains("已保留"));
            var order=orderBy(orders,"A");
            assertTrue(orders.pledge(order,"A",order.price()));
            orders.advance(2,yard);
            var buyer=new CareerAssetCheckpointTest.Assets("A",50000);
            var originalFleet=List.copyOf(buyer.ships);
            CareerBarMarketOffersTest.settle(scene.book,buyer,scene.book.pending("A").get(0));
            scene.world.addedPeople.remove(seller.getId());
            shop.advance();
            orders.advance(3,yard);
            orders.advance(4,yard);
            var refund=scene.book.pending("A").stream().filter(e->"CREDITS".equals(e.kind())).findFirst().orElseThrow();
            assertEquals(order.price(),refund.quantity());
            CareerBarMarketOffersTest.settle(scene.book,buyer,refund);
            orders.advance(5,yard);
            assertNull(mission.getCurrentStage());
            assertEquals(50000,buyer.wallet.get());
            assertEquals(originalFleet,buyer.ships);
            assertEquals("已退款",orders.get(order.id()).state());
        }
    }

    private static CareerOrders.Order orderBy(CareerOrders orders,String actor) {
        return orders.orders().stream().filter(order->actor.equals(order.creator())).findFirst().orElseThrow();
    }

    private static Map<String,Object> hullVisit(PersonAPI seller) {
        return Map.of("dockMarket",seller.getMarket().getId(),"contactHulls",List.of(seller.getId(),List.of("nex_sShipRem")));
    }

    private static String recipient(String actor) {
        return "FOR."+CareerBoard.hash(actor);
    }

    private static CareerBoard.Card hullQuote(CareerContactHulls shop,String actor) {
        return shop.cards(actor).stream().filter(card->"原生舰船报价".equals(card.state())).findFirst().orElseThrow();
    }

    private static CareerBoard.Card proposal(NexPrivateOffers shop,String actor) {
        return shop.cards(actor).stream().filter(card->"原生报价".equals(card.state())).findFirst().orElseThrow();
    }

    private static final class Local {
        final String owner;
        final MutableValue credits=new MutableValue(200000);
        final Map<String,Integer> weapons=new HashMap<>();
        final Map<String,Float> commodities=new HashMap<>();
        final Map<String,Object> state=new HashMap<>();
        final CargoAPI cargo=proxy(CargoAPI.class,(method,args)->switch (method) {
            case "getCredits" -> credits;
            case "getNumWeapons" -> weapons.getOrDefault((String)args[0],0);
            case "getCommodityQuantity" -> commodities.getOrDefault((String)args[0],0f);
            case "addWeapons" -> {weapons.merge((String)args[0],((Number)args[1]).intValue(),Integer::sum);yield null;}
            case "addCommodity" -> {commodities.merge((String)args[0],((Number)args[1]).floatValue(),Float::sum);yield null;}
            default -> null;
        });
        final FleetDataAPI fleetData=proxy(FleetDataAPI.class,(method,args)->null);
        final CampaignFleetAPI fleet=proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
            case "getCargo" -> cargo;
            case "getFleetData" -> fleetData;
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(method,args)->switch (method) {
            case "getPersistentData" -> state;
            case "getPlayerFleet" -> fleet;
            default -> null;
        });

        Local(String owner) { this.owner=owner; }

        void apply(CareerTransfers authority,CareerTransfers.Effect effect) {
            var ticket=(String)authority.transport(effect).get("assetAuthority");
            var local=new CareerTransfers(state,"local");
            assertEquals("APPLIED",local.applyHosted(owner,effect,ticket,fleet));
            assertEquals("APPLIED",new CareerTransfers(state,"local").applyHosted(owner,effect,ticket,fleet));
            if (ticket==null) authority.acknowledge(owner,effect.id(),"APPLIED");
            else assertEquals(1,authority.acceptCheckpoint(owner,CareerAssetCheckpoint.portableLedger(sector,owner)));
        }
    }

    private static final class Scene implements AutoCloseable {
        final SectorAPI oldSector=Global.getSector();
        final com.fs.starfarer.api.SettingsAPI oldSettings=Global.getSettings();
        final com.fs.starfarer.api.FactoryAPI oldFactory=Global.getFactory();
        final NexScientistJourneyTest.World world;
        final CareerTransfers book;
        final Local a=new Local("A"), b=new Local("B");

        Scene() throws Exception {
            world=new NexScientistJourneyTest.World();
            book=world.book();
            world.docks.put("B","prism");
            var weaponPrices=Map.of("riftlance",3500f,"riftcascade",4500f,"riftbeam",5000f);
            for (var name:weaponPrices.keySet()) world.weaponSpecs.put(name,proxy(WeaponSpecAPI.class,(method,args)->switch (method) {
                case "getWeaponId", "getWeaponName" -> name;
                case "getSize" -> WeaponSize.SMALL;
                case "getBaseValue" -> weaponPrices.get(name);
                default -> null;
            }));
            var corePrices=Map.of(Commodities.ALPHA_CORE,30000f,Commodities.BETA_CORE,10000f,Commodities.GAMMA_CORE,3000f);
            for (var name:corePrices.keySet()) world.commoditySpecs.put(name,proxy(CommoditySpecAPI.class,(method,args)->switch (method) {
                case "getId", "getName" -> name;
                case "getBasePrice" -> corePrices.get(name);
                default -> null;
            }));
        }

        PersonAPI extraContact() {
            var person=world.person("nex_argent",NexScientistJourneyTest.World.memory());
            world.addedPeople.put(person.getId(),person);
            return person;
        }

        <T extends BaseHubMission> T nativeOffer(PersonAPI person,String kind,T m) throws Exception {
            var hub=new BaseMissionHub(person);
            BaseMissionHub.set(person,hub);
            var spec=new PersonMissionSpec(new JSONObject().put("mission id",kind).put("plugin",m.getClass().getName()));
            m.setMissionId(kind);
            m.setHub(hub);
            m.setPersonOverride(person);
            m.setGenRandom(new Random(8) {
                @Override public float nextFloat() { return .01f; }
                @Override public double nextDouble() { return 0d; }
            });
            m.setCreator(proxy(HubMissionCreator.class,(method,args)->switch (method) {
                case "getSpec" -> spec;
                case "getSpecId" -> kind;
                default -> null;
            }));
            m.createAndAbortIfFailed(person.getMarket(),false);
            assertFalse(m.isMissionCreationAborted());
            hub.getOfferedMissions().add(m);
            return m;
        }

        Map<String,Object> visit(PersonAPI person,String kind,String fingerprint,List<String> weapons) {
            return Map.of("dockMarket",person.getMarket().getId(),"nexContact",person.getId(),"nexContactOffers",List.of(kind),
                    "nexCoreQuote",fingerprint,"nexOmegaItems",List.copyOf(weapons));
        }

        NexPrivateOffers shop() {
            return new NexPrivateOffers(world.sector,"H",book,world::docked,(seat,offer,hub)->fail("Transaction must verify payment first"));
        }

        CareerContactHulls hullShop(CareerTransfers transfers,CareerOrders orders) {
            return new CareerContactHulls(world.sector,"H",orders,transfers,world::docked,()->Map.of("A","A","B","B","H","H"));
        }

        NativeCareerYard yard(CareerOrders orders,CareerContactHulls shop) {
            var yard=new NativeCareerYard(world.sector,"H",orders,()->Map.of("A","A","B","B","H","H"));
            yard.attach(shop);
            return yard;
        }

        FleetMemberAPI surplusHull(String id) {
            var hull=proxy(ShipHullSpecAPI.class,(method,args)->switch (method) {
                case "getHullId" -> "glimmer";
                case "getHullName", "getHullNameWithDashClass" -> "Glimmer";
                case "getBaseValue" -> 20000f;
                case "getHints" -> EnumSet.of(ShipHullSpecAPI.ShipTypeHints.UNBOARDABLE);
                case "getTags" -> Set.of("auto_rec");
                default -> null;
            });
            var variant=new ShipVariantAPI[1];
            variant[0]=proxy(ShipVariantAPI.class,(method,args)->switch (method) {
                case "clone" -> variant[0];
                case "getHullSpec" -> hull;
                case "getHullMods", "getPermaMods" -> Set.of();
                case "getSMods" -> new LinkedHashSet<>();
                case "getWings", "getWeaponGroups", "getNonBuiltInWeaponSlots" -> List.of();
                default -> null;
            });
            var cr=new MutableValue();
            var repairs=proxy(RepairTrackerAPI.class,(method,args)->switch (method) {
                case "getCR", "getBaseCR" -> cr.get();
                case "setCR" -> { cr.set((Float)args[0]); yield null; }
                default -> null;
            });
            var status=proxy(FleetMemberStatusAPI.class,(method,args)->"getHullFraction".equals(method)?1f:null);
            var crew=proxy(CrewCompositionAPI.class,(method,args)->null);
            return proxy(FleetMemberAPI.class,(method,args)->switch (method) {
                case "getId" -> id;
                case "getShipName" -> "Glimmer";
                case "getHullSpec" -> hull;
                case "getVariant" -> variant[0];
                case "getCrewComposition" -> crew;
                case "getStatus" -> status;
                case "getRepairTracker" -> repairs;
                default -> null;
            });
        }

        RemnantSurplusShipHull surplus(PersonAPI seller,FleetMemberAPI member) throws Exception {
            new PirateBaseManager();
            Misc.getAllowedRecoveryTags().add("auto_rec");
            world.surplusVariant=member.getVariant();
            var temporaryData=proxy(FleetDataAPI.class,(method,args)->null);
            var temporaryFleet=proxy(CampaignFleetAPI.class,(method,args)->"getFleetData".equals(method)?temporaryData:null);
            var factory=Global.getFactory();
            try {
                Global.setFactory(proxy(com.fs.starfarer.api.FactoryAPI.class,(method,args)->switch (method) {
                    case "createFleetMember" -> member;
                    case "createEmptyFleet" -> temporaryFleet;
                    default -> null;
                }));
                return nativeOffer(seller,"nex_sShipRem",new RemnantSurplusShipHull());
            } finally {
                Global.setFactory(factory);
            }
        }

        Local local(String actor) { return "A".equals(actor)?a:b; }

        @Override public void close() {
            CoopGuestMirrorHandle.clear();
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            Global.setFactory(oldFactory);
        }
    }
}
