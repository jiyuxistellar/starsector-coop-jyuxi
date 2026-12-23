package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.econ.RecentUnrest;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.*;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant.Stage;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeKnightFieldTest {
    @Test void aMidRouteHandoverSuspendsTheOldTriggerAndRebindsItToTheNewCaptain() throws Exception {
        var previous = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
        var r = new Route("A");
        r.hostElsewhere.set(true);
        var goal = r.guest.getContainingLocation();
        var nextLocation = new AtomicReference<LocationAPI>(r.sector.getPlayerFleet().getContainingLocation());
        var successor = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getContainingLocation" -> nextLocation.get();
            case "getLocation" -> new Vector2f(30, 0);
            default -> null;
        });
        CoopGuestMirrorHandle.publish("A", r.guest);
        CoopGuestMirrorHandle.publish("B", successor);
        try {
            r.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            var trigger = new MissionTrigger();
            trigger.getStages().add(Stage.GO_TO_MAZALOT);
            trigger.setCondition(new BaseHubMission.EnteredLocationChecker(goal));
            r.mission.getTriggers().add(trigger);
            r.intel.add(r.mission);
            assertTrue(NativeCareerMissions.registerKnight(r.sector, r.mission, "A"));
            String id = NativeCareerMissions.savedIdentity(r.sector, r.mission);
            var entitlements = new CareerEntitlements(r.save, r.transfers, null);
            var controller = new NativeCareerMissions(r.sector, "H", actor -> true, () -> 100, () -> 1,
                    r.transfers, entitlements, (actor, place) -> false);
            controller.scan();
            assertSame(r.mission, controller.activeIntel().get(id));
            assertTrue(trigger.getCondition().conditionsMet());
            var card = CareerBoard.Card.of(id, 4, "游侠骑士", "原旅程", "A", "mazalot", "进行中", "rev", List.of());
            assertEquals("已处理", controller.execute("A", card, "RELEASE"));
            assertTrue(controller.blocksNativeStoryChoice(r.sector, NativeKnightOptions.REF));
            assertFalse(trigger.getCondition().conditionsMet());

            var loaded = new NativeCareerMissions(r.sector, "H", actor -> true, () -> 100, () -> 1,
                    r.transfers, entitlements, (actor, place) -> false);
            loaded.scan();
            assertFalse(trigger.getCondition().conditionsMet());
            assertEquals("已处理", loaded.execute("B", card, "TAKE"));
            assertFalse(trigger.getCondition().conditionsMet());
            nextLocation.set(goal);
            assertTrue(trigger.getCondition().conditionsMet());
            CoopGuestMirrorHandle.clearIfSame("B", successor);
            assertFalse(trigger.getCondition().conditionsMet());
            CoopGuestMirrorHandle.publish("B", successor);
            assertTrue(trigger.getCondition().conditionsMet());
            assertEquals("B", CareerBoard.table(r.save, "owners").get(id));
            assertSame(r.mission, loaded.activeIntel().get(id));
            assertTrue(r.transfers.pending("B").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", r.guest);
            CoopGuestMirrorHandle.clearIfSame("B", successor);
            Global.setSector(previous);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test void jaspisMeetsTheActualPilgrimThenGivesTheOriginalCommissionAndPersonalAdvance() throws Exception {
        var previous = Global.getSector();
        var factory = Global.getFactory();
        var settings = Global.getSettings();
        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        Route room = null;
        try {
            room = new Route("A");
            room.hostElsewhere.set(true);
            room.world.unset(NativeKnightOptions.REF);
            room.world.set("$lpp_missionCompleted", true);
            room.world.set("$lpp_visitedShrineGilead", true);
            room.world.set("$lpp_playerRejectedJaspisRoute", true);
            CareerBoard.table(room.save, "pilgrimageFinale").put("pilgrimage",
                    "{\"actor\":\"A\",\"phase\":\"COMPLETE\",\"previous\":6,\"shrines\":6,\"xp\":70000,\"route\":\"DEFERRED\"}");
            CoopGuestMirrorHandle.publish("A", room.guest);
            CoopGuestMirrorHandle.publish("B", room.guest);

            var invitation = CoopJson.parseObject(json(NativeKnightStart.view(room.sector, "A")));
            assertEquals(1, ((Number) invitation.get("invite")).intValue());
            NativeKnightStart.project(room.sector, invitation);
            assertTrue(room.world.getBoolean("$coopKnightShrineInvite"));
            assertTrue(NativeKnightStart.view(room.sector, "B").isEmpty());
            assertTrue(NativeKnightStart.blocksHost(room.sector, NativeKnightStart.WRAP_UP));
            room.present(NativeKnightStart.WRAP_UP);
            var meeting = NativeKnightStart.fromDialog(room.sector, room.dialog, room.scopes);
            assertNotNull(meeting);
            assertNull(NativeKnightStart.fromDialog(room.sector, room.dialog, Map.of()));
            assertNull(NativeKnightStart.decide(room.sector, "A", meeting, false));
            assertEquals("UNAVAILABLE", NativeKnightStart.decide(room.sector, "B", meeting, true));
            assertEquals("DONE", NativeKnightStart.decide(room.sector, "A", meeting, true));
            assertEquals("DONE", NativeKnightStart.decide(room.sector, "A", meeting, false));
            assertFalse(room.world.getBoolean("$lpp_playerRejectedJaspisRoute"));
            assertFalse(room.jaspisHidden.get());
            var proposal = CoopJson.parseObject(json(NativeKnightStart.view(room.sector, "A")));
            assertEquals(1, ((Number) proposal.get("offer")).intValue());
            NativeKnightStart.project(room.sector, proposal);
            assertFalse(room.world.getBoolean("$coopKnightShrineInvite"));
            assertTrue(NativeKnightStart.view(room.sector, "B").isEmpty());
            assertTrue(NativeKnightStart.blocksHost(room.sector, NativeKnightStart.START_DIALOG));
            assertEquals(1, room.transfers.pending("A").get(0).quantity());
            assertEquals("STORY", room.transfers.pending("A").get(0).kind());

            room.present(NativeKnightStart.ACCEPT_TRY);
            room.contact.set(room.sedge);
            assertNull(NativeKnightStart.fromDialog(room.sector, room.dialog, room.scopes));
            room.contact.set(room.jaspis);
            var commission = NativeKnightStart.fromDialog(room.sector, room.dialog, room.scopes);
            assertNotNull(commission);
            assertEquals("UNAVAILABLE", NativeKnightStart.decide(room.sector, "B", commission, true));
            assertEquals("DONE", NativeKnightStart.decide(room.sector, "A", commission, true));
            assertEquals("DONE", NativeKnightStart.decide(room.sector, "A", commission, false));
            var nativeMission = assertInstanceOf(LuddicKnightErrant.class, room.world.get(NativeKnightOptions.REF));
            assertEquals(Stage.GO_TO_CHALCEDON, nativeMission.getCurrentStage());
            assertEquals("lke", nativeMission.getMissionId());
            assertEquals(List.of(nativeMission), room.intel);
            assertEquals(List.of(nativeMission), room.scripts);
            assertFalse(room.world.getBoolean("$jaspisMadeOffer"));
            assertEquals("A", CareerBoard.table(room.save, "owners").get(NativeCareerMissions.savedIdentity(room.sector, nativeMission)));
            assertEquals(25_000, room.transfers.pending("A").stream().filter(effect -> "CREDITS".equals(effect.kind()))
                    .mapToInt(CareerTransfers.Effect::quantity).sum());
            assertTrue(room.transfers.pending("B").isEmpty());
            assertTrue(room.transfers.pending("H").isEmpty());
        } finally {
            if (room != null) {
                CoopGuestMirrorHandle.clearIfSame("A", room.guest);
                CoopGuestMirrorHandle.clearIfSame("B", room.guest);
            }
            Global.setSector(previous);
            Global.setFactory(factory);
            Global.setSettings(settings);
        }
    }

    @Test void nativeMazalotRaidChangesUnrestAndReputationOnlyAfterThePermittedSeatSucceeds() throws Exception {
        var previous=Global.getSector();
        var factory=Global.getFactory();
        var settings=Global.getSettings();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            for (String actor:List.of("A","B","C")) {
                var room=new Route(actor);
                var mission=room.mission;
                FourPlayerFieldReviewTest.field(mission,"currentStage",Stage.CONTACT_VIRENS);
                mission.setStageOnGlobalFlag(Stage.CONTACT_BORNANEW,"$lke_contactBornanew");
                room.world.set("$lke_contactVirens",true);
                var route=room.adapter();
                route.choose(room.id,mission,actor,"KNIGHT_FIELD.RAID");
                var effect=room.transfers.pending(actor).get(0);
                assertEquals("VIRENS_COMPOUND",effect.item());
                assertEquals("mazalot-entity",effect.payload());
                assertEquals(250f,AcademyContactRaid.VIRENS_COMPOUND.difficulty());
                assertEquals(3000,AcademyContactRaid.VIRENS_COMPOUND.experience());
                assertFalse(room.world.getBoolean("$lke_raidedMazalotForVirens"));
                for (String peer:List.of("H","A","B","C")) if (!actor.equals(peer))
                    room.transfers.acknowledge(peer,effect.id(),"APPLIED");
                route.advance(Map.of(room.id,mission));
                assertEquals(0,room.unrest.getPenalty());
                room.transfers.acknowledge(actor,effect.id(),"APPLIED");
                route=room.adapter();
                route.advance(Map.of(room.id,mission));
                route.advance(Map.of(room.id,mission));
                assertEquals(10,room.unrest.getPenalty());
                assertEquals(Stage.CONTACT_VIRENS,mission.getCurrentStage());
                assertTrue(room.world.getBoolean("$lke_raidedMazalotForVirens"));
                assertEquals(1,room.transfers.pending(actor).stream().filter(e->e.kind().equals(PersonalStoryStanding.KIND)).count());
                assertTrue(room.transfers.pending("H").isEmpty());
                route.choose(room.id,mission,actor,"KNIGHT_FIELD.RAID");
                route.choose(room.id,mission,actor,"KNIGHT_FIELD.RAID_LEAD");
                assertEquals(Stage.CONTACT_BORNANEW,mission.getCurrentStage());
                assertEquals(10,room.unrest.getPenalty());
                assertFalse(room.world.getBoolean("$lke_contactVirens"));
            }
        } finally {Global.setSector(previous);Global.setFactory(factory);Global.setSettings(settings);}
    }

    @Test void threeGuestSeatsCanResolveDifferentNativeKnightErrantEndingsWithoutAHostDialog() throws Exception {
        var previous=Global.getSector();
        var factory=Global.getFactory();
        var settings=Global.getSettings();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            for (String owner:List.of("A","B","C")) {
                var room=new Route(owner);
                Global.setSector(room.sector);
                var journey=room.adapter();
                for (String observer:List.of("H","A","B","C"))
                    if (!owner.equals(observer)) assertTrue(journey.choices(room.id,room.mission,observer).isEmpty());
                if ("A".equals(owner)) {
                    journey.choose(room.id,room.mission,owner,"KNIGHT_FIELD.ESCORT");
                    assertEquals(Stage.RETURN_TO_GILEAD,room.mission.getCurrentStage());
                } else {
                    journey.choose(room.id,room.mission,owner,"KNIGHT_FIELD.RELEASE_FAITHFUL");
                    assertEquals(Stage.RETURN_TO_GILEAD2,room.mission.getCurrentStage());
                    assertEquals(1,room.transfers.pending(owner).stream().filter(e -> e.kind().equals(NativeKnightField.TRAIT)).count());
                    if ("B".equals(owner)) journey.choose(room.id,room.mission,owner,"KNIGHT_FIELD.SUBSTITUTE");
                }
                var end="A".equals(owner)?"RETURN_GOODBYE":"B".equals(owner)?"RETURN_BODY":"THREAT";
                journey.choose(room.id,room.mission,owner,"KNIGHT_FIELD."+end);
                assertNotEquals(Stage.COMPLETED,room.mission.getCurrentStage());
                room.at.set("gilead");
                var reloaded=room.adapter();
                reloaded.choose(room.id,room.mission,owner,"KNIGHT_FIELD."+end);
                assertEquals(Stage.COMPLETED,room.mission.getCurrentStage());
                reloaded.choose(room.id,room.mission,owner,"KNIGHT_FIELD."+end);
                assertTrue(room.world.getBoolean("$lke_completed"));
                assertEquals("C".equals(owner),room.world.getBoolean("$lke_fakeBornanewDeathButToldWasJerk"));
                assertEquals("B".equals(owner),room.world.getBoolean("$lke_helpedFakeBornanewDeath"));
                assertEquals("C".equals(owner)?0:50000,room.transfers.pending(owner).stream().filter(e -> e.kind().equals("CREDITS"))
                        .mapToInt(CareerTransfers.Effect::quantity).sum());
                assertTrue(room.transfers.pending("H").isEmpty());
            }
        } finally {
            Global.setSector(previous); Global.setFactory(factory); Global.setSettings(settings);
        }
    }

    @Test void sedgeMeetingPriceAlleyFlagsAndTheologyBelongOnlyToTheActualGuestAcrossFourSeats() throws Exception {
        var previous=Global.getSector();
        var factory=Global.getFactory();
        var settings=Global.getSettings();
        try {
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            Global.setSettings(ApiProxies.whiteSettings());
            for (String actor:List.of("A","B","C")) {
                var r=new Route(actor);
                r.at.set("chalcedon");
                var initial="B".equals(actor)?Stage.GO_TO_CHALCEDON:Stage.CONTACT_RECRUITER;
                FourPlayerFieldReviewTest.field(r.mission,"currentStage",initial);
                r.mission.setStageOnGlobalFlag(Stage.CONTACT_RECRUITER,"$lke_contactRecruiter");
                r.mission.setStageOnGlobalFlag(Stage.GO_TO_MAZALOT,"$lke_gotBornanewLead");
                var route=r.adapter();
                String choice="B".equals(actor)?"MAMMONITE_FINAL":"C".equals(actor)?"SEDGE_FAITH":"SEDGE_SHOT";
                for (String wrong:List.of("H","A","B","C")) if (!actor.equals(wrong)) {
                    assertTrue(route.choices(r.id,r.mission,wrong).isEmpty());
                    route.choose(r.id,r.mission,wrong,"KNIGHT_FIELD."+choice);
                }
                assertEquals(initial,r.mission.getCurrentStage());
                assertTrue(route.choices(r.id,r.mission,actor).stream().anyMatch(option->("KNIGHT_FIELD."+choice).equals(option.id())));
                route.choose(r.id,r.mission,actor,"KNIGHT_FIELD."+choice);
                if ("B".equals(actor)) {
                    var debit=r.transfers.pending(actor).get(0);
                    assertEquals(-2000,debit.quantity());
                    r.transfers.acknowledge("H",debit.id(),"APPLIED");
                    route.advance(Map.of(r.id,r.mission));
                    assertEquals(Stage.GO_TO_CHALCEDON,r.mission.getCurrentStage());
                    assertEquals("APPLIED",r.transfers.apply(actor,debit,r.guest));
                    assertEquals("APPLIED",r.transfers.apply(actor,debit,r.guest));
                    assertEquals(8000f,r.credits.get());
                    r.transfers.acknowledge(actor,debit.id(),"APPLIED");
                    route=r.adapter();
                    route.advance(Map.of(r.id,r.mission));
                    assertEquals(Stage.CONTACT_RECRUITER,r.mission.getCurrentStage());
                    assertTrue(route.choices(r.id,r.mission,actor).isEmpty());
                    r.markets.get("chalcedon").getMemoryWithoutUpdate().unset("$lkeMeetingWait");
                    route.choose(r.id,r.mission,actor,"KNIGHT_FIELD.SEDGE_SHOT");
                }
                route=r.adapter();
                route.advance(Map.of(r.id,r.mission));
                assertEquals(Stage.GO_TO_MAZALOT,r.mission.getCurrentStage());
                assertEquals("B".equals(actor),r.world.getBoolean("$lke_sedgeKilledMammonite"));
                assertFalse(r.world.getBoolean("$shotSedge"));
                var pending=r.transfers.pending(actor);
                if ("C".equals(actor)) {
                    var contact=pending.stream().filter(e->"sedge-contact-faith".equals(e.item())).findFirst().orElseThrow();
                    assertEquals("WAIT",r.transfers.apply(actor,contact,r.guest));
                }
                for (var effect:pending) {
                    if (!(NativeKnightField.TRAIT.equals(effect.kind()) || effect.item().startsWith("$"))) continue;
                    for (String wrong:List.of("H","A","B","C")) if (!actor.equals(wrong)) {
                        assertEquals("REFUSED",r.transfers.apply(wrong,effect,r.guest));
                        assertTrue(r.transfers.pending(wrong).isEmpty());
                    }
                    assertEquals("APPLIED",r.transfers.apply(actor,effect,r.guest));
                    assertEquals("APPLIED",r.transfers.apply(actor,effect,r.guest));
                }
                assertEquals(!"C".equals(actor),r.pilot.getBoolean("$shotSedge"));
                assertEquals(!"C".equals(actor),r.pilot.getBoolean("$killedSedge"));
                assertEquals("B".equals(actor),r.pilot.getBoolean("$shotSedgeOutside"));
                assertEquals("A".equals(actor)?1:"B".equals(actor)?3:0,r.pilot.getInt("$ethosRuthless"));
                assertEquals("C".equals(actor)?1:-1,r.pilot.getInt("$luddicAttitudePather"));
                assertEquals("C".equals(actor),r.pilot.getBoolean("$agreedWithSedgeTheology"));
                assertTrue(route.choices(r.id,r.mission,actor).stream().noneMatch(option->option.id().contains("SEDGE")));
            }
        } finally { Global.setSector(previous); Global.setFactory(factory); Global.setSettings(settings); }
    }

    private static final class Route {
        final String holder;
        final String id=UUID.randomUUID().toString();
        final Map<String,Object> save=new HashMap<>();
        final Map<String,MarketAPI> markets=new LinkedHashMap<>();
        final CareerTransfers transfers=new CareerTransfers(save,"room");
        final LuddicKnightErrant mission=new LuddicKnightErrant();
        final RecentUnrest unrest=new RecentUnrest();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI world=ApiProxies.memory(new HashMap<>());
        final MemoryAPI local = ApiProxies.memory(new HashMap<>());
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.GLOBAL, world, MemKeys.LOCAL, local);
        final List<Object> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final AtomicReference<PersonAPI> contact = new AtomicReference<>();
        final AtomicBoolean jaspisHidden = new AtomicBoolean(true);
        final AtomicBoolean hostElsewhere = new AtomicBoolean(false);
        final InteractionDialogAPI dialog;
        final PersonAPI jaspis;
        final PersonAPI sedge;
        final MutableValue credits=new MutableValue(10000f);
        final MemoryAPI pilot;
        final AtomicReference<String> at=new AtomicReference<>("mazalot");
        final SectorAPI sector;
        final CampaignFleetAPI guest;
        Route(String actor) throws Exception {
            holder=actor;
            var values=new HashMap<String,Object>();
            pilot=proxy(MemoryAPI.class,(name,args)->switch(name) {
                case "getBoolean" -> Boolean.TRUE.equals(values.get(args[0]));
                case "getInt" -> values.getOrDefault(args[0],0);
                case "set" -> values.put((String)args[0],args[1]);
                default -> null;
            });
            var location=proxy(LocationAPI.class,(name,args)->"getFleets".equals(name)?List.of():null);
            var point=new Vector2f(30,0);
            var entry=proxy(CommDirectoryEntryAPI.class,(name,args)->switch (name) {
                case "isHidden" -> jaspisHidden.get();
                case "setHidden" -> { jaspisHidden.set((boolean) args[0]); yield null; }
                default -> null;
            });
            var directory=proxy(CommDirectoryAPI.class,(name,args)->"getEntryForPerson".equals(name)?entry:null);
            for (String id:List.of("mazalot","chalcedon","gilead")) {
                var flags=ApiProxies.memory(new HashMap<>());
                var token=proxy(PlanetAPI.class,(name,args)->switch(name) {
                    case "getId" -> id+"-entity";
                    case "getMarket" -> markets.get(id);
                    case "isAlive" -> true;
                    case "getContainingLocation" -> location;
                    case "getLocation", "getLocationInHyperspace" -> point;
                    case "getActivePerson" -> contact.get();
                    default -> null;
                });
                var system = proxy(StarSystemAPI.class, (name, args) -> "getHyperspaceAnchor".equals(name) ? token : null);
                markets.put(id,proxy(MarketAPI.class,(name,args)->switch(name){
                    case "getId" -> id;
                    case "isInEconomy" -> true;
                    case "getPrimaryEntity", "getPlanetEntity" -> token;
                    case "getStarSystem" -> system;
                    case "getLocationInHyperspace" -> point;
                    case "getFactionId" -> switch (id) { case "gilead" -> Factions.LUDDIC_CHURCH; case "mazalot" -> Factions.PERSEAN; default -> Factions.LUDDIC_PATH; };
                    case "hasTag" -> "gilead".equals(id) && Tags.LUDDIC_SHRINE.equals(args[0]);
                    case "getCommDirectory" -> directory;
                    case "getCondition" -> proxy(MarketConditionAPI.class,(name2,args2)->name2.equals("getPlugin")?unrest:null);
                    case "getMemoryWithoutUpdate" -> flags;
                    default -> null;
                }));
            }
            var witness=new MarketRaidContractCrossTest.Port("H",false);
            var jaspisMemory = ApiProxies.memory(new HashMap<>());
            jaspis=proxy(PersonAPI.class,(name,args)->switch(name){
                case "getName" -> witness.issuer().getName();
                case "getGender" -> witness.issuer().getGender();
                case "getFaction" -> witness.faction;
                case "getId" -> "jaspis";
                case "getMarket" -> markets.get("gilead");
                case "getMemoryWithoutUpdate" -> jaspisMemory;
                default -> null;
            });
            var born=proxy(PersonAPI.class,(name,args)->switch(name){
                case "getName" -> witness.issuer().getName();
                case "getGender" -> witness.issuer().getGender();
                case "getFaction" -> witness.faction;
                case "getId" -> "bornanew";
                default -> null;
            });
            var virens=proxy(PersonAPI.class,(name,args)->switch(name) {
                case "getName" -> witness.issuer().getName();
                case "getGender" -> witness.issuer().getGender();
                case "getFaction" -> witness.faction;
                case "getId" -> "virens";
                case "getMarket" -> markets.get("mazalot");
                default -> null;
            });
            var pather=proxy(FactionAPI.class,(name,args)->"getId".equals(name)?"luddic_path":null);
            sedge=proxy(PersonAPI.class,(name,args)->switch(name) {
                case "getName" -> witness.issuer().getName();
                case "getGender" -> witness.issuer().getGender();
                case "getFaction" -> pather;
                case "getId" -> "sedge";
                case "getMarket" -> markets.get("chalcedon");
                default -> null;
            });
            var known = Map.of(People.SEDGE, sedge, People.JASPIS, jaspis, People.BORNANEW, born, People.VIRENS, virens);
            var people=proxy(ImportantPeopleAPI.class,(name,args)->switch (name) {
                case "getPerson" -> known.get(args[0]);
                case "getData" -> proxy(ImportantPeopleAPI.PersonDataAPI.class, (method, values1) ->
                        "getPerson".equals(method) ? known.get(args[0]) : null);
                default -> null;
            });
            var clock=proxy(CampaignClockAPI.class,(name,args)->"getTimestamp".equals(name)?1000L:null);
            var cargo=proxy(CargoAPI.class,(name,args)->"getCredits".equals(name)?credits:null);
            var fleetData=proxy(FleetDataAPI.class,(name,args)->"getMembersListCopy".equals(name) ? List.of() : null);
            guest=proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> point;
                case "getLocationInHyperspace" -> new Vector2f(100_000, 0);
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var rules = (InteractionDialogPlugin) Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class},
                    (object, method, args) -> method.getName().equals("getMemoryMap") ? scopes : null);
            var options = proxy(OptionPanelAPI.class, (name, args) -> "hasOption".equals(name) && args[0].equals(local.getString("$option")));
            dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getPlugin" -> rules;
                case "getInteractionTarget" -> markets.get("gilead").getPrimaryEntity();
                case "getOptionPanel" -> options;
                default -> null;
            });
            var econ=proxy(EconomyAPI.class,(name,args)->"getMarket".equals(name)?markets.get(args[0]):null);
            sector=proxy(SectorAPI.class,(name,args)->switch(name) {
                case "getEntityById" -> markets.values().stream().map(MarketAPI::getPrimaryEntity)
                        .filter(site->site.getId().equals(args[0])).findFirst().orElse(null);
                case "getEconomy" -> econ;
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> world;
                case "getPlayerMemoryWithoutUpdate" -> pilot;
                case "getPlayerFleet" -> hostElsewhere.get() ? witness.personal : guest;
                case "getClock" -> clock;
                case "getImportantPeople" -> people;
                case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, values1) ->
                        "getCurrentInteractionDialog".equals(method) ? dialog : null);
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getIntelManager" -> proxy(IntelManagerAPI.class, (method, values1) -> {
                    if ("addIntel".equals(method)) intel.add(values1[0]);
                    return "getIntel".equals(method) ? intel : null;
                });
                default -> null;
            });
            Global.setSector(sector);
            for (var item:markets.entrySet())
                NativeContactProductionLifecycleTest.field(LuddicKnightErrant.class,mission,item.getKey(),item.getValue());
            NativeContactProductionLifecycleTest.field(LuddicKnightErrant.class,mission,"bornanew",born);
            NativeContactProductionLifecycleTest.field(LuddicKnightErrant.class,mission,"nile_virens",virens);
            NativeContactProductionLifecycleTest.field(LuddicKnightErrant.class,mission,"jaspis",jaspis);
            FourPlayerFieldReviewTest.field(mission,"currentStage",Stage.CONTACT_BORNANEW);
            FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
            mission.setStageOnGlobalFlag(Stage.RETURN_TO_GILEAD,"$lke_foundBornanew");
            mission.setStageOnGlobalFlag(Stage.RETURN_TO_GILEAD2,"$lke_foundBornanew2");
            mission.setStageOnGlobalFlag(Stage.COMPLETED,"$lke_completed");
            world.set("$lke_ref",mission);
        }

        void present(String option) { local.set("$option", option); }
        NativeKnightField adapter() {
            return new NativeKnightField(sector,"H",transfers,actor -> holder.equals(actor)?guest:null,
                    (actor,place) -> holder.equals(actor) && at.get().equals(place),Map.of(id,holder));
        }
    }
}
