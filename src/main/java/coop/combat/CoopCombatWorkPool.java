package coop.combat;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.zip.Deflater;

/** Shared, bounded DTO-only codec lanes. Coordinator tasks never wait on their own executor. */
final class CoopCombatWorkPool {
 static final String OPTION="coop.combat.syncWorkers";
 record Profile(String name,int logicalProcessors,int helpers,int decodeItems,long decodeNanos){
  int totalWorkers(){return 1+helpers;}
 }
 static Profile profile(int cpus){
  int n=Math.max(1,cpus);
  if(n>=16)return new Profile("high",n,3,128,6_000_000L);
  if(n>=8)return new Profile("balanced",n,1,96,4_500_000L);
  return new Profile("low",n,0,64,3_000_000L);
 }
 static Profile profile(){return profile(Runtime.getRuntime().availableProcessors());}
 private static ThreadPoolExecutor pool,helpers;private static int users;
 static boolean enabled(){return Boolean.parseBoolean(System.getProperty(OPTION,"false"));}
 static int budget(){return profile().totalWorkers();}
 static synchronized Executor acquire(){
  if(pool==null||pool.isShutdown()){
   var p=profile();pool=executor(1,16,"coop-combat-codec",false);
   helpers=p.helpers()==0?null:executor(p.helpers(),8,"coop-combat-codec-helper",true);
  }
  users++;return pool;
 }
 private static ThreadPoolExecutor executor(int count,int queue,String name,boolean compression){
  var next=new java.util.concurrent.atomic.AtomicInteger();
  return new ThreadPoolExecutor(count,count,1,TimeUnit.SECONDS,new ArrayBlockingQueue<>(queue),r->{
   var t=new Thread(()->{try{r.run();}finally{if(compression)CompressionCodec.clear();}},name+(count==1?"":"-"+next.incrementAndGet()));t.setDaemon(true);return t;
  },new ThreadPoolExecutor.AbortPolicy());
 }
 static synchronized Compression compression(){return new Compression(profile(),helpers);}
 static synchronized void release(){if(users>0&&--users==0){if(pool!=null)pool.shutdown();if(helpers!=null)helpers.shutdown();pool=helpers=null;}}
 /** One encoder's helper accounting. Small frames retain the original reusable serial compressor. */
 static final class Compression {
  private final Profile profile;private final ExecutorService executor;
  private final AtomicLong jobs=new AtomicLong(),rejected=new AtomicLong(),parallelFrames=new AtomicLong();
  Compression(Profile profile,ExecutorService executor){this.profile=Objects.requireNonNull(profile);this.executor=executor;}
  List<byte[]> compress(List<byte[]> raw,Function<byte[],byte[]> serial){
   long bytes=0;for(var row:raw)bytes+=row.length;
   int count=executor==null?0:Math.min(profile.helpers(),raw.size()/2);
   if(count==0||raw.size()<4||bytes<16*1024)return raw.stream().map(serial).toList();
   parallelFrames.incrementAndGet();var results=new byte[raw.size()][];var futures=new ArrayList<Future<?>>();
   // Helpers take disjoint batches; only this coordinator joins. No Sender lock is held.
   for(int lane=1;lane<=count;lane++){
    final int first=lane;final int stride=count+1;
    try{futures.add(executor.submit(()->{for(int i=first;i<raw.size();i+=stride)results[i]=CompressionCodec.current().compress(raw.get(i));}));jobs.incrementAndGet();}
    catch(RejectedExecutionException ex){rejected.incrementAndGet();for(int i=first;i<raw.size();i+=stride)results[i]=serial.apply(raw.get(i));}
   }
   for(int i=0;i<raw.size();i+=count+1)results[i]=serial.apply(raw.get(i));
   boolean interrupted=false;
   for(var future:futures)for(;;)try{future.get();break;}catch(InterruptedException ex){interrupted=true;}catch(ExecutionException ex){throw new IllegalStateException("combat compression helper failed",ex.getCause());}
   if(interrupted)Thread.currentThread().interrupt();
   return List.of(results);
  }
  String statistics(){return "codecProfile="+profile.name()+" codecLogicalProcessors="+profile.logicalProcessors()+" codecWorkerBudget="+profile.totalWorkers()+" codecHelperBudget="+profile.helpers()+" codecHelperJobs="+jobs.get()+" codecParallelFrames="+parallelFrames.get()+" codecHelperRejected="+rejected.get();}
 }
 private static final class CompressionCodec {
  private static final ThreadLocal<CompressionCodec> LOCAL=new ThreadLocal<>();
  private final Deflater z=new Deflater(Deflater.BEST_SPEED);private byte[] buffer=new byte[8192];
  static CompressionCodec current(){var c=LOCAL.get();if(c==null){c=new CompressionCodec();LOCAL.set(c);}return c;}
  static void clear(){var c=LOCAL.get();if(c!=null)c.z.end();LOCAL.remove();}
  byte[] compress(byte[] raw){if(raw.length>CoopCombatStreamWire.MAX_RECORD_BYTES)throw new IllegalArgumentException("stream record cap");z.reset();z.setInput(raw);z.finish();if(buffer.length<raw.length+128)buffer=new byte[raw.length+128];int n=z.deflate(buffer);if(!z.finished())throw new IllegalArgumentException("compressed stream exceeds bound");return Arrays.copyOf(buffer,n);}
 }
 private CoopCombatWorkPool(){}
}
