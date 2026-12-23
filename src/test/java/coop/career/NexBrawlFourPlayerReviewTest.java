package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.missions.remnant.RemnantBrawl;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class NexBrawlFourPlayerReviewTest {
    private final com.fs.starfarer.api.FactoryAPI factory=Global.getFactory();
    private final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    private final SectorAPI previous=Global.getSector();
    @BeforeEach void prepare(){Global.setFactory(CareerEngineFixture.factory());Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setFactory(factory);Global.setSettings(settings);Global.setSector(previous);}
    private static void set(RemnantBrawl m,String name,Object value)throws Exception{
        var f=RemnantBrawl.class.getDeclaredField(name);f.setAccessible(true);f.set(m,value);
    }
    @TestFactory Stream<DynamicTest> trueAndFalseReportsSelectDifferentNativeSidesForTheActualScout(){
        return List.of("A","B","C").stream().flatMap(actor->Stream.of(false,true).map(betray->DynamicTest.dynamicTest(actor+" report truthful="+betray,()->{
            var w=new FourPlayerFieldReviewTest.World();Global.setSector(w.sector);
            var m=new RemnantBrawl();m.setMissionId("nex_remBrawl");
            FourPlayerFieldReviewTest.field(m,"currentStage",RemnantBrawl.Stage.SCOUT);
            FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
            var removed=new AtomicInteger();var loc=proxy(LocationAPI.class,(name,args)->{
                if(name.equals("removeEntity"))removed.incrementAndGet();return null;});
            var dest=new Vector2f();var memory=ApiProxies.memory(new HashMap<>());
            var point=proxy(SectorEntityToken.class,(name,args)->switch(name){
                case "getContainingLocation"->loc;case "isAlive"->true;case "getLocation"->dest;case "getMemoryWithoutUpdate"->memory;default->null;});
            var fleet=proxy(CampaignFleetAPI.class,(name,args)->switch(name){
                case "getContainingLocation"->loc;case "isAlive"->true;case "getLocation"->dest;default->null;});
            set(m,"scoutPoint",point);set(m,"station",fleet);set(m,"launchedAttack",true);
            var mark=new BaseHubMission.ImportanceData();mark.entity=point;mark.flag="$nex_remBrawl_target";mark.memory=memory;
            m.getData(m.getCurrentStage()).important.add(mark);memory.set(mark.flag,true);memory.set("$nex_remBrawl_ref",m);
            w.global.set("$nex_remBrawl_ref",m);w.save.put(NativeCareerMissions.REFERENCES,Map.of("original",m));
            var board=new NativeStoryWaypoints(w.sector,"H",p->fleet,(p,market)->false,new CareerTransfers(w.save,"H"));
            var opts=board.choices(m,actor,actor,null);assertEquals(2,opts.size());String choice=opts.get(betray?1:0).id();
            for(var id:FourPlayerCareerOrdersTest.ROOM)if(!id.equals(actor))assertTrue(board.choices(m,actor,id,null).isEmpty());
            board.execute(m,actor,actor,choice,null);
            assertEquals(betray?RemnantBrawl.Stage.BATTLE_DEFECTED:RemnantBrawl.Stage.BATTLE,m.getCurrentStage());assertEquals(1,removed.get());
            board.execute(m,actor,actor,choice,null);board.reconcile(Map.of("original",m),Map.of("original",actor));
            var t=new CareerTransfers(w.save,"H");
            for(var id:FourPlayerCareerOrdersTest.ROOM)assertEquals(betray && id.equals(actor)?1:0,t.pending(id).size());
            assertEquals(1,removed.get());
        })));
    }
}
