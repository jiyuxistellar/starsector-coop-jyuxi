package coop.combat;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.combat.CoopD11AJFirstInputTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CLReturnReplayTest {
 static class Net extends CoopDelegatedBattleCoordinatorTest.Net{
  Net(String id){super(CoopConnectionRole.HOST,id);}public int peerCapacity(){return 3;}
 }
 static CoopBattleTransition active(CoopDelegatedBattleCoordinatorTest.Rig r){
  var t=new CoopBattleTransition(r.h.session.sessionId(),"transition","battle",r.h.id(),List.of(r.a.id(),r.b.id(),r.c.id()),1);
  t.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);
  for(var e:List.of(r.a,r.b,r.c))t.apply(CoopBattleTransition.Action.ACCEPT,e.id(),"",1);
  t.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);
  for(var e:List.of(r.a,r.b,r.c))t.apply(CoopBattleTransition.Action.SCENE_READY,e.id(),"",1);
  t.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"",1);return t;
 }
 @Test void temporarySecondaryDisconnectKeepsAdmissionUntilGraceExpires()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");
   var net=new Net(r.h.id());net.connected.addAll(List.of(r.a.id(),r.c.id()));
   var bridge=new CoopBattleBridge(net,r.h.session,()->100L,new coop.time.CoopSharedPauseCoordinator());var t=active(r);set(bridge,"sharedBattleTransition",t);
   r.h.session.peerRegistry().markReconnecting(r.b.id());
   var prune=CoopBattleBridge.class.getDeclaredMethod("pruneDisconnectedBattleGuests",long.class);prune.setAccessible(true);prune.invoke(bridge,100);
   assertTrue(t.isParticipant(r.b.id()));r.h.session.removePeer(r.b.id());prune.invoke(bridge,200);assertFalse(t.isParticipant(r.b.id()));assertTrue(t.isParticipant(r.c.id()));
  }
 }
 @Test void completedReturnReplaysOnlyForAuthenticatedOriginalParticipant()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");
   var net=new Net(r.h.id());net.connected.addAll(List.of(r.a.id(),r.b.id(),r.c.id()));
   var bridge=new CoopBattleBridge(net,r.h.session,()->100L,new coop.time.CoopSharedPauseCoordinator());var t=active(r);set(bridge,"sharedBattleTransition",t);
   var send=CoopBattleBridge.class.getDeclaredMethod("sendTransitionAction",CoopMessages.BattleTransitionAction.class,String.class);send.setAccessible(true);
   send.invoke(bridge,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN");t.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.h.id(),"WIN",1);
   for(var e:List.of(r.a,r.b,r.c))t.apply(CoopBattleTransition.Action.RETURN_READY,e.id(),"",1);
   t.apply(CoopBattleTransition.Action.RETURN_COMMIT,r.h.id(),"",1);send.invoke(bridge,CoopMessages.BattleTransitionAction.RETURN_COMMIT,"returned");net.wire.clear();
   bridge.replayConfirmedReturn(r.b.id());assertEquals(1,net.wire.size());assertEquals(r.b.id(),net.wire.get(0).to());assertEquals("WIN",CoopMessages.parseBattleTransition(net.wire.get(0).m()).reason());
   net.wire.clear();bridge.replayConfirmedReturn("stranger");assertTrue(net.wire.isEmpty());
   bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),111,100,"transition","battle",CoopMessages.BattleTransitionAction.RETURN_READY,"","","","").withSenderId(r.b.id()));
   assertEquals(1,net.wire.size());assertEquals(CoopMessages.BattleTransitionAction.RETURN_COMMIT,CoopMessages.parseBattleTransition(net.wire.get(0).m()).action());
  }
 }
}
