package coop.combat;

import coop.util.CoopPerformanceDiagnostics;
import com.fs.starfarer.api.combat.listeners.AdvanceableListener;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Isolated static-lifecycle/disabled probe invoked by the diagnostic regression. */
public final class CoopDiagnostics282ModeProbe {
    static Field field(String name)throws Exception{var f=CoopPerformanceDiagnostics.class.getDeclaredField(name);f.setAccessible(true);return f;}
    static void invoke(String name)throws Exception{var m=CoopPerformanceDiagnostics.class.getDeclaredMethod(name);m.setAccessible(true);m.invoke(null);}
    static void check(boolean value,String text){if(!value)throw new AssertionError(text);}
    static void blocked(Thread thread)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(thread.getState()!=Thread.State.BLOCKED&&System.nanoTime()<until)Thread.yield();check(thread.getState()==Thread.State.BLOCKED,"expected controlled monitor wait");}
    static List<?> drain(Object buffer)throws Exception{var m=buffer.getClass().getDeclaredMethod("drain");m.setAccessible(true);return (List<?>)m.invoke(buffer);}
    public static void main(String[] args)throws Exception{
        String mode=args[0];var failure=new AtomicReference<Throwable>();
        if(mode.equals("history")){
            var directory=java.nio.file.Files.createDirectories(java.nio.file.Path.of(args[1]));
            coop.util.CoopBattleDetail282Test.blockedHistoryProbe(directory);
        }else if(mode.equals("disabled")){
            check(!CoopPerformanceDiagnostics.enabled(),"disabled flag ignored");
            var rig=new CoopD11AWWeaponsTest.Rig();var clockCalls=new AtomicInteger();var calls=new AtomicInteger();
            var steps=new CoopCombatNativeSteps(rig.engine,(ship,now)->calls.incrementAndGet(),()->{clockCalls.incrementAndGet();return 0;});
            steps.prepare(rig.ship,1000);var listener=(AdvanceableListener)rig.listeners.get(0);
            for(int i=0;i<32;i++){listener.advance(.016f);check(steps.weaponSampleStart(rig.ship)==0,"disabled weapon timer");}
            check(calls.get()==32&&clockCalls.get()==33,"diagnostic altered native clock or driver calls");
            check(Math.abs(steps.seconds(rig.ship)-.512)<.00001,"native seconds changed");
            check(steps.statistics().contains("nativeStepTimedDriverCalls=0"),"disabled samples counted");steps.cleanup();
            CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.REPLICA,"ignored");invoke("ensureStarted");
            check(field("reporter").get(null)==null&&drain(field("DETAILS").get(null)).isEmpty(),"disabled reporter/queue activated");
        }else if(mode.equals("close-race")){
            Thread starter;
            synchronized(CoopPerformanceDiagnostics.class){
                starter=new Thread(()->{try{invoke("ensureStarted");}catch(Throwable e){failure.set(e);}});starter.start();blocked(starter);invoke("closeHistory");
            }
            starter.join(5000);check(!starter.isAlive()&&failure.get()==null,"startup race failed");
            CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.PEER,"late");invoke("ensureStarted");
            check(field("reporter").get(null)==null&&!(boolean)field("started").get(null),"reporter resurrected");check(drain(field("DETAILS").get(null)).isEmpty(),"late queue retained");
        }else if(mode.equals("late-race")){
            invoke("ensureStarted");Object buffer=field("DETAILS").get(null);Object reporter=field("reporter").get(null);Thread late;
            synchronized(buffer){
                late=new Thread(()->{try{CoopPerformanceDiagnostics.battleDetail(CoopPerformanceDiagnostics.DetailKind.RECOVERY,"late");}catch(Throwable e){failure.set(e);}});late.start();blocked(late);invoke("closeHistory");
            }
            late.join(5000);check(!late.isAlive()&&failure.get()==null,"late producer failed");invoke("ensureStarted");
            check(field("reporter").get(null)==reporter&&((ExecutorService)reporter).isShutdown(),"closed reporter replaced");check(drain(buffer).isEmpty(),"closed buffer reopened");
        }else throw new AssertionError(mode);
        System.out.println("passed "+mode);
    }
}
