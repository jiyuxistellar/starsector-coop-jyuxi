package coop.rewards;
import com.fs.starfarer.api.Global;
import org.junit.jupiter.params.ParameterizedTest;
import coop.combat.CoopAllyBattleOutcome;
import coop.net.*;
import coop.session.*;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopRewardLossDelivery.*;
class CoopLossDurabilityTest {
 static class Drop extends LinkedHashMap<String,String>{
   boolean hit;
   public String put(String k,String v){if(!hit){hit=true;return null;}return super.put(k,v);}
 }
 @ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"drop","throwAfter","replace","partial"})
 void retry(String phase){
  var original=Global.getSector();
  try {
  var h=new CoopSharedRewardServiceTest.World();
  var hs=new CoopSessionState();var gs=new CoopSessionState();
  hs.startHost("H");gs.startGuest("A");hs.adoptLocalPlayerId("host-H");gs.adoptLocalPlayerId("owner-A");
  hs.hostAcceptGuest(new CoopPlayerInfo(gs.localPlayerId(),"A"));String sid=hs.hostAcceptHandshake();gs.guestAcceptLobby(hs.provisionalLobbyId(),new CoopPlayerInfo(hs.localPlayerId(),"H"));gs.guestAcceptHandshake(sid,"lease");
  var hn=new CoopSharedRewardServiceTest.Net(CoopConnectionRole.HOST,hs.localPlayerId());
  var sent=new ArrayList<ObjectValue>();
  Global.setSector(h.sector);
  var host=new CoopRewardLossDelivery(hn,hs,new CoopRewardCampaignLedger(hn,hs,(peer,row)->{}),(peer,row)->sent.add(row),id->false,m->{},m->true,()->1000L);
  var d=new Drop(){
   public String put(String k,String v){
    if(!hit){
     if(phase.equals("drop"))return super.put(k,v);
     hit=true;
     if(phase.equals("replace"))h.saved.put(OUT,new LinkedHashMap<String,String>());
     if(phase.equals("throwAfter")){super.put(k,v);throw new IllegalStateException("after");}
     if(phase.equals("partial"))return null;
    }
    return super.put(k,v);
   }
  };
  String owner=gs.localPlayerId(),id="shared:A:"+owner;
  var b=new CoopEncounterRecovery(hs).bind(Coop274RecoverySettlementTest.battle(),"A",Set.of(hs.localPlayerId(),owner,"other"),"");
  var loss=new CoopAllyBattleOutcome(owner,List.of("9a99"),List.of());
  if(phase.equals("partial")){
   var first=new CoopAllyBattleOutcome("other",List.of(),List.of());
   host.queue(b,first);
   d.putAll(journal(h.saved,OUT));
  }
  h.saved.put(OUT,d);
  assertThrows(IllegalStateException.class,()->host.queue(b,loss));
  assertTrue(sent.isEmpty());
  host.queue(b,loss);
  var out=journal(h.saved,OUT);String raw=out.get(id);assertNotNull(raw);
  host.queue(b,loss);assertEquals(raw,out.get(id));
  assertThrows(IllegalArgumentException.class,()->host.queue(b,new CoopAllyBattleOutcome(owner,List.of(),List.of())));
  var ack=new Drop();h.saved.put(ACK,ack);
  var reply=new ObjectValue().put("ledger",id);
  assertThrows(IllegalStateException.class,()->host.handle("LOSS_ACK",reply,owner));
  assertEquals(raw,out.get(id));assertTrue(ack.isEmpty());
  ack.put(id,raw.replace("9a99","wrong"));
  assertThrows(IllegalArgumentException.class,()->host.handle("LOSS_ACK",reply,owner));
  assertEquals(raw,out.get(id));assertTrue(ack.get(id).contains("wrong"));
  ack.clear();
  for(int i=0;i<2;i++)host.handle("LOSS_ACK",reply,owner);
  host.queue(b,loss);
  assertFalse(out.containsKey(id));assertEquals(raw,ack.get(id));
  assertEquals(phase.equals("partial")?1:0,out.size());
  }finally{Global.setSector(original);}
 }
}
