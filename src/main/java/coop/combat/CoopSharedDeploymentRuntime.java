package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.*;
import coop.session.CoopSessionState;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
/** Runs only on the game thread; the same authority owns deployment and combat damage. */
final class CoopSharedDeploymentRuntime {
 final CoopSharedDeploymentPool pool=new CoopSharedDeploymentPool();
 private final CoopMessageTransport net;private final CoopSessionState session;
 private CombatEngineAPI engine;private boolean authority;private String authorityId="";private Set<String> players=Set.of();
 // Guest transition barriers are local (authority + this guest), not the whole battle roster.
 // This authority-authenticated history validates shared ledger owners, including a departed
 // participant whose deployed ships still consume DP. It never grants PLAN/REQUEST rights.
 private final Set<String> ledgerPlayers=new LinkedHashSet<>();
 private Set<String> verifiedReplicaLedger=Set.of();
 private Function<ShipAPI,String> remoteKey=s->null;private Function<String,FleetMemberAPI> remoteMember=s->null;
 private float lastHudValue=Float.NaN;private String hudText="",counterText="";
 private final CoopDeploymentPointsHud fallbackHud=new CoopDeploymentPointsHud();
 private final java.util.function.BiConsumer<CombatEngineAPI,String> fallbackPainter;
 private final Map<String,Float> plans=new LinkedHashMap<>();private final Map<String,Set<String>> planMembers=new HashMap<>();private final Map<String,Long> planSeen=new HashMap<>();private long nextPlanScan,nextPlanRetry,lastStateSequence=Long.MIN_VALUE;private List<String> sentPlan=List.of();
 private long nextState,nextRetry,nextScan;private String pending="";private List<String> pendingMembers=List.of();
 private final Map<String,String> acknowledged=new LinkedHashMap<>();private final Map<String,Set<String>> processed=new HashMap<>();
 private final Map<String,Set<String>> nativeMemberKeys=new HashMap<>();
 private final Set<String> localMemberIds=new HashSet<>();
 private Predicate<String> pendingDeployment=id->false;
 private String remoteEntry="";
 private float remoteEntryCost;
 // A manager may add the body on its next tick. Reserve the DP now but never
 // count this as a charge or a deployment until the native body is seen.
 private FleetMemberAPI pendingSupport;
 void holdRemoteEntry(String key,float dp){holdRemoteEntry(key,dp,null,null);}
 void holdRemoteEntry(String key,float dp,FleetMemberAPI support,CoopCombatSpawnPlacement.Reserved slot){
  if(!remoteEntry.isEmpty() || key==null || key.isBlank() || !Float.isFinite(dp) || dp<0 || dp>remoteRemaining())throw new IllegalStateException("remote admission busy");
  if((support==null)!=(slot==null))throw new IllegalArgumentException("support slot");
  if(slot!=null)slots.add(slot);
  remoteEntry=key;remoteEntryCost=dp;pendingSupport=support;
 }
 private float remoteHold(){return remoteEntry.isEmpty()||pool.contains(remoteEntry)?0:remoteEntryCost;}
 void pendingDeployment(Predicate<String> pending){pendingDeployment=Objects.requireNonNull(pending);}
 private final Set<ShipAPI> reinforcementShips=Collections.newSetFromMap(new IdentityHashMap<>());
 boolean isReinforcement(ShipAPI ship){
  // Preserve the original entry edge if a late spawn callback precedes readback.
  // An outstanding request is never evidence of participation or control.
  return ship!=null && (reinforcementShips.contains(ship)
          || pendingSupport!=null && pendingSupport==ship.getFleetMember());
 }
 private final List<CoopCombatSpawnPlacement.Reserved> slots=new ArrayList<>();
 CoopSharedDeploymentRuntime(CoopMessageTransport net,CoopSessionState session){this(net,session,null);}
 CoopSharedDeploymentRuntime(CoopMessageTransport net,CoopSessionState session,java.util.function.BiConsumer<CombatEngineAPI,String> painter){this.net=net;this.session=session;fallbackPainter=painter==null?fallbackHud::render:painter;}
 void clear(){remoteEntry="";remoteEntryCost=0;pendingSupport=null;fallbackHud.clear();lastHudValue=Float.NaN;hudText=counterText="";plans.clear();planMembers.clear();planSeen.clear();nextPlanScan=nextPlanRetry=0;lastStateSequence=Long.MIN_VALUE;sentPlan=List.of();engine=null;pool.begin("");players=Set.of();ledgerPlayers.clear();verifiedReplicaLedger=Set.of();pending="";pendingMembers=List.of();acknowledged.clear();processed.clear();slots.clear();nativeMemberKeys.clear();localMemberIds.clear();reinforcementShips.clear();nextState=nextRetry=nextScan=0;}
 List<FleetMemberAPI> localRoster(){var sector=Global.getSector();var f=sector==null?null:sector.getPlayerFleet();return f==null||f.getFleetData()==null?List.of():Objects.requireNonNullElse(f.getFleetData().getMembersListCopy(),List.of());}
 String key(ShipAPI ship){String id=remoteKey.apply(ship);if(id!=null&&!id.isBlank())return id;if(localMemberIds.contains(ship.getFleetMemberId()))return new CoopBattleEntityId(session.localPlayerId(),ship.getFleetMemberId()).wireKey();return "";}
 /** Bind presentation before the first simulation callback. No network, selection scan or charge. */
 boolean prepare(CombatEngineAPI engine,String battle,boolean authority,String authorityId,Set<String> players,Function<ShipAPI,String> remoteKey,Function<String,FleetMemberAPI> remoteMember){
  if(engine==null||battle==null||battle.isBlank()||players.size()<2||!players.contains(session.localPlayerId())||!players.contains(authorityId))return false;
  if(players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("deployment participant limit");
  if(!pool.battle().equals(battle)){clear();pool.begin(battle);}
  if(this.engine!=null&&this.engine!=engine)return false;
  var admitted=new LinkedHashSet<>(ledgerPlayers);admitted.addAll(players);
  if(admitted.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("deployment participant limit");
  this.engine=engine;this.authority=authority;this.authorityId=authorityId;this.players=Set.copyOf(players);this.remoteKey=remoteKey;this.remoteMember=remoteMember;
  ledgerPlayers.addAll(players);return true;
 }
 void tick(CombatEngineAPI engine,String battle,boolean authority,String authorityId,Set<String> players,Function<ShipAPI,String> remoteKey,Function<String,FleetMemberAPI> remoteMember,long now){
  if(!prepare(engine,battle,authority,authorityId,players,remoteKey,remoteMember))return;
  updateLocalPlan(now);
  if(authority){
   if(now>=nextScan){nextScan=now+100;scanNativeBudget();}

   for(var id:new ArrayList<>(plans.keySet()))if(!players.contains(id)||now-planSeen.getOrDefault(id,now)>3000){plans.remove(id);planSeen.remove(id);planMembers.remove(id);nextState=0;}
   if(now>=nextState){broadcast(now);nextState=now+500;}
  }else if(!pending.isEmpty()&&now>=nextRetry){sendRequest(now);nextRetry=now+1000;}
  refreshBudget();refreshHud();
  engine.maintainStatusForPlayerShip("coop.shared.dp",null,"联机共享部署点",hudText,pool.remaining()-reservedPoints()<0);
 }
 // Remote desks do not have a local deployment engine. Check the same
 // authority ledger synchronously, including a host spawn since the last scan.
 private void scanNativeBudget(){
   localMemberIds.clear();for(var m:localRoster())if(m!=null)localMemberIds.add(m.getId());
   for(var ship:Objects.requireNonNullElse(engine.getShips(),List.<ShipAPI>of())){
    if(ship==null||ship.getOwner()!=0||ship.isFighter()||ship.isDrone()||ship.isShuttlePod()||ship.isStationModule()||ship.getParentStation()!=null||ship.getFleetMember()==null)continue;
    String id=key(ship);if(id.isBlank())continue;var owner=CoopBattleEntityId.fromWireKey(id).playerId();if(!players.contains(owner))continue;
    if(id.equals(remoteEntry))continue; // The explicit observer must first prove the body and cost.
    charge(id,ship.getFleetMember().getDeploymentPointsCost());nativeMemberKeys.computeIfAbsent(ship.getFleetMember().getId(),x->new HashSet<>()).add(id);if(!ship.isAlive()||ship.isHulk())pool.destroyed(id);
   }
   var manager=engine.getFleetManager(0);if(manager!=null)for(var list:List.of(Objects.requireNonNullElse(manager.getDestroyedCopy(),List.<FleetMemberAPI>of()),Objects.requireNonNullElse(manager.getDisabledCopy(),List.<FleetMemberAPI>of())))for(var m:list)if(m!=null)for(String id:nativeMemberKeys.getOrDefault(m.getId(),Set.of()))pool.destroyed(id);
 }
 boolean remoteAvailable(String player,String key,FleetMemberAPI member){
  if(!authority || !active() || !players.contains(player) || engine.getShips()==null
          || !CoopBattleEntityId.belongsToPlayer(key,player))return false;
  scanNativeBudget();
  var manager=engine.getFleetManager(0);
  if(manager==null || manager.getRetreatedCopy()==null || manager.getDisabledCopy()==null
          || manager.getDestroyedCopy()==null || manager.getDeployedCopy()==null)return false;
  for(var known:manager.getRetreatedCopy())if(known!=null&&(known==member||Objects.equals(known.getId(),member.getId())))return false;
  return !alreadyDeployed(member,key);
 }
 float remoteRemaining(){return pool.remaining()-reservedPoints();}
 // The host can only select after the remote confirmations. Preserve a first
 // affordable hull until it is actually selected or present in the pool.
 float firstLocalReserve(){
  String owner=session.localPlayerId();
  if(plans.getOrDefault(owner,0f)>0)return 0f;
  float minimum=Float.POSITIVE_INFINITY;
  for(var m:localRoster()){
   if(m==null || m.isFighterWing() || m.isStation() || m.getId()==null || m.getId().isBlank())continue;
   if(pool.contains(new CoopBattleEntityId(owner,m.getId()).wireKey()))return 0f;
   if(!m.canBeDeployedForCombat())continue;
   float cost=m.getDeploymentPointsCost();
   if(Float.isFinite(cost) && cost>=0)minimum=Math.min(minimum,cost);
  }
  return Float.isFinite(minimum)?minimum:0f;
 }
 void recordRemoteBody(String id,FleetMemberAPI member){
  if(!remoteEntry.equals(id) || Float.compare(member.getDeploymentPointsCost(),remoteEntryCost)!=0)
   throw new IllegalStateException("remote entry cost or identity changed");
  charge(id,remoteEntryCost);
  nativeMemberKeys.computeIfAbsent(member.getId(),x->new HashSet<>()).add(id);
  remoteEntry="";remoteEntryCost=0;pendingSupport=null;nextState=0;
 }
 List<CoopCombatSpawnPlacement.Reserved> supportSlots(List<CoopCombatSpawnPlacement.Reserved> reservations){
  var combined=new ArrayList<CoopCombatSpawnPlacement.Reserved>(slots);
  if(reservations!=null)combined.addAll(reservations);
  return combined;
 }
 void markRemoteSupport(ShipAPI ship,CoopCombatSpawnPlacement.Reserved slot){
  if(reinforcementShips.add(ship) && !slots.contains(slot))slots.add(slot);
 }
 void refreshBudget(){if(!active())return;float remaining=visibleRemaining();var manager=engine.getFleetManager(0);if(manager!=null){int maximum=Math.max(0,(int)Math.ceil(manager.getCurrStrength()+remaining));if(manager.getMaxStrength()!=maximum)manager.setMaxStrength(maximum);}}
 private void refreshHud(){float shared=pool.remaining()-reservedPoints();if(Float.compare(lastHudValue,shared)!=0){lastHudValue=shared;String value=String.valueOf(Math.round(shared*10f)/10f);hudText="剩余 "+value+" / "+(int)CoopSharedDeploymentPool.CAPACITY;counterText="DP: "+value+" / "+(int)CoopSharedDeploymentPool.CAPACITY;}}
 boolean activeFor(CombatEngineAPI engine,String battle){return active()&&this.engine==engine&&pool.battle().equals(battle);}

 /** Read-only, battle-scoped proof for replica presentation, including ships of departed players. */
 Set<String> replicaLedgerPlayers(CombatEngineAPI engine,String battle){
  return !authority&&activeFor(engine,battle)?verifiedReplicaLedger:Set.of();
 }

 boolean hasPendingPlan(CombatEngineAPI engine,String battle,long now){
  if(!authority||!activeFor(engine,battle))return false;
  for(var entry:planMembers.entrySet()){
   Long seen=planSeen.get(entry.getKey());
   if(seen!=null&&now>=seen&&now-seen<=3000&&!entry.getValue().isEmpty())return true;
  }
  return false;
 }

 private float reservedPoints(){float result=remoteHold();for(float cost:plans.values())result+=cost;return result;}
 private float remainingFor(String player){float result=pool.remaining()-remoteHold();for(var e:plans.entrySet())if(!e.getKey().equals(player))result-=e.getValue();return result;}
 float visibleRemaining(){float result=remainingFor(session.localPlayerId());if(!authority&&engine!=null)for(var m:CoopCombatDeploymentSelection.members(engine,Global.getSector()==null?null:Global.getSector().getPlayerFleet())){String id=new CoopBattleEntityId(session.localPlayerId(),m.getId()).wireKey();if(!pool.contains(id))result-=m.getDeploymentPointsCost();}return result;}
 boolean active(){return engine!=null&&!pool.battle().isBlank()&&players.contains(session.localPlayerId());}
 static FleetMemberAPI strongestAffordable(Collection<FleetMemberAPI> roster,Predicate<FleetMemberAPI> eligible,float left){
  if(!Float.isFinite(left) || left<0)return null;
  return CoopSharedDeploymentPool.strongest(roster,m->m!=null && !m.isStation()
      && m.getDeploymentPointsCost()>=0 && m.getDeploymentPointsCost()<=left && eligible.test(m),left);
 }
 void request(long now){
  if(!active()||!net.isConnected()||!pending.isEmpty()||visibleRemaining()<0)return;
  var ids=new ArrayList<String>();for(var m:localRoster())if(m!=null&&!m.isFighterWing()&&m.canBeDeployedForCombat()&&ids.size()<256&&!alreadyDeployed(m,new CoopBattleEntityId(session.localPlayerId(),m.getId()).wireKey()))ids.add(m.getId());
  pending=UUID.randomUUID().toString();pendingMembers=List.copyOf(ids);sendRequest(now);nextRetry=now+1000;
 }
 private void sendRequest(long now){
  // An unacknowledged roster is not a local reservation. Drop newly deployed members on
  // retry; an already executed authority admission is not undone by a later request.
  // Retry may only shrink its original candidates, never add a second requested ship.
  var available=new HashSet<String>();for(var member:localRoster())if(member!=null&&!alreadyDeployed(member,new CoopBattleEntityId(session.localPlayerId(),member.getId()).wireKey()))available.add(member.getId());
  pendingMembers=pendingMembers.stream().filter(available::contains).toList();
  var body=new JSONObject(Map.of("action","REQUEST","battleId",pool.battle(),"nonce",pending,"members",new JSONArray(pendingMembers)));var m=new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,session.sessionId(),net.nextSeq(),now,body.toString(),session.localPlayerId());if(authority)handle(m,now);else net.send(m);
 }
 private boolean alreadyDeployed(FleetMemberAPI member,String id){
  if(pool.contains(id)||pendingDeployment.test(id)||CoopCombatDeploymentEntry.hasEntered(engine,member))return true;
  var manager=engine.getFleetManager(0);if(manager==null)return true;
  // getShipFor and deployed records include native pending-add roots. A temporarily absent
  // existing body is still an admission; isEntityInPlay(false) does not make it a reserve.
  if(manager.getShipFor(member)!=null)return true;
  for(var list:List.of(Objects.requireNonNullElse(manager.getDeployedCopy(),List.<FleetMemberAPI>of()),Objects.requireNonNullElse(manager.getDestroyedCopy(),List.<FleetMemberAPI>of()),Objects.requireNonNullElse(manager.getDisabledCopy(),List.<FleetMemberAPI>of())))for(var known:list)if(known!=null&&(known==member||Objects.equals(known.getId(),member.getId())))return true;
  for(var ship:Objects.requireNonNullElse(engine.getShips(),List.<ShipAPI>of()))if(ship!=null&&ship.getOwner()==0&&!ship.isFighter()&&!ship.isDrone()&&!ship.isShuttlePod()&&!ship.isStationModule()&&ship.getParentStation()==null&&(ship.getFleetMember()==member||Objects.equals(ship.getFleetMemberId(),member.getId())||id.equals(remoteKey.apply(ship))))return true;
  return false;
 }
 void handle(CoopMessages.Message message,long now){
  if(!active()||!Objects.equals(message.sessionId(),session.sessionId())||!players.contains(message.senderId()))return;
  try{var p=new JSONObject(message.payloadJson());if(!pool.battle().equals(p.getString("battleId")))return;String action=p.getString("action");
   if(action.equals("STATE")){
    if(authority||!authorityId.equals(message.senderId())||message.seq()<=lastStateSequence)return;
    var owners=new LinkedHashSet<>(ledgerPlayers);
    if(p.has("players")){
     var roster=p.getJSONArray("players");if(roster.length()<2||roster.length()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("deployment roster size");owners.clear();
     for(int i=0;i<roster.length();i++){String id=roster.getString(i);if(id.isBlank()||id.length()>128||!id.equals(id.trim())||!owners.add(id))throw new IllegalArgumentException("deployment roster identity");}
     if(!owners.contains(authorityId)||!owners.contains(session.localPlayerId())||!owners.containsAll(ledgerPlayers))throw new IllegalArgumentException("deployment roster scope");
    }
    var rows=p.getJSONArray("entries");if(rows.length()>512)throw new IllegalArgumentException("deployment count");var state=new LinkedHashMap<String,CoopSharedDeploymentPool.Entry>();
    for(int i=0;i<rows.length();i++){var row=rows.getJSONArray(i);String id=row.getString(0);float cost=(float)row.getDouble(1);if(!owners.contains(CoopBattleEntityId.fromWireKey(id).playerId())||!Float.isFinite(cost)||cost<0||cost>10000||state.put(id,new CoopSharedDeploymentPool.Entry(cost,row.getBoolean(2)))!=null)throw new IllegalArgumentException("deployment owner/cost");}
    var valid=new LinkedHashMap<String,Float>();if(p.has("plans")){var proposed=p.getJSONObject("plans");for(var keys=proposed.keys();keys.hasNext();){String player=(String)keys.next();float value=(float)proposed.getDouble(player);if(!owners.contains(player)||!Float.isFinite(value)||value<0||value>100000)throw new IllegalArgumentException("deployment plan");valid.put(player,value);}}
    long revision=p.getLong("revision");if(revision<0)throw new IllegalArgumentException("deployment revision");if(revision<pool.revision())return;var acks=p.getJSONObject("acks");
    // Commit only after every bounded field was validated; a rejected packet cannot consume
    // its sequence or half-install a reservation before a corrected authority state arrives.
    pool.accept(pool.battle(),revision,state);plans.clear();plans.putAll(valid);ledgerPlayers.addAll(owners);
    verifiedReplicaLedger=Set.copyOf(ledgerPlayers);lastStateSequence=message.seq();
    if(!pending.isEmpty()&&pending.equals(acks.optString(session.localPlayerId(),"")))pending="";
   }else if(action.equals("PLAN")&&authority){
    var ids=p.getJSONArray("members");if(ids.length()>256)throw new IllegalArgumentException("deployment plan size");
    float cost=0;boolean correction=false;var seen=new HashSet<String>();var planned=new HashSet<String>();String player=message.senderId();
    for(int i=0;i<ids.length();i++){
     String id=ids.getString(i);if(id.length()>128||!seen.add(id)){correction=true;continue;}
     var member=player.equals(session.localPlayerId())?localRoster().stream().filter(m->m.getId().equals(id)).findFirst().orElse(null):remoteMember.apply(new CoopBattleEntityId(player,id).wireKey());
     if(member==null||member.isFighterWing()||!member.canBeDeployedForCombat()||pool.contains(new CoopBattleEntityId(player,id).wireKey())){correction=true;continue;}
     float value=member.getDeploymentPointsCost();if(!Float.isFinite(value)||value<0||value>10000)throw new IllegalArgumentException("deployment plan cost");cost+=value;planned.add(id);
    }
    boolean changed=!planned.equals(planMembers.getOrDefault(player,Set.of()))||Float.compare(cost,plans.getOrDefault(player,0f))!=0;
    planMembers.put(player,planned);plans.put(player,cost);planSeen.put(player,now);
    // Correct an invalid/stale selection immediately; an ordinary unchanged heartbeat only
    // refreshes its lease and uses the bounded periodic STATE instead of forcing another send.
    if(changed||correction)nextState=0;
   }else if(action.equals("REQUEST")&&authority){
    String player=message.senderId(),nonce=p.getString("nonce");if(nonce.length()>64)throw new IllegalArgumentException("reinforcement token");var seen=processed.computeIfAbsent(player,x->new LinkedHashSet<>());if(seen.contains(nonce)){broadcast(now);return;}if(seen.size()>=512)throw new IllegalArgumentException("reinforcement request limit");var ids=p.getJSONArray("members");if(ids.length()>256)throw new IllegalArgumentException("reinforcement roster");var candidates=new ArrayList<FleetMemberAPI>();var identities=new IdentityHashMap<FleetMemberAPI,String>();
    for(int i=0;i<ids.length();i++){String id=ids.getString(i);if(id.length()>128)throw new IllegalArgumentException("reinforcement member");String key=new CoopBattleEntityId(player,id).wireKey();var member=player.equals(session.localPlayerId())?localRoster().stream().filter(m->m.getId().equals(id)).findFirst().orElse(null):remoteMember.apply(key);if(member!=null){String old=identities.putIfAbsent(member,key);if(old!=null&&!old.equals(key))throw new IllegalArgumentException("ambiguous reinforcement member");if(old==null)candidates.add(member);}}
    var manager=engine.getFleetManager(0);var chosen=strongestAffordable(candidates,m->!alreadyDeployed(m,identities.get(m)),remainingFor(player));
    if(chosen!=null){float radius=chosen.getHullSpec()==null?300:Math.max(300,chosen.getHullSpec().getCollisionRadius());var at=CoopCombatSpawnPlacement.reinforcement(engine,radius,slots);
     if(at==null)return; // no safe entry slot: same token may retry without charging
     String chosenId=identities.get(chosen);var prior=Collections.newSetFromMap(new IdentityHashMap<ShipAPI,Boolean>());prior.addAll(CoopCombatDeploymentEntry.enteredShips(engine));prior.addAll(Objects.requireNonNullElse(engine.getShips(),List.<ShipAPI>of()));for(var member:Objects.requireNonNullElse(manager.getDeployedCopy(),List.<FleetMemberAPI>of()))if(member!=null){var body=manager.getShipFor(member);if(body!=null)prior.add(body);}
     if(!manager.getReservesCopy().contains(chosen))manager.addToReserves(chosen);var ship=CoopCombatDeploymentEntry.explicit(engine,chosen,()->manager.spawnFleetMember(chosen,at,270,0));if(ship==null)return;
     if(prior.contains(ship))throw new IllegalArgumentException("reinforcement returned an existing combat body");
     reinforcementShips.add(ship);ship.getLocation().set(at);ship.getVelocity().set(0,0);ship.setRetreating(false,false);ship.setAlly(!player.equals(session.localPlayerId()));slots.add(new CoopCombatSpawnPlacement.Reserved(at,radius));charge(chosenId,chosen.getDeploymentPointsCost());nativeMemberKeys.computeIfAbsent(chosen.getId(),x->new HashSet<>()).add(chosenId);
     coop.util.CoopLog.info(getClass(),"Coop one-click reinforcement owner="+player+" member="+CoopBattleEntityId.fromWireKey(chosenId).localEntityId()+" engineMember="+chosen.getId()+" cost="+chosen.getDeploymentPointsCost()+" remaining="+pool.remaining()+" edge=TOP facing=270");
    }
    seen.add(nonce);acknowledged.put(player,nonce);if(player.equals(session.localPlayerId())&&nonce.equals(pending))pending="";broadcast(now);
   }
  }catch(org.json.JSONException ex){throw new IllegalArgumentException("deployment payload",ex);}
 }
 private void charge(String id,float cost){if(!pool.contains(id)){var member=CoopBattleEntityId.fromWireKey(id);var selected=planMembers.get(member.playerId());if(selected!=null&&selected.remove(member.localEntityId()))plans.computeIfPresent(member.playerId(),(k,v)->Math.max(0,v-cost));nextState=0;}pool.charge(id,cost);}
 private void updateLocalPlan(long now){
  if(now<nextPlanScan)return;nextPlanScan=now+100;var selected=new ArrayList<String>();var ui=engine.getCombatUI();
  if(ui!=null&&ui.isShowingDeploymentDialog()){var own=new HashSet<String>();for(var m:localRoster())if(m!=null)own.add(m.getId());var rows=ui.getCurrentlySelectedInFleetDeploymentDialog();if(rows!=null)for(var m:rows)if(m!=null&&!m.isFighterWing()&&own.contains(m.getId())&&!pool.contains(new CoopBattleEntityId(session.localPlayerId(),m.getId()).wireKey())&&selected.size()<256)selected.add(m.getId());}
  Collections.sort(selected);if(selected.equals(sentPlan)&&now<nextPlanRetry)return;sentPlan=List.copyOf(selected);nextPlanRetry=now+1000;
  var m=new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,session.sessionId(),net.nextSeq(),now,new JSONObject(Map.of("action","PLAN","battleId",pool.battle(),"members",new JSONArray(selected))).toString(),session.localPlayerId());if(authority)handle(m,now);else net.send(m);
 }
 void renderDeployment(){
  if(!active())return;var ui=engine.getCombatUI();if(ui==null)return;
  boolean deployment=ui.isShowingDeploymentDialog();
  if(deployment)coop.presence.CoopDeploymentUiAccess.update(ui,CoopSharedDeploymentPool.CAPACITY,CoopSharedDeploymentPool.CAPACITY-pool.remaining(),reservedPoints());
  var ship=engine.getPlayerShip();
  if(deployment||ship==null||!ship.isAlive()||ship.isHulk()){refreshHud();fallbackPainter.accept(engine,counterText);}
 }
 private void broadcast(long now){
  // Both Bridge admission and delegated relay use CoopJson's strict wire grammar.
  // Its floats/booleans travel as strings; the existing receiver reads both with getDouble/getBoolean.
  var rows=new JSONArray();for(var e:pool.snapshot().entrySet())rows.put(new JSONArray(List.of(e.getKey(),Float.toString(e.getValue().cost()),Boolean.toString(e.getValue().destroyed()))));
  var wirePlans=new LinkedHashMap<String,String>();for(var e:plans.entrySet())wirePlans.put(e.getKey(),Float.toString(e.getValue()));
  var body=new JSONObject(Map.of("action","STATE","battleId",pool.battle(),"revision",pool.revision(),"entries",rows,"acks",new JSONObject(acknowledged),"plans",new JSONObject(wirePlans),"players",new JSONArray(ledgerPlayers)));
  var message=new CoopMessages.Message(CoopMessages.Type.DEPLOYMENT_POOL,session.sessionId(),net.nextSeq(),now,body.toString());
  if(net.role()==CoopConnectionRole.HOST){for(String id:players)if(!id.equals(session.localPlayerId()))net.sendToPeerIfConnected(id,message);}else net.send(message);
 }
}
