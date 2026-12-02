package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.combat.MoteControlScript;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11DHVisualsTest.state;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DIGuidanceTest {
 static java.util.function.LongSupplier visualClock(){var time=new java.util.concurrent.atomic.AtomicLong();return ()->time.getAndAdd(17_000_000);}

 @TestFactory Collection<DynamicTest> captureNativeFullActivationNotResidualTarget(){var tests=new ArrayList<DynamicTest>();for(float level:new float[]{0,.5f,1})tests.add(DynamicTest.dynamicTest("effect="+level,()->{
  var old=Global.getCombatEngine();try{
   var data=new MoteControlScript.SharedMoteAIData();data.attractorTarget=new Vector2f(1,2);data.attractorRemaining=10;
   var map=new HashMap<String,Object>();Global.setCombatEngine(api(CombatEngineAPI.class,(m,a)->m.equals("getCustomData")?map:null));
   var system=api(ShipSystemAPI.class,(m,a)->m.equals("getId")?"mote_control":m.equals("getEffectLevel")?level:null);
   var ship=api(ShipAPI.class,(m,a)->m.equals("getSystem")?system:m.equals("getVariant")?api(ShipVariantAPI.class,(n,b)->null):null);map.put(ship+"_mote_AI_shared",data);
   var target=CoopCombatNativeRuntime.capture(ship).systemTarget();assertTrue(target.active());assertEquals(level==1,target.emitting());
   var s=state(target);var out=new CoopCombatAuthorityFrameBinary.Output();CoopCombatNativeRuntime.write(out,s);assertEquals(s,CoopCombatNativeRuntime.read(new CoopCombatAuthorityFrameBinary.Input(out.finish())));
  }finally{Global.setCombatEngine(old);}
 }));return tests;}
 @Test void heldGuidanceContinuesButReleasePauseAndStaleStateDoNotReplay(){
  var arcs=new AtomicInteger();var paused=new AtomicBoolean();var alive=new AtomicBoolean(true);
  var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("isPaused"))return paused.get();if(m.equals("spawnEmpArcVisual"))arcs.incrementAndGet();return null;});
  var ship=api(ShipAPI.class,(m,a)->m.equals("getLocation")?new Vector2f():m.equals("isAlive")?alive.get():null);
  var driver=new CoopCombatSystemVisuals(visualClock());
  for(int n=0;n<120;n++){long at=1000+n*17;driver.apply(engine,ship,state(new CoopCombatNativeRuntime.SystemTarget(true,10,20,"",10-n/60f,0xffaaffff,true)),id->null,at);}
  assertEquals(120,arcs.get());
  var released=state(new CoopCombatNativeRuntime.SystemTarget(true,10,20,"",8,0xffaaffff,false));for(int i=0;i<50;i++)driver.apply(engine,ship,released,id->null,3100+i*17);assertEquals(120,arcs.get(),"target memory persists after release, beam must not");
  var s=state(new CoopCombatNativeRuntime.SystemTarget(true,10,20,"",7,0xffaaffff,true));driver.apply(engine,ship,s,id->null,4000);driver.apply(engine,ship,s,id->null,4000);assertEquals(121,arcs.get());
  paused.set(true);driver.apply(engine,ship,s,id->null,4017);assertEquals(121,arcs.get());paused.set(false);driver.apply(engine,ship,s,id->null,4500);assertEquals(121,arcs.get(),"stale active state cannot draw forever");
  alive.set(false);driver.apply(engine,ship,state(new CoopCombatNativeRuntime.SystemTarget(true,10,20,"",6,0xffaaffff,true)),id->null,4600);assertEquals(121,arcs.get());
 }
 @Test void oldTargetTailDefaultsToNonEmittingRatherThanInventingHeldInput(){
  var s=state(new CoopCombatNativeRuntime.SystemTarget(true,1,2,"",10,123,true));var out=new CoopCombatAuthorityFrameBinary.Output();CoopCombatNativeRuntime.write(out,s);byte[] data=out.finish();var target=CoopCombatNativeRuntime.read(new CoopCombatAuthorityFrameBinary.Input(Arrays.copyOf(data,data.length-1))).systemTarget();assertTrue(target.active());assertFalse(target.emitting());
 }
}
