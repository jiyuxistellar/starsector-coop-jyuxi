package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

/** Same fixture and production apply method on baseline and candidate JARs; not an FPS benchmark. */
public final class CoopD11EBRuntimeBenchmark {
    static long slotReads,glowWrites;
    public static void main(String[] args){
        for(int count:new int[]{32,64,128,256,512}){
            var nativeWeapons=new ArrayList<WeaponAPI>();var remote=new ArrayList<CoopCombatNativeRuntime.Weapon>();
            for(int n=0;n<count;n++){
                String id="slot-"+n;var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?id:null);
                nativeWeapons.add(api(WeaponAPI.class,(m,a)->switch(m){case "getSlot"->{slotReads++;yield slot;}case "setGlowAmount"->{glowWrites++;yield null;}default->null;}));
                remote.add(new CoopCombatNativeRuntime.Weapon(id,.5f,0xffaaccee));
            }
            ShipAPI ship=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?nativeWeapons:null);
            var state=new CoopCombatNativeRuntime.State(0,false,"",0,0,0,0,0,List.of(),remote);
            for(int i=0;i<200;i++)CoopCombatNativeRuntime.apply(ship,state,id->null,false);
            slotReads=glowWrites=0;long[] times=new long[1000];
            for(int i=0;i<times.length;i++){long start=System.nanoTime();CoopCombatNativeRuntime.apply(ship,state,id->null,false);times[i]=System.nanoTime()-start;}
            Arrays.sort(times);
            System.out.println("{\"weapons\":"+count+",\"frames\":"+times.length+",\"slot_reads\":"+slotReads+",\"glow_writes\":"+glowWrites+",\"p50_ns\":"+times[499]+",\"p95_ns\":"+times[949]+",\"p99_ns\":"+times[989]+"}");
        }
    }
}
