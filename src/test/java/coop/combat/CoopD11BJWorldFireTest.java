package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic API simulations, not Windows gameplay acceptance. */
class CoopD11BJWorldFireTest {
 @Test void remoteFireUsesWorldWeaponAngleEvenWhenDisplayedHullLagsByNinetyDegrees(){
  for(float heading:new float[]{0,90,180,270}){
   var r=new CoopD11AWWeaponsTest.Rig();r.local=false;float[] angle={-1};
   var weapon=api(WeaponAPI.class,(m,a)->{if(m.equals("setCurrAngle")){angle[0]=(float)a[0];return null;}return invoke(r.weapon,m,a);});
   var ship=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?List.of(weapon):m.equals("getFacing")?0f:invoke(r.ship,m,a));
   var p=new CoopCombatNativePresentation(r.engine,id->ship);p.nativeWeapons(s->true,s->false,()->0);
   var w=new CoopCombatAuthorityFrame.WeaponState(CoopD11BHShotDirectionTest.ID,"WS0001","lightautocannon",0,10,true,false,heading);
   p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11BHShotDirectionTest.hull(90)),List.of(w),List.of(),List.of()),1000);
   p.advance(1000);assertEquals(heading,angle[0],.001,"absolute world firing angle must not follow hull presentation lag");assertTrue(r.force);p.cleanup();
  }
 }
 @Test void completeReplicaAlsoKeepsWorldAimBeforeNativeWeaponDrive(){
  var r=new CoopD11AWWeaponsTest.Rig();float[] angle={-1};
  var weapon=api(WeaponAPI.class,(m,a)->{if(m.equals("setCurrAngle")){angle[0]=(float)a[0];return null;}return invoke(r.weapon,m,a);});
  var ship=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?List.of(weapon):m.equals("getFacing")?0f:invoke(r.ship,m,a));
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->List.of(ship);case "getPlayerShip"->null;case "isEntityInPlay"->a[0]==ship;default->invoke(r.engine,m,a);});
  var p=new CoopCombatEngineReplica(engine,"guest",x->{});
  var w=new CoopCombatAuthorityFrame.WeaponState(CoopD11BHShotDirectionTest.ID,"WS0001","lightautocannon",0,10,true,false,90);
  p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11BHShotDirectionTest.hull(90)),List.of(w),List.of(),List.of()),1000);
  p.advance(1000);assertEquals(90,angle[0],.001);p.cleanup();
 }
 @Test void firstBallisticHandoffUsesLatestEntityRevisionInsteadOfDelayedDisplayPose(){
  for(var detail:List.of(CoopCombatSyncDetail.LIGHT,CoopCombatSyncDetail.PRECISE)){
  var r=new CoopD11UNativePresentationTest.Fixture();
  var p=new CoopCombatNativePresentation(r.engine,id->r.ship,detail);
  var old=CoopD11BHShotDirectionTest.bullet(100,250,400,0,0);
  var latest=CoopD11BHShotDirectionTest.bullet(110,270,0,400,90);
  p.setMotionSampler(id->id.equals("shot")?new CoopCombatSnapshotBuffer.MotionSample(latest,2,1000,1000):null);
  p.setPoseSampler((state,now)->new CoopCombatVisualMotion.Pose(100,250,0));
  p.offer(CoopD11UNativePresentationTest.frame(2,List.of(CoopD11BHShotDirectionTest.hull(90),old),List.of(),List.of(),List.of()),1000);
  p.advance(1000);assertEquals(new Vector2f(0,400),r.velocity);assertEquals(new Vector2f(110,270),r.position);p.cleanup();
  }
 }
 @Test void localManualAimIsNeverOverwrittenByRemoteWorldAngle(){
  var r=new CoopD11AWWeaponsTest.Rig();var weapon=api(WeaponAPI.class,(m,a)->{if(m.equals("setCurrAngle"))throw new AssertionError("local manual angle overwritten");return invoke(r.weapon,m,a);});
  var ship=api(ShipAPI.class,(m,a)->m.equals("getAllWeapons")?List.of(weapon):invoke(r.ship,m,a));
  var p=new CoopCombatNativePresentation(r.engine,id->ship);p.nativeWeapons(s->true,s->true,()->1);
  p.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);p.advance(1000);p.cleanup();
 }
 static Object invoke(Object target,String name,Object[] args){
  try{
  for(var m:target.getClass().getInterfaces()[0].getMethods())if(m.getName().equals(name)&&m.getParameterCount()==(args==null?0:args.length))return m.invoke(target,args);
  return null;
  }catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}
 }
}
