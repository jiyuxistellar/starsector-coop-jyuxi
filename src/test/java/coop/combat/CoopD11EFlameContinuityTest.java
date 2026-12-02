package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.util.ValueShifter;
import com.fs.starfarer.util.ColorShifter;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** The same native shifters used by the game; no replacement fader/time model. */
class CoopD11EFlameContinuityTest {
 interface Call {Object run(String name,Object[] args);}
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
  if(m.getName().equals("hashCode"))return System.identityHashCode(p);
  if(m.getName().equals("equals"))return p==a[0];
  Object v=call.run(m.getName(),a==null?new Object[0]:a);if(v!=null)return v;
  if(!m.getReturnType().isPrimitive()||m.getReturnType()==void.class)return null;
  if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;
  if(m.getReturnType()==double.class)return 0d;if(m.getReturnType()==long.class)return 0L;return 0;
 });}
 static final class Fixture {
  final ValueShifter length=new ValueShifter(0),width=new ValueShifter(0),glow=new ValueShifter(0);
  final ColorShifter tint=new ColorShifter(Color.WHITE);
  final List<ValueShifter> channels=List.of(length,width,glow);
  final CoopCombatShipVisuals visuals=new CoopCombatShipVisuals();final ShipAPI ship;
  final List<String> controls=new ArrayList<>();final List<ShipCommand> commands=new ArrayList<>();int nativePulseCalls,controllerMask,healthWrites;
  Fixture(){
   var engineSlot=api(EngineSlotAPI.class,(m,a)->null);
   var ordinaryNozzle=api(ShipEngineControllerAPI.ShipEngineAPI.class,(m,a)->switch(m){
    case "getMaxHitpoints","getHitpoints"->100f;case "getEngineSlot"->engineSlot;
    case "setHitpoints"->{healthWrites++;yield null;}default->null;
   });
   ShipEngineControllerAPI engine=api(ShipEngineControllerAPI.class,(m,a)->switch(m){
    case "getExtendLengthFraction"->length;case "getExtendWidthFraction"->width;case "getExtendGlowFraction"->glow;case "getFlameColorShifter"->tint;
    case "getShipEngines"->List.of(ordinaryNozzle);
    case "isAccelerating"->(controllerMask&1)!=0;case "isAcceleratingBackwards"->(controllerMask&2)!=0;case "isDecelerating"->(controllerMask&4)!=0;
    case "isTurningLeft"->(controllerMask&8)!=0;case "isTurningRight"->(controllerMask&16)!=0;case "isStrafingLeft"->(controllerMask&32)!=0;case "isStrafingRight"->(controllerMask&64)!=0;
    // This is the native API's pulse contract, separately verified by the G-method replay probe.
    case "extendFlame"->{nativePulseCalls++;for(int i=0;i<3;i++)channels.get(i).shift(a[0],(Float)a[i+1],1,1,1);yield null;}
    case "setFlameLevel","forceFlameout","repair"->{controls.add(m);yield null;}default->null;
   });
   ship=api(ShipAPI.class,(m,a)->switch(m){case "getEngineController"->engine;case "getExtraAlphaMult","getExtraAlphaMult2"->1f;
    case "giveCommand"->{controls.add(m);commands.add((ShipCommand)a[0]);controllerMask|=1<<List.of(ShipCommand.ACCELERATE,ShipCommand.ACCELERATE_BACKWARDS,ShipCommand.DECELERATE,ShipCommand.TURN_LEFT,ShipCommand.TURN_RIGHT,ShipCommand.STRAFE_LEFT,ShipCommand.STRAFE_RIGHT).indexOf(a[0]);yield null;}
    case "useSystem","setVelocity","setFacing","setAngularVelocity","setCurrentCR","setHitpoints"->{controls.add(m);yield null;}default->null;});
  }
  void advance(float dt){for(var c:channels)c.advance(dt);tint.advance(dt);}
  void apply(float l,float w,float g,boolean revision){visuals.apply(ship,state(l,w,g),revision);}
  void assertChannels(float l,float w,float g){assertEquals(l,length.getCurr(),.00001f);assertEquals(w,width.getCurr(),.00001f);assertEquals(g,glow.getCurr(),.00001f);}
 }
 static CoopCombatAuthorityFrame.ShipState state(float l,float w,float g){
  var visual=new CoopCombatAuthorityFrame.VisualState("","IDLE",0,0,1,1,-1,Color.CYAN.getRGB(),l,w,g,false);
  return new CoopCombatAuthorityFrame.ShipState("ship","",100,0,0,.7f,0,0,"",0,0,"","",false,1,visual);
 }
 @Test void cachedAuthorityOutputDoesNotBecomeANewTwoSecondPulse(){
  var f=new Fixture();
  for(int frame=0;frame<360;frame++){
   f.apply(1.2f,.8f,1.5f,frame%180==0);f.advance(1f/60);
   f.assertChannels(1.2f,.8f,1.5f);assertEquals(Color.CYAN,f.tint.getCurr());
  }
  assertEquals(0,f.nativePulseCalls);assertTrue(f.controls.isEmpty());
 }
 @Test void sparseAuthorityCadenceKeepsResolvedFlamesSteadyAtDifferentRenderRates(){
  for(int fps:new int[]{15,30,60,144})for(int cadenceMillis:new int[]{100,250}){
   var f=new Fixture();int cadence=Math.max(1,Math.round(cadenceMillis*fps/1000f));
   for(int frame=0;frame<fps*6;frame++){
    f.apply(.65f,.4f,.75f,frame%cadence==0);f.advance(1f/fps);f.assertChannels(.65f,.4f,.75f);
   }
   assertTrue(f.controls.isEmpty());
  }
 }
 @Test void boostDecayCoastReverseAndStopOutputsFollowTheHostWithoutHoldingMaximumFlare(){
  var f=new Fixture();
  // Native thrust (including side/reverse) remains native; these are only its resolved modifiers.
  float[][] resolved={{0,0,0},{1.8f,1.2f,2},{.7f,.6f,.9f},{.2f,.1f,.3f},{0,0,0},{-.8f,-.6f,-.7f},{0,0,0}};
  for(var v:resolved)for(int frame=0;frame<90;frame++){
   f.apply(v[0],v[1],v[2],frame==0);f.advance(1f/60);f.assertChannels(v[0],v[1],v[2]);
  }
  assertTrue(f.controls.isEmpty());assertEquals(0,f.nativePulseCalls);
 }
 @Test void pausedRenderingDoesNotAgeTheOutputAndResumeUsesTheLatestHostValue(){
  var f=new Fixture();f.apply(1,.5f,.75f,true);f.advance(1f/60);
  for(int frame=0;frame<240;frame++){f.apply(1,.5f,.75f,false);f.advance(0);f.assertChannels(1,.5f,.75f);}
  f.apply(0,0,0,true);f.advance(1f/60);f.assertChannels(0,0,0);assertTrue(f.controls.isEmpty());
 }
 @Test void cleanupAfterRemovalReleasesOnlyOurKeyEvenWhenItHappensWhilePaused(){
  var f=new Fixture();Object nativeSystem=new Object();
  for(var c:f.channels)c.shift(nativeSystem,.4f,0,Float.MAX_VALUE,1);
  f.tint.shift(nativeSystem,Color.GREEN,0,Float.MAX_VALUE,1);
  f.apply(1.2f,.8f,1.5f,true);f.advance(1f/60);f.visuals.cleanup();
  f.advance(0);for(var c:f.channels)assertTrue(Float.isFinite(c.getCurr()));
  // Once the entity's native renderer resumes, our key is gone and other effect keys survive.
  f.advance(1f/60);f.assertChannels(.4f,.4f,.4f);assertEquals(Color.GREEN,f.tint.getCurr());
  for(int frame=0;frame<240;frame++)f.advance(1f/60);
  f.assertChannels(.4f,.4f,.4f);assertEquals(Color.GREEN,f.tint.getCurr());assertTrue(f.controls.isEmpty());
 }
 @Test void cleanupWithoutAnotherOwnerReturnsTheNativeChannelsToTheirOriginalBase(){
  var f=new Fixture();f.apply(1.2f,.8f,1.5f,true);f.advance(1f/60);f.visuals.cleanup();f.advance(1f/60);
  f.assertChannels(0,0,0);assertEquals(Color.WHITE,f.tint.getCurr());assertTrue(f.controls.isEmpty());
 }
 @Test void ordinaryPropulsionCommandsContinueEveryRenderWhileAuthoritySamplesAreReused(){
  var f=new Fixture();var mapping=List.of(ShipCommand.ACCELERATE,ShipCommand.ACCELERATE_BACKWARDS,ShipCommand.DECELERATE,ShipCommand.TURN_LEFT,ShipCommand.TURN_RIGHT,ShipCommand.STRAFE_LEFT,ShipCommand.STRAFE_RIGHT);
  for(int mask:new int[]{1,4,0,2,32,64,8,16}){
   var cached=new CoopCombatNativeRuntime.State(mask,false,"",0,0,0,0,0,List.of(new CoopCombatNativeRuntime.Engine(true,false,1)),List.of());
   for(int frame=0;frame<180;frame++){
    f.commands.clear();f.controllerMask=0;
    CoopCombatNativeRuntime.apply(f.ship,cached,id->null,true,Map.of());
    assertEquals(mask==0?List.of():List.of(mapping.get(Integer.numberOfTrailingZeros(mask))),f.commands);
    assertEquals(mask,CoopCombatNativeRuntime.capture(f.ship,s->"",List.of()).thrust());
    int commandCount=f.commands.size(),healthWrites=f.healthWrites;
    f.apply(0,0,0,frame==0);f.advance(1f/60);
    assertEquals(commandCount,f.commands.size());assertEquals(mask,f.controllerMask);assertEquals(healthWrites,f.healthWrites);
   }
  }
  assertFalse(f.controls.contains("setFlameLevel"));assertFalse(f.controls.contains("forceFlameout"));
 }
 @Test void ownManualPilotKeepsItsThrustInsteadOfReceivingDelayedAuthorityThrust(){
  var f=new Fixture();f.controllerMask=1;
  var staleDeceleration=new CoopCombatNativeRuntime.State(4,false,"",0,0,0,0,0,List.of(new CoopCombatNativeRuntime.Engine(true,false,1)),List.of());
  for(int frame=0;frame<180;frame++){
   CoopCombatNativeRuntime.apply(f.ship,staleDeceleration,id->null,false,Map.of());
   f.apply(0,0,0,frame==0);f.advance(1f/60);assertEquals(1,f.controllerMask);assertTrue(f.commands.isEmpty());
  }
  assertTrue(f.controls.isEmpty());
 }
}
