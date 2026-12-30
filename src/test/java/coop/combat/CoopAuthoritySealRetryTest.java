package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import coop.net.CoopMessages;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopRemoteControlAuthority56Test.*;
import static coop.combat.CoopRemoteControlAuthority.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopAuthoritySealRetryTest {
 static class Scene implements AutoCloseable {
  Arena f; End h,a; CoopBattleBridge bridge; BattleAPI battle; CoopSharedRewardService rewards;
  CoopRemoteControlRound controls; CoopHostedParticipation seats;
  CombatEngineAPI engine;
  Scene(int n)throws Exception {
   f=new Arena(n,15);h=f.room.h;a=n==3?f.room.b:f.room.a;
   h.net=new CoopRemotePursuit55Test.Link(h);
   h.session.recordSeedLock(123,"seed","fp");h.session.releaseLobby();
   for(var e:f.room.ends)if(e!=h){
    e.session.releaseLobby();
    assertTrue(h.session.confirmRemoteBattleCapability(e.id(),f.round.sessionId(),f.lease(e)));
    assertTrue(e.session.confirmRemoteBattleCapability(h.id(),f.round.sessionId(),f.lease(e)));
   }
   battle=api(BattleAPI.class,(m,x)->null);
   var player=api(CampaignFleetAPI.class,(m,x)->m.equals("getBattle")?battle:null);
   Global.setSector(api(SectorAPI.class,(m,x)->m.equals("getPlayerFleet")?player:m.equals("getPersistentData")?f.room.saved:null));
   bridge=CoopD11BQPursuitTest.fresh(h,f.room);
   controls=(CoopRemoteControlRound)call(new CoopRemoteControlAuthority56Test(),"active",new Class[]{Arena.class,End.class,CoopBattleBridge.class},f,h,bridge);
   engine=f.engine;
   controls.sector=Global.getSector();controls.engine=engine;
   set(bridge,"localBattleId","scene");set(bridge,"localBattleSharesTransition",true);set(bridge,"localBattleActive",true);
   set(bridge,"deploymentRuntime",f.ledger);set(bridge,"remoteControlAuthority",f.authority);
   bridge.setCombatEntityMapper(f::identity);bridge.setRemoteCombatMemberResolver(f.roster::get);
   rewards=new CoopSharedRewardService(h.net,h.session);
   rewards.bindRecoveryEncounter(battle,"scene",f.round.committedRound().rewardPlayers(),"");
   set(bridge,"rewards",rewards);set(bridge,"recoveryBattle",battle);set(bridge,"recoveryRound","scene");
   call(bridge,"rememberCommittedScene",new Class[]{CombatEngineAPI.class,String.class},engine,h.id());
   seats=(CoopHostedParticipation)get(bridge,"participation");
   assertTrue(seats.stillHere(f.round,a.id(),f.lease(a)));
  }
  void scan()throws Exception{call(bridge,"observeAuthorityParticipants",new Class[]{CombatEngineAPI.class,long.class,String.class},engine,f.room.now.get(),"scene");}
  CoopBattleReturnJournal.Entry entry()throws Exception{
   return (CoopBattleReturnJournal.Entry)((Map<?,?>)get(get(bridge,"returnJournal"),"entries")).get("scene");
  }
  long count(CoopMessages.Type type){return h.net.wire.stream().filter(w->w.m().type()==type).count();}
  public void close(){f.close();}
 }
 static class Fault extends LinkedHashMap<String,String>{
  int drops,after,attempts;
  Fault(int drops,int after){this.drops=drops;this.after=after;}
  public String put(String k,String v){
   attempts++;
   if(attempts>after && drops>0){drops--;return null;}
   return super.put(k,v);
  }
 }
 static void acknowledge(Scene s,Map<String,String> out,String id)throws Exception{
    var f=s.f;
    var row=new JSONObject(out.get(id));
    var body=new JSONObject().put("action","LOSS_ACK").put("ledger",id);
    var msg=new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,f.round.sessionId(),1,1000,
            new JSONObject().put("body",body.toString()).toString()).withSenderId(row.getString("owner"));
    s.rewards.handle(msg);s.rewards.handle(msg);
 }
 @ParameterizedTest @CsvSource({"2,0,0","2,1,0","2,3,0","3,1,1","3,3,1","3,2,0"})
 void campaignTickCompletesOriginalReturn(int n,int drops,int after)throws Exception{
  String flag="coop.remoteBattleControl",old=System.getProperty(flag);System.setProperty(flag,"true");
  try(var s=new Scene(n)){
   var f=s.f;
   assertEquals(DEPLOYED,f.deploy(s.a,1));
   if(n==3)assertEquals(DEPLOYED,f.deploy(f.room.a,1));
   s.scan();
   var out=new Fault(drops,after);
   f.room.saved.put("coop.ownerLossOutbox.v1",out);
   call(s.bridge,"endLocalBattle",new Class[]{String.class},"WIN");
   var first=Map.copyOf(out);
   boolean earlyAck=after==1 && drops==3;
   if(earlyAck){
    acknowledge(s,out,first.keySet().iterator().next());
    assertTrue(out.isEmpty());
    first=Map.of();
   }
   for(int attempt=0;attempt<drops;attempt++){
    assertEquals(first,out);
    assertFalse(s.entry().journalSealed());assertFalse(s.entry().closed());
    assertNull(get(s.bridge,"lastHostRoster"));assertSame(s.battle,get(s.bridge,"recoveryBattle"));
    assertEquals(true,get(s.bridge,"localBattleActive"));
    assertEquals(0,s.count(CoopMessages.Type.BATTLE_END));assertEquals(0,s.count(CoopMessages.Type.ALLY_BATTLE_RESULT));
    assertFalse(f.authority.owns(f.round,s.engine));
    assertEquals("REMOTE_RETURN",call(s.bridge,"computeSaveHold",new Class[]{String.class,String.class},"",""));
    if(attempt==0){
     if(drops==3){
      for(var id:f.round.participantPlayerIds())
       assertTrue(f.round.apply(CoopBattleTransition.Action.RETURN_READY,id,"",100));
      assertEquals(CoopBattleTransition.Phase.RETURN_READY,f.round.phase());
     }
     s.h.net.connected.remove(s.a.id());
     s.bridge.tickCampaign(api(SectorAPI.class,(m,x)->null),true,100);
     assertEquals(after+1,out.attempts);
    }
    if(attempt==drops-1)s.h.net.connected.add(s.a.id());
    s.bridge.tickCampaign(Global.getSector(),s.h.net.connected.contains(s.a.id()),f.room.now.addAndGet(1000));
   }
   assertEquals(n-1-(earlyAck?1:0),out.size());assertEquals(n-1+drops,out.attempts);
   assertTrue(out.entrySet().containsAll(first.entrySet()));
   if(drops==3){
    assertTrue(s.entry().closed());
    assertEquals(CoopBattleTransition.Phase.CLOSED,f.round.phase());
   }
   assertTrue(s.entry().journalSealed());assertEquals(n-1,s.entry().results().size());
   assertNotNull(get(s.bridge,"lastHostRoster"));assertNull(get(s.bridge,"recoveryBattle"));
   assertEquals(false,get(s.bridge,"localBattleActive"));assertNull(get(s.bridge,"pendingAuthorityReturn"));
   assertEquals(n-1,s.count(CoopMessages.Type.ALLY_BATTLE_RESULT));assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
   assertEquals(600f-15*(n-1),f.ledger.pool.remaining());
   for(String id:List.copyOf(out.keySet())){
    acknowledge(s,out,id);
   }
   assertTrue(out.isEmpty());
   call(s.bridge,"endLocalBattle",new Class[]{String.class},"LOSS");
   assertEquals("WIN",s.entry().outcome());assertEquals(1,s.count(CoopMessages.Type.BATTLE_END));
   assertEquals(n-1+drops,out.attempts);
  }finally{if(old==null)System.clearProperty(flag);else System.setProperty(flag,old);}
 }
}
