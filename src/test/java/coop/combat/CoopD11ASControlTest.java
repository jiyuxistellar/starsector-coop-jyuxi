package coop.combat;
import org.junit.jupiter.api.Test;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11ASControlTest {
 static CoopCombatInputCommand input(long seq,long mask){return new CoopCombatInputCommand("s","b","guest",seq,seq*10,"ship",0,0,0,mask,-1,false,false,"");}
 static CoopCombatAuthorityModel model(){return new CoopCombatAuthorityModel("s","b","host",Map.of("ship","guest"));}
 @Test void shortFirePressSurvivesReleaseBeforeAuthorityFrame(){var m=model();assertTrue(m.submitInput(input(1,1),"guest",100).accepted());m.submitInput(input(2,0),"guest",110);assertEquals(0,m.latestFreshInput("ship",120,250).weaponGroupMask());assertEquals(1,m.drainFreshActions("ship",120,250).get(0).weaponGroupMask());assertTrue(m.drainFreshActions("ship",120,250).isEmpty());}
 @Test void heldFireDoesNotQueueEverySnapshot(){var m=model();for(int n=1;n<20;n++)m.submitInput(input(n,1),"guest",100+n);assertEquals(1,m.drainFreshActions("ship",130,250).size());}
 @Test void expiredClickDoesNotFireOnResume(){var m=model();m.submitInput(input(1,1),"guest",100);assertTrue(m.drainFreshActions("ship",400,250).isEmpty());}
 @Test void unauthenticatedClickNeverEntersActionQueue(){var m=model();assertFalse(m.submitInput(input(1,1),"intruder",100).accepted());assertTrue(m.drainFreshActions("ship",120,250).isEmpty());}
 @Test void secondPressAfterReleaseCreatesSecondEdge(){var m=model();m.submitInput(input(1,1),"guest",100);m.submitInput(input(2,0),"guest",110);m.submitInput(input(3,1),"guest",120);assertEquals(2,m.drainFreshActions("ship",130,250).size());}
 static class F {
  int fires;boolean disabled;final WeaponGroupSpec spec=new WeaponGroupSpec(WeaponGroupType.LINKED);
  final WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"MAIN":null);
  final WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m){case "getSlot"->slot;case "isDisabled"->disabled;case "setForceFireOneFrame"->{if((boolean)a[0])fires++;yield null;}default->null;});
  final ShipVariantAPI variant=api(ShipVariantAPI.class,(m,a)->m.equals("getWeaponGroups")?List.of(spec):null);
  final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getWeaponGroupsCopy"->List.of();case "getAllWeapons"->List.of(weapon);case "getVariant"->variant;default->null;});
  final CoopCombatPilotShipAI ai=new CoopCombatPilotShipAI(ship,null);F(){spec.addSlot("MAIN");}
 }
 @Test void variantDeclaredGroupRestoresMissingRuntimeGroup(){var f=new F();f.ai.setInput(input(1,1));f.ai.advance(.016f);assertEquals(1,f.fires);assertTrue(f.ai.diagnostics().contains("fallbackGroups=1"));}
 @Test void groupFallbackNeverFiresOtherSlots(){var f=new F();f.spec.getSlots().clear();f.spec.addSlot("OTHER");f.ai.setInput(input(1,1));f.ai.advance(.016f);assertEquals(0,f.fires);}
 @Test void disabledWeaponsStayDisabled(){var f=new F();f.disabled=true;f.ai.setInput(input(1,1));f.ai.advance(.016f);assertEquals(0,f.fires);assertTrue(f.ai.diagnostics().contains("disabledWeapons=1"));}
 @Test void shortClickDrainedIntoPilotGetsOneNativeFrame(){var f=new F();var m=model();m.submitInput(input(1,1),"guest",100);m.submitInput(input(2,0),"guest",110);f.ai.setInput(m.latestFreshInput("ship",120,250));f.ai.setDiscreteActions(m.drainFreshActions("ship",120,250));f.ai.advance(.016f);assertEquals(1,f.fires);f.ai.advance(.016f);assertEquals(1,f.fires);}
 @Test void differentPlayerEdgeCannotDrivePilot(){var f=new F();f.ai.setInput(input(2,0));var other=new CoopCombatInputCommand("s","b","other",1,10,"ship",0,0,0,1,-1,false,false,"");f.ai.setDiscreteActions(List.of(other));f.ai.advance(.016f);assertEquals(0,f.fires);}
}
