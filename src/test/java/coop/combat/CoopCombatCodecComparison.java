package coop.combat;

import coop.net.CoopMessages;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import org.json.JSONArray;

/** Final-JAR codec ON/OFF comparison. Proxies are data generators, not a native physics/FPS test. */
public final class CoopCombatCodecComparison {
    static final String S=CoopCombatPlayerFleetStress.SESSION,B=CoopCombatPlayerFleetStress.BATTLE,H=CoopCombatPlayerFleetStress.HOST;
    static final int STEP=33,HITS=32,PRIMING=40;
    static final com.sun.management.ThreadMXBean CPU=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static final com.sun.management.OperatingSystemMXBean OS=(com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
    static long cpu(){return Math.max(0,CPU.getCurrentThreadCpuTime());}
    static long workerCpu(){long n=0;for(long id:CPU.getAllThreadIds()){var t=CPU.getThreadInfo(id);if(t!=null&&(t.getThreadName().startsWith("coop-combat-codec")||t.getThreadName().startsWith("coop-combat-compress")))n+=Math.max(0,CPU.getThreadCpuTime(id));}return n;}
    static final class WorkerStats {
        final Map<Long,String> names=new TreeMap<>();final Map<Long,Long> first=new HashMap<>(),last=new HashMap<>();int peak,helperPeak,coordinatorPeak;
        void sample(boolean begin){int count=0,helpers=0,coordinators=0;for(long id:CPU.getAllThreadIds()){var info=CPU.getThreadInfo(id);if(info==null||!(info.getThreadName().startsWith("coop-combat-codec")||info.getThreadName().startsWith("coop-combat-compress")))continue;String name=info.getThreadName();names.put(id,name);long used=Math.max(0,CPU.getThreadCpuTime(id));if(begin)first.put(id,used);last.put(id,used);count++;if((name.contains("helper")||name.contains("compress")))helpers++;else coordinators++;}peak=Math.max(peak,count);helperPeak=Math.max(helperPeak,helpers);coordinatorPeak=Math.max(coordinatorPeak,coordinators);}
        void rows(List<String> rows){long c=0,h=0;for(var e:names.entrySet()){long used=Math.max(0,last.getOrDefault(e.getKey(),0L)-first.getOrDefault(e.getKey(),0L));if((e.getValue().contains("helper")||e.getValue().contains("compress")))h+=used;else c+=used;rows.add("worker-thread,id="+e.getKey()+",name="+e.getValue()+",measuredCpuNs="+used);}rows.add("worker-summary,peakLive="+peak+",peakCoordinator="+coordinatorPeak+",peakHelper="+helperPeak+",coordinatorCpuNs="+c+",helperCpuNs="+h+",scope=shared-one-JVM-host-and-guests-not-per-native-machine");}
    }
    static String sha(byte[] value)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}
    static long percentile(List<Long> v,double p){if(v.isEmpty())return -1;var a=v.stream().mapToLong(Long::longValue).sorted().toArray();return a[Math.min(a.length-1,(int)Math.ceil(a.length*p)-1)];}
    static String id(String owner,String member){return CoopCombatPlayerFleetStress.id(owner,member);}
    record Sample(CoopCombatEncodeWorker.Input input,CoopCombatAuthorityFrame event,long first,long last){}
    static final class Client implements AutoCloseable {
        final String player,epoch;final CoopCombatSyncClient decoder;final Set<String> seenHits=new HashSet<>(),seenDeaths=new HashSet<>();
        long latestTick=-1,eventCut,publications;final List<CoopCombatSyncJson> controls=new ArrayList<>();final List<Long> latency=new ArrayList<>();long queueOverflows;
        Client(String player,String epoch,boolean async){this.player=player;this.epoch=epoch;decoder=new CoopCombatSyncClient(S,B,H,player,"lease-"+player,controls::add,async);decoder.prefer(id(player,player+"-0"));}
        void consume(long now,long[] offered,boolean measured){var p=decoder.poll();if(p==null)return;latestTick=Math.max(latestTick,p.sourceTick());eventCut=Math.max(eventCut,p.eventCut());publications++;
            for(var h:p.frame().hitEvents())if(h.shieldHit())seenHits.add(h.eventId());
            for(var d:p.removals())if(d.destroyed())seenDeaths.add(d.entityId());
            if(measured&&p.sourceTick()>0&&p.sourceTick()<offered.length&&offered[(int)p.sourceTick()]>0)latency.add(System.nanoTime()-offered[(int)p.sourceTick()]);
            decoder.applied(p,0,now);
        }
        public void close(){decoder.close();}
    }
    static CoopCombatSyncJson scoped(Client client,String action){return new CoopCombatSyncJson().put("action",action).put("battleId",B).put("target",client.player).put("lease","lease-"+client.player).put("epoch",client.epoch);}
    static CoopMessages.Message message(CoopCombatSyncJson data,long seq,long now){return new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,S,seq,now,data.toString(),H);}
    static void proof(Path jar,List<String> rows)throws Exception{for(Class<?> c:List.of(CoopCombatEncodeWorker.class,CoopCombatWorkPool.class,CoopCombatEntityStream.class,CoopCombatSyncClient.class,CoopCombatAuthorityFrameBinary.class)){
        Path p=Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();if(!p.equals(jar.toRealPath()))throw new AssertionError("non-production class "+c+": "+p);rows.add("production-class,"+c.getName()+",source="+p);}}
    /** Real authenticated baseline transaction, outside timed callbacks; no queue/cap bypass. */
    static long initialBaseline(List<Client> clients,CoopCombatEntityStream.Sender sender,List<CoopCombatEncodeWorker.Input> pages,List<String> rows,long sequence,int baseVersion)throws Exception{
        long now=pages.get(0).at();var snapshot=sender.baseline(new CoopCombatEntityStream.Sender.Cursor(),pages,now);var transfer=CoopCombatBaselineTransfer.pack(snapshot.batches());
        int expectedWeapons=pages.stream().mapToInt(p->p.frame().weapons().size()).sum();int expectedArmor=pages.stream().flatMap(p->p.frame().shipStates().stream()).mapToInt(d->d.armorWidth()*d.armorHeight()).sum();
        for(var client:clients){String token="comparison-initial-"+baseVersion+"-"+client.player;
            client.decoder.control(message(scoped(client,"HELLO").put("version",1),++sequence,now),now);
            client.decoder.control(message(scoped(client,"BEGIN").put("base",baseVersion).put("token",token).put("parts",transfer.parts().size()).put("bytes",transfer.bytes()).put("sha256",transfer.sha256()).put("tick",snapshot.tick()).put("cutEvent",0).put("serialFloor",snapshot.serial()).put("entities",snapshot.entities()),++sequence,now),now);
            // The real server bounds reliable transfer to two controls per frame. Setup pumps
            // each submitted part, rather than injecting an unbounded cold UDP definition burst.
            client.decoder.poll();
            for(int i=0;i<transfer.parts().size();i++){
                client.decoder.control(message(scoped(client,"PART").put("base",baseVersion).put("token",token).put("index",i).put("data",transfer.parts().get(i)),++sequence,now),now);
                client.decoder.poll();
            }
            client.decoder.control(message(scoped(client,"COMMIT").put("base",baseVersion).put("token",token),++sequence,now),now);
            CoopCombatSyncClient.Publication baseline=null;long deadline=System.nanoTime()+10_000_000_000L;
            while(System.nanoTime()<deadline){var p=client.decoder.poll();if(p!=null&&p.baseline()){baseline=p;break;}LockSupport.parkNanos(100_000);}
            if(baseline==null)throw new AssertionError("initial baseline not installed: "+client.player+" "+client.decoder.failure());
            int weapons=baseline.completeLoadouts().values().stream().mapToInt(List::size).sum();int armor=baseline.frame().shipStates().stream().mapToInt(d->d.armorWidth()*d.armorHeight()).sum();
            if(client.decoder.holding()||!baseline.token().equals(token)||baseline.base()!=baseVersion||baseline.eventCut()!=0||baseline.sourceTick()!=snapshot.tick()||weapons!=expectedWeapons||armor!=expectedArmor)throw new AssertionError("initial baseline lost identity/loadout/armor: "+client.player+" weapons="+weapons+"/"+expectedWeapons+" armor="+armor+"/"+expectedArmor);
            client.decoder.applied(baseline,0,now);
            if(client.controls.stream().noneMatch(p->p.getString("action").equals("ACK")&&p.getString("token").equals(token)&&p.getLong("base")==baseVersion&&p.getString("lease").equals("lease-"+client.player)))throw new AssertionError("initial baseline not acknowledged");
            rows.add("initial-baseline,"+client.player+",entities="+snapshot.entities()+",weapons="+weapons+",armorCells="+armor+",parts="+transfer.parts().size()+",rawBytes="+transfer.bytes()+",sourceTick="+baseline.sourceTick()+",eventCut="+baseline.eventCut()+",base="+baseVersion+",serialFloor="+snapshot.serial()+",ackVerified=true,measured=false");
        }
        return sequence;
    }
    /** Fixed same-load no-event priming. Barriers exist only in this untimed setup. */
    static void prime(CoopCombatEncodeWorker encoder,List<Client> clients,List<CoopCombatEncodeWorker.Input> inputs,List<String> rows)throws Exception{
        long began=System.nanoTime();int encoded=0;long[] noTimes=new long[PRIMING+1];
        for(var input:inputs){encoder.offer(input);CoopCombatEncodeWorker.Output output=null;long deadline=System.nanoTime()+5_000_000_000L;
            while(System.nanoTime()<deadline){output=encoder.poll();if(output!=null)break;LockSupport.parkNanos(100_000);}
            if(output==null||output.error()!=null||output.frame().authorityTick()!=input.frame().authorityTick())throw new AssertionError("priming encoder failed");encoded++;
            for(String packet:output.packets()){var datagram=CoopMessages.parseDatagram(packet);for(var client:clients)for(var section:datagram.sections())client.decoder.accept(section.body(),section.chunk(),section.epoch(),input.at());}
            boolean ready=false;deadline=System.nanoTime()+5_000_000_000L;
            while(System.nanoTime()<deadline){for(var client:clients){client.consume(input.at(),noTimes,false);if(client.decoder.holding())throw new AssertionError("priming decoder held: "+client.player+" "+client.decoder.failure());}if(clients.stream().allMatch(c->c.latestTick>=input.frame().authorityTick())){ready=true;break;}LockSupport.parkNanos(100_000);}
            if(!ready)throw new AssertionError("priming decoder failed to reach tick "+input.frame().authorityTick());
        }
        if(encoded!=PRIMING)throw new AssertionError("priming omitted inputs");
        rows.add("priming,frames="+PRIMING+",encodedFrames="+encoded+",shieldHits=0,wallNs="+(System.nanoTime()-began)+",completionBarrier=true,measured=false,coldStartPerformanceAccepted=false");
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=8)throw new IllegalArgumentException("async players heavy warmup frames periodMicros output finalJar");
        boolean async=Boolean.parseBoolean(args[0]);int players=Integer.parseInt(args[1]);boolean heavy=Boolean.parseBoolean(args[2]);int warmup=Integer.parseInt(args[3]),frames=Integer.parseInt(args[4]),total=warmup+frames;long period=Long.parseLong(args[5])*1000;
        Path output=Path.of(args[6]),jar=Path.of(args[7]);Files.createDirectories(output.getParent());var rows=new ArrayList<String>();proof(jar,rows);
        if(players!=2&&players!=4||warmup<20||frames<20||period<1_000_000L)throw new IllegalArgumentException("profile bounds");
        if(!CPU.isThreadCpuTimeEnabled())CPU.setThreadCpuTimeEnabled(true);
        var trace=new ArrayList<Sample>();var traceHash=MessageDigest.getInstance("SHA-256");String dead=id(H,"enemy-14");long seq=0;int deathAt=warmup+frames/2;List<CoopCombatEncodeWorker.Input> initialPages,readyPages;var primingInputs=new ArrayList<CoopCombatEncodeWorker.Input>();
        try(var scene=new CoopCombatPlayerFleetStress.Scene(players,heavy)){
            scene.frame(0); // establish the real capture authority/session before recovery
            initialPages=scene.recovery(0);
            for(int tick=1;tick<=PRIMING;tick++){var frame=scene.frame(tick);primingInputs.add(new CoopCombatEncodeWorker.Input(frame,scene.capture.nativeStates(),100_000L+tick*STEP));}
            readyPages=scene.recovery(PRIMING);
            for(int tick=1;tick<=total;tick++){
                if(tick==deathAt)scene.retired.add("enemy-14");
                int actualTick=PRIMING+tick;var frame=scene.frame(actualTick);long now=100_000L+actualTick*STEP;var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();
                for(int h=0;h<HITS;h++)hits.add(new CoopCombatAuthorityFrame.HitEvent("shield-"+tick+"-"+h,actualTick,id(H,H+"-0"),id("guest-A","guest-A-0"),"",20+h,0,true,false,true,h*2f,tick%20));
                var deaths=tick==deathAt?List.of(new CoopCombatAuthorityFrame.Removal(dead,actualTick,true)):List.<CoopCombatAuthorityFrame.Removal>of();
                var event=new CoopCombatAuthorityFrame(S,B,H,actualTick,actualTick*STEP,List.of(),List.of(),hits,List.of(),deaths,List.of(),now);
                long first=seq+1;seq+=hits.size()+deaths.size();
                var input=new CoopCombatEncodeWorker.Input(frame,scene.capture.nativeStates(),now);trace.add(new Sample(input,event,first,seq));
                traceHash.update(CoopCombatAuthorityFrameBinary.encode(frame));traceHash.update(CoopCombatAuthorityFrameBinary.encode(event));
            }
        }
        var clients=new ArrayList<Client>();var sender=new CoopCombatEntityStream.Sender(S,B,H);var callWall=new ArrayList<Long>();long callerCpu=0,workerStart=0,workerEnd=0,processStart=0,processEnd=0;
        long packets=0,wireBytes=0,lastEncoded=-1,deadlineMisses=0,started=0,measuredStart=0;long[] offered=new long[PRIMING+total+1];var outputLatency=new ArrayList<Long>();var encodedTicks=new HashSet<Long>();var workerStats=new WorkerStats();long messageSeq=0;boolean drained=false;String latestEncoderStatistics="";
        try(var encoder=new CoopCombatEncodeWorker(sender,async)){
            for(String p:CoopCombatPlayerFleetStress.PLAYERS.subList(1,players))clients.add(new Client(p,sender.epoch,async));
            messageSeq=initialBaseline(clients,sender,initialPages,rows,messageSeq,1);
            prime(encoder,clients,primingInputs,rows);
            messageSeq=initialBaseline(clients,sender,readyPages,rows,messageSeq,2);
            started=System.nanoTime();
            for(int tick=1;tick<=total;tick++){
                long target=started+(tick-1)*period;long remaining=target-System.nanoTime();if(remaining>0)LockSupport.parkNanos(remaining);else if(tick>warmup&&-remaining>period)deadlineMisses++;
                boolean measured=tick>warmup;long callStart=System.nanoTime(),cpuStart=cpu();if(tick==warmup+1){measuredStart=callStart;processStart=OS.getProcessCpuTime();workerStart=workerCpu();workerStats.sample(true);}
                var sample=trace.get(tick-1);long now=sample.input.at();offered[PRIMING+tick]=System.nanoTime();encoder.offer(sample.input);
                // One caller frame drains only presently available output. No completion wait/barrier.
                for(CoopCombatEncodeWorker.Output out;(out=encoder.poll())!=null;){if(out.error()!=null)throw new AssertionError("encode failure",out.error());latestEncoderStatistics=out.statistics();lastEncoded=Math.max(lastEncoded,out.frame().authorityTick());encodedTicks.add(out.frame().authorityTick());if(measured)outputLatency.add(System.nanoTime()-offered[(int)out.frame().authorityTick()]);
                    for(String packet:out.packets()){packets++;wireBytes+=CoopMessages.utf8Length(packet);var d=CoopMessages.parseDatagram(packet);for(var c:clients)for(var row:d.sections())c.decoder.accept(row.body(),row.chunk(),row.epoch(),now);}}
                byte[] eventRaw=CoopCombatAuthorityFrameBinary.encode(sample.event);String data=Base64.getEncoder().encodeToString(CoopCombatAuthorityFrameTransfer.compress(eventRaw));String kinds="H".repeat(HITS)+(tick==deathAt?"D":"");
                for(var c:clients)c.decoder.control(message(scoped(c,"EVENT").put("first",sample.first).put("last",sample.last).put("kinds",kinds).put("data",data).put("signals",new JSONArray()),++messageSeq,now),now);
                for(var c:clients)c.consume(now,offered,measured);
                if(measured){callWall.add(System.nanoTime()-callStart);callerCpu+=cpu()-cpuStart;}if(measured)workerStats.sample(false);
            }
            // Final completion is correctness-only: outside timed callbacks, never counted as offload gain.
            long settleUntil=System.nanoTime()+5_000_000_000L;while(System.nanoTime()<settleUntil){long now=100_000L+(PRIMING+total)*STEP;
                for(CoopCombatEncodeWorker.Output out;(out=encoder.poll())!=null;){if(out.error()!=null)throw new AssertionError("encode failure",out.error());latestEncoderStatistics=out.statistics();lastEncoded=Math.max(lastEncoded,out.frame().authorityTick());encodedTicks.add(out.frame().authorityTick());for(String packet:out.packets()){var d=CoopMessages.parseDatagram(packet);for(var c:clients)for(var row:d.sections())c.decoder.accept(row.body(),row.chunk(),row.epoch(),now);}}
                for(var c:clients)c.consume(now,offered,false);
                if(lastEncoded>=PRIMING+total&&clients.stream().allMatch(c->c.latestTick>=PRIMING+total&&c.eventCut>=seqValue(trace))){drained=true;break;}LockSupport.parkNanos(100_000);
            }
            workerEnd=workerCpu();workerStats.sample(false);processEnd=OS.getProcessCpuTime();workerStats.rows(rows);
            rows.add("encoder-statistics,"+latestEncoderStatistics.replace(' ',','));
            rows.add("configuration,async="+async+",availableProcessors="+Runtime.getRuntime().availableProcessors()+",poolBudget="+CoopCombatWorkPool.budget()+",players="+players+",mains="+(players*15+19)+",heavy="+heavy+",warmupFrames="+warmup+",timedFrames="+frames+",periodNs="+period+",shieldHitsPerFrame="+HITS+",callerIncludesCapture=false,finalDrainIncludedInTimedCallbacks=false,primingIncludedInTimedCallbacks=false,coldStartPerformanceAccepted=false");
            rows.add("trace,sha256="+HexFormat.of().formatHex(traceHash.digest())+",frames="+total+",shieldHits="+(HITS*total)+",deathRecords=1,firstTick="+(PRIMING+1)+",finalTick="+(PRIMING+total)+",primingFrames="+PRIMING+",finalEventCut="+seqValue(trace));
            rows.add("timing,caller,cpuNs="+callerCpu+",p50WallNs="+percentile(callWall,.5)+",p95WallNs="+percentile(callWall,.95)+",p99WallNs="+percentile(callWall,.99)+",maxWallNs="+Collections.max(callWall)+",workerCpuNs="+Math.max(0,workerEnd-workerStart)+",processCpuNs="+Math.max(0,processEnd-processStart)+",measurementWallNs="+(System.nanoTime()-measuredStart)+",deadlineMisses="+deadlineMisses+",encodeLatencyP95Ns="+percentile(outputLatency,.95)+",superseded="+encoder.superseded()+",encodedTimedFrames="+encodedTicks.stream().filter(t->t>PRIMING+warmup).count());
            for(var c:clients){String stats=c.decoder.statistics();rows.add("recipient,"+c.player+",publications="+c.publications+",publicationsIncludeSetup=true"+",latestTick="+c.latestTick+",eventCut="+c.eventCut+",seenShieldHits="+c.seenHits.size()+",deathSeen="+c.seenDeaths.contains(dead)+",latencyP50Ns="+percentile(c.latency,.5)+",latencyP95Ns="+percentile(c.latency,.95)+",latencyP99Ns="+percentile(c.latency,.99)+","+stats.replace(' ',','));
                if(c.decoder.holding()||!c.seenDeaths.contains(dead)||c.eventCut!=seqValue(trace)||c.seenHits.size()!=HITS*total||!stats.contains("syncQueueOverflows=0"))throw new AssertionError("semantic failure "+c.player+": "+rows.get(rows.size()-1)+" reason="+c.decoder.failure());}
            if(!drained)throw new AssertionError("did not reach final semantic boundary");for(long tick=PRIMING+warmup+1;tick<=PRIMING+total;tick++)if(!encodedTicks.contains(tick))throw new AssertionError("timed encode work was superseded; cannot claim fair ON/OFF gain at tick "+tick);rows.add("acceptance,passed=true,nativeFPSMeasured=false,nativeShieldCollisionCostMeasured=false,realMachineClassesMeasured=false,realNetworkingMeasured=false");
        }finally{clients.forEach(Client::close);Files.write(output,rows);}
    }
    static long seqValue(List<Sample> trace){return trace.get(trace.size()-1).last;}
}
