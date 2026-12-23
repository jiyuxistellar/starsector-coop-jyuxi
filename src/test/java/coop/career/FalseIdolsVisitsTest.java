package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.util.MutableValue;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class FalseIdolsVisitsTest {
    final SettingsAPI settings=Global.getSettings();final SectorAPI prior=Global.getSector();final FactoryAPI factory=Global.getFactory();
    @BeforeEach void start(){Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());}
    @AfterEach void end(){Global.setSector(prior);Global.setSettings(settings);Global.setFactory(factory);}
    @TestFactory Stream<DynamicTest> visitingGuestUsesTheNativePersonOrMarketAndKeepsTheirCourse() {
        return List.of("A","B","C").stream().flatMap(actor->Stream.of(Stage.TALK_TO_HORUS,Stage.TALK_TO_ENGINEER,Stage.TALK_TO_ULMUS_POND).flatMap(from->
                (from==Stage.TALK_TO_ENGINEER?Stream.of("native",FalseIdolsEngineer.PAY,FalseIdolsEngineer.OBJECT,"late-refund"):Stream.of("native"))
                        .map(answer->DynamicTest.dynamicTest(from+" / "+actor+" / "+answer,()->{
            var w=new FourPlayerFieldReviewTest.World();
            var stock=coop.career.fixtures.CareerEngineFixture.sector(w.save,new ArrayList<>());
            var people=new HashMap<String,PersonAPI>();var locations=new HashMap<String,MarketAPI>();
            boolean[] hidden={false};
            var dirEntry=proxy(CommDirectoryEntryAPI.class,(n,a)->{if(n.equals("setHidden"))hidden[0]=(boolean)a[0];return null;});
            var dir=proxy(CommDirectoryAPI.class,(n,a)->n.equals("getEntryForPerson")?dirEntry:null);
            var planet=proxy(PlanetAPI.class,(n,a)->switch(n){case "getId"->"dest";case "getMarket"->locations.get("chalcedon");case "isAlive"->true;default->null;});
            var econ=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")?locations.get(a[0]):null);
            var ip=proxy(ImportantPeopleAPI.class,(n,a)->n.equals("getPerson")?people.get(a[0]):null);
            var courses=new ArrayList<Object>();
            var credits=new MutableValue(30_000f);
            var cargo=proxy(CargoAPI.class,(key,args)->"getCredits".equals(key)?credits:null);
            var fleetData=proxy(FleetDataAPI.class,(key,args)->null);
            var fleet=proxy(CampaignFleetAPI.class,(key,args)->switch(key) {
                case "isAlive" -> true;
                case "getLocation" -> w.destination;
                case "getContainingLocation" -> w.loc;
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var s=proxy(SectorAPI.class,(n,a)->switch(n){
                case "getPlayerFleet"->fleet;case "getMemoryWithoutUpdate","getMemory"->w.global;case "getPersistentData"->w.save;case "getImportantPeople"->ip;
                case "getEconomy"->econ;case "getEntityById"->"dest".equals(a[0])?planet:null;case "getListenerManager"->stock.getListenerManager();
                case "getIntelManager"->stock.getIntelManager();case "getCampaignUI"->stock.getCampaignUI();case "getPlayerMemoryWithoutUpdate"->w.personal;
                case "layInCourseFor"->{courses.add(a[0]);yield null;}default->null;});
            for(String id:List.of("asher","chalcedon")) locations.put(id,proxy(MarketAPI.class,(n,a)->switch(n){
                case "getId"->id;case "isInEconomy"->true;case "getCommDirectory"->dir;case "getPrimaryEntity"->w.array;
                case "getPlanetEntity"->id.equals("chalcedon")?planet:null;case "getPeopleCopy"->new ArrayList<>(people.values());default->null;}));
            var faction=proxy(FactionAPI.class,(key,args)->"getId".equals(key)?"independent":null);
            for(String id:List.of("horus_yaribay","ulmus_pond","nanoforge_engineer"))people.put(id,proxy(PersonAPI.class,(n,a)->switch(n) {
                case "getId" -> id;
                case "getMarket" -> locations.get("asher");
                case "getFaction" -> faction;
                case "getName" -> new FullName("Oya","Tanaica",FullName.Gender.FEMALE);
                case "getGender" -> FullName.Gender.FEMALE;
                default -> null;
            }));
            Global.setSector(s);
            var m=new BornanewFilesFalseIdols();m.setMissionId("bffi");
            w.save.put(NativeCareerMissions.REFERENCES,Map.of("one",m));w.global.set("$bffi_ref",m);
            FourPlayerFieldReviewTest.field(m,"currentStage",from);FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
            NativeContactProductionLifecycleTest.field(BornanewFilesFalseIdols.class,m,"chalcedon",locations.get("chalcedon"));
            var mark=new BaseHubMission.ImportanceData();mark.memory=w.marker;
            boolean engineer=from==Stage.TALK_TO_ENGINEER, pond=from==Stage.TALK_TO_ULMUS_POND;
            mark.flag=engineer?"$bffi_talkToEngineer":pond?"$bffi_talkToUlmusPond":"$bffi_talkToHorusAboutMenesParty";
            if(engineer)mark.market=locations.get("asher");else mark.person=people.get(pond?"ulmus_pond":"horus_yaribay");
            w.marker.set(mark.flag,true);m.getData(from).important.add(mark);
            var to=engineer?Stage.TALK_TO_ULMUS_POND:pond?Stage.GO_TO_CHALCEDON:Stage.ATTEND_A_PARTY;
            String flag=engineer?"$bffi_talkToUlmusPond":pond?"$bffi_followUlmusPond":"$bffi_gotPartyInvite";
            m.connectWithGlobalFlag(from,to,flag);
            var board=new NativeStoryWaypoints(s,"H",id->fleet,(id,port)->id.equals(actor)&&port.equals("asher"),new CareerTransfers(w.save,"H"));
            if (!"native".equals(answer)) {
                var effects=new CareerTransfers(w.save,"session");
                var choices=board.choices(m,actor,actor,null);
                assertTrue(choices.stream().anyMatch(item->FalseIdolsEngineer.PAY.equals(item.id())));
                assertFalse(choices.stream().anyMatch(item->FalseIdolsEngineer.OBJECT.equals(item.id())));
                var packet=new HashMap<String,Object>();
                FalseIdolsEngineer.write(s,packet);
                board.engineer().observe(actor,packet);
                assertTrue(board.choices(m,actor,actor,null).stream().anyMatch(item->FalseIdolsEngineer.OBJECT.equals(item.id())));
                String action="late-refund".equals(answer)?FalseIdolsEngineer.PAY:answer;
                for (String other:List.of("H","A","B","C")) if (!actor.equals(other)) {
                    board.execute(m,actor,other,action,null);
                    assertTrue(effects.pending(other).isEmpty());
                }
                board.execute(m,actor,actor,action,null);
                if (FalseIdolsEngineer.PAY.equals(action)) {
                    var fee=effects.pending(actor).get(0);
                    assertEquals(-10_000,fee.quantity());
                    assertEquals(from,m.getCurrentStage());
                    assertTrue(board.choices(m,actor,actor,null).isEmpty());
                    effects.acknowledge("H",fee.id(),"APPLIED");
                    board.reconcile(Map.of("one",m),Map.of("one",actor));
                    assertEquals(from,m.getCurrentStage());
                    assertEquals("APPLIED",effects.apply(actor,fee,fleet));
                    assertEquals("APPLIED",effects.apply(actor,fee,fleet));
                    assertEquals(20_000f,credits.get());
                    effects.acknowledge(actor,fee.id(),"APPLIED");
                    if ("late-refund".equals(answer)) w.global.unset("$bffi_ref");
                    board=new NativeStoryWaypoints(s,"H",id->fleet,(id,port)->id.equals(actor)&&port.equals("asher"),new CareerTransfers(w.save,"H"));
                    board.reconcile(Map.of("one",m),Map.of("one",actor));
                    board.reconcile(Map.of("one",m),Map.of("one",actor));
                    if ("late-refund".equals(answer)) {
                        var refund=effects.pending(actor).get(0);
                        assertEquals(10_000,refund.quantity());
                        assertEquals("APPLIED",effects.apply(actor,refund,fleet));
                        assertEquals("APPLIED",effects.apply(actor,refund,fleet));
                        assertEquals(30_000f,credits.get());
                        assertEquals(from,m.getCurrentStage());
                        return;
                    }
                } else {
                    assertEquals(30_000f,credits.get());
                    assertEquals(1,effects.pending(actor).stream().filter(e->PersonalStoryStanding.KIND.equals(e.kind())).count());
                    assertEquals(1,effects.pending(actor).stream().filter(e->"$ethosOrder".equals(e.item())).count());
                }
                assertEquals(to,m.getCurrentStage());
                assertTrue(w.global.getBoolean(flag));
                assertEquals(1,effects.pending(actor).stream().filter(e->FalseIdolsVisits.MET.equals(e.kind())).count());
                assertTrue(effects.pending("H").isEmpty());
                return;
            }
            assertNull(board.choice(m,actor,"foreign",null));var choice=board.choice(m,actor,actor,null);assertNotNull(choice);
            board.execute(m,actor,actor,choice.id(),null);assertEquals(to,m.getCurrentStage());assertTrue(w.global.getBoolean(flag));
            assertEquals(pond,hidden[0]);assertTrue(courses.isEmpty());
            var effects=new CareerTransfers(w.save,"session");var pending=effects.pending(actor);
            if(engineer||pond){
                assertEquals(1,pending.size());var e=pending.get(0);assertEquals("REFUSED",effects.apply("foreign",e,fleet));
                assertEquals("APPLIED",effects.apply(actor,e,fleet));assertEquals("APPLIED",new CareerTransfers(w.save,"session").apply(actor,e,fleet));
                assertEquals(pond?List.of(planet):List.of(),courses);assertEquals(engineer,w.personal.getBoolean("$metTanaica"));
            }else{assertTrue(pending.isEmpty());assertTrue(w.global.getBoolean("$bffi_horusToParty"));}
        }))));
    }
}
