package coop.combat;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Native API fixtures exercise the production replica. This does not measure native FPS. */
class CoopReplicaWeaponRosterTest {
    @Test void samplesWeaponTopologyOncePerHullAndAlwaysRefreshesOnTheNextRender(){
        var hull=new ReplicaWeaponRosterProbe.Hull(0,12);var hulls=List.of(hull);
        var replica=new CoopCombatEngineReplica(ReplicaWeaponRosterProbe.engine(List.of(hull.ship)),"guest",r->fail("unexpected removal"));
        try{
            for(int i=0;i<6;i++){
                if(i%3==0)replica.offer(ReplicaWeaponRosterProbe.frame(hulls,1+i/3),1000+i*16);
                hull.rosterReads=0;replica.advance(1000+i*16);
                assertEquals(1,hull.rosterReads,"must share one native roster only within this render");
            }
            assertTrue(replica.statistics().contains("applications=6"));
            assertTrue(replica.statistics().contains("failures=0"));
        }finally{replica.cleanup();}
    }
    @Test void replacedWeaponAndNewHullAreObservedAfterDeploymentTopologyChanges(){
        ReplicaWeaponRosterProbe.topologyRefreshCheck();
    }
}
