package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Headless API/renderer-type simulations; no Windows/OpenGL gameplay acceptance. */
class CoopD11BLNativeGeometryTest {
    static DamagingProjectileAPI ray(CoopD11AWWeaponsTest.Rig r){
        var original=r.nativeShot();r.present.remove(original);
        var ray=CoopCombatEngineReplicaTest.api(DamagingProjectileAPI.class,(m,a)->{
            if(m.equals("getSpawnType"))return ProjectileSpawnType.BALLISTIC_AS_BEAM;
            if(m.equals("setFacing"))throw new AssertionError("native ray endpoint rotation");
            return CoopD11BJWorldFireTest.invoke(original,m,a);
        });
        original.getVelocity().set(0,0);r.present.add(ray);return ray;
    }
    @Test void adoptedNativeRayKeepsGeometryAcrossCatastrophicSampleError()throws Exception{
        var r=new CoopD11AWWeaponsTest.Rig();var ray=ray(r);var n=r.registry();n.observe(1000);
        var b=CoopD11BHShotDirectionTest.bullet(2000,3000,0,400,90);
        assertSame(ray,n.claim(b,r.ship,1000).object());
        n.alignBallistic("shot",b,new CoopCombatVisualMotion.Pose(2000,3000,90));
        n.correct("shot",b,new CoopCombatVisualMotion.Pose(2000,3000,90),2);
        assertEquals(new Vector2f(20,30),ray.getLocation(),"ray endpoints cannot be teleported like a point projectile");
        assertEquals(new Vector2f(),ray.getVelocity());n.cleanup();
    }
    @Test void nativeRayFallbackAvoidsGenericPostSpawnWritesInEveryMode()throws Exception{
        for(var detail:java.util.List.of(CoopCombatSyncDetail.LIGHT,CoopCombatSyncDetail.PRECISE)){
            var r=new CoopD11AWWeaponsTest.Rig();var ray=ray(r);r.present.clear();
            var engine=CoopCombatEngineReplicaTest.api(CombatEngineAPI.class,(m,a)->{
                if(m.equals("spawnProjectile")){r.present.add(ray);return ray;}
                return CoopD11BJWorldFireTest.invoke(r.engine,m,a);
            });
            var p=new CoopCombatNativePresentation(engine,id->r.ship,detail);
            p.offer(CoopD11UNativePresentationTest.frame(1,java.util.List.of(CoopD11BHShotDirectionTest.hull(90),CoopD11BHShotDirectionTest.bullet(2000,3000,0,400,90)),java.util.List.of(),java.util.List.of(),java.util.List.of()),1000);
            p.advance(1000);p.advance(1016);
            assertEquals(new Vector2f(20,30),ray.getLocation());assertEquals(new Vector2f(),ray.getVelocity());p.cleanup();
        }
    }
    @Test void stationaryOrdinaryPredictionIsInitializedOnceFromRealFlight(){
        var r=new CoopD11AWWeaponsTest.Rig();var shot=r.nativeShot();shot.getVelocity().set(0,0);
        var n=r.registry();n.observe(1000);var b=CoopD11BHShotDirectionTest.bullet(40,50,0,400,0);
        n.claim(b,r.ship,1000);n.alignBallistic("shot",b,new CoopCombatVisualMotion.Pose(40,50,0));
        assertEquals(new Vector2f(0,400),shot.getVelocity());assertEquals(new Vector2f(40,50),shot.getLocation());
        n.alignBallistic("shot",CoopD11BHShotDirectionTest.bullet(200,200,400,0,90),new CoopCombatVisualMotion.Pose(200,200,90));
        assertEquals(new Vector2f(0,400),shot.getVelocity());n.cleanup();
    }
}
