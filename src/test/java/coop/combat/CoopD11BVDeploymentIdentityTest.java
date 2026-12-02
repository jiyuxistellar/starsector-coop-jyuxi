package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BVDeploymentIdentityTest {
 static String id(String owner,String member){return new CoopBattleEntityId(owner,"fleet-member:"+member).wireKey();}
 static CoopCombatAuthorityFrame.EntityState state(String owner,String member){var e=CoopCombatEngineReplicaTest.frame().entities().get(0);return new CoopCombatAuthorityFrame.EntityState(id(owner,member),owner,e.kind(),CoopSharedCombatFrame.Side.FRIENDLY,e.specId(),e.displayName(),e.x(),e.y(),e.velocityX(),e.velocityY(),e.facing(),e.angularVelocity(),e.hullFraction(),e.fluxLevel(),e.shieldPresent(),e.shieldActive(),e.shieldType(),e.shieldFacing(),e.shieldRadius(),e.shieldArc(),true,"","","");}
 static class World implements AutoCloseable{
  final SectorAPI old=Global.getSector();final List<ShipAPI> ships=new ArrayList<>();final Map<ShipAPI,CoopCombatEngineReplicaTest.Fixture> fixtures=new IdentityHashMap<>();
  World(int count){var members=new ArrayList<FleetMemberAPI>();for(int n=0;n<count;n++){String member="same"+n;var f=new CoopCombatEngineReplicaTest.Fixture();ShipAPI s=api(ShipAPI.class,(m,a)->m.equals("getFleetMemberId")?member:m.equals("isAlive")?true:invoke(f.ship,m,a));ships.add(s);fixtures.put(s,f);members.add(api(FleetMemberAPI.class,(m,a)->m.equals("getId")?member:null));}
   var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")||m.equals("getSnapshot")?members:null);var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:null));
  }
  Object invoke(ShipAPI ship,String name,Object[] args){try{for(var m:ShipAPI.class.getMethods())if(m.getName().equals(name)&&m.getParameterCount()==args.length)return m.invoke(ship,args);return null;}catch(Exception ex){throw new IllegalStateException(ex);}}
  final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?ships:m.equals("isEntityInPlay")?ships.contains(a[0]):null);
  public void close(){Global.setSector(old);}
 }
 @TestFactory Stream<DynamicTest> allFourOwnersAndBothDeploymentOrdersCannotStealLocalMembers(){var tests=new ArrayList<DynamicTest>();for(String local:List.of("H","A","B","C"))for(String remote:List.of("H","A","B","C"))if(!local.equals(remote))for(int count:List.of(2,4))for(boolean remoteFirst:List.of(false,true)){tests.add(DynamicTest.dynamicTest(local+"/"+remote+"/ships="+count+"/remoteFirst="+remoteFirst,()->{try(var w=new World(count)){
   var replica=new CoopCombatEngineReplica(w.engine,local,r->{});for(int n=0;n<count;n++){var own=state(local,"same"+n);var other=state(remote,"same"+n);if(remoteFirst)assertNull(replica.find(other));assertSame(w.ships.get(n),replica.find(own));if(!remoteFirst)assertNull(replica.find(other));assertNull(replica.findRemoved(other.entityId()));}assertEquals(count,w.ships.size());
  }}));}return tests.stream();}
 @Test void unboundLocalReinforcementStaysVisibleUntilItsSnapshotArrives()throws Exception{try(var w=new World(2)){
  var r=new CoopCombatEngineReplica(w.engine,"A",v->{});var received=CoopCombatEngineReplica.class.getDeclaredField("receivedFrame");received.setAccessible(true);received.set(r,true);var applied=CoopCombatEngineReplica.class.getDeclaredField("applied");applied.setAccessible(true);((Set<ShipAPI>)applied.get(r)).add(w.ships.get(0));
  var isolate=CoopCombatEngineReplica.class.getDeclaredMethod("isolate",ShipAPI.class);isolate.setAccessible(true);isolate.invoke(r,w.ships.get(1));assertEquals(1f,w.fixtures.get(w.ships.get(1)).alpha);
 }}
 @Test void authenticatedMirrorIdentityUsesOwnerRatherThanSourceMemberNumber()throws Exception{try(var w=new World(0)){
  var f=new CoopCombatEngineReplicaTest.Fixture();var nativeShip=api(ShipAPI.class,(m,a)->m.equals("getFleetMemberId")?"native-unique":w.invoke(f.ship,m,a));w.ships.add(nativeShip);
  CoopCombatEngineReplica r;try{r=CoopCombatEngineReplica.class.getConstructor(CombatEngineAPI.class,String.class,java.util.function.Consumer.class,java.util.function.Function.class).newInstance(w.engine,"A",(java.util.function.Consumer<CoopCombatAuthorityFrame.Removal>)v->{},(java.util.function.Function<ShipAPI,String>)s->id("B","same0"));}catch(NoSuchMethodException old){r=new CoopCombatEngineReplica(w.engine,"A",v->{});}
  assertSame(nativeShip,r.find(state("B","same0")));assertNull(r.find(state("C","same0")));
 }}
}
