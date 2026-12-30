package coop.combat;
import coop.net.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
/** Pure DTO decoder. A publication is consumed by the game thread; this class never touches engine APIs. */
final class CoopCombatSyncClient implements AutoCloseable {
 record Publication(CoopCombatAuthorityFrame frame,long received,long sourceTick,Map<String,CoopCombatNativeRuntime.State> runtime,Map<String,CoopCombatSnapshotBuffer.MotionSample> motion,List<CoopCombatAuthorityFrame.Removal> removals,boolean baseline,String token,long base,long eventCut,String requests,Map<String,List<CoopCombatAuthorityFrame.WeaponState>> completeLoadouts){
  Publication{var copy=new HashMap<String,List<CoopCombatAuthorityFrame.WeaponState>>();completeLoadouts.forEach((id,weapons)->copy.put(id,List.copyOf(weapons)));completeLoadouts=Map.copyOf(copy);}
  Publication(CoopCombatAuthorityFrame frame,long received,long sourceTick,Map<String,CoopCombatNativeRuntime.State> runtime,Map<String,CoopCombatSnapshotBuffer.MotionSample> motion,List<CoopCombatAuthorityFrame.Removal> removals,boolean baseline,String token,long base,long eventCut,String requests){this(frame,received,sourceTick,runtime,motion,removals,baseline,token,base,eventCut,requests,Map.of());}
 }
 private record Work(String body,int chunk,long serial,long at,CoopCombatSyncJson control,int bytes,long entered){}
 private static final int STATE_LIMIT=128,STATE_BYTES=512*1024,ASSIST_WATERMARK=64,ASSIST_WORK=128;
 private static final long ASSIST_NANOS=6_000_000L;
 private int assistWorkUsed,stateQueuePeak,controlQueuePeak;private long assistNanosUsed,assists,assistedWork,assistWallNs,queueBytesPeak,overflows;
 final String session,battle,authority,player,lease;
 private final CoopCombatWorkPool.Profile profile;private final int stateLimit,stateBytes;
 private final Consumer<CoopCombatSyncJson> controlOut;private final boolean asynchronous;private final Executor executor;private final LongSupplier budgetClock;
 private final ArrayDeque<Work> states=new ArrayDeque<>(),controls=new ArrayDeque<>();private final AtomicReference<Publication> completed=new AtomicReference<>();
 private CoopCombatEntityStream.Receiver receiver,staging;private volatile CoopCombatBaselineTransfer transfer;private int expectedEntities;
 private final LinkedHashMap<String,CoopCombatAuthorityFrame.Removal> tombstones=new LinkedHashMap<>();
 private final CoopDeploymentReport nativeDeployment=new CoopDeploymentReport();
 synchronized void sampleDeployment(List<String> members,long now){
  if(closed || holding){nativeDeployment.clear();return;}
  nativeDeployment.sample(members,epoch,base,now);
 }
 private final Map<Long,CoopCombatInputCommand> important=new LinkedHashMap<>();private long nextImportant;
 private static final String DEPENDENCY_PENDING="reliable system state dependency pending";
 private record SignalWait(String entity,long tick,long at){}
 private final TreeMap<Long,SignalWait> signals=new TreeMap<>();
 private final Set<Long> confirmedSignals=new HashSet<>();
 private final TreeMap<Long,CoopCombatAuthorityFrame> pendingEvents=new TreeMap<>();
 private final Set<String> retiredEpochs=new LinkedHashSet<>();private long appliedBase,nextBaselineAck;private volatile String preferredControlled="";private volatile String epoch="",token="",appliedToken="",failure="";private volatile long base,cutEvent,cutTick,serialFloor,seenEvent,appliedEvent,appliedTick=-1,appliedSim,receivedTick=-1,receivedSim,lastControl,nextReport,nextRequest;
 private volatile boolean baselineReady,commitRequested,running,closed,holding,requestNeeded;private long decodeCallerInline,decodeQueueAgePeakNs,publicationCostUs,appliedLocal,lastEventAck,nextEventAck;private volatile long receivedLocal;private volatile long baselineAppliedAt;private volatile String dependencyBaselineToken="";private long stateResumedAt=-1;private volatile long controlBytes,queueBytes,replacements,decodeCpuNs,decodeWallNs;private final long[] applyTimes=new long[512];private int sampleCount,sampleCursor;
 CoopCombatSyncClient(String session,String battle,String authority,String player,String lease,Consumer<CoopCombatSyncJson> out){this(session,battle,authority,player,lease,out,CoopCombatWorkPool.enabled());}
 CoopCombatSyncClient(String session,String battle,String authority,String player,String lease,Consumer<CoopCombatSyncJson> out,boolean async){this(session,battle,authority,player,lease,out,async,System::nanoTime);}
 CoopCombatSyncClient(String session,String battle,String authority,String player,String lease,Consumer<CoopCombatSyncJson> out,boolean async,LongSupplier budgetClock){this.session=session;this.battle=battle;this.authority=authority;this.player=player;this.lease=lease;controlOut=out;asynchronous=async;profile=CoopCombatWorkPool.profile();stateLimit=async?256:STATE_LIMIT;stateBytes=async?1024*1024:STATE_BYTES;this.budgetClock=Objects.requireNonNull(budgetClock);executor=async?CoopCombatWorkPool.acquire():null;receiver=new CoopCombatEntityStream.Receiver(session,battle,authority);}
 boolean belongs(String s,String b,String a,String l){return session.equals(s)&&battle.equals(b)&&authority.equals(a)&&lease.equals(l);}
 synchronized boolean backpressured(){
  return !closed && !holding && !states.isEmpty() &&
         (states.size() >= stateLimit*3/4 || queueBytes >= stateBytes*3L/4);
 }
 synchronized void accept(String body,int chunk,long serial,long now){
  if(closed||holding)return;long bytes=body.length()*2L;
  // The network pump may deliver 256 frames before the first game-thread poll, while
  // this queue deliberately holds only 128. Cooperatively consume dependency-preserving
  // raw fragments at high water, rather than falsely declaring that one burst is a gap.
  // This stays on the caller/game thread; optional asynchronous decoding is unchanged.
  if(!asynchronous&&!running&&(states.size()>=ASSIST_WATERMARK||queueBytes+bytes>STATE_BYTES/2))assist();
  if(closed||holding)return;
  if(states.size()>=stateLimit||queueBytes+bytes>stateBytes){overflows++;states.clear();queueBytes=0;holding=requestNeeded=true;failure="bounded decode queue exhausted; fresh baseline required";return;}
  var w=new Work(body,chunk,serial,now,null,body.length()*2,System.nanoTime());states.add(w);receivedLocal=now;queueBytes+=w.bytes;
  stateQueuePeak=Math.max(stateQueuePeak,states.size());queueBytesPeak=Math.max(queueBytesPeak,queueBytes);start();
 }
 private void assist(){
  if(asynchronous||running||closed||holding||assistWorkUsed>=ASSIST_WORK||assistNanosUsed>=ASSIST_NANOS)return;
  running=true;long started=System.nanoTime(),budgetStarted=budgetClock.getAsLong();assists++;
  int work=drainBatch(Math.min(64,ASSIST_WORK-assistWorkUsed),ASSIST_NANOS-assistNanosUsed,false);
  long spent=System.nanoTime()-started;assistWorkUsed+=work;assistedWork+=work;assistNanosUsed+=Math.max(0,budgetClock.getAsLong()-budgetStarted);assistWallNs+=spent;
 }
 synchronized void control(CoopMessages.Message message,long now){if(message.payloadJson().length()>256*1024)throw new IllegalArgumentException("sync control size");if(closed||!session.equals(message.sessionId())||!authority.equals(message.senderId()))return;var p=new CoopCombatSyncJson(message.payloadJson());if(!battle.equals(p.getString("battleId"))||!player.equals(p.getString("target"))||!lease.equals(p.getString("lease")))return;if(controls.size()>=256||controlBytes+message.payloadJson().length()*2L>4*1024*1024){overflows++;holding=requestNeeded=true;failure="reliable decode control bound";return;}controlBytes+=message.payloadJson().length()*2L;controls.add(new Work("",0,0,now,p,message.payloadJson().length()*2,System.nanoTime()));controlQueuePeak=Math.max(controlQueuePeak,controls.size());start();}
 private synchronized void start(){if(asynchronous&&!running&&!closed&&(!states.isEmpty()||!controls.isEmpty())){running=true;try{executor.execute(this::drain);}catch(RejectedExecutionException e){running=false;}}}
 private void drain(){drainBatch(asynchronous?profile.decodeItems():64,asynchronous?profile.decodeNanos():3_000_000L,true);}
 private int drainBatch(int budget,long wallBudget,boolean publishResult){long wall=System.nanoTime();long cpu=cpu();int processed=0;long now=0,budgetStarted=budgetClock.getAsLong();
  // Time is checked between independent work items: one decode cannot be preempted.
  try{while(processed<budget&&budgetClock.getAsLong()-budgetStarted<wallBudget){Work w;synchronized(this){if(closed)return processed;w=controls.poll();if(w!=null)controlBytes-=w.bytes;if(w==null){w=states.poll();if(w!=null)queueBytes-=w.bytes;}}if(w==null)break;processed++;now=w.at;decodeQueueAgePeakNs=Math.max(decodeQueueAgePeakNs,System.nanoTime()-w.entered);
   try{if(w.control!=null)handle(w.control,w.at);else if(!holding){receiver.accept(authority,w.body,w.chunk,w.serial,w.at);if(baselineReady&&stateResumedAt<0&&receiver.appliedTick()>cutTick)stateResumedAt=w.at;receivedTick=Math.max(receivedTick,receiver.appliedTick());receivedSim=Math.max(receivedSim,receiver.appliedSimulation());}}
   catch(RuntimeException|LinkageError ex){holding=requestNeeded=true;failure=ex.getClass().getSimpleName()+": "+Objects.toString(ex.getMessage(),"");coop.util.CoopLog.warn(getClass(),"Coop sync decode failure battle="+battle+" base="+base+" reason="+failure,ex);}
  }
  if(publishResult&&now>0&&!closed)publish(now);
  }finally{synchronized(this){decodeWallNs+=System.nanoTime()-wall;decodeCpuNs+=Math.max(0,cpu()-cpu);running=false;start();}}
  return processed;
 }
 private static long cpu(){try{var bean=java.lang.management.ManagementFactory.getThreadMXBean();return bean.isCurrentThreadCpuTimeSupported()?Math.max(0,bean.getCurrentThreadCpuTime()):0;}catch(RuntimeException e){return 0;}}
 private void handle(CoopCombatSyncJson p,long now){String action=p.getString("action"),incomingEpoch=p.getString("epoch");
  if(action.equals("HELLO")){synchronized(this){if(retiredEpochs.contains(incomingEpoch))return;if(p.getInt("version")!=1)throw new IllegalArgumentException("sync version");if(incomingEpoch.isEmpty()||incomingEpoch.length()>128)throw new IllegalArgumentException("sync epoch");if(!epoch.isEmpty()&&!epoch.equals(incomingEpoch)){retiredEpochs.add(epoch);if(retiredEpochs.size()>8)throw new IllegalStateException("authority epoch churn bound");holding=requestNeeded=true;failure="authority epoch changed";base=cutEvent=seenEvent=appliedEvent=lastEventAck=nextEventAck=baselineAppliedAt=0;appliedTick=receivedTick=-1;appliedSim=receivedSim=0;token=appliedToken=dependencyBaselineToken="";pendingEvents.clear();signals.clear();confirmedSignals.clear();transfer=null;staging=null;synchronized(this){states.clear();queueBytes=0;}completed.set(null);}epoch=incomingEpoch;receiver.expectEpoch(epoch);lastControl=now;return;}}
  if(epoch.isEmpty()||!epoch.equals(incomingEpoch))return;
  if(action.equals("INPUT_ACK")){synchronized(this){important.remove(p.getLong("sequence"));}return;}
  if(action.equals("HELD")){holding=true;requestNeeded=false;failure=p.getString("reason");return;}
  if(action.equals("BEGIN")){long version=p.getLong("base");String id=p.getString("token");if(version<base||version==base&&!token.isEmpty()&&!token.equals(id))return;if(version==base&&token.equals(id)&&(transfer!=null||id.equals(appliedToken)))return;
   if(version<1||id.isEmpty()||id.length()>128)throw new IllegalArgumentException("baseline identity");base=version;token=id;cutEvent=p.getLong("cutEvent");cutTick=p.getLong("tick");expectedEntities=p.getInt("entities");if(expectedEntities<0||expectedEntities>8192)throw new IllegalArgumentException("baseline roster size");serialFloor=p.getLong("serialFloor");transfer=new CoopCombatBaselineTransfer(p.getInt("parts"),p.getInt("bytes"),p.getString("sha256"));staging=new CoopCombatEntityStream.Receiver(session,battle,authority);staging.inheritTombstones(receiver);staging.expectEpoch(epoch);holding=true;requestNeeded=false;baselineReady=commitRequested=false;stateResumedAt=-1;completed.set(null);synchronized(this){states.clear();queueBytes=0;}lastControl=now;coop.util.CoopLog.info(getClass(),"Coop sync baseline begin battle="+battle+" base="+base+" entities="+expectedEntities+" parts="+p.getInt("parts")+" bytes="+p.getInt("bytes"));return;}
  if(action.equals("PART")){if(transfer==null||!token.equals(p.getString("token"))||base!=p.getLong("base"))return;transfer.part(p.getInt("index"),p.getString("data"));lastControl=now;if(commitRequested&&transfer.complete())install(now);return;}
  if(action.equals("COMMIT")){if(transfer==null||!token.equals(p.getString("token"))||base!=p.getLong("base"))return;commitRequested=true;if(transfer.complete())install(now);return;}
  if(action.equals("EVENT")){
   long first=p.getLong("first"),last=p.getLong("last");String kinds=p.getString("kinds");var signalRows=p.getJSONArray("signals");
   if(first<1||last<first||last-first>=256||kinds.length()!=last-first+1)throw new IllegalArgumentException("event sequence bound");
   var batch=CoopCombatAuthorityFrameBinary.decode(CoopCombatAuthorityFrameTransfer.decompress(Base64.getDecoder().decode(p.getString("data")),128*1024));
   if(!batch.belongsTo(session,battle,authority)||batch.hitEvents().size()+batch.removals().size()+signalRows.length()!=kinds.length())throw new IllegalArgumentException("event scope/count");
   int hit=0,death=0,signalIndex=0;for(int i=0;i<kinds.length();i++){long seq=first+i;char kind=kinds.charAt(i);if(kind!='H'&&kind!='D'&&kind!='S')throw new IllegalArgumentException("event kind");
    var hits=kind=='H'?List.of(batch.hitEvents().get(hit++)):List.<CoopCombatAuthorityFrame.HitEvent>of();var deaths=kind=='D'?List.of(batch.removals().get(death++)):List.<CoopCombatAuthorityFrame.Removal>of();if(kind=='S'){var row=CoopCombatSyncJson.object(signalRows,signalIndex++);String entity=row.getString("entity");CoopBattleEntityId.fromWireKey(entity);long signalTick=row.getLong("tick");if(signalTick<0||signalTick>batch.authorityTick())throw new IllegalArgumentException("signal tick");if(seq>appliedEvent&&!confirmedSignals.contains(seq)){if(signals.size()>=8192&&!signals.containsKey(seq))throw new IllegalStateException("reliable signal bound");signals.putIfAbsent(seq,new SignalWait(entity,signalTick,now));}}if(seq<=seenEvent)continue;
    var frame=new CoopCombatAuthorityFrame(session,battle,authority,batch.authorityTick(),batch.simulationMillis(),List.of(),List.of(),hits,List.of(),deaths,List.of(),batch.authorityMillis());
    if(pendingEvents.size()>=CoopCombatReliableEvents.LIMIT&&!pendingEvents.containsKey(seq))throw new IllegalArgumentException("event replay bound");pendingEvents.putIfAbsent(seq,frame);
   }
   while(pendingEvents.containsKey(seenEvent+1)){var frame=pendingEvents.get(++seenEvent);remember(frame);if(!holding)receiver.reliable(frame,now,Math.abs(receivedSim-frame.simulationMillis())<=250);}
   if(!pendingEvents.isEmpty()&&pendingEvents.lastKey()>seenEvent){holding=requestNeeded=true;failure="reliable event gap";}
   if(!holding)pendingEvents.headMap(seenEvent,true).clear();return;
  }
 }
 private void remember(CoopCombatAuthorityFrame frame){for(var r:frame.removals()){var old=tombstones.get(r.entityId());if(old==null||old.tick()<r.tick())tombstones.put(r.entityId(),r);}if(tombstones.size()>4096)throw new IllegalStateException("ship death ledger bound");}
 private void install(long now){for(var raw:transfer.finish())staging.acceptRaw(raw,now);if(!staging.baselineComplete(expectedEntities))throw new IllegalArgumentException("baseline missing roster or dependencies");for(var r:staging.deaths())tombstones.put(r.entityId(),r);
  var deaths=new ArrayList<>(tombstones.values());for(int i=0;i<deaths.size();i+=256){var part=deaths.subList(i,Math.min(deaths.size(),i+256));staging.reliable(new CoopCombatAuthorityFrame(session,battle,authority,Math.max(cutTick,part.stream().mapToLong(CoopCombatAuthorityFrame.Removal::tick).max().orElse(cutTick)),staging.appliedSimulation(),List.of(),List.of(),List.of(),List.of(),part,List.of(),-1),now,false);}
  staging.baselineFloor(serialFloor);receiver=staging;staging=null;transfer=null;holding=false;baselineReady=true;requestNeeded=false;seenEvent=Math.max(seenEvent,cutEvent);receivedTick=Math.max(receivedTick,receiver.appliedTick());receivedSim=Math.max(receivedSim,receiver.appliedSimulation());pendingEvents.headMap(cutEvent,true).clear();signals.headMap(cutEvent,true).clear();confirmedSignals.removeIf(seq->seq<=cutEvent);seenEvent=Math.max(seenEvent,cutEvent);
  for(var entry:pendingEvents.entrySet())if(entry.getKey()<=seenEvent)receiver.reliable(entry.getValue(),now,false);
  while(pendingEvents.containsKey(seenEvent+1))receiver.reliable(pendingEvents.get(++seenEvent),now,false);
  if(!pendingEvents.isEmpty()&&pendingEvents.lastKey()>seenEvent){holding=requestNeeded=true;failure="post-baseline event gap";}else{pendingEvents.clear();failure="";}
  coop.util.CoopLog.info(getClass(),"Coop sync baseline installed battle="+battle+" base="+base+" tick="+receiver.appliedTick()+" entities="+expectedEntities+" eventCut="+cutEvent+" holding="+holding+" reason="+failure);
 }
 private long confirmedEvent(long now){
  confirmedSignals.removeIf(seq->seq<=appliedEvent);signals.entrySet().removeIf(e->{if(receiver.stateTick(e.getValue().entity())>=e.getValue().tick()){confirmedSignals.add(e.getKey());return true;}return false;});
  // Post-cut reliable events arrive while state is intentionally withheld during a baseline.
  // Their dependency clock starts after that exact baseline is applied/ACK queued
  // and valid post-cut state resumes; a delayed ACK roundtrip is not a missing entity.
  boolean waitingForApply=baselineReady&&(!token.equals(dependencyBaselineToken)||stateResumedAt<0);
  long waitingSince=signals.isEmpty()?now:Math.max(signals.firstEntry().getValue().at(),Math.max(baselineAppliedAt,stateResumedAt));
  boolean overdue=!signals.isEmpty()&&!waitingForApply&&now>=waitingSince&&now-waitingSince>500;
  if(overdue&&(!requestNeeded||DEPENDENCY_PENDING.equals(failure))){requestNeeded=true;failure=DEPENDENCY_PENDING;}
  else if(!overdue&&DEPENDENCY_PENDING.equals(failure)){requestNeeded=false;failure="";}
  return signals.isEmpty()?seenEvent:Math.min(seenEvent,signals.firstKey()-1);
 }
 private void publish(long now){if(closed||holding)return;receiver.prefer(player,preferredControlled);var frame=receiver.flush(now);if(frame==null)return;var result=new Publication(frame,receiver.receivedAt(),receiver.appliedTick(),receiver.nativeStates(),receiver.motionSamples(),List.copyOf(tombstones.values()),baselineReady&&!token.equals(appliedToken),baselineReady&&!token.equals(appliedToken)?token:"",base,confirmedEvent(now),receiver.requests(now),receiver.completeLoadouts());synchronized(this){if(closed||holding)return;if(completed.getAndSet(result)!=null)replacements++;}}
 Publication poll(){if(closed)return null;if(!asynchronous){boolean run;synchronized(this){run=!running&&!closed&&(!states.isEmpty()||!controls.isEmpty());if(run)running=true;}if(run){decodeCallerInline++;drain();}synchronized(this){assistWorkUsed=0;assistNanosUsed=0;}}return completed.getAndSet(null);}
 synchronized String statistics(){return "codecDecodeMode="+(asynchronous?"async":"sync")+" codecDecodeProfile="+profile.name()+" codecDecodeItemBudget="+(asynchronous?profile.decodeItems():64)+" codecDecodeNanosBudget="+(asynchronous?profile.decodeNanos():3_000_000L)+" codecDecodeWorkers=1 codecDecodeCallerInline="+decodeCallerInline+" codecDecodeQueueAgePeakUs="+(decodeQueueAgePeakNs/1000)+" codecDecodeStateLimit="+stateLimit+" codecDecodeByteLimit="+stateBytes+" syncDecodeAssists="+assists+" syncAssistedWork="+assistedWork+" syncAssistWallUs="+(assistWallNs/1000)+" syncStateQueuePeak="+stateQueuePeak+" syncControlQueuePeak="+controlQueuePeak+" syncQueueBytesPeak="+queueBytesPeak+" syncQueueOverflows="+overflows;}
 synchronized void applied(Publication publication,long micros,long now){if(closed)return;appliedTick=Math.max(appliedTick,publication.sourceTick);appliedSim=Math.max(appliedSim,publication.frame.simulationMillis());appliedEvent=Math.max(appliedEvent,publication.eventCut);publicationCostUs=Math.max(0,micros);appliedLocal=now;
  if(publication.baseline&&!publication.token.equals(appliedToken)){appliedToken=publication.token;appliedBase=publication.base;coop.util.CoopLog.info(getClass(),"Coop sync baseline applied ACK battle="+battle+" base="+appliedBase+" tick="+publication.sourceTick);send("ACK",new CoopCombatSyncJson().put("token",publication.token).put("base",publication.base));baselineAckQueued(now);}
 }
 private void baselineAckQueued(long now){if(appliedToken.equals(token)&&!dependencyBaselineToken.equals(appliedToken)){baselineAppliedAt=now;dependencyBaselineToken=appliedToken;}}
 private void send(String action,CoopCombatSyncJson data){if(closed||epoch.isEmpty())return;controlOut.accept(data.put("action",action).put("battleId",battle).put("epoch",epoch).put("lease",lease).put("target",authority));}
 void prefer(String entity){if(!closed)preferredControlled=entity;}
 synchronized void important(CoopCombatInputCommand command){if(closed)return;if(important.size()>=64){overloaded("reliable input backlog");return;}important.putIfAbsent(command.inputSequence(),command);}
 synchronized void tick(long now){if(closed)return;start();if(appliedEvent>lastEventAck&&now>=nextEventAck&&!epoch.isEmpty()){send("EVENT_ACK",new CoopCombatSyncJson().put("sequence",appliedEvent));lastEventAck=appliedEvent;nextEventAck=now+50;}if(!appliedToken.isEmpty()&&now>=nextBaselineAck){send("ACK",new CoopCombatSyncJson().put("token",appliedToken).put("base",appliedBase));baselineAckQueued(now);nextBaselineAck=now+1000;}if(now>=nextImportant&&!epoch.isEmpty()){int budget=4;for(var command:important.values()){if(budget--<=0)break;send("INPUT",new CoopCombatSyncJson().put("command",command.encodeBody()));}nextImportant=now+250;}
if(transfer!=null&&now-lastControl>15000){holding=requestNeeded=true;failure="baseline transfer timeout";}
  if(requestNeeded&&now>=nextRequest&&!epoch.isEmpty()){send("REQUEST",new CoopCombatSyncJson().put("reason",failure).put("base",base));nextRequest=now+3000;}
  if(now>=nextReport&&appliedTick>=0){long oldest=0;if(!states.isEmpty())oldest=Math.max(0,(System.nanoTime()-states.peek().entered)/1_000_000);var report=new CoopCombatSyncJson().put("received",Math.max(receivedTick,appliedTick)).put("applied",appliedTick).put("simulation",appliedSim).put("oldestMs",oldest).put("depth",states.size()+controls.size()).put("bytes",queueBytes+controlBytes).put("eventAck",appliedEvent).put("applyUs",percentile(.95)).put("p50",percentile(.5)).put("p95",percentile(.95)).put("p99",percentile(.99)).put("replaced",replacements).put("receivedLocal",receivedLocal).put("appliedLocal",appliedLocal).put("decodeWallNs",decodeWallNs).put("decodeCpuNs",decodeCpuNs).put("decodeAssists",assists).put("assistedWork",assistedWork).put("assistWallNs",assistWallNs).put("stateQueuePeak",stateQueuePeak).put("queueBytesPeak",queueBytesPeak).put("queueOverflows",overflows);
   if(!holding)nativeDeployment.attach(report,epoch,base,now);
   send("REPORT",report);nextReport=now+1000;}
 }
 synchronized void applicationCost(long micros){if(closed)return;applyTimes[(sampleCursor++&511)]=Math.max(0,micros)+publicationCostUs;publicationCostUs=0;sampleCount=Math.min(applyTimes.length,sampleCount+1);}
 private long percentile(double p){if(sampleCount==0)return 0;var copy=Arrays.copyOf(applyTimes,sampleCount);Arrays.sort(copy);return copy[Math.min(copy.length-1,(int)Math.ceil(copy.length*p)-1)];}
 synchronized void overloaded(String reason){if(closed)return;states.clear();queueBytes=0;holding=requestNeeded=true;failure=reason;}
 String epoch(){return epoch;}
 synchronized boolean retiredEpoch(String value){return retiredEpochs.contains(value);}
 synchronized void suspendPilot(String owner,String leaseId,String round){
  important.values().removeIf(c->round.equals(c.battleId())&&owner.equals(c.playerId())
          &&leaseId.equals(c.peerSessionId())&&!c.deploymentOnly());
 }
 synchronized void discardPausedInput(){important.clear();nativeDeployment.clear();}
 boolean holding(){return holding;}String failure(){return failure;}
 @Override public synchronized void close(){if(closed)return;closed=true;states.clear();controls.clear();completed.set(null);if(asynchronous)CoopCombatWorkPool.release();}
}
