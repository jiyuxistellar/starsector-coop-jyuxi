package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.AdvanceableListener;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Production source estimator + actual native-step listener, with explicit vector integration.
 * These API scenes test timing/ownership, not native renderer FPS or a live network. */
class CoopCombat280MotionClockTest {
    static final String ID=CoopCombat279ReplicaLifecycleTest.ENTITY;
    static final class Body implements AutoCloseable {
        final Vector2f at=new Vector2f(),velocity=new Vector2f(200,0),mouse=new Vector2f(123,456);
        final List<Object> listeners=new ArrayList<>();final Map<String,MutableStat> stats=new HashMap<>();
        float facing,angular,hp=1000;boolean paused,local,phased;int advances,timeWrites;
        ShipSystemAPI system;
        final MutableShipStatsAPI mutable=api(MutableShipStatsAPI.class,(m,a)->stats.computeIfAbsent(m,k->new MutableStat(1)));
        final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
            case "getFleetMemberId","getId"->"a";case "getOwner","getOriginalOwner"->1;
            case "getLocation"->at;case "getVelocity"->velocity;case "getMouseTarget"->mouse;
            case "getFacing"->facing;case "setFacing"->{facing=(float)a[0];yield null;}
            case "getAngularVelocity"->angular;case "setAngularVelocity"->{angular=(float)a[0];yield null;}
            case "getHitpoints"->hp;case "setHitpoints"->{hp=(float)a[0];yield null;}
            case "getMaxHitpoints","getMaxFlux"->1000f;case "isAlive"->hp>0;case "isHulk"->hp<=0;
            case "getMutableStats"->mutable;case "getAllWeapons","getWeaponGroupsCopy"->List.of();
            case "getCollisionClass"->CollisionClass.SHIP;case "getAlphaMult","getExtraAlphaMult","getExtraAlphaMult2"->1f;
            case "isPhased"->phased;case "setPhased"->{phased=(boolean)a[0];yield null;}
            case "getSystem"->system;case "addListener"->{listeners.add(a[0]);yield null;}
            case "removeListener"->{listeners.remove(a[0]);yield null;}case "advance"->{advances++;yield null;}default->null;
        });
        final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->List.of(ship);case "getProjectiles","getMissiles"->List.of();case "isEntityInPlay"->a[0]==ship;
            case "isPaused"->paused;case "getPlayerShip"->local?ship:null;case "advance"->{advances++;yield null;}
            case "getTimeMult"->{timeWrites++;yield new MutableStat(1);}default->null;
        });
        final CoopCombatNativeSteps steps=new CoopCombatNativeSteps(engine,(s,t)->{},()->0);
        void integrate(float amount){if(paused)return;for(var listener:List.copyOf(listeners))if(listener instanceof AdvanceableListener l)l.advance(amount);at.translate(velocity.x*amount,velocity.y*amount);facing+=angular*amount;}
        void scale(float value){mutable.getTimeMult().modifyMult("native-phase-test",value);}
        public void close(){steps.cleanup();}
    }
    static CoopCombatAuthorityFrame frame(long tick,long sim,long wall,float x,float vx){
        var e=new CoopCombatAuthorityFrame.EntityState(ID,"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"wolf","Wolf",x,0,vx,0,0,0,1,0,0,true);
        return new CoopCombatAuthorityFrame("s","b","host",tick,sim,List.of(e),List.of(),List.of(),List.of(),List.of(),List.of(),wall);
    }
    @TestFactory Collection<DynamicTest> sourceRatesAndRealNativeCounterAtDifferentRenderCadences(){
        var tests=new ArrayList<DynamicTest>();
        for(boolean local:new boolean[]{false,true})for(double rate:new double[]{.45,.8,1})for(int cadence:new int[]{22,30,60,0}){
            tests.add(DynamicTest.dynamicTest((local?"local":"remote")+" rate="+rate+" fps="+cadence,()->matrix(local,rate,cadence)));
        }return tests;
    }
    static void matrix(boolean local,double sourceRate,int fps){
        try(var b=new Body()){
            var buffer=new CoopCombatSnapshotBuffer();var clock=new CoopCombatPresentationClock();var remote=new CoopCombatNativeRemoteMotion();var pilot=new CoopCombatLocalMotion();
            b.steps.prepare(b.ship,1000);long nextSample=0,tick=0,previous=0;float last=0;double errorSquared=0,maxError=0;int measured=0;
            int[] jitter={36,50,40,65,34};
            for(int render=0;;render++){
                long elapsed=render==0?0:fps>0?Math.round(render*1000.0/fps):previous+jitter[(render-1)%jitter.length];if(elapsed>18000)break;
                if(render>0)b.integrate((float)Math.min(1.0/30,(elapsed-previous)/1000.0));
                while(nextSample<=elapsed-40||render==0&&tick==0){
                    long sim=Math.round(nextSample*sourceRate);var f=frame(++tick,sim,nextSample,sim*.2f,200);
                    buffer.offer(f,1000+nextSample+40);nextSample+=33;
                }
                long now=1000+elapsed;var sample=buffer.motionSample(ID);var e=sample.state();
                float forward=clock.compensate(b.ship,now,b.steps.seconds(b.ship),true,buffer.rate(),1,false,true,local,false);
                var target=CoopCombatNativeRemoteMotion.project(sample,e,now,buffer.rate(),1);
                if(local)pilot.applyContinuous(b.ship,sample,target,now,false,forward);
                else remote.applyContinuous(b.ship,sample,e,sample.tick(),now,buffer.rate(),false,false,forward);
                clock.displayed(b.ship);
                if(elapsed>5000){double speed=(b.at.x-last)*1000/(elapsed-previous),error=speed-200*sourceRate;errorSquared+=error*error;measured++;maxError=Math.max(maxError,Math.abs(b.at.x-(elapsed-40)*.2*sourceRate));assertTrue(speed>=-.01,"clock correction cannot reverse ordinary forward motion");}
                last=b.at.x;previous=elapsed;
            }
            double rms=Math.sqrt(errorSquared/measured);
            assertEquals(sourceRate,buffer.rate(),.003,"actual source estimator");assertTrue(rms<4,"speed RMS="+rms);assertTrue(maxError<35,"pose error="+maxError);
            assertEquals(200,b.velocity.x);assertEquals(0,b.advances);assertEquals(0,b.timeWrites);
            System.out.printf(Locale.ROOT,"S19_CLOCK local=%s rate=%.2f fps=%d speedRms=%.3f poseMax=%.3f%n",local,sourceRate,fps,rms,maxError);
        }
    }
    @TestFactory Collection<DynamicTest> productionReplicaUsesTheSameClockForManualAndRemoteShips(){
        var tests=new ArrayList<DynamicTest>();
        for(boolean local:new boolean[]{false,true})for(double rate:new double[]{.45,.8,1})for(int cadence:new int[]{22,30,60,0})
            tests.add(DynamicTest.dynamicTest("replica "+local+" rate="+rate+" fps="+cadence,()->productionMatrix(local,rate,cadence)));
        return tests;
    }
    static void productionMatrix(boolean local,double rate,int fps){
        var previousSector=Global.getSector();Global.setSector(null);
        try(var b=new Body()){
            b.local=local;var replica=new CoopCombatEngineReplica(b.engine,local?"host":"guest",r->{});
            try{
                long next=0,tick=0,previous=0;float last=0;double square=0,maxError=0;int count=0;int[] jitter={36,50,40,65,34};
                for(int render=0;;render++){
                    long elapsed=render==0?0:fps>0?Math.round(render*1000.0/fps):previous+jitter[(render-1)%5];if(elapsed>12000)break;
                    if(render>0)b.integrate((float)Math.min(1.0/30,(elapsed-previous)/1000.0));
                    while(next<=elapsed-40||render==0&&tick==0){long sim=Math.round(next*rate);replica.offer(frame(++tick,sim,next,sim*.2f,200),1000+next+40);next+=33;}
                    replica.advance(1000+elapsed);
                    if(elapsed>5000){double speed=(b.at.x-last)*1000/(elapsed-previous),error=speed-200*rate;square+=error*error;count++;maxError=Math.max(maxError,Math.abs(b.at.x-(elapsed-40)*.2*rate));assertTrue(speed>=-.01);}
                    previous=elapsed;last=b.at.x;
                }
                assertTrue(Math.sqrt(square/count)<4,"full replica speed RMS="+Math.sqrt(square/count));assertTrue(maxError<35,"pose error="+maxError);
                long adjusted=CoopCombat279PresentationTest.count(replica.statistics(),"visualClockAdjustments");
                if(rate==1&&fps==60)assertEquals(0,adjusted,"matching native/source clocks need no visual compensation");
                else assertTrue(adjusted>0);
                assertEquals(200,b.velocity.x);assertEquals(0,b.advances);assertEquals(0,b.timeWrites);
            }finally{replica.cleanup();}
        }finally{Global.setSector(previousSector);}
    }
    @Test void clockRollbackReanchorsTheFollowingFrameWithoutCompensatingTheLostWallInterval(){
        try(var b=new Body()){
            var c=new CoopCombatPresentationClock();c.compensate(b.ship,1000,0,true,1,1,false,true,false,false);
            b.at.x=3.2f;c.compensate(b.ship,900,.016,true,1,1,false,true,false,false);assertEquals(3.2,b.at.x,.001);
            b.at.x=6.4f;c.compensate(b.ship,1001,.032,true,1,1,false,true,false,false);assertEquals(6.4,b.at.x,.001);
        }
    }
    @Test void nativeCounterResetUnavailablePauseAndModeChangesNeverDoubleIntegrate(){
        try(var b=new Body()){
            var c=new CoopCombatPresentationClock();b.steps.prepare(b.ship,1000);
            c.compensate(b.ship,1000,0,true,1,1,false,true,false,false);c.displayed(b.ship);
            b.integrate(.0333333f);c.compensate(b.ship,1050,b.steps.seconds(b.ship),true,1,1,false,true,false,false);c.displayed(b.ship);assertEquals(10,b.at.x,.001);
            b.steps.baseline();b.steps.prepare(b.ship,1050);b.integrate(.0333333f);float before=b.at.x;
            c.compensate(b.ship,1100,b.steps.seconds(b.ship),true,1,1,false,true,false,false);assertEquals(before,b.at.x,.001,"reset counter reanchors");
            c.compensate(b.ship,1150,0,false,1,1,false,true,false,false);assertEquals(before,b.at.x,.001);
            c.compensate(b.ship,1200,0,true,1,1,false,true,false,false);assertEquals(before,b.at.x,.001,"missing first step is not zero-time integration");
            c.compensate(b.ship,1250,.03,true,1,1,false,true,true,false);assertEquals(before,b.at.x,.001,"mode handoff reanchors");
            c.compensate(b.ship,20000,.06,true,1,1,false,true,true,false);assertEquals(before,b.at.x,.001,"long wall gap is not catchup debt");
            c.compensate(b.ship,20050,.09,true,1,1,true,true,true,false);assertEquals(before,b.at.x,.001,"paused presentation stays put");
        }
    }
    @Test void nativePhaseAndCurrentManualDirectionAreObservedWithoutExtraSimulationOrVelocityWrites(){
        try(var b=new Body()){
            b.scale(3);b.angular=20;b.steps.prepare(b.ship,1000);var c=new CoopCombatPresentationClock();
            c.compensate(b.ship,1000,0,true,.45,3,false,true,true,false);c.displayed(b.ship);
            for(int step=0;step<3;step++)b.integrate(1f/30);
            c.compensate(b.ship,1050,b.steps.seconds(b.ship),true,.45,3,false,true,true,false);
            assertEquals(13.5,b.at.x,.001);assertEquals(1.35,b.facing,.001,"actual substeps already include phase scale");c.displayed(b.ship);
            b.velocity.set(-100,40);b.angular=-30;var aim=new Vector2f(b.mouse);var pilot=new CoopCombatLocalMotion();
            var f=frame(1,0,0,0,200);var s=new CoopCombatSnapshotBuffer.MotionSample(f.entities().get(0),1,0,1000);pilot.resume(s,1050);
            b.integrate(.1f);float forward=c.compensate(b.ship,1100,b.steps.seconds(b.ship),true,.45,3,false,true,true,false);
            var fresh=frame(2,45,100,9,200);pilot.applyContinuous(b.ship,new CoopCombatSnapshotBuffer.MotionSample(fresh.entities().get(0),2,45,1100),new CoopCombatVisualMotion.Pose(9,0,0),1100,false,forward);
            assertEquals(new Vector2f(-100,40),b.velocity);assertEquals(-30,b.angular);assertEquals(aim,b.mouse);assertEquals(3,b.mutable.getTimeMult().getModifiedValue());assertEquals(0,b.advances);assertEquals(0,b.timeWrites);
        }
    }
    @Test void longExplicitAndObservedPausesRestoreSlowRateWithoutIncludingPausedWallGap(){
        for(boolean explicit:new boolean[]{false,true}){
            var b=new CoopCombatSnapshotBuffer();long tick=0;
            for(int n=0;n<=20;n++)b.offer(frame(++tick,n*45,n*100,n*9,200),1000+n*100);
            assertEquals(.45,b.rate(),.00001);
            if(explicit){assertTrue(b.sourcePauseChanged(true,3000));assertFalse(b.sourcePauseChanged(true,3001));}
            for(int n=1;n<=80;n++)b.offer(frame(++tick,900,2000+n*200,180,200),3000+n*200);
            assertEquals(0,b.rate());
            if(explicit){assertTrue(b.sourcePauseChanged(false,19000));assertFalse(b.sourcePauseChanged(false,19001));}
            b.offer(frame(++tick,945,18100,189,200),19100);assertEquals(.45,b.rate(),.00001,"first progress reuses last credible moving rate");
            b.offer(frame(++tick,990,18200,198,200),19200);assertEquals(.45,b.rate(),.00001);assertTrue(b.delay()<=120);
            b.recovery();b.offer(frame(++tick,1035,18300,207,200),19300);assertEquals(.45,b.rate(),.00001,"same battle recovery preserves source speed");
            b.clear();assertEquals(1,b.rate(),.00001,"new battle forgets prior speed");
        }
    }
    @Test void resumeWaitsForRealSourceProgressEvenAfterQueuedPauseHeartbeatsAndRecovery(){
        var b=new CoopCombatSnapshotBuffer();b.offer(frame(1,0,0,0,200),1000);b.offer(frame(2,45,100,9,200),1100);
        b.sourcePauseChanged(true,1100);b.offer(frame(3,45,15100,9,200),16100);
        assertTrue(b.sourcePauseChanged(false,16100));assertEquals(0,b.rate());
        b.offer(frame(4,45,15200,9,200),16200);assertEquals(0,b.rate(),"stale resume heartbeat cannot move the source clock");
        b.recovery();b.offer(frame(5,45,15300,9,200),16300);assertEquals(0,b.rate(),"recovery preserves the stopped simulation fence");
        assertFalse(b.sourcePauseChanged(false,16300));b.offer(frame(6,90,15400,18,200),16400);assertEquals(.45,b.rate(),.0001);
    }
    @Test void manualHandoffWithFreshAuthoritySampleRetainsCurrentPilotVectorsAndAim(){
        var previous=Global.getSector();Global.setSector(null);
        try(var b=new Body()){
            b.local=true;var replica=new CoopCombatEngineReplica(b.engine,"host",r->{});
            try{
                replica.localPilotReady(true,true);replica.offer(frame(1,0,0,0,200),1000);replica.advance(1000);
                b.at.x=20;b.velocity.set(-100,40);b.angular=-30;var aim=new Vector2f(b.mouse);
                replica.localPilotReady(true,false);replica.offer(frame(2,33,33,6.6f,200),1033);replica.advance(1033);
                assertEquals(new Vector2f(-100,40),b.velocity);assertEquals(-30,b.angular);assertEquals(aim,b.mouse);
            }finally{replica.cleanup();}
        }finally{Global.setSector(previous);}
    }
    @Test void slowSourceLongPacketGapIsNotEvidenceOfInstantaneousTeleport(){
        try(var b=new Body()){
            var d=new CoopCombatDiscontinuities();d.observe(b.ship,sample(1,0,0,200),null,null,1);
            var next=sample(2,900,1200,200);var delayed=new CoopCombatSnapshotBuffer.MotionSample(next.state(),next.tick(),next.simulationMillis(),3000);
            assertFalse(d.observe(b.ship,delayed,null,null,1),"900 simulation ms at .45 rate spans two seconds of absent source samples");
        }
    }
    @Test void independentPublicationsDoNotBecomeClockSamplesOrPauseSignals(){
        var b=new CoopCombatSnapshotBuffer();long tick=0;
        for(int n=0;n<12;n++){
            for(int page=0;page<8;page++)b.offer(frame(++tick,n*15,n*33,n*3,200),1000+n*33+page);
        }
        assertEquals(12,b.size());assertEquals(15.0/33,b.rate(),.00001);assertTrue(b.delay()<40);
    }
    static CoopCombatAuthorityFrame.ShipState detail(String id,String state){
        var d=CoopCombat279ReplicaLifecycleTest.frame(1,0,0,900,80,0).shipStates().get(0);
        var v=new CoopCombatAuthorityFrame.VisualState(id,state,state.equals("IDLE")?0:1,0,1,1,-1,-1,0,0,0,false);
        return new CoopCombatAuthorityFrame.ShipState(ID,d.variantId(),d.hitpoints(),d.currentFlux(),d.hardFlux(),d.combatReadiness(),d.armorWidth(),d.armorHeight(),d.armor(),d.vents(),d.capacitors(),d.hullMods(),d.wings(),false,1,v);
    }
    static CoopCombatSnapshotBuffer.MotionSample sample(long tick,long sim,float x,float vx){return new CoopCombatSnapshotBuffer.MotionSample(frame(tick,sim,sim,x,vx).entities().get(0),tick,sim,1000+sim);}
    static CoopCombatNativeRuntime.State runtime(int ammo,float cooldown){return new CoopCombatNativeRuntime.State(0,false,"displacer",cooldown,ammo,0,0,0,List.of(),List.of());}
    @Test void shortSourceTeleportsNeedNativeSystemEvidenceAndConsumeOnlyOneJump(){
        for(float range:new float[]{175,300,1500})try(var b=new Body()){
            var json=new JSONObject(Map.of("type",range==1500?"TELEPORTER":"DISPLACER"));
            var spec=api(ShipSystemSpecAPI.class,(m,a)->m.equals("getSpecJson")?json:m.equals("getRange")?range:null);
            b.system=api(ShipSystemAPI.class,(m,a)->m.equals("getId")?"displacer":m.equals("getSpecAPI")?spec:null);
            var d=new CoopCombatDiscontinuities();assertFalse(d.observe(b.ship,sample(1,0,0,200),detail("displacer","IDLE"),runtime(3,0),1));
            assertFalse(d.observe(b.ship,sample(2,33,6.6f,200),detail("displacer","IN"),runtime(2,1),1));
            assertTrue(d.observe(b.ship,sample(3,66,range+13.2f,200),detail("displacer","OUT"),runtime(2,.9f),1));
            assertEquals(range>600,d.observe(b.ship,sample(4,99,range*2+19.8f,200),detail("displacer","OUT"),runtime(2,.8f),1),"activation is consumed; generic very large source jump still remains a jump");
            d.clear();assertFalse(d.observe(b.ship,sample(5,100,4000,200),detail("displacer","IDLE"),runtime(2,0),1),"baseline distance is not a teleport witness");
            assertFalse(d.observe(b.ship,sample(6,2000,4300,200),detail("displacer","ACTIVE"),runtime(1,1),1),"long missing source interval is ambiguous");
        }
    }
    @Test void highAccelerationWithoutJumpAndNativeAlreadyCompletedBlinkDoNotSeizeControls(){
        try(var b=new Body()){
            var d=new CoopCombatDiscontinuities();assertFalse(d.observe(b.ship,sample(1,0,0,100),null,null,1));
            assertFalse(d.observe(b.ship,sample(2,500,150,500),null,null,1),"trapezoid velocity explains normal acceleration");
            var pilot=new CoopCombatLocalMotion();pilot.resume(sample(1,0,0,200),1000);b.at.x=305;b.velocity.set(50,-20);b.angular=17;
            pilot.applyContinuous(b.ship,sample(2,100,300,200),new CoopCombatVisualMotion.Pose(300,0,0),1100,true,Float.NaN);
            assertEquals(305,b.at.x,.001,"local native jump is not replayed");assertEquals(new Vector2f(50,-20),b.velocity);assertEquals(17,b.angular);assertEquals(new Vector2f(123,456),b.mouse);
        }
    }
    @Test void productionReplicaClockAndBaselinePreserveHealthAndIndependentFastPeer(){
        var previous=Global.getSector();Global.setSector(null);
        try(var a=new Body();var b=new Body()){
            var fast=new CoopCombatEngineReplica(a.engine,"guestA",r->{});var slow=new CoopCombatEngineReplica(b.engine,"guestB",r->{});
            try{
                fast.offer(frame(1,0,0,0,200),1000);slow.offer(frame(1,0,0,0,200),1000);fast.advance(1000);slow.advance(1000);
                for(int n=1;n<=40;n++){
                    a.integrate(.025f);b.integrate(1f/30);
                    var f=frame(n+1,n*50,n*50,n*10,200);fast.offer(f,1000+n*50);slow.offer(f,1000+n*50);
                    fast.advance(1000+n*50);slow.advance(1000+n*50);
                }
                assertEquals(a.at.x,b.at.x,.01);float unchanged=a.at.x;b.at.x+=800;float before=b.at.x;
                slow.baseline(3050,2050);slow.offer(frame(42,2050,2050,410,200),3050);slow.advance(3050);
                assertTrue(b.at.x>before-101,"recovery must smooth the pose, not call client drift a teleport");assertEquals(unchanged,a.at.x,.001);
                assertEquals(0,CoopCombat279PresentationTest.count(slow.statistics(),"remoteNativeHardResets"));assertTrue(CoopCombat279PresentationTest.count(slow.statistics(),"visualClockAdjustments")>0);
            }finally{fast.cleanup();slow.cleanup();}
        }finally{Global.setSector(previous);}
    }
    @Test void wreckRawSampleIsAppliedOnlyOnceAndNativeDriftSurvivesRepeatedRendering(){
        var previous=Global.getSector();Global.setSector(null);
        try(var b=new Body()){
            var replica=new CoopCombatEngineReplica(b.engine,"guest",r->{});
            try{
                var live=CoopCombat279ReplicaLifecycleTest.frame(1,0,0,900,80,0);replica.offer(live,1000);replica.advance(1000);
                var e=live.entities().get(0);var dead=new CoopCombatAuthorityFrame.EntityState(ID,"host",e.kind(),e.side(),e.specId(),e.displayName(),10,0,100,0,0,20,0,0,0,false);
                var f=new CoopCombatAuthorityFrame("s","b","host",2,100,List.of(dead),List.of(),List.of(),live.shipStates(),List.of());replica.offer(f,1100);replica.advance(1100);assertEquals(10,b.at.x);
                b.integrate(.05f);replica.advance(1150);assertEquals(15,b.at.x,.001);assertEquals(1,b.facing,.001);
                b.integrate(.05f);replica.advance(1200);assertEquals(20,b.at.x,.001);
            }finally{replica.cleanup();}
        }finally{Global.setSector(previous);}
    }
    @Test void reducedParticlesStillFinishEveryHitAndKeepFatalEmpAndOtherPeersIntact(){
        var slow=new CoopD11UNativePresentationTest.Fixture();var fast=new CoopD11UNativePresentationTest.Fixture();
        int[] damageText={0},emp={0},damage={0};var delegate=slow.engine;
        slow.engine=(CombatEngineAPI)java.lang.reflect.Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(self,method,args)->{
            if(method.getName().equals("addFloatingDamageText"))damageText[0]++;
            if(method.getName().equals("spawnEmpArcVisual"))emp[0]++;
            if(method.getName().equals("applyDamage"))damage[0]++;
            return method.invoke(delegate,args);
        });
        var a=slow.create();var b=fast.create();a.duplicateHitInterval(80);
        try{
            var events=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();
            for(int n=0;n<6;n++)events.add(new CoopCombatAuthorityFrame.HitEvent("hit-"+n,1,"",CoopD11UNativePresentationTest.SHIP,"shot",50,n==4?10:0,true,n==5));
            var f=CoopD11UNativePresentationTest.frame(1,List.of(CoopD11UNativePresentationTest.bullet()),List.of(),events,List.of());
            a.offer(f,1000);b.offer(f,1000);a.advance(1000);b.advance(1000);
            assertTrue(slow.particles<fast.particles);assertEquals(3,CoopCombat279PresentationTest.count(a.statistics(),"reducedHitParticles"));
            assertEquals(6,CoopCombat279PresentationTest.count(a.statistics(),"hitFeedback"));assertEquals(0,CoopCombat279PresentationTest.count(a.statistics(),"pendingHitFeedback"));
            assertEquals(6,damageText[0]);assertEquals(1,emp[0]);assertEquals(0,damage[0]);
            int shown=slow.particles;a.advance(1016);assertEquals(shown,slow.particles,"deduplicated reliable events stay completed");assertEquals(6,damageText[0]);
        }finally{a.cleanup();b.cleanup();}
    }
    @Test void cosmeticBudgetIsLocalHystereticAndRecoversAfterStableFrames(){
        var slow=new CoopCombatCosmeticBudget();var fast=new CoopCombatCosmeticBudget();
        for(int n=0;n<80;n++){slow.frame(1000+n*50,false);fast.frame(1000+n*16,false);}
        assertEquals(80,slow.duplicateHitIntervalMillis());assertEquals(0,fast.duplicateHitIntervalMillis());
        for(int n=1;n<240;n++)slow.frame(4950+n*16,false);
        assertEquals(0,slow.duplicateHitIntervalMillis());
    }
}
