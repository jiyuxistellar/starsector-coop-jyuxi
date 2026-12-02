package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AXAttachmentsTest {
 static final String P=new CoopBattleEntityId("host","parent").wireKey(),C=new CoopBattleEntityId("host","child").wireKey();
 static CoopCombatNativeRuntime.State state(String parent,float offset){var b=CoopD11APRegressionTest.nativeState();return new CoopCombatNativeRuntime.State(b.thrust(),b.flamedOut(),b.systemId(),b.cooldown(),b.ammo(),b.reload(),b.phaseCooldown(),b.phaseAmmo(),b.engines(),b.weapons(),b.flux(),b.target(),b.limits(),new CoopCombatNativeRuntime.Attachment(parent,offset,0,0));}
 @Test void moduleUsesCorrectedParentPoseEvenWhenChildWasVisitedFirst(){var at=new Vector2f();float[] facing={0},turret={20};
  var gun=api(WeaponAPI.class,(m,a)->switch(m){case "getCurrAngle"->turret[0];case "setCurrAngle"->{turret[0]=(float)a[0];yield null;}default->null;});
  var parent=api(ShipAPI.class,(m,a)->switch(m){case "getLocation"->new Vector2f(100,100);case "getVelocity"->new Vector2f(3,4);case "getFacing"->90f;default->null;});
  var child=api(ShipAPI.class,(m,a)->switch(m){case "getLocation"->at;case "getVelocity"->new Vector2f();case "getFacing"->facing[0];case "setFacing"->{facing[0]=(float)a[0];yield null;}case "getAllWeapons"->List.of(gun);default->null;});
  CoopCombatAttachments.align(Map.of(P,parent,C,child),Map.of(C,state(P,10)),s->true);assertEquals(100,at.x,.001);assertEquals(110,at.y,.001);assertEquals(90,facing[0]);assertEquals(110,turret[0]);
 }
 @Test void cyclicAttachmentsAreIgnoredRatherThanRecursingForever(){var ship=api(ShipAPI.class,(m,a)->{throw new AssertionError("cycle must not write pose");});assertDoesNotThrow(()->CoopCombatAttachments.align(Map.of(P,ship,C,ship),Map.of(P,state(C,10),C,state(P,10)),s->true));}
}
