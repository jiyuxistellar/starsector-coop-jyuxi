package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
/** Integrates velocity at 100 Hz; identical packet schedules feed old and new algorithms. */
class CoopD11BBReplayTest {
 record Result(int stops,int backwards,float maxStep,float end){}
 Result replay(String schedule,boolean old)throws Exception{
  var f=new CoopCombatEngineReplicaTest.Fixture();var modern=new CoopCombatNativeRemoteMotion();var legacy=new CoopD11BBOldRemoteMotion();
  var s=CoopD11BBMotionTest.sample(1,0,1000);long sequence=1;int stops=0,back=0;float max=0;
  StringBuilder csv=new StringBuilder("time_ms,x,velocity,step\n");
  for(int time=0;time<=3000;time+=10){
   float prior=f.location.x;if(time>0)f.location.x+=f.velocity.x*.01f;
   boolean packet=time%20==0;
   if(schedule.equals("gap")&&time>500&&time<1100)packet=false;
   if(schedule.equals("burst"))packet=time%200==0;
   if(packet){sequence++;s=CoopD11BBMotionTest.sample(sequence,Math.max(0,time-40)*.1f,1000+time);
    // Same-timestamp burst, monotonically increasing source revisions.
    if(schedule.equals("burst")&&time>0){for(int age:new int[]{120,80}){var b=CoopD11BBMotionTest.sample(sequence++,Math.max(0,time-age)*.1f,1000+time);if(old)legacy.apply(f.ship,b,b.state(),b.tick(),1000+time);else modern.apply(f.ship,b,b.state(),b.tick(),1000+time);}s=CoopD11BBMotionTest.sample(++sequence,Math.max(0,time-40)*.1f,1000+time);}}
   if(old)legacy.apply(f.ship,s,s.state(),s.tick(),1000+time);else modern.apply(f.ship,s,s.state(),s.tick(),1000+time);
   float step=f.location.x-prior;if(time>0){if(Math.abs(step)<.0001)stops++;if(step<-.001)back++;max=Math.max(max,Math.abs(step));}
   csv.append(time+","+f.location.x+","+f.velocity.x+","+step+"\n");
  }
  Path folder=Path.of("reports/D11BB/replay");Files.createDirectories(folder);Files.writeString(folder.resolve(schedule+(old?"_old":"_new")+".csv"),csv);
  return new Result(stops,back,max,f.location.x);
 }
 @Test void identicalStreamsKeepNativeMotionContinuous()throws Exception{
  StringBuilder report=new StringBuilder("API simulation only; 100 Hz native vector integration, speed=100 units/s; not game FPS or measured network RTT.\n");
  for(String schedule:new String[]{"continuous","gap","burst"}){var old=replay(schedule,true);var current=replay(schedule,false);report.append(schedule+" old="+old+" new="+current+"\n");assertEquals(0,current.stops(),schedule);assertEquals(0,current.backwards(),schedule);assertTrue(current.maxStep()<=1.25,schedule);assertTrue(current.end()>270,schedule);}
  Files.writeString(Path.of("reports/D11BB/replay/SUMMARY.txt"),report);
 }
 @Test void realTeleportResetsRatherThanDraggingForSeconds(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatNativeRemoteMotion();var s=CoopD11BBMotionTest.sample(1,0,1000);m.apply(f.ship,s,s.state(),1,1000);var b=CoopD11BBMotionTest.sample(2,2000,1016);m.apply(f.ship,b,b.state(),2,1016);assertEquals(2000,f.location.x);}
 @Test void sameTimestampPacketsDoNotApplyMultipleCorrectionSteps(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatNativeRemoteMotion();var s=CoopD11BBMotionTest.sample(1,0,1000);m.apply(f.ship,s,s.state(),1,1000);for(int i=2;i<20;i++){s=CoopD11BBMotionTest.sample(i,30,1000);m.apply(f.ship,s,s.state(),i,1000);}assertEquals(0,f.location.x);}
 @Test void stationaryCorrectionConvergesWithoutOvershoot(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatNativeRemoteMotion();var a=CoopD11AYBaselineTest.sample(1,0,0,1000);m.apply(f.ship,a,a.state(),1,1000);var b=CoopD11AYBaselineTest.sample(2,100,0,1020);float last=0;for(int t=1020;t<2500;t+=20){m.apply(f.ship,b,b.state(),2,t);assertTrue(f.location.x>=last&&f.location.x<=100.001);last=f.location.x;}assertEquals(100,f.location.x,.1);}

 @Test void headingCorrectionUsesShortPathAndDoesNotSnap(){var f=new CoopCombatEngineReplicaTest.Fixture();var ship=(com.fs.starfarer.api.combat.ShipAPI)java.lang.reflect.Proxy.newProxyInstance(com.fs.starfarer.api.combat.ShipAPI.class.getClassLoader(),new Class[]{com.fs.starfarer.api.combat.ShipAPI.class},(p,m,a)->m.getName().equals("getFacing")?f.writes.getOrDefault("setFacing",0f):m.invoke(f.ship,a));var m=new CoopCombatNativeRemoteMotion();var a=CoopD11BBMotionTest.sample(1,0,1000);m.apply(ship,a,a.state(),1,1000);f.writes.put("setFacing",350f);var b=CoopD11BBMotionTest.sample(2,0,1020);m.apply(ship,b,b.state(),2,1020);float heading=((Number)f.writes.get("setFacing")).floatValue();assertTrue(heading>350&&heading<352);}
 @Test void localOutOfOrderSampleCannotMovePilot(){var f=new CoopCombatEngineReplicaTest.Fixture();var m=new CoopCombatLocalMotion();var a=CoopD11BBMotionTest.sample(2,40,1000);m.apply(f.ship,a,CoopD11AYBaselineTest.pose(40),1000);f.location.x=60;var b=CoopD11BBMotionTest.sample(1,0,990);m.apply(f.ship,b,CoopD11AYBaselineTest.pose(0),1016);assertEquals(60,f.location.x);}
}
