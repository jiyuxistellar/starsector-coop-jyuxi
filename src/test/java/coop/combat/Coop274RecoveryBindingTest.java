package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import coop.rewards.CoopSharedRewardService;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11AIReturnJournalRegressionTest.*;
class Coop274RecoveryBindingTest {
 static class Rig implements AutoCloseable {
  final SectorAPI old=Global.getSector();final CoopD11AIReturnJournalRegressionTest.Rig r=new CoopD11AIReturnJournalRegressionTest.Rig();
  final BattleAPI battle=api(BattleAPI.class,(m,a)->null);final Map<String,Object> saved=new LinkedHashMap<>();
  final CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")?battle:null);
  final FleetEncounterContextPlugin context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);final InteractionDialogAPI dialog;
  Rig()throws Exception{Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->fleet;case "getPersistentData"->saved;default->null;}));var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?plugin:null);
   var bind=CoopBattleBridge.class.getDeclaredMethod("bindAuthorityRecoveryRound");bind.setAccessible(true);bind.invoke(r.bridge);((Map<BattleAPI,Set<String>>)get(r.bridge,"rewardParticipants")).put(battle,Set.of(r.s.localPlayerId(),"guest"));}
  public void close(){r.bridge.close();Global.setSector(old);}
 }
 @Test void actualBridgeBindingSurvivesTransientChannelLoss()throws Exception{try(var x=new Rig()){var before=x.r.bridge.rewardPlayers(x.dialog);assertEquals(2,before.size());assertTrue(x.r.s.onChannelDisconnected());assertEquals(before,x.r.bridge.rewardPlayers(x.dialog));assertNotNull(x.r.bridge.sharedRewards(x.dialog));}}
 @Test void activeNewSessionReadoptingSameOwnerCannotFallBackToLegacyBattleMap()throws Exception{try(var x=new Rig()){
  String owner=x.r.s.localPlayerId();x.r.s.reset();x.r.s.startHost("H");x.r.s.adoptLocalPlayerId(owner);x.r.s.hostAcceptGuest(new coop.session.CoopPlayerInfo("guest","G"));x.r.s.hostAcceptHandshake();x.r.s.recordSeedLock(1,"s","fp");x.r.s.releaseLobby();assertTrue(x.r.bridge.rewardPlayers(x.dialog).isEmpty());assertNull(x.r.bridge.sharedRewards(x.dialog));
 }}
 @Test void releasedNativeBattleCannotFallBackAfterNextEncounter()throws Exception{try(var x=new Rig()){
  var rewards=(CoopSharedRewardService)get(x.r.bridge,"rewards");rewards.releaseRecoveryEncounter(x.battle);rewards.bindRecoveryEncounter(api(BattleAPI.class,(m,a)->null),"next",Set.of(x.r.s.localPlayerId(),"guest"),"");assertTrue(x.r.bridge.rewardPlayers(x.dialog).isEmpty());assertNull(x.r.bridge.sharedRewards(x.dialog));
 }}
 @Test void observerFailureRetriesAndStableFramesDoNotRepeatColdCapture(){var journal=new CoopCombatParticipantJournal();var ship=api(ShipAPI.class,(m,a)->null);var calls=new AtomicInteger();java.util.function.BiConsumer<String,ShipAPI> observer=(id,s)->{if(calls.incrementAndGet()==1)throw new IllegalStateException("cold capture transient");};var ships=List.of(ship);java.util.function.Function<ShipAPI,String> mapper=s->new CoopBattleEntityId("g","9a99").wireKey();assertThrows(IllegalStateException.class,()->journal.observe(ships,mapper,observer));journal.observe(ships,mapper,observer);for(int i=0;i<50;i++)journal.observe(ships,mapper,observer);assertEquals(2,calls.get());}
 @Test void bridgeWithoutPumpReceiptCapabilityCannotAcknowledgeLoss()throws Exception{
  var old=Global.getSector();var saved=new LinkedHashMap<String,Object>();Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?saved:null));
  var session=coop.testing.TestSessions.activeGuestSession();session.releaseLobby();var net=new coop.testing.RecordingNetService(coop.net.CoopConnectionRole.GUEST);var bridge=new CoopBattleBridge(net,session,()->10L,new coop.time.CoopSharedPauseCoordinator());
  try{String ledger="shared:A:"+session.localPlayerId();var payload=coop.net.CoopMessages.allyBattleResult(session.sessionId(),1,1,ledger,session.remotePlayerId(),new CoopAllyBattleOutcome(session.localPlayerId(),List.of("x"),List.of())).payloadJson();
   var row=new org.json.JSONObject().put("ledger",ledger).put("authority",session.remotePlayerId()).put("producer",session.remotePlayerId()).put("owner",session.localPlayerId()).put("battle","A").put("permit","").put("players",new org.json.JSONArray(List.of(session.localPlayerId(),session.remotePlayerId()))).put("payload",payload);
   String body=new org.json.JSONObject().put("action","LOSS_STATE").put("loss",row).toString();bridge.handle(new coop.net.CoopMessages.Message(coop.net.CoopMessages.Type.REWARD_POOL,session.sessionId(),1,1,new org.json.JSONObject().put("body",body).toString(),session.remotePlayerId()));
   assertFalse(net.sent.stream().anyMatch(m->m.payloadJson().contains("LOSS_ACK")));assertEquals(1,((Map<?,?>)saved.get("coop.ownerLossInbox.v1")).size());
  }finally{bridge.close();Global.setSector(old);}
 }

}
