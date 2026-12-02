package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.ReplicaWeaponRosterProbe.api;

/** Independent production-overlay review: callback scope, topology shrink, exceptions. */
class CoopReplicaRosterLifecycleTest {
    static WeaponAPI weapon(String slotId,AtomicInteger guards,AtomicInteger glows){
        var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?slotId:null);
        return api(WeaponAPI.class,(m,a)->switch(m){
            case "getSlot"->slot;case "getId"->"laser";case "getBeams"->List.of();
            case "setSuspendAutomaticTurning"->{guards.incrementAndGet();yield null;}
            case "setGlowAmount"->{glows.incrementAndGet();yield null;}
            default->null;
        });
    }
    @Test void directPortCallsNeverRetainTopologyAcrossInvocations(){
        var h=new ReplicaWeaponRosterProbe.Hull(0,1);
        var replica=new CoopCombatEngineReplica(ReplicaWeaponRosterProbe.engine(List.of(h.ship)),"guest",r->{});
        var frame=ReplicaWeaponRosterProbe.frame(List.of(h),1);
        try{
            replica.offer(frame,1000);replica.advance(1000);
            var guards=new AtomicInteger();h.guns.set(0,weapon("slot0",guards,new AtomicInteger()));
            replica.apply(h.ship,frame.entities().get(0),frame);
            assertTrue(guards.get()>0,"public Port.apply outside advance must read replacement topology");
            var second=new AtomicInteger();h.guns.set(0,weapon("slot0",second,new AtomicInteger()));
            replica.apply(h.ship,frame.entities().get(0),frame);
            assertTrue(second.get()>0,"a second direct apply must refresh again");
        }finally{replica.cleanup();}
    }
    @Test void exceptionalAdvanceDoesNotLeakRosterToSubsequentDirectCall(){
        var h=new ReplicaWeaponRosterProbe.Hull(0,1);var ships=List.of(h.ship);
        var armed=new AtomicBoolean();var requestedFailure=new AtomicBoolean();
        var original=h.guns.get(0);
        h.guns.set(0,api(WeaponAPI.class,(m,a)->{
            if(m.equals("setSuspendAutomaticTurning")&&armed.get())requestedFailure.set(true);
            return switch(m){case "getSlot"->original.getSlot();case "getId"->"laser";case "getBeams"->List.of();default->null;};
        }));
        var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->{if(requestedFailure.get())throw new IllegalStateException("injected after roster use");yield ships;}
            case "getProjectiles","getMissiles"->List.of();case "isEntityInPlay"->ships.contains(a[0]);default->null;
        });
        var replica=new CoopCombatEngineReplica(engine,"guest",r->{});
        var frame=ReplicaWeaponRosterProbe.frame(List.of(h),1);
        try{
            replica.offer(frame,1000);replica.advance(1000);
            armed.set(true);assertThrows(IllegalStateException.class,()->replica.advance(1016));
            armed.set(false);requestedFailure.set(false);
            var guards=new AtomicInteger();h.guns.set(0,weapon("slot0",guards,new AtomicInteger()));
            replica.apply(h.ship,frame.entities().get(0),frame);
            assertTrue(guards.get()>0,"exceptional callback must release its stale roster");
        }finally{requestedFailure.set(false);replica.cleanup();}
    }
    @Test void shrinkAndSameSlotReplacementRebuildRuntimeIndexWithoutNewAuthorityTick(){
        var h=new ReplicaWeaponRosterProbe.Hull(0,2);var firstGlows=new AtomicInteger();var removedGlows=new AtomicInteger();
        h.guns.set(0,weapon("slot0",new AtomicInteger(),firstGlows));
        h.guns.set(1,weapon("slot1",new AtomicInteger(),removedGlows));
        var replica=new CoopCombatEngineReplica(ReplicaWeaponRosterProbe.engine(List.of(h.ship)),"guest",r->{});
        var nativeState=new CoopCombatNativeRuntime.State(0,false,"",0,0,0,0,0,List.of(),
                List.of(new CoopCombatNativeRuntime.Weapon("slot0",.2f,0xff001122),new CoopCombatNativeRuntime.Weapon("slot1",.3f,0xff223344)));
        try{
            replica.nativeStates(Map.of(h.id,nativeState));replica.offer(ReplicaWeaponRosterProbe.frame(List.of(h),1),1000);replica.advance(1000);
            assertEquals(1,firstGlows.get());assertEquals(1,removedGlows.get());
            var replacementGlows=new AtomicInteger();h.guns.clear();h.guns.add(weapon("slot0",new AtomicInteger(),replacementGlows));
            replica.advance(1016);
            assertEquals(1,replacementGlows.get(),"same slot replacement must get native visual state immediately next render");
            assertEquals(1,firstGlows.get());assertEquals(1,removedGlows.get(),"removed weapon must not receive a stale runtime write");
            h.guns.clear();replica.advance(1032);
            assertEquals(1,replacementGlows.get(),"empty native loadout must invalidate prior slot map");
        }finally{replica.cleanup();}
    }
}
