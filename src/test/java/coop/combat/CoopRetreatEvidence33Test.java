package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopRetreatEvidence33Test {
    private final List<ShipAPI> roster=new ArrayList<>();
    private final List<FleetMemberAPI> escaped=new ArrayList<>(),lost=new ArrayList<>();
    private final List<Boolean> detach=new ArrayList<>();
    private boolean alive=true,retreating;
    private final FleetMemberAPI member=api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"5c16":null);
    private final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
        case "isAlive" -> alive;
        case "getName" -> "Stars Below";
        case "getId","getFleetMemberId" -> "5c16";
        case "getFleetMember" -> member;
        case "isRetreating" -> retreating;
        default -> null;
    });
    private final CombatFleetManagerAPI manager=api(CombatFleetManagerAPI.class,(m,a)->switch(m){
        case "getRetreatedCopy" -> escaped;
        case "getDisabledCopy" -> lost;
        case "getDestroyedCopy" -> List.of();
        case "removeDeployed" -> {detach.add((Boolean)a[1]);yield null;}
        default -> null;
    });
    private final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
        case "isEntityInPlay" -> roster.contains(a[0]);
        case "getShips" -> roster;
        case "getFleetManager" -> a[0].equals(0)?manager:null;
        case "removeEntity" -> {roster.clear();yield null;}
        case "applyDamage" -> throw new AssertionError("must not reroll a native retreat as a kill");
        case "getMissiles","getProjectiles" -> List.of();
        default -> null;
    });
    private final CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();
    private CoopCombatAuthorityFrame frame(int tick){return capture.capture(engine,"s","b","h",tick,s->null);}
    CoopRetreatEvidence33Test(){roster.add(ship);capture.setRemovalRecipients(Set.of("a"));frame(1);}
    @Test void f20LateFifthArrivalNeedsARealExitAndEveryRemovalNeedsBothObservers(){
        var byShip=new IdentityHashMap<ShipAPI,FleetMemberAPI>();byShip.put(ship,member);
        capture.setRemovalRecipients(Set.of("a","b"));
        for(var id:List.of("2","3","4","late")){
            var mbr=api(FleetMemberAPI.class,(m,a)->"getId".equals(m)?id:null);
            var unit=api(ShipAPI.class,(m,a)->switch(m){
                case "getId","getFleetMemberId","getName"->id;
                case "getFleetMember"->mbr;
                case "isAlive"->true;
                default->null;
            });
            roster.add(unit);byShip.put(unit,mbr);
            if(id.equals("4"))assertEquals(4,frame(2).entities().size());
        }
        assertEquals(5,frame(3).entities().size());assertEquals(0,capture.deployedEscapes(engine));
        escaped.addAll(byShip.values());roster.clear();
        var rows=frame(4).removals();
        assertEquals(5,capture.deployedEscapes(engine));assertEquals(5,rows.size());
        for(var row:rows){
            assertFalse(row.destroyed());capture.acknowledgeRemoval(row.entityId(),row.tick(),"a");
        }
        assertEquals(5,frame(5).removals().size());
        for(var row:rows)assertTrue(capture.acknowledgeRemoval(row.entityId(),row.tick(),"b"));
        assertTrue(frame(6).removals().isEmpty());assertTrue(lost.isEmpty());
    }
    @Test void reservesAreNotObservedRetreats(){
        escaped.add(member);
        escaped.add(api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"reserve":null));
        assertEquals(1,capture.deployedEscapes(engine));
        lost.add(member);assertEquals(0,capture.deployedEscapes(engine));
    }
    @Test void retiredNativeObjectIsNotAWreckEvenWhenStillListed(){
        escaped.add(member);alive=false;
        var result=frame(2);assertTrue(result.entities().isEmpty());
        var row=result.removals().get(0);assertFalse(row.destroyed());
        assertTrue(capture.acknowledgeRemoval(row.entityId(),row.tick(),"a"));
        escaped.clear();
        assertTrue(frame(3).entities().isEmpty(),"late stale body");
        assertTrue(capture.recoveryPages(engine,"s","b","h",4,400,s->null).get(0).frame().entities().isEmpty());
    }
    @Test void aRetiredObjectCanDisappearBeforeItsNextCapture(){
        escaped.add(member);roster.clear();alive=false;
        var result=frame(2);assertFalse(result.removals().get(0).destroyed());
        assertEquals(result.removals(),frame(3).removals());
    }
    @Test void aRetreatOrderCannotHideALoss(){
        retreating=true;lost.add(member);alive=false;roster.clear();
        assertTrue(frame(2).removals().get(0).destroyed());
    }
    @Test void aReplicaDetachesTheMemberAsRetreatedBeforeDiscardingItsBody(){
        new CoopCombatEngineReplica(engine,"guest",r->{}).remove(ship,false);
        assertTrue(roster.isEmpty());assertEquals(List.of(true),detach);
    }
    @Test void authoritativeNoticeSurvivesMissingBodyAndIsDeduplicatedAcrossBothStreams() {
        var notices=new ArrayList<String>();
        var hud=api(CombatUIAPI.class,(m,a)->{
            if(m.equals("addMessage"))notices.add(Arrays.deepToString(a));
            return null;
        });
        var replica=new CoopCombatEngineReplica(api(CombatEngineAPI.class,(m,a)->m.equals("getCombatUI")?hud:null),"guest",r->{});
        var start=frame(2);
        replica.offer(start);
        escaped.add(member);roster.clear();alive=false;
        var end=frame(3);
        replica.reliableRemovals(end.removals());
        replica.offer(end);
        replica.reliableRemovals(end.removals());
        assertEquals(1,notices.size());
        assertTrue(notices.get(0).contains("Stars Below"));
        assertTrue(notices.get(0).contains("已撤离"));
    }
}
