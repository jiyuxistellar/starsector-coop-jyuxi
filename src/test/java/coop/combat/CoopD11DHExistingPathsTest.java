package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.mission.FleetSide;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Uses 0.2.44 public/runtime signatures too, for exact baseline regression comparison. */
class CoopD11DHExistingPathsTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){settings.setup();}@AfterEach void reset(){settings.reset();}
 @TestFactory Stream<DynamicTest> remoteDirectionalCommandsAndLocalInputRemainSeparate(){return IntStream.range(0,14).mapToObj(n->DynamicTest.dynamicTest("direction="+(n/2)+" local="+(n%2),()->{
  var commands=new ArrayList<ShipCommand>();var flameWrites=new ArrayList<String>();var controller=api(ShipEngineControllerAPI.class,(m,a)->{flameWrites.add(m);return m.equals("getShipEngines")?List.of():null;});
  var ship=api(ShipAPI.class,(m,a)->{if(m.equals("giveCommand"))commands.add((ShipCommand)a[0]);return m.equals("getEngineController")?controller:null;});
  var state=new CoopCombatNativeRuntime.State(1<<(n/2),false,"",0,0,0,0,0,List.of(),List.of());
  for(int i=0;i<3;i++)CoopCombatNativeRuntime.apply(ship,state,id->null,n%2==0);
  var expected=List.of(ShipCommand.ACCELERATE,ShipCommand.ACCELERATE_BACKWARDS,ShipCommand.DECELERATE,ShipCommand.TURN_LEFT,ShipCommand.TURN_RIGHT,ShipCommand.STRAFE_LEFT,ShipCommand.STRAFE_RIGHT).get(n/2);
  assertEquals(n%2==0?List.of(expected,expected,expected):List.of(),commands);assertFalse(flameWrites.contains("setFlameLevel"));
 }));}
 @Test void actualReplicaCommandGuardAllowsOnlyResolvedRemotePropulsion()throws Exception{
  var f=new CoopCombatEngineReplicaTest.Fixture();var blocked=new HashSet<ShipCommand>();var accepted=new ArrayList<ShipCommand>();
  var controller=api(ShipEngineControllerAPI.class,(m,a)->m.equals("getShipEngines")?List.of():null);
  var remote=(ShipAPI)java.lang.reflect.Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(o,m,a)->{
   return switch(m.getName()){
    case "isAlive"->true;case "getEngineController"->controller;
    case "blockCommandForOneFrame"->{blocked.add((ShipCommand)a[0]);yield null;}
    case "giveCommand"->{if(!blocked.contains((ShipCommand)a[0]))accepted.add((ShipCommand)a[0]);yield null;}
    default->m.invoke(f.ship,a);
   };
  });
  var replica=new CoopCombatEngineReplica(f.engine,"guest",x->{});var frame=CoopCombatEngineReplicaTest.frame();String id=frame.entities().get(0).entityId();
  ((Map<ShipAPI,String>)get(replica,"bindingIds")).put(remote,id);((CoopCombatSnapshotBuffer)get(replica,"snapshots")).offer(frame,100);set(replica,"renderAt",100L);
  var runtime=new CoopCombatNativeRuntime.State(127,false,"",0,0,0,0,0,List.of(),List.of());replica.nativeStates(Map.of(id,runtime));
  var isolate=CoopCombatEngineReplica.class.getDeclaredMethod("isolate",ShipAPI.class);isolate.setAccessible(true);isolate.invoke(replica,remote);CoopCombatNativeRuntime.apply(remote,runtime,x->null,true);
  assertEquals(7,accepted.size());assertTrue(blocked.contains(ShipCommand.FIRE));assertTrue(blocked.contains(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK));assertFalse(blocked.contains(ShipCommand.ACCELERATE));
 }
 static class Scene {
  boolean enemy=true,reserve,local,paused,dialog,friendly=true;int ends;final List<ShipAPI> ships=new ArrayList<>();
  final ShipAPI ally=ship(0),foe=ship(1),own=ship(0);
  ShipAPI ship(int side){return api(ShipAPI.class,(m,a)->switch(m){case "getOwner"->side;case "isAlive"->true;default->null;});}
  final CombatFleetManagerAPI enemies=api(CombatFleetManagerAPI.class,(m,a)->m.equals("getReservesCopy")?reserve?List.of(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(x,y)->null)):List.of():null);
  final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "isInCampaign"->true;case "setPaused"->{paused=(boolean)a[0];yield null;}case "getShips"->{var out=new ArrayList<ShipAPI>();if(friendly)out.add(ally);if(enemy)out.add(foe);if(local)out.add(own);yield out;}case "getFleetManager"->enemies;case "isEntityInPlay"->true;case "isPaused"->paused;case "isUIShowingDialog"->dialog;case "endCombat"->{assertEquals(FleetSide.PLAYER,a[1]);ends++;yield null;}default->null;});
  String remote(ShipAPI s){return s==ally?new CoopBattleEntityId("guest","m1").wireKey():null;}
 }
 @TestFactory Stream<DynamicTest> authorityWithNoShipStillEndsForEveryGuestParticipantMask(){return IntStream.range(1,8).mapToObj(mask->DynamicTest.dynamicTest("guestMask="+mask,()->{try(var r=new Rig()){
  r.h.session.recordSeedLock(123,"seed","fp");var b=CoopD11BQPursuitTest.fresh(r.h,r);var guests=new ArrayList<String>();for(int i=0;i<3;i++)if((mask&(1<<i))!=0)guests.add(List.of(r.a,r.b,r.c).get(i).id());
  var t=new CoopBattleTransition(r.h.session.sessionId(),"transition","battle",r.h.id(),guests,1);t.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);for(String id:guests)t.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);t.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);for(String id:guests)t.apply(CoopBattleTransition.Action.SCENE_READY,id,"",1);t.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"",1);
  set(b,"sharedBattleTransition",t);set(b,"localBattleActive",true);set(b,"localBattleSharesTransition",true);var scene=new Scene();set(b,"combatEntityMapper",(CoopBattleBridge.CombatEntityMapper)scene::remote);
  var publish=CoopBattleBridge.class.getDeclaredMethod("publishAuthorityCombatTerminal",CombatEngineAPI.class,long.class);publish.setAccessible(true);publish.invoke(b,scene.engine,100L);scene.enemy=false;publish.invoke(b,scene.engine,200L);assertEquals(0,scene.ends);publish.invoke(b,scene.engine,1300L);
  assertEquals(1,scene.ends);assertEquals(CoopBattleTransition.Phase.RETURNING,t.phase());assertEquals("WIN",get(b,"pendingOutcome"));assertEquals(guests.size(),r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION&&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.RETURN_BEGIN).count());
  publish.invoke(b,scene.engine,1500L);scene.paused=true;for(int n=0;n<100;n++)b.onCombatFrame(scene.engine,1400+n);assertFalse(scene.paused);assertEquals(1,scene.ends);assertNotEquals(CoopBattleTransition.Phase.CLOSED,t.phase(),"winner alone cannot distribute before campaign-return acknowledgements");
  // API campaign return, followed by real bridge acknowledgements. Only then may settlement close.
  r.now.set(1500);set(b,"localBattleActive",false);for(String id:guests)b.handle(CoopMessages.battleTransition(r.h.session.sessionId(),20,1500,"transition","battle",CoopMessages.BattleTransitionAction.RETURN_READY,"","","","").withSenderId(id));
  assertEquals(CoopBattleTransition.Phase.CLOSED,t.phase());
  var reward=Class.forName("coop.rewards.CoopD11BSFourPlayerRewardsMatrixTest").getDeclaredMethod("run",int.class,int.class);reward.setAccessible(true);reward.invoke(null,(mask<<1)|1,Integer.numberOfTrailingZeros(mask)+1);
 }}));}
}
