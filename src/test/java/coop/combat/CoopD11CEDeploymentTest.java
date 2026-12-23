package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.time.CoopSharedPauseCoordinator;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CEDeploymentTest {
 static FleetMemberAPI member(String id){return api(FleetMemberAPI.class,(m,a)->m.equals("getId")?id:null);}
 static CampaignFleetAPI fleet(List<FleetMemberAPI> roster,List<FleetMemberAPI> snapshot){
  var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?roster:m.equals("getSnapshot")?new ArrayList<>(snapshot):null);
  return api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
 }
 static ShipAPI ship(String id){return api(ShipAPI.class,(m,a)->switch(m){case "getFleetMemberId"->id;case "isAlive"->true;default->null;});}
 @TestFactory Stream<DynamicTest> allFourPlayersEveryJoinOrderCanDeployWithoutFlagship(){
  var orders=new ArrayList<List<String>>();permute(new ArrayList<>(),new ArrayList<>(List.of("H","A","B","C")),orders);
  return orders.stream().map(order->DynamicTest.dynamicTest(order.toString(),()->{
   var deployed=new ArrayList<FleetMemberAPI>();var bodies=new HashMap<String,ShipAPI>();
   for(String player:order){
    var selected=member(player+"-escort");deployed.add(selected);bodies.put(selected.getId(),ship(selected.getId()));
    var manager=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getDeployedCopy")?deployed:m.equals("getShipFor")?bodies.get(((FleetMemberAPI)a[0]).getId()):null);
    var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getFleetManager")?manager:m.equals("getPlayerShip")?ship("foreign-flagship"):null);
    var own=fleet(List.of(member(player+"-flagship")),List.of(selected));
    var chosen=CoopCombatDeploymentSelection.members(engine,own);
    assertEquals(List.of(selected),chosen);assertNull(CoopCombatDeploymentSelection.pilot(engine,chosen),"escort deployment must preserve native spectator until an explicit command transfer");
   }
  }));
 }
 static void permute(List<String> prefix,List<String> rest,List<List<String>> result){
  if(rest.isEmpty()){result.add(List.copyOf(prefix));return;}
  for(String p:rest){var next=new ArrayList<>(rest);next.remove(p);prefix.add(p);permute(prefix,next,result);prefix.remove(prefix.size()-1);}
 }
 @Test void nativeCommandTransferAmongSelectedShipsIsRetained(){
  var a=member("a");var b=member("b");var current=ship("b");
  var engine=api(CombatEngineAPI.class,(m,x)->m.equals("getPlayerShip")?current:null);
  assertSame(current,CoopCombatDeploymentSelection.pilot(engine,List.of(a,b)));
 }
 @Test void manifestIsSentBeforeAnyPlayerShipExists()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var member=member("escort");var own=fleet(List.of(member("flagship")),List.of(member));
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?own:m.equals("getPersistentData")?r.saved:null));
   var manager=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getDeployedCopy")?List.of(member):null);
   var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getFleetManager")?manager:null);
   var bridge=new CoopBattleBridge(r.a.net,r.a.session,r.now::get,new CoopSharedPauseCoordinator());
   var send=CoopBattleBridge.class.getDeclaredMethod("sendLocalCombatInput",CombatEngineAPI.class,long.class,String.class);send.setAccessible(true);
   var round=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
            CoopCombatPause280Test.activate(bridge,r.a.session,r.h.id(),java.util.Set.of(r.a.id()),round);
            CoopCombatPause280Test.resumed(bridge);
            send.invoke(bridge,engine,1000L,round);
   assertEquals(1,r.a.net.udp.size());
   var packet=CoopMessages.parseDatagram(r.a.net.udp.get(0).data());
   var command=CoopCombatInputCommand.decodeBody(packet.sections().get(0).body());
   assertTrue(command.autopilot());assertEquals(List.of("escort"),CoopCombatEngineReplica.unpack(command.deployedMembers()));
   assertEquals(r.a.id(),CoopBattleEntityId.fromWireKey(command.controlledEntityId()).playerId());
  }
 }
 @Test void undeployedFlagshipDoesNotPinReplicaControlToIt()throws Exception{
  var old=Global.getSector();
  try {
   var own=fleet(List.of(member("flagship"),member("escort")),List.of());
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?own:null));
   var current=new java.util.concurrent.atomic.AtomicReference<ShipAPI>(ship("flagship"));var escort=ship("escort");
   var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getPlayerShip"->current.get();case "getShips"->List.of(escort);case "isEntityInPlay"->true;case "setPlayerShipExternal"->{current.set((ShipAPI)a[0]);yield null;}default->null;});
   var replica=new CoopCombatEngineReplica(engine,"A",v->{});replica.preferControlMember("escort");
   var state=CoopD11BVDeploymentIdentityTest.state("A","escort");assertSame(escort,replica.find(state));
   var bind=CoopCombatEngineReplica.class.getDeclaredMethod("bindPlayerShip",ShipAPI.class,CoopCombatAuthorityFrame.EntityState.class);bind.setAccessible(true);bind.invoke(replica,escort,state);
   assertSame(escort,current.get());
  }finally{Global.setSector(old);}
 }
}
