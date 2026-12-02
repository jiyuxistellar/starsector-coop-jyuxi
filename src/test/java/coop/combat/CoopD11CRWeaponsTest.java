package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11AWWeaponsTest.state;
import static org.junit.jupiter.api.Assertions.*;
/** API and native tracker regression; no Windows render/game acceptance. */
class CoopD11CRWeaponsTest {
 static class Rig extends CoopD11AWWeaponsTest.Rig {
  float total=.5f;int writes;boolean broken;
  final WeaponAPI tracked=api(WeaponAPI.class,(m,a)->switch(m){
   case "getCooldown"->total;case "getCooldownRemaining"->cooldown;case "isInBurst"->burst;
   case "isDisabled"->false;case "usesAmmo"->false;
   case "setRemainingCooldownTo"->{writes++;if(total==0)broken=true;burst=false;cooldown=(float)a[0];yield null;}
   default->null;
  });
 }
 @Test void idleZeroCooldownNeverEntersTheNativeSetter(){var f=new Rig();f.total=0;var n=f.registry();for(int tick=1;tick<100;tick++)n.sync(f.ship,f.tracked,state(false,10,0),tick);assertEquals(0,f.writes);assertFalse(f.broken);}
 @Test void activeBurstIsNotCancelledByZeroAuthorityCooldown(){var f=new Rig();f.burst=true;var n=f.registry();n.sync(f.ship,f.tracked,state(true,10,0),1);assertTrue(f.burst);assertEquals(0,f.writes);}
 @Test void cooldownAlreadyCountingDownIsNotRewrittenEveryPacket(){var f=new Rig();f.cooldown=.3f;var n=f.registry();n.sync(f.ship,f.tracked,state(false,10,100),1);assertEquals(0,f.writes);assertEquals(.3f,f.cooldown);}
 @Test void authorityMayExtendAPositiveIdleCooldown(){var f=new Rig();f.cooldown=.1f;var n=f.registry();n.sync(f.ship,f.tracked,state(false,10,400),1);assertEquals(1,f.writes);assertEquals(.4f,f.cooldown);}
 @Test void remoteFiringDoesNotInterruptNativeBurst(){var f=new Rig();f.local=false;f.burst=true;var n=f.registry();n.sync(f.ship,f.tracked,state(true,10,100),1);assertEquals(0,f.writes);assertTrue(f.burst);}
 @Test void invalidTotalCannotReachNativeDivision(){for(float max:new float[]{0,-1,Float.NaN,Float.POSITIVE_INFINITY}){var f=new Rig();f.total=max;f.cooldown=.1f;f.registry().sync(f.ship,f.tracked,state(false,10,400),1);assertEquals(0,f.writes);}}
}
