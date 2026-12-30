package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.campaign.CoopStockDerelictWake.DelegatedReceipt;
import coop.net.*;
import coop.session.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
public class CoopDelegatedBattleCoordinatorTest {
 record Wire(String to,CoopMessages.Message m){}
 record Packet(String to,String data){}
 static class Net extends CoopNetService{
  CoopConnectionRole role;String id;boolean online=true;Set<String> connected=new HashSet<>();List<Wire> wire=new ArrayList<>();List<Packet> udp=new ArrayList<>();
  final Set<String> authenticated = new HashSet<>();
  final long acceptedHostGeneration=connectionGeneration();
  @Override public long peerConnectionGeneration(String player){return connected.contains(player)?1L:0L;}
  @Override public boolean isPeerConnectionProven(long g,String player){
   return online && g==(role==CoopConnectionRole.GUEST?acceptedHostGeneration:1L) && connected.contains(player) && authenticated.contains(player);
  }
  final Map<String, Long> lastTcp = new HashMap<>();
  @Override public boolean hasPeerTcpActivitySince(String player, long cutoff) {
   return connected.contains(player) && lastTcp.getOrDefault(player, Long.MAX_VALUE) >= cutoff;
  }
  Net(CoopConnectionRole role,String id){this.role=role;this.id=id;}
  public CoopConnectionRole role(){return role;}public boolean isConnected(){return online;}public boolean isPeerConnected(String p){return connected.contains(p);}
  public void send(CoopMessages.Message m){wire.add(new Wire("",m.withSenderId(id)));}
  public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){wire.add(new Wire(to,m.withSenderId(id)));return connected.contains(to);}
  public void sendDatagram(String data){udp.add(new Packet("",data));}
  public boolean sendDatagramToPeerIfConnected(String to,String data){udp.add(new Packet(to,data));return connected.contains(to);}
 }
 static class End implements CoopDelegatedBattleCoordinator.Hooks{
  java.util.function.BiConsumer<String,String> retry=(battle,id)->{};
  public void retryPayment(String battle,String charge){retry.accept(battle,charge);}
  CoopSessionState session=new CoopSessionState();Net net;CoopDelegatedBattleCoordinator co;CoopDelegatedBattleCoordinator.Binding binding;
  final List<String> notices=new ArrayList<>();
  public void notice(String text){notices.add(text);}
  List<CoopMessages.Message> controls=new ArrayList<>();Set<String> rewardPlayers;int solo,settled;String fault="";boolean busy;
  Set<String> casualtyMembers=Set.of();int casualtyReports;
  Set<String> milestoneLosses=Set.of();
  int abandonedSurvivors;
  @Override public void abandonSavedSurvivor(String encounter) { abandonedSurvivors++; }
  List<String> neutralExits = new ArrayList<>(), acknowledgedExits = new ArrayList<>();
  public boolean leaveAfterAuthorityExpiry(CoopDelegatedBattleCoordinator.Binding binding) {
   neutralExits.add(binding.battleId()); return true;
  }
  public void cancelledPeer(String battle, String player) { acknowledgedExits.add(battle + "/" + player); }
  DelegatedReceipt derelictProof;
  List<DelegatedReceipt> derelictReceived = new ArrayList<>();
  public DelegatedReceipt nativeDerelictTerminal(CoopDelegatedBattleCoordinator.Binding b, Set<String> members) {
   return derelictProof != null && derelictProof.round().equals(b.battleId()) && members.equals(Set.of("one", "two"))
           ? derelictProof : null;
  }
  public boolean nativeDerelictProof(DelegatedReceipt proof) { return proof.equals(derelictProof); }
  public void nativeDerelictSettled(DelegatedReceipt proof) { derelictReceived.add(proof); }
  String patrolBaseline = "", installedPatrol = "";
  String originalPersonal="",missionActor="",missionRound="",missionPermit="";
  int missionWrites;
  public String missionVersion(String kind,String target,String encounter,String battle,String actor,boolean arm) {
   if(!"ARCHIVE".equals(kind)||!target.equals(originalPersonal)||!actor.equals(missionActor))return "";
   if(arm&&missionRound.isEmpty())missionRound=battle;
   return battle.equals(missionRound)&&battle.equals(encounter)?"archive-"+battle:"";
  }
  public boolean permitMatches(CoopDelegatedBattleCoordinator.Binding b,boolean ready) {
   return b.battleId().equals(missionRound)&&b.target().equals(originalPersonal)&&b.authority().equals(missionActor)
      && b.players().equals(Set.of(missionActor))&&b.permit().equals(missionPermit);
  }
  public void roundCommitted(CoopDelegatedBattleCoordinator.Binding b,String parent,Set<String> actors) {
   if(!b.battleId().equals(missionRound))return;
   missionPermit=b.permit();
   coop.career.CoopEncounterRounds.seal(CoopPursuitOrders.data(),b.battleId(),parent,b.authority(),b.authority(),actors,Set.of(b.target()));
  }
  public boolean applyWitnessed(CoopBattleResult result) {
   if(!result.battleId().equals(missionRound)||!result.engagingPlayerId().equals(missionActor)
       ||!Set.copyOf(result.involvedFleetIds()).equals(Set.of(originalPersonal)))return false;
   return ++missionWrites==1;
  }
  String protectedTarget = "";
  long requestedPatrolSeq = -1;
  public boolean requiresPatrolOrder(String target) { return target.equals(protectedTarget); }
  public boolean requestedSoloEncounter(String target, long request) {
      return target.equals(protectedTarget) && request >= 0 && request == requestedPatrolSeq;
  }
  public String preparePatrol(String encounter, String round, String authority, String target) { return patrolBaseline; }
  public boolean installPatrol(CoopDelegatedBattleCoordinator.Binding binding, String baseline) {
      installedPatrol = baseline;
      return true;
  }
  CoopStationAuthorityState.Anchor stationBaseline;
  java.util.function.Consumer<String> releaseTargets = ignored -> {};
  public CoopStationAuthorityState.Anchor captureStationBaseline(String encounter,String target){return stationBaseline;}
  public void releaseTargets(String encounter){releaseTargets.accept(encounter);}
  Map<String,Set<String>> commissionRosters=Map.of();Map<String,CoopBattleEntityId> creditedKills=Map.of();int killReports;
  public Set<String> commissionRoster(String player){return commissionRosters.getOrDefault(player,Set.of());}
  public void roundTargetKills(CoopDelegatedBattleCoordinator.Binding binding,Map<String,CoopBattleEntityId> evidence){
   creditedKills=evidence;killReports++;
  }
  public void roundTargetCasualties(CoopDelegatedBattleCoordinator.Binding binding,Set<String> members){
   casualtyMembers=members;casualtyReports++;
  }
  public void roundMilestoneLosses(String battle,String authority,String target,Set<String> members){
   milestoneLosses=members;
  }
  public boolean busy(){return busy;}public String authorize(String t,String p,Set<String> players,String b){rewardPlayers=players;return "permit";}
  public void solo(String t,String p,long r){solo++;}public void activate(CoopDelegatedBattleCoordinator.Binding b){binding=b;}
  public void control(CoopMessages.Message m){controls.add(m);}public void settled(String permit){settled++;}public void fault(String s){fault=s;}
  String id(){return session.localPlayerId();}
 }
 static class Rig implements AutoCloseable{
  SectorAPI old=Global.getSector();Map<String,Object> saved;AtomicLong now=new AtomicLong(1);End h=new End(),a=new End(),b=new End(),c=new End();
  final List<End> ends;
  Rig() { this(4); }
  Rig(int seats) { this(seats, null); }
  Rig(int seats, SectorAPI sector) {
   ends = List.of(h, a, b, c).subList(0, seats);
   saved = sector == null ? new LinkedHashMap<>() : sector.getPersistentData();
   Global.setSector(sector == null ? api(SectorAPI.class,(m,x)->m.equals("getPersistentData")?saved:null) : sector);
   h.session.startHost("H");
   for (End guest : ends.subList(1, seats)) {
    guest.session.startGuest("G");
    h.session.hostAcceptGuest(new CoopPlayerInfo(guest.id(), "G"), seats - 1);
    String sid = h.session.hostAcceptHandshakeForPeer(guest.id());
    var registry = h.session.peerRegistry();
    registry.recordSeedLock(guest.id(), 123, "seed", "fp");
    guest.session.guestAcceptLobby(h.session.provisionalLobbyId(), new CoopPlayerInfo(h.id(), "H"));
    guest.session.guestAcceptHandshake(sid, registry.find(guest.id()).orElseThrow().peerSessionId());
    guest.session.recordSeedLock(123, "seed", "fp");
   }
   for (End end : ends) {
    end.net = new Net(end == h ? CoopConnectionRole.HOST : CoopConnectionRole.GUEST, end.id());
    ends.forEach(peer -> end.net.connected.add(peer.id()));
    for (End guest:ends.subList(1,seats)) {
     if (!guest.session.handshakeValidated() || !Objects.equals(guest.session.peerSessionId(),
             h.session.peerRegistry().peerSessionId(guest.id())))continue;
     if(end==h) end.net.authenticated.add(guest.id());
     if(end==guest) end.net.authenticated.add(h.id());
    }
    end.co = new CoopDelegatedBattleCoordinator(end.net,end.session,now::get,end);
   }
  }
  void deliver(End from,End to){var messages=from.net.wire.stream().filter(w->to==h?w.to().isEmpty():w.to().equals(to.id())).toList();from.net.wire.removeAll(messages);for(var w:messages)if(w.m().type()==CoopMessages.Type.DELEGATED_BATTLE)to.co.handle(w.m());else to.controls.add(w.m());}
  String invite(){return invite("npc");}
  String invite(String target) {
   assertTrue(h.co.offer(target, a.id(), 1, "enemy", "Corvus"));
   var guests = ends.subList(1, ends.size());
   for (End guest : guests) deliver(h, guest);
   for (End guest : guests) if (guest != a) {
    guest.co.decide(invited(guest), guest == b);
    deliver(guest,h);
   }
   for (End guest : guests) deliver(h, guest);
   assertNotNull(a.binding);
   return a.binding.battleId();
  }
  String invited(End e){return e.net.wire.isEmpty()?h.net.wire.stream().findFirst().map(w->CoopMessages.payload(w.m()).requiredString("battle")).orElseGet(()->{
   try{var f=CoopDelegatedBattleCoordinator.class.getDeclaredField("invitation");f.setAccessible(true);return ((Map<String,String>)f.get(e.co)).get("battle");}catch(Exception ex){throw new AssertionError(ex);}}):CoopMessages.payload(e.net.wire.get(0).m()).requiredString("battle");}
  void action(String battle,End e,CoopMessages.BattleTransitionAction action){
   action(battle,e,action,action==CoopMessages.BattleTransitionAction.RETURN_BEGIN?"WIN":"");
  }
  void action(String battle,End e,CoopMessages.BattleTransitionAction action,String reason){
   assertTrue(h.co.relayControl(CoopMessages.battleTransition(h.session.sessionId(),1,now.get(),
           "st1."+battle,battle,action,reason,"enemy","Corvus","npc").withSenderId(e.id())));
  }
  void originalResult(CoopDelegatedBattleCoordinator.Binding b,String outcome) {
   int count=h.settled;
   var res=new CoopBattleResult(b.battleId(),b.authority(),outcome,4,List.of(b.target()),List.of());
   var message=CoopMessages.battleResult(h.session.sessionId(),4,now.get(),b.battleId(),b.authority(),outcome,4,res.encodeBody())
     .withSenderId(b.authority());
   assertTrue(h.co.admitWorldEvidence(message,false));assertEquals(count,h.settled);
   assertTrue(h.co.admitWorldEvidence(message,true));assertTrue(h.co.admitWorldEvidence(message,true));
   assertEquals(1,h.missionWrites);assertEquals(count+1,h.settled);
  }
  void active(String id){action(id,b,CoopMessages.BattleTransitionAction.ACCEPT);action(id,a,CoopMessages.BattleTransitionAction.START);action(id,b,CoopMessages.BattleTransitionAction.SCENE_READY);action(id,a,CoopMessages.BattleTransitionAction.COMMIT);}
  void loss(String id){assertTrue(h.co.relayControl(CoopMessages.allyBattleResult(h.session.sessionId(),1,1,"shared:"+id+":"+b.id(),a.id(),new CoopAllyBattleOutcome(b.id(),List.of("lost"),List.of())).withSenderId(a.id())));}
  public void close(){Global.setSector(old);}
 }

 public static void verifyCrossCommissionBattle(SectorAPI sector, String initiatorFaction, String allyFaction,
                                                Runnable verifyWorld) {
  try (var r = new Rig(3, sector)) {
   @SuppressWarnings("unchecked")
   var commissions = (Map<String, String>) r.saved.computeIfAbsent("coop.career.commissions.v1", ignored -> new LinkedHashMap<>());
   commissions.put(r.a.id(), coop.compat.CoopNexCommandLedger.json(Map.of("faction", initiatorFaction)));
   commissions.put(r.b.id(), coop.compat.CoopNexCommandLedger.json(Map.of("faction", allyFaction)));
   var original = Map.copyOf(commissions);
   assertEquals(initiatorFaction, coop.career.PersonalCommissions.forPlayer(sector, r.a.id()));
   assertEquals(allyFaction, coop.career.PersonalCommissions.forPlayer(sector, r.b.id()));
   String id = r.invite();
   assertEquals(Set.of(r.a.id(), r.b.id()), r.b.binding.players());
   assertEquals(r.a.id(), r.b.binding.authority());
   r.active(id);
   verifyWorld.run();
   assertEquals(original, commissions);
   r.action(id, r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.loss(id);
   r.action(id, r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(id, r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   r.deliver(r.h, r.a);
   r.deliver(r.h, r.b);
   assertEquals(1, r.h.settled);
   assertEquals(Set.of(r.a.id(), r.b.id()), r.h.rewardPlayers);
   assertEquals(original, commissions);
   verifyWorld.run();
  }
 }

 @Test void originalPatrolKeepsItsOrderThroughAnActualSingletonRound() {
  try (var r = new Rig()) {
   r.h.net.connected.removeAll(Set.of(r.b.id(),r.c.id()));
   r.a.protectedTarget = r.h.protectedTarget = "npc";
   r.a.requestedPatrolSeq = 19;
   r.h.patrolBaseline = null;
   assertTrue(r.h.co.offer("npc", r.a.id(), 19, "patrol", "Corvus"));
   r.deliver(r.h,r.a);
   assertNull(r.a.binding);
   assertEquals(0,r.h.solo);
   r.h.patrolBaseline = "owner-verified roster";
   r.h.co.tick(null);
   r.deliver(r.h,r.a);
   assertNotNull(r.a.binding);
   assertEquals(Set.of(r.a.id()), r.a.binding.players());
   assertEquals(r.h.patrolBaseline,r.a.installedPatrol);
   String round = r.a.binding.battleId();
   r.action(round,r.a,CoopMessages.BattleTransitionAction.START);
   r.action(round,r.a,CoopMessages.BattleTransitionAction.COMMIT);
   r.now.addAndGet(25_000);
   r.h.co.tick(null);
   assertTrue(r.h.fault.isEmpty());
   r.action(round,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.action(round,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   assertEquals(1,r.h.settled);
   assertEquals(Set.of(r.a.id()),r.h.rewardPlayers);
   assertNull(r.h.binding);
  }
 }

 @Test void soleGuestCannotInstallAProtectedPatrolForAnOlderInvitation() {
  try (var r = new Rig()) {
   r.h.net.connected.removeAll(Set.of(r.b.id(),r.c.id()));
   r.a.protectedTarget = r.h.protectedTarget = "npc";
   r.h.patrolBaseline = "owner-verified roster";
   r.a.requestedPatrolSeq = 20;
   assertTrue(r.h.co.offer("npc",r.a.id(),19,"patrol","Corvus"));
   assertThrows(IllegalArgumentException.class, () -> r.deliver(r.h,r.a));
   assertNull(r.a.binding);
   assertTrue(r.a.installedPatrol.isEmpty());
  }
 }

 @Test void delegatedBindingContainsOnlyGuestSeatsAndCapsAtThreeWhileHostStaysOnCampaign(){
  var guests=Set.of("guest-a","guest-b","guest-c");
  var leases=Map.of("guest-a","lease-a","guest-b","lease-b","guest-c","lease-c");
  var binding=new CoopDelegatedBattleCoordinator.Binding("battle","guest-a",guests,leases,"target","enemy","Corvus","permit");
  assertEquals(3,binding.players().size());
  assertEquals(Set.of("guest-b","guest-c"),binding.replicas());
  assertFalse(binding.players().contains("room-host"));
  var fiveClientGuestRoster=Set.of("guest-a","guest-b","guest-c","guest-d");
  var fiveLeases=Map.of("guest-a","lease-a","guest-b","lease-b","guest-c","lease-c","guest-d","lease-d");
  assertThrows(IllegalArgumentException.class,()->new CoopDelegatedBattleCoordinator.Binding(
          "battle-5","guest-a",fiveClientGuestRoster,fiveLeases,"target","enemy","Corvus","permit"));
 }
 @Test void fourPlayersExplicitConsentKeepsHostAndCOutAndFixesAuthorityToInitiator(){try(var r=new Rig()){String id=r.invite();assertEquals(r.a.id(),r.a.binding.authority());assertEquals(Set.of(r.a.id(),r.b.id()),r.a.binding.players());assertEquals(r.a.binding,r.b.binding);assertNull(r.h.binding);assertNull(r.c.binding);assertEquals(r.a.binding.players(),r.h.rewardPlayers);assertTrue(CoopBattleIdentity.belongsTo(id,r.h.session.sessionId(),r.a.id()));}}
 @Test void transitionsAndReturnJournalMustCompleteBeforeRewards(){try(var r=new Rig()){String id=r.invite();r.active(id);assertEquals(0,r.h.settled);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);r.loss(id);r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);assertEquals(1,r.h.settled);assertTrue(r.saved.keySet().contains("coop.delegatedBattleJournal.v1"));}}
 @Test void stockDerelictTerminalOnlyEntersOriginalActorOnHostSettledWinAndTheirCurrentLease() {
  try (var r = new Rig()) {
   String id = r.invite("defender-entity:probe");
   r.active(id);
   var proof = new DelegatedReceipt(r.h.id(), r.a.id(), id, r.a.binding.target(), "original-host-roster");
   r.h.derelictProof = proof;
   r.a.co.reportTargetDefeat(id, proof.target(), true, Set.of("one", "two"));
   r.deliver(r.a, r.h);
   r.deliver(r.h, r.a);
   assertTrue(r.a.derelictReceived.isEmpty(), "ordinary ROUND_DEFEAT_ACK never confirms the named callback");
   r.action(id, r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.loss(id);
   r.action(id, r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(id, r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   r.deliver(r.h, r.a);
   r.deliver(r.h, r.b);
   assertEquals(List.of(proof), r.a.derelictReceived);
   assertTrue(r.b.derelictReceived.isEmpty());
   r.b.co.requestNativeDerelictTerminal(proof);
   r.deliver(r.b, r.h);
   r.deliver(r.h, r.b);
   assertTrue(r.b.derelictReceived.isEmpty());
   r.a.co.requestNativeDerelictTerminal(proof);
   r.deliver(r.a, r.h);
   r.deliver(r.h, r.a);
   assertEquals(List.of(proof, proof), r.a.derelictReceived, "exact durable proof can be queried after reconnect");
  }
 }
 @Test void missingFinalLossBlocksSettlementInsteadOfMintingRewards(){
  try(var r=new Rig(3)){
   String id=r.invite();r.active(id);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   assertEquals(0,r.h.settled);var journal=(Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1");
   assertEquals("LOSS_PENDING",journal.get(id+":returnWaiting"));
   r.now.addAndGet(61000);r.h.co.tick(null);
   assertTrue(journal.containsKey(id+":fault"));assertEquals(0,r.h.settled);
  }
 }
 @Test void bInputTravelsThroughRoomHostToAOnlyAndKeepsOwnerLease(){try(var r=new Rig()){String id=r.invite();r.active(id);var input=new CoopCombatInputCommand(r.h.session.sessionId(),id,r.b.id(),r.b.session.peerSessionId(),1,1,new CoopBattleEntityId(r.b.id(),"ship").wireKey(),0,0,0,1,-1,false,false,"");var d=CoopMessages.parseDatagram(CoopMessages.datagram("s","b",CoopMessages.Type.COMBAT_INPUT,1,1,input.encodeBody()));assertTrue(r.h.co.relayDatagram(r.b.id(),d));assertEquals(1,r.h.net.udp.size());assertEquals(r.a.id(),r.h.net.udp.get(0).to());assertEquals(input,CoopCombatInputCommand.decodeBody(CoopMessages.parseDatagram(r.h.net.udp.get(0).data()).sections().get(0).body()));}}
 @Test void aFramesReachOnlySupportingBWithAuthenticatedHostEnvelope(){try(var r=new Rig()){String id=r.invite();r.active(id);var frame=new CoopCombatAuthorityFrame(r.h.session.sessionId(),id,r.a.id(),1,1,List.of(),List.of(),List.of(),List.of(),List.of(),List.of());for(String packet:CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame,"s","a",1))assertTrue(r.h.co.relayDatagram(r.a.id(),CoopMessages.parseDatagram(packet)));assertFalse(r.h.net.udp.isEmpty());var assembler=new CoopCombatAuthorityFrameAssembler(r.h.session.sessionId(),id,r.a.id());Optional<CoopCombatAuthorityFrame> got=Optional.empty();for(var p:r.h.net.udp){assertEquals(r.b.id(),p.to());var d=CoopMessages.parseDatagram(p.data());assertEquals(CoopMessages.wireToken(r.h.id()),d.senderId());var s=d.sections().get(0);got=assembler.accept(r.a.id(),s.body(),s.chunk(),2);}assertEquals(frame,got.orElseThrow());}}
 @Test void nonparticipantCannotInjectInputIntoBattle(){try(var r=new Rig()){String id=r.invite();r.active(id);var input=new CoopCombatInputCommand(r.h.session.sessionId(),id,r.b.id(),r.b.session.peerSessionId(),1,1,new CoopBattleEntityId(r.b.id(),"ship").wireKey(),0,0,0,1,-1,false,false,"");r.h.co.relayDatagram(r.c.id(),CoopMessages.parseDatagram(CoopMessages.datagram("s","c",CoopMessages.Type.COMBAT_INPUT,1,1,input.encodeBody())));assertTrue(r.h.net.udp.isEmpty());}}
 @Test void disconnectedAuthorityFaultsBattleWithoutPromotingB(){try(var r=new Rig()){String id=r.invite();r.active(id);r.h.net.connected.remove(r.a.id());r.now.set(2000);r.h.co.tick(null);r.deliver(r.h,r.b);assertFalse(r.b.co.faulted());r.now.set(62001);r.h.co.tick(null);r.deliver(r.h,r.b);assertTrue(r.b.co.faulted());assertEquals(r.a.id(),r.b.co.binding().authority());assertEquals(0,r.h.settled);}}
 @Test void expiredAuthorityReleasesOnlyItsCommittedReplicaAndRetriesUntilTheNativeReturn() throws Exception {
  try (var r = new Rig()) {
   String battle = r.invite();
   r.active(battle);
   r.deliver(r.h, r.b);
   r.h.net.connected.remove(r.a.id());
   r.now.set(2000); r.h.co.tick(null);
   r.now.set(61_999); r.h.co.tick(null);
   assertTrue(cancellations(r).isEmpty());
   r.now.set(63_000); r.h.co.tick(null);
   var sent = cancellations(r);
   assertEquals(1, sent.size());
   var control = sent.get(0).m();
   assertEquals(r.b.id(), sent.get(0).to());
   assertEquals("AUTHORITY_EXPIRED", CoopMessages.payload(control).requiredString("cause"));
   r.b.co.handle(new CoopMessages.Message(control.type(), control.sessionId(), control.seq(), control.sentAtMillis(),
           control.payloadJson(), r.c.id()));
   var oldLease = new org.json.JSONObject(control.payloadJson()).put("lease", "retired");
   r.b.co.handle(new CoopMessages.Message(control.type(), control.sessionId(), control.seq(), control.sentAtMillis(),
           oldLease.toString(), r.h.id()));
   assertTrue(r.b.neutralExits.isEmpty());
   // Simulate loss of the first valid command.
   r.h.net.wire.removeAll(sent);
   r.deliver(r.h,r.b);
   assertTrue(r.b.neutralExits.isEmpty());
   r.now.addAndGet(2001); r.h.co.tick(null); r.deliver(r.h,r.b);
   assertEquals(List.of(battle), r.b.neutralExits);
   assertEquals(Set.of(r.a.id(),r.b.id()), r.b.co.binding().players());
   assertEquals(r.a.id(), r.b.co.binding().authority());
   assertEquals(0, r.h.settled); assertTrue(r.c.neutralExits.isEmpty());
   assertEquals("",r.h.co.saveProof(r.b.id(),"cancel/b"));
   assertTrue(r.b.co.needsOriginalScene());
   r.b.co.cancelledSceneReturned(battle); r.deliver(r.b,r.h);
   assertEquals(List.of(battle + "/" + r.b.id()), r.h.acknowledgedExits);
   var proof=r.h.co.saveProof(r.b.id(),"cancel/b");
   assertTrue(r.b.co.needsOriginalScene("another",proof));
   assertFalse(r.b.co.needsOriginalScene("cancel/b",proof));
   assertEquals("",r.h.co.saveProof(r.a.id(),"cancel/a"));
   r.now.addAndGet(2001); r.h.co.tick(null);
   assertTrue(cancellations(r).isEmpty()); assertEquals(0, r.h.settled);
  }
 }
 static List<Wire> cancellations(Rig r) {
  return r.h.net.wire.stream().filter(w -> w.m().type()==CoopMessages.Type.DELEGATED_BATTLE
          && CoopMessages.payload(w.m()).requiredString("action").equals("CANCEL_SCENE")).toList();
 }
 @Test void returnAlreadyBegunSurvivesAuthorityExpiryWithoutANeutralExit() {
  try (var r = new Rig()) {
   String battle=r.invite();r.active(battle);
   r.action(battle,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.h.net.connected.remove(r.a.id());
   r.now.set(2000);r.h.co.tick(null);r.now.set(62_001);r.h.co.tick(null);r.deliver(r.h,r.b);
   assertTrue(cancellations(r).isEmpty());
   assertTrue(r.b.neutralExits.isEmpty());assertEquals(0,r.h.settled);
  }
 }
 @Test void stalledHostCannotReleaseALiveBountyOnItsFirstFrameBack() {
  try (var r = new Rig()) {
   String round = r.invite("96ae");
   r.active(round);
   r.h.co.tick(null);
   r.now.addAndGet(24_000);
   r.h.co.tick(null);
   r.deliver(r.h, r.a);
   assertFalse(r.a.co.faulted());
   assertEquals(r.a.id(), r.h.co.otherEncounterOwner("96ae", r.c.id()));
   assertEquals("", r.h.co.otherEncounterOwner("96ae", r.b.id()));
   assertEquals("", r.h.co.otherEncounterOwner("unrelated", r.c.id()));
   for (int i = 0; i < 16; i++) {
    r.now.addAndGet(1000);
    r.h.co.tick(null);
   }
   r.deliver(r.h, r.a);
   assertFalse(r.a.co.faulted(), "frame timeout keeps the committed authority through return or real disconnect");
   assertTrue(r.h.co.holdsAuthorityEnd(round,r.a.id(),r.now.get()));
   assertEquals(r.a.id(), r.h.co.otherEncounterOwner("96ae", r.c.id()));
   assertEquals(0, r.h.settled);
  }
 }

 @Test void spectatorMirrorCannotClaimOrPauseAnActiveGuestBounty() throws Exception {
  var previousSettings = Global.getSettings();
  Global.setSettings(coop.testing.ApiProxies.whiteSettings());
  try (var r = new Rig()) {
   String round = r.invite("96ae");
   r.active(round);
   r.h.session.recordSeedLock(123, "seed", "fp");
   var pump = new CoopNetPump(r.h.net, r.h.session, r.now::get);
   try {
    var delegated = CoopBattleBridge.class.getDeclaredField("delegated");
    delegated.setAccessible(true);
    var bridge = CoopNetPump.class.getDeclaredField("battleBridge");
    bridge.setAccessible(true);
    delegated.set(bridge.get(pump), r.h.co);
    var claim = CoopNetPump.class.getDeclaredMethod("arbitrateInteractionClaim", CoopMessages.Message.class);
    claim.setAccessible(true);
    var pause = CoopNetPump.class.getDeclaredMethod("applyPauseIntent", CoopMessages.Message.class);
    pause.setAccessible(true);
    var gateField = CoopNetPump.class.getDeclaredField("interactionGate");
    gateField.setAccessible(true);
    var gate = (coop.interaction.CoopInteractionGate)gateField.get(pump);
    String spectator = r.c.id(), sid = r.h.session.sessionId();
    var memory = new com.fs.starfarer.campaign.rules.Memory();
    memory.set(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG, "96ae");
    var mirror = api(CampaignFleetAPI.class, (m,x) -> m.equals("getMemoryWithoutUpdate") ? memory : m.equals("getId") ? "c6d9" : null);
    var dialog = api(InteractionDialogAPI.class, (m,x) -> m.equals("getInteractionTarget") ? mirror : null);
    String target = CoopBattleBridge.guestFleetInteractionTarget(dialog);
    assertEquals("96ae", target);
    pause.invoke(pump, CoopMessages.pauseIntent(sid, 1, 1, CoopMessages.PauseSource.SCREEN, true, 1, target).withSenderId(spectator));
    assertFalse(pump.pauseCoordinatorForBridge().guestScreenPauseIntent(spectator));
    claim.invoke(pump, CoopMessages.interactionClaim(sid, 2, 1, "c6d9", "Scuttle", spectator, target).withSenderId(spectator));
    assertNull(gate.holderOf("c6d9"));
    pause.invoke(pump, CoopMessages.pauseIntent(sid, 3, 1, CoopMessages.PauseSource.SCREEN, true, 2, "another").withSenderId(spectator));
    assertTrue(pump.pauseCoordinatorForBridge().guestScreenPauseIntent(spectator));
    claim.invoke(pump, CoopMessages.interactionClaim(sid, 4, 1, "other-local", "other", spectator, "another").withSenderId(spectator));
    assertEquals(spectator, gate.holderOf("other-local"));
    assertEquals(r.a.id(), r.h.co.otherEncounterOwner(target, spectator));
   } finally { pump.close(); }
  } finally { Global.setSettings(previousSettings); }
 }

 @Test void silentAttachedInitiatorKeepsTheTargetUntilItsActualLeaseExpires() {
  try (var r = new Rig()) {
   String round = r.invite("96ae"); r.active(round);
   r.h.net.lastTcp.put(r.a.id(), r.now.get());
   for (int i = 0; i < 31; i++) {
    r.now.addAndGet(1000); r.h.co.tick(null);
   }
   r.deliver(r.h,r.b);
   assertFalse(r.b.co.faulted());
   assertEquals(r.a.id(),r.h.co.otherEncounterOwner("96ae",r.c.id()));
   r.h.net.connected.remove(r.a.id());
   r.now.addAndGet(1000); r.h.co.tick(null);
   r.now.addAndGet(59_000); r.h.co.tick(null);
   assertTrue(cancellations(r).isEmpty());
   r.now.addAndGet(1001); r.h.co.tick(null);
   r.deliver(r.h,r.b);
   assertEquals(List.of(round),r.b.neutralExits);
   assertEquals("",r.h.co.otherEncounterOwner("96ae",r.c.id()));
   assertEquals(0,r.h.settled);
  }
 }
 @Test void restoredFramesWithinALiveLeaseContinueTheSameCommittedRound() {
  try (var r = new Rig()) {
   String round = r.invite("96ae"); r.active(round);
   r.h.net.lastTcp.put(r.a.id(),r.now.get());
   for (int i=0;i<24;i++) {r.now.addAndGet(1000);r.h.co.tick(null);}
   r.h.net.connected.remove(r.a.id()); r.now.addAndGet(1000); r.h.co.tick(null);
   r.h.net.connected.add(r.a.id()); r.now.addAndGet(4000); r.h.net.lastTcp.put(r.a.id(),r.now.get()); r.h.co.tick(null);
   var frame = new CoopCombatAuthorityFrame(r.h.session.sessionId(),round,r.a.id(),1,1,List.of(),List.of(),List.of(),List.of(),List.of(),List.of());
   for (String datagram:CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame,"s","a",1))
    assertTrue(r.h.co.relayDatagram(r.a.id(),CoopMessages.parseDatagram(datagram)));
   assertTrue(r.h.net.udp.isEmpty(),"a socket without a new authenticated lease cannot resume the original round");
   String old=r.a.session.peerSessionId();
   String renewed=CoopMultiplayerLifecycle285Test.renew(r,r.a);
   assertNotEquals(old,renewed);
   r.now.addAndGet(1001);r.h.net.lastTcp.put(r.a.id(),r.now.get());r.h.co.tick(null);
   var nextFrame = new CoopCombatAuthorityFrame(r.h.session.sessionId(),round,r.a.id(),2,2,List.of(),List.of(),List.of(),List.of(),List.of(),List.of());
   for (String datagram:CoopCombatAuthorityFrameTransfer.encodeDatagrams(nextFrame,"s","a",2))
    assertTrue(r.h.co.relayDatagram(r.a.id(),CoopMessages.parseDatagram(datagram)));
   r.deliver(r.h,r.b);
   assertFalse(r.h.net.udp.isEmpty()); assertFalse(r.b.co.faulted());
   assertTrue(r.b.neutralExits.isEmpty()); assertEquals(0,r.h.settled);
   assertEquals(r.a.id(),r.h.co.otherEncounterOwner("96ae",r.c.id()));
  }
 }
 @Test void confirmedFrameFaultStillObservesALaterLossOfTheOriginalAuthority() {
  try (var r = new Rig()) {
   String round = r.invite(); r.active(round); r.now.set(16_002); r.h.co.tick(null);
   r.deliver(r.h,r.b); assertFalse(r.b.co.faulted()); assertTrue(r.b.neutralExits.isEmpty());
   assertTrue(r.h.co.holdsAuthorityEnd(round,r.a.id(),r.now.get()));
   r.h.net.connected.remove(r.a.id()); r.now.addAndGet(1000); r.h.co.tick(null);
   r.now.addAndGet(60_001); r.h.co.tick(null); r.deliver(r.h,r.b);
   assertEquals(List.of(round),r.b.neutralExits); assertTrue(r.c.neutralExits.isEmpty());
   assertEquals(0,r.h.settled);
  }
 }
 @Test void authenticatedLossDisplayDoesNotPostAssets(){
  try(var r=new Rig(3)){
   String id=r.invite();r.active(id);
   var destroyed=new CoopCasualtyNotices.Status(1,"original-1","Crom Cruach",CoopBattleStatus.ShipState.DESTROYED);
   var disabled=new CoopCasualtyNotices.Status(0,"original-2","Itzli",CoopBattleStatus.ShipState.DISABLED);
   r.b.co.reportCasualty(destroyed);r.deliver(r.b,r.h);r.deliver(r.h,r.b);assertTrue(r.b.notices.isEmpty());
   r.a.co.reportCasualty(destroyed);r.a.co.reportCasualty(destroyed);r.a.co.reportCasualty(disabled);
   r.deliver(r.a,r.h);r.deliver(r.h,r.b);
   assertEquals(List.of("权威战损 "+destroyed.display(),"权威战损 "+disabled.display()),r.b.notices);
   assertEquals(0,r.h.settled);
  }
 }
 @Test void stalledStreamRetainsAuthorityAndOnlyACompleteReturnSettles(){
  for(String verdict:List.of("WIN","LOSS"))try(var r=new Rig(3)){
   String id=r.invite();r.active(id);
   for(long time:List.of(16002L,98840L,1500000L)){
    r.now.set(time);r.h.co.tick(null);r.deliver(r.h,r.a);r.deliver(r.h,r.b);
    assertFalse(r.a.co.faulted());assertFalse(r.b.co.faulted());
    assertTrue(r.h.co.holdsAuthorityEnd(id,r.a.id(),time));assertFalse(r.h.co.holdsAuthorityEnd(id,r.b.id(),time));
    assertEquals(0,r.h.settled);
   }
   var begin=CoopMessages.BattleTransitionAction.RETURN_BEGIN;
   var commit=CoopMessages.BattleTransitionAction.RETURN_COMMIT;
   r.action(id,r.a,begin,verdict);
   assertThrows(IllegalArgumentException.class,()->r.action(id,r.a,begin,verdict.equals("WIN")?"LOSS":"WIN"));
   r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(id,r.a,commit);r.action(id,r.a,commit);
   assertEquals(0,r.h.settled);
   r.loss(id);r.loss(id);r.action(id,r.a,commit);
   assertEquals(1,r.h.settled);
   System.out.println("D17-20 stalled authority kept, conflict refused, delayed loss replay and return commit "+verdict+" settled once");
  }
 }
 @Test void unsolicitedConfigurationCannotPullGuestIntoCombat()throws Exception{try(var r=new Rig()){String id=r.invite();var config=r.a.binding;var body=new org.json.JSONObject().put("action","CONFIG").put("battle",id);assertThrows(IllegalArgumentException.class,()->r.c.co.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,r.h.session.sessionId(),1,1,body.toString(),r.h.id())));assertNull(r.c.co.binding());}}
 @Test void returnAnchorRestoresLocationCoordinatesAndFacingOnlyOnce(){LocationAPI[] location=new LocationAPI[1];Vector2f at=new Vector2f(40,50);float[] facing={70};int[] adds={0};var original=api(LocationAPI.class,(m,a)->{if(m.equals("addEntity")){adds[0]++;location[0]=(LocationAPI)null;}return m.equals("getId")?"origin":null;});location[0]=original;var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getLocation"->at;case "getContainingLocation"->location[0];case "getFacing"->facing[0];case "setFacing"->{facing[0]=(float)a[0];yield null;}default->null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:null);var anchor=CoopBattleReturnAnchor.capture(sector);at.set(900,900);facing[0]=0;location[0]=api(LocationAPI.class,(m,a)->null);anchor.restore();assertEquals(new Vector2f(40,50),at);assertEquals(70,facing[0]);assertEquals(1,adds[0]);at.set(8,9);anchor.restore();assertEquals(new Vector2f(8,9),at);}
 static void set(Object object,String field,Object value)throws Exception{coop.testing.CoopBattleStreamTestFields.set(object,field,value);}
 static Object get(Object object,String field)throws Exception{return coop.testing.CoopBattleStreamTestFields.get(object,field);}
 static CoopBattleBridge bridge(End end,AtomicLong now)throws Exception{
  var bridge=new CoopBattleBridge(end.net,end.session,now::get,new coop.time.CoopSharedPauseCoordinator());
  set(bridge,"delegated",end.co);var b=end.co.binding();var model=new CoopBattleTransition(end.session.sessionId(),"st1."+b.battleId(),b.battleId(),b.authority(),b.replicas(),1);
  model.apply(CoopBattleTransition.Action.OFFER,b.authority(),"",1);for(String id:b.replicas())model.apply(CoopBattleTransition.Action.ACCEPT,id,"",1);
  model.apply(CoopBattleTransition.Action.START,b.authority(),"",1);for(String id:b.replicas())model.apply(CoopBattleTransition.Action.SCENE_READY,id,"",1);model.apply(CoopBattleTransition.Action.COMMIT,b.authority(),"",1);
  set(bridge,"sharedBattleTransition",model);set(bridge,"localBattleActive",true);set(bridge,"sawCombatFrame",true);set(bridge,"localBattleSharesTransition",true);return bridge;
 }
 @Test void realBridgeAdmitsRelayedBInputOnGuestAAndAssemblesAFrameOnGuestB()throws Exception{try(var r=new Rig()){
  String id=r.invite();r.active(id);var a=bridge(r.a,r.now);var b=bridge(r.b,r.now);assertTrue(a.isBattleAuthority());assertFalse(b.isBattleAuthority());
  var input=new CoopCombatInputCommand(r.h.session.sessionId(),id,r.b.id(),r.b.session.peerSessionId(),1,1,new CoopBattleEntityId(r.b.id(),"ship").wireKey(),0,0,0,1,-1,false,false,"");
  assertTrue(a.routeDelegatedDatagram(r.h.id(),CoopMessages.parseDatagram(CoopMessages.datagram("s","h",CoopMessages.Type.COMBAT_INPUT,1,1,input.encodeBody())),1));assertEquals(1,((Deque<?>)get(a,"queuedCombatInputs")).size());
  var frame=new CoopCombatAuthorityFrame(r.h.session.sessionId(),id,r.a.id(),1,1,List.of(),List.of(),List.of(),List.of(),List.of(),List.of());
  for(String packet:CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame,"s","a",1))r.h.co.relayDatagram(r.a.id(),CoopMessages.parseDatagram(packet));
  for(var packet:r.h.net.udp)b.routeDelegatedDatagram(r.h.id(),CoopMessages.parseDatagram(packet.data()),1);assertEquals(frame,get(b,"latestRemoteAuthorityFrame"));
 }}

 @Test void realAuthorityBridgeRetainsFinalShipJournalDuringReturnFrames()throws Exception{try(var r=new Rig()){
  String id=r.invite();var bridge=bridge(r.a,r.now);var journal=(CoopCombatParticipantJournal)get(bridge,"participantJournal");
  var ship=api(com.fs.starfarer.api.combat.ShipAPI.class,(m,a)->switch(m){case "getHitpoints"->50f;case "getMaxHitpoints"->100f;case "getCurrentCR"->.4f;default->null;});
  journal.observe(List.of(ship),s->new CoopBattleEntityId(r.b.id(),"member").wireKey());
  var model=(CoopBattleTransition)get(bridge,"sharedBattleTransition");model.apply(CoopBattleTransition.Action.RETURN_BEGIN,r.a.id(),"WIN",1);set(bridge,"combatAuthorityCaptureBattleId",id);
  var drive=CoopBattleBridge.class.getDeclaredMethod("driveCombatPilotInput",com.fs.starfarer.api.combat.CombatEngineAPI.class,long.class);drive.setAccessible(true);drive.invoke(bridge,api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->null),2L);
  var result=journal.finish();assertEquals(1,result.size());assertEquals(.5f,result.get(0).survivors().get(0).hullFraction());assertEquals(r.b.id(),result.get(0).ownerPlayerId());
 }}

 @Test void onlyTheSealedPreparedPatrolAndItsActualOutcomeMayFinalizeTheRoom() {
     try (var r = new Rig()) {
         r.h.patrolBaseline = "verified native patrol";
         String round = r.invite("lionsguard");
         var win = new CoopBattleResult(round,r.a.id(),"WIN",1,List.of("lionsguard"),List.of());
         var loss = new CoopBattleResult(round,r.a.id(),"LOSS",1,List.of("lionsguard"),List.of());
         r.active(round);
         assertEquals("lionsguard",r.h.co.preparedPatrolTarget(round));
         assertFalse(r.h.co.acceptsPatrolReturn(win,"lionsguard"));
         r.action(round,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
         r.loss(round);
         r.action(round,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
         r.action(round,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
         assertTrue(r.h.co.acceptsPatrolReturn(win,"lionsguard"));
         assertFalse(r.h.co.acceptsPatrolReturn(loss,"lionsguard"));
         assertFalse(r.h.co.acceptsPatrolReturn(win,"another"));
         r.h.co.campaignResultApplied(round);
         assertFalse(r.h.co.acceptsPatrolReturn(win,"lionsguard"));
     }
 }
 @Test void patrolReadbackBlocksConfigurationAndNoResponseReleasesTheTarget() {
     for (boolean responds : List.of(true,false)) try (var r = new Rig()) {
         var released = new ArrayList<String>();
         r.h.releaseTargets = released::add;
         r.h.patrolBaseline = null;
         assertTrue(r.h.co.offer("native-patrol",r.a.id(),1,"Lion's Guard","Askonia"));
         r.deliver(r.h,r.a); r.deliver(r.h,r.b); r.deliver(r.h,r.c);
         r.b.co.decide(r.invited(r.b),true); r.c.co.decide(r.invited(r.c),false);
         r.deliver(r.b,r.h); r.deliver(r.c,r.h); r.deliver(r.h,r.a);
         assertNull(r.a.binding); assertNull(r.h.rewardPlayers);
         r.now.set(46000); r.h.co.tick(null);
         assertTrue(released.isEmpty()); assertNull(r.h.rewardPlayers);
         if (responds) {
             r.h.patrolBaseline = "verified native roster";
             r.now.set(48000); r.h.co.tick(null); r.deliver(r.h,r.a); r.deliver(r.h,r.b); r.deliver(r.h,r.c);
             assertEquals(Set.of(r.a.id(),r.b.id()), r.a.binding.players());
             assertEquals(r.h.patrolBaseline, r.b.installedPatrol); assertEquals(r.h.patrolBaseline, r.a.installedPatrol);
             assertEquals("", r.c.installedPatrol); assertTrue(released.isEmpty());
         } else {
             r.now.set(65000); r.h.co.tick(null); r.deliver(r.h,r.a);
             assertNull(r.h.rewardPlayers); assertNull(r.a.binding); assertEquals(1,released.size());
         }
     }
 }
 @Test void bothDeclinesReleaseOnlyInitiatorToExistingSoloPath(){try(var r=new Rig()){assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.deliver(r.h,r.c);r.b.co.decide(r.invited(r.b),false);r.c.co.decide(r.invited(r.c),false);r.deliver(r.b,r.h);r.deliver(r.c,r.h);assertEquals(1,r.h.solo);assertNull(r.h.rewardPlayers);assertNull(r.a.co.binding());}}
 @Test void unansweredInvitationCancelsAcceptedPlayersInsteadOfStartingWithoutC(){try(var r=new Rig()){assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.deliver(r.h,r.c);r.b.co.decide(r.invited(r.b),true);r.deliver(r.b,r.h);r.now.set(45002);r.h.co.tick(null);r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.deliver(r.h,r.c);assertNull(r.a.co.binding());assertNull(r.b.co.binding());assertNull(r.c.co.binding());assertEquals(0,r.h.solo);assertNull(r.h.rewardPlayers);assertTrue(((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).keySet().stream().anyMatch(k->k.toString().endsWith(":fault")));}}
 @Test void threeGuestsNeedBothSceneConfirmationsBeforeAuthorityCommit(){try(var r=new Rig()){assertTrue(r.h.co.offer("npc",r.a.id(),1,"enemy","Corvus"));r.deliver(r.h,r.a);r.deliver(r.h,r.b);r.deliver(r.h,r.c);r.b.co.decide(r.invited(r.b),true);r.c.co.decide(r.invited(r.c),true);r.deliver(r.b,r.h);r.deliver(r.c,r.h);r.deliver(r.h,r.a);String id=r.a.binding.battleId();r.action(id,r.b,CoopMessages.BattleTransitionAction.ACCEPT);r.action(id,r.c,CoopMessages.BattleTransitionAction.ACCEPT);r.action(id,r.a,CoopMessages.BattleTransitionAction.START);r.action(id,r.b,CoopMessages.BattleTransitionAction.SCENE_READY);assertThrows(IllegalStateException.class,()->r.action(id,r.a,CoopMessages.BattleTransitionAction.COMMIT));r.action(id,r.c,CoopMessages.BattleTransitionAction.SCENE_READY);r.action(id,r.a,CoopMessages.BattleTransitionAction.COMMIT);assertEquals(3,r.a.binding.players().size());}}
 @Test void staleLeaseDoesNotControlAuthorityShip(){try(var r=new Rig()){String id=r.invite();r.active(id);var input=new CoopCombatInputCommand(r.h.session.sessionId(),id,r.b.id(),"expired-lease",1,1,new CoopBattleEntityId(r.b.id(),"ship").wireKey(),0,0,0,1,-1,false,false,"");r.h.co.relayDatagram(r.b.id(),CoopMessages.parseDatagram(CoopMessages.datagram("s","b",CoopMessages.Type.COMBAT_INPUT,1,1,input.encodeBody())));assertTrue(r.h.net.udp.isEmpty());}}
 @Test void d12IndependentTacticalIdSurvivesTheSilenceBeforeGrace(){
  for(String outcome:List.of("WIN","LOSS"))try(var r=new Rig(3)){
   String id=r.invite();r.active(id);
   String session=r.h.session.sessionId(),b=r.b.id();
   var tactical=CoopBattleIdentity.createId(session,b,559);
   var begin=CoopMessages.battleBegin(session,559,1,tactical,b,"Corvus","Fast Picket","npc",CoopMessages.BattleKind.PLAYER);
   assertFalse(r.h.co.replicaBattleNotice(begin.withSenderId(r.a.id())));
   assertTrue(r.h.co.replicaBattleNotice(begin.withSenderId(b)));
   r.now.set(291434);
   assertTrue(r.h.co.holdsAuthorityEnd(tactical,b,r.now.get()));
   assertFalse(r.h.co.holdsAuthorityEnd(tactical,r.a.id(),r.now.get()));
   assertFalse(r.h.co.holdsAuthorityEnd(CoopBattleIdentity.createId(session,b,560),b,r.now.get()));
   r.h.net.connected.remove(b);r.now.addAndGet(245);r.h.co.tick(null);
   assertTrue(r.h.co.holdsAuthorityEnd(tactical,b,r.now.get()));
   r.now.set(299332);var old=r.b.session.peerSessionId();
   assertNotEquals(old,CoopMultiplayerLifecycle285Test.renew(r,r.b));r.h.co.tick(null);
   r.now.set(721116);assertTrue(r.h.co.holdsAuthorityEnd(tactical,b,r.now.get()));
   r.loss(id);r.loss(id);assertEquals(0,r.h.settled);
   var journal=(Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1");
   var key=id+":loss:"+b;assertFalse(journal.containsKey(key));
   r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,outcome);
   var receipt=journal.get(key);assertNotNull(receipt);
   r.loss(id);assertEquals(receipt,journal.get(key));
   assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(CoopMessages.allyBattleResult(
      session,3,2,"shared:"+id+":"+b,r.a.id(),new CoopAllyBattleOutcome(b,List.of("conflict"),List.of())).withSenderId(r.a.id())));
   assertEquals(receipt,journal.get(key));
   r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   r.loss(id);assertEquals(1,r.h.settled);assertEquals(receipt,journal.get(key));
   System.out.println("D12/D19 phase="+outcome+" replica=559 graceGap=245ms newLease=true earlyWrites=0 committedWrites=1 replay=0 conflict=held");
  }
 }
 @Test void receivedBeforeReturnDoesNotAuthorizeTheRewardDeliveryPath() throws Exception{
  try(var r=new Rig(3)){
   String id=r.invite();r.active(id);
   String session=r.h.session.sessionId(),b=r.b.id();
   var tactical=CoopBattleIdentity.createId(session,b,559);
   assertTrue(r.h.co.replicaBattleNotice(CoopMessages.battleBegin(session,559,1,tactical,b,"Corvus","Fast Picket",
       "npc",CoopMessages.BattleKind.PLAYER).withSenderId(b)));
   var bridge=new CoopBattleBridge(r.h.net,r.h.session,r.now::get,new coop.time.CoopSharedPauseCoordinator());
   set(bridge,"delegated",r.h.co);
   var service=CoopBattleBridge.class.getDeclaredMethod("rewardService");service.setAccessible(true);
   var rewards=service.invoke(bridge);var relayField=rewards.getClass().getDeclaredField("lossRelay");relayField.setAccessible(true);
   @SuppressWarnings("unchecked") var relay=(java.util.function.Predicate<CoopMessages.Message>)relayField.get(rewards);
   var m=CoopMessages.allyBattleResult(session,1,1,"shared:"+id+":"+b,r.a.id(),new CoopAllyBattleOutcome(b,List.of("lost"),List.of())).withSenderId(r.a.id());
   assertFalse(relay.test(m),"staging is not owner authorization");
   assertTrue(r.h.co.relayControl(m),"direct control must still consume this packet");
   r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"LOSS");
   assertTrue(relay.test(m));
   assertEquals(m.payloadJson(),((Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1")).get(id+":loss:"+b));
   assertThrows(IllegalArgumentException.class,()->relay.test(CoopMessages.allyBattleResult(session,2,1,
          "shared:"+id+":"+b,r.a.id(),new CoopAllyBattleOutcome(b,List.of("conflict"),List.of())).withSenderId(r.a.id())));
   bridge.close();
  }
 }
 @Test void conflictingPreReturnLossCannotBecomeCleanOnThirdSend(){
  try(var r=new Rig(3)){
   String id=r.invite();r.active(id);
   String session=r.h.session.sessionId(),b=r.b.id();
   var tactical=CoopBattleIdentity.createId(session,b,559);
   assertTrue(r.h.co.replicaBattleNotice(CoopMessages.battleBegin(session,559,1,tactical,b,"Corvus","Fast Picket",
       "npc",CoopMessages.BattleKind.PLAYER).withSenderId(b)));
   r.loss(id);
   assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(CoopMessages.allyBattleResult(
       session,3,2,"shared:"+id+":"+b,r.a.id(),new CoopAllyBattleOutcome(b,List.of("conflict"),List.of())).withSenderId(r.a.id())));
   r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"LOSS");
   assertThrows(IllegalArgumentException.class,()->r.loss(id));
   var journal=(Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1");
   assertNotNull(journal.get(id+":earlyLossOriginal:"+b));
   assertNotNull(journal.get(id+":earlyLossConflict:"+b));
   assertFalse(journal.containsKey(id+":loss:"+b));
   assertEquals(0,r.h.settled);
  }
 }
 @Test void simultaneousOffersCannotStealWinnerByLateCancellation(){
  for (boolean reverse:List.of(false,true))for(boolean same:List.of(false,true))try(var r=new Rig(3)){
   End a=reverse?r.b:r.a, b=reverse?r.a:r.b;
   var h=r.h.co;
   String first="npc",other=same?"npc":"second";
   // Both requests exist before either invite reaches a guest. Dispatch both orderings.
   var incoming=List.<java.util.function.BooleanSupplier>of(
       ()->h.offer(first,a.id(),711,"enemy","Corvus"),
       ()->h.offer(other,b.id(),713,"enemy","Corvus"));
   assertTrue(incoming.get(0).getAsBoolean());
   assertFalse(incoming.get(1).getAsBoolean());
   assertFalse(h.cancelInvitationRequest(b.id(),other,713));
   assertFalse(h.cancelInvitationRequest(a.id(),first,713));
   r.deliver(r.h,a);r.deliver(r.h,b);
   String battle=r.invited(b);
   b.co.decide(battle,true);var accepted=b.net.wire.get(0);
   r.deliver(b,r.h);r.deliver(r.h,a);r.deliver(r.h,b);
   assertEquals(battle,a.binding.battleId());assertEquals(battle,b.binding.battleId());
   assertEquals(Set.of(a.id(),b.id()),a.binding.players());
   r.h.co.handle(accepted.m());
   assertFalse(h.cancelInvitationRequest(b.id(),other,713));
   r.action(battle,b,CoopMessages.BattleTransitionAction.ACCEPT);
   r.action(battle,a,CoopMessages.BattleTransitionAction.START);
   r.action(battle,b,CoopMessages.BattleTransitionAction.SCENE_READY);
   r.action(battle,a,CoopMessages.BattleTransitionAction.COMMIT);
   assertFalse(h.cancelInvitationRequest(a.id(),first,711));
   assertTrue(h.engaged(a.id()));assertTrue(h.engaged(b.id()));
   assertFalse(h.offer(other,b.id(),716,"enemy","Corvus"));
  }
 }
 @Test void prematureFinalJournalIsRejected(){try(var r=new Rig()){String id=r.invite();r.active(id);assertThrows(IllegalArgumentException.class,()->r.loss(id));assertEquals(0,r.h.settled);}}
 @Test void replayCannotChangeSealedFinalLossJournal(){try(var r=new Rig()){String id=r.invite();r.active(id);r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);r.loss(id);r.loss(id);assertThrows(IllegalArgumentException.class,()->r.h.co.relayControl(CoopMessages.allyBattleResult(r.h.session.sessionId(),1,1,"shared:"+id+":"+r.b.id(),r.a.id(),new CoopAllyBattleOutcome(r.b.id(),List.of("different"),List.of())).withSenderId(r.a.id())));}}

 @Test void delegatedKillNeedsTheAuthorityLeaseConfirmedWinAndOriginalPartyRoster() throws org.json.JSONException {
  try (var r = new Rig()) {
   String id = r.invite();
   r.h.commissionRosters = Map.of(r.a.id(), Set.of("a-ship"), r.b.id(), Set.of("b-ship"),
           r.c.id(), Set.of("c-ship"), r.h.id(), Set.of("h-ship"));
   r.active(id);
   r.h.commissionRosters = Map.of(r.b.id(), Set.of("late-ship"));
   var a = new CoopBattleEntityId(r.a.id(), "a-ship");
   var b = new CoopBattleEntityId(r.b.id(), "b-ship");
   r.a.co.reportTargetDefeat(id, "npc", false, Set.of("a-loss","b-loss","c-loss","late","h-loss"),
           Map.of("a-loss", a, "b-loss", b, "c-loss", new CoopBattleEntityId(r.c.id(), "c-ship"),
                  "late", new CoopBattleEntityId(r.b.id(), "late-ship"),
                  "h-loss", new CoopBattleEntityId(r.h.id(), "h-ship")));
   var original = r.a.net.wire.get(0).m();
   r.h.co.handle(new CoopMessages.Message(original.type(), original.sessionId(), original.seq(),
           r.now.get(), original.payloadJson(), r.b.id()));
   var staleBody = new org.json.JSONObject(original.payloadJson()).put("lease", "retired");
   r.h.co.handle(new CoopMessages.Message(original.type(), original.sessionId(), original.seq(),
           r.now.get(), staleBody.toString(), r.a.id()));
   assertEquals(0, r.h.casualtyReports);
   r.deliver(r.a, r.h);
   assertEquals(1, r.h.casualtyReports);
   assertEquals(0, r.h.killReports);
   r.action(id, r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
   r.loss(id);
   r.action(id, r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
   r.action(id, r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
   assertEquals(Map.of("a-loss", a, "b-loss", b), r.h.creditedKills);
   r.h.co.handle(original);
   assertEquals(1, r.h.killReports);
  }
 }

 @Test void delegatedLossOrUnconfirmedResultCannotSettlePersonalKills() {
  for (String result : List.of("LOSS", "")) {
   try (var r = new Rig()) {
    String id = r.invite();
    r.h.commissionRosters = Map.of(r.a.id(), Set.of("a-ship"));
    r.active(id);
    r.a.co.reportTargetDefeat(id, "npc", false, Set.of("loss"), Map.of("loss", new CoopBattleEntityId(r.a.id(),"a-ship")));
    r.deliver(r.a, r.h);
    r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,result);
    r.loss(id);
    r.action(id,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
    r.action(id,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    assertEquals(0,r.h.killReports);
   }
  }
 }

 @Test void aGuestDefeatCanLateSettleEligibleMilestonesWithoutCreatingABountyOrKillReport() throws Exception {
  for (String outcome : List.of("LOSS", "WIN")) {
   try (var r = new Rig()) {
    String round=r.invite();
    r.active(round);
    r.a.co.reportMilestoneLosses(round,"npc",Set.of("original-ship"));
    var packet=r.a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE
            && "NEX_MILESTONE_LOSSES".equals(CoopMessages.payload(m).requiredString("action"))).findFirst().orElseThrow();
    r.deliver(r.a,r.h);
    assertTrue(r.h.milestoneLosses.isEmpty());
    r.action(round,r.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN,outcome);
    r.loss(round);
    r.action(round,r.b,CoopMessages.BattleTransitionAction.RETURN_READY);
    r.action(round,r.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    r.h.co=new CoopDelegatedBattleCoordinator(r.h.net,r.h.session,r.now::get,r.h);
    for (var wrong:List.of(r.b,r.c)) {
     var body=new org.json.JSONObject(packet.payloadJson()).put("lease",wrong.session.peerSessionId());
     r.h.co.handle(new CoopMessages.Message(packet.type(),packet.sessionId(),packet.seq(),packet.sentAtMillis(),body.toString(),wrong.id()));
     assertTrue(r.h.milestoneLosses.isEmpty());
    }
    r.now.addAndGet(2000);
    r.a.co.tick(null);
    r.deliver(r.a,r.h);
    assertEquals("LOSS".equals(outcome)?Set.of("original-ship"):Set.of(),r.h.milestoneLosses);
    assertEquals(0,r.h.casualtyReports);
    assertEquals(0,r.h.killReports);
    var ack=r.h.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE
            && "NEX_MILESTONE_LOSSES_ACK".equals(CoopMessages.payload(m).requiredString("action"))).findFirst().orElseThrow();
    r.a.co.handle(ack);
    r.now.addAndGet(2000);
    r.a.co.tick(null);
    assertTrue(r.a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.DELEGATED_BATTLE)
            .noneMatch(m->"NEX_MILESTONE_LOSSES".equals(CoopMessages.payload(m).requiredString("action"))));
   }
  }
 }

}
