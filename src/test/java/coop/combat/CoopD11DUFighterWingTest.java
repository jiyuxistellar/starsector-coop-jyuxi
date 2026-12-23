package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Native wing storage plus controlled frame-order simulation; not a complete FighterAI engine run. */
class CoopD11DUFighterWingTest {
 @TestFactory Collection<DynamicTest> lateWingmanKeepsNativeLeaderBookkeepingForTwoToFourParticipants(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int players=n;tests.add(DynamicTest.dynamicTest("participants="+n,()->{
  for(int p=0;p<players;p++){
   var wing=CoopD11DUInputTest.raw(com.fs.starfarer.combat.ai.M.class);// The movement symbol differs between RC8 distributions and can be a Java keyword.
   var getFlock=wing.getClass().getMethod("getLeaderFlockingAI");
   var setFlock=wing.getClass().getMethod("setLeaderFlockingAI",getFlock.getReturnType());
   var flock=CoopD11DUInputTest.raw(getFlock.getReturnType());var ai=new AtomicReference<ShipAIPlugin>();
   ShipAIPlugin leaderAi=api(ShipAIPlugin.class,(m,a)->{if(m.equals("advance")){
       try { setFlock.invoke(wing,flock); } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
   }return null;});ai.set(leaderAi);var stats=new HashMap<String,MutableStat>();var blocked=EnumSet.noneOf(ShipCommand.class);
   var mutable=api(MutableShipStatsAPI.class,(m,a)->stats.computeIfAbsent(m,k->new MutableStat(1)));
   var leader=api(ShipAPI.class,(m,a)->switch(m){case "isFighter","isAlive"->true;case "getWing"->wing;case "getShipAI"->ai.get();case "setShipAI"->{ai.set((ShipAIPlugin)a[0]);yield null;}case "getMutableStats"->mutable;case "getCollisionClass"->CollisionClass.FIGHTER;case "getAlphaMult"->1f;case "getMaxHitpoints"->100f;case "getAllWeapons"->List.of();case "blockCommandForOneFrame"->{blocked.add((ShipCommand)a[0]);yield null;}default->null;});
   var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.of(leader):null);var replica=new CoopCombatEngineReplica(engine,"guest",r->{});var isolate=CoopCombatEngineReplica.class.getDeclaredMethod("isolate",ShipAPI.class);isolate.setAccessible(true);isolate.invoke(replica,leader);assertSame(leaderAi,ai.get());
   // A newly launched wingman can advance after the plugin and before its next pass.
   setFlock.invoke(wing,new Object[]{null});ai.get().advance(.016f);assertDoesNotThrow(()->getFlock.invoke(wing).getClass());assertSame(flock,getFlock.invoke(wing));
   assertEquals(0,stats.get("getHullDamageTakenMult").getModifiedValue());assertTrue(blocked.contains(ShipCommand.FIRE));
   // The old all-ships-null policy reproduces the native missing-component condition.
   setFlock.invoke(wing,new Object[]{null});assertThrows(NullPointerException.class,()->getFlock.invoke(wing).getClass());
  }
 }));}return tests;}
 @Test void ordinaryShipReplicaAiStillSuppressed()throws Exception{
  var f=new CoopCombatEngineReplicaTest.Fixture();var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});var m=CoopCombatEngineReplica.class.getDeclaredMethod("isolate",ShipAPI.class);m.setAccessible(true);m.invoke(replica,f.ship);assertNull(f.currentAi);
 }
}
