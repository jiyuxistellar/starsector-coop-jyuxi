package coop.combat;
import java.lang.management.*;
import coop.util.CoopPerformanceDiagnostics;
/** Real callback spacing and CPU consumed by this callback, not simulated game seconds or GPU time. */
final class CoopCombatFrameProfiler {
 private static final ThreadMXBean CPU=ManagementFactory.getThreadMXBean();
 private long last,lastCpu=-1,lastThread=-1;
 private final java.util.function.LongSupplier wallClock,cpuClock,threadClock;
 CoopCombatFrameProfiler(){this(System::nanoTime,CoopCombatFrameProfiler::cpu,()->Thread.currentThread().getId());}
 CoopCombatFrameProfiler(java.util.function.LongSupplier wall,java.util.function.LongSupplier cpu,java.util.function.LongSupplier thread){wallClock=wall;cpuClock=cpu;threadClock=thread;}
 long begin(){long now=wallClock.getAsLong(),current=cpuClock.getAsLong(),thread=threadClock.getAsLong();
  if(last!=0&&now>last&&now-last<5_000_000_000L){CoopPerformanceDiagnostics.sample(CoopPerformanceDiagnostics.Stage.FRAME_INTERVAL,now-last);
   if(thread==lastThread&&lastCpu>=0&&current>=lastCpu)CoopPerformanceDiagnostics.sample(CoopPerformanceDiagnostics.Stage.FRAME_THREAD_CPU,current-lastCpu);}
  last=now;lastCpu=current;lastThread=thread;return now;}
 static long cpu(){try{return CPU.isCurrentThreadCpuTimeSupported()&&CPU.isThreadCpuTimeEnabled()?CPU.getCurrentThreadCpuTime():-1;}catch(RuntimeException|LinkageError ex){return -1;}}
 void end(long wall,long cpu){CoopPerformanceDiagnostics.sample(CoopPerformanceDiagnostics.Stage.COMBAT_CALLBACK,wallClock.getAsLong()-wall);long after=cpuClock.getAsLong();if(cpu>=0&&after>=cpu)CoopPerformanceDiagnostics.sample(CoopPerformanceDiagnostics.Stage.GAME_THREAD_CPU,after-cpu);}
}
