package coop.combat;

import java.util.*;
import java.util.concurrent.*;

/** One encoder owns its delta journal. Only immutable value snapshots cross this boundary. */
final class CoopCombatEncodeWorker implements AutoCloseable {
 record Input(CoopCombatAuthorityFrame frame,Map<String,CoopCombatNativeRuntime.State> runtime,long at){Input{runtime=Map.copyOf(runtime);}}
 record Output(CoopCombatAuthorityFrame frame,List<String> packets,long micros,String statistics,Throwable error){}
 private final CoopCombatEntityStream.Sender sender;
 private final java.util.zip.Deflater compressor=new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
 private final Executor executor;private final boolean asynchronous;private final CoopCombatWorkPool.Compression compression;
 private final ArrayDeque<Output> completed=new ArrayDeque<>();
 private final Map<String,Request> requests=new LinkedHashMap<>();
 private record Request(String ids,long at){}
 private Input pending;private boolean running,closed;private long superseded,pendingEntered,queueAgePeakNs,callerInline;
 CoopCombatEncodeWorker(CoopCombatEntityStream.Sender sender){this(sender,CoopCombatWorkPool.enabled());}
 CoopCombatEncodeWorker(CoopCombatEntityStream.Sender sender,boolean asynchronous){this.sender=sender;this.asynchronous=asynchronous;executor=asynchronous?CoopCombatWorkPool.acquire():null;compression=asynchronous?CoopCombatWorkPool.compression():null;}
 synchronized void offer(Input input){if(closed)return;if(pending!=null)superseded++;pending=input;pendingEntered=System.nanoTime();start();}
 synchronized void request(String player,String ids,long now){if(closed)return;if(requests.size()<8||requests.containsKey(player))requests.put(player,new Request(ids,now));}
 synchronized Output poll(){if(!asynchronous&&!closed&&!running&&pending!=null&&completed.isEmpty()){running=true;encode();}var out=completed.pollFirst();start();return out;}
 synchronized long superseded(){return superseded;}
 private void start(){if(asynchronous&&!closed&&!running&&pending!=null&&completed.size()<2){running=true;try{executor.execute(this::encode);}catch(RejectedExecutionException ex){running=false;}}}
 private void encode(){
  Input in;Map<String,Request> rebuilds;
  synchronized(this){if(closed){running=false;compressor.end();return;}in=pending;pending=null;queueAgePeakNs=Math.max(queueAgePeakNs,System.nanoTime()-pendingEntered);if(!asynchronous)callerInline++;rebuilds=new LinkedHashMap<>(requests);requests.clear();}
  long start=System.nanoTime();Output result;
  try{for(var e:rebuilds.entrySet())sender.request(e.getKey(),e.getValue().ids(),e.getValue().at());var packets=List.copyOf(sender.encode(in.frame(),in.runtime(),in.at(),compressor,compression));result=new Output(in.frame(),packets,(System.nanoTime()-start)/1000,sender.statistics()+" codecMode="+(asynchronous?"async":"sync")+" codecCallerInline="+callerInline+" codecEncodeQueueAgePeakUs="+(queueAgePeakNs/1000)+(compression==null?"":(" "+compression.statistics())),null);}
  catch(RuntimeException|LinkageError ex){result=new Output(in.frame(),List.of(),(System.nanoTime()-start)/1000,"",ex);}
  coop.util.CoopPerformanceDiagnostics.sample(coop.util.CoopPerformanceDiagnostics.Stage.ENCODE,(System.nanoTime()-start));
  synchronized(this){if(!closed)completed.addLast(result);else compressor.end();running=false;start();notifyAll();}
 }
 @Override public synchronized void close(){if(closed)return;closed=true;pending=null;completed.clear();requests.clear();if(!running)compressor.end();if(asynchronous)CoopCombatWorkPool.release();}
}
