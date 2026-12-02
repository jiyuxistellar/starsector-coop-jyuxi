package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.awt.Color;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic continuity/work checks on actual production paths; no native FPS claims. */
class CoopCombat279PresentationTest {
    static long count(String statistics,String key){
        var matcher=java.util.regex.Pattern.compile("(?:^| )"+key+"=(\\d+)").matcher(statistics);
        assertTrue(matcher.find(),statistics);return Long.parseLong(matcher.group(1));
    }
    @Test void queuedMotionUsesItsOwnBoundedSampleAgeInsteadOfPullingNativeShipBackward(){
        var old=Global.getSector();Global.setSector(null);
        try(var scene=new CoopCombat279ReplicaLifecycleTest.Scene("guest")){
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(1,0,0,900,80,0),1000);scene.replica.advance(1000);
            scene.at.x=20;
            // This sample spent100ms in the local pump; it describes x10 at source time100ms.
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(2,100,10,890,79,1),1000);scene.replica.advance(1100);
            assertEquals(20,scene.at.x,.001,"projected fresh sample should agree with already integrated native pose");
            assertEquals(890,scene.hp);assertEquals(79,scene.ammo);
        }finally{Global.setSector(old);}
    }
    @Test void largeLocalDriftDoesNotMasqueradeAsAuthorityTeleportButRealDiscontinuityStillResets(){
        var old=Global.getSector();Global.setSector(null);
        try(var scene=new CoopCombat279ReplicaLifecycleTest.Scene("guest")){
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(1,0,0,900,80,0),1000);scene.replica.advance(1000);
            scene.at.x=800;
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(2,100,10,890,79,1),1100);scene.replica.advance(1100);
            assertTrue(scene.at.x>790,"ordinary source motion plus local drift must correct boundedly");
            assertEquals(0,count(scene.replica.statistics(),"remoteNativeHardResets"));
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(3,133,2500,880,78,1),1133);scene.replica.advance(1133);
            assertEquals(2500,scene.at.x,.001,"actual authority discontinuity remains immediate");
            assertEquals(1,count(scene.replica.statistics(),"remoteNativeHardResets"));
        }finally{Global.setSector(old);}
    }
    @Test void pausedProductionMotionDoesNotConsumeCorrectionDebtOrWallTimeProjection(){
        var old=Global.getSector();Global.setSector(null);
        try(var scene=new CoopCombat279ReplicaLifecycleTest.Scene("guest")){
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(1,0,0,900,80,0),1000);scene.replica.advance(1000);
            scene.at.x=5;scene.paused=true;
            scene.offer(CoopCombat279ReplicaLifecycleTest.frame(2,100,10,890,79,1),1100);
            for(int i=0;i<60;i++)scene.replica.advance(1100+i*16L);
            assertEquals(5,scene.at.x,.0001,"native pause holds ordinary correction without a rendered jump");
            assertEquals(890,scene.hp,"pause does not delay authoritative state application");
            scene.paused=false;scene.replica.advance(2060);
            assertTrue(scene.at.x>5&&scene.at.x<10,"resume consumes a bounded render step");
        }finally{Global.setSector(old);}
    }
    @Test void projectionIsFiniteBoundedAndDoesNotExtrapolatePausedSource(){
        var frame=CoopCombat279ReplicaLifecycleTest.frame(1,0,50,900,80,0);var state=frame.entities().get(0);
        var sample=new CoopCombatSnapshotBuffer.MotionSample(state,1,0,1000);
        assertEquals(62,CoopCombatNativeRemoteMotion.project(sample,state,999999,4,10).x(),.001);
        assertEquals(50,CoopCombatNativeRemoteMotion.project(sample,state,2000,0,1).x(),.001);
        assertEquals(50,CoopCombatNativeRemoteMotion.project(sample,state,900,1,1).x(),.001);
        assertEquals(50,CoopCombatNativeRemoteMotion.project(sample,state,2000,Double.NaN,1).x(),.001);
    }
    @Test void timedNativeFlameTargetsRampAtDifferentRenderRatesWithoutInventingPropulsion(){
        for(int fps:new int[]{30,60,144}){
            var f=new CoopD11EFlameContinuityTest.Fixture();long now=1000;
            f.visuals.apply(f.ship,CoopD11EFlameContinuityTest.state(0,0,0),true,now,false);f.advance(0);
            float previous=0;
            for(int n=1;n<=fps;n++){
                now=1000+Math.round(n*1000.0/fps);
                f.visuals.apply(f.ship,CoopD11EFlameContinuityTest.state(2,1,1.5f),n==1,now,false);f.advance(1f/fps);
                assertTrue(f.length.getCurr()>=previous&&f.length.getCurr()<=2);previous=f.length.getCurr();
                if(n==1)assertTrue(previous>0&&previous<1,"first changed value ramps instead of stepping");
            }
            assertEquals(2,f.length.getCurr(),.001);assertEquals(1,f.width.getCurr(),.001);assertEquals(1.5f,f.glow.getCurr(),.001);
            assertTrue(f.controls.isEmpty());assertEquals(0,f.nativePulseCalls);f.visuals.cleanup();
        }
    }
    @Test void flamePauseRewindAndRecoveryStayFiniteAndPreserveOtherNativeShifterKeys(){
        var f=new CoopD11EFlameContinuityTest.Fixture();var initial=CoopD11EFlameContinuityTest.state(1,.5f,.7f);
        f.visuals.apply(f.ship,initial,true,1000,false);f.advance(0);f.assertChannels(1,.5f,.7f);
        var target=CoopD11EFlameContinuityTest.state(2,1,1.5f);
        for(int n=0;n<60;n++){f.visuals.apply(f.ship,target,n==0,1000+n*16L,true);f.advance(0);f.assertChannels(1,.5f,.7f);}
        f.visuals.apply(f.ship,target,false,500,false);f.advance(0);f.assertChannels(1,.5f,.7f);
        f.visuals.apply(f.ship,target,false,100000,false);f.advance(.016f);
        assertTrue(f.length.getCurr()>1&&f.length.getCurr()<1.5f,"long wall gap is capped, not consumed in one jump");
        f.visuals.baseline();f.visuals.apply(f.ship,CoopD11EFlameContinuityTest.state(.2f,.1f,.3f),true,100016,false);f.advance(.016f);f.assertChannels(.2f,.1f,.3f);
        Object other=new Object();for(var c:f.channels)c.shift(other,.4f,0,Float.MAX_VALUE,1);
        f.visuals.cleanup();f.advance(0);for(var c:f.channels)assertTrue(Float.isFinite(c.getCurr()));f.advance(.016f);f.assertChannels(.4f,.4f,.4f);
    }
    @Test void productionIdentityCacheReusesValidatedKeysAndRechecksChangedOwnerReporterAndSide(){
        var group=new CoopReplicaWeaponAiTest.Group(true);var hull=new CoopReplicaWeaponAiTest.Hull("host","host","cache",group);
        var scene=new CoopReplicaWeaponAiTest.Scene();var replica=scene.replica(hull);
        try{
            CoopReplicaWeaponAiTest.advance(replica,hull,1);assertFalse(group.automatic);
            for(int n=1;n<=60;n++)replica.advance(1016+n*16L);
            assertEquals(1,count(replica.statistics(),"identityClassifications"));assertEquals(60,count(replica.statistics(),"identityCacheHits"));
            hull.owner="other";CoopReplicaWeaponAiTest.advance(replica,hull,2);assertTrue(group.automatic,"changed/invalid owner cannot reuse a positive validation");
            hull.owner="";replica.offer(CoopReplicaWeaponAiTest.frame(3,hull,CoopSharedCombatFrame.Side.HOSTILE),2100);replica.advance(2100);assertFalse(group.automatic);
            var frame=CoopReplicaWeaponAiTest.frame(4,hull,CoopSharedCombatFrame.Side.HOSTILE);
            var foreign=new CoopCombatAuthorityFrame("s","b","other",4,64,frame.entities(),List.of(),List.of());
            replica.offer(foreign,2116);replica.advance(2116);assertFalse(group.automatic,"outer reconciliation rejects an authority switch");
            // Port.apply is also a public compatibility entry; its cache independently revalidates.
            replica.apply(hull.ship,foreign.entities().get(0),foreign);assertTrue(group.automatic,"new reporter cannot reuse a positive NPC namespace validation");
            replica.offer(CoopReplicaWeaponAiTest.frame(5,hull,CoopSharedCombatFrame.Side.FRIENDLY),2132);replica.advance(2132);assertTrue(group.automatic);
            assertEquals(5,count(replica.statistics(),"identityClassifications"));
            replica.baseline(2200,100);replica.offer(CoopReplicaWeaponAiTest.frame(6,hull,CoopSharedCombatFrame.Side.HOSTILE),2200);replica.advance(2200);assertFalse(group.automatic);assertEquals(6,count(replica.statistics(),"identityClassifications"));
            System.out.println("COMBAT279_CACHE validatedIdentityBuilds=1 repeatedRenderHits=60 owner/reporter/side/baselineRechecks=passed");
        }finally{replica.cleanup();}
    }
    @Test void productionGlowCacheKeepsEveryFrameWritesAndRefreshesActualReplacementWeapon(){
        var hull=new ReplicaWeaponRosterProbe.Hull(0,1);var writes=new AtomicInteger();var observed=new ArrayList<Color>();
        var slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"slot0":null);
        java.util.function.Supplier<WeaponAPI> gun=()->api(WeaponAPI.class,(m,a)->switch(m){
            case "getSlot"->slot;case "getId"->"laser";case "getBeams"->List.of();
            case "setGlowAmount"->{writes.incrementAndGet();observed.add((Color)a[1]);yield null;}default->null;
        });
        hull.guns.set(0,gun.get());var replica=new CoopCombatEngineReplica(ReplicaWeaponRosterProbe.engine(List.of(hull.ship)),"guest",r->{});
        var runtime=new CoopCombatNativeRuntime.State(0,false,"",0,0,0,0,0,List.of(),List.of(new CoopCombatNativeRuntime.Weapon("slot0",.5f,0xffaabbcc)));
        try{
            replica.nativeStates(Map.of(hull.id,runtime));replica.offer(ReplicaWeaponRosterProbe.frame(List.of(hull),1),1000);
            for(int i=0;i<60;i++)replica.advance(1000+i*16L);
            assertEquals(60,writes.get());assertEquals(new Color(0xffaabbcc,true),observed.get(0));for(var color:observed)assertSame(observed.get(0),color);
            assertEquals(1,count(replica.statistics(),"glowColorCreations"));assertEquals(59,count(replica.statistics(),"glowColorReuses"));
            hull.guns.set(0,gun.get());replica.advance(1960);assertEquals(61,writes.get());
            assertSame(observed.get(0),observed.get(60),"replacement native weapon receives current color immediately");
            replica.baseline(2000,100);replica.offer(ReplicaWeaponRosterProbe.frame(List.of(hull),2),2000);replica.advance(2000);
            assertEquals(62,writes.get());assertEquals(2,count(replica.statistics(),"glowColorCreations"));
            System.out.println("COMBAT279_CACHE nativeGlowWrites=60 immutableColorCreations=1 nextFrameTopologyRefresh=passed");
        }finally{replica.cleanup();}
        var colors=new CoopCombatGlowColors();for(int i=0;i<1000;i++)assertEquals(i,colors.color(i).getRGB());
        assertEquals(256,count(colors.statistics(),"glowColorCache"));
    }
    @Test void dependencyCacheRetainsLiveParentsCyclesAndRemovalInvalidation(){
        var parents=new HashMap<String,String>();parents.put("child","parent");
        var port=new CoopCombatEntityReconcilerTest.Port(){@Override public String parentId(CoopCombatAuthorityFrame.EntityState state){return parents.getOrDefault(state.entityId(),"");}};
        var reconciler=new CoopCombatEntityReconciler<>(port,r->{});
        reconciler.offer(CoopCombatEntityReconcilerTest.frame(1,List.of(CoopCombatEntityReconcilerTest.ship("child"),CoopCombatEntityReconcilerTest.ship("parent")),List.of()));
        reconciler.advance(0);for(int i=1;i<=60;i++)reconciler.advance(i*16L);
        assertEquals(2,reconciler.mappedCount());assertEquals(1,count(reconciler.statistics(),"dependencyBuilds"));assertEquals(60,count(reconciler.statistics(),"dependencyReuses"));
        parents.put("child","missing");int before=port.applied;reconciler.advance(1000);assertEquals(before+1,port.applied,"changed live parent blocks child even without a new frame");
        parents.put("child","parent");reconciler.advance(1016);assertEquals(before+3,port.applied);
        reconciler.reliableRemovals(List.of(new CoopCombatAuthorityFrame.Removal("parent",2,false)));reconciler.advance(1032);assertFalse(port.present.contains("parent"));
        int held=port.applied;reconciler.advance(1048);assertEquals(held,port.applied,"tombstoned parent prevents child resurrection");
        System.out.println("COMBAT279_CACHE dependencyBuilds=1 repeatedRenderReuses=60 liveParentAndRemovalInvalidation=passed");
    }
    @Test void cachedChildCanUnblockWhenAnExternalNativeParentReturnsWithoutAnotherPacket(){
        var port=new CoopCombatEntityReconcilerTest.Port(){@Override public String parentId(CoopCombatAuthorityFrame.EntityState state){return state.entityId().equals("child")?"parent":"";}};
        var reconciler=new CoopCombatEntityReconciler<>(port,r->{});
        reconciler.offer(CoopCombatEntityReconcilerTest.frame(1,List.of(CoopCombatEntityReconcilerTest.ship("parent")),List.of()));reconciler.advance(0);
        port.present.remove("parent");
        reconciler.offer(CoopCombatEntityReconcilerTest.frame(2,List.of(CoopCombatEntityReconcilerTest.ship("child")),List.of()));reconciler.advance(16);
        assertFalse(port.present.contains("child"));
        port.present.add("parent");reconciler.advance(32);
        assertTrue(port.present.contains("child"),"cached dependency graph must retain a child waiting for an external native parent");
        assertEquals(1,count(reconciler.statistics(),"dependencyReuses"));
    }
}
