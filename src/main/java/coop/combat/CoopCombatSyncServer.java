package coop.combat;
import coop.net.*;
import org.json.*;
import java.util.*;
import java.util.function.*;
/** Recipient congestion and recovery only. The existing combat engine remains the sole authority. */
final class CoopCombatSyncServer implements AutoCloseable {
 interface Port {
  default void deployment(String player,String lease,List<String> page){}
  void control(String target,CoopCombatSyncJson data);boolean datagram(String target,String packet);CoopNetService.PeerPressure pressure(String target);List<CoopCombatEncodeWorker.Input> recovery(long now);default boolean input(CoopCombatInputCommand command,long now){return false;}}
 private static final class Peer {
  final CoopCombatPeerSyncState state;final CoopCombatEntityStream.Sender.Cursor cursor=new CoopCombatEntityStream.Sender.Cursor();
  final ArrayDeque<String> pending=new ArrayDeque<>();final ArrayDeque<Integer> sampleSizes=new ArrayDeque<>();int pendingBytes;long pendingAt;
  boolean privateStream,returnNormal,baselinePending,awaitingBaseline;long nextHello,nextEvents,nextDiagnostic,baselineTick,baselineSimulation,baselineEvent,serialFloor;long transferProgressAt,nextRecoveryCauseLog;int transferIndex,baselineEntities;CoopCombatBaselineTransfer.Prepared transfer;
  long retryHeldAt=-1,retryHeldCaptureTick=-1;
  Peer(CoopCombatPeerSyncState state){this.state=state;}
 }
 final String session,battle,authority,epoch;
 private final CoopCombatEntityStream.Sender source;private final Port port;private final Map<String,Peer> peers=new LinkedHashMap<>();
 private record EventWire(String kinds,String data,JSONArray signals){}
 private final Map<String,EventWire> eventWireCache=new LinkedHashMap<>();
 private final CoopCombatReliableEvents events=new CoopCombatReliableEvents();private CoopCombatAuthorityFrame latest;private int recoveryCursor;
 private long successfulCaptureTick=-1,successfulCaptureAt=-1;
 private final java.util.zip.Deflater compressor=new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
 CoopCombatSyncServer(String session,String battle,String authority,CoopCombatEntityStream.Sender source,Port port){this.session=session;this.battle=battle;this.authority=authority;this.source=source;this.port=port;this.epoch=source.epoch;}
 void recipients(Map<String,String> leases,long now){
  // Validate the whole update before evicting even a single live route or its recovery cursor.
  if(leases.size()>CoopNetStartupConfig.MAX_GUESTS_V1)throw new IllegalArgumentException("sync guest recipient limit");
  for(var e:leases.entrySet()){
   if(e.getKey()==null||e.getKey().isBlank()||e.getKey().equals(authority)||e.getValue()==null||e.getValue().isBlank())
    throw new IllegalArgumentException("invalid sync guest identity or lease");
  }
  peers.entrySet().removeIf(e->!e.getValue().state.lease.equals(leases.get(e.getKey())));
  for(var e:leases.entrySet()){
   if(peers.containsKey(e.getKey()))continue;
   var state=new CoopCombatPeerSyncState(e.getKey(),e.getValue(),session,battle,epoch);
   state.lastApplied=state.lastReport=state.windowStart=now;
   var peer=new Peer(state);
   if(latest!=null){
    peer.baselinePending=true;
    peer.awaitingBaseline=true;
    peer.privateStream=true;
    state.mode=CoopCombatPeerSyncState.Mode.HELD;
    state.failure="recipient renewed after authority capture; fresh authority baseline pending";
   }
   peers.put(e.getKey(),peer);
  }
 }
 boolean readyForInput(String player,String lease){var p=peers.get(player);return p!=null&&Objects.equals(lease,p.state.lease)&&!p.awaitingBaseline&&p.transfer==null&&p.state.mode!=CoopCombatPeerSyncState.Mode.RECOVERING&&p.state.mode!=CoopCombatPeerSyncState.Mode.HELD;}
 void requireBaselines(long now){for(var p:peers.values()){p.transfer=null;p.baselinePending=true;p.awaitingBaseline=true;p.privateStream=true;p.pending.clear();p.sampleSizes.clear();p.pendingBytes=0;p.state.mode=CoopCombatPeerSyncState.Mode.HELD;p.state.failure="authority connection renewed; fresh baseline required";}}
 CoopCombatPeerSyncState state(String player){var p=peers.get(player);return p==null?null:p.state;}
 void capture(CoopCombatAuthorityFrame frame,long now){if(!frame.belongsTo(session,battle,authority))throw new IllegalArgumentException("sync source scope");latest=frame;
  long ack=events.sequence();for(var p:peers.values())if(p.state.mode!=CoopCombatPeerSyncState.Mode.HELD)ack=Math.min(ack,retainedAfter(p));events.acknowledged(ack);
  // Hits, deaths and changed living-ship systems may all be fresh in one legal frame.
  int reserve=frame.hitEvents().size()+frame.removals().size();
  for(var entity:frame.entities())if(entity.alive()&&CoopCombatEntityReconciler.isShip(entity.kind()))reserve++;
  reserve=Math.max(512,reserve);
  while(events.pending()>CoopCombatReliableEvents.LIMIT-reserve){
   long lowest=Long.MAX_VALUE;for(var p:peers.values())if(p.state.mode!=CoopCombatPeerSyncState.Mode.HELD)lowest=Math.min(lowest,retainedAfter(p));
   if(lowest==Long.MAX_VALUE){events.acknowledged(events.sequence());break;}
   for(var p:peers.values())if(p.state.mode!=CoopCombatPeerSyncState.Mode.HELD&&retainedAfter(p)==lowest){
    p.transfer=null;p.pending.clear();p.sampleSizes.clear();p.pendingBytes=0;p.cursor.clear();p.privateStream=true;p.baselinePending=true;
    p.state.mode=CoopCombatPeerSyncState.Mode.HELD;p.state.failure="reliable event backlog; fresh authority baseline pending";send(p,"HELD",new CoopCombatSyncJson().put("reason",p.state.failure));
   }
   long safe=events.sequence();for(var p:peers.values())if(p.state.mode!=CoopCombatPeerSyncState.Mode.HELD)safe=Math.min(safe,retainedAfter(p));events.acknowledged(safe);
  }
  events.capture(frame,now);
  // Only a completed capture/journal update proves source progress. Repeated pages at
  // the same tick, failed captures, server timers and remote REPORTs cannot renew it.
  if(frame.authorityTick()>successfulCaptureTick){successfulCaptureTick=frame.authorityTick();successfulCaptureAt=now;}
 }
 /** An atomic transfer already contains world state through its reliable-event cut. */
 private static long retainedAfter(Peer p){return p.transfer==null?p.state.eventAck:Math.max(p.state.eventAck,p.baselineEvent);}
 private void send(Peer p,String action,CoopCombatSyncJson data){data.put("action",action).put("battleId",battle).put("epoch",epoch).put("lease",p.state.lease).put("target",p.state.player);port.control(p.state.player,data);}
 void normal(CoopCombatEncodeWorker.Output output,long now){if(latest==null)return;for(var p:peers.values()){
  var pressure=port.pressure(p.state.player);if(pressure.messages()>=32||pressure.oldestMillis()>200||pressure.datagrams()>128){p.privateStream=true;if(p.state.mode==CoopCombatPeerSyncState.Mode.NORMAL)p.state.mode=CoopCombatPeerSyncState.Mode.REDUCED;}
  if(p.state.mode==CoopCombatPeerSyncState.Mode.NORMAL&&!p.privateStream){queue(p,output.packets(),now);}
 }}
 void tick(long now){if(latest==null)return;
  var list=new ArrayList<>(peers.values());if(!list.isEmpty()){
   var candidate=list.get(Math.floorMod(recoveryCursor++,list.size()));
   var recoveryPressure=port.pressure(candidate.state.player);boolean canNormalize=recoveryPressure.messages()<16&&recoveryPressure.oldestMillis()<80&&recoveryPressure.datagrams()<64;
   if(candidate.transfer==null&&(candidate.baselinePending||candidate.state.needsBaseline(now)||candidate.state.wantsNormal()&&canNormalize||retrySourceReady(candidate,now)))begin(candidate,now,candidate.state.wantsNormal(),baselineTrigger(candidate,now));
  }
  for(var p:list){
   if(p.state.mode!=CoopCombatPeerSyncState.Mode.NORMAL)p.privateStream=true;
   if(now>=p.nextHello){send(p,"HELLO",new CoopCombatSyncJson().put("version",1).put("tick",latest.authorityTick()).put("simulation",latest.simulationMillis()));p.nextHello=now+2000;}
   if(now-p.state.lastReport>3000&&p.state.mode==CoopCombatPeerSyncState.Mode.NORMAL){p.privateStream=true;p.state.mode=CoopCombatPeerSyncState.Mode.REDUCED;p.state.queueAge=now-p.state.lastReport;}
   var pressure=port.pressure(p.state.player);
   if(p.transfer!=null&&(now-p.transferProgressAt>12000||now-p.state.lastRecovery>45000)){p.transfer=null;p.state.failure="baseline commit timeout under congestion";p.state.mode=CoopCombatPeerSyncState.Mode.REDUCED;p.state.lag=2000;}
   if(p.transfer!=null&&pressure.messages()<16&&pressure.bytes()<512*1024){
    for(int sendBudget=0;sendBudget<2&&p.transfer!=null&&p.transferIndex<=p.transfer.parts().size();sendBudget++){
    var t=p.transfer;var common=new CoopCombatSyncJson().put("token",p.state.recoveryToken).put("base",p.state.baselineVersion);
    if(p.transferIndex<0){send(p,"BEGIN",common.put("parts",t.parts().size()).put("bytes",t.bytes()).put("sha256",t.sha256()).put("tick",p.baselineTick).put("cutEvent",p.baselineEvent).put("serialFloor",p.serialFloor).put("entities",p.baselineEntities));p.transferIndex=0;}
    else if(p.transferIndex<t.parts().size()){int i=p.transferIndex++;send(p,"PART",common.put("index",i).put("data",t.parts().get(i)));}
    else if(p.transferIndex==t.parts().size()){send(p,"COMMIT",common);p.transferIndex++;}
    p.transferProgressAt=now;
    }
    if(now-p.transferProgressAt>12000||now-p.state.lastRecovery>45000){p.transfer=null;p.state.failure="baseline commit timeout";p.state.mode=CoopCombatPeerSyncState.Mode.REDUCED;p.state.lag=2000;}
   }else if(!p.awaitingBaseline&&p.privateStream&&p.state.mode!=CoopCombatPeerSyncState.Mode.RECOVERING&&p.state.due(now,pressure.messages()>=32)){
    if(p.pending.isEmpty())queue(p,source.emitFor(p.cursor,now,compressor),now);
   }
   int packetBudget=64,byteBudget=64*1024;while(!p.pending.isEmpty()&&packetBudget-->0){String packet=p.pending.peek();int bytes=CoopMessages.utf8Length(packet);if(bytes>byteBudget)break;if(!port.datagram(p.state.player,packet))break;p.pending.remove();p.pendingBytes-=bytes;byteBudget-=bytes;p.state.delivered++;int remaining=p.sampleSizes.removeFirst()-1;if(remaining>0)p.sampleSizes.addFirst(remaining);else{p.state.windowSent++;p.state.lastSent=now;}}
   if(now>=p.nextEvents&&p.state.mode!=CoopCombatPeerSyncState.Mode.HELD&&pressure.messages()<32){var pending=events.after(retainedAfter(p),256);if(!pending.isEmpty()){var wire=eventWire(pending);send(p,"EVENT",new CoopCombatSyncJson().put("first",pending.get(0).sequence()).put("last",pending.get(pending.size()-1).sequence()).put("kinds",wire.kinds()).put("data",wire.data()).put("signals",wire.signals()));}p.nextEvents=now+33;}
   if(now>=p.nextDiagnostic){String detail="Coop peer sync player="+p.state.player+" battle="+battle+" observedAtMillis="+now+" combatRole=authority authorityPlayer="+authority+" mode="+p.state.mode+" applied="+p.state.appliedTick+" received="+p.state.receivedTick+" lagSimulationMs="+p.state.lag+" queueDepth="+pressure.messages()+" queueBytes="+pressure.bytes()+" oldestMs="+pressure.oldestMillis()+" applyP50Us="+p.state.reportedP50+" applyP95Us="+p.state.reportedP95+" applyP99Us="+p.state.reportedP99+" eventAck="+p.state.eventAck+" eventBacklog="+(events.sequence()-p.state.eventAck)+" base="+p.state.baselineVersion+" failures="+p.state.failure+" sendHz="+(p.state.windowSent*1000.0/Math.max(1,now-p.state.windowStart))+" baselineRecoveries="+p.state.baselineRecoveries+" baselineAttempts="+p.state.baselineAttempts+" sendPending="+p.pending.size()+" sendPendingBytes="+p.pendingBytes+" sendsWindow="+p.state.windowSent+" recoveryTriggerAt="+p.state.recoveryTriggerAt+" recoveryTrigger="+p.state.recoveryTrigger;coop.util.CoopLog.info(getClass(),detail);coop.util.CoopPerformanceDiagnostics.battleDetail(coop.util.CoopPerformanceDiagnostics.DetailKind.PEER,detail);p.state.windowSent=0;p.state.windowStart=now;p.nextDiagnostic=now+10000;}
  }
 }
 private void queue(Peer p,List<String> packets,long now){if(packets.isEmpty())return;int bytes=0;for(var packet:packets)bytes+=CoopMessages.utf8Length(packet);
  if(p.pending.size()+packets.size()>512||p.pendingBytes+bytes>512*1024){p.pending.clear();p.sampleSizes.clear();p.pendingBytes=0;p.cursor.clear();p.privateStream=true;p.state.mode=CoopCombatPeerSyncState.Mode.REDUCED;p.state.lag=2000;p.state.failure="bounded recipient send queue: full baseline required";return;}
  if(p.pending.isEmpty())p.pendingAt=now;p.pending.addAll(packets);p.pendingBytes+=bytes;p.sampleSizes.add(packets.size());p.state.producedAt=latest.authorityMillis();
 }
 private EventWire eventWire(List<CoopCombatReliableEvents.Event> pending){String key=pending.get(0).sequence()+":"+pending.get(pending.size()-1).sequence();var cached=eventWireCache.get(key);if(cached!=null)return cached;var frame=CoopCombatReliableEvents.frame(latest,pending);var signals=new JSONArray();for(var event:pending)if(event.signal()!=null)signals.put(new CoopCombatSyncJson().put("entity",event.signal().entity()).put("tick",event.signal().tick()));cached=new EventWire(eventKinds(pending),Base64.getEncoder().encodeToString(CoopCombatAuthorityFrameTransfer.compress(CoopCombatAuthorityFrameBinary.encode(frame))),signals);eventWireCache.put(key,cached);while(eventWireCache.size()>8)eventWireCache.remove(eventWireCache.keySet().iterator().next());return cached;}
 private static String eventKinds(List<CoopCombatReliableEvents.Event> events){var s=new StringBuilder(events.size());for(var event:events)s.append(event.hit()!=null?'H':event.removal()!=null?'D':'S');return s.toString();}
 private static String baselineTrigger(Peer p,long now){
  if(!p.state.failure.isBlank())return p.state.failure;
  if(p.baselinePending)return "authority baseline pending";
  if(p.state.lag>1000)return "peer lag threshold crossed";
  if(p.state.queueAge>1000)return "peer receive-age threshold crossed";
  if(p.state.lastReport>0&&now-p.state.lastApplied>3000)return "no applied authority progress";
  return "stable reports; normal stream recovery";
 }
 private static String boundedTrigger(String reason){
  if(reason==null||reason.isEmpty())return "client requested baseline; reason unavailable";
  var text=new StringBuilder(160);
  for(int i=0;i<reason.length()&&text.length()<160;i++){
   char c=reason.charAt(i);text.append(Character.isISOControl(c)||Character.isWhitespace(c)||Character.getType(c)==Character.FORMAT?' ':c);
  }
  String bounded=text.toString().strip();return bounded.isEmpty()?"client requested baseline; reason unavailable":bounded;
 }
 private boolean retrySourceReady(Peer p,long now){
  return p.retryHeldAt>=0&&now>=p.retryHeldAt&&now-p.retryHeldAt>=30000
      &&successfulCaptureTick>p.retryHeldCaptureTick&&now>=successfulCaptureAt
      &&now-successfulCaptureAt<CoopCombatStreamHealth.STALL_MILLIS;
 }
 private void begin(Peer p,long now,boolean normal,String trigger){
  if(p.transfer!=null)return;
  // All callers share the same spacing, including normalization after a failed
  // preparation and REQUEST immediately after a successful ACK. First enrollment
  // has no previous baseline and can start even when the injected clock is zero.
  if(p.state.baselineVersion>0&&(now<p.state.lastRecovery||now-p.state.lastRecovery<2000))return;
  if(p.retryHeldAt>=0){
   if(!retrySourceReady(p,now))return;
   trigger="source recovered after retry limit; sourceTick="+successfulCaptureTick+"; previous="+p.state.recoveryTrigger;
   p.state.baselineAttempts=0;p.retryHeldAt=-1;p.retryHeldCaptureTick=-1;
  }
  // Consume this request before the existing retry cap so failed attempts stay bounded.
  boolean pendingHold=p.baselinePending&&p.state.mode==CoopCombatPeerSyncState.Mode.HELD;
  p.baselinePending=false;p.awaitingBaseline=true;
  boolean opening=p.state.baselineAttempts==0||p.state.recoveryTrigger.isEmpty();
  p.state.beginBaseline(UUID.randomUUID().toString(),now);if(p.state.mode==CoopCombatPeerSyncState.Mode.HELD){p.retryHeldAt=now;p.retryHeldCaptureTick=successfulCaptureTick;p.awaitingBaseline=true;p.pending.clear();p.sampleSizes.clear();p.pendingBytes=0;send(p,"HELD",new CoopCombatSyncJson().put("reason",p.state.failure));return;}
  // Keep the opening cause through failed transfers/retry tokens; the current failure
  // remains independent. A successful ACK resets attempts, allowing the next episode.
  if(opening){p.state.recoveryTrigger=boundedTrigger(trigger);p.state.recoveryTriggerAt=now;
   if(now>=p.nextRecoveryCauseLog){p.nextRecoveryCauseLog=now+2000;String detail="Coop sync recovery opened player="+p.state.player+" battle="+battle+" observedAtMillis="+now+" combatRole=authority authorityPlayer="+authority+" base="+p.state.baselineVersion+" trigger="+p.state.recoveryTrigger;coop.util.CoopLog.info(getClass(),detail);coop.util.CoopPerformanceDiagnostics.battleDetail(coop.util.CoopPerformanceDiagnostics.DetailKind.RECOVERY,detail);}}
  p.pending.clear();p.sampleSizes.clear();p.pendingBytes=0;p.privateStream=true;p.returnNormal=normal;send(p,"HELLO",new CoopCombatSyncJson().put("version",1).put("tick",latest.authorityTick()).put("simulation",latest.simulationMillis()));
  if(pendingHold)send(p,"HELD",new CoopCombatSyncJson().put("reason",p.state.failure));
  try{var snapshot=source.baseline(p.cursor,port.recovery(now),now,events.tombstones());p.baselineEntities=snapshot.entities();p.baselineTick=snapshot.tick();p.baselineSimulation=snapshot.simulation();p.serialFloor=snapshot.serial();p.baselineEvent=events.sequence();p.transfer=CoopCombatBaselineTransfer.pack(snapshot.batches());p.transferIndex=-1;p.transferProgressAt=now;}
  catch(RuntimeException|LinkageError ex){p.state.failure="baseline preparation: "+ex.getClass().getSimpleName()+": "+Objects.toString(ex.getMessage(),"");coop.util.CoopLog.warn(getClass(),"Coop baseline preparation failed player="+p.state.player+" battle="+battle,ex);p.state.mode=CoopCombatPeerSyncState.Mode.REDUCED;p.state.lag=2000;p.transfer=null;}
 }
 /** A missing definition is a targeted dependency repair, not a whole-scene restart. */
 void rebuild(String player,String ids,long now){var p=peers.get(player);if(p==null)return;source.request(player,ids,now);for(String id:ids.split(",")){int key=Integer.parseInt(id);p.cursor.profiles.remove(key);p.cursor.armor.remove(key);p.cursor.dynamics.remove(key);p.cursor.sentAt.remove(key);}}
 void request(String player,long now){request(player,now,"authority requested baseline");}
 private void request(String player,long now,String trigger){var p=peers.get(player);if(p!=null)begin(p,now,false,trigger);}
 void handle(CoopMessages.Message message,long now){if(!session.equals(message.sessionId()))return;var p=peers.get(message.senderId());if(p==null)return;var data=new CoopCombatSyncJson(message.payloadJson());if(!battle.equals(data.getString("battleId"))||!epoch.equals(data.getString("epoch"))||!p.state.lease.equals(data.getString("lease"))||!authority.equals(data.getString("target")))return;
  String action=data.getString("action");
  if(action.equals("REPORT")){long ack=data.getLong("eventAck");if(ack>events.sequence())return;
   long prior=p.state.appliedTick;
   p.state.report(data.getLong("received"),data.getLong("applied"),data.getLong("simulation"),latest==null?0:latest.simulationMillis(),data.getLong("oldestMs"),data.getInt("depth"),data.getLong("bytes"),ack,data.getLong("applyUs"),now);p.state.reportedP50=data.getLong("p50");p.state.reportedP95=data.getLong("p95");p.state.reportedP99=data.getLong("p99");p.state.remoteReceivedLocal=data.getLong("receivedLocal");p.state.remoteAppliedLocal=data.getLong("appliedLocal");
   // Legacy reports carry no page. A stale/repeated report cannot initiate deployment.
   if(latest!=null&&p.state.appliedTick>prior&&p.state.appliedTick<=latest.authorityTick()
           &&readyForInput(p.state.player,p.state.lease)){
    var page=CoopDeploymentReport.page(data,p.state.baselineVersion);
    if(!page.isEmpty())port.deployment(p.state.player,p.state.lease,page);
   }
  }
  else if(action.equals("EVENT_ACK")){long ack=data.getLong("sequence");if(ack>=p.state.eventAck&&ack<=events.sequence())p.state.eventAck=ack;}
  else if(action.equals("INPUT")){var command=CoopCombatInputCommand.decodeBody(data.getString("command"));if(command.sessionId().equals(session)&&command.battleId().equals(battle)&&command.playerId().equals(p.state.player)&&command.peerSessionId().equals(p.state.lease)&&readyForInput(command.playerId(),command.peerSessionId())&&port.input(command,now))send(p,"INPUT_ACK",new CoopCombatSyncJson().put("sequence",command.inputSequence()));}
  else if(action.equals("REQUEST")){
   // A request queued before a newer baseline cannot reopen recovery after its ACK.
   // Older callers without a base retain the existing compatibility entry point.
   if(data.opt("base")!=null&&data.getLong("base")!=p.state.baselineVersion)return;
   request(message.senderId(),now,data.opt("reason") instanceof String reason?reason:"");
  }
  else if(action.equals("ACK")&&data.getString("token").equals(p.state.recoveryToken)&&data.getLong("base")==p.state.baselineVersion&&p.transfer!=null&&p.transferIndex>p.transfer.parts().size()&&p.state.mode==CoopCombatPeerSyncState.Mode.RECOVERING){
   // Client ACK is emitted from applied(), after the complete baseline
   // has been installed. Pin the real transfer cut, not the latest frame.
   p.state.committed(p.state.recoveryToken,p.baselineEvent,p.returnNormal,now);
   if(p.baselineTick>=p.state.appliedTick){
    p.state.appliedTick=p.baselineTick;
    p.state.receivedTick=Math.max(p.state.receivedTick,p.baselineTick);
    p.state.appliedSim=p.baselineSimulation;
    p.state.lag=latest==null?0:Math.max(0,latest.simulationMillis()-p.baselineSimulation);
    p.state.queueAge=0;p.state.queueDepth=0;p.state.queueBytes=0;
    p.state.lastReport=now;
   }
   p.awaitingBaseline=false;p.transfer=null;
  }
 }
 @Override public void close(){compressor.end();peers.clear();}
}
