package coop.combat;

import coop.net.CoopMessages;
import coop.util.CoopPerformanceDiagnostics;
import com.fs.starfarer.api.combat.listeners.AdvanceableListener;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatDiagnosticTimingTest.histogram;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatDiagnostics282Test {
    static List<String> details()throws Exception{
        var field=CoopPerformanceDiagnostics.class.getDeclaredField("DETAILS");field.setAccessible(true);Object buffer=field.get(null);
        var drain=buffer.getClass().getDeclaredMethod("drain");drain.setAccessible(true);
        @SuppressWarnings("unchecked") var rows=(List<String>)drain.invoke(buffer);return rows;
    }
    @Test void realRemoteBeamKeepsEveryNativeSubstepAmountAndAmmoWhileTimingOneInSixteen()throws Exception{
        var f=new CoopD11AWWeaponsTest.Rig();f.local=false;f.beam=true;
        var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});
        var driver=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_STEP_SAMPLED);var weapons=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_WEAPON_STEP_SAMPLED);
        try{
            replica.nativeStates(Map.of(CoopD11AWWeaponsTest.ID,CoopCombat280EffectsTest.thrust()));
            replica.offer(CoopD11AWWeaponsTest.frame(1,false,true),1000);replica.advance(1000);driver.drain();weapons.drain();
            int ammo=f.ammo;double expected=0;
            for(int i=0;i<32;i++){float amount=i%2==0?.016f:.048f;expected+=amount;CoopCombat280EffectsTest.nativeStep(f,amount);assertTrue(f.force);assertFalse(f.noFire);assertEquals(ammo,f.ammo);}
            assertEquals(expected,replica.nativeStepSeconds(f.ship),.00001);assertEquals(2,driver.drain().count());assertEquals(2,weapons.drain().count());
            assertTrue(replica.statistics().contains("nativeStepDriverCalls=32"));assertTrue(replica.statistics().contains("nativeStepTimedWeaponCalls=2"));
            var old=f.listeners.stream().filter(x->x instanceof AdvanceableListener).map(x->(AdvanceableListener)x).findFirst().orElseThrow();
            replica.baseline(1000,0);assertFalse(f.force);old.advance(.048f);assertFalse(f.force);assertEquals(0,driver.drain().count());
            replica.offer(CoopD11AWWeaponsTest.frame(2,false,true),1000);replica.advance(1000);CoopCombat280EffectsTest.nativeStep(f,.016f);assertTrue(f.force);
            replica.cleanup();old.advance(.048f);assertFalse(f.force);assertTrue(f.listeners.isEmpty());
        }finally{replica.cleanup();}
    }
    @Test void samplingIsPerShipAndExceptionalSelectedDriverDoesNotLeakItsScope()throws Exception{
        var a=new CoopD11AWWeaponsTest.Rig();var b=new CoopD11AWWeaponsTest.Rig();var now=new AtomicLong(1000);var calls=new IdentityHashMap<Object,Integer>();
        var timer=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_STEP_SAMPLED);var weapon=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_WEAPON_STEP_SAMPLED);timer.drain();weapon.drain();
        var holder=new CoopCombatNativeSteps[1];holder[0]=new CoopCombatNativeSteps(a.engine,(ship,wall)->{
            int count=calls.merge(ship,1,Integer::sum);assertEquals(1000,wall);
            if(ship==a.ship&&count==16)throw new IllegalStateException("selected driver fails once");
            long started=holder[0].weaponSampleStart(ship);if(started!=0)CoopPerformanceDiagnostics.elapsed(CoopPerformanceDiagnostics.Stage.REPLICA_NATIVE_WEAPON_STEP_SAMPLED,started);
        },now::get);var steps=holder[0];
        try{
            steps.prepare(a.ship,1000);steps.prepare(b.ship,1000);var first=(AdvanceableListener)a.listeners.get(0);var second=(AdvanceableListener)b.listeners.get(0);
            first.advance(0);first.advance(Float.NaN);now.set(999);first.advance(.016f);now.set(1000);
            for(int i=0;i<32;i++){first.advance(.016f);if(i%2==0)second.advance(.048f);assertEquals(0,steps.weaponSampleStart(a.ship));}
            assertEquals(32,calls.get(a.ship));assertEquals(16,calls.get(b.ship));assertEquals(3,timer.drain().count());assertEquals(2,weapon.drain().count());
            assertTrue(steps.statistics().contains("nativeStepFailures=1"));assertTrue(steps.statistics().contains("nativeStepDriverCalls=48"));assertTrue(steps.statistics().contains("nativeStepTimedDriverCalls=3"));
            steps.cleanup();first.advance(.016f);second.advance(.016f);assertEquals(32,calls.get(a.ship));assertEquals(16,calls.get(b.ship));assertEquals(0,steps.weaponSampleStart(a.ship));
        }finally{steps.cleanup();}
    }
    @Test void actualRecoveryDetailsKeepOpeningCauseAndCurrentFailureWithoutChangingAdmission()throws Exception{
        details();try(var r=new CoopCombatEfficiency281Test.RecoveryRig()){
            r.message("p0",r.envelope("REQUEST","p0").put("lease","old").put("reason","foreign"));assertTrue(details().isEmpty());
            r.request("p0","reliable event gap");var opened=details();assertEquals(1,opened.size());assertTrue(opened.get(0).contains("observedAtMillis=100000"));assertTrue(opened.get(0).contains("battle=b"));assertTrue(opened.get(0).contains("combatRole=authority"));assertTrue(opened.get(0).contains("trigger=reliable event gap"));
            r.request("p0","duplicate in-flight");assertTrue(details().isEmpty());assertEquals(1,r.server.state("p0").baselineAttempts);
            r.server.tick(++r.now);r.server.tick(++r.now);details();r.now+=12001;r.server.tick(r.now);
            var timedOut=details();assertTrue(timedOut.stream().anyMatch(x->x.contains("player=p0")&&x.contains("failures=baseline commit timeout under congestion")&&x.contains("recoveryTrigger=reliable event gap")&&x.contains("observedAtMillis="+r.now)));
            r.request("p0","later timeout");assertTrue(details().stream().noneMatch(x->x.contains("detail=RECOVERY")));assertEquals(2,r.server.state("p0").baselineAttempts);
            r.commit("p0");assertEquals(0,r.server.state("p0").baselineAttempts);assertEquals("",r.server.state("p0").failure);assertEquals("reliable event gap",r.server.state("p0").recoveryTrigger);
        }finally{details();}
    }
    @Test void actualGuestFrameTimesInboundAndFlushAndKeepsExplicitDiagnosticScope()throws Exception{
        try(var p=new CoopCombatPause280Test.Party(2)){
            var bridge=p.bridges.get(p.room.a);var engine=p.engines.get(p.room.a);p.initializeGuests();bridge.handle(CoopCombatPause280Test.state(bridge,p.source.epoch,0,false));
            var frame=new CoopCombatAuthorityFrame(p.room.a.session.sessionId(),p.battle,p.room.h.id(),1,33,List.of(),List.of(),List.of(),List.of(),List.of()).withAuthorityMillis(p.now.get());
            var packets=p.source.encode(frame,Map.of(),p.now.get());var drains=new AtomicInteger();
            bridge.setCombatInboundDrainer(()->{drains.incrementAndGet();for(String packet:packets){var datagram=CoopMessages.parseDatagram(packet);for(var section:datagram.sections())bridge.enqueueAuthorityFrameChunk(p.room.h.id(),section.body(),section.chunk(),section.epoch(),p.now.get());}});
            var inbound=histogram(CoopPerformanceDiagnostics.Stage.COMBAT_INBOUND);var flush=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_FLUSH);var present=histogram(CoopPerformanceDiagnostics.Stage.REPLICA_PRESENTATION);inbound.drain();flush.drain();present.drain();details();
            bridge.onCombatFrame(engine.api,p.now.get());assertEquals(1,drains.get());assertEquals(1,inbound.drain().count());assertEquals(1,flush.drain().count());assertEquals(1,present.drain().count());
            assertNotNull(get(bridge,"latestRemoteAuthorityFrame"));var lines=details();assertTrue(lines.stream().anyMatch(x->x.contains("detail=REPLICA")&&x.contains("observedAtMillis="+p.now.get())&&x.contains("battle="+p.battle)&&x.contains("localPlayer="+p.room.a.id())&&x.contains("role=GUEST")&&x.contains("combatRole=replica")));
            bridge.setCombatInboundDrainer(()->{throw new IllegalStateException("inbound fixture");});assertThrows(IllegalStateException.class,()->bridge.onCombatFrame(engine.api,p.now.get()));assertEquals(1,inbound.drain().count());
        }finally{details();}
    }
}
