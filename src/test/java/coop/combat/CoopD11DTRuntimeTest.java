package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import coop.net.*;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DTRuntimeTest {
 static class Scene {
  final List<ShipAPI> ships=new ArrayList<>();final List<FleetMemberAPI> dead=new ArrayList<>();final Map<FleetMemberAPI,ShipAPI> deployed=new IdentityHashMap<>();final Map<ShipAPI,String> owners=new IdentityHashMap<>();final List<FleetMemberAPI> roster=new ArrayList<>();final Map<FleetMemberAPI,String> memberOwners=new IdentityHashMap<>();final AtomicInteger count=new AtomicInteger(),limit=new AtomicInteger();final Map<ShipAPI,Float> facing=new IdentityHashMap<>();final Map<ShipAPI,Boolean> allies=new IdentityHashMap<>();
  final CombatFleetManagerAPI manager;final CombatEngineAPI engine;
  Scene(List<End> players){
   for(var e:players)for(float cost:List.of(20f,40f)){var m=CoopD11DTDeploymentPoolTest.member(e.id()+"-"+(int)cost,cost);roster.add(m);memberOwners.put(m,e.id());}
   manager=api(CombatFleetManagerAPI.class,(m,a)->switch(m){
    case "getReservesCopy"->roster;case "getDestroyedCopy"->dead;case "getDisabledCopy","getDeployedCopy"->List.of();case "getShipFor"->deployed.get(a[0]);case "getCurrStrength"->(int)deployed.keySet().stream().filter(x->!dead.contains(x)).mapToDouble(FleetMemberAPI::getDeploymentPointsCost).sum();case "setMaxStrength"->{limit.set((int)a[0]);yield null;}
    case "spawnFleetMember"->{var member=(FleetMemberAPI)a[0];var loc=new Vector2f((Vector2f)a[1]);ShipAPI[] ref={null};ref[0]=api(ShipAPI.class,(n,b)->switch(n){case "getFleetMember"->member;case "getFleetMemberId"->member.getId();case "getOwner"->0;case "isAlive"->!dead.contains(member);case "isHulk"->dead.contains(member);case "getLocation"->loc;case "getVelocity"->new Vector2f();case "getCollisionRadius"->300f;case "setAlly"->{allies.put(ref[0],(boolean)b[0]);yield null;}default->null;});ships.add(ref[0]);deployed.put(member,ref[0]);owners.put(ref[0],memberOwners.get(member));facing.put(ref[0],(float)a[2]);count.incrementAndGet();yield ref[0];}
    default->null;
   });
   engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->ships;case "getFleetManager"->manager;case "getMapHeight","getMapWidth"->12000f;case "isEntityInPlay"->ships.contains(a[0]);default->null;});
  }
  void local(End end){var fd=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?roster.stream().filter(x->memberOwners.get(x).equals(end.id())).toList():null);var f=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?fd:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?f:null));}
  FleetMemberAPI resolve(String id){var key=CoopBattleEntityId.fromWireKey(id);return roster.stream().filter(m->memberOwners.get(m).equals(key.playerId())&&m.getId().equals(key.localEntityId())).findFirst().orElse(null);}
  String key(ShipAPI ship){return new CoopBattleEntityId(owners.get(ship),ship.getFleetMemberId()).wireKey();}
  CoopMessages.Message request(Rig r,End end,String token){var ids=roster.stream().filter(m->memberOwners.get(m).equals(end.id())).map(FleetMemberAPI::getId).toList();return new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,r.h.session.sessionId(),1,1,new JSONObject(Map.of("action","REQUEST","battleId","battle","nonce",token,"members",new JSONArray(ids))).toString(),end.id());}
 }
 @TestFactory Collection<DynamicTest> actualAuthoritySpawnAndReplicaLedgerForTwoToFourPlayers(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int total=n;tests.add(DynamicTest.dynamicTest("players="+n,()->{try(var r=new Rig()){
  var ends=List.of(r.h,r.a,r.b,r.c).subList(0,total);var scene=new Scene(ends);scene.local(r.h);var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);var players=new HashSet<String>();ends.forEach(e->players.add(e.id()));
  rt.tick(scene.engine,"battle",true,r.h.id(),players,scene::key,scene::resolve,100);assertEquals(600,scene.limit.get());
  for(var end:ends.subList(1,total)){var request=scene.request(r,end,"once-"+end.id());rt.handle(request,200);rt.handle(request,201);}
  assertEquals(total-1,scene.count.get());assertEquals(600-(total-1)*40,rt.pool.remaining());for(var ship:scene.ships){assertEquals(270f,scene.facing.get(ship));assertTrue(ship.getLocation().y>3000&&ship.getLocation().y<6000);assertTrue(scene.allies.get(ship));assertEquals(40,ship.getFleetMember().getDeploymentPointsCost());}
  var message=r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.DEPLOYMENT_POOL).reduce((a,b)->b).orElseThrow().m();
  scene.local(r.a);var replica=new CoopSharedDeploymentRuntime(r.a.net,r.a.session);replica.tick(scene.engine,"battle",false,r.h.id(),players,scene::key,scene::resolve,250);replica.handle(message,251);assertEquals(rt.pool.remaining(),replica.pool.remaining());
  scene.local(r.h);var destroyed=scene.ships.remove(0);scene.dead.add(destroyed.getFleetMember());rt.tick(scene.engine,"battle",true,r.h.id(),players,scene::key,scene::resolve,1000);float after=rt.pool.remaining();assertEquals(600-(total-2)*40,after);rt.tick(scene.engine,"battle",true,r.h.id(),players,scene::key,scene::resolve,1100);assertEquals(after,rt.pool.remaining());
 }}));}return tests;}
 @Test void ownOneClickUsesOwnReserveWithoutCreatingPicker(){try(var r=new Rig()){
  var scene=new Scene(List.of(r.h,r.a));scene.local(r.h);var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);rt.tick(scene.engine,"battle",true,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,1);rt.request(2);assertEquals(1,scene.count.get());assertEquals(560,rt.pool.remaining());assertFalse(scene.allies.values().iterator().next());
 }}
 @Test void roomHostOutsideBattleRelaysRequestAndStateButRejectsAReplicaPretendingToBeAuthority(){try(var r=new Rig()){
  String id=r.invite();r.active(id);var request=new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,r.h.session.sessionId(),1,1,new JSONObject(Map.of("action","REQUEST","battleId",id,"nonce","n","members",new JSONArray())).toString(),r.b.id());assertTrue(r.h.co.relayControl(request));r.deliver(r.h,r.a);assertTrue(r.a.controls.stream().anyMatch(m->m.type()==CoopMessages.Type.DEPLOYMENT_POOL&&m.senderId().equals(r.b.id())));
  var state=new CoopMessages.Message(request.type(),request.sessionId(),2,2,new JSONObject(Map.of("action","STATE","battleId",id)).toString(),r.a.id());assertTrue(r.h.co.relayControl(state));r.deliver(r.h,r.b);assertTrue(r.b.controls.stream().anyMatch(m->m.type()==CoopMessages.Type.DEPLOYMENT_POOL&&m.senderId().equals(r.a.id())));assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(new CoopMessages.Message(state.type(),state.sessionId(),state.seq(),state.sentAtMillis(),state.payloadJson(),r.b.id())));
 }}
 @Test void clickIsConsumedAndNativeKeyboardInputIsLeftUntouched(){
  var previous=Global.getSettings();Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getScreenWidth")?1200f:null));try{
   var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingCommandUI")?true:null);var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getCombatUI")?ui:null);var count=new AtomicInteger();var used=new AtomicBoolean();var event=api(com.fs.starfarer.api.input.InputEventAPI.class,(m,a)->switch(m){case "isLMBDownEvent"->true;case "getX"->1000;case "getY"->145;case "consume"->{used.set(true);yield null;}default->null;});new CoopReinforcementButton().capture(engine,List.of(event),count::incrementAndGet);assertEquals(1,count.get());assertTrue(used.get());
   var key=api(com.fs.starfarer.api.input.InputEventAPI.class,(m,a)->m.equals("isControlDownEvent")?a[0].equals("SHOW_REINFORCEMENTS"):null);new CoopReinforcementButton().capture(engine,List.of(key),count::incrementAndGet);assertEquals(1,count.get());
  }finally{Global.setSettings(previous);}
 }
}
