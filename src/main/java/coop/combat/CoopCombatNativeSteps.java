package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.listeners.AdvanceableListener;
import java.util.*;
import java.util.function.*;
import coop.util.CoopPerformanceDiagnostics;

/** Battle-owned native substep hook. Holds no authority and never writes health/ammo. */
final class CoopCombatNativeSteps {
    private final CombatEngineAPI engine;
    private final BiConsumer<ShipAPI,Long> driver;
    private final LongSupplier nanos;
    private final IdentityHashMap<ShipAPI,Step> steps=new IdentityHashMap<>();
    private boolean closed;
    private long advances,failures,expired,driverCalls,timedDriverCalls,timedWeaponCalls;
    private final class Step implements AdvanceableListener {
        final ShipAPI ship;boolean retired,sampled;long anchorWall,anchorNano,driverCalls;double seconds;
        Step(ShipAPI ship){this.ship=ship;}
        public void advance(float amount){
            if(closed||retired||steps.get(ship)!=this||!Float.isFinite(amount)||amount<=0||engine.isPaused())return;
            seconds+=amount;advances++;
            long elapsed=nanos.getAsLong()-anchorNano;
            if(elapsed<0){expired++;return;}
            if(elapsed>500_000_000L)expired++;
            if(CoopPerformanceDiagnostics.enabled()){
                CoopCombatNativeSteps.this.driverCalls++;
                sampled=(++driverCalls&15)==0;
            }
            long diagnosticStarted=sampled?CoopPerformanceDiagnostics.start():0;
            if(diagnosticStarted!=0)timedDriverCalls++;
            try{driver.accept(ship,anchorWall+elapsed/1_000_000L);}
            catch(RuntimeException|LinkageError ex){failures++;}
            finally{
                sampled=false;
                if(diagnosticStarted!=0)CoopPerformanceDiagnostics.elapsed(CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_STEP_SAMPLED,diagnosticStarted);
            }
        }
    }
    CoopCombatNativeSteps(CombatEngineAPI engine,BiConsumer<ShipAPI,Long> driver){this(engine,driver,System::nanoTime);}
    CoopCombatNativeSteps(CombatEngineAPI engine,BiConsumer<ShipAPI,Long> driver,LongSupplier nanos){this.engine=engine;this.driver=driver;this.nanos=nanos;}
    boolean prepare(ShipAPI ship,long now){
        if(closed||ship==null)return false;
        Step step=steps.get(ship);
        if(step==null){
            if(steps.size()>=512)return false;
            step=new Step(ship);steps.put(ship,step);
            try{ship.addListener(step);}catch(RuntimeException|LinkageError ex){
                step.retired=true;steps.remove(ship);failures++;
                // Some adapters register before throwing. Retire and detach that partial hook.
                try{ship.removeListener(step);}catch(RuntimeException|LinkageError ignored){failures++;}
                return false;
            }
        }
        step.anchorWall=now;step.anchorNano=nanos.getAsLong();return true;
    }
    boolean contains(ShipAPI ship){return !closed&&steps.containsKey(ship);}
    long weaponSampleStart(ShipAPI ship){
        if(!CoopPerformanceDiagnostics.enabled())return 0;
        Step step=steps.get(ship);
        if(closed||step==null||!step.sampled)return 0;
        long started=CoopPerformanceDiagnostics.start();if(started!=0)timedWeaponCalls++;return started;
    }
    double seconds(ShipAPI ship){Step s=steps.get(ship);return s==null?0:s.seconds;}
    void forget(ShipAPI ship){Step step=steps.remove(ship);if(step==null)return;step.retired=true;try{ship.removeListener(step);}catch(RuntimeException|LinkageError ex){failures++;}}
    void baseline(){for(var ship:new ArrayList<>(steps.keySet()))forget(ship);}
    void cleanup(){if(closed)return;closed=true;baseline();}
    String statistics(){return "nativeStepDrivers="+steps.size()+" nativeSteps="+advances+" nativeStepExpired="+expired+" nativeStepFailures="+failures
            +" nativeStepDriverCalls="+driverCalls+" nativeStepTimedDriverCalls="+timedDriverCalls+" nativeStepTimedWeaponCalls="+timedWeaponCalls+" nativeStepSamplingEvery=16";}
}
