package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketImmigrationModifier;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.HubMissionResult;
import com.fs.starfarer.api.impl.campaign.population.PopulationComposition;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class StrayFlockTransportTest {
    @Test void onlyTheDockedColonyOwnerCanResolveTheOriginalRefugeAndItsGrowthDoesNotRestart() throws Exception {
        checkSettlementClock(0L);
    }

    @Test void nativeDatesCheckSettlementClock() throws Exception {
        checkSettlementClock(-55658736000000L);
    }

    private void checkSettlementClock(long shift) throws Exception {
        var originalSector=Global.getSector();
        var originalFactory=Global.getFactory();
        var originalSettings=Global.getSettings();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            var seats=List.of("H","A","B","C");
            for (String actor:seats) {
                var room=new Room(actor,true);
                room.now.addAndGet(shift);
                var market=room.sector.getEconomy().getMarket("receiver");
                if (!"H".equals(actor)) CoopColonyProvenance.record(market,actor);
                room.siteFlags.set("$locrl_contacted",true);
                var adapter=new StrayFlockRefuge(room.sector,"H",seat->room.fleet,
                        (seat,site)->"receiver".equals(site));
                assertTrue(room.adapter().boarding(room.id,room.mission,actor).isEmpty());
                var card=adapter.cards(actor).get(0);
                room.position.set(900,0);
                assertTrue(adapter.cards(actor).isEmpty());
                room.position.set(10,0);
                for (String other:seats) if (!actor.equals(other)) {
                    assertTrue(adapter.cards(other).isEmpty());
                    adapter.execute(other,card,StrayFlockRefuge.ACCEPT);
                    assertTrue(room.siteFlags.getBoolean(LOCR_LUDDIC));
                }
                adapter.execute(actor,card,StrayFlockRefuge.ACCEPT);
                adapter.execute(actor,card,StrayFlockRefuge.ACCEPT);
                adapter.advance();
                assertEquals(Stage.RETURN,room.mission.getCurrentStage());
                assertFalse(room.siteFlags.getBoolean(LOCR_LUDDIC));
                assertFalse(room.siteFlags.getBoolean("$locrl_contacted"));
                assertEquals(50,room.crew.get());
                assertEquals(1,room.growth.size());
                var receipt=adapter.snapshot();
                for (String other:seats) if (!actor.equals(other)) {
                    var replica=new Room(other,true);
                    replica.now.set(shift+140);
                    StrayFlockRefuge.mirror(replica.sector,"original-flock-transport",receipt);
                    assertTrue(replica.growth.isEmpty());
                    StrayFlockRefuge.mirror(replica.sector,"original-flock-planet",receipt);
                    StrayFlockRefuge.mirror(replica.sector,"original-flock-planet",receipt);
                    assertEquals(1,replica.growth.size());
                    var growth=replica.growth.iterator().next();
                    var incoming=new PopulationComposition();
                    growth.modifyIncoming(replica.sector.getEconomy().getMarket("receiver"),incoming);
                    assertEquals(5f,incoming.getWeight().getModifiedValue());
                    replica.now.set(shift+191);
                    ((EconomyTickListener)growth).reportEconomyTick(0);
                    StrayFlockRefuge.mirror(replica.sector,"original-flock-planet",receipt);
                    assertTrue(replica.growth.isEmpty());
                    assertFalse(replica.siteFlags.getBoolean(LOCR_LUDDIC));
                }
            }
        } finally {
            Global.setSector(originalSector);
            Global.setFactory(originalFactory);
            Global.setSettings(originalSettings);
        }
    }

    @Test void postReportDisclosureUsesTheCurrentCarrierAndOriginalContactOnlyOnce() throws Exception {
        var originalSector=Global.getSector();
        var originalFactory=Global.getFactory();
        var originalSettings=Global.getSettings();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            for (String actor:List.of("A","B","C")) {
                var w=new Room(actor);
                var port=w.sector.getEconomy().getMarket("receiver");
                var faction=proxy(FactionAPI.class,(name,args)->"getId".equals(name)?Factions.LUDDIC_CHURCH:null);
                boolean lie="C".equals(actor);
                var person=proxy(PersonAPI.class,(name,args)->switch(name) {
                    case "getId" -> "original-archcurate-contact";
                    case "getName" -> new FullName("Original","Contact",FullName.Gender.FEMALE);
                    case "getGender" -> FullName.Gender.FEMALE;
                    case "getImportance" -> "B".equals(actor)?PersonImportance.HIGH:PersonImportance.MEDIUM;
                    case "getFaction" -> faction;
                    case "getMarket" -> port;
                    default -> null;
                });
                FourPlayerFieldReviewTest.field(w.mission,"personOverride",person);
                NativeContactProductionLifecycleTest.field(LostOutpostCrewReturnLuddicFind.class,w.mission,"rewardAmount",24000);
                NativeContactProductionLifecycleTest.field(LostOutpostCrewReturnLuddicFind.class,w.mission,"rewardAmountHigher",36000);
                w.mission.connectWithGlobalFlag(Stage.RETURN,Stage.COMPLETED,"$locrlf_completed");
                w.save.put(NativeCareerMissions.REFERENCES,Map.of(w.id,w.mission));
                port.getMemoryWithoutUpdate().set("$locrlf_market",true);

                var adapter=w.adapter();
                adapter.chooseBoarding(w.id,w.mission,actor,"FLOCK_BOARD_SECULAR");
                var board=w.effect("board");
                assertEquals("APPLIED",w.transfers.apply(actor,board,w.fleet));
                w.transfers.acknowledge(actor,board.id(),"APPLIED");
                adapter.advance(Map.of(w.id,w.mission));
                assertEquals(Stage.RETURN,w.mission.getCurrentStage());
                assertTrue(StrayFlockReport.submit(w.sector,w.mission,actor,lie));
                assertEquals(Stage.COMPLETED,w.mission.getCurrentStage());
                var nativeResult=new HubMissionResult();
                nativeResult.success=true;
                FourPlayerFieldReviewTest.field(w.mission,"result",nativeResult);
                StrayFlockReport.advance(w.sector,Map.of(w.id,w.mission));
                assertFalse(adapter.cards(actor).get(0).choices().stream().anyMatch(c->StrayFlockTransport.DISCLOSE.equals(c.id())));
                w.transfers.acknowledge(actor,w.effect("flock").id(),"APPLIED");
                adapter=w.adapter();
                var card=adapter.cards(actor).get(0);
                assertEquals(!lie,card.choices().stream().anyMatch(c->StrayFlockTransport.DISCLOSE.equals(c.id())));
                if (lie) continue;
                for (String other:List.of("H","A","B","C")) if(!actor.equals(other)) {
                    assertTrue(adapter.cards(other).isEmpty());
                    assertEquals("当前执行人、幸存者或接收港已变化",adapter.choose(other,card,StrayFlockTransport.DISCLOSE));
                }
                assertEquals("已向原委托人披露本人的运输安排",adapter.choose(actor,card,StrayFlockTransport.DISCLOSE));
                assertEquals("当前执行人、幸存者或接收港已变化",w.adapter().choose(actor,card,StrayFlockTransport.DISCLOSE));
                var consequence=w.transfers.pending(actor).stream().filter(e->e.id().endsWith(".storyrep.3")).findFirst().orElseThrow();
                var standing=CoopJson.parseObject(consequence.payload());
                assertEquals("original-archcurate-contact",((List<?>)standing.get("who")).get(0));
                assertEquals("INHOSPITABLE",standing.get("limit"));
                assertEquals("B".equals(actor)?-.03f:-.02f,Float.parseFloat((String)standing.get("delta")));
            }
        } finally {
            Global.setSector(originalSector);
            Global.setFactory(originalFactory);
            Global.setSettings(originalSettings);
        }
    }

    private enum Arrival { CHURCH, COLONY, COLONY_LOST_BEFORE_CONFIRMATION, LOSSES }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(Arrival.class)
    void anInPersonHandoffMovesTheExactCrewOnceAndKeepsTheReportingOwner(Arrival arrival) throws Exception {
        var originalSector=Global.getSector();
        var originalFactory=Global.getFactory();
        var originalSettings=Global.getSettings();
        try {
            CoopGuestMirrorHandle.clear();
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            boolean colonial = arrival == Arrival.COLONY || arrival == Arrival.COLONY_LOST_BEFORE_CONFIRMATION;
            var w = new Room("A", colonial, false);
            Global.setSector(w.sector);
            var receivingCrew=new AtomicInteger(40);
            var receivingBerths=new AtomicInteger(200);
            var receivingCargo=proxy(CargoAPI.class,(name,args)->switch(name) {
                case "getCrew","getTotalPersonnel" -> receivingCrew.get();
                case "getCommodityQuantity" -> (float)receivingCrew.get();
                case "getMaxPersonnel" -> (float)receivingBerths.get();
                case "addCommodity" -> {receivingCrew.addAndGet(((Number)args[1]).intValue());yield null;}
                case "removeCommodity" -> {receivingCrew.addAndGet(-((Number)args[1]).intValue());yield null;}
                default -> null;
            });
            var recipient=proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                case "getName" -> "B 的舰队";
                case "isAlive" -> true;
                case "getContainingLocation" -> w.fleet.getContainingLocation();
                case "getLocation" -> new Vector2f(16,0);
                case "getCargo" -> receivingCargo;
                case "getFleetData" -> w.fleet.getFleetData();
                default -> null;
            });
            CoopGuestMirrorHandle.publish("A",w.fleet);
            CoopGuestMirrorHandle.publish("B",recipient);
            var owners=new HashMap<>(Map.of(w.id,"A"));
            var present=Map.of("A",w.fleet,"B",recipient);
            var adapter=new StrayFlockTransport(w.sector,"H",w.transfers,present::get,(seat,planet)->false,owners);
            adapter.chooseBoarding(w.id,w.mission,"A","FLOCK_BOARD_SECULAR");
            var board=w.effect("board");
            assertEquals("APPLIED",w.transfers.apply("A",board,w.fleet));
            w.transfers.acknowledge("A",board.id(),"APPLIED");
            adapter.advance(Map.of(w.id,w.mission));
            var offer=adapter.cards("A").get(0);
            var handoffAction=offer.choices().stream().filter(choice->choice.id().startsWith("FLOCK_OFFER.")).findFirst().orElseThrow();
            adapter.choose("A",offer,handoffAction.id());
            for(var wrong:List.of("H","C"))assertTrue(adapter.cards(wrong).isEmpty());
            var accept=adapter.cards("B").get(0);
            assertEquals("当前执行人、幸存者或接收港已变化",adapter.choose("C",accept,"FLOCK_ACCEPT_CREW"));
            adapter.choose("B",accept,"FLOCK_ACCEPT_CREW");
            adapter.advance(Map.of(w.id,w.mission));
            var debit=w.effect("handoffOut");
            assertEquals("APPLIED",w.transfers.apply("A",debit,w.fleet));
            assertEquals("APPLIED",w.transfers.apply("A",debit,w.fleet));
            assertEquals(50,w.crew.get());
            w.transfers.acknowledge("A",debit.id(),"APPLIED");
            adapter=new StrayFlockTransport(w.sector,"H",w.transfers,present::get,(seat,planet)->false,owners);
            adapter.advance(Map.of(w.id,w.mission));
            adapter.advance(Map.of(w.id,w.mission));
            var grant=w.transfers.pending("B").get(0);
            assertTrue(grant.id().endsWith(".handoffIn"));
            var receivingSector=proxy(SectorAPI.class,(method,args)->"getPlayerFleet".equals(method)?recipient:null);
            Global.setSector(receivingSector);
            assertEquals("REFUSED",w.transfers.apply("B",grant,recipient));
            receivingBerths.set(350);
            assertEquals("APPLIED",w.transfers.apply("B",grant,recipient));
            assertEquals("APPLIED",w.transfers.apply("B",grant,recipient));
            assertEquals(238,receivingCrew.get());
            w.transfers.acknowledge("H",grant.id(),"APPLIED");
            assertEquals("PENDING",w.transfers.status(grant.id()));
            w.transfers.acknowledge("B",grant.id(),"APPLIED");
            Global.setSector(w.sector);
            adapter.advance(Map.of(w.id,w.mission));
            assertTrue(adapter.cards("A").isEmpty());
            assertEquals("幸存者在本人舰队",adapter.cards("B").get(0).state());
            assertEquals("A",owners.get(w.id));

            var market = w.sector.getEconomy().getMarket("receiver");
            if (colonial) CoopColonyProvenance.record(market, "C");
            adapter = new StrayFlockTransport(w.sector, "H", w.transfers, present::get,
                    (seat, planet) -> "B".equals(seat) && "receiver".equals(planet), owners);
            if (colonial) {
                assertTrue(adapter.cards("B").get(0).choices().stream().noneMatch(choice -> StrayFlockTransport.SHELTER.equals(choice.id())));
                CoopColonyProvenance.record(market, "B");
            }
            w.playerFleet.set(recipient);
            var card = adapter.cards("B").get(0);
            if (arrival == Arrival.LOSSES) {
                String action = "FLOCK_REPORT_LOSSES";
                adapter.choose("B", card, action);
                var stillOnBoard = effect(w, "B", "loss");
                assertEquals("REFUSED", w.transfers.apply("B", stillOnBoard, recipient));
                w.transfers.acknowledge("B", stillOnBoard.id(), "REFUSED");
                adapter.advance(Map.of());
                assertEquals(238, receivingCrew.get());
                receivingCrew.set(197);
                adapter.choose("B", adapter.cards("B").get(0), action);
                var losses = effect(w, "B", "loss");
                assertEquals("REFUSED", w.transfers.apply("A", losses, w.fleet));
                assertEquals("APPLIED", w.transfers.apply("B", losses, recipient));
                assertEquals("APPLIED", w.transfers.apply("B", losses, recipient));
                w.transfers.acknowledge("B", losses.id(), "APPLIED");
                adapter.advance(Map.of());
                assertEquals(197, receivingCrew.get());
            } else {
                String action = colonial ? StrayFlockTransport.SHELTER : StrayFlockTransport.OFFLOAD;
                adapter.choose("B", card, action);
                var receipt = effect(w, "B", colonial ? "shelter" : "land");
                assertEquals(-198, receipt.quantity());
                assertEquals("APPLIED", w.transfers.apply("B", receipt, recipient));
                assertEquals("APPLIED", w.transfers.apply("B", receipt, recipient));
                assertEquals(40, receivingCrew.get());
                if (arrival == Arrival.COLONY_LOST_BEFORE_CONFIRMATION) CoopColonyProvenance.record(market, "C");
                w.transfers.acknowledge("B", receipt.id(), "APPLIED");
                adapter.advance(Map.of());
            }
            if (arrival == Arrival.COLONY_LOST_BEFORE_CONFIRMATION) {
                adapter.advance(Map.of());
                var refund = effect(w, "B", "shelterRefund");
                assertEquals("APPLIED", w.transfers.apply("B", refund, recipient));
                assertEquals("APPLIED", w.transfers.apply("B", refund, recipient));
                w.transfers.acknowledge("B", refund.id(), "APPLIED");
                adapter.advance(Map.of());
                assertEquals(238, receivingCrew.get());
                assertEquals("幸存者在本人舰队", adapter.cards("B").get(0).state());
                assertTrue(w.growth.isEmpty());
                return;
            }
            adapter = new StrayFlockTransport(w.sector, "H", w.transfers, present::get,
                    (seat, planet) -> "B".equals(seat) && "receiver".equals(planet), owners);
            adapter.advance(Map.of());
            assertTrue(adapter.cards("B").isEmpty());
            assertEquals(arrival == Arrival.CHURCH ? 5000 : 0, w.transfers.pending("B").stream().filter(e -> "XP".equals(e.kind()))
                    .mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(0, w.transfers.pending("A").stream().filter(e -> "XP".equals(e.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            if (arrival == Arrival.COLONY) {
                var refuge = new StrayFlockRefuge(w.sector, "H", present::get, (seat, planet) -> false);
                assertEquals(1, w.growth.size());
                assertEquals("receiver", refuge.snapshot().get(1));
                var replica = new Room("B", true, false);
                replica.now.set(160);
                StrayFlockRefuge.mirror(replica.sector, "original-flock-planet", refuge.snapshot());
                StrayFlockRefuge.mirror(replica.sector, "original-flock-planet", refuge.snapshot());
                var growth = replica.growth.iterator().next();
                var incoming = new PopulationComposition();
                growth.modifyIncoming(replica.sector.getEconomy().getMarket("receiver"), incoming);
                assertEquals(5f, incoming.getWeight().getModifiedValue());
                replica.now.set(191);
                ((EconomyTickListener) growth).reportEconomyTick(0);
                StrayFlockRefuge.mirror(replica.sector, "original-flock-planet", refuge.snapshot());
                assertTrue(replica.growth.isEmpty());
            } else assertTrue(w.growth.isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(originalSector);
            Global.setFactory(originalFactory);
            Global.setSettings(originalSettings);
        }
    }

    private static CareerTransfers.Effect effect(Room room, String actor, String suffix) {
        return room.transfers.pending(actor).stream().filter(e -> e.id().endsWith("." + suffix)).findFirst().orElseThrow();
    }

    @Test void eachGuestCanBoardAndLandTheSameSurvivorsExactlyOnceAcrossReconnect() throws Exception {
        var sector=Global.getSector();
        var factory=Global.getFactory();
        var settings=Global.getSettings();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            for (String actor:List.of("A","B","C")) {
                var w=new Room(actor);
                Global.setSector(w.sector);
                var adapter=w.adapter();
                for (String other:List.of("H","A","B","C"))
                    if (!actor.equals(other)) assertTrue(adapter.boarding(w.id,w.mission,other).isEmpty());
                w.position.set(900,0);
                assertTrue(adapter.boarding(w.id,w.mission,actor).isEmpty(),"The wreck is separate from the original settlement");
                w.position.set(10,0);
                adapter.chooseBoarding(w.id,w.mission,actor,"FLOCK_BOARD_SECULAR");
                var board=w.effect("board");
                assertEquals("original-flock-planet",board.payload());
                w.transfers.acknowledge("H",board.id(),"APPLIED");
                assertEquals("PENDING",w.transfers.status(board.id()));
                assertEquals("REFUSED",w.transfers.apply("H",board,w.fleet));
                w.berths.set(247);
                assertEquals("REFUSED",w.transfers.apply(actor,board,w.fleet));
                w.berths.set(300);
                assertEquals("APPLIED",w.transfers.apply(actor,board,w.fleet));
                assertEquals("APPLIED",w.transfers.apply(actor,board,w.fleet));
                assertEquals(248,w.crew.get());
                w.transfers.acknowledge(actor,board.id(),"APPLIED");
                adapter=w.adapter();
                adapter.advance(Map.of(w.id,w.mission));
                assertEquals(Stage.RETURN,w.mission.getCurrentStage());
                assertFalse(w.siteFlags.getBoolean(LOCR_LUDDIC));
                assertEquals("original-flock-planet",StrayFlockTransport.spentSite(w.sector));
                var replica=new Room(actor);
                StrayFlockTransport.mirrorSpentSite(replica.sector,"original-flock-transport");
                assertTrue(replica.siteFlags.getBoolean(LOCR_LUDDIC));
                StrayFlockTransport.mirrorSpentSite(replica.sector,StrayFlockTransport.spentSite(w.sector));
                assertFalse(replica.siteFlags.getBoolean(LOCR_LUDDIC));
                Global.setSector(w.sector);
                assertTrue(adapter.boarding(w.id,w.mission,actor).isEmpty());
                assertTrue(adapter.cards("H").isEmpty());
                var card=adapter.cards(actor).get(0);
                adapter.choose(actor,card,StrayFlockTransport.OFFLOAD);
                var land=w.effect("land");
                w.crew.set(198);
                assertEquals("REFUSED",w.transfers.apply(actor,land,w.fleet));
                w.crew.set(248);
                assertEquals("APPLIED",w.transfers.apply(actor,land,w.fleet));
                assertEquals("APPLIED",w.transfers.apply(actor,land,w.fleet));
                assertEquals(50,w.crew.get());
                w.transfers.acknowledge(actor,land.id(),"APPLIED");
                adapter.advance(Map.of());
                adapter.advance(Map.of());
                assertTrue(adapter.cards(actor).isEmpty());
                assertEquals(5000,w.transfers.pending(actor).stream().filter(e -> e.kind().equals("XP"))
                        .mapToInt(CareerTransfers.Effect::quantity).sum());
            }
        } finally {
            Global.setSector(sector);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    private static final class Room {
        final String actor,id=UUID.randomUUID().toString();
        final Map<String,Object> save=new HashMap<>();
        final CareerTransfers transfers=new CareerTransfers(save,"room");
        final LostOutpostCrewReturnLuddicFind mission=new LostOutpostCrewReturnLuddicFind();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI siteFlags=ApiProxies.memory(new HashMap<>());
        final AtomicInteger crew=new AtomicInteger(50),berths=new AtomicInteger(300);
        final AtomicLong now=new AtomicLong(100);
        final LinkedHashSet<MarketImmigrationModifier> growth=new LinkedHashSet<>();
        final Vector2f position=new Vector2f(10,0);
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        final AtomicReference<CampaignFleetAPI> playerFleet = new AtomicReference<>();
        Room(String actor) throws Exception {
            this(actor,false);
        }
        Room(String actor,boolean colony) throws Exception {
            this(actor, colony, colony);
        }
        Room(String actor, boolean colony, boolean rescuePlanetColony) throws Exception {
            this.actor=actor;
            var world=ApiProxies.memory(new HashMap<>());
            var portFlags = ApiProxies.memory(new HashMap<>());
            var point=new Vector2f(10,0);
            var location=proxy(LocationAPI.class,(name,args) -> null);
            var portRef=new AtomicReference<MarketAPI>();
            var site=proxy(PlanetAPI.class,(name,args) -> switch (name) {
                case "getId" -> "original-flock-planet";
                case "getMemoryWithoutUpdate" -> siteFlags;
                case "getContainingLocation" -> location;
                case "getLocation" -> point;
                case "getMarket" -> rescuePlanetColony ? portRef.get() : null;
                case "isAlive" -> true;
                default -> null;
            });
            var wreckMemory=ApiProxies.memory(new HashMap<>());
            var wreck=proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getId" -> "original-flock-transport";
                case "getMemoryWithoutUpdate" -> wreckMemory;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(900,0);
                case "isAlive" -> true;
                default -> null;
            });
            var landing=proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getId" -> "receiving-site";
                case "getLocation" -> point;
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> portFlags;
                case "getMarket" -> portRef.get();
                default -> null;
            });
            var port=proxy(MarketAPI.class,(name,args) -> switch (name) {
                case "getId" -> "receiver";
                case "isInEconomy" -> true;
                case "isPlayerOwned" -> colony;
                case "getFactionId" -> colony?Factions.PLAYER:Factions.LUDDIC_CHURCH;
                case "getSize" -> 4;
                case "getMemoryWithoutUpdate" -> portFlags;
                case "getPrimaryEntity" -> rescuePlanetColony ? site : landing;
                case "getImmigrationModifiers" -> growth;
                case "addImmigrationModifier" -> {growth.add((MarketImmigrationModifier)args[0]);yield null;}
                case "removeImmigrationModifier" -> {growth.remove(args[0]);yield null;}
                default -> null;
            });
            portRef.set(port);
            portFlags.set("$tradeMode","OPEN");
            var rules=(InteractionDialogPlugin)Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{InteractionDialogPlugin.class,RuleBasedDialog.class},(self,method,args) -> null);
            var dialog=proxy(InteractionDialogAPI.class,(name,args) -> switch (name) {
                case "getPlugin" -> rules;
                case "getInteractionTarget" -> landing;
                default -> null;
            });
            var ui=proxy(CampaignUIAPI.class,(name,args) -> "getCurrentInteractionDialog".equals(name)?dialog:null);
            var economy=proxy(EconomyAPI.class,(name,args) -> switch (name) {
                case "getMarket" -> "receiver".equals(args[0])?port:null;
                case "getMarketsCopy" -> List.of(port);
                default -> null;
            });
            var cargo=proxy(CargoAPI.class,(name,args) -> switch (name) {
                case "getCrew","getTotalPersonnel" -> crew.get();
                case "getCommodityQuantity" -> (float)crew.get();
                case "getMaxPersonnel" -> (float)berths.get();
                case "addCommodity" -> {crew.addAndGet(((Number)args[1]).intValue());yield null;}
                case "removeCommodity" -> {crew.addAndGet(-((Number)args[1]).intValue());yield null;}
                default -> null;
            });
            var data=proxy(FleetDataAPI.class,(name,args) -> null);
            var clock=proxy(CampaignClockAPI.class,(name,args) -> switch(name) {
                case "getTimestamp" -> now.get();
                case "getElapsedDaysSince" -> (float)(now.get()-(Long)args[0]);
                default -> null;
            });
            var listeners=proxy(ListenerManagerAPI.class,(name,args) -> null);
            fleet=proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> position;
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
            playerFleet.set(fleet);
            sector=proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getEntityById" -> switch((String)args[0]) {
                    case "original-flock-planet" -> site;
                    case "original-flock-transport" -> wreck;
                    case "receiving-site" -> landing;
                    default -> null;
                };
                case "getMemoryWithoutUpdate" -> world;
                case "getPlayerFleet" -> playerFleet.get();
                case "getClock" -> clock;
                case "getListenerManager" -> listeners;
                case "getEconomy" -> economy;
                case "getCampaignUI" -> ui;
                default -> null;
            });
            Global.setSector(sector);
            world.set("$locrlf_ref",mission);
            world.set(LOCR_LUDDIC_TRANSPORT_KEY,wreck);
            world.set(LOCR_LUDDIC_PLANET_KEY,site);
            siteFlags.set(LOCR_LUDDIC,true);
            NativeContactProductionLifecycleTest.field(LostOutpostCrewReturnLuddicFind.class,mission,"luddic_transport",wreck);
            NativeContactProductionLifecycleTest.field(LostOutpostCrewReturnLuddicFind.class,mission,"target",site);
            FourPlayerFieldReviewTest.field(mission,"currentStage",Stage.SEARCH);
            FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
            mission.connectWithGlobalFlag(Stage.SEARCH,Stage.RETURN,"$locrlf_foundHeretics");
        }
        StrayFlockTransport adapter() {
            return new StrayFlockTransport(sector,"H",transfers,seat -> actor.equals(seat)?fleet:null,
                    (seat,planet) -> actor.equals(seat) && "receiver".equals(planet),Map.of(id,actor));
        }
        CareerTransfers.Effect effect(String suffix) {
            return transfers.pending(actor).stream().filter(e -> e.id().endsWith("."+suffix)).findFirst().orElseThrow();
        }
    }
}
