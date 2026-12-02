package coop.combat;
import org.junit.jupiter.api.*;
import java.util.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DTDeploymentPoolTest {
 static String id(String p,String ship){return new CoopBattleEntityId(p,ship).wireKey();}
 static FleetMemberAPI member(String id,float cost){return api(FleetMemberAPI.class,(m,a)->switch(m){case "getId"->id;case "getDeploymentPointsCost"->cost;case "canBeDeployedForCombat"->true;default->null;});}
 @TestFactory Collection<DynamicTest> concurrentTwoToFourPlayerDeploymentsShareOneBudgetAndRefundExactlyOnce(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int players=n;tests.add(DynamicTest.dynamicTest("players="+n,()->{
  var pool=new CoopSharedDeploymentPool();pool.begin("battle");for(int i=0;i<players;i++){pool.charge(id("p"+i,"same-local-id"),300);pool.charge(id("p"+i,"same-local-id"),300);}assertEquals(600-players*300,pool.remaining());
  pool.destroyed(id("p0","same-local-id"));pool.destroyed(id("p0","same-local-id"));pool.charge(id("p0","same-local-id"),300);assertEquals(600-(players-1)*300,pool.remaining());
  var replica=new CoopSharedDeploymentPool();replica.begin("battle");replica.accept("battle",pool.revision(),pool.snapshot());assertEquals(pool.remaining(),replica.remaining());replica.accept("battle",1,Map.of());assertEquals(pool.remaining(),replica.remaining());
  pool.begin("next-pursuit");assertEquals(600,pool.remaining());
 }));}return tests;}
 @Test void oneClickSelectsMostExpensiveAffordableOwnReserveAndNotAnEnemyOrDestroyedShip(){var forty=member("forty",40);var twenty=member("twenty",20);assertSame(forty,CoopSharedDeploymentPool.strongest(List.of(twenty,forty),m->true,500));assertSame(twenty,CoopSharedDeploymentPool.strongest(List.of(twenty,forty),m->true,30));assertNull(CoopSharedDeploymentPool.strongest(List.of(twenty,forty),m->true,-1));assertSame(twenty,CoopSharedDeploymentPool.strongest(List.of(twenty,forty),m->m!=forty,500));}
 @Test void badSnapshotCannotPartiallyReplaceAcceptedState(){var p=new CoopSharedDeploymentPool();p.begin("b");p.charge(id("a","1"),40);assertThrows(IllegalArgumentException.class,()->p.accept("b",5,Map.of(id("a","2"),new CoopSharedDeploymentPool.Entry(Float.NaN,false))));assertEquals(560,p.remaining());}
 @Test void reinforcementsSpawnBeyondTopFacingDownAndInitialDeploymentsStillUseBottom(){var e=api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->switch(m){case "getMapWidth","getMapHeight"->12000f;case "getShips"->List.of();default->null;});var a=CoopCombatSpawnPlacement.reinforcement(e,300,List.of());var b=CoopCombatSpawnPlacement.entry(e,300,List.of());assertTrue(a.y>3000&&a.y<6000);assertTrue(b.y< -6000);assertTrue(Math.abs(a.x)<6000);}
 @Test void deploymentControlIsConnectionScopedAndRecognizedByCombatDrain()throws Exception{var scoped=coop.net.CoopNetService.class.getDeclaredMethod("isConnectionScopedControl",coop.net.CoopMessages.Type.class);scoped.setAccessible(true);assertTrue((boolean)scoped.invoke(null,coop.net.CoopMessages.Type.DEPLOYMENT_POOL));var c=Class.forName("coop.net.CoopNetPump");var methods=Arrays.stream(c.getDeclaredMethods()).filter(m->m.getParameterCount()==1&&m.getParameterTypes()[0]==coop.net.CoopMessages.Type.class&&m.getName().toLowerCase().contains("combat")).toList();assertFalse(methods.isEmpty());boolean yes=false;for(var m:methods){m.setAccessible(true);if(java.lang.reflect.Modifier.isStatic(m.getModifiers())&&m.getReturnType()==boolean.class)yes|=(boolean)m.invoke(null,coop.net.CoopMessages.Type.DEPLOYMENT_POOL);}assertTrue(yes);}
}
