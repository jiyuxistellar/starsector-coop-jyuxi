package coop.net;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.combat.*;
import coop.testing.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

/** External REWARD_POOL envelope follows production Bridge -> Pump -> guarded native loss applier. */
class Coop274LossPumpTest {
 interface Call{Object get(String method,Object[] args);}
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call c){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(p,m,a)->{if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "equals"->p==a[0];case "hashCode"->System.identityHashCode(p);default->type.getSimpleName();};Object value=c.get(m.getName(),a==null?new Object[0]:a);return value!=null?value:ProxyDefaults.defaultValue(m.getReturnType());});}
 static Object field(Object o,String key)throws Exception{var f=o.getClass().getDeclaredField(key);f.setAccessible(true);return f.get(o);}
 static class Disk extends LinkedHashMap<String,Object>{String failKey="",readFailKey="";boolean fail,failIntentCleanup;
  @Override public Object put(String key,Object value){if(fail&&key.equals(failKey))throw new IllegalStateException("receipt store temporarily unavailable");return super.put(key,value);}
  @Override public Object get(Object key){if(key.equals(readFailKey))throw new IllegalStateException("receipt read temporarily unavailable");return super.get(key);}
  @Override public Object remove(Object key){if(failIntentCleanup&&key instanceof String s&&s.startsWith("coop.applyingSharedLoss:"))throw new IllegalStateException("intent cleanup temporarily unavailable");return super.remove(key);}
 }
 static class Fleet implements CoopAllyLossApplier.PlayerFleetOps {boolean present=true;int removed,finished;public List<String> memberIds(){return present?List.of("x"):List.of();}public String describe(String id){return id;}public float hullFraction(String id){return 1;}public float cr(String id){return .7f;}public boolean remove(String id){removed++;present=false;return true;}public boolean setHullFraction(String id,float v){return true;}public boolean setCr(String id,float v){return true;}public void finish(){finished++;}}
 static class Rig implements AutoCloseable {
  final SectorAPI old=Global.getSector();final SettingsAPI settings=Global.getSettings();final Disk disk;final Fleet fleet=new Fleet();final AtomicLong clock=new AtomicLong(1000);boolean blocked;GameState state=GameState.CAMPAIGN;
  final RecordingNetService net=new RecordingNetService(CoopConnectionRole.GUEST);final coop.session.CoopSessionState session=TestSessions.activeGuestSession();final CoopNetPump pump;final CoopBattleBridge bridge;
  Rig()throws Exception{this(new Disk());}
  Rig(Disk disk)throws Exception{this.disk=disk;session.releaseLobby();var ui=api(CampaignUIAPI.class,(m,a)->m.equals("isShowingDialog")?blocked:null);Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->disk;case "getCampaignUI"->ui;default->null;}));Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getCurrentState"->state;case "getColor"->java.awt.Color.WHITE;default->null;}));pump=new CoopNetPump(net,session,clock::get);pump.installAllyFleetOpsForTest(()->fleet);bridge=(CoopBattleBridge)field(pump,"battleBridge");}
  CoopMessages.Message message(String round,boolean destroyed)throws Exception{String ledger="shared:"+round+":"+session.localPlayerId();var outcome=new CoopAllyBattleOutcome(session.localPlayerId(),destroyed?List.of("x"):List.of(),List.of());String payload=CoopMessages.allyBattleResult(session.sessionId(),1,clock.get(),ledger,session.remotePlayerId(),outcome).payloadJson();var row=new org.json.JSONObject().put("ledger",ledger).put("authority",session.remotePlayerId()).put("producer",session.remotePlayerId()).put("owner",session.localPlayerId()).put("battle",round).put("permit","").put("players",new org.json.JSONArray(List.of(session.localPlayerId(),session.remotePlayerId()))).put("payload",payload);String body=new org.json.JSONObject().put("action","LOSS_STATE").put("loss",row).toString();return new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,session.sessionId(),1,clock.get(),new org.json.JSONObject().put("body",body).toString(),session.remotePlayerId());}
  long acks(){return net.sent.stream().filter(m->m.type()==CoopMessages.Type.REWARD_POOL&&m.payloadJson().contains("LOSS_ACK")).count();}
  String receipt(String round){return "coop.appliedSharedLoss:shared:"+round+":"+session.localPlayerId();}
  void flush()throws Exception{var m=CoopNetPump.class.getDeclaredMethod("flushSharedAllyResults");m.setAccessible(true);m.invoke(pump);}
  public void close(){pump.close();Global.setSector(old);Global.setSettings(settings);coop.ui.CoopSessionIntelFeed.uninstall();}
 }
 @Test void combatSafeRewardEnvelopeCannotWriteFleetUntilCampaign()throws Exception{try(var r=new Rig()){
  assertTrue(CoopMessageRoutingPolicy.isCombatInboundType(CoopMessages.Type.REWARD_POOL));r.state=GameState.COMBAT;var packet=r.message("A",true);r.bridge.handle(packet);assertEquals(0,r.fleet.removed);assertEquals(0,r.acks());assertFalse(r.disk.containsKey(r.receipt("A")));
  r.state=GameState.CAMPAIGN;r.flush();assertEquals(1,r.fleet.removed);assertEquals(true,r.disk.get(r.receipt("A")));r.bridge.handle(packet);assertEquals(1,r.acks());assertEquals(1,r.fleet.removed);
 }}
 @Test void shoppingBlocksLossAndAckUntilOriginalPumpGuardClears()throws Exception{try(var r=new Rig()){
  r.blocked=true;var packet=r.message("A",true);r.bridge.handle(packet);assertEquals(0,r.fleet.removed);assertEquals(0,r.acks());r.blocked=false;r.flush();r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertEquals(1,r.acks());
 }}
 @Test void failedReceiptWriteRetriesOnlyReceiptAndNeverDeletesReturnedHull()throws Exception{try(var r=new Rig()){
  r.disk.failKey=r.receipt("A");r.disk.fail=true;var packet=r.message("A",true);r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertEquals(0,r.acks());assertFalse(r.disk.containsKey(r.receipt("A")));
  r.fleet.present=true;r.disk.fail=false;r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertTrue(r.fleet.present);assertEquals(true,r.disk.get(r.receipt("A")));assertEquals(1,r.acks());
 }}
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"missing","unavailable","ambiguous"})
 void sharedLossNeedsActualMemberBeforeIntentAndCanResume(String path)throws Exception{try(var r=new Rig()){
  String round=coop.combat.CoopBattleIdentity.createId(r.session.sessionId(),r.session.remotePlayerId(),1022);
  var packet=r.message(round,true);
  r.fleet.present=false;
  if(path.equals("unavailable"))r.pump.installAllyFleetOpsForTest(()->null);
  if(path.equals("ambiguous"))r.pump.installAllyFleetOpsForTest(()->new Fleet(){public List<String> memberIds(){return List.of("x","x");}});
  r.bridge.handle(packet);assertEquals(0,r.acks());assertFalse(r.disk.containsKey(r.receipt(round)));
  assertFalse(r.disk.containsKey("coop.applyingSharedLoss:shared:"+round+":"+r.session.localPlayerId()));
  r.fleet.present=true;r.pump.installAllyFleetOpsForTest(()->r.fleet);r.bridge.handle(packet);
  assertEquals(1,r.fleet.removed);assertEquals(1,r.acks());
  r.fleet.present=true;r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertEquals(2,r.acks());
 }}
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
 void sharedLossAfterRepairColdRejectsOppositeReceiptButAcknowledgesOriginal(boolean destroyed)throws Exception{
  Disk disk=new Disk();
  String round;
  try(var r=new Rig(disk)){
   round=coop.combat.CoopBattleIdentity.createId(r.session.sessionId(),r.session.remotePlayerId(),9223);
   r.bridge.handle(r.message(round,destroyed));assertEquals(1,r.acks());
  }
  try(var r=new Rig(disk)){
   r.bridge.handle(r.message(round,!destroyed));assertEquals(0,r.acks(),"opposite acknowledged");
   assertTrue(r.fleet.present);assertEquals(0,r.fleet.removed);
   r.bridge.handle(r.message(round,destroyed));assertEquals(1,r.acks());assertEquals(0,r.fleet.removed);
  }
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"ordinary","ambiguous","silent"})
 void sharedNativeRosterRequiresActualRemoval(String mode)throws Exception{try(var r=new Rig()){
  var member=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->m.equals("getId")?"x":null);
  var roster=new ArrayList<>(List.of(member));if(mode.equals("ambiguous"))roster.add(member);
  var data=api(FleetDataAPI.class,(m,a)->switch(m){
   case "getMembersListCopy" -> new ArrayList<>(roster);
   case "removeFleetMember" -> {if(!mode.equals("silent"))roster.remove(a[0]);yield null;}
   default -> null;
  });
  var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?data:null);
  r.pump.installAllyFleetOpsForTest(()->CoopAllyLossApplier.ops(fleet));
  var msg=r.message("original",true);r.bridge.handle(msg);r.bridge.handle(msg);
  assertEquals(mode.equals("ordinary")?2:0,r.acks());
  assertEquals(mode.equals("ordinary")?0:mode.equals("silent")?1:2,roster.size());
 }}
 static CoopMessages.Message damage(Rig r,String battle,float fraction)throws Exception{
  var base=r.message(battle,false);
  var outer=new org.json.JSONObject(base.payloadJson());
  var body=new org.json.JSONObject(outer.getString("body"));var row=body.getJSONObject("loss");
  var loss=new CoopAllyBattleOutcome(r.session.localPlayerId(),List.of(),List.of(new CoopAllyBattleOutcome.Survivor("1022",fraction,.44f)));
  row.put("payload",CoopMessages.allyBattleResult(base.sessionId(),1,1,row.getString("ledger"),r.session.remotePlayerId(),loss).payloadJson());
  return new CoopMessages.Message(base.type(),base.sessionId(),1,1,outer.put("body",body.toString()).toString(),base.senderId());
 }
 @Test void f35OldDamageAfterRepairAndReopenDoesNotReplaceCurrentHull()throws Exception {
  Disk disk=new Disk();
  float[] hp={1f};int[] touches={0};
  var fleet=new Fleet(){
   public List<String> memberIds(){return List.of("1022");}
   public float hullFraction(String id){return hp[0];}
   public boolean setHullFraction(String id,float v){hp[0]=v;touches[0]++;return true;}
  };
  for(int pass=0;pass<3;pass++)try(var r=new Rig(disk)){
   r.pump.installAllyFleetOpsForTest(()->fleet);
   r.bridge.handle(damage(r,"first",.9223f));
   if(pass==0){assertEquals(.9223f,hp[0]);hp[0]=1f;}
   assertEquals(1,r.acks());assertEquals(1f,hp[0]);assertEquals(1,touches[0]);
   r.bridge.handle(damage(r,"first",.2f));assertEquals(1,r.acks());
   r.bridge.handle(damage(r,"first",.9223f));assertEquals(2,r.acks());
   assertEquals(1f,hp[0]);assertEquals(1,touches[0]);
   if(pass==2){r.bridge.handle(damage(r,"second",.7f));assertEquals(.7f,hp[0]);assertEquals(2,touches[0]);}
  }
 }
 @Test void pendingReceiptProtectsAppliedLossAfterMemoryDedupEviction()throws Exception{try(var r=new Rig()){
  r.disk.failKey=r.receipt("A");r.disk.fail=true;var original=r.message("A",true);r.bridge.handle(original);r.fleet.present=true;
  for(int i=0;i<540;i++)r.bridge.handle(r.message("later"+i,false));r.bridge.handle(original);assertEquals(1,r.fleet.removed);assertTrue(r.fleet.present);assertFalse(r.disk.containsKey(r.receipt("A")));
  r.disk.fail=false;r.bridge.handle(original);assertEquals(1,r.fleet.removed);assertEquals(true,r.disk.get(r.receipt("A")));
 }}
 @Test void intentPersistenceFailureMakesNoFleetWritesAndCanRetryBeforeAnyMutation()throws Exception{try(var r=new Rig()){
  r.disk.failKey="coop.applyingSharedLoss:shared:A:"+r.session.localPlayerId();r.disk.fail=true;var packet=r.message("A",true);r.bridge.handle(packet);assertEquals(0,r.fleet.removed);assertEquals(0,r.acks());assertFalse(r.disk.containsKey(r.receipt("A")));
  r.disk.fail=false;r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertEquals(1,r.acks());assertFalse(r.disk.containsKey(r.disk.failKey));
 }}
 @Test void freshPumpAfterFinalReceiptFailureCannotReplayUncertainLoss()throws Exception{try(var r=new Rig()){
  r.disk.failKey=r.receipt("A");r.disk.fail=true;var packet=r.message("A",true);r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertTrue(r.disk.containsKey("coop.applyingSharedLoss:shared:A:"+r.session.localPlayerId()));r.pump.close();r.disk.fail=false;
  try(var next=new Rig(r.disk)){next.bridge.handle(packet);assertEquals(0,next.fleet.removed);assertTrue(next.fleet.present);assertEquals(0,next.acks());assertFalse(next.disk.containsKey(next.receipt("A")));}
 }}
 @Test void savedApplyingIntentWithoutFinalReceiptStaysUncertainAfterReload()throws Exception{try(var r=new Rig()){
  r.disk.failKey=r.receipt("A");r.disk.fail=true;var packet=r.message("A",true);r.bridge.handle(packet);var reloaded=new Disk();reloaded.putAll(r.disk);r.pump.close();
  try(var next=new Rig(reloaded)){next.bridge.handle(packet);next.flush();next.bridge.handle(packet);assertEquals(0,next.fleet.removed);assertEquals(0,next.acks());assertTrue(next.disk.containsKey("coop.applyingSharedLoss:shared:A:"+next.session.localPlayerId()));}
 }}
 @Test void partialColdRestoreWithOriginalLossProofCannotDestroyTheReplacementAgain()throws Exception{
  var partial=new Disk();String round;String proof;String applied;CoopMessages.Message packet;
  try(var r=new Rig()){
   round=coop.combat.CoopBattleIdentity.createId(r.session.sessionId(),r.session.remotePlayerId(),903);
   packet=r.message(round,true);
   r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertEquals(1,r.acks());
   applied=r.receipt(round);
   proof="coop.confirmedHullLoss:shared:"+round+":"+r.session.localPlayerId();
   assertNotNull(r.disk.get(proof));assertEquals(true,r.disk.get(applied));
   partial.putAll(r.disk);
  }
  // Deliberately restore an incomplete receipt set. The proof only exists after
  // a fleet write. It can block re-application but cannot itself authorize ACK.
  var complete=new Disk();complete.putAll(partial);partial.remove(applied);
  try(var r=new Rig(partial)){
   r.bridge.handle(packet);r.flush();r.bridge.handle(packet);
   assertEquals(0,r.fleet.removed,"same-id rescue must survive an incomplete read");
   assertTrue(r.fleet.present);assertEquals(0,r.acks());
   assertEquals(complete.get(proof),r.disk.get(proof));assertFalse(r.disk.containsKey(applied));
   assertFalse(r.disk.containsKey("coop.applyingSharedLoss:shared:"+round+":"+r.session.localPlayerId()));
  }
  try(var r=new Rig(complete)){
   r.bridge.handle(packet);assertEquals(0,r.fleet.removed);assertTrue(r.fleet.present);assertEquals(1,r.acks());
  }
 }
 @Test void successfulApplicationStoresFinalReceiptAndRemovesApplyingIntent()throws Exception{try(var r=new Rig()){
  r.bridge.handle(r.message("A",true));assertEquals(1,r.fleet.removed);assertEquals(true,r.disk.get(r.receipt("A")));assertFalse(r.disk.containsKey("coop.applyingSharedLoss:shared:A:"+r.session.localPlayerId()));assertEquals(1,r.acks());
 }}

 @Test void completedIntentCleanupFailuresDoNotConsumeUncertainCapacity()throws Exception{try(var r=new Rig()){
  r.disk.failIntentCleanup=true;for(int i=0;i<256;i++)r.bridge.handle(r.message("completed"+i,false));
  assertEquals(256,r.disk.keySet().stream().filter(k->k.startsWith("coop.applyingSharedLoss:")).count());for(int i=0;i<256;i++)assertEquals(true,r.disk.get(r.receipt("completed"+i)));
  r.disk.failIntentCleanup=false;r.bridge.handle(r.message("new",true));assertEquals(1,r.fleet.removed);assertEquals(true,r.disk.get(r.receipt("new")));assertEquals(257,r.acks());
  assertEquals(256,r.disk.keySet().stream().filter(k->k.startsWith("coop.applyingSharedLoss:")).count(),"completed leftovers are harmless and not guessed away");
 }}
 @Test void genuinelyUncertainIntentLimitStillRejectsWithoutDeletingEvidence()throws Exception{try(var r=new Rig()){
  for(int i=0;i<256;i++)r.disk.put("coop.applyingSharedLoss:shared:uncertain"+i+":"+r.session.localPlayerId(),"unconfirmed application");
  r.bridge.handle(r.message("new",true));assertEquals(0,r.fleet.removed);assertEquals(0,r.acks());assertFalse(r.disk.containsKey(r.receipt("new")));assertEquals(256,r.disk.keySet().stream().filter(k->k.startsWith("coop.applyingSharedLoss:")).count());
 }}
 @Test void unreadableFinalReceiptDuringCapacityCheckFailsClosedAndCanRetry()throws Exception{try(var r=new Rig()){
  String oldIntent="coop.applyingSharedLoss:shared:old:"+r.session.localPlayerId();r.disk.put(oldIntent,"completed application");r.disk.put(r.receipt("old"),true);r.disk.readFailKey=r.receipt("old");var packet=r.message("new",true);
  r.bridge.handle(packet);assertEquals(0,r.fleet.removed);assertEquals(0,r.acks());assertFalse(r.disk.containsKey(r.receipt("new")));assertTrue(r.disk.containsKey(oldIntent));assertFalse(r.disk.containsKey("coop.applyingSharedLoss:shared:new:"+r.session.localPlayerId()));
  r.disk.readFailKey="";r.bridge.handle(packet);assertEquals(1,r.fleet.removed);assertEquals(true,r.disk.get(r.receipt("new")));assertEquals(1,r.acks());assertTrue(r.disk.containsKey(oldIntent));
 }}

}
