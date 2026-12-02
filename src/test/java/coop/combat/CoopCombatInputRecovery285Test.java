package coop.combat;

import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite 3/4-person authenticated baseline and reliable-action regressions. */
class CoopCombatInputRecovery285Test {
 static class GateRig implements AutoCloseable {
  final CoopCombatEntityStream.Sender source=new CoopCombatEntityStream.Sender("s","b","A");
  final CoopCombatAuthorityFrame empty=new CoopCombatAuthorityFrame("s","b","A",1,100,List.of(),List.of(),List.of());
  final List<CoopCombatSyncJson> controls=new ArrayList<>();final Map<String,String> leases=new LinkedHashMap<>();
  final CoopCombatSyncServer server;int submitted;long seq,now=1000;
  GateRig(int replicas){server=new CoopCombatSyncServer("s","b","A",source,new CoopCombatSyncServer.Port(){
   public void control(String target,CoopCombatSyncJson data){controls.add(data);}
   public boolean datagram(String target,String packet){return true;}
   public CoopNetService.PeerPressure pressure(String target){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}
   public List<CoopCombatEncodeWorker.Input> recovery(long at){return List.of(new CoopCombatEncodeWorker.Input(empty,Map.of(),at));}
   public boolean input(CoopCombatInputCommand command,long at){submitted++;return true;}
  });for(int i=0;i<replicas;i++)leases.put("p"+i,"lease"+i);server.recipients(leases,now);}
  void msg(String player,String lease,String action,CoopCombatSyncJson data){data.put("action",action).put("battleId","b").put("epoch",server.epoch).put("lease",lease).put("target","A");server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++seq,now,data.toString(),player),now);}
  void input(String player,String lease){var command=new CoopCombatInputCommand("s","b",player,lease,++seq,now,new CoopBattleEntityId(player,"ship").wireKey(),0,0,0,0,-1,true,false,"");msg(player,lease,"INPUT",new CoopCombatSyncJson().put("command",command.encodeBody()));}
  void ack(String player,String lease,String token,long base){msg(player,lease,"ACK",new CoopCombatSyncJson().put("token",token).put("base",base));}
  void captureEmpty(){server.capture(empty,now);source.encode(empty,Map.of(),now);}
  public void close(){server.close();}
 }
 @TestFactory List<DynamicTest> rejoinEmptyJournalStillRequiresFullCommittedBaseline(){var tests=new ArrayList<DynamicTest>();for(int replicas:new int[]{2,3})tests.add(DynamicTest.dynamicTest("replicas="+replicas,()->{try(var r=new GateRig(replicas)){
  assertTrue(r.server.readyForInput("p0","lease0"),"original enrollment before capture stays usable");r.captureEmpty();r.leases.put("p0","renewed");r.server.recipients(r.leases,++r.now);
  assertFalse(r.server.readyForInput("p0","renewed"),"event sequence zero does not bypass rejoin baseline");assertFalse(r.server.readyForInput("p0","lease0"));r.input("p0","renewed");assertEquals(0,r.submitted);
  assertTrue(r.server.readyForInput("p1","lease1"),"healthy recipient unchanged");r.input("p1","lease1");assertEquals(1,r.submitted);
  for(int i=0;i<replicas&&r.server.state("p0").baselineVersion==0;i++)r.server.tick(++r.now);var state=r.server.state("p0");assertEquals(1,state.baselineVersion);String token=state.recoveryToken;
  r.ack("p0","renewed",token,state.baselineVersion);assertFalse(r.server.readyForInput("p0","renewed"),"right token before COMMIT cannot unlock");
  r.server.tick(++r.now);r.ack("p0","lease0",token,state.baselineVersion);assertFalse(r.server.readyForInput("p0","renewed"));r.ack("p0","renewed",token,state.baselineVersion+1);assertFalse(r.server.readyForInput("p0","renewed"));r.ack("p0","renewed","old-token",state.baselineVersion);assertFalse(r.server.readyForInput("p0","renewed"));
  r.ack("p0","renewed",token,state.baselineVersion);assertTrue(r.server.readyForInput("p0","renewed"));r.input("p0","renewed");assertEquals(2,r.submitted);assertTrue(r.server.readyForInput("p1","lease1"));
 }}));return tests;}
 @Test void reliableExecutedActionWithLostAckIsNotExecutedAgainAfterSameLeaseSuspension(){String id=new CoopBattleEntityId("p","ship").wireKey();var model=new CoopCombatAuthorityModel("s","b","A",Map.of(id,"p"));model.requirePeerSessionAuthorization();model.requireNamespacedPlayerEntities();model.reliableActions();model.syncPeerSessionBindings(Map.of("p","lease"));
  var action=new CoopCombatInputCommand("s","b","p","lease",5,100,id,0,0,0,0,-1,true,true,"");assertTrue(model.submitReliableAction(action,"p",1000).accepted());assertEquals(List.of(action),model.drainFreshActions(id,1000,250));
  model.syncPeerSessionBindings(Map.of());model.syncPeerSessionBindings(Map.of("p","lease"));assertTrue(model.submitReliableAction(action,"p",1050).accepted(),"duplicate accepted means INPUT_ACK can clear retry");assertTrue(model.drainFreshActions(id,1050,250).isEmpty(),"same lease executed ledger survives suspension");
  model.syncPeerSessionBindings(Map.of("p","new-lease"));assertFalse(model.submitReliableAction(action,"p",1060).accepted());var fresh=new CoopCombatInputCommand("s","b","p","new-lease",1,1,id,0,0,0,0,-1,true,true,"");assertTrue(model.submitReliableAction(fresh,"p",1060).accepted());assertEquals(List.of(fresh),model.drainFreshActions(id,1060,250));
 }
}
