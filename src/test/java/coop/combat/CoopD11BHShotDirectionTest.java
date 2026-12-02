package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic API/state-stream simulations, not Windows gameplay acceptance. */
class CoopD11BHShotDirectionTest {
    static final String ID=CoopD11UNativePresentationTest.SHIP;
    static CoopCombatAuthorityFrame.EntityState hull(float facing){
        return new CoopCombatAuthorityFrame.EntityState(ID,"host",CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY,"apogee","",100,200,0,0,facing,0,1,0,0,true);
    }
    static CoopCombatAuthorityFrame.EntityState bullet(float x,float y,float vx,float vy,float angle){
        return new CoopCombatAuthorityFrame.EntityState("shot","",CoopSharedCombatFrame.EntityKind.PROJECTILE,
                CoopSharedCombatFrame.Side.FRIENDLY,"different-projectile-spec","",x,y,vx,vy,angle,0,0,0,0,true)
                .withOrigin(ID,"WS0001","lightautocannon");
    }
    @Test void upwardWorldBulletIsNotTurnedRightByPresentationHullRotation(){
        var r=new CoopD11UNativePresentationTest.Fixture();
        var p=new CoopCombatNativePresentation(r.engine,id->r.ship,CoopCombatSyncDetail.LIGHT);
        p.offer(CoopD11UNativePresentationTest.frame(1,List.of(hull(90),bullet(100,250,0,400,90)),List.of(),List.of(),List.of()),1000);
        p.advance(1000);
        assertEquals(new Vector2f(0,400),r.velocity,"world flight must not follow a different presentation hull angle");
        assertEquals(new Vector2f(100,250),r.position);p.cleanup();
    }
    @Test void successiveParallelRoundsCannotFanIntoATrapezoidWhenHullDisplayLags(){
        for(float sampledFacing:new float[]{90,70,40,0}){
            var r=new CoopD11UNativePresentationTest.Fixture();
            var p=new CoopCombatNativePresentation(r.engine,id->r.ship,CoopCombatSyncDetail.LIGHT);
            p.offer(CoopD11UNativePresentationTest.frame(1,List.of(hull(sampledFacing),bullet(100,250,0,400,90)),List.of(),List.of(),List.of()),1000);
            p.advance(1000);assertEquals(0,r.velocity.x,.001);assertEquals(400,r.velocity.y,.001);p.cleanup();
        }
    }
    @Test void adoptedRightwardPredictionIsAlignedOnceToUpwardAuthorityFlight(){
        for(boolean local:List.of(true,false)){
        var r=new CoopD11AWWeaponsTest.Rig();r.local=local;var shot=r.nativeShot();var p=r.presentation();
        var b=bullet(20,30,0,100,90);
        p.offer(CoopD11UNativePresentationTest.frame(1,List.of(hull(90),b),List.of(),List.of(),List.of()),1000);
        p.advance(1000);assertEquals(new Vector2f(0,100),shot.getVelocity());
        assertEquals(0,r.manualSpawns,"correct the adopted shot, do not duplicate it");
        // Ordinary presentation error must not bend a flying bullet; catastrophic reset stays.
        shot.getLocation().set(20,40);
        p.offer(CoopD11UNativePresentationTest.frame(2,List.of(hull(90),bullet(200,300,100,0,0)),List.of(),List.of(),List.of()),1016);
        p.advance(1016);assertEquals(new Vector2f(20,40),shot.getLocation());
        assertEquals(new Vector2f(0,100),shot.getVelocity());p.cleanup();
        }
    }
    @Test void sidewaysTracerFacingIsFixedWithoutRewindingAnUpwardMovingShot(){
        var r=new CoopD11AWWeaponsTest.Rig();var original=r.nativeShot();original.getVelocity().set(0,100);
        original.getLocation().set(20,35);float[] facing={0};
        var visual=(DamagingProjectileAPI)java.lang.reflect.Proxy.newProxyInstance(DamagingProjectileAPI.class.getClassLoader(),
                new Class[]{DamagingProjectileAPI.class},(p,m,a)->switch(m.getName()){
                    case "getFacing"->facing[0];case "setFacing"->{facing[0]=(float)a[0];yield null;}
                    default->m.invoke(original,a);
                });
        r.present.remove(original);r.present.add(visual);var p=r.presentation();
        p.offer(CoopD11UNativePresentationTest.frame(1,List.of(hull(90),bullet(20,30,0,100,90)),List.of(),List.of(),List.of()),1000);
        p.advance(1000);assertEquals(90,facing[0]);assertEquals(new Vector2f(20,35),visual.getLocation());
        assertEquals(new Vector2f(0,100),visual.getVelocity());p.cleanup();
    }
    @Test void sourceDriftIsNotRotatedWithTheDisplayedHull(){
        var r=new CoopD11UNativePresentationTest.Fixture();
        var p=new CoopCombatNativePresentation(r.engine,id->r.ship,CoopCombatSyncDetail.LIGHT);
        p.offer(CoopD11UNativePresentationTest.frame(1,List.of(hull(90),bullet(100,250,75,400,90)),List.of(),List.of(),List.of()),1000);
        p.advance(1000);assertEquals(new Vector2f(75,400),r.velocity);p.cleanup();
    }
    @Test void correctHeadingCandidateWinsOverCloserOrthogonalRound(){
        var r=new CoopD11AWWeaponsTest.Rig();var wrong=r.nativeShot();var correct=r.nativeShot();
        correct.getLocation().set(21,30);correct.getVelocity().set(0,100);
        var registry=r.registry();registry.observe(1000);
        assertSame(correct,registry.claim(bullet(20,30,0,100,90),r.ship,1000).object());
        assertTrue(r.present.contains(wrong));registry.cleanup();
    }
    @Test void allFourWorldHeadingsSurviveCompressedStreamAndNativeFallback(){
        for(int angle:new int[]{0,90,180,270}){
            float vx=(float)(400*Math.cos(Math.toRadians(angle))),vy=(float)(400*Math.sin(Math.toRadians(angle)));
            var sender=new CoopCombatEntityStream.Sender("session","battle","host");
            var receiver=new CoopCombatEntityStream.Receiver("session","battle","host");
            var w=new CoopCombatAuthorityFrame.WeaponState(ID,"WS0001","lightautocannon",0,-1,true,false,angle);
            var f=CoopD11UNativePresentationTest.frame(1,List.of(hull(angle),bullet(100,250,vx,vy,angle)),List.of(w),List.of(),List.of());
            CoopD11APRegressionTest.deliver(receiver,sender.encode(f,Map.of(),1000),1000);
            var received=receiver.flush(1000);assertNotNull(received);
            assertEquals(angle,received.weapons().get(0).angle(),.025);
            var r=new CoopD11UNativePresentationTest.Fixture();
            var p=new CoopCombatNativePresentation(r.engine,id->r.ship,CoopCombatSyncDetail.LIGHT);
            p.offer(received,1000);p.advance(1000);
            assertEquals(vx,r.velocity.x,.001);assertEquals(vy,r.velocity.y,.001);p.cleanup();
        }
    }
}
