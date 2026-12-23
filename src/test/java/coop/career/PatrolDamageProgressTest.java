package coop.career;

import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;

class PatrolDamageProgressTest {
    final String key="coop.diktatPatrolDamage.v1.cursor.test";
    Map<String,Object> data=new HashMap<>();
    String version="original",cut;
    float integrity=.8f,cr=.7f,crew=50;
    boolean lost;
    int hullWrites,readinessWrites,removals;
    final NativeDiktatPatrolState.Ship ship=new NativeDiktatPatrolState.Ship("type",.8f,.7f,50,0);
    final NativeDiktatPatrolState baseline=new NativeDiktatPatrolState("system",0,0,Set.of("a","b"),null,Map.of("a",ship,"b",ship));
    final NativeDiktatBattleProof.Damage damage=new NativeDiktatBattleProof.Damage("round","A",Set.of("b"),
            Map.of("a",new NativeDiktatBattleProof.Injury(.4f,.3f)));
    void fault(String when){if(when.equals(cut))throw new IllegalStateException("injected "+when);}
    FleetMemberAPI member(String id){
        boolean a=id.equals("a");
        var hull=api(ShipHullSpecAPI.class,(m,args)->m.equals("getHullId")?"type":null);
        var status=api(FleetMemberStatusAPI.class,(m,args)->{
            if(m.equals("getHullFraction"))return a?integrity:.8f;
            if(m.equals("setHullFraction")){fault("pre-hull");hullWrites++;integrity=(float)args[0];fault("hull");}
            return null;
        });
        var repair=api(RepairTrackerAPI.class,(m,args)->{
            if(m.equals("getCR"))return a?cr:.7f;
            if(m.equals("setCR")){fault("pre-cr");readinessWrites++;cr=(float)args[0];fault("cr");}
            return null;
        });
        var complement=api(CrewCompositionAPI.class,(m,args)->m.equals("getCrew")?crew:0f);
        return api(FleetMemberAPI.class,(m,args)->switch(m){
            case "getId"->id;case "getHullSpec"->hull;case "getCrewComposition"->complement;
            case "getStatus"->status;case "getRepairTracker"->repair;default->null;});
    }
    boolean attempt(){
        var a=member("a");var b=member("b");
        return PatrolDamageProgress.apply(data,key,version,baseline,damage,()->true,
                ()->lost?List.of(a):List.of(a,b),obj->{assertSame(b,obj);fault("pre-loss");lost=true;removals++;fault("loss");});
    }
    @ParameterizedTest @ValueSource(strings={"pre-hull","hull","pre-cr","cr","pre-loss","loss","drift","rotate","absent","replace","crew","unknown"})
    void replayFromOriginalOnly(String gap){
        cut=Set.of("drift","rotate","absent","replace","crew","unknown").contains(gap)?"hull":gap;
        assertFalse(attempt());cut="";data=new HashMap<>(data);
        switch(gap){
            case "drift"->cr=.55f;
            case "rotate"->version="new-order";
            case "absent"->lost=true;
            case "replace"->integrity=.8f;
            case "crew"->crew=90;
            case "unknown"->data.put(key,data.get(key)+"/CALLING");
            default->{
                assertTrue(attempt());data=new HashMap<>(data);assertTrue(attempt());
                assertEquals(1,hullWrites);assertEquals(1,readinessWrites);assertEquals(1,removals);
                assertTrue(lost);assertEquals(.4f,integrity);assertEquals(.3f,cr);
                System.out.println("PATROL-RECOVERY "+gap+" hull=1 cr=1 loss=1");return;
            }
        }
        assertFalse(attempt());assertFalse(attempt());assertEquals(0,readinessWrites);assertEquals(0,removals);
    }
}
