package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.lwjgl.util.vector.Vector2f;
import java.awt.Color;
import java.util.*;
import java.util.function.Function;
/** Narrow resolved MoteControl adapter. Never runs a system script, spawns a mote, or applies damage. */
final class CoopCombatSystemVisuals {
 private static final class Pulse{CoopCombatNativeRuntime.SystemTarget target;long observed,lastFrame=Long.MIN_VALUE,lastVisualNanos=Long.MIN_VALUE;}
 private final Map<ShipAPI,Pulse> pulses=new IdentityHashMap<>();
 private long arcs,failures;
 private final java.util.function.LongSupplier visualClock;
 CoopCombatSystemVisuals(){this(System::nanoTime);}
 CoopCombatSystemVisuals(java.util.function.LongSupplier clock){visualClock=clock;}
 void apply(CombatEngineAPI engine,ShipAPI ship,CoopCombatNativeRuntime.State state,Function<String,ShipAPI> targets,long now){
  apply(engine,ship,state,targets,now,-1);
 }
 void apply(CombatEngineAPI engine,ShipAPI ship,CoopCombatNativeRuntime.State state,Function<String,ShipAPI> targets,long now,long sourceAt){
  if(state==null||engine.isPaused()||!"mote_control".equals(state.systemId()))return;
  var target=state.systemTarget();var pulse=pulses.get(ship);
  if(pulse==null){if(pulses.size()>=4096)return;pulse=new Pulse();pulses.put(ship,pulse);}
  // Native MoteControlScript emits on every fully active simulation frame, not just activation.
  // Never replay a burst for missed frames, or keep drawing indefinitely from a stale snapshot.
  if(sourceAt>=0){pulse.target=target;pulse.observed=sourceAt;}else if(!target.equals(pulse.target)){pulse.target=target;pulse.observed=now;}
  if(!target.active()||!target.emitting()||now<pulse.observed||now-pulse.observed>250||now==pulse.lastFrame||!ship.isAlive()||ship.isHulk())return;
  long visualNow=visualClock.getAsLong();if(pulse.lastVisualNanos!=Long.MIN_VALUE&&visualNow-pulse.lastVisualNanos<16_000_000L)return;
  pulse.lastVisualNanos=visualNow;pulse.lastFrame=now;
  try{
   var from=new Vector2f(ship.getLocation());var spec=ship.getHullSpec();
   if(spec!=null&&spec.getAllWeaponSlotsCopy()!=null)for(var slot:spec.getAllWeaponSlotsCopy())
    if(slot.isSystemSlot()&&slot.getSlotSize()==WeaponAPI.WeaponSize.MEDIUM){from.set(slot.computePosition(ship));break;}
   var locked=target.lock().isEmpty()?null:targets.apply(target.lock());
   if(locked!=null&&(!locked.isAlive()||locked.isHulk()))locked=null;
   var to=locked==null?new Vector2f(target.x(),target.y()):new Vector2f(locked.getLocation());
   var params=new EmpArcEntityAPI.EmpArcParams();params.segmentLengthMult=8f;params.zigZagReductionFactor=.15f;params.brightSpotFullFraction=.5f;params.brightSpotFadeFraction=.5f;
   params.flickerRateMult=Math.max(.3f,.6f-(float)Math.hypot(to.x-from.x,to.y-from.y)/3000f);
   var arc=engine.spawnEmpArcVisual(from,ship,to,locked,40f,new Color(target.color(),true),Color.WHITE,params);
   if(arc!=null){arc.setCoreWidthOverride(30f);arc.setSingleFlickerMode(true);if(locked!=null)arc.setTargetToShipCenter(from,locked);}
   arcs++;
  }catch(RuntimeException|LinkageError ex){failures++;}
 }
 String statistics(){return "moteGuidanceArcs="+arcs+" systemVisualFailures="+failures;}
 void clear(){pulses.clear();}
}
