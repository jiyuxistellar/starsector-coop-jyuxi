package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AYSmoothingTest {
 static CoopCombatVisualMotion.Pose pose(float x){return new CoopCombatVisualMotion.Pose(x,0,0);}
 @Test void repeatedPacketJitterCannotAccumulateAnEverGrowingPullback(){
  var before=new CoopD11AYOldRemoteMotion();var after=new CoopCombatRemoteMotion();float oldLast=0,newLast=0,oldBack=0,newBack=0,oldLag=0,newLag=0,oldStepError=0,newStepError=0;
  for(int i=0;i<600;i++){
   float truth=i*8,jitter=i%17==8?50:i%17==9?-50:0;var target=pose(truth+jitter);
   float old=before.sample(target,i+1,1000+i*16,500,0,0).x(),next=after.sample(target,i+1,1000+i*16,500,0,0).x();
   if(i>0){oldStepError=Math.max(oldStepError,Math.abs(old-oldLast-8));newStepError=Math.max(newStepError,Math.abs(next-newLast-8));}
   oldBack=Math.max(oldBack,oldLast-old);newBack=Math.max(newBack,newLast-next);oldLag=Math.max(oldLag,Math.abs(truth-old));newLag=Math.max(newLag,Math.abs(truth-next));oldLast=old;newLast=next;
  }
  System.out.println("SIMULATION_ONLY frames=600 oldMaxBackstep="+oldBack+" newMaxBackstep="+newBack+" oldPeakError="+oldLag+" newPeakError="+newLag+" oldMaxStepError="+oldStepError+" newMaxStepError="+newStepError);
  assertTrue(newBack<=oldBack);assertTrue(newStepError<oldStepError);assertTrue(newLag<oldLag);assertTrue(after.maximumOffset()<=CoopCombatRemoteMotion.MAX_OFFSET+.001);
 }
 @Test void constantVelocityDoesNotAcquireExtraInterpolationDebt(){var p=new CoopCombatRemoteMotion();for(int n=0;n<300;n++)assertEquals(n*8,p.sample(pose(n*8),n+1,1000+n*16,500,0,0).x(),.001);assertEquals(0,p.corrections());}
 @Test void pureRotationJitterIsSmoothedWithoutChangingPosition(){var p=new CoopCombatRemoteMotion();p.sample(pose(0),1,1000,0,0,0);var next=p.sample(new CoopCombatVisualMotion.Pose(0,0,30),2,1016,0,0,0);assertEquals(0,next.x());assertEquals(0,next.facing(),.001);assertEquals(30,p.sample(new CoopCombatVisualMotion.Pose(0,0,30),3,1136,0,0,0).facing(),.001);}
 @Test void aTrueAuthoritativeTeleportStillClearsCorrectionDebt(){var p=new CoopCombatRemoteMotion();p.sample(pose(0),1,1000,0,0,0);p.sample(pose(100),2,1016,0,0,0);assertEquals(2000,p.sample(pose(2000),3,1032,0,0,0).x());assertEquals(1,p.hardResets());}
 @Test void correctionFinishesWhileSourceSequenceIsUnchanged(){var p=new CoopCombatRemoteMotion();p.sample(pose(0),1,1000,0,0,0);p.sample(pose(100),2,1016,0,0,0);assertEquals(100,p.sample(pose(100),2,1136,0,0,0).x());}
 @Test void slowRenderCallbackCannotExpandTheLocalCorrectionStep(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,CoopD11AYBaselineTest.sample(1,0,0,1000),pose(0),1000);for(int n=2;n<20;n++){r.f.location.x=1200;float before=r.f.location.x;p.apply(r.ship,CoopD11AYBaselineTest.sample(n,0,0,1000+n*120),pose(0),1000+n*120);assertTrue(before-r.f.location.x<=80.01);}}
 @Test void localNativeVelocityIsNotOverwrittenByAnOldAuthorityVelocity(){var r=new CoopD11AVRuntimeTest.Rig();var p=new CoopCombatLocalMotion();p.apply(r.ship,CoopD11AYBaselineTest.sample(1,0,0,1000),pose(0),1000);r.f.location.x=100;r.f.velocity.set(200,30);p.apply(r.ship,CoopD11AYBaselineTest.sample(2,0,0,1016),pose(0),1016);assertEquals(200,r.f.velocity.x);assertEquals(30,r.f.velocity.y);}
 @Test void staleRenderGapDoesNotReplayAnOldOffset(){var p=new CoopCombatRemoteMotion();p.sample(pose(0),1,1000,0,0,0);p.sample(pose(100),2,1016,0,0,0);assertEquals(400,p.sample(pose(400),3,2000,0,0,0).x());}
}
