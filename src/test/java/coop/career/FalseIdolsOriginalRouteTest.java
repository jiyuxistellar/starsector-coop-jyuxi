package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class FalseIdolsOriginalRouteTest {
    private final com.fs.starfarer.api.FactoryAPI factory = Global.getFactory();
    private final com.fs.starfarer.api.SettingsAPI settings = Global.getSettings();
    private final SectorAPI previous = Global.getSector();
    private final List<String> seats = List.of("H","A","B","C");

    @BeforeEach void prepareApi() {
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach void restoreApi() {
        Global.setSector(previous);
        Global.setFactory(factory);
        Global.setSettings(settings);
    }

    @Test void separateGuestsCanObtainTheOneOriginalRelicByStealthAllianceOrAnAuthenticatedRaid() throws Exception {
        for (String actor : seats.subList(1,4)) {
            var f = new Fixture(actor);
            var lead = f.leads();
            f.stage(Stage.PICK_UP_BORNANEW);
            assertFalse(lead.choose(f.mission,"H",FalseIdolsLead.PREFIX + "PICKUP"));
            assertTrue(lead.choose(f.mission,actor,FalseIdolsLead.PREFIX + "PICKUP"));
            f.dock = "olinadu";
            String route = "A".equals(actor) ? "STEAL" : "B".equals(actor) ? "HORUS" : "RAID";
            for (String peer : seats) if (!actor.equals(peer)) assertTrue(lead.cards(f.mission,peer).isEmpty());
            assertTrue(lead.choose(f.mission,actor,FalseIdolsLead.PREFIX + route));
            if ("B".equals(actor)) {
                assertEquals(Stage.TALK_TO_HORUS,f.mission.getCurrentStage());
                assertTrue(FalseIdolsVisits.act(f.sector,f.mission,actor,"TALK_TO_HORUS"));
                f.global.set("$bffi_gotPartyInvite",true);
                f.mission.checkStageChangesAndTriggers(null,null);
            }
            assertEquals(Stage.ATTEND_A_PARTY,f.mission.getCurrentStage());
            String take = "A".equals(actor) ? "STEAL_RELIC" : "B".equals(actor) ? "HORUS_OPEN" : "RAID_RELIC";
            var choices = f.choices();
            assertFalse(choices.choose(f.mission,"H",f.fleet,FalseIdolsChoices.PREFIX + take));
            assertTrue(choices.choose(f.mission,actor,f.fleet,FalseIdolsChoices.PREFIX + take));
            if ("C".equals(actor)) {
                var permission = f.transfers.pending(actor).stream().filter(effect -> effect.kind().equals(AcademyContactRaid.KIND)).findFirst().orElseThrow();
                assertEquals("OLINADU_RELIC",permission.item());
                assertEquals("olinadu-entity",permission.payload());
                assertEquals(100f,AcademyContactRaid.OLINADU_RELIC.difficulty());
                assertEquals(3000,AcademyContactRaid.OLINADU_RELIC.experience());
                f.transfers.acknowledge("B",permission.id(),"APPLIED");
                f.tick();
                assertEquals(Stage.ATTEND_A_PARTY,f.mission.getCurrentStage());
                f.transfers.acknowledge(actor,permission.id(),"APPLIED");
                f.tick();
                f.tick();
                assertTrue(FalseIdolsChoices.rewardReserved(f.sector,"original"));
                assertEquals(2f,f.ports.get("olinadu").getMemoryWithoutUpdate().getFloat(MemFlags.MARKET_EXTRA_SUSPICION));
            }
            assertEquals(Stage.TALK_TO_ENGINEER,f.mission.getCurrentStage());
            assertFalse(f.choices().choose(f.mission,actor,f.fleet,FalseIdolsChoices.PREFIX + take));
            assertEquals("A".equals(actor),f.global.getBoolean("$bffi_stoleRelic"));
            assertEquals("B".equals(actor) ? 2 : 0,f.transfers.pending(actor).stream()
                    .filter(effect -> effect.kind().equals(PersonalStoryStanding.KIND)).count());
            for (String peer : seats) if (!actor.equals(peer)) assertTrue(f.transfers.pending(peer).isEmpty());
        }
    }

    @Test void pondAndTheEndingUsePersonalHistoryAndDoNotReissueTheReward() throws Exception {
        for (String actor : seats.subList(1,4)) {
            var f = new Fixture(actor);
            f.stage(Stage.GO_TO_CHALCEDON);
            f.dock = "chalcedon";
            var lead = f.leads();
            lead.observe("H",Map.of("falseIdolsPreviousSedge",1));
            assertTrue(lead.cards(f.mission,actor).isEmpty());
            lead.observe(actor,Map.of("falseIdolsPreviousSedge","C".equals(actor) ? 0 : 1));
            String route = "A".equals(actor) ? "KNIGHTS" : "B".equals(actor) ? "MENES_KIND" : "SEDGE";
            assertFalse(lead.choose(f.mission,"H",FalseIdolsLead.PREFIX + route));
            assertTrue(lead.choose(f.mission,actor,FalseIdolsLead.PREFIX + route));
            assertFalse(lead.choose(f.mission,actor,FalseIdolsLead.PREFIX + route));
            assertEquals(1,f.stations.get());
            assertEquals(Stage.INVESTIGATE_PATHER_STATION,f.mission.getCurrentStage());
            assertEquals("C".equals(actor),f.global.getBoolean("$bornanewWasShotBySedge"));
            var flags = f.transfers.pending(actor).stream().filter(effect -> effect.kind().equals(FalseIdolsLead.FLAG)).toList();
            assertEquals(1,flags.size());
            assertEquals("APPLIED",f.transfers.apply(actor,flags.get(0),f.fleet));
            assertEquals("C".equals(actor),f.personal.getBoolean("$killedSedge"));

            boolean lostBornanew = !"A".equals(actor);
            boolean settled = "C".equals(actor);
            var reward = new CareerTransfers.Effect("story.site." + UUID.randomUUID() + ".idols",actor,NativeIndependentStory.IDOLS_AWARD,
                    "",settled ? "settlement" : "",lostBornanew ? 2 : 1);
            assertEquals("APPLIED",f.transfers.apply(actor,reward,f.fleet));
            assertEquals("APPLIED",new CareerTransfers(f.data,"room").apply(actor,reward,f.fleet));
            assertEquals(lostBornanew ? 2 : 1,f.points.get());
            assertEquals(settled ? 0f : 50_000f,f.credits.get());
        }
    }

    private static final class Fixture {
        final Map<String,Object> data = new HashMap<>();
        final Map<String,MarketAPI> ports = new HashMap<>();
        final Map<String,PersonAPI> people = new HashMap<>();
        final Map<String,SectorEntityToken> entities = new HashMap<>();
        final CareerTransfers transfers = new CareerTransfers(data,"room");
        final MemoryAPI global = ApiProxies.memory(new HashMap<>()), personal = ApiProxies.memory(new HashMap<>());
        final AtomicInteger stations = new AtomicInteger(), points = new AtomicInteger();
        final com.fs.starfarer.api.util.MutableValue credits = new com.fs.starfarer.api.util.MutableValue();
        final BornanewFilesFalseIdols mission;
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        final String owner;
        String dock = "hesperus";

        Fixture(String actor) throws Exception {
            owner = actor;
            var location = proxy(LocationAPI.class,(name,args) -> "getFleets".equals(name) ? List.of() : null);
            for (String id : List.of("olinadu","kazeron","chalcedon","hesperus")) {
                var memory = new HashMap<String,Object>();
                var flags = proxy(MemoryAPI.class,(name,args) -> switch(name) {
                    case "set" -> { memory.put((String)args[0],args[1]); yield null; }
                    case "getFloat" -> memory.getOrDefault(args[0],0f);
                    default -> null;
                });
                var entry = proxy(CommDirectoryEntryAPI.class,(name,args) -> null);
                var directory = proxy(CommDirectoryAPI.class,(name,args) -> "getEntryForPerson".equals(name) ? entry : null);
                var entity = proxy(SectorEntityToken.class,(name,args) -> switch(name) {
                    case "getId" -> id + "-entity";
                    case "isAlive" -> true;
                    case "getMarket" -> ports.get(id);
                    case "getContainingLocation" -> location;
                    case "getLocation" -> new Vector2f();
                    default -> null;
                });
                entities.put(entity.getId(),entity);
                String faction = "hesperus".equals(id) ? Factions.LUDDIC_CHURCH : "chalcedon".equals(id) ? Factions.LUDDIC_PATH : Factions.PERSEAN;
                ports.put(id,proxy(MarketAPI.class,(name,args) -> switch(name) {
                    case "getId" -> id;
                    case "isInEconomy" -> true;
                    case "getFactionId" -> faction;
                    case "getPrimaryEntity" -> entity;
                    case "getCommDirectory" -> directory;
                    case "getPeopleCopy" -> new ArrayList<>(people.values());
                    case "getMemoryWithoutUpdate" -> flags;
                    default -> null;
                }));
            }
            Map.of("bornanew","hesperus","menes_yaribay","olinadu","horus_yaribay","kazeron","ulmus_pond","olinadu","sedge","chalcedon")
                    .forEach((id,port) -> {
                var market = ports.get(port);
                var faction = proxy(FactionAPI.class,(name,args) -> "getId".equals(name) ? market.getFactionId() : null);
                people.put(id,proxy(PersonAPI.class,(name,args) -> switch(name) {
                    case "getId" -> id;
                    case "getMarket" -> market;
                    case "getFaction" -> faction;
                    case "getName" -> new FullName("Native",id,FullName.Gender.MALE);
                    case "getGender" -> FullName.Gender.MALE;
                    default -> null;
                }));
            });
            var cargo = proxy(CargoAPI.class,(name,args) -> "getCredits".equals(name) ? credits : null);
            var fleetData = proxy(FleetDataAPI.class,(name,args) -> null);
            fleet = proxy(CampaignFleetAPI.class,(name,args) -> switch(name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class,(name,args) -> "getMarket".equals(name) ? ports.get(args[0]) : null);
            var officialPeople = proxy(ImportantPeopleAPI.class,(name,args) -> "getPerson".equals(name) ? people.get(args[0]) : null);
            var stats = proxy(MutableCharacterStatsAPI.class,(name,args) -> switch(name) {
                case "getStoryPoints" -> points.get();
                case "addStoryPoints" -> { points.addAndGet((int)args[0]); yield null; }
                default -> null;
            });
            sector = proxy(SectorAPI.class,(name,args) -> switch(name) {
                case "getPersistentData" -> data;
                case "getEconomy" -> economy;
                case "getMemoryWithoutUpdate" -> global;
                case "getPlayerMemoryWithoutUpdate" -> personal;
                case "getImportantPeople" -> officialPeople;
                case "getEntityById" -> entities.get(args[0]);
                case "getPlayerStats" -> stats;
                case "getPlayerFleet" -> fleet;
                default -> null;
            });
            Global.setSector(sector);
            var mem = ApiProxies.memory(new HashMap<>());
            mem.set("$bffi_patherStationTarget",true);
            var station = proxy(SectorEntityToken.class,(name,args) -> "getMemoryWithoutUpdate".equals(name) ? mem : null);
            var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafe.setAccessible(true);
            var nativeStation = (LuddicPathBaseIntel)((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(LuddicPathBaseIntel.class);
            NativeContactProductionLifecycleTest.field(LuddicPathBaseIntel.class,nativeStation,"entity",station);
            mission = new BornanewFilesFalseIdols() {
                @Override protected boolean callAction(String action,String rule,InteractionDialogAPI dialog,List<com.fs.starfarer.api.util.Misc.Token> params,Map<String,MemoryAPI> scopes) {
                    if (!"spawnPatherBase".equals(action)) return super.callAction(action,rule,dialog,params,scopes);
                    patherStation = nativeStation;
                    stations.incrementAndGet();
                    return true;
                }
            };
            mission.setMissionId("bffi");
            global.set(FalseIdolsChoices.REF,mission);
            data.put(NativeCareerMissions.REFERENCES,Map.of("original",mission));
            FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
            for (String market : List.of("olinadu","kazeron","chalcedon")) bind(market,ports.get(market));
            for (String person : List.of("bornanew","menes_yaribay","horus_yaribay","ulmus_pond")) bind(person,people.get(person));
            mission.connectWithGlobalFlag(Stage.PICK_UP_BORNANEW,Stage.MEET_MENES_YARIBAY,"$bffi_goMeetMenesYaribay");
            mission.setStageOnGlobalFlag(Stage.ATTEND_A_PARTY,"$bffi_gotPartyInvite");
            mission.setStageOnGlobalFlag(Stage.TALK_TO_HORUS,"$bffi_goTalkToHorus");
            mission.setStageOnGlobalFlag(Stage.TALK_TO_ENGINEER,"$bffi_talkToEngineer");
            mission.setStageOnGlobalFlag(Stage.INVESTIGATE_PATHER_STATION,"$bffi_investigatePatherStation");
        }

        private void bind(String field,Object value) throws Exception {NativeContactProductionLifecycleTest.field(BornanewFilesFalseIdols.class,mission,field,value);}
        void stage(Stage stage) throws Exception {FourPlayerFieldReviewTest.field(mission,"currentStage",stage);}
        boolean docked(String actor,String port) {return owner.equals(actor) && dock.equals(port);}
        FalseIdolsLead leads() {return new FalseIdolsLead(sector,transfers,this::docked,actor -> fleet);}
        FalseIdolsChoices choices() {return new FalseIdolsChoices(sector,this::docked,transfers);}
        void tick() {choices().advance(Map.of("original",mission),Map.of("original",owner));}
    }
}
