package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantSeededFleetManager.RemnantFleetInteractionConfigGen;
import com.fs.starfarer.api.impl.campaign.procgen.themes.RemnantThemeGenerator.RemnantStationInteractionConfigGen;
import coop.net.*;
import coop.career.CoopEncounterRounds;
import coop.session.CoopSessionState;
import coop.fleet.CoopShipLoadout;
import coop.fleet.CoopMirrorTags;
import coop.util.CoopLog;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.rewards.CoopRewardJson.ArrayValue;
import java.util.*;
import java.util.function.Consumer;
import java.nio.charset.StandardCharsets;

import static coop.rewards.CoopRewardPoolSettlement.hasRecoveryChoice;
import static coop.rewards.CoopRewardPoolSettlement.itemIds;
import static coop.rewards.CoopRewardPoolSettlement.recoveryChoice;
import static coop.rewards.CoopRewardPoolSettlement.selectable;
import static coop.rewards.CoopRewardPoolSettlement.strings;

/** Campaign-thread shared escrow and delivery journal. Payloads are descriptors, never Java object deserialization. */
public final class CoopSharedRewardService {
 static final String ROOT="coop.sharedRewardPools.v1";private static final String RECEIPTS="coop.sharedRewardReceipts.v1", PENDING="coop.sharedRewardPendingClaims.v1";
 private final CoopMessageTransport service;private final CoopSessionState session;
 private final CoopSharedBountyRewards bounties;
 private final CoopSharedBattleExperience experience;
 private final CoopSharedMissionRewards missions;
 private final CoopSoloMilitaryBounty soloMilitary;
 private final CoopFixedNpcSalvage fixedFleetSalvage;
 private final CoopEncounterRecovery encounterRecovery;
 private final CoopRewardLossDelivery lossDelivery;
 private CoopEncounterRecovery.Binding nativeCapture;
 private java.lang.ref.WeakReference<CargoAPI> observedStockCargo;
 private record SoloStockRound(String permit, String round){}
 private final Map<BattleAPI,SoloStockRound> soloStockRounds = new WeakHashMap<>();
 private Consumer<CoopMessages.Message> lossHandler=message->{};
 private java.util.function.Predicate<CoopMessages.Message> lossRelay=message->false;
 public void setLossRelay(java.util.function.Predicate<CoopMessages.Message> relay){lossRelay=Objects.requireNonNull(relay);}
 public void setLossHandler(Consumer<CoopMessages.Message> handler){lossHandler=Objects.requireNonNull(handler);}
 public void bindRecoveryEncounter(BattleAPI battle,String round,Set<String> players,String permit){encounterRecovery.bind(battle,round,players,permit);}
 public void bindRecoveryEncounter(BattleAPI battle,String round,Set<String> players,String permit,boolean inherited){encounterRecovery.bind(battle,round,players,permit,inherited);}
 public boolean hasRecoveryBinding(BattleAPI battle){return encounterRecovery.known(battle);}
 public Set<String> boundRecoveryPlayers(BattleAPI battle){var b=encounterRecovery.get(battle);var list=b==null?Set.<String>of():b.current.eligible();coop.presence.Flight.roster("PUBLIC_QUERY",b==null?"":b.current.id,list);return list;}
 public Set<String> recoveryPlayers(BattleAPI battle,Set<String> current){var b=encounterRecovery.get(battle);if(b==null)return current;var all=new LinkedHashSet<>(current);for(var round:b.rounds.values())if(round.outcomes!=null)all.addAll(round.eligible());return Set.copyOf(all);}
 // Only the first ordinary hosted round. A null key asks for a completely empty table.
 // Check the entire original ceiling and unused set on both sides of the normal observation.
 public boolean firstHostedRowMatches(BattleAPI battle,String round,Set<String> players,
                                      String key,com.fs.starfarer.api.combat.ShipAPI ship,FleetMemberAPI member){
  var b=encounterRecovery.get(battle);
  if(b==null || !b.host || !b.sessionId.equals(session.sessionId()) || b.rounds.size()!=1
          || !b.players.equals(players) || players.size()!=2 || !players.contains(b.local))return false;
  var r=b.current;
  if(!r.id.equals(round) || !r.permit.isEmpty() || !r.players.equals(players) || !r.unused.isEmpty()
          || r.outcomes!=null || r.nativeReturned || r.returnedHulls!=null)return false;
  if(key==null)return ship==null && member==null && r.participants.isEmpty();
  var p=r.participants.get(key);
  if(coop.presence.Flight.registration())try{
   var original=coop.combat.CoopBattleEntityId.fromWireKey(key);
   coop.presence.Flight.log("BATTLE","OPEN_ROW_READ","READBACK",p==null?"FAIL":"OK","EXACT_KEY",key,round,original.playerId(),original.localEntityId(),
      "basis","REQUIRED_MEMBER","authorized",true,"deployed",true,"unique",true,"collectionClosed",true,"excluded",false,
      "rosterCount",p==null?0:1,"roster",r.participants.size(),"sameShip",p==null?null:p.ship==ship,"sameMember",p==null?null:p.member==member,
      "expected",1,"actual",p==null?0:1,"unit","COUNT","rule","UNIQUE_OPEN_MEMBER","exceptionAllowed",false,"evaluated",true);
  }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("ROW_UNAVAILABLE","NO_ASSERTION",ex);}
  return r.participants.size()==1 && p!=null && !p.ambiguous && !p.loss && p.round==r
          && p.ship==ship && p.member==member
          && new coop.combat.CoopBattleEntityId(p.owner,p.memberId).wireKey().equals(key);
 }
 public boolean recoveryWitness(BattleAPI battle,String round,String key,com.fs.starfarer.api.combat.ShipAPI ship){
  var b=encounterRecovery.get(battle);
  if(b==null || !b.current.id.equals(round))return false;
  var p=b.current.participants.get(key);
  return p!=null && !p.ambiguous && p.member==ship.getFleetMember() && !b.current.unused.contains(p.owner);
 }
 public boolean markUnusedSeat(BattleAPI battle,String id,String player) {
  var b=encounterRecovery.get(battle);
  if(b==null||!b.host||!b.current.id.equals(id)||b.local.equals(player)||!b.current.players.contains(player)
          ||b.current.outcomes!=null||b.current.participants.values().stream().anyMatch(p->p.owner.equals(player)))return false;
  b.current.unused.add(player);
        coop.presence.Flight.log("BATTLE","UNUSED_SEAT","WRITE","INFO","NO_BODY","",id,player,"");
  return true;
 }
 public String boundRecoveryPermit(BattleAPI battle){var b=encounterRecovery.get(battle);return b==null?null:b.current.permit;}
 public void noteEnemyLoss(BattleAPI battle,String round,String member){
  var binding=encounterRecovery.get(battle);
  if(binding!=null && binding.current.id.equals(round)) binding.casualty(member,0);
 }
 public void noteFriendlyLoss(BattleAPI battle,String round,String member) {
  var binding=encounterRecovery.get(battle);
  if(binding!=null && binding.current.id.equals(round))binding.rememberFriendly(member);
 }
 public void auditNativeReadiness(com.fs.starfarer.api.combat.EngagementResultAPI result, boolean after) {
  submitNativeReadiness(result,after,false);
  if(!Boolean.getBoolean("coop.cutAudit"))return;
  CoopBattleAssetAudit.nativePass(session,encounterRecovery,result,after);
  try {
   for(String row:encounterRecovery.readiness(result))
    CoopLog.info(getClass(),"Coop native CR stage="+(after?"after":"before")+" "+row);
  }catch(RuntimeException|LinkageError unavailable){coop.presence.Flight.caught("CATCH_SHARED_REWARD_SERVICE","EXISTING_HANDLER",unavailable);
   CoopLog.warn(getClass(),"Coop native readiness evidence unavailable",unavailable);
  }
 }
 public void abortNativeReadiness(com.fs.starfarer.api.combat.EngagementResultAPI result){
  submitNativeReadiness(result,true,true);
 }
 private final Map<CoopNativeCrProof,CoopEncounterRecovery.Binding> missingOrigin=new IdentityHashMap<>();
 private long nextOriginRead;
 private void retryNativeOrigin(){
  if(missingOrigin.isEmpty() || !CoopCrGuard.active())return;
  long now=repairClock.getAsLong();
  if(now<nextOriginRead)return;
  nextOriginRead=now+1000;
  for(var entry:List.copyOf(missingOrigin.entrySet())){
   var b=entry.getValue();
   var proof=entry.getKey();
   if(b.sector!=Global.getSector() || !b.valid(session) || !b.sessionId.equals(session.sessionId()))continue;
   if(b.current.crProof!=proof){missingOrigin.remove(proof);continue;}
   if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","ORIGIN_RETRY","CHANGE","INFO","PERIODIC","",b.current.id,b.local,"","binding",coop.presence.Flight.ref(b));
   try{proof.retry(b);}
   catch(RuntimeException|LinkageError failure){coop.presence.Flight.caught("CATCH_SHARED_REWARD_SERVICE","EXISTING_HANDLER",failure);CoopLog.warn(getClass(),"Coop CR origin retry pending "+failure.getClass().getSimpleName());}
   if(!proof.pending()){
    missingOrigin.remove(proof);
    coop.presence.Flight.log("CR","ORIGIN_RETRY","RETURN","INFO","NOT_PENDING","",b.current.id,b.local,"");
   }
  }
 }
 private void submitNativeReadiness(com.fs.starfarer.api.combat.EngagementResultAPI result,boolean after,boolean aborted){
  if(!CoopCrGuard.active() || result==null)return;
  var observed=result.getBattle();
  var b=encounterRecovery.get(observed);
  String stage=aborted?"aborted":after?"after":"before";
  CoopReturnAudit.phase(result,stage,observed,b);
  CoopReturnAudit.window(encounterRecovery,result,stage,observed,b);
  if(b==null || b.current.crProof==null || nativeCapture!=null && nativeCapture!=b){
   if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","CALLBACK_BIND",aborted?"ABORT":after?"AFTER":"BEFORE","HOLD",
       b==null?"NO_BINDING":b.current.crProof==null?"NOT_SEALED":"OTHER_CAPTURE","",b==null?"":b.current.id,b==null?"":b.local,"",
       "battle",coop.presence.Flight.ref(observed),"binding",coop.presence.Flight.ref(b),"entity",coop.presence.Flight.ref(result));
   CoopLog.info(getClass(),"Coop CR callback="+stage+" skipped="+(b==null?"NO_BINDING":b.current.crProof==null?"NOT_SEALED":"OTHER_CAPTURE"));
   return;
  }
  CoopLog.info(getClass(),"Coop CR callback="+stage+" round="+CoopCrGuard.hash(b.current.id).substring(0,12));
  if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","CALLBACK_BIND",aborted?"ABORT":after?"AFTER":"BEFORE","OK","CURRENT_BINDING","",b.current.id,b.local,"",
       "battle",coop.presence.Flight.ref(observed),"binding",coop.presence.Flight.ref(b),"entity",coop.presence.Flight.ref(result));
  for(var r:b.current.crProof.measure(b,result,after,aborted))
   CoopCrLedger.nativeResult(b,r.owner(),r.member(),r.source(),r.tactical(),
           r.beforeBase(),r.beforeEffective(),r.afterBase(),r.afterEffective(),r.verdict());
  if(b.current.crProof.pending())missingOrigin.put(b.current.crProof,b);
 }
 public void auditNativeOption(BattleAPI battle,Object option,boolean after) {
  CoopBattleAssetAudit.option(session,encounterRecovery,battle,option,after);
 }
 public void observeReturnedHulls(BattleAPI battle,EngagementResultForFleetAPI side) {
  var binding=encounterRecovery.get(battle);
  if(binding==null || side==null || binding.current.returnSource!=null)return;
  for(var prior:binding.rounds.values())
   if(prior.returnSource!=null && prior.returnSource.get()==side)return;
  binding.current.observeReturn(side.getDeployed(),side.getRetreated());
  binding.current.returnSource=new java.lang.ref.WeakReference<>(side);
 }
 public void nativeFriendlyLosses(BattleAPI battle,Collection<FleetMemberAPI> losses) {
  var binding=encounterRecovery.get(battle);
  if(binding==null || losses==null)return;
  for(var member:losses)if(member!=null && !member.isFighterWing() && !member.isStation())
   binding.rememberFriendly(member.getId());
 }
 public void nativeLosses(BattleAPI battle,Collection<FleetMemberAPI> losses) {
  var binding=encounterRecovery.get(battle);
  if(binding==null)return;
  for(var member:losses) {
   if(member==null || member.getId()==null || member.isFighterWing())continue;
   // RC8 gainXP uses FP * (1 + level/5). Keep integer weights until the measured delta is known.
   var c=member.getCaptain();
   int level=c==null||c.getStats()==null?0:c.getStats().getLevel();
   binding.casualty(member.getId(),Math.max(0L,Math.round(member.getFleetPointCost()*(5d+level))));
  }
  binding.current.nativeReturned=true;
 }
 public boolean hasPriorSharedLoot(BattleAPI battle){
  var binding=encounterRecovery.get(battle);
  return binding!=null && binding.rounds.values().stream().anyMatch(round->round!=binding.current
          && !round.enemies.isEmpty() && round.eligible().size()>1);
 }
 public boolean recoveryReleased(BattleAPI battle) {return encounterRecovery.released(battle);}
 /** The child can have fewer players than the parent. Keep actual deployment and casualty evidence
  * separate from the next invitation and from the amount of any subsequently generated native loot. */
 public Map<String,Object> parentReturnProof(BattleAPI battle,String sid,String parent) {
  var b=encounterRecovery.get(battle);
  if(b==null || !b.host || !b.sessionId.equals(sid) || !b.current.id.equals(parent)
          || b.current.outcomes==null || b.current.eligible().isEmpty())return Map.of();
  var r=b.current;
  var losses=new TreeMap<String,List<String>>();
  for(var outcome:r.outcomes) if(r.eligible().contains(outcome.ownerPlayerId()))
   losses.put(outcome.ownerPlayerId(),outcome.destroyedMemberIds().stream().sorted().toList());
  return Map.of("session",sid,"round",parent,"earned",r.eligible().stream().sorted().toList(),
          "lost",losses,"casualties",r.enemies.keySet().stream().sorted().toList(),
          "return",r.nativeReturned?"CONFIRMED":"PENDING","authority",b.authority);
 }
 public String hostReturnRound(BattleAPI battle,String sid) {
  var binding=encounterRecovery.get(battle);
  if(binding==null || !binding.host || !binding.sessionId.equals(sid) || binding.current.outcomes==null
          || binding.current.eligible().isEmpty() || !binding.current.nativeReturned) return null;
  return binding.current.id;
 }
 public boolean secondNativeReturn(BattleAPI battle) {
  var binding=encounterRecovery.get(battle);
  return binding!=null && binding.host && binding.current.nativeReturned;
 }
 public void tracePlacement(BattleAPI battle,String round,String key,String path,FleetMemberAPI resolved,com.fs.starfarer.api.combat.ShipAPI ship){
  CoopCrTrace.placement(encounterRecovery,battle,round,key,path,resolved,ship);
 }
 public void observeRecoveryParticipant(BattleAPI battle,String round,String key,com.fs.starfarer.api.combat.ShipAPI ship){encounterRecovery.observe(battle,round,key,ship);}
 public List<coop.combat.CoopAllyBattleOutcome> finishRecoveryRound(BattleAPI battle){
  var b=encounterRecovery.get(battle);if(b==null)return List.of();
  boolean first=b.current.outcomes==null;
  var outcomes=encounterRecovery.finish(b);
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","ROSTER_SEAL","AFTER","INFO",first?"FIRST":"REPEATED","",b.current.id,"","","records",b.current.participants.size(),"outcomes",outcomes.size(),"unused",b.current.unused.size());
  if(first && CoopCrGuard.active()) {
   CoopReturnAudit.seal(battle,b);
   b.current.crProof=new CoopNativeCrProof(b,battle);
  }
  if(first)CoopBattleAssetAudit.tactical(session,battle,b);
  for(var outcome:outcomes)lossDelivery.queue(b,outcome);
  return outcomes;
 }
 public List<FleetMemberAPI> tacticalRecoveryCandidates(BattleAPI battle){var out=new ArrayList<FleetMemberAPI>();for(var loss:encounterRecovery.losses(encounterRecovery.get(battle)))out.add(loss.member);return out;}
 public void inNativeEncounter(BattleAPI battle,String permit,Runnable action){var old=nativeCapture;var bound=encounterRecovery.get(battle);if(bound==null&&encounterRecovery.known(battle))throw new IllegalStateException("expired recovery encounter");nativeCapture=bound;try{if(bound!=null)requireNoIncompleteNativeEscrow(bound);inBattle(permit,action);}finally{nativeCapture=old;}}
 private void requireNoIncompleteNativeEscrow(CoopEncounterRecovery.Binding binding){
  for(String raw:store(ROOT).values()){var p=new ObjectValue(raw);if("READY".equals(p.getString("escrow"))||!binding.authority.equals(p.getString("authority"))||!binding.local.equals(p.getString("producer")))continue;
   var rows=p.getJSONArray("items");for(int i=0;i<rows.length();i++){var row=rows.getJSONObject(i);if((row.has("recoveryOrigin")&&binding.rounds.containsKey(row.getString("recoveryOrigin")) || row.has("salvageRound")&&binding.rounds.containsKey(row.getString("salvageRound"))))throw new IllegalStateException("native recovery remains uncertain; retain save and do not advance encounter");}}
 }
 public void releaseRecoveryEncounter(BattleAPI battle){var b=encounterRecovery.get(battle);if(b==null)return;finishRecoveryRound(battle);
  for(var loss:encounterRecovery.losses(b)){boolean found=false;for(String raw:store(ROOT).values()){var p=new ObjectValue(raw);if(!"READY".equals(p.getString("escrow"))||!b.authority.equals(p.getString("authority"))||!b.local.equals(p.getString("producer")))continue;var rows=p.getJSONArray("items");for(int i=0;i<rows.length();i++){var row=rows.getJSONObject(i);if(row.has("requiredLossLedger")&&loss.ledger().equals(row.getString("requiredLossLedger"))&&loss.memberId.equals(row.getString("memberId")))found=true;}}if(!found)return;}
  encounterRecovery.release(battle);
 }
 public void closeRecovery(){uiClosed=true;retireDialog();drafts.clear();snooze.clear();repairWait.clear();missingOrigin.clear();encounterRecovery.close();soloStockRounds.clear();nativeCapture=null;}
 private String captureLocal(){return nativeCapture==null?session.localPlayerId():nativeCapture.local;}
 private String captureAuthority(){return nativeCapture==null?(host()?session.localPlayerId():session.remotePlayerId()):nativeCapture.authority;}
 private boolean captureHost(){return nativeCapture==null?host():nativeCapture.host;}
 private final CoopRewardCampaignLedger campaignLedger;private String capturePermit="";private Runnable assetsChanged=()->{};
 private final Map<String,ObjectValue> remote=new LinkedHashMap<>();
 private final Map<String,Long> repairRetryAt=new HashMap<>();
 private final java.util.function.LongSupplier repairClock;
 private long nextSync;private String showing="";private final Map<String,Long> snooze=new HashMap<>();private final Map<String,Set<String>> pendingClaims=new LinkedHashMap<>();
 private record UiScope(String session,String authority,String player){}
 private record DraftKey(UiScope scope,String pool){}
 private static final int MAX_DRAFTS=256;
 private final Map<DraftKey,Set<String>> drafts=new LinkedHashMap<>();
 private UiScope uiScope;private PoolDialog activeDialog;private boolean uiClosed;
 private UiScope currentUiScope(){return new UiScope(session.sessionId(),host()?session.localPlayerId():session.remotePlayerId(),session.localPlayerId());}
 private void retireDialog(){var old=activeDialog;if(old!=null)old.retire(false);else showing="";}
 private void refreshUiScope(){var scope=currentUiScope();if(Objects.equals(uiScope,scope))return;retireDialog();requestedPool="";drafts.clear();snooze.clear();repairWait.clear();pendingClaims.clear();remote.clear();uiScope=scope;}
 private void forgetDraft(String id){drafts.remove(new DraftKey(currentUiScope(),id));}
 /** The displayed pool retains its sealed roster even after the native battle and its dialog are gone. */
 public Set<String> displayedPoolPlayers(InteractionDialogAPI dialog) {
  PoolDialog pool = activeDialog;
  if (pool == null || pool.dialog != dialog || !pool.actionable()) return Set.of();
  return pool.players;
 }
 public CoopSharedRewardService(CoopNetService service,CoopSessionState session) {
        this((CoopMessageTransport) service, session);
    }

    public CoopSharedRewardService(CoopMessageTransport service,CoopSessionState session){this(service,session,System::currentTimeMillis);}
    CoopSharedRewardService(CoopMessageTransport service,CoopSessionState session,java.util.function.LongSupplier repairClock){this.service=service;this.session=session;this.repairClock=Objects.requireNonNull(repairClock);this.campaignLedger=new CoopRewardCampaignLedger(service,session,this::send);this.encounterRecovery=new CoopEncounterRecovery(session);this.lossDelivery=new CoopRewardLossDelivery(service,session,campaignLedger,this::send,id->durableLossReady.test(id),message->lossHandler.accept(message),message->lossRelay.test(message),repairClock);this.lossDelivery.crChanged=()->assetsChanged.run();this.bounties=new CoopSharedBountyRewards(service,session,this::send,()->assetsChanged.run());this.experience=new CoopSharedBattleExperience(service,session,campaignLedger,this::send);this.missions=new CoopSharedMissionRewards(service,session,this::send,()->assetsChanged.run());
        this.soloMilitary = new CoopSoloMilitaryBounty(service, session, campaignLedger, this::send);
        this.fixedFleetSalvage = new CoopFixedNpcSalvage(service, session, campaignLedger, this::send, new CoopFixedNpcSalvage.Escrow() {
            @Override public ObjectValue hold(String id, Set<String> players, ArrayValue items) {
                var old = pool(id);
                if (old != null) {
                    if (!old.has("fixedStockExtra") || !players.equals(strings(old.getJSONArray("players")))
                            || !items.toString().equals(old.getJSONArray("items").toString()))
                        throw new IllegalStateException("stock extra cargo already belongs to another pool");
                    return old;
                }
                var staged = create(players, items).put("id", id).put("fixedStockExtra", true).put("escrow", "STAGED");
                save(staged);
                return staged;
            }
            @Override public void publish(ObjectValue pool) {
                pool.put("escrow", "READY");
                save(pool);
                ready(pool);
            }
        });
    }
 public void setSoloMilitaryTargetAvailable(java.util.function.Predicate<String> guard) {
  soloMilitary.targetAvailable((target, round) -> guard.test(target));
 }
 public void setSoloMilitaryTargetAvailable(java.util.function.BiPredicate<String,String> guard) {
  soloMilitary.targetAvailable(guard);
 }
 public void setSoloStockSourceHold(java.util.function.BiPredicate<String,String> hold, Consumer<String> release,
                                    java.util.function.LongSupplier clock) {
  setSoloStockFleetHolds(hold, (permit,target) -> release.accept(permit), clock);
 }
 public void setSoloStockFleetHolds(java.util.function.BiPredicate<String,String> hold,
                                    java.util.function.BiConsumer<String,String> release,
                                    java.util.function.LongSupplier clock) {
  campaignLedger.setSoloStockHold(hold, clock);
  fixedFleetSalvage.setSoloRelease(release, clock);
 }
 public void bindNativeSoloStockEncounter(BattleAPI battle, String round, String permit) {
  var p = campaignLedger.permit(permit);
  if (battle != null && !host() && p != null && p.has("soloStockSession") && ownsRewardPermit(permit)
      && session.sessionId().equals(p.getString("soloStockSession"))
      && coop.combat.CoopBattleIdentity.belongsTo(round, session.sessionId(), session.localPlayerId()))
   soloStockRounds.put(coop.compat.CoopEncounterBattleIdentity.original(battle), new SoloStockRound(permit, round));
 }
 public void startedSoloStockRound(String actor, String round, Set<String> targets, long now) {
  fixedFleetSalvage.startedSoloRound(actor, round, targets, now);
 }
 public void startedSoloStockRound(String permit, String actor, String round, Set<String> targets,
                                   java.util.function.BiPredicate<String,String> canSupport, long now) {
  fixedFleetSalvage.startedSoloRound(permit, actor, round, targets, now);
  campaignLedger.authorizeSoloStockWings(permit, actor, round, targets, canSupport, now);
 }
 public void signalSoloStockRound(String actor, String round, String outcome, long now) {
  fixedFleetSalvage.signalSoloRound(actor, round, outcome, now);
 }
 public String soloStockSourcePermit(String actor, String round, String target) {
  return fixedFleetSalvage.soloSourcePermit(actor, round, target);
 }
 public void reconciledSoloStock(coop.combat.CoopBattleResult result) {
  fixedFleetSalvage.reconciledSolo(result);
 }
 public boolean canReconcileSoloStock(coop.combat.CoopBattleResult result) {
  return fixedFleetSalvage.canReconcileSolo(result);
 }
 public void keepSoloStockReturn(String round, Set<String> targets) {
  for (var solo : soloStockRounds.values())
   if (round.equals(solo.round())) fixedFleetSalvage.keepSolo(solo.permit(), round, targets);
 }
 public void sealSoloStockReturn(String round, Set<String> targets) {
  fixedFleetSalvage.sealSoloReturn(round, targets);
 }
 public boolean ownsSoloMilitaryTarget(String permit, String round, String target) {
  return soloMilitary.bound(permit, session.localPlayerId(), round, target);
 }
 public void witnessSoloMilitaryTarget(String permit, String round, String target, Set<String> casualties) {
  soloMilitary.witness(permit, round, target, casualties);
 }
 public void finishSoloMilitaryReturn(String round, Set<String> targets) {
  soloMilitary.returned(round, targets);
 }
 private static boolean inCombat(){return Global.getSettings()!=null&&Global.getSettings().getCurrentState()==GameState.COMBAT;}
 private boolean host(){return service.role()==CoopConnectionRole.HOST;}
 private Map<String,String> store(String key){
  return CoopRewardLossDelivery.journal(Global.getSector().getPersistentData(),key);
 }
 private static final class RewardWriteFailure extends IllegalStateException {
  RewardWriteFailure(String book){super("未能读回战利品记录 "+book);}
 }
 private void seal(String book,String id,String encoded){
  try {
   store(book).put(id,encoded);
   if(!encoded.equals(store(book).get(id)))throw new RewardWriteFailure(book);
  } catch(RewardWriteFailure e){throw e;}
  catch(RuntimeException e){var failure=new RewardWriteFailure(book);failure.initCause(e);throw failure;}
 }
 private void save(ObjectValue p){seal(ROOT,p.getString("id"),p.toString());}
 private ObjectValue pool(String id){String s=store(ROOT).get(id);return s==null?null:new ObjectValue(s);}
 private static ArrayValue array(Collection<?> values){return new ArrayValue(values);}
 private static ObjectValue item(String id,String name,String kind){return new ObjectValue().put("id",id).put("name",name).put("kind",kind);}
 private ObjectValue create(Set<String> players,ArrayValue items){
  if(store(ROOT).size()>=256)throw new IllegalStateException("reward journal full; retain save and resolve pending pools");
  var all=new LinkedHashSet<>(players);
  if(!captureHost())campaignLedger.validateProducer(capturePermit,captureLocal(),all,captureAuthority());
  if(all.isEmpty()||all.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS||items.length()>256)throw new IllegalArgumentException("reward pool bounds");
  for(int i=0;i<items.length();i++){var row=items.getJSONObject(i);if(row.has("fixedOwner")&&(!("SHIP".equals(row.getString("kind"))||"REPAIR".equals(row.getString("kind")))||!all.contains(row.getString("fixedOwner"))))throw new IllegalArgumentException("foreign recovery owner");}
  ObjectValue names=new ObjectValue();if(nativeCapture!=null)nativeCapture.names.forEach(names::put);names.put(captureLocal(),nativeCapture==null?session.localName():nativeCapture.names.get(captureLocal()));for(var peer:session.peerRegistry().snapshot())names.put(peer.playerId(),peer.name());if(session.remotePlayerId()!=null&&!session.remotePlayerId().isBlank())names.put(session.remotePlayerId(),session.remoteName());
  ObjectValue created=new ObjectValue().put("authority",captureAuthority()).put("producer",captureLocal()).put("permit",capturePermit).put("accepted",captureHost()).put("names",names).put("escrow","CAPTURING").put("acks",new ArrayValue()).put("id",UUID.randomUUID().toString()).put("players",array(all)).put("items",items).put("claims",new ObjectValue()).put("awards",new ArrayValue()).put("resolved",false);
  if(CoopMessages.utf8Length(created.toString())>200000)throw new IllegalArgumentException("reward descriptors exceed safe frame budget");
  if(coop.presence.Flight.on())for(String participant:all)coop.presence.Flight.log("REWARD","POOL_CREATE","RETURN","INFO","CAPTURING","","",participant,"","entity",coop.presence.Flight.ref(created),"participants",all.size());
  return created;
 }
 public void captureCargo(CargoAPI cargo,CoreInteractionListener callback,Set<String> players){
  var items=cargoItems(cargo);
  if(items.length()==0){callback.coreUIDismissed();return;}
  ObjectValue p=create(players,items); // validate before removing anything from native loot
  var nativeSources = observedStockCargo != null && observedStockCargo.get() == cargo && !captureHost()
      ? fixedFleetSalvage.localStockReads(capturePermit) : Set.<String>of();
  if (!nativeSources.isEmpty()) {
   String id = stockCargoPoolId(capturePermit);
   var prior = pool(id);
   if (prior != null) {
    if (!"READY".equals(prior.getString("escrow")) || !captureLocal().equals(prior.getString("producer"))
         || !captureAuthority().equals(prior.getString("authority")) || !capturePermit.equals(prior.getString("permit"))
         || !prior.getJSONArray("items").toString().equals(items.toString()))
     throw new IllegalStateException("Original fleet loot differs from the saved claim");
    takeNativeLoot(cargo);callback.coreUIDismissed();return;
   }
   p.put("id",id).put("stockDropRead",capturePermit).put("stockDropTargets", new ArrayValue(nativeSources));
  }
  save(p);
  takeNativeLoot(cargo);
  p.put("escrow","READY");save(p);
  callback.coreUIDismissed();ready(p);
 }
 private static void takeNativeLoot(CargoAPI cargo){
  cargo.clear();
  cargo.getCredits().set(0);
  if(cargo.getCredits().get()!=0 || cargoItems(cargo).length()!=0)
   throw new IllegalStateException("战利品未完整转入奖池，保留原账待核");
 }
 static ArrayValue cargoItems(CargoAPI cargo){
  ArrayValue items=new ArrayValue();int n=0;
  for(var stack:cargo.getStacksCopy()){
   if(stack.getSize()<=0)continue;Object data=stack.getData();
   var row=item("cargo-"+(n++),stack.getDisplayName()+" × "+stack.getSize(),"CARGO").put("type",stack.getType().name()).put("quantity",stack.getSize());
   if(data instanceof String id)row.put("data",id);
   else if(data instanceof SpecialItemData special)row.put("data",special.getId()).put("specialData",Objects.toString(special.getData(),""));
   else throw new IllegalArgumentException("unsupported cargo data; native picker retained");
   items.put(row);
  }
  float credits=cargo.getCredits().get();if(credits>0)items.put(item("credits","信用点 × "+credits,"CREDITS").put("quantity",credits));
  return items;
 }
 public void observeNativeFixedFleetSalvage(FleetEncounterContext context, CampaignFleetAPI target, CargoAPI cargo) {
  if (context == null || cargo == null || cargo != context.getLoot() || stockMirrors(context, target).isEmpty()) return;
  fixedFleetSalvage.observe(context);
  if (!fixedFleetSalvage.localStockReads(capturePermit).isEmpty())
      observedStockCargo = new java.lang.ref.WeakReference<>(cargo);
 }
 public java.util.function.Consumer<Boolean> installNativeStockDropTables(FleetEncounterContext context, CampaignFleetAPI target) {
  var mirrors = stockMirrors(context, target);
  if (mirrors.isEmpty()) return success -> {};
  return fixedFleetSalvage.withStockDrops(capturePermit, stockRound(context.getBattle()), mirrors, context, () -> {
      if (context.getLoot() != null) observedStockCargo = new java.lang.ref.WeakReference<>(context.getLoot());
  });
 }
 private Map<String, CampaignFleetAPI> stockMirrors(FleetEncounterContext context, CampaignFleetAPI target) {
  if (captureHost() || target == null || context == null || context.getBattle() == null || stockRound(context.getBattle()).isEmpty()
      || context.getBattle().getNonPlayerSideSnapshot() == null) return Map.of();
  var side = context.getBattle().getNonPlayerSideSnapshot();
  if (side.stream().noneMatch(fleet -> fleet == target)) return Map.of();
  var mirrors = new LinkedHashMap<String, CampaignFleetAPI>();
  for (var fleet : side) {
      if (fleet == null || fleet.getMemoryWithoutUpdate() == null) continue;
      var id = fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG);
      if (id instanceof String canonical && !canonical.isBlank() && mirrors.putIfAbsent(canonical, fleet) != null)
          return Map.of();
  }
  return mirrors;
 }
 private String stockRound(BattleAPI battle) {
  if (nativeCapture != null) return encounterRecovery.get(battle) == nativeCapture
      && nativeCapture.current.permit.equals(capturePermit) ? nativeCapture.current.id : "";
  var solo = soloStockRounds.get(coop.compat.CoopEncounterBattleIdentity.original(battle));
  return solo != null && solo.permit().equals(capturePermit) ? solo.round() : "";
 }
 private static String stockCargoPoolId(String permit) {
  return UUID.nameUUIDFromBytes(("stock-fleet-drops:" + permit).getBytes(StandardCharsets.UTF_8)).toString();
 }
 public static boolean isStockRemnantSalvageTarget(SectorEntityToken target){
  if(!(target instanceof CampaignFleetAPI fleet)||fleet.getFaction()==null||!Factions.REMNANTS.equals(fleet.getFaction().getId()))return false;
  var memory=fleet.getMemoryWithoutUpdate();
  var config=memory==null?null:memory.get(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN);
  if(config==null)return false;
  if(config.getClass()==RemnantFleetInteractionConfigGen.class)return true;
  String id=fleet.getId();
  return config.getClass()==RemnantStationInteractionConfigGen.class&&fleet.isStationMode()
      &&id!=null&&!id.isBlank()&&fleet.getMarket()==null&&memory.get(MemFlags.STATION_MARKET)==null
      &&!memory.contains(CoopMirrorTags.NPC_MIRROR_TAG);
 }
 private static String remnantToken(String authority,String round,String target){
  String scope=new ArrayValue(List.of(authority,round,target,"stock-remnant-post-salvage")).toString();
  return UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8)).toString();
 }
 private static boolean remnantPermit(ObjectValue permit,String target){
  return permit!=null&&permit.has("stockRemnantSalvage")&&permit.getBoolean("stockRemnantSalvage")
      &&permit.getString("target").equals(target)&&!permit.getString("battle").isEmpty()
      &&permit.getBoolean("participantsSealed");
 }
 /** Store the already-generated stock cargo under the committed round before the native picker. */
 public void captureNativeRemnantSalvage(BattleAPI battle,CampaignFleetAPI fleet,CargoAPI cargo,Set<String> players,Runnable reportNativeLoot){
  var binding=encounterRecovery.get(battle);
  if(nativeCapture==null||binding!=nativeCapture||players.size()<2||!binding.current.eligible().equals(players)
      ||!binding.current.permit.equals(capturePermit)||!isStockRemnantSalvageTarget(fleet))return;
  var mirror=fleet.getMemoryWithoutUpdate().get(CoopMirrorTags.NPC_MIRROR_TAG);
  String target=mirror instanceof String canonical&&!canonical.isBlank()?canonical:fleet.getId();
  String round=binding.current.id;
  var permit=campaignLedger.permit(capturePermit);
  if(captureHost()){
   if(mirror!=null||!exactNativeRemnantHostRound(round,target,captureAuthority(),players,false))return;
  }else{
   if(!remnantPermit(permit,target)||!round.equals(permit.getString("battle")))return;
   campaignLedger.validateProducer(capturePermit,captureLocal(),players,captureAuthority());
  }
  var stockTargets = captureHost() ? Set.<String>of() : fixedFleetSalvage.localStockReads(capturePermit);
  boolean stockDrops=!stockTargets.isEmpty();
  String id=stockDrops?stockCargoPoolId(capturePermit):remnantToken(captureAuthority(),round,target);var previous=pool(id);
  if(previous!=null){
   if(previous.getString("permit").equals(capturePermit)&&previous.has("nativeRemnantTarget")
       &&target.equals(previous.getString("nativeRemnantTarget"))&&Set.of("STAGED", "READY").contains(previous.getString("escrow"))){
    // No second allocation if the native winning path was entered again after its original cargo was escrowed.
    takeNativeLoot(cargo);
   }
   return;
  }
  var initial=cargoItems(cargo);if(initial.length()==0)return;
  CoopRewardCampaignLedger.validateItems(initial);
  reportNativeLoot.run();
  var items=cargoItems(cargo);if(items.length()==0)return;
  CoopRewardCampaignLedger.validateItems(items);
  var p=create(players,items).put("id",id).put("nativeRemnantTarget",target).put("nativeRemnantRound",round);
  if(stockDrops)p.put("stockDropRead",capturePermit).put("stockDropTargets",new ArrayValue(stockTargets));
  save(p);
  try{takeNativeLoot(cargo);}
  finally{if(cargo.getCredits().get()==0&&cargoItems(cargo).length()==0){p.put("escrow","STAGED");save(p);}}
  admitRemnantSalvage(p,permit);
 }
 private void admitRemnantSalvage(ObjectValue p,ObjectValue permit){
  if(!p.has("nativeRemnantTarget")||!"STAGED".equals(p.getString("escrow")))return;
  String target=p.getString("nativeRemnantTarget"), round=p.getString("nativeRemnantRound"), authority=p.getString("authority");
  if(authority.equals(p.getString("producer"))){
   if(!exactNativeRemnantHostRound(round,target,authority,strings(p.getJSONArray("players")),true))return;
  }else if(!remnantPermit(permit,target)||!round.equals(permit.getString("battle"))||!permit.getBoolean("settlementReady"))return;
  p.put("escrow","READY");save(p);ready(p);
 }
 private static boolean exactNativeRemnantHostRound(String round,String target,String authority,Set<String> players,boolean settled){
  var save=Global.getSector().getPersistentData();var row=CoopEncounterRounds.get(save,round);
  if(row==null||!row.targets().contains(target)||!row.players().equals(players)||!row.authority().equals(authority)
      ||!players.contains(row.initiator()))return false;
  var defeat=CoopEncounterRounds.defeat(save,round,target);var casualties=CoopEncounterRounds.casualties(save,round,target);
  return defeat!=null&&casualties!=null&&authority.equals(defeat.authority())&&authority.equals(casualties.authority())
      &&(!settled||defeat.returnSettled()&&casualties.returnSettled());
 }
 public record RecoveryOwner(String playerId,String memberId){}
 public void rememberLocalRecoveryFleet(){
  var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
  if(fleet==null||fleet.getFleetData()==null||sector.getPersistentData()==null)return;var members=fleet.getFleetData().getMembersListCopy();if(members==null)return;
  rememberRecoveryFleet(fleet,true);
  for(var mirror:coop.fleet.CoopGuestMirrorHandle.allCurrent().values())rememberRecoveryFleet(mirror,false);
  var battle=fleet.getBattle();if(battle!=null){var side=battle.getPlayerSideSnapshot();if(side==null)side=battle.getPlayerSide();if(side!=null)for(var f:side)if(f!=fleet)rememberRecoveryFleet(f,false);}
 }
 private void rememberRecoveryFleet(CampaignFleetAPI fleet,boolean local){
  if(fleet==null||fleet.getFleetData()==null)return;var members=fleet.getFleetData().getMembersListCopy();if(members==null)return;
  var owners=store("coop.recoveryOwners.v1");
  for(var m:members)if(m!=null&&!m.isFighterWing()){
   var remote=recoveryOwner.apply(m);String player=remote==null?(local&&!m.isAlly()?session.localPlayerId():null):remote.playerId();
   if(player!=null)owners.put(m.getId(),new ObjectValue().put("player",player).put("member",remote==null?m.getId():remote.memberId()).toString());
  }
 }

 private java.util.function.Function<FleetMemberAPI,RecoveryOwner> recoveryOwner=m->null;
 private java.util.function.Predicate<String> lossReady=id->true;
 private java.util.function.Predicate<String> durableLossReady=id->false;
 public void setRecoveryOwner(java.util.function.Function<FleetMemberAPI,RecoveryOwner> owner){recoveryOwner=Objects.requireNonNull(owner);}
 public RecoveryOwner recoveryOwnerFor(FleetMemberAPI m){
  if(m==null)return null;if(nativeCapture!=null)for(var loss:encounterRecovery.losses(nativeCapture))if(loss.member==m)return new RecoveryOwner(loss.owner,loss.memberId);var remote=recoveryOwner.apply(m);if(remote!=null)return remote;
  // The mirror registry only identifies remote ships. Local pre-battle hulls need
  // the same explicit owner choice; never infer ownership from newly recovered cargo.
  var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
  var data=sector==null?null:sector.getPersistentData();var remembered=data==null?null:data.get("coop.recoveryOwners.v1");
  if(remembered instanceof Map<?,?> owners && owners.get(m.getId()) instanceof String raw){var row=new ObjectValue(raw);return new RecoveryOwner(row.getString("player"),row.getString("member"));}
  var snapshot=fleet==null||fleet.getFleetData()==null?null:fleet.getFleetData().getSnapshot();
  if(snapshot!=null)for(var own:snapshot)if(own!=null&&Objects.equals(own.getId(),m.getId()))
   return new RecoveryOwner(captureLocal(),m.getId());
  return null;
 }
 public void setLossReady(java.util.function.Predicate<String> ready){lossReady=Objects.requireNonNull(ready);durableLossReady=ready;}
 private ObjectValue recoveryShip(FleetMemberAPI member,RecoveryOwner owner){var row=ship(member);
  if(owner==null && nativeCapture!=null) {
      var round=nativeCapture.source(member.getId());
      if (round!=null) row.put("salvageRound",round.id);
  }
  if(owner!=null){row.put("fixedOwner",owner.playerId()).put("memberId",owner.memberId()).put("recoveryChoice",true);
   if(nativeCapture!=null){
    if(owner.playerId().equals(nativeCapture.local)){
     var origin=nativeCapture.localOrigin(member.getId());
     row.put("recoveryOrigin",origin.id);
    }else{
     for(var loss:encounterRecovery.losses(nativeCapture))if(loss.member==member){
      row.put("recoveryOrigin",loss.round.id).put("requiredLossLedger",loss.ledger()).put("recoveryPermit",loss.round.permit);
      break;
     }
     if(!row.has("requiredLossLedger"))throw new IllegalStateException("remote recovery lacks original authority loss");
    }
   }
  }
  return row;
 }
 private final CoopRewardShipCapture shipCapture = new CoopRewardShipCapture(new ShipCaptureJournal());

 public void captureShips(List<FleetMemberAPI> candidates, Consumer<List<FleetMemberAPI>> callback, Set<String> players) {
  captureShips(candidates, callback, players, () -> {});
 }

 public void captureShips(List<FleetMemberAPI> candidates, Consumer<List<FleetMemberAPI>> callback, Set<String> players,
                          Runnable finalNativeCleanup) {
  if (candidates.isEmpty()) return;
  var fleet = Global.getSector().getPlayerFleet();
  shipCapture.capture(fleet, candidates, new CoopRewardShipCapture.Scope(captureAuthority(), captureLocal(),
          capturePermit, players), callback, finalNativeCleanup);
 }

 private final class ShipCaptureJournal implements CoopRewardShipCapture.Journal {
  public RecoveryOwner recoveryOwner(FleetMemberAPI member) { return recoveryOwnerFor(member); }
  public ObjectValue describe(FleetMemberAPI member, RecoveryOwner owner) { return recoveryShip(member, owner); }
  public CoopEncounterRecovery.Round originalRound(ObjectValue row) { return originalRecoveryRound(row); }
  public Collection<String> storedPools() { return store(ROOT).values(); }
  public ObjectValue preparePool(Set<String> players, ArrayValue rows, String permit) {
   return createForPermit(players, rows, permit);
  }
  public void save(ObjectValue pool) { CoopSharedRewardService.this.save(pool); }
  public void discard(String id) { store(ROOT).remove(id); }
  public void publish(ObjectValue pool) { ready(pool); }
 }

 private CoopEncounterRecovery.Round originalRecoveryRound(ObjectValue row){if(nativeCapture==null||!row.has("recoveryOrigin")&&!row.has("salvageRound"))return null;var round=nativeCapture.rounds.get(row.getString(row.has("salvageRound")?"salvageRound":"recoveryOrigin"));if(round==null)throw new IllegalStateException("unknown recovery origin");return round;}
 private ObjectValue createForPermit(Set<String> players,ArrayValue rows,String permit){String prior=capturePermit;capturePermit=permit;try{return create(players,rows);}finally{capturePermit=prior;}}

 /** A selectable repair instruction, never an escrowed or recreated hull. */
 private record RepairCaptureScope(String id,String permit,Set<String> players,String beneficiary){
  RepairCaptureScope{players=Set.copyOf(players);}
 }
 private String repairRoundScope(String encounter,String permit,CoopEncounterRecovery.Round round){
  return round==null?(permit.isEmpty()?encounter:permit):"round:"+round.id;
 }
 private Set<String> seenRepairRows(String scope){
  var seen=new HashSet<String>();
  for(String raw:store(ROOT).values()){var old=new ObjectValue(raw);
   if(!scope.equals(old.has("repairEncounter")?old.getString("repairEncounter"):""))continue;
   var rows=old.getJSONArray("items");for(int i=0;i<rows.length();i++)if("REPAIR".equals(rows.getJSONObject(i).getString("kind")))seen.add(rows.getJSONObject(i).getString("id"));
  }
  return seen;
 }
 // Snapshot repair options while the native parent still owns its fleet mirrors.
 // Only a matching cancelled handoff can publish this draft. An entered child uses normal capture.
 public Runnable repairsOnAbort(BattleAPI battle,String parent){
  if(battle==null)return ()->{};
  var binding=encounterRecovery.get(battle);
  if(binding==null||!binding.host||binding.current==null||!parent.equals(binding.current.id)
          ||binding.current.outcomes==null||binding.current.eligible().isEmpty())return ()->{};
  var drafts=new ArrayList<ObjectValue>();
  var old=nativeCapture;var permit=capturePermit;
  nativeCapture=binding;capturePermit=binding.current.permit;
  try{gatherRepairs(binding.current.eligible(),parent,drafts);}
  finally{nativeCapture=old;capturePermit=permit;}
  // A staged draft has no live fleet writes. Use the same campaign fence as
  // the cancelled order; a changed sector facade may journal but not broadcast.
  var campaign=binding.sector.getPersistentData();
  return ()->{
   var active=Global.getSector();
   if(active==null||campaign==null||campaign!=active.getPersistentData())
    throw new IllegalStateException("parent repair campaign changed");
   for(var draft:drafts){
    var items=draft.getJSONArray("items");var seen=seenRepairRows(draft.getString("repairEncounter"));
    var remaining=new ArrayValue();
    for(int n=0;n<items.length();n++)if(!seen.contains(items.getJSONObject(n).getString("id")))remaining.put(items.getJSONObject(n));
    if(remaining.length()==0)continue;
    if(store(ROOT).size()>=256)throw new IllegalStateException("parent repair journal full");
    save(draft.put("items",remaining));
    if(binding.valid(session))ready(draft);
   }
  };
 }
 public void captureDamagedFleetRepairs(Set<String> players,String encounter){
  var drafts=new ArrayList<ObjectValue>();
  gatherRepairs(players,encounter,drafts);
  drafts.forEach(this::save);
  drafts.forEach(this::ready);
 }
 static boolean destroyedParticipant(CoopEncounterRecovery.Binding binding,RecoveryOwner owner){
  for (var round:binding.rounds.values()) {
   if(round.outcomes!=null)for(var result:round.outcomes)
    if(owner.playerId().equals(result.ownerPlayerId()) && result.destroyedMemberIds().contains(owner.memberId()))return true;
   for(var p:round.participants.values())if(p.owner.equals(owner.playerId())&&p.memberId.equals(owner.memberId())
           && (p.loss || p.ship!=null && (p.ship.isHulk() || p.ship.getHitpoints()<=0)))return true;
  }
  return false;
 }
 // The latest round of this hull can precede the latest round of its owner.
 // A tactical journal records remote hulls. Local deployment/retreat is known
 // from the native callback. Keep the pre-journal path only without such data.
 private CoopEncounterRecovery.Round repairOrigin(RecoveryOwner owner, FleetMemberAPI member, Set<String> players){
  boolean local=nativeCapture.local.equals(owner.playerId());
  boolean witnessed=false;
  CoopEncounterRecovery.Round latest=null,legacy=null;
  for(var round:nativeCapture.rounds.values()){
   if(!round.players.contains(owner.playerId()))continue;
   if(round.returnedHulls!=null || !local && !round.participants.isEmpty())witnessed=true;
   if(!round.eligible().contains(owner.playerId()))continue;
   if(round==nativeCapture.current ? !players.contains(owner.playerId()) : round.outcomes==null)continue;
   legacy=round;
   if(local){
    if(round.returnedHulls!=null && round.returnedHulls.contains(member)
            && owner.memberId().equals(member.getId()))latest=round;
   }else{
    for(var p:round.participants.values()){
     if(p.owner.equals(owner.playerId()) && p.memberId.equals(owner.memberId())
             && p.member==member && !p.ambiguous && !p.loss)latest=round;
    }
   }
  }
  if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","REPAIR_SCOPE","CHANGE",(witnessed?latest:legacy)==null?"SKIP":"INFO",witnessed?"ACTUAL_ONLY":"LEGACY","",latest==null?"":latest.id,owner.playerId(),owner.memberId(),"member",coop.presence.Flight.ref(member),"local",local,"found",(witnessed?latest:legacy)!=null);
        return witnessed?latest:legacy;
 }
private void traceAward(String stage,String receipt,ObjectValue pool,ObjectValue row,String result,String reason) {
  if(!coop.presence.Flight.on())return;
  try{
   String round=pool.has("repairEncounter")?pool.getString("repairEncounter"):"";
   if(round.startsWith("round:"))round=round.substring(6);
   coop.presence.Flight.log("REWARD","AWARD_ITEM",stage,result,reason,receipt,round,session.localPlayerId(),
      row.has("memberId")?row.getString("memberId"):"","pool",coop.presence.Flight.hash("pool",pool.getString("id")),
      "kind",coop.presence.Flight.code(row.getString("kind")),"applied",reason.equals("APPLIED")?"YES":"UNKNOWN",
      "dedup",reason.equals("ALREADY_PAID"));
  }catch(RuntimeException|LinkageError ex){coop.presence.Flight.caught("AWARD_GAP","NO_METADATA",ex);}
 }
         private void gatherRepairs(Set<String> players,String encounter,List<ObjectValue> drafts){
  var sector=Global.getSector();var local=sector==null?null:sector.getPlayerFleet();
  if(local==null||encounter==null||encounter.isBlank()||players.isEmpty())return;
  store(ROOT); // Preserve encounter journal initialization even when no surviving hull is eligible.
  var currentRound=nativeCapture==null?null:nativeCapture.current;
  var seenByScope=new HashMap<String,Set<String>>();
  var fleets=new ArrayList<CampaignFleetAPI>();fleets.add(local);fleets.addAll(coop.fleet.CoopGuestMirrorHandle.allCurrent().values());
  var battle=local.getBattle();if(battle!=null){var combined=battle.getCombinedFor(local);if(combined!=null)fleets.add(combined);var side=battle.getPlayerSide();if(side!=null)fleets.addAll(side);var snapshot=battle.getPlayerSideSnapshot();if(snapshot!=null)fleets.addAll(snapshot);}
  var ownerCounts=new LinkedHashMap<String,Integer>();var repairGroups=new LinkedHashMap<RepairCaptureScope,ArrayValue>();int count=0;
  for(var fleet:fleets){if(fleet==null||fleet.getFleetData()==null)continue;var members=fleet.getFleetData().getMembersListCopy();if(members==null)continue;
   for(var m:members){if(!survivingRepairMember(m))continue;
    var status=m.getStatus();float hull=status.getHullFraction();
    if(!Float.isFinite(hull)||hull<=.001f||!(status.needsRepairs()||hull<.9999f||status.getArmorDamageTaken()>0||CoopSelectedShipRepair.needsReadiness(m)))continue;
    var owner=recoveryOwnerFor(m);if(owner==null&&fleet==local)owner=new RecoveryOwner(session.localPlayerId(),m.getId());
    if(owner==null)continue;var eligible=players;String ownerPermit=capturePermit;var ownerRound=currentRound;
    if(nativeCapture!=null){
     ownerRound=repairOrigin(owner,m,players);
     if(ownerRound==null)continue;
     if(ownerRound!=currentRound){eligible=ownerRound.eligible();ownerPermit=ownerRound.permit;}
    }
    // A stale combined/snapshot fleet can still contain a destroyed hull. Only
    // native recovery may return that ship. A repair row cannot resurrect it.
    if(nativeCapture!=null && destroyedParticipant(nativeCapture,owner)) continue;
    if(!eligible.contains(owner.playerId()))continue;
    String scope=repairRoundScope(encounter,ownerPermit,ownerRound);
    var seen=seenByScope.computeIfAbsent(scope,this::seenRepairRows);
    String id="repair:"+owner.playerId()+":"+owner.memberId();if(!seen.add(id))continue;ownerCounts.merge(owner.playerId(),1,Integer::sum);
    // Independent fixed-owner repairs do not compete. Never partition an existing draft.
    String beneficiary="";
    if(!captureHost() && !ownerPermit.isEmpty()){
     var proof=campaignLedger.permit(ownerPermit);
     if(proof!=null && proof.has("battle") && coop.combat.CoopBattleIdentity.isNamespacedId(proof.getString("battle"))
             && !campaignLedger.payable(ownerPermit).containsAll(eligible))beneficiary=owner.playerId();
    }
    var key=new RepairCaptureScope(scope,ownerPermit,eligible,beneficiary);
    var row=item(id,Objects.toString(m.getShipName(),m.getId())+"（原舰维修并恢复战备）","REPAIR").put("memberId",owner.memberId()).put("fixedOwner",owner.playerId()).put("recoveryChoice",true);
    // A rescue can replace a missing ship. Use the same original hull check as
    // owner recovery when RC8 supplies a hull id. Do not rewrite earlier drafts.
    var spec=m.getHullSpec();
    if(spec!=null && spec.getHullId()!=null && !spec.getHullId().isBlank())row.put("hull",spec.getHullId());
    repairGroups.computeIfAbsent(key,k->new ArrayValue()).put(row);count++;
   }
  }
  if(count==0)return;
  // Preflight all owner groups before publishing any. Keep original permit, scope and member IDs.
  if(store(ROOT).size()+repairGroups.size()>256)throw new IllegalStateException("repair journal capacity");
  for(var group:repairGroups.entrySet()){
   var key=group.getKey();
   drafts.add(createForPermit(key.players(),group.getValue(),key.permit())
           .put("repairEncounter",key.id()).put("escrow","READY"));
  }
  CoopLog.info(CoopSharedRewardService.class,"Coop damaged-ship repair pool offered count="+count+" participants="+players.size()+" owners="+ownerCounts+" scopes="+repairGroups.size());
 }
 public void captureGeneratedCredits(float amount,Set<String> players){
  if(!Float.isFinite(amount)||amount<=0)return;
  ObjectValue p=create(players,new ArrayValue().put(item("credits","战斗信用点 × "+amount,"CREDITS").put("quantity",amount)));
  var fleet=Global.getSector().getPlayerFleet();
  var wallet=fleet.getCargo().getCredits();
  float before=wallet.get();
  if(before<amount||!representableChange(before,-amount))
   throw new IllegalStateException("战斗信用点不足以转入奖池");
  save(p);
  wallet.subtract(amount);
  if(fleet.getCargo().getCredits().get()!=before-amount)
   throw new IllegalStateException("战斗信用点划出未确认，保留原账待核");
  p.put("escrow","READY");save(p);ready(p);
 }
 public static String encodeCareerShip(FleetMemberAPI member){return ship(member).toString();}
 public static void deliverCareerShip(com.fs.starfarer.api.campaign.CampaignFleetAPI fleet,String id,String raw){
  var row=new ObjectValue(raw);
  if(!"SHIP".equals(row.getString("kind"))||!id.equals(row.getString("memberId")))throw new IllegalArgumentException("career ship identity");
  if(fleet.getFleetData().getMembersListCopy().stream().noneMatch(m->id.equals(m.getId())))
      fleet.getFleetData().addFleetMember(prepareShip(row,false));
  fleet.getFleetData().setSyncNeeded();
 }
 static ObjectValue ship(FleetMemberAPI m){var v=m.getVariant();ArrayValue smods=new ArrayValue();for(String id:v.getSMods())smods.put(id);
  return item("ship-"+m.getId(),m.getShipName()+" / "+m.getHullSpec().getHullName(),"SHIP").put("memberId",m.getId()).put("hull",m.getHullSpec().getHullId()).put("shipName",m.getShipName()).put("fit",CoopShipLoadout.capture(v)).put("smods",smods).put("hp",m.getStatus().getHullFraction()).put("cr",m.getRepairTracker().getCR()).put("baseCr",m.getRepairTracker().getBaseCR());}
 private void send(String peer,ObjectValue body){if(session.sessionId()==null||session.localPlayerId()==null)return;if(nativeCapture!=null&&(!service.isConnected()||!nativeCapture.sessionId.equals(session.sessionId())||!Objects.equals(nativeCapture.authority,host()?session.localPlayerId():session.remotePlayerId())))return;var message=new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,session.sessionId(),service.nextSeq(),System.currentTimeMillis(),new ObjectValue().put("body",body.toString()).toString());if(host())service.sendToPeerIfConnected(peer,message);else service.send(message);}
 private static boolean readyNativePool(ObjectValue p){return p.has("escrow")&&"READY".equals(p.getString("escrow"));}
 private void publish(ObjectValue p){ publish(p,false); }
 // Only periodic result announcements are selective. The initial announcement, claims,
 // delivery receipts, first ACK, reconnect SYNC and loss journal keep their own routes.
 static Set<String> announcementTargets(ObjectValue p,String local,boolean periodic){
  var targets=new LinkedHashSet<>(strings(p.getJSONArray("players")));
  targets.remove(local);
  if(periodic && p.getBoolean("resolved"))targets.removeAll(strings(p.getJSONArray("acks")));
  return targets;
 }
 private void publish(ObjectValue p,boolean periodic){
  if(!campaignLedger.currentAward(p)||!readyNativePool(p)||!session.localPlayerId().equals(p.getString("authority")))return;
  for(String player:announcementTargets(p,session.localPlayerId(),periodic))
   send(player,new ObjectValue().put("action","STATE").put("pool",p));
 }
 /** Read-only status: an actual producer offer or sent asset report awaits the current room authority. */
 public static boolean heldRepair(Map<String,Object> data,String authority,String producer){
  if(data==null || !(data.get(ROOT) instanceof Map<?,?> pools) || authority==null || producer==null)return false;
  for(var raw:pools.values())if(raw instanceof String text && text.contains("repairHold")){
   var p=new ObjectValue(text);
   if(p.has("repairHold") && "OWNER_PROOF".equals(p.getString("repairHold")) && !p.getBoolean("accepted")
           && authority.equals(p.getString("authority")) && producer.equals(p.getString("producer")))return true;
  }
  return false;
 }
 public boolean awaitingAuthorityValidation(){
  if(host()||!service.isConnected())return false;
  String authority=session.remotePlayerId();if(authority==null||authority.isBlank())return false;
  if(campaignLedger.awaitingAssetAcknowledgement())return true;
  try{var sector=Global.getSector();var data=sector==null?null:sector.getPersistentData();
   if(data==null||!(data.get(ROOT) instanceof Map<?,?> pools))return false;
   for(Object value:pools.values())if(value instanceof String raw&&raw.length()<=200000)try{
    var p=new ObjectValue(raw);
    if(authority.equals(p.getString("authority"))&&session.localPlayerId().equals(p.getString("producer"))
       &&"READY".equals(p.getString("escrow"))&&p.has("accepted")&&!p.getBoolean("accepted"))return true;
   }catch(RuntimeException invalid){coop.presence.Flight.caught("CATCH_SHARED_REWARD_SERVICE","EXISTING_HANDLER",invalid);/* A malformed historical row is not evidence of a pending validation. */}
  }catch(RuntimeException|LinkageError unavailable){coop.presence.Flight.caught("CATCH_SHARED_REWARD_SERVICE","EXISTING_HANDLER",unavailable);/* Status inspection must not create journals or interrupt gameplay. */}
  return false;
 }
 public void observeAcceptedMission(com.fs.starfarer.api.impl.campaign.missions.hub.HubMission mission){missions.accepted(mission);}
 public String bindHamatsuReward(com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu mission,String owner,String tx){
  return missions.bindHamatsu(mission,owner,tx);
 }
 public boolean hamatsuPaid(String id,String owner,String tx,int credits){return missions.hamatsuPaid(id,owner,tx,credits);}
 public boolean pinRegisteredMilitaryBounty(Object mission,String round,Set<String> participants){
  return missions.pinRegisteredMilitaryBounty(mission,round,participants);
 }
 // RC8 can award the entire encounter's XP inside the loot panel's later
 // dismissal. A solo pursuit does not erase prior deployed seats. Pin the
 // exact binding and last round so a delayed callback cannot pay a successor.
 public java.util.function.LongConsumer deferredLootExperience(BattleAPI battle,String encounter,
                                                                String permit,Set<String> players) {
  if(encounter.isEmpty() || players.size()!=1 || !hasPriorSharedLoot(battle))return null;
  var binding=encounterRecovery.get(battle);
  var round=binding.current;
  if(!round.permit.equals(permit) || !round.eligible().equals(players) || round.outcomes==null)return null;
  var sealed=Set.copyOf(players);
  return delta->{
   if(encounterRecovery.get(battle)!=binding || binding.current!=round || !round.eligible().equals(sealed))
    throw new IllegalStateException("Expired or changed encounter on native loot dismissal");
   if(delta>0)captureBattleExperience(battle,encounter,permit,sealed,delta);
  };
 }
 public void captureBattleExperience(BattleAPI battle,String encounter,String permit,Set<String> players,long delta){
  var binding=encounterRecovery.get(battle);
  if(binding==null||binding.current.outcomes==null) {
   coop.presence.Flight.log("REWARD","XP_ROUTE","CHECK","INFO",binding==null?"NO_BINDING":"NO_OUTCOME",encounter,"","","","amount",delta,"unit","XP");
   captureBattleExperience(encounter,permit,players,delta);return;}
  if(delta<=0)return;
  var rounds=binding.experienceRounds();
  long total=rounds.stream().mapToLong(CoopEncounterRecovery.Round::weight).sum();
  long count=0, credited=0;
  for(var round:rounds){
   if(total==0 && round!=binding.current || total>0 && round.weight()==0)continue;
   long weight=round.weight();count+=weight;
   long limit=total==0||count==total?delta:Math.round((double)delta*count/total);
   long amount=limit-credited;credited=limit;
   coop.presence.Flight.log("REWARD","XP_ROUTE","READ","INFO",total==0?"CURRENT_ONLY":"WEIGHTED",encounter,round.id,"","","count",weight,"amount",amount,"unit","XP","limit",limit,"expected",total);
   if(amount>0)experience.nativeGain(encounter+"#"+round.id,round.permit,
           binding.host?round.eligible():round.players,amount,round);
  }
 }
 public void captureBattleExperience(String encounter,String permit,Set<String> players,long delta){experience.nativeGain(encounter,permit,players,delta);}
 public void setAssetsChanged(Runnable callback){assetsChanged=Objects.requireNonNull(callback);}
 /** Exact eligible set: authority is intentionally not added to this set. */
 public String authorizeBattle(String target,String producer,Set<String> participants){return campaignLedger.authorize(target,producer,participants);}
 public String authorizeSharedBattle(String target,String producer,Set<String> participants,String battle){return campaignLedger.authorize(target,producer,participants,battle);}
 public void authorizeStockRewardWings(String permit, Set<String> targets){campaignLedger.authorizeStockWings(permit,targets);}
 public void freezeParticipation(String permit,String round,Map<String,String> ships) {
  campaignLedger.freezeParticipation(permit,round,ships);
 }
 public Set<String> freezeHostedParticipation(BattleAPI battle,String round,boolean pilot) {
  var binding=encounterRecovery.get(battle);
  if(binding==null||!binding.host||!binding.current.id.equals(round)||binding.current.outcomes==null)
   throw new IllegalStateException("missing hosted outcome");
  var current=binding.current;
  for(String id:current.players) if(id.equals(binding.local)?!pilot:
          current.participants.values().stream().noneMatch(x->x.owner.equals(id)))current.unused.add(id);
  var result=current.eligible();
  if(coop.presence.Flight.on())for(String player:current.players)coop.presence.Flight.log("REWARD","ELIGIBILITY","FREEZE",result.contains(player)?"OK":"SKIP",current.unused.contains(player)?"UNUSED":"ROSTER","",round,player,"","pilot",pilot,"local",player.equals(binding.local),"rows",current.participants.size(),"eligible",result.contains(player));
  return result;
 }
 public void sealBattleParticipants(String permit,Set<String> players){campaignLedger.sealParticipants(permit,players);}
 /** Native terminal callbacks mutate XP, reputation and loot before a reward
  * report is sent. A producer permit with only a roster seal is insufficient.
  * Deployment, native return/loss capture and ordinary solo permits remain
  * independent so they can supply the evidence the host is waiting for. */
 public boolean awaitingNativeSettlement(String permit,Object option) {
  if(permit==null || permit.isBlank()
          || !(option instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId id))return false;
  boolean terminal=switch(id){
   case LET_THEM_GO,HARRY_PURSUE,AUTORESOLVE_PURSUE,CONTINUE_LOOT,LOOT_THEN_LEAVE,RECOVERY_CONTINUE,CONTINUE_LEAVE -> true;
   default -> false;
  };
  if(!terminal)return false;
  var p=campaignLedger.permit(permit);
  if(p==null || !permit.equals(p.getString("id")))return true;
  if(!p.has("battle") || p.getString("battle").isEmpty())return false;
  return !p.has("settlementReady") || !p.getBoolean("settlementReady")
          || !p.has("participantsSealed") || !p.getBoolean("participantsSealed")
          || !p.getString("producer").equals(session.localPlayerId())
          || !p.getString("authority").equals(host()?session.localPlayerId():session.remotePlayerId());
 }
 public boolean battleParticipantsSealed(String permit){return campaignLedger.participantsSealed(permit);}
 public boolean verifiedBattlePermit(String id,String battle,String target,String producer,Set<String> participants,boolean ready){
  return campaignLedger.verifiedPermit(id,battle,target,producer,participants,ready);
 }
 public void commitBattleSettlement(String permit){campaignLedger.settled(permit);}
 public String permitForTarget(String target){return campaignLedger.forTarget(target);}
 public Set<String> permitPlayers(String permit){return campaignLedger.players(permit);}
 public boolean ownsRewardPermit(String id){var p=campaignLedger.permit(id);return p!=null&&session.localPlayerId().equals(p.getString("producer"))&&(host()?session.localPlayerId():session.remotePlayerId()).equals(p.getString("authority"));}
 private java.lang.ref.WeakReference<InteractionDialogAPI> nativeRewardDialog;
 private String nativeRewardPermit="";
 public void watchNativeRewards(InteractionDialogAPI dialog,String permit){nativeRewardDialog=new java.lang.ref.WeakReference<>(dialog);nativeRewardPermit=Objects.toString(permit,"");}
 private void finishNativeRewards(){
  if(nativeRewardDialog==null)return;var ui=Global.getSector().getCampaignUI();if(ui==null)return;
  var dialog=nativeRewardDialog.get();if(dialog==null||ui.getCurrentInteractionDialog()!=dialog){
   String permit=nativeRewardPermit;nativeRewardDialog=null;nativeRewardPermit="";if(!permit.isEmpty())inBattle(permit,()->assetsChanged.run());
  }
 }
 public String currentCapturePermit(){return capturePermit;}
 public void inBattle(String permit,Runnable action){String prior=capturePermit;capturePermit=Objects.toString(permit,"");try{action.run();}finally{if(!capturePermit.isEmpty())campaignLedger.dirty("",capturePermit,captureAuthority(),captureLocal(),captureHost());capturePermit=prior;}}
 private void ready(ObjectValue p){if(!"READY".equals(p.getString("escrow")))throw new IllegalStateException("recovery escrow incomplete; preserve save and do not replay native recovery");if(nativeCapture!=null&&(!service.isConnected()||!nativeCapture.sessionId.equals(session.sessionId())))return;if(host()){autoSolo(p);publish(p);}else offerWhenReady(p);}
 private void offerWhenReady(ObjectValue draft){
  var permit=campaignLedger.permit(draft.getString("permit"));
  if(permit==null || permit.has("settlementReady")&&!permit.getBoolean("settlementReady"))return;
  if(!session.localPlayerId().equals(draft.getString("producer"))
      || !Objects.equals(session.remotePlayerId(),draft.getString("authority"))
      || !draft.getString("authority").equals(permit.getString("authority"))
      || !draft.getString("producer").equals(permit.getString("producer")))return;
  if(draft.has("repairEncounter") && permit.has("deploymentShips")){
   var payable=campaignLedger.payable(draft.getString("permit"));
   var rows=draft.getJSONArray("items");
   for(int i=0;i<rows.length();i++){
    var row=rows.getJSONObject(i);
    if(!"REPAIR".equals(row.getString("kind"))||!row.has("fixedOwner")
            ||!payable.contains(row.getString("fixedOwner"))){
     if(!draft.has("repairHold")){
      save(draft.put("repairHold","OWNER_PROOF"));
      CoopLog.info(getClass(),"Coop repair escrow held reason=OWNER_PROOF permit="+draft.getString("permit")
              +" pool="+draft.getString("id")+" rows="+rows.length());
     }
     return;
    }
   }
  }
  send("",new ObjectValue().put("action","OFFER").put("pool",draft));
 }
 private void resumeDrafts(String id){
  for(String raw:store(ROOT).values()){
   var p=new ObjectValue(raw);
   if(p.has("permit")&&id.equals(p.getString("permit"))&&p.has("accepted")&&!p.getBoolean("accepted")
       &&"READY".equals(p.getString("escrow"))&&session.localPlayerId().equals(p.getString("producer")))ready(p);
  }
 }
 private void autoSolo(ObjectValue p){
  if(!campaignLedger.currentAward(p))return;
  if(hasRecoveryChoice(p)){for(String player:strings(p.getJSONArray("players")))if(selectable(p,player).length()==0&&!p.getJSONObject("claims").has(player))claim(p,player,Set.of());return;}
 if(selectable(p,null).length()==0&&!p.getBoolean("resolved")){p.put("automatic",true);for(String player:strings(p.getJSONArray("players")))claim(p,player,Set.of());return;}var players=strings(p.getJSONArray("players"));if(players.size()==1&&!p.getBoolean("resolved")){claim(p,players.iterator().next(),itemIds(selectable(p,null)));}}
 // The courier is not necessarily a beneficiary. Echo an accepted, identical escrow
 // on first admission and on a retransmitted OFFER, without adding a payer, claim or ACK.
 private void confirmCourier(ObjectValue pool,String sender){
  if(!strings(pool.getJSONArray("players")).contains(sender) && sender.equals(pool.getString("producer"))
          && campaignLedger.currentAward(pool) && readyNativePool(pool))
   send(sender,new ObjectValue().put("action","STATE").put("pool",pool));
 }
 private void retireCourierDraft(ObjectValue p){
  String local=session.localPlayerId(),ticket=p.getString("permit");
  if(ticket.isEmpty()||!local.equals(p.getString("producer"))||!p.getBoolean("accepted")
          ||!"READY".equals(p.getString("escrow"))||!readyNativePool(p))return;
  var prior=pool(p.getString("id"));
  if(prior==null||prior.getBoolean("accepted")||prior.getBoolean("resolved")
          ||!local.equals(prior.getString("producer"))||!ticket.equals(prior.getString("permit"))
          ||!p.getString("authority").equals(prior.getString("authority"))
          ||!"READY".equals(prior.getString("escrow"))||prior.getJSONObject("claims").keys().hasNext()
          ||!prior.getJSONArray("items").toString().equals(p.getJSONArray("items").toString()))return;
  var admitted=campaignLedger.players(ticket);
  var payable=campaignLedger.payable(ticket);
  if(payable.isEmpty()||!admitted.contains(local)||!admitted.equals(strings(prior.getJSONArray("players")))
          ||!payable.equals(strings(p.getJSONArray("players"))))return;
  campaignLedger.validateProducer(ticket,local,admitted);
  // Retain only the original local inventory and its admission evidence. No imported choices or awards.
  save(prior.put("players",p.getJSONArray("players")).put("accepted",true).put("courierOnly",true));
 }
 private void rejectRepeatedHull(String sender,String id,ObjectValue row){
  for(String raw:store(ROOT).values()){
   var old=new ObjectValue(raw);
   if(!sender.equals(old.getString("producer"))||old.getString("id").equals(id))continue;
   var previous=old.getJSONArray("items");
   for(int j=0;j<previous.length();j++)
    if(CoopRewardShipCapture.itemKey(row).equals(CoopRewardShipCapture.itemKey(previous.getJSONObject(j))))
     throw new IllegalArgumentException("duplicate recovery round offer");
  }
 }
 private void acceptOffer(ObjectValue offered,String sender){
  campaignLedger.requireReady(offered.getString("permit"));var players=strings(offered.getJSONArray("players"));campaignLedger.validateProducer(offered.getString("permit"),sender,players);
  players=campaignLedger.payable(offered.getString("permit"));
  if(players.isEmpty())return;
  if(!session.localPlayerId().equals(offered.getString("authority"))||!sender.equals(offered.getString("producer"))||!offered.getString("escrow").equals("READY")||CoopMessages.utf8Length(offered.toString())>200000)throw new IllegalArgumentException("reward offer scope");
  if(offered.has("stockDropRead")){
   String source=offered.getString("stockDropRead");
   var original=campaignLedger.permit(source);
   if(!source.equals(offered.getString("permit"))||original==null
       ||!stockCargoPoolId(source).equals(offered.getString("id")))throw new IllegalArgumentException("foreign original loot table result");
   var targets = offered.has("stockDropTargets") ? offered.getJSONArray("stockDropTargets") : new ArrayValue(Set.of(original.getString("target")));
   var uniqueTargets = strings(targets);
   if (uniqueTargets.isEmpty() || uniqueTargets.size() != targets.length()
       || uniqueTargets.size() > CoopEncounterRounds.MAX_SUPPORTING_FLEETS + 1)
    throw new IllegalArgumentException("original fleet loot source roster");
   for (String target : uniqueTargets) {
    String plan = CoopFixedNpcSalvage.plan(original, target);
    if (plan == null || plan.isEmpty()) throw new IllegalArgumentException("unapproved original fleet loot source");
    if (!fixedFleetSalvage.originalSettled(original, target)) return;
   }
  }
  var rows=offered.getJSONArray("items");CoopRewardCampaignLedger.validateItems(rows);
  for(int i=0;i<rows.length();i++){
   var row=rows.getJSONObject(i);
   if(row.has("fixedOwner")&&(!(row.getString("kind").equals("SHIP")||row.getString("kind").equals("REPAIR"))||!players.contains(row.getString("fixedOwner"))))
    throw new IllegalArgumentException("foreign recovery owner");
   if(row.has("salvageRound")){
    var permit=campaignLedger.permit(offered.getString("permit"));
    if(!"SHIP".equals(row.getString("kind")) || row.has("fixedOwner")
       || !row.getString("id").equals("ship-"+row.getString("memberId"))
       || row.getString("salvageRound").isBlank() || !row.getString("salvageRound").equals(permit.getString("battle")))
     throw new IllegalArgumentException("enemy recovery original round");
   }
   if(!row.has("recoveryOrigin")&&!row.has("salvageRound"))continue;
   rejectRepeatedHull(sender,offered.getString("id"),row);
   if(!row.has("recoveryOrigin"))continue;
   if(pool(offered.getString("id"))==null&&row.has("requiredLossLedger")&&!lossDelivery.provesRecovery(row,sender,session.localPlayerId()))throw new IllegalArgumentException("missing original destroyed-member evidence");
   String originPermit=row.has("recoveryPermit")?row.getString("recoveryPermit"):offered.getString("permit");// The admitted roster authenticates the producer. The deployment seal authenticates the owner.
   campaignLedger.validateProducer(originPermit,sender,strings(offered.getJSONArray("players")));
   if(!campaignLedger.payable(originPermit).contains(row.getString("fixedOwner")))
    throw new IllegalArgumentException("missing recovery owner participation");
   var origin=campaignLedger.permit(originPermit);
   if(!row.getString("recoveryOrigin").equals(origin.getString("battle"))||row.has("requiredLossLedger")==sender.equals(row.getString("fixedOwner")))throw new IllegalArgumentException("recovery original round");
  }
  if(offered.has("nativeRemnantTarget")){
   var permit=campaignLedger.permit(offered.getString("permit"));
   String round=offered.getString("nativeRemnantRound"),target=offered.getString("nativeRemnantTarget");
   String expected = offered.has("stockDropRead") ? stockCargoPoolId(offered.getString("permit"))
       : remnantToken(session.localPlayerId(),round,target);
   if(!remnantPermit(permit,target)||!round.equals(permit.getString("battle"))
       ||!expected.equals(offered.getString("id")))
    throw new IllegalArgumentException("foreign stock Remnant salvage offer");
   for(int i=0;i<rows.length();i++)if(!Set.of("CARGO","CREDITS").contains(rows.getJSONObject(i).getString("kind")))
    throw new IllegalArgumentException("invalid stock Remnant cargo");
  }
  String id=offered.getString("id");ObjectValue existing=pool(id);
  if(existing!=null){if(!existing.getString("authority").equals(session.localPlayerId())||!existing.getString("producer").equals(sender)||!existing.getString("permit").equals(offered.getString("permit"))||!existing.getJSONArray("items").toString().equals(rows.toString())||!strings(existing.getJSONArray("players")).equals(players)||existing.has("nativeRemnantTarget")!=offered.has("nativeRemnantTarget"))throw new IllegalArgumentException("reward pool collision");lossDelivery.acceptedRecoveries();publish(existing);confirmCourier(existing,sender);return;}
  ObjectValue p=create(players,rows).put("id",id).put("producer",sender).put("permit",offered.getString("permit")).put("escrow","READY").put("accepted",true);if(offered.has("repairEncounter"))p.put("repairEncounter",offered.getString("repairEncounter"));if(offered.has("nativeRemnantTarget"))p.put("nativeRemnantTarget",offered.getString("nativeRemnantTarget")).put("nativeRemnantRound",offered.getString("nativeRemnantRound"));
  var authorized=campaignLedger.permit(offered.getString("permit"));
  if (authorized.has("battle") && coop.combat.CoopBattleIdentity.isNamespacedId(authorized.getString("battle"))) {
   for(int n=0;n<rows.length();n++) if("REPAIR".equals(rows.getJSONObject(n).getString("kind")))
    p.put("repairEncounter","round:"+authorized.getString("battle"));
  }
  if(authorized.has("seatNames")){
   var names=p.getJSONObject("names");var labels=authorized.getJSONObject("seatNames");
   for(String player:players)if(labels.has(player)&&!labels.getString(player).isBlank())
      names.put(player,labels.getString(player));
  }
  if(offered.has("stockDropRead"))p.put("stockDropRead",offered.getString("stockDropRead"));
  if(offered.has("stockDropTargets"))p.put("stockDropTargets",offered.getJSONArray("stockDropTargets"));
  save(p);lossDelivery.acceptedRecoveries();autoSolo(p);publish(p);confirmCourier(p,sender);
 }
 private boolean assetScope(String sender,ObjectValue body){String poolId=body.getString("pool"),permitId=body.getString("permit");if(!poolId.isEmpty()){var p=pool(poolId);return p!=null&&readyNativePool(p)&&session.localPlayerId().equals(p.getString("authority"))&&strings(p.getJSONArray("players")).contains(sender);}var permit=campaignLedger.permit(permitId);return permit!=null&&session.localPlayerId().equals(permit.getString("authority"))&&strings(permit.getJSONArray("players")).contains(sender);}
 private void validateAssetReceipts(String sender,ArrayValue receipts){
  if(receipts.length()>256)throw new IllegalArgumentException("asset receipt cap");
  for(int i=0;i<receipts.length();i++){String receipt=receipts.getString(i);int separator=receipt.indexOf(':');if(separator<1)throw new IllegalArgumentException("asset receipt id");var p=pool(receipt.substring(0,separator));if(p==null||!readyNativePool(p)||!p.getBoolean("resolved")||!session.localPlayerId().equals(p.getString("authority")))throw new IllegalArgumentException("unknown asset receipt pool");boolean awarded=false;var awards=p.getJSONArray("awards");for(int j=0;j<awards.length();j++){var a=awards.getJSONObject(j);if(sender.equals(a.getString("winner"))&&receipt.substring(separator+1).equals(a.getString("item"))){awarded=true;break;}}if(!awarded)throw new IllegalArgumentException("foreign asset receipt");}
 }
 public void handle(CoopMessages.Message message){
  if(session.sessionId()==null||!session.sessionId().equals(message.sessionId()))return;
  var body=new ObjectValue(CoopMessages.payload(message).requiredString("body"));String action=body.getString("action");
  if(lossDelivery.handle(action,body,message.senderId()))return;
  if(soloMilitary.handle(action,body,message.senderId()))return;
  if(fixedFleetSalvage.handle(action,body,message.senderId()))return;
  if(missions.handle(action,body,message.senderId()))return;
  if(experience.handle(action,body,message.senderId()))return;
  if(bounties.handle(action,body,message.senderId()))return;
  if(host()){
   if(action.equals("OFFER")){acceptOffer(body.getJSONObject("pool"),message.senderId());return;}
   if(action.equals("ASSETS")){if(!assetScope(message.senderId(),body))throw new IllegalArgumentException("unscoped reward assets");validateAssetReceipts(message.senderId(),body.getJSONArray("receipts"));campaignLedger.receiveAssets(message.senderId(),body);return;}
   if(action.equals("SYNC")){campaignLedger.syncPermits(message.senderId(),body.has("permits")?strings(body.getJSONArray("permits")):Set.of());for(String raw:store(ROOT).values()){var p=new ObjectValue(raw);if(readyNativePool(p)&&session.localPlayerId().equals(p.getString("authority"))&&strings(p.getJSONArray("players")).contains(message.senderId())
       &&(!p.getBoolean("resolved")||!strings(p.getJSONArray("acks")).contains(message.senderId())))send(message.senderId(),new ObjectValue().put("action","STATE").put("pool",p));}return;}
   String observedPool;ObjectValue p=pool(observedPool=body.getString("id"));if(p==null||!readyNativePool(p)||!session.localPlayerId().equals(p.getString("authority"))||!strings(p.getJSONArray("players")).contains(message.senderId()))return;
   if(action.equals("ACK")){
    // The result ACK is meaningful only for the committed award. In particular
    // it must never silence a disconnected participant's original choice.
    if(!p.getBoolean("resolved") || !campaignLedger.currentAward(p))return;
    Set<String> ack=strings(p.getJSONArray("acks"));
    String ackPlayer;
    if(ack.add(ackPlayer=message.senderId())){p.put("acks",array(ack));save(p);
        coop.presence.Flight.log("REWARD","POOL_ACK","WRITE","OK","POOL_ONLY",observedPool,"",ackPlayer,"");
    } else coop.presence.Flight.log("REWARD","POOL_ACK","CHECK","SKIP","DUPLICATE",observedPool,"",ackPlayer,"");
    return;
   }
   if(!action.equals("CLAIM")||!p.getString("escrow").equals("READY"))return;
   claim(p,message.senderId(),strings(body.getJSONArray("items")));publish(p);
  }else{
   if(!session.remotePlayerId().equals(message.senderId()))return;
   if(action.equals("PERMIT")){
    var permit=body.getJSONObject("permit");
    String id=permit.getString("id");
    var prev=campaignLedger.permit(id);
    campaignLedger.receivePermit(permit);
    if(permit.has("settlementReady")&&permit.getBoolean("settlementReady")
       && (prev==null || !prev.has("settlementReady") || !prev.getBoolean("settlementReady")))resumeDrafts(id);
    return;
   }
   if(action.equals("NPC_EXTRA_SALVAGE_SOURCE")){campaignLedger.receiveStockWing(body);return;}
   if(action.equals("ASSET_ACK")){campaignLedger.acknowledgeAssets(body);return;}
   if(!action.equals("STATE"))return;
   ObjectValue p=body.getJSONObject("pool");if(!readyNativePool(p)||!campaignLedger.currentAward(p))return;if(!message.senderId().equals(p.getString("authority")))return;
   if(!strings(p.getJSONArray("players")).contains(session.localPlayerId())){retireCourierDraft(p);return;}
   if(p.toString().length()>512000||p.getJSONArray("items").length()>256)throw new IllegalArgumentException("reward state cap");
   ObjectValue prior=pool(p.getString("id"));
   if(prior!=null && !readyNativePool(prior)){
    CoopLog.warn(getClass(),"Coop original escrow debit unconfirmed, retaining local pool="+p.getString("id"));
    return;
   }
   // A producer may have escrowed the original admitted roster before the host returned the seal.
   // Normalize only its own unaccepted, unclaimed draft with exactly the same inventory.
   if(prior!=null && prior.has("accepted") && !prior.getBoolean("accepted") && !prior.getBoolean("resolved")
           && prior.getString("producer").equals(session.localPlayerId())
           && prior.getString("permit").equals(p.getString("permit")) && !p.getString("permit").isEmpty()
           && !prior.getJSONObject("claims").keys().hasNext()
           && prior.getJSONArray("items").toString().equals(p.getJSONArray("items").toString())
           && campaignLedger.players(p.getString("permit")).equals(strings(prior.getJSONArray("players")))
           && campaignLedger.payable(p.getString("permit")).equals(strings(p.getJSONArray("players"))))
       prior.put("players",p.getJSONArray("players"));
   if(prior!=null && !prior.getJSONArray("items").toString().equals(p.getJSONArray("items").toString())){
    // Keep the prior sealed inventory and pending selection. Do not ACK an
    // unrelated grant just because the pool id and player list happen to match.
    CoopLog.warn(getClass(),"Coop conflicting escrow inventory ignored pool="+p.getString("id"));
    return;
   }
   if(CoopRewardPoolSettlement.staleState(prior,p)){
    CoopLog.info(CoopSharedRewardService.class,"Coop reward stale state ignored pool="+p.getString("id"));
    if(hasSeenResult(prior))send("",new ObjectValue().put("action","ACK").put("id",p.getString("id")));
    return;
   }
   // Preserve the original local choice across a failed state write or restart.
   seal(ROOT,p.getString("id"),p.toString());
   if(p.getJSONObject("claims").has(session.localPlayerId())){pendingClaims.remove(p.getString("id"));store(PENDING).remove(pendingKey(p.getString("id")));forgetDraft(p.getString("id"));}
   remote.put(p.getString("id"),p);if(remote.size()>256)throw new IllegalStateException("reward remote journal cap");deliver(p);ackSolo(p);if(hasSeenResult(p))send("",new ObjectValue().put("action","ACK").put("id",p.getString("id")));

  }
 }
 private void ackSolo(ObjectValue p){
  if(host()||inCombat()||(p.getJSONArray("players").length()!=1&&!(p.has("automatic")&&p.getBoolean("automatic")))
      ||!p.getBoolean("resolved")||outstandingLocalAwards(p)>0)return;
  store(RECEIPTS).put("seen:"+p.getString("id"),"YES");
 }
 private boolean hasSeenResult(ObjectValue p){
  return p.getBoolean("resolved")&&"YES".equals(receiptValue("seen:"+p.getString("id")))&&outstandingLocalAwards(p)==0;
 }
 private int outstandingLocalAwards(ObjectValue p){
  if(!p.getBoolean("resolved"))return 0;
  String prefix=p.getString("id")+":";
  int outstanding=0;
  var awards=p.getJSONArray("awards");
  for(int i=0;i<awards.length();i++){
   var award=awards.getJSONObject(i);
   if(session.localPlayerId().equals(award.getString("winner"))
       &&!completedReceipt(receiptValue(prefix+award.getString("item"))))outstanding++;
  }
  return outstanding;
 }
 private void claim(ObjectValue pool, String player, Set<String> wanted) {
  Set<String> players = strings(pool.getJSONArray("players"));
  if (!campaignLedger.currentAward(pool)||!players.contains(player)) throw new IllegalArgumentException("nonparticipant claim");
  if (!itemIds(selectable(pool, player)).containsAll(wanted))
   throw new IllegalArgumentException("foreign or unknown recovery/reward selection");
  if (pool.getBoolean("resolved")) {
   if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","POOL_CLAIM","CHECK","SKIP","ALREADY_RESOLVED","","",player,"","entity",coop.presence.Flight.ref(pool));return;}
  var model = CoopRewardPoolSettlement.resume(players, pool);
  boolean first = model.submit(player, wanted);
  pool.getJSONObject("claims").put(player, array(wanted));
  if(coop.presence.Flight.on()) coop.presence.Flight.log("REWARD","POOL_CLAIM","WRITE","INFO",first?"FIRST":"EXISTING","","",player,"","entity",coop.presence.Flight.ref(pool),"count",wanted.size());
  // The final choice and its outcome must survive in the same pool image.
  // Otherwise a restart can strand all choices with no result to resend.
  if (!model.ready()) {
   String pendingPool;seal(ROOT,pendingPool=pool.getString("id"),pool.toString());
   if(coop.presence.Flight.on()) coop.presence.Flight.log("REWARD","POOL_WAIT","WRITE","INFO","OTHER_CHOICES",pendingPool,"",player,"","entity",coop.presence.Flight.ref(pool));
   if (first) CoopLog.info(CoopSharedRewardService.class, "Coop reward choice sealed pool=" + pool.getString("id")
           + " player=" + player + " count=" + wanted.size() + " items=" + wanted);
   return;
  }

  var awards = CoopRewardPoolSettlement.awards(pool, model, new java.security.SecureRandom()::nextInt);
  // The first resolution cannot inherit any pre-result ACK from an old save.
  var acknowledged = Set.of(session.localPlayerId());
  pool.put("awards", awards).put("resolved", true).put("acks", array(acknowledged));
  String claimedPool;seal(ROOT,claimedPool=pool.getString("id"),pool.toString());
  if(coop.presence.Flight.on()) coop.presence.Flight.log("REWARD","POOL_RESOLVE","WRITE","INFO","AUTHORITY_SEALED",claimedPool,"",player,"","entity",coop.presence.Flight.ref(pool));
  if (first) CoopLog.info(CoopSharedRewardService.class,"Coop reward choice sealed pool="+pool.getString("id")
          +" player="+player+" count="+wanted.size()+" items="+wanted);
  for (int i = 0; i < awards.length(); i++) {
   var award = awards.getJSONObject(i);String awardItem,awardWinner;
   CoopLog.info(CoopSharedRewardService.class, "Coop reward resolved pool=" + pool.getString("id")
           + " item=" + (awardItem=award.getString("item")) + " winner=" + (awardWinner=award.getString("winner"))
           + " finalRolls=" + award.getJSONObject("rolls"));
   if(coop.presence.Flight.on()) coop.presence.Flight.log("REWARD","POOL_AWARD","READ","INFO","ASSIGNED_ONLY",claimedPool+":"+awardItem,"",awardWinner,"","pool",coop.presence.Flight.hash("pool",claimedPool));
  }
  deliver(pool);
 }
 private final Map<String,String> repairWait=new HashMap<>();
 private void waitRepair(String receipt,String reason){
  if(!reason.equals(repairWait.put(receipt,reason)))
   CoopLog.info(getClass(),"Coop repair waiting cause="+reason+" item="+CoopCrGuard.hash(receipt).substring(0,12));
 }
 private void deliver(ObjectValue p){if(!readyNativePool(p)||!campaignLedger.currentAward(p)||inCombat()||!p.getBoolean("resolved"))return;
  String seen="seen:"+p.getString("id");
  // Earlier saves could acknowledge a contested award before the asset landed.
  if("YES".equals(receiptValue(seen))&&outstandingLocalAwards(p)>0)store(RECEIPTS).remove(seen);
  var permit=p.has("permit")?campaignLedger.permit(p.getString("permit")):null;
  if(permit!=null&&permit.has("battle")&&!permit.getString("battle").isEmpty()&&!session.localPlayerId().equals(p.getString("producer"))&&!lossReady.test("shared:"+permit.getString("battle")+":"+session.localPlayerId()))return;
  if(!strings(p.getJSONArray("players")).contains(session.localPlayerId()))return;
  ArrayValue awards=p.getJSONArray("awards");
  for(int i=0;i<awards.length();i++){var a=awards.getJSONObject(i);if(!a.getString("winner").equals(session.localPlayerId()))continue;
   String receipt=p.getString("id")+":"+a.getString("item");Map<String,String> ledger=store(RECEIPTS);
   ObjectValue row=null;ArrayValue items=p.getJSONArray("items");for(int k=0;k<items.length();k++)if(items.getJSONObject(k).getString("id").equals(a.getString("item")))row=items.getJSONObject(k);
   if(row==null)throw new IllegalStateException("missing awarded asset");
   if(row.has("requiredLossLedger")&&!durableLossReady.test(row.getString("requiredLossLedger"))){
    traceAward("CHANGE",receipt,p,row,"HOLD","DURABLE_LOSS");continue;}
   boolean repair="REPAIR".equals(row.getString("kind")),ownerShip=ownerRecovery(row);
   String prior=ledger.get(receipt);if("APPLIED".equals(prior)){traceAward("CHANGE",receipt,p,row,"SKIP","ALREADY_PAID");continue;}
   var existing=ownerShip?localMember(row.getString("memberId")):null;
   if(prior!=null&&!(repair&&"APPLYING".equals(prior))&&!(ownerShip&&"APPLYING".equals(prior)&&existing!=null)){traceAward("CHANGE",receipt,p,row,"HOLD","PRIOR_RECEIPT");continue;}
   if((repair||ownerShip)&&repairClock.getAsLong()<repairRetryAt.getOrDefault(receipt,0L)){traceAward("CHANGE",receipt,p,row,"HOLD","RETRY_DELAY");continue;}
   // A rejoining owner need not have the producer's permit ledger. The original
   // round in the host-issued repair scope still identifies the required loss.
   if(repair && p.has("repairEncounter") && !session.localPlayerId().equals(p.getString("producer"))){
    String scope=p.getString("repairEncounter");
    if(scope.startsWith("round:") && coop.combat.CoopBattleIdentity.isNamespacedId(scope.substring(6))
            && !lossReady.test("shared:"+scope.substring(6)+":"+session.localPlayerId())){
       traceAward("CHANGE",receipt,p,row,"HOLD","LOSS");
        waitRepair(receipt,"LOSS");continue;
    }
   }
   if(repair && Global.getSector()!=null && !CoopCrGuard.allowsRepair(
           Global.getSector().getPersistentData(),session.localPlayerId(),row.getString("memberId"))){
       traceAward("CHANGE",receipt,p,row,"HOLD","CR");
        waitRepair(receipt,"CR");continue;
   }
   if(repair && !"EXECUTION".equals(repairWait.get(receipt)))repairWait.remove(receipt);
   if(repair){
    // A rescue ship can reuse even the same member id and hull type.
    // Resolve the original owner's exact casualty before looking up a live hull.
    var sector=Global.getSector();
    if(sector!=null && sector.getPlayerFleet()!=null && sector.getPlayerFleet().getFleetData()!=null
       && sector.getPlayerFleet().getFleetData().getMembersListCopy()!=null && row.has("fixedOwner")
       && session.localPlayerId().equals(row.getString("fixedOwner")) && p.has("repairEncounter")
       && confirmedLoss(sector.getPersistentData(),session.localPlayerId(),p.getString("repairEncounter"),
          p.getString("producer"),row.getString("memberId"))){
      if(prior!=null){traceAward("CHANGE",receipt,p,row,"HOLD","POSSIBLE_WRITE");continue;} // uncertain write remains pending, never repair its replacement
      seal(RECEIPTS,receipt,"LOST_HULL");repairRetryAt.remove(receipt);
      traceAward("WRITE",receipt,p,row,"SKIP","LOST_HULL");
      CoopLog.info(getClass(),"Coop repair retired with destroyed member proof receipt="+receipt);
      continue;
    }
    if(!repairAvailable(row)){traceAward("CHANGE",receipt,p,row,"HOLD","NOT_AVAILABLE");continue;}
   }
   traceAward("BEFORE",receipt,p,row,"INFO","AWARD_PENDING");
        try {seal(RECEIPTS,receipt,"APPLYING");}
   catch(RewardWriteFailure failed){
    traceAward("CATCH",receipt,p,row,"HOLD","NO_MUTATION");coop.presence.Flight.caught("AWARD_PREPARE","HELD",failed);
    CoopLog.warn(getClass(),"Coop award deferred before mutation receipt="+receipt,failed);
    continue;
   }
   if(repair||ownerShip)CoopBattleAssetAudit.repair(session,p,row,receipt,"BEFORE");
   try{var applied=apply(row,!ownerShip||prior==null&&existing==null,receipt);
    if(repair||ownerShip)CoopBattleAssetAudit.repair(session,p,row,receipt,applied==ApplyResult.APPLIED?"AFTER":"DEFERRED");
    if(applied!=ApplyResult.APPLIED){traceAward("RETURN",receipt,p,row,"HOLD",applied.name());if(repair)waitRepair(receipt,"EXECUTION");if(applied==ApplyResult.RETRY_PREPARATION)ledger.remove(receipt);repairRetryAt.put(receipt,repairClock.getAsLong()+1000);continue;}seal(RECEIPTS,receipt,"APPLIED");traceAward("WRITE",receipt,p,row,"OK","APPLIED");repairWait.remove(receipt);repairRetryAt.remove(receipt);campaignLedger.applied(p.getString("id"),p.has("permit")?p.getString("permit"):"",receipt);if(repair||ownerShip)CoopLog.info(CoopSharedRewardService.class,"Coop owner repair applied readback pool="+p.getString("id")+" player="+session.localPlayerId()+" receipt="+receipt+" "+repairReadback(row.getString("memberId")));assetsChanged.run();CoopLog.info(CoopSharedRewardService.class,"Coop reward applied pool="+p.getString("id")+" item="+a.getString("item")+" player="+session.localPlayerId());}
   catch(RuntimeException|LinkageError ex){traceAward("CATCH",receipt,p,row,"UNKNOWN","DELIVERY_UNKNOWN");coop.presence.Flight.caught("AWARD_DELIVERY","PRESERVED",ex);CoopLog.warn(CoopSharedRewardService.class,"Coop reward delivery uncertain; preserve save and receipt="+receipt,ex);}
  }
 }
 static boolean confirmedLoss(Map<String,Object> data,String owner,String scope,String producer,String member) {
  if(scope==null||!scope.startsWith("round:")||member==null||member.isBlank()||owner.equals(producer))return false;
  String round=scope.substring(6),id="shared:"+round+":"+owner;
  if(!coop.combat.CoopBattleIdentity.isNamespacedId(round)||!Boolean.TRUE.equals(data.get("coop.appliedSharedLoss:"+id))
      ||!(data.get("coop.confirmedHullLoss:"+id) instanceof String raw))return false;
  var msg=coop.net.CoopJson.parseObject(raw);
  if(!id.equals(msg.get("ledgerId"))||!producer.equals(msg.get("pilotPlayerId"))||!owner.equals(msg.get("ownerPlayerId")))return false;
  var ids=new HashSet<String>();boolean found=false;
  for(var key:List.of("destroyed","survivors")){
   if(!(msg.get(key) instanceof String list))return false;
   if(!list.isEmpty())for(String line:list.split("\n",-1)){
    var cells=coop.campaign.CoopDelimited.split(line);
    if(cells.size()!=(key.equals("destroyed")?1:3)||cells.get(0).isBlank()||!ids.add(cells.get(0)))return false;
    if(key.equals("destroyed")&&cells.get(0).equals(member))found=true;
   }
  }
  return found;
 }
 private static boolean completedReceipt(String status){return "APPLIED".equals(status)||"LOST_HULL".equals(status);}
 private static boolean survivingRepairMember(FleetMemberAPI member){
  if(member==null||member.isFighterWing()||member.isStation()||member.getStatus()==null)return false;
  var status=member.getStatus();float root=status.getNumStatuses()>0?status.getHullFraction(0):status.getHullFraction();
  // getHullFraction() averages parent and modules. A dead parent with live
  // modules belongs to native casualty recovery, never the surviving-hull pool.
  return Float.isFinite(root)&&root>.001f;
 }
 private static boolean repairAvailable(ObjectValue row){var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();if(fleet==null||fleet.getFleetData()==null)return false;var members=fleet.getFleetData().getMembersListCopy();return members!=null&&members.stream().anyMatch(m->survivingRepairMember(m)&&row.getString("memberId").equals(m.getId()));}
 private boolean ownerRecovery(ObjectValue row){return "SHIP".equals(row.getString("kind"))&&recoveryChoice(row)&&session.localPlayerId().equals(row.getString("fixedOwner"));}
 private static FleetMemberAPI localMember(String id){var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();if(fleet==null||fleet.getFleetData()==null)return null;var members=fleet.getFleetData().getMembersListCopy();if(members!=null)for(var member:members)if(member!=null&&id.equals(member.getId()))return member;return null;}
 private static String repairReadback(String memberId){try{return CoopSelectedShipRepair.readback(localMember(memberId));}catch(RuntimeException|LinkageError ex){return "member="+memberId+" readback=unavailable reason="+ex.getClass().getSimpleName();}}
 private static boolean repairSelected(FleetMemberAPI member,String observation,String shipId){var result=CoopSelectedShipRepair.restore(member,observation,shipId);CoopLog.info(CoopSharedRewardService.class,"Coop selected owner repair complete="+result.complete()+" reason="+result.reason()+" "+CoopSelectedShipRepair.readback(member));return result.complete();}
 private enum ApplyResult{APPLIED,RETRY_PREPARATION,RETRY_EXISTING}
 private static double stackAmount(CargoAPI cargo,CargoAPI.CargoItemType type,Object expected) {
  double total=0;
  for(var stack:cargo.getStacksCopy()){
   if(stack.getType()!=type)continue;
   Object data=stack.getData();
   boolean matches=expected instanceof SpecialItemData a
      ? data instanceof SpecialItemData b && Objects.equals(a.getId(),b.getId())
         && Objects.toString(a.getData(),"").equals(Objects.toString(b.getData(),""))
      : expected.equals(data);
   if(matches)total+=stack.getSize();
  }
  return total;
 }
 // RC8 stores balances as floats. A successful API call can silently add
 // a different whole amount at a large balance. Defer before mutation until
 // the original award can be represented, never change the award to fit.
 private static boolean representableChange(double before,float amount){
  float target=(float)(before+amount);
  double actual=(double)target-before;
  return Float.isFinite(target) && actual*amount>0
      && Math.abs(actual-amount)<0.5
      && (amount!=Math.rint(amount)||before!=Math.rint(before)||actual==amount);
 }
 private static void verifyIncrease(double before,double after,float amount) {
  if(!Float.isFinite(amount) || !Float.isFinite((float)after) || amount<=0 || after<=before
          || (float)after!=(float)(before+amount))throw new IllegalStateException("奖励实收与原单不符，保留待核凭据");
 }
 private static boolean uniqueOriginal(CampaignFleetAPI fleet,ObjectValue row,FleetMemberAPI candidate) {
  String id=row.getString("memberId");
  var same=fleet.getFleetData().getMembersListCopy().stream().filter(m->id.equals(m.getId())).toList();
  return same.size()==1 && same.get(0)==candidate && (!row.has("hull") || candidate.getHullSpec()!=null
          && row.getString("hull").equals(candidate.getHullSpec().getHullId()));
 }
 private ApplyResult apply(ObjectValue row,boolean allowOwnerCreate){return apply(row,allowOwnerCreate,"");}
 private ApplyResult apply(ObjectValue row,boolean allowOwnerCreate,String observation){var fleet=Global.getSector().getPlayerFleet();var cargo=fleet.getCargo();switch(row.getString("kind")){
  case "CARGO" ->{
   Object data=row.has("specialData")?new SpecialItemData(row.getString("data"),row.getString("specialData")):row.getString("data");
   var type=CargoAPI.CargoItemType.valueOf(row.getString("type"));
   float amount=(float)row.getDouble("quantity");
   if(!Float.isFinite(amount)||amount<=0)throw new IllegalArgumentException("invalid reward quantity");
   double before=stackAmount(cargo,type,data);
   if(!representableChange(before,amount))return ApplyResult.RETRY_PREPARATION;
   Object transfer=data instanceof SpecialItemData key?new SpecialItemData(key.getId(),key.getData()):data;
   cargo.addItems(type,transfer,amount);
   double actual=stackAmount(fleet.getCargo(),type,data);
   if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","STACK_READBACK","READBACK","INFO","AWARD_QUANTITY",observation,"","","","before",before,"after",actual,"amount",amount,"unit","COUNT");
   verifyIncrease(before,actual,amount);
  }
  case "CREDITS" -> {
   float amount=(float)row.getDouble("quantity");
   if(!Float.isFinite(amount)||amount<=0)throw new IllegalArgumentException("invalid credit award");
   float before=cargo.getCredits().get();
   if(!representableChange(before,amount))return ApplyResult.RETRY_PREPARATION;
   cargo.getCredits().add(amount);
   float actual=fleet.getCargo().getCredits().get();
   if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","CREDIT_READBACK","READBACK","INFO","AWARD_QUANTITY",observation,"","","","before",before,"after",actual,"amount",amount,"unit","CREDITS");
   verifyIncrease(before,actual,amount);
  }
  case "REPAIR" -> {String id=row.getString("memberId");
   for(var member:fleet.getFleetData().getMembersListCopy())if(id.equals(member.getId())){
    if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","REPAIR_OWNER_MATCH","READ","INFO","LOCAL_LOOKUP",observation,"","",id,"member",coop.presence.Flight.ref(member));
    if(!uniqueOriginal(fleet,row,member)||!survivingRepairMember(member)||!repairSelected(member,observation,id))return ApplyResult.RETRY_PREPARATION;
    fleet.getFleetData().setSyncNeeded();return coop.presence.Flight.check("REWARD","REPAIR_VERIFY","OWNER_READY",observation,"","",id,localMember(id)==member&&!CoopSelectedShipRepair.needsReadiness(member))?ApplyResult.APPLIED:ApplyResult.RETRY_PREPARATION;
   }
   CoopLog.info(CoopSharedRewardService.class,"Coop repair skipped: original hull no longer present member="+id);
   return ApplyResult.RETRY_PREPARATION;
  }
  case "SHIP" -> {String id=row.getString("memberId");boolean owner=ownerRecovery(row);for(var m:fleet.getFleetData().getMembersListCopy())if(id.equals(m.getId())){
    // Replayed grants already have a receipt. A pre-existing id alone cannot
    // establish delivery of a different salvaged hull.
    if(!owner)throw new IllegalStateException("回收舰号与在册舰冲突，原舰未动");
    if(!uniqueOriginal(fleet,row,m)||!repairSelected(m,observation,id))return ApplyResult.RETRY_EXISTING;
    fleet.getFleetData().setSyncNeeded();return ApplyResult.APPLIED;}
   if(owner&&!allowOwnerCreate)return ApplyResult.RETRY_EXISTING;
   FleetMemberAPI member;
   if(owner){try{member=prepareShip(row,true);if(!repairSelected(member,observation,id))return ApplyResult.RETRY_PREPARATION;}catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopSharedRewardService.class,"Coop owner recovery preparation incomplete; inventory unchanged and safe retry retained",ex);return ApplyResult.RETRY_PREPARATION;}}
   else member=prepareShip(row,false);
   if(owner){var appeared=localMember(id);if(appeared!=null)return uniqueOriginal(fleet,row,appeared)&&repairSelected(appeared,observation,id)?ApplyResult.APPLIED:ApplyResult.RETRY_EXISTING;}
   // An add can mutate and then throw. Leave APPLYING in that case: only a
   // present exact member may be reconciled, never mint an absent uncertain add.
   if(!id.equals(member.getId()))throw new IllegalStateException("回收舰号写入失败");
   fleet.getFleetData().addFleetMember(member);
   fleet.getFleetData().setSyncNeeded();
   if(!uniqueOriginal(fleet,row,member))throw new IllegalStateException("回收舰未唯一入册，保留待核凭据");
   if(owner&&CoopSelectedShipRepair.needsReadiness(member))return ApplyResult.RETRY_EXISTING;
  }
  default -> throw new IllegalArgumentException("unknown reward kind");
 }return ApplyResult.APPLIED;}
 private static FleetMemberAPI prepareShip(ObjectValue row,boolean owner){String id=row.getString("memberId");var variant=Global.getSettings().createEmptyVariant("coop_reward_"+id,Global.getSettings().getHullSpec(row.getString("hull")));var member=Global.getFactory().createFleetMember(FleetMemberType.SHIP,variant);member.setId(id);member.setShipName(row.getString("shipName"));CoopShipLoadout.apply(member,row.getString("fit"));for(String mod:strings(row.getJSONArray("smods")))member.getVariant().addPermaMod(mod,true);if(!owner)member.getStatus().setHullFraction((float)row.getDouble("hp"));member.getRepairTracker().setCR((float)row.getDouble(owner&&row.has("baseCr")?"baseCr":"cr"));return member;}
 private String pendingKey(String id){return session.remotePlayerId()+":"+session.localPlayerId()+":"+id;}
 private void restorePending(){if(host())return;for(String raw:store(PENDING).values()){var row=new ObjectValue(raw);if(session.remotePlayerId().equals(row.getString("authority"))&&session.localPlayerId().equals(row.getString("player")))pendingClaims.putIfAbsent(row.getString("id"),strings(row.getJSONArray("items")));}}
 /** Seals local intent before sending, so process restart cannot silently abandon a selection. */
 public void submitChoice(String id,Set<String> wanted){
  ObjectValue p=pool(id);if(p==null||!p.getString("escrow").equals("READY")||p.getBoolean("resolved"))throw new IllegalArgumentException("reward pool unavailable");
  if(host()){if(!session.localPlayerId().equals(p.getString("authority")))throw new IllegalArgumentException("foreign reward authority");claim(p,session.localPlayerId(),wanted);forgetDraft(id);publish(p);return;}
  if(!session.remotePlayerId().equals(p.getString("authority"))||!strings(p.getJSONArray("players")).contains(session.localPlayerId()))throw new IllegalArgumentException("foreign reward pool");
  if(!itemIds(selectable(p,session.localPlayerId())).containsAll(wanted))throw new IllegalArgumentException("unknown reward item");
  if(p.getJSONObject("claims").has(session.localPlayerId())){if(!strings(p.getJSONObject("claims").getJSONArray(session.localPlayerId())).equals(wanted))throw new IllegalStateException("claim already sealed");return;}
  restorePending();Set<String> chosen=Set.copyOf(wanted),prior=pendingClaims.get(id);if(prior!=null&&!prior.equals(chosen))throw new IllegalStateException("claim already sealed");
  seal(PENDING,pendingKey(id),new ObjectValue().put("id",id).put("authority",session.remotePlayerId()).put("player",session.localPlayerId()).put("items",array(chosen)).toString());pendingClaims.put(id,chosen);forgetDraft(id);
  if(prior==null)CoopLog.info(CoopSharedRewardService.class,"Coop reward choice sent pool="+id+" player="+session.localPlayerId()+" count="+chosen.size()+" items="+chosen);
  send("",new ObjectValue().put("action","CLAIM").put("id",id).put("items",array(chosen)));
 }
 public void observeNativeBountyVictory(BattleAPI battle,Set<String> players){bounties.observeNativeVictory(battle,players);}
 public void observeNativeBountyVictory(BattleAPI battle,com.fs.starfarer.api.combat.EngagementResultAPI result,Set<String> players){
  bounties.observeNativeVictory(battle,result,players);
 }
 public void sealDelegatedBountyTarget(String battle,String authority,String target){
  bounties.sealDelegatedTarget(battle,authority,target);
 }
 public void recordDelegatedBountyCasualties(String battle,String authority,String target,Set<String> members){
  bounties.recordDelegatedCasualties(battle,authority,target,members);
 }
 public void recordDelegatedBountyDefeat(String battle,String authority,String target){
  bounties.recordDelegatedDefeat(battle,authority,target);
 }
 public void settleDelegatedBountyDefeat(String battle,String authority,String target){
  bounties.settleDelegatedDefeat(battle,authority,target);
 }
 public void reconciledBounty(coop.combat.CoopBattleResult result){
  var sector=Global.getSector();
  if(sector!=null){
   var round=coop.career.CoopEncounterRounds.get(sector.getPersistentData(),result.battleId());
   // Committed delegated rounds use their earlier native casualty proof, not an absent world entity.
   if(round!=null&&!round.authority().equals(session.localPlayerId()))return;
  }
  var allowed=campaignLedger.authorizedBountyTargets(result);
  var destroyed=result.destroyedFleetIds().stream().filter(allowed::contains).toList();
  if(!destroyed.isEmpty())bounties.reconciled(new coop.combat.CoopBattleResult(result.battleId(),result.engagingPlayerId(),
      result.outcome(),result.engagingFleetSize(),destroyed,List.of()),target->campaignLedger.bountyRoster(result,target));
 }
 /** Local index into the existing escrow journal. The same native delivery and receipt handle the click. */
 public record PendingPool(String id,String label,String status,String round) {
  public PendingPool(String id,String label,String status){this(id,label,status,"");}
 }
 private String requestedPool="";
 private List<ObjectValue> localPools(){
  var byId=new LinkedHashMap<String,ObjectValue>();
  String authority=host()?session.localPlayerId():session.remotePlayerId();
  Object saved=Global.getSector().getPersistentData().get(ROOT);
  var rows=saved instanceof Map<?,?> map?map.values():List.of();
  for(Object raw:rows){
   var p=new ObjectValue((String)raw);
   if(Objects.equals(authority,p.getString("authority")))byId.put(p.getString("id"),p);
  }
  // Only expose durable pools. The UI cache cannot overrule a debit fence
  // restored from another snapshot or an interrupted source-side transfer.
  byId.values().removeIf(p->!readyNativePool(p));
  var list=new ArrayList<>(byId.values());
  list.sort(Comparator.comparingInt(p->p.getString("id").equals(requestedPool)?0:1));
  return list;
 }
 // The caller has already filtered the pool to this player's selectable items.
 private static String pendingChoiceLabel(ArrayValue items){
  boolean repair=false,rescue=false,enemy=false,loot=false;
  for(int i=0;i<items.length();i++){
   var item=items.getJSONObject(i);
   String kind=item.getString("kind");
   boolean personal=recoveryChoice(item);
   if(personal&&"REPAIR".equals(kind))repair=true;
   else if(personal&&"SHIP".equals(kind))rescue=true;
   else if("SHIP".equals(kind))enemy=true;
   else loot=true;
  }
  if(!repair&&!rescue)return "选择战后回收或战利品";
  String action=repair?(rescue?"维修与抢救":"维修"):"抢救";
  return "选择本人舰船"+action+(enemy?"、敌舰回收":"")+(loot?"、战利品":"");
 }
 public List<PendingPool> pendingPools(){
  if(uiClosed||Global.getSector()==null||session.localPlayerId()==null)return List.of();
  String player=session.localPlayerId();var list=new ArrayList<PendingPool>();
  for(var p:localPools()){
   String id=p.getString("id");
   if(!"READY".equals(p.getString("escrow"))||p.has("automatic")&&p.getBoolean("automatic")||
        p.has("accepted")&&!p.getBoolean("accepted")||!strings(p.getJSONArray("players")).contains(player)
        ||hasSeenResult(p))continue;
   boolean resolved=p.getBoolean("resolved");
   if(!resolved && (p.getJSONObject("claims").has(player)||pendingClaims.containsKey(id)))continue;
   var items=selectable(p,player);if(items.length()==0)continue;
   String label=displayItem(items.getJSONObject(0));
   if(items.length()>1)label+=" 等 "+items.length()+" 项";
   String status=resolved?(outstandingLocalAwards(p)>0?"查看到账状态":"查看分配结果"):pendingChoiceLabel(items);
   var permit=p.has("permit")?campaignLedger.permit(p.getString("permit")):null;
   String round=p.has("nativeRemnantRound")?p.getString("nativeRemnantRound"):permit!=null&&permit.has("battle")?permit.getString("battle"):"";
   list.add(new PendingPool(id,label,status,round));
  }
  return List.copyOf(list);
 }
 public boolean requestPendingPool(String id){
  if(pendingPools().stream().noneMatch(p->p.id().equals(id)))return false;
  requestedPool=id;snooze.remove(id);return true;
 }
 public void tick(){refreshUiScope();if(uiClosed||Global.getSector()==null||!service.isConnected()||session.sessionId()==null||session.localPlayerId()==null)return;retryNativeOrigin();lossDelivery.tick();long now=repairClock.getAsLong();finishNativeRewards();restorePending();campaignLedger.tick();bounties.tick();experience.tick();missions.tick();soloMilitary.tick(now);fixedFleetSalvage.tick(now);
  if(now>=nextSync){nextSync=now+5000;
   String authority=host()?session.localPlayerId():session.remotePlayerId();
   for(String raw:List.copyOf(store(ROOT).values())){var p=new ObjectValue(raw);if(p.has("nativeRemnantTarget")&&"STAGED".equals(p.getString("escrow"))&&session.localPlayerId().equals(p.getString("producer"))&&Objects.equals(authority,p.getString("authority")))admitRemnantSalvage(p,campaignLedger.permit(p.getString("permit")));}
   if(host()){for(String raw:store(ROOT).values()){var p=new ObjectValue(raw);if(session.localPlayerId().equals(p.getString("authority"))&&"READY".equals(p.getString("escrow")))autoSolo(p);if(!p.getBoolean("resolved")||!strings(p.getJSONArray("acks")).containsAll(strings(p.getJSONArray("players"))) )publish(p,true);}}else{send("",new ObjectValue().put("action","SYNC").put("permits",array(campaignLedger.knownPermits())));for(String raw:store(ROOT).values()){var p=new ObjectValue(raw);if(p.has("producer")&&session.localPlayerId().equals(p.getString("producer"))&&session.remotePlayerId().equals(p.getString("authority"))&&!p.getBoolean("accepted")&&p.getString("escrow").equals("READY"))ready(p);}for(var e:pendingClaims.entrySet())send("",new ObjectValue().put("action","CLAIM").put("id",e.getKey()).put("items",array(e.getValue())));}}
  Collection<ObjectValue> pools=localPools();if(!host())for(var p:pools)remote.putIfAbsent(p.getString("id"),p);
  if(inCombat())return;for(ObjectValue p:pools)if(!host()||session.localPlayerId().equals(p.getString("authority"))){deliver(p);ackSolo(p);ackDiscarded(p);}
  var ui=Global.getSector().getCampaignUI();if(ui==null)return;
  if(activeDialog!=null&&!activeDialog.visible()){activeDialog.closed=true;activeDialog=null;showing="";}
  for(ObjectValue p:pools){if(p.has("automatic")&&p.getBoolean("automatic"))continue;if(p.has("accepted")&&!p.getBoolean("accepted"))continue;if(!strings(p.getJSONArray("players")).contains(session.localPlayerId())||p.getJSONArray("players").length()==1&&!hasRecoveryChoice(p))continue;if(hasRecoveryChoice(p)&&selectable(p,session.localPlayerId()).length()==0)continue;if(host()&&!session.localPlayerId().equals(p.getString("authority")))continue;String id=p.getString("id");if(snooze.getOrDefault(id,0L)==Long.MAX_VALUE && p.getBoolean("resolved") && outstandingLocalAwards(p)==0)
    snooze.remove(id);
   if(hasSeenResult(p)||now<snooze.getOrDefault(id,0L)||!p.getString("escrow").equals("READY"))continue;
   if(!showing.isEmpty())return;
   // Closing a sealed choice is not a missing vote. Wait in the background until
   // everyone decides; only the final result needs another notification.
   if(!p.getBoolean("resolved")&&(p.getJSONObject("claims").has(session.localPlayerId())||pendingClaims.containsKey(id)))continue;
   InteractionDialogAPI current=ui.getCurrentInteractionDialog();
   if(coop.compat.CoopRewardUiGuard.decisionOwnsFocus(ui,current,!hasRecoveryChoice(p)))continue;
   if(current!=null && !(current.getPlugin() instanceof coop.compat.CoopFleetInteractionDialogWrapper)
       && !(current.getPlugin() instanceof coop.compat.CoopStationMarketDialog station && station.hasBattleReturn()))return;
   var plugin=new PoolDialog(p);if(id.equals(requestedPool))requestedPool="";showing=id;activeDialog=plugin;if(current==null){if(!ui.showInteractionDialog(plugin,null)){plugin.closed=true;activeDialog=null;showing="";}}else{plugin.previous=current.getPlugin();if(plugin.previous instanceof coop.compat.CoopStationMarketDialog station)station.beforeRewards();else plugin.previousOptions=current.getOptionPanel().getSavedOptionList();current.setPlugin(plugin);plugin.init(current);}return;
  }
 }
 private void ackDiscarded(ObjectValue p){
  if(!p.getBoolean("resolved")||p.getJSONArray("awards").length()!=0||!strings(p.getJSONArray("players")).contains(session.localPlayerId()))return;
  String key="seen:"+p.getString("id");if(store(RECEIPTS).containsKey(key))return;
  store(RECEIPTS).put(key,"YES");if(!host())send("",new ObjectValue().put("action","ACK").put("id",p.getString("id")));
 }
 /** Localized display only: never rewrite saved ship names, IDs, loadouts or reward receipts. */
 static String displayItem(ObjectValue row){
  try{
   var settings=Global.getSettings();
   if(settings!=null&&"SHIP".equals(row.getString("kind"))&&row.has("hull")){
    var hull=settings.getHullSpec(row.getString("hull"));
    if(hull!=null&&hull.getHullName()!=null&&!hull.getHullName().isBlank())
     return (row.has("shipName")&&!row.getString("shipName").isBlank()?"“"+row.getString("shipName")+"” / ":"")+hull.getHullName();
   }
   if(settings!=null&&"CARGO".equals(row.getString("kind"))&&row.has("type")&&row.has("data")){
    String name=null;
    switch(row.getString("type")){
     case "RESOURCES"->{var spec=settings.getCommoditySpec(row.getString("data"));if(spec!=null)name=spec.getName();}
     case "WEAPONS"->{var spec=settings.getWeaponSpec(row.getString("data"));if(spec!=null)name=spec.getWeaponName();}
     default->{}
    }
    if(name!=null&&!name.isBlank())return name+" × "+row.getDouble("quantity");
   }
  }catch(RuntimeException|LinkageError ex){/* Mod content may be unavailable; retain its saved label. */}
  return row.getString("name");
 }
 /** Read-only UI status: another pool or another player's receipt cannot stand in for this delivery. */
 private String receiptValue(String key){var data=Global.getSector()==null?null:Global.getSector().getPersistentData();Object receipts=data==null?null:data.get(RECEIPTS);return receipts instanceof Map<?,?> map?Objects.toString(map.get(key),""):"";}
 private boolean localRepair(ObjectValue row){return ("REPAIR".equals(row.getString("kind"))||"SHIP".equals(row.getString("kind")))&&recoveryChoice(row)&&session.localPlayerId().equals(row.getString("fixedOwner"));}
 private final class PoolDialog implements InteractionDialogPlugin,coop.time.CoopMarketDialogOverlay,coop.compat.CoopRewardUiGuard.ProtectedRewardDialog {
  // Three rows leave seven controls on middle pages, including an explicit
  // non-submitting close. All options remain within native number shortcuts.
  private static final int ITEMS_PER_PAGE=3;
  private final class Option implements coop.compat.CoopRewardUiGuard.ProtectedRewardOption {
   final String key;Option(String key){this.key=key;}
   public String toString(){return key;}
  }
  public InteractionDialogPlugin marketDialogDelegate(){return previous instanceof coop.compat.CoopStationMarketDialog?previous:null;}
  private final String id;private final DraftKey draftKey;private ObjectValue state;private final Set<String> selected=new LinkedHashSet<>();
  private final Set<String> players;
  private final Map<String,Option> options=new HashMap<>();
  // Redraws replace options but append to the text panel. Keep each item's last visible result in this dialog.
  private final Map<String,String> displayedAwards=new HashMap<>();
  private InteractionDialogAPI dialog;private InteractionDialogPlugin previous;private List<?> previousOptions;private int page;private boolean submitted,closed,confirmAbandon;private boolean displayedAcknowledgement;private long nextRefresh;private String drawnReceipts="";
  PoolDialog(ObjectValue p){state=p;id=p.getString("id");draftKey=new DraftKey(currentUiScope(),id);
   players=Set.copyOf(strings(p.getJSONArray("players")));
   selected.addAll(drafts.getOrDefault(draftKey,Set.of()));refreshSelection();
  }
  private boolean visible(){var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();return activeDialog==this&&dialog!=null&&ui!=null&&ui.getCurrentInteractionDialog()==dialog&&dialog.getPlugin()==this;}
  private boolean actionable(){return !closed&&!uiClosed&&service.isConnected()&&draftKey.scope().equals(currentUiScope())&&visible();}
  private void refreshSelection(){
   var claims=state.getJSONObject("claims");Set<String> sealed=claims.has(session.localPlayerId())?strings(claims.getJSONArray(session.localPlayerId())):pendingClaims.get(id);
   if(sealed!=null){submitted=true;selected.clear();selected.addAll(sealed);drafts.remove(draftKey);confirmAbandon=false;}
   if(state.getBoolean("resolved")){drafts.remove(draftKey);confirmAbandon=false;}
   else if(!submitted){selected.retainAll(itemIds(selectable(state,session.localPlayerId())));}
  }
  private void saveDraft(){
   if(submitted||state.getBoolean("resolved")||selected.isEmpty()){drafts.remove(draftKey);return;}
   if(selected.size()>256||!drafts.containsKey(draftKey)&&drafts.size()>=MAX_DRAFTS)throw new IllegalStateException("reward UI draft bound exceeded");
   drafts.put(draftKey,Collections.unmodifiableSet(new LinkedHashSet<>(selected)));
  }
  public void init(InteractionDialogAPI d){if(closed||uiClosed||activeDialog!=this||!draftKey.scope().equals(currentUiScope()))return;dialog=d;draw();}
  // Native text is append-only. Scope the instructions to the choice phase even after a redraw.
  private boolean choiceExplained;
  private int[] displayedProgress;
  private void explainChoice(ArrayValue items){
   if(submitted||choiceExplained)return;
   choiceExplained=true;
   boolean own=false;
   for(int i=0;i<items.length();i++)if(recoveryChoice(items.getJSONObject(i))){own=true;break;}
   var text=dialog.getTextPanel();
   if(own){
    text.addPara("友方舰队维修抢救池");
    text.addPara("维修和抢救由原舰主选择或放弃，不消耗故事点，不参与随机分配。维修恢复舰体、装甲和可维修模块，战备恢复至各舰自身上限。缺员、封存和临时状态仍按游戏规则处理。可抢救的战损舰船也在本池选择，保留原生抢救后剩余的装备。缴获的敌舰仍按共享规则分配。");
    text.addPara("所有玩家提交后才开始应用。提交不代表维修已完成。");
   }else{
    text.addPara("共享结算池按条目分配舰船与战利品。整堆物资只分配一次。多人选择同一项时，主机掷 0～100 点，平点自动重掷。");
   }
   text.addPara("尚未提交时，可用“提交所选”确认，或用“稍后再选”保留本池选择，不提交。可从情报中的“待处理战后／剧情事项”继续。");
   text.addPara("同一会话内，若你仍未提交且本池尚未分配，暂缓 30 秒后可能再次提示。");
  }
  private void explainResult(ArrayValue awards,int[] progress){
   var text=dialog.getTextPanel();
   if(displayedProgress==null){
    boolean mine=false;
    for(int i=0;i<awards.length();i++)if(session.localPlayerId().equals(awards.getJSONObject(i).getString("winner"))){mine=true;break;}
    text.addPara(mine?"本池分配结果":"本池已分配，你未分得奖励。");
   }
   if(progress[2]>0&&(displayedProgress==null||displayedProgress[2]!=progress[2]))
    text.addPara("已核对原舰损失 "+progress[2]+" 艘。无舰可修，不扣费，不重建。");
   if(progress[0]+progress[1]>0&&(displayedProgress==null||displayedProgress[0]!=progress[0]||displayedProgress[1]!=progress[1]))
    text.addPara("本池本人维修抢救已完成 "+progress[0]+" 艘，待应用 "+progress[1]+" 艘。"+(progress[1]>0?"分配结果已确认。仍在等待原舰、战损同步或原生维修完成。":""));
   displayedProgress=progress;
  }
  private String name(String player){
   if(!players.contains(player))return "未知玩家";
   // A cold-loaded result might predate seatNames. Only read the matching host's grant.
   if(state.has("permit")){
    var permit=campaignLedger.permit(state.getString("permit"));
    if(permit!=null && permit.has("seatNames")
       && state.getString("authority").equals(permit.getString("authority"))
       && state.getString("producer").equals(permit.getString("producer"))
       && strings(permit.getJSONArray("players")).contains(player)){
     var names=permit.getJSONObject("seatNames");
     if(names.has(player)&&!names.getString(player).isBlank())return names.getString(player);
    }
   }
   var names=state.getJSONObject("names");
   if(names.has(player)&&!names.getString(player).isBlank())return names.getString(player);
   // Stable display only. Never resolve an owner by alias, active slot or join order.
   if(player.equals(session.localPlayerId()))return session.localName()+"（本人）";
   return "参战者 "+coop.handshake.CoopChecksum.sha256Text(player).substring(0,8);
  }
  private void option(String label,String key,boolean enabled){var token=new Option(key);options.put(key,token);dialog.getOptionPanel().addOption(label,token);dialog.getOptionPanel().setEnabled(token,enabled);}
  private void option(String label,String key){option(label,key,true);}
  private ObjectValue row(String itemId){var rows=state.getJSONArray("items");for(int i=0;i<rows.length();i++)if(itemId.equals(rows.getJSONObject(i).getString("id")))return rows.getJSONObject(i);return null;}
  private String applicationSignature(){var out=new StringBuilder();var awards=state.getJSONArray("awards");for(int i=0;i<awards.length();i++){var a=awards.getJSONObject(i);if(session.localPlayerId().equals(a.getString("winner")))out.append(a.getString("item")).append('=').append(receiptValue(id+":"+a.getString("item"))).append(';');}return out.toString();}
  private int[] repairProgress(){int done=0,pending=0,lost=0;var awards=state.getJSONArray("awards");for(int i=0;i<awards.length();i++){var a=awards.getJSONObject(i);var item=row(a.getString("item"));if(!session.localPlayerId().equals(a.getString("winner"))||item==null||!localRepair(item))continue;if("APPLIED".equals(receiptValue(id+":"+a.getString("item"))))done++;else if("LOST_HULL".equals(receiptValue(id+":"+a.getString("item"))))lost++;else pending++;}return new int[]{done,pending,lost};}
  private void draw(){if(closed)return;refreshSelection();options.clear();dialog.getOptionPanel().clearOptions();drawnReceipts=applicationSignature();displayedAcknowledgement=false;
   if(state.getBoolean("resolved")){
    var progress=repairProgress();
    coop.presence.Flight.log("REWARD","POOL_DRAW","CALLBACK","INFO","RESULT_HANDLER",id,"","","","count",progress[0],"pending",progress[1],"lossCount",progress[2]);
    var awards=state.getJSONArray("awards");
    explainResult(awards,progress);
    for(int i=0;i<awards.length();i++){var award=awards.getJSONObject(i);String itemId=award.getString("item");var item=row(itemId);String text=(item==null?"未命名结算条目":displayItem(item))+" → "+name(award.getString("winner"));
     if(session.localPlayerId().equals(award.getString("winner"))){String receipt=receiptValue(id+":"+itemId);if(item!=null&&localRepair(item))text+="APPLIED".equals(receipt)?"（维修已完成）":"LOST_HULL".equals(receipt)?"（原舰已损失，无舰可修）":"（待实际维修）";else if("APPLYING".equals(receipt))text+="（到账尚未确认，请保留存档与日志；不会盲目补发）";else text+="APPLIED".equals(receipt)?"（已到账）":"（待到账）";}
     var rolls=award.getJSONObject("rolls");List<String> ids=new ArrayList<>();for(var it=rolls.keys();it.hasNext();)ids.add((String)it.next());ids.sort((x,y)->Integer.compare(rolls.getInt(y),rolls.getInt(x)));if(ids.size()>1){List<String> values=new ArrayList<>();String winner=award.getString("winner");for(String player:ids)if(!player.equals(winner))values.add(name(winner)+"："+rolls.getInt(winner)+" > "+name(player)+"："+rolls.getInt(player));text+="（"+String.join("；",values)+"）";}
     if(!text.equals(displayedAwards.get(itemId))){
      dialog.getTextPanel().addPara(text);
      displayedAwards.put(itemId,text);
     }
    }
    int outstanding=outstandingLocalAwards(state);
    displayedAcknowledgement=outstanding==0;
    String label=displayedAcknowledgement?"确认结算结果":progress[1]==outstanding
        ?"稍后查看（"+progress[1]+" 艘待维修）":"稍后查看（"+outstanding+" 项待到账）";
    option(label,"close");return;
   }
   if(confirmAbandon&&!submitted){dialog.getTextPanel().addPara("已选择 "+selected.size()+" 项。确认放弃本池全部后，这些舰船和物资将不再申请，无法撤销。");option("确认放弃本池全部（丢弃 "+selected.size()+" 项选择）","confirmAbandon");option("返回，保留所选","cancelAbandon");option("稍后再选（保留选择，不提交）","later");return;}
   var items=selectable(state,session.localPlayerId());
   explainChoice(items);
   int pages=Math.max(1,(items.length()+ITEMS_PER_PAGE-1)/ITEMS_PER_PAGE);page=Math.max(0,Math.min(page,pages-1));
   for(int i=page*ITEMS_PER_PAGE;i<Math.min(items.length(),(page+1)*ITEMS_PER_PAGE);i++){var item=items.getJSONObject(i);option((selected.contains(item.getString("id"))?"[已选] ":"")+(recoveryChoice(item)?("REPAIR".equals(item.getString("kind"))?"维修本人受损舰船：":"恢复本人战损舰船："):"")+displayItem(item),item.getString("id"),!submitted);}
   option("一键全选（本池所有页）","selectAll",!submitted);option("清空选择","clearAll",!submitted);
   if(page>0)option("上一页（"+(page+1)+"/"+pages+"）","prev");if(page+1<pages)option("下一页（"+(page+1)+"/"+pages+"，共 "+items.length()+" 项）","next");
   option(submitted?"已提交 "+selected.size()+" 项，等待其他玩家确认":"提交所选 "+selected.size()+" 项"+(selected.isEmpty()?"（本池全部放弃）":"（所有玩家确认后应用）"),"submit",!submitted);
   option(submitted?"暂时关闭（保留已提交选择）":"稍后再选（保留选择，不提交）","later");if(!submitted)option("放弃本池全部","abandon");
  }
  public void optionSelected(String text,Object data){
   if(!actionable()||!(data instanceof CoopSharedRewardService.PoolDialog.Option token)||options.get(token.key)!=token)return;
   if(coop.presence.Flight.on())coop.presence.Flight.log("INPUT","POOL_CONTROL","CALLBACK","INFO","LOCAL_CHOICE",id,"",session.localPlayerId(),"","button",switch(token.key){case "submit"->"SUBMIT";case "later"->"LATER";case "close"->"CLOSE";case "abandon"->"ABANDON";case "selectAll"->"ALL";case "clearAll"->"CLEAR";case "next","prev"->"PAGE";default->"ITEM";},"page",page,"selected",selected.size(),"item",coop.presence.Flight.hash("item",token.key));
        String key=token.key;ObjectValue fresh=host()?pool(id):remote.get(id);if(fresh!=null)state=fresh;refreshSelection();
   if(key.equals("close")||key.equals("later")){close();return;}
   if(state.getBoolean("resolved")){if(discarded())close();else draw();return;}
   if(key.equals("cancelAbandon")){confirmAbandon=false;draw();return;}
   if(key.equals("abandon")||key.equals("confirmAbandon")){
    if(submitted){draw();return;}
    if(key.equals("abandon")&&!selected.isEmpty()){confirmAbandon=true;draw();return;}
    if(key.equals("confirmAbandon")&&!confirmAbandon)return;
    if(submit(Set.of()))close();return;
   }
   if(!submitted&&key.equals("selectAll")){selected.addAll(itemIds(selectable(state,session.localPlayerId())));}
   else if(!submitted&&key.equals("clearAll"))selected.clear();
   else if(key.equals("next"))page++;else if(key.equals("prev"))page--;
   else if(key.equals("submit")){if(!submitted&&!submit(new LinkedHashSet<>(selected)))return;if(discarded()){close();return;}draw();return;}
   else if(!submitted){var item=row(key);if(item==null)return;if(!selected.add(key))selected.remove(key);}
   saveDraft();if(!submitted&&!key.equals("next")&&!key.equals("prev"))CoopLog.info(CoopSharedRewardService.class,"Coop reward UI selection pool="+id+" player="+session.localPlayerId()+" count="+selected.size()+" action="+key);draw();
  }
  private boolean submit(Set<String> chosen){
   try{submitChoice(id,chosen);coop.presence.Flight.log("REWARD","POOL_SUBMIT","RETURN","INFO","CHOICE_RETURNED",id,"",session.localPlayerId(),"","count",chosen.size());}
   catch(RewardWriteFailure failed){coop.presence.Flight.caught("CATCH_SHARED_REWARD_SERVICE","EXISTING_HANDLER",failed);
    CoopLog.warn(getClass(),"Coop held reward decision after write failure pool="+id,failed);
    dialog.getTextPanel().addPara("战利品记录写入失败，已保留选择。请核对后重试原单。");
    return false;
   }
   selected.clear();selected.addAll(chosen);submitted=true;confirmAbandon=false;drafts.remove(draftKey);if(host())state=pool(id);CoopLog.info(CoopSharedRewardService.class,"Coop reward UI choice submitted pool="+id+" player="+session.localPlayerId()+" count="+chosen.size()+" items="+chosen);return true;}
  private void close(){
   if(!actionable())return;
   saveDraft();
   boolean resolved=state.getBoolean("resolved");
   boolean acknowledged=resolved&&displayedAcknowledgement&&outstandingLocalAwards(state)==0;
   coop.presence.Flight.log("REWARD","POOL_CLOSE","CALLBACK","INFO",acknowledged?"ACK_REQUESTED":"NO_ACK",id,"","","","ack",acknowledged,"submitted",submitted,"resolved",resolved);
   if(acknowledged){store(RECEIPTS).put("seen:"+id,"YES");if(!host())send("",new ObjectValue().put("action","ACK").put("id",id));}
   if(!submitted&&!resolved)snooze.put(id,repairClock.getAsLong()+30000);
   if(resolved&&!acknowledged&&!discarded())
    snooze.put(id,repairProgress()[1]>0?Long.MAX_VALUE:repairClock.getAsLong()+30000);
   retire(true);
  }
  /** Retire only this visible overlay. A late callback must never restore an old station over a new dialog. */
  private void retire(boolean restorePrevious){
   boolean owned=visible();closed=true;options.clear();var restore=previous;var savedOptions=previousOptions;previous=null;previousOptions=null;
   if(activeDialog==this){activeDialog=null;showing="";}
   coop.presence.Flight.log("REWARD","POOL_RETIRE","WRITE","INFO",owned?"CURRENT":"REPLACED",id,"","","","restore",restorePrevious);
   if(!owned)return;
   if(!restorePrevious||restore==null)dialog.dismiss();else{
    dialog.setPlugin(restore);
    if(restore instanceof coop.compat.CoopStationMarketDialog station)station.resumeAfterRewards();
    else{
     // A held initiator decision deliberately blocks native REINIT. Restore its
     // actual waiting menu first so closed reward tokens cannot remain on screen.
     var panel=dialog.getOptionPanel();panel.clearOptions();if(savedOptions!=null)panel.restoreSavedOptions(savedOptions);
     if(restore instanceof coop.compat.CoopFleetInteractionDialogWrapper wrapper)wrapper.resumeAfterRewards();
     else restore.optionSelected("继续",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.REINIT_CONTINUE);
    }
   }
  }
  private boolean discarded(){return state.getBoolean("resolved")&&state.getJSONArray("awards").length()==0;}
  public void advance(float amount){if(!actionable())return;long now=repairClock.getAsLong();if(now<nextRefresh)return;nextRefresh=now+1000;ObjectValue fresh=host()?pool(id):remote.get(id);boolean changed=fresh!=null&&!fresh.toString().equals(state.toString());if(fresh!=null)state=fresh;refreshSelection();if(discarded())close();else if(changed||!drawnReceipts.equals(applicationSignature()))draw();}
  public void optionMousedOver(String s,Object o){}public void backFromEngagement(com.fs.starfarer.api.combat.EngagementResultAPI r){}public Object getContext(){return previous==null?null:previous.getContext();}public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap(){var market=marketDialogDelegate();return market==null?Map.of():market.getMemoryMap();}
 }
}
