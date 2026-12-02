package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.combat.MutableStat;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.lang.reflect.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJControlsTest {
 static ShipAPI guidance(String id){var sys=api(ShipSystemAPI.class,(m,a)->m.equals("getId")?id:null);return api(ShipAPI.class,(m,a)->m.equals("getSystem")?sys:null);}
 @Test void heldGuidanceRepeatsWhileOtherToggleSystemsStayEdgeTriggered(){
  var input=new CoopCombatPilotInputCollector();var down=api(InputEventAPI.class,(m,a)->m.equals("isControlDownEvent")||m.equals("isControlActivatedEvent")?a[0].equals("SHIP_USE_SYSTEM"):null);input.capture(List.of(down));assertTrue(input.snapshotAndClearTransientRequests().systemActivationRequested());assertFalse(input.snapshotAndClearTransientRequests().systemActivationRequested());assertTrue(input.heldGuidance(guidance("mote_control")));assertFalse(input.heldGuidance(guidance("burndrive")));
  var up=api(InputEventAPI.class,(m,a)->m.equals("isConsumed")?true:m.equals("isControlUpEvent")?a[0].equals("SHIP_USE_SYSTEM"):null);input.capture(List.of(up));assertFalse(input.heldGuidance(guidance("mote_control")));input.reset();assertFalse(input.heldGuidance(guidance("mote_control")));
 }
 @Test void phaseNativeTimeAllowanceDoesNotPullAnExpectedLocalLeadBack()throws Exception{assertEquals(45,motion(3),.001);assertTrue(motion(1)<45);}
 float motion(float scale)throws Exception{
  var fixture=new CoopCombatEngineReplicaTest.Fixture();var stat=new MutableStat(1);stat.modifyMult("phase",scale);var stats=api(MutableShipStatsAPI.class,(m,a)->m.equals("getTimeMult")?stat:null);
  var ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->m.getName().equals("getMutableStats")?stats:m.invoke(fixture.ship,a));
  var motion=new CoopCombatLocalMotion();motion.apply(ship,CoopD11BBMotionTest.sample(1,0,1000),CoopD11AYBaselineTest.pose(0),1000);fixture.location.x=45;motion.apply(ship,CoopD11BBMotionTest.sample(2,3,1033),CoopD11AYBaselineTest.pose(3),1033);return fixture.location.x;
 }
 @Test void guidanceVisualRateIsBoundedAndDoesNotCatchUpInABurst(){
  var time=new AtomicLong();var arcs=new AtomicInteger();var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("spawnEmpArcVisual"))arcs.incrementAndGet();return null;});var ship=api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:m.equals("getLocation")?new Vector2f():null);
  var driver=new CoopCombatSystemVisuals(time::get);var state=CoopD11DHVisualsTest.state(new CoopCombatNativeRuntime.SystemTarget(true,10,20,"",10,123,true));
  for(int i=0;i<=100;i++){time.set(i*1_000_000L);driver.apply(engine,ship,state,id->null,i);}assertEquals(7,arcs.get());time.set(2_000_000_000L);driver.apply(engine,ship,CoopD11DHVisualsTest.state(new CoopCombatNativeRuntime.SystemTarget(true,10,20,"",8,123,true)),id->null,2000);assertEquals(8,arcs.get());
 }
 @Test void confirmedReturnClearsNativeInfiniteMinimumCombatHoldOnlyForAKnownWinner(){
  var timer=new AtomicReference<Float>(Float.MAX_VALUE);var ends=new AtomicInteger();var engine=api(CombatEngineAPI.class,(m,a)->{if(m.equals("setCombatNotOverFor"))timer.set((Float)a[0]);if(m.equals("endCombat"))ends.incrementAndGet();return null;});var exit=new CoopCombatReturnExit();assertFalse(exit.request(engine,"b","UNKNOWN"));assertEquals(Float.MAX_VALUE,timer.get());assertTrue(exit.request(engine,"b","WIN"));assertEquals(0f,timer.get());exit.maintain(engine);assertEquals(1,ends.get());
 }
}
