package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.impl.combat.MoteControlScript;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DHVisualsTest {
 static java.util.function.LongSupplier visualClock(){var time=new java.util.concurrent.atomic.AtomicLong();return ()->time.getAndAdd(17_000_000);}

 static final String LOCK=new CoopBattleEntityId("host","fleet-member:enemy").wireKey();
 static CoopCombatNativeRuntime.State state(CoopCombatNativeRuntime.SystemTarget target){return new CoopCombatNativeRuntime.State(0,false,"mote_control",0,0,0,0,0,List.of(),List.of(),CoopCombatNativeRuntime.NORMAL,CoopCombatNativeRuntime.NO_TARGET,CoopCombatNativeRuntime.NO_LIMITS,CoopCombatNativeRuntime.DETACHED,target);}
 @Test void moteTargetRoundTripsThroughTheRealCompressedEntityStream(){
  var s=state(new CoopCombatNativeRuntime.SystemTarget(true,230,410,LOCK,8,0xffee99ff));var o=new CoopCombatAuthorityFrameBinary.Output();CoopCombatNativeRuntime.write(o,s);assertEquals(s,CoopCombatNativeRuntime.read(new CoopCombatAuthorityFrameBinary.Input(o.finish())));
  var f=CoopD11APRegressionTest.fixture(1);var r=CoopD11APRegressionTest.receiver();CoopD11APRegressionTest.deliver(r,CoopD11APRegressionTest.sender().encode(f,Map.of(f.entities().get(0).entityId(),s),1100),1100);assertEquals(s,r.nativeStates().get(f.entities().get(0).entityId()));assertEquals(0,r.rejectedBatches);
 }
 @Test void legacyNativeRuntimeWithoutOptionalTailStillDecodes(){var s=state(CoopCombatNativeRuntime.SystemTarget.NONE);var o=new CoopCombatAuthorityFrameBinary.Output();CoopCombatNativeRuntime.write(o,s);byte[] full=o.finish();assertEquals(s,CoopCombatNativeRuntime.read(new CoopCombatAuthorityFrameBinary.Input(Arrays.copyOf(full,full.length-1))));}
 @Test void nativeSharedMoteTargetIsReadWithoutCreatingOrMutatingNativeData(){
  var old=Global.getCombatEngine();try{var saved=new HashMap<String,Object>();Global.setCombatEngine(api(CombatEngineAPI.class,(m,a)->m.equals("getCustomData")?saved:null));
   var system=api(ShipSystemAPI.class,(m,a)->m.equals("getId")?"mote_control":null);var variant=api(ShipVariantAPI.class,(m,a)->null);
   var ship=api(ShipAPI.class,(m,a)->m.equals("getSystem")?system:m.equals("getVariant")?variant:null);var data=new MoteControlScript.SharedMoteAIData();data.attractorRemaining=10;data.attractorTarget=new Vector2f(20,30);saved.put(ship+"_mote_AI_shared",data);
   var runtime=CoopCombatNativeRuntime.capture(ship);assertTrue(runtime.systemTarget().active());assertEquals(20,runtime.systemTarget().x());assertEquals(10,runtime.systemTarget().remaining());assertEquals(1,saved.size());assertEquals(10,data.attractorRemaining);
   saved.clear();assertFalse(CoopCombatNativeRuntime.capture(ship).systemTarget().active());assertTrue(saved.isEmpty());
  }finally{Global.setCombatEngine(old);}
 }
 @Test void guidanceArcUsesNativeSystemSlotAndResolvedTargetEachActiveFrame(){
  var calls=new ArrayList<String>();var points=new ArrayList<Vector2f>();var locked=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation"->new Vector2f(300,400);default->null;});
  var slot=api(WeaponSlotAPI.class,(m,a)->switch(m){case "isSystemSlot"->true;case "getSlotSize"->WeaponAPI.WeaponSize.MEDIUM;case "computePosition"->new Vector2f(11,12);default->null;});var hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getAllWeaponSlotsCopy")?List.of(slot):null);
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation"->new Vector2f(1,2);case "getHullSpec"->hull;default->null;});
  var arc=api(EmpArcEntityAPI.class,(m,a)->{calls.add(m);return null;});var engine=api(CombatEngineAPI.class,(m,a)->{calls.add(m);if(m.equals("spawnEmpArcVisual")){points.add(new Vector2f((Vector2f)a[0]));points.add(new Vector2f((Vector2f)a[2]));return arc;}return null;});
  var driver=new CoopCombatSystemVisuals(visualClock());var s=state(new CoopCombatNativeRuntime.SystemTarget(true,99,88,LOCK,10,0xffee99ff));for(int n=0;n<100;n++)driver.apply(engine,ship,s,id->locked,n);
  assertEquals(200,points.size());assertEquals(new Vector2f(11,12),points.get(0));assertEquals(new Vector2f(300,400),points.get(1));assertFalse(calls.contains("spawnEmpArc"));assertFalse(calls.contains("applyDamage"));assertFalse(calls.contains("spawnProjectile"));
  driver.apply(engine,ship,state(CoopCombatNativeRuntime.SystemTarget.NONE),id->locked,101);driver.apply(engine,ship,s,id->null,102);assertEquals(202,points.size());assertEquals(new Vector2f(99,88),points.get(201));
 }
 @Test void invalidTargetCannotEnterTheRuntimeRecord(){assertThrows(IllegalArgumentException.class,()->new CoopCombatNativeRuntime.SystemTarget(true,Float.NaN,1,"",1,0));assertThrows(IllegalArgumentException.class,()->new CoopCombatNativeRuntime.SystemTarget(true,1,2,"",Float.POSITIVE_INFINITY,0));}
}
