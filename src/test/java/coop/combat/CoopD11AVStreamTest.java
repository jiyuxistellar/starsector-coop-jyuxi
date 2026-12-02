package coop.combat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;
class CoopD11AVStreamTest {
 static CoopCombatAuthorityFrame fast(long tick){var f=fixture(tick);return new CoopCombatAuthorityFrame("s","b","host",tick,tick*16,f.entities(),f.weapons(),List.of(),f.shipStates(),List.of(),List.of(),tick*16);}
 @Test void staticDefinitionsUseTwoSecondsInsteadOfTwentyFastFrames(){var s=sender();for(int t=1;t<=3;t++)s.encode(fast(t),Map.of(),t*16);long initial=s.definitions;for(int t=4;t<=127;t++)s.encode(fast(t),Map.of(),t*16);assertEquals(initial,s.definitions);s.encode(fast(128),Map.of(),2048);assertEquals(initial+1,s.definitions);}
 @Test void unchangedDynamicsAreSuppressedButHeartbeatsKeepTheOriginalEntitySampleTime(){var s=sender();var r=receiver();for(int t=1;t<=60;t++){var packets=s.encode(fast(t),Map.of(),t*16);assertFalse(packets.isEmpty());deliver(r,packets,t*16);var f=r.flush(t*16);assertNotNull(f);assertEquals(1,f.entities().size());assertEquals(t*16,f.simulationMillis());assertTrue(r.motionSamples().values().iterator().next().simulationMillis()<=f.simulationMillis());}assertTrue(s.dynamics<15);assertTrue(s.suppressedDynamics>45);}
 @Test void changesToActualHealthAreSentImmediatelyWithoutWaitingForHeartbeat(){var s=sender();var r=receiver();deliver(r,s.encode(fast(1),Map.of(),16),16);r.flush(16);var f=fast(2);var old=f.shipStates().get(0);var d=new CoopCombatAuthorityFrame.ShipState(old.entityId(),old.variantId(),42,old.currentFlux(),old.hardFlux(),old.combatReadiness(),old.armorWidth(),old.armorHeight(),old.armor(),old.vents(),old.capacitors(),old.hullMods(),old.wings(),old.phased(),old.alpha(),old.visual());var n=new CoopCombatAuthorityFrame("s","b","host",2,32,f.entities(),f.weapons(),List.of(),List.of(d),List.of(),List.of(),32);deliver(r,s.encode(n,Map.of(),32),32);assertEquals(42,r.flush(32).shipStates().get(0).hitpoints());}

 @Test void stationarySixtyFrameWorkloadReportsTheActualBoundedWireCost(){
  var s=sender();long bytes=0,packets=0;long begin=System.nanoTime();
  for(int t=1;t<=600;t++){var list=s.encode(fast(t),Map.of(),t*16);packets+=list.size();bytes+=list.stream().mapToLong(coop.net.CoopMessages::utf8Length).sum();}
  long micros=(System.nanoTime()-begin)/1000;
  System.out.println("AV_SYNTHETIC_600_FRAMES packets="+packets+" bytes="+bytes+" dynamics="+s.dynamics+" suppressed="+s.suppressedDynamics+" encodeUs="+micros);
  assertTrue(s.dynamics<100);assertTrue(s.suppressedDynamics>500);assertTrue(bytes<600000);
 }
}
