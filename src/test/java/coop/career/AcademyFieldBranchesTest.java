package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.*;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class AcademyFieldBranchesTest {
    final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();
    final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    final SectorAPI sector=Global.getSector();
    @BeforeEach void prepare(){Global.setFactory(CareerEngineFixture.factory());Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setFactory(factory);Global.setSettings(settings);Global.setSector(sector);}
    private static void mark(BaseHubMission mission,Object stage,FourPlayerFieldReviewTest.World w,String flag){
        var mark=new BaseHubMission.ImportanceData();
        mark.flag=flag;mark.memory=w.marker;mark.entity=w.array;
        mission.getData(stage).important.add(mark);
    }
    @TestFactory Stream<DynamicTest> outposts(){
        return List.of("A","B","C").stream().flatMap(actor->Arrays.stream(GAOutpost.Variation.values()).map(v->DynamicTest.dynamicTest(actor+" outpost "+v,()->{
            var w=new FourPlayerFieldReviewTest.World();Global.setSector(w.sector);var m=new GAOutpost();m.setMissionId("gaOp");
            FourPlayerFieldReviewTest.field(m,"currentStage",GAOutpost.Stage.GO_TO_OUTPOST);
            FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
            NativeContactProductionLifecycleTest.field(GAOutpost.class,m,"variation",v);
            m.setCreditReward(1500);mark(m,GAOutpost.Stage.GO_TO_OUTPOST,w,"$gaOp_targetPlanet");
            mark(m,GAOutpost.Stage.RETURN_TO_ACADEMY,w,"$gaOp_returnHere");
            w.marker.set("$gaOp_targetPlanet",true);w.global.set("$gaOp_ref",m);
            w.save.put(NativeCareerMissions.REFERENCES,Map.of("quote",m));
            m.connectWithGlobalFlag(GAOutpost.Stage.GO_TO_OUTPOST,GAOutpost.Stage.RETURN_TO_ACADEMY,"$gaOp_needToReturn");
            m.setStageOnGlobalFlag(GAOutpost.Stage.COMPLETED,"$gaOp_completed");
            var f=new NativeFieldContracts(w.sector,"H",new CareerTransfers(w.save,"H"),p->w.fleet(w.destination),(p,market)->true);
            var opt=f.choice("quote",m,actor,actor,null);assertNotNull(opt);
            for(var other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor)){
                assertNull(f.choice("quote",m,actor,other,null));f.execute("quote",m,actor,other,opt.id(),null);
                assertEquals(GAOutpost.Stage.GO_TO_OUTPOST,m.getCurrentStage());
            }
            f.execute("quote",m,actor,actor,opt.id(),null);
            if(v!=GAOutpost.Variation.BASIC){
                assertEquals(GAOutpost.Stage.RETURN_TO_ACADEMY,m.getCurrentStage());
                var finish=f.choice("quote",m,actor,actor,null);assertNotNull(finish);f.execute("quote",m,actor,actor,finish.id(),null);
                f.execute("quote",m,actor,actor,finish.id(),null);
            }
            assertEquals(GAOutpost.Stage.COMPLETED,m.getCurrentStage());assertEquals(v==GAOutpost.Variation.ROGUE_AI?3000:1500,m.getCreditsReward());
        })));
    }
    @TestFactory Stream<DynamicTest> finalMacarioReport(){
        return List.of("A","B","C").stream().map(actor->DynamicTest.dynamicTest(actor+" final report",()->{
            var w=new FourPlayerFieldReviewTest.World();
            var sector=CareerEngineFixture.sector(w.save,new ArrayList<>());Global.setSector(sector);
            var global=sector.getMemoryWithoutUpdate();
            var m=new TheUsurpers();m.setMissionId("sdtu");
            FourPlayerFieldReviewTest.field(m,"currentStage",TheUsurpers.Stage.DELIVER_NEWS);
            NativeContactProductionLifecycleTest.field(TheUsurpers.class,m,"xpRewardHigh",12000);
            m.addSuccessStages(TheUsurpers.Stage.COMPLETED);m.setXPReward(0);m.setCreditReward(0);
            m.setRepFactionChangesNone();m.setRepPersonChangesNone();
            m.setStageOnGlobalFlag(TheUsurpers.Stage.COMPLETED,"$sdtu_completed");
            mark(m,TheUsurpers.Stage.DELIVER_NEWS,w,"$sdtu_deliverNews");w.marker.set("$sdtu_deliverNews",true);
            global.set("$sdtu_ref",m);Map<String,IntelInfoPlugin> ids=Map.of("report",m);w.save.put(NativeCareerMissions.REFERENCES,ids);
            var board=new NativeStoryWaypoints(sector,"H",p->w.fleet(w.destination),(p,t)->true,new CareerTransfers(w.save,"H"));
            var opt=board.choice(m,actor,actor,null);assertNotNull(opt);
            for(var other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor))assertNull(board.choice(m,actor,other,null));
            board.execute(m,actor,actor,opt.id(),null);board.reconcile(ids,Map.of("report",actor));board.execute(m,actor,actor,opt.id(),null);
            var t=new CareerTransfers(w.save,"H");
            assertEquals(TheUsurpers.Stage.COMPLETED,m.getCurrentStage());assertTrue(m.getResult().success);
            for(var other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor))assertTrue(t.pending(other).isEmpty());
            assertEquals(Map.of("CREDITS", 150_000, "STORY", 1, "XP", 12_000),
                    t.pending(actor).stream().collect(Collectors.toMap(CareerTransfers.Effect::kind, CareerTransfers.Effect::quantity)));
        }));
    }
}
