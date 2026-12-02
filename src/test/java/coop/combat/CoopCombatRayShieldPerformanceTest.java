package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;

/** Same contacts and particles, fewer repeated engine getters. This is not an FPS measurement. */
class CoopCombatRayShieldPerformanceTest {
    private static final class Target {
        final Vector2f center;
        final float radius;
        int owners,alive,hulks,phases,collisions,shields,on;
        boolean failAlive;
        final ShieldAPI shield;
        final ShipAPI ship;
        Target(float x,float y,float radius) {
            center=new Vector2f(x,y);this.radius=radius;
            shield=RayShieldFrameProbe.api(ShieldAPI.class,(m,a)->switch(m){
                case "isOn"->{on++;yield true;}
                case "getLocation"->new Vector2f(center);case "getRadius"->radius;
                case "isWithinArc"->true;default->null;
            });
            ship=RayShieldFrameProbe.api(ShipAPI.class,(m,a)->switch(m){
                case "getOwner"->{owners++;yield 1;}
                case "isAlive"->{alive++;if(failAlive){failAlive=false;throw new IllegalStateException("transient target getter");}yield true;}
                case "isHulk"->{hulks++;yield false;}case "isPhased"->{phases++;yield false;}
                case "getCollisionClass"->{collisions++;yield CollisionClass.SHIP;}
                case "getShield"->{shields++;yield shield;}default->null;
            });
        }
    }
    private static DamagingProjectileAPI shot(Vector2f from,Vector2f to,ShipAPI source,int[] reads) {
        return RayShieldFrameProbe.api(DamagingProjectileAPI.class,(m,a)->switch(m){
            case "getTailEnd"->from;case "getLocation"->to;
            case "getSpawnType"->com.fs.starfarer.api.loading.ProjectileSpawnType.BEAM;
            case "getProjectileSpecId"->"test-ray";
            case "getSource"->{reads[0]++;yield source;}
            case "getOwner"->{reads[1]++;yield 0;}
            default->null;
        });
    }
    @Test void sixtyFourRaysAgainstSeventyNineHullsShareEligibilityOnlyForThisCallback() {
        var targets=new ArrayList<Target>();for(int i=0;i<79;i++)targets.add(new Target(1000+i,100,20));
        var ships=targets.stream().map(t->t.ship).toList();
        var source=RayShieldFrameProbe.api(ShipAPI.class,(m,a)->null);
        var trace=new CoopCombatRayShieldVisuals();var frame=new CoopCombatRayShieldVisuals.Frame();
        int[] shotReads={0,0};
        for(int i=0;i<64;i++)assertNull(trace.contact(shot(new Vector2f(0,0),new Vector2f(1,0),source,shotReads),ships,frame));
        assertArrayEquals(new int[]{64,64},shotReads,"source and owner are properties of one ray, not of every candidate");
        for(var t:targets)assertArrayEquals(new int[]{1,1,1,1,1,1,1},new int[]{t.owners,t.alive,t.hulks,t.phases,t.collisions,t.shields,t.on});
        // A real engine callback owns a new Frame. Native state is sampled again on its first ray.
        assertNull(trace.contact(shot(new Vector2f(0,0),new Vector2f(1,0),source,shotReads),ships,new CoopCombatRayShieldVisuals.Frame()));
        for(var t:targets)assertEquals(2,t.alive);
    }
    @Test void nativeObservationUsesTheSameCachedQualificationWithoutSuppressingEffects() {
        var targets=new ArrayList<Target>();for(int i=0;i<79;i++)targets.add(new Target(1000+i,100,20));
        var ships=targets.stream().map(t->t.ship).toList();
        var source=RayShieldFrameProbe.api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:null);
        var rays=new ArrayList<DamagingProjectileAPI>();
        for(int i=0;i<64;i++)rays.add(shot(new Vector2f(),new Vector2f(1,0),source,new int[2]));
        int[] effects={0},removed={0};
        var engine=RayShieldFrameProbe.api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips"->ships;case "getProjectiles"->rays;case "getMissiles"->List.of();
            case "isEntityInPlay"->true;case "removeEntity"->{removed[0]++;yield null;}
            case "addHitParticle","addSmoothParticle"->{effects[0]++;yield null;}
            default->null;
        });
        var nativeWeapons=new CoopCombatNativeWeapons(engine,s->true,s->false,()->0);
        try {
            nativeWeapons.observe(1000);
            assertEquals(79,targets.stream().mapToInt(t->t.alive).sum(),"64 rays must share the same callback-local target sample");
            assertEquals(79,targets.stream().mapToInt(t->t.owners).sum());
            assertEquals(0,effects[0]);assertEquals(0,removed[0]);
        } finally {nativeWeapons.cleanup();}
        try(var rig=new RayShieldFrameProbe.Rig(64,79)) {
            for(var target:rig.targets){target.center.x=.5f;target.radius=.1f;}
            rig.nativeWeapons.observe(1000);
            assertEquals(64,rig.removed.size(),"all real contacts remain visible and stop their native rays");
            assertEquals(128,rig.effects.size(),"each original contact keeps both native particle calls");
        }
    }
    @Test void allTwoHundredSevenHullsStillRespectTheUnchangedFirst128Candidates() {
        var targets=new ArrayList<Target>();for(int i=0;i<207;i++)targets.add(new Target(i==128?.5f:1000,0,.1f));
        var trace=new CoopCombatRayShieldVisuals();
        assertNull(trace.contact(shot(new Vector2f(0,0),new Vector2f(1,0),null,new int[2]),targets.stream().map(t->t.ship).toList()));
        for(int i=0;i<targets.size();i++)assertEquals(i<128?1:0,targets.get(i).owners,"the optimization must not expand hull budget");
    }
    @Test void failedEligibilityReadIsRetriedWithinTheSameObservation() {
        var target=new Target(.5f,0,.1f);target.failAlive=true;
        var frame=new CoopCombatRayShieldVisuals.Frame();var trace=new CoopCombatRayShieldVisuals();
        assertThrows(IllegalStateException.class,()->trace.contact(shot(new Vector2f(),new Vector2f(1,0),null,new int[2]),List.of(target.ship),frame));
        var hit=trace.contact(shot(new Vector2f(),new Vector2f(1,0),null,new int[2]),List.of(target.ship),frame);
        assertNotNull(hit);assertSame(target.ship,hit.target());assertEquals(2,target.alive);
    }
    @TestFactory List<DynamicTest> nativeImpactCallbacksCanChangeEveryEligibilityFilterBeforeTheNextRay() {
        var tests=new ArrayList<DynamicTest>();
        for(String filter:List.of("source","friendly","dead","hulk","phased","collision","shield-off","friendly-and-throw")) {
            tests.add(DynamicTest.dynamicTest(filter,()->{
                try(var rig=new RayShieldFrameProbe.Rig(3,1)) {
                    var t=rig.targets.get(0);t.center.x=.5f;t.radius=.1f;
                    rig.onEffect=()->{
                        switch(filter){
                            case "source"->rig.source=t.ship;case "friendly","friendly-and-throw"->t.owner=0;
                            case "dead"->t.alive=false;case "hulk"->t.hulk=true;case "phased"->t.phased=true;
                            case "collision"->t.collision=CollisionClass.NONE;case "shield-off"->t.on=false;
                        }
                        if(filter.endsWith("throw"))throw new IllegalStateException("custom impact listener");
                    };
                    rig.nativeWeapons.observe(1000);
                    assertEquals(1,rig.removed.size(),"an impact invalidates qualification as well as geometry");
                }
            }));
        }
        return tests;
    }
    @Test void precomputedSegmentMatchesTheOriginalQuadraticForRandomAndBoundaryGeometry() {
        var random=new Random(7712384);
        for(int n=0;n<50000;n++) {
            float scale=n%4==0?.001f:n%4==1?1:n%4==2?1000:100000;
            var from=new Vector2f((random.nextFloat()-.5f)*scale,(random.nextFloat()-.5f)*scale);
            var to=new Vector2f((random.nextFloat()-.5f)*scale,(random.nextFloat()-.5f)*scale);
            var center=new Vector2f((random.nextFloat()-.5f)*scale,(random.nextFloat()-.5f)*scale);
            float radius=random.nextFloat()*scale*.4f;
            assertSameEntry(from,to,center,radius);
        }
        for(float radius:new float[]{0,-1,Float.NaN,Float.POSITIVE_INFINITY,1,20})
            for(var endpoints:List.of(new Vector2f[]{new Vector2f(),new Vector2f()},new Vector2f[]{new Vector2f(0,20),new Vector2f(200,20)},new Vector2f[]{new Vector2f(100,0),new Vector2f(150,0)},new Vector2f[]{new Vector2f(Float.NaN,0),new Vector2f(150,0)},new Vector2f[]{new Vector2f(Float.MAX_VALUE,0),new Vector2f(-Float.MAX_VALUE,0)}))
                assertSameEntry(endpoints[0],endpoints[1],new Vector2f(100,0),radius);
        assertTrue(Double.isNaN(CoopCombatRayShieldVisuals.entry(null,new Vector2f(),new Vector2f(),1)));
    }
    private static void assertSameEntry(Vector2f from,Vector2f to,Vector2f center,float radius) {
        double expected=referenceEntry(from,to,center,radius),actual=CoopCombatRayShieldVisuals.entry(from,to,center,radius);
        if(Double.isNaN(expected))assertTrue(Double.isNaN(actual));else assertEquals(expected,actual,0,"independent original quadratic oracle");
    }
    // Original implementation kept as an independent numerical oracle; no production helper calls.
    private static double referenceEntry(Vector2f from,Vector2f to,Vector2f center,float radius) {
        if(from==null||to==null||center==null||!Float.isFinite(radius)||radius<=0)return Double.NaN;
        double dx=to.x-from.x,dy=to.y-from.y,fx=from.x-center.x,fy=from.y-center.y;
        double a=dx*dx+dy*dy,b=2*(fx*dx+fy*dy),c=fx*fx+fy*fy-radius*radius;
        if(!Double.isFinite(a+b+c)||a<.000001)return Double.NaN;
        if(c<0)return Double.NaN;
        double disc=b*b-4*a*c;if(disc<0)return Double.NaN;
        double t=(-b-Math.sqrt(disc))/(2*a);return t>=0&&t<=1?t:Double.NaN;
    }
    @Test void cachedCandidateLoopStillSelectsTheNearestExactIntersection() {
        var random=new Random(19444);
        for(int trial=0;trial<200;trial++) {
            var targets=new ArrayList<Target>();
            for(int i=0;i<79;i++)targets.add(new Target(random.nextFloat()*200,random.nextFloat()*80-40,1+random.nextFloat()*20));
            var from=new Vector2f(-100,random.nextFloat()*20-10);var to=new Vector2f(300,random.nextFloat()*20-10);
            Target expected=null;double best=Double.POSITIVE_INFINITY;
            for(var t:targets){double entry=referenceEntry(from,to,t.center,t.radius);if(Double.isFinite(entry)&&entry<best){expected=t;best=entry;}}
            var actual=new CoopCombatRayShieldVisuals().contact(shot(from,to,null,new int[2]),targets.stream().map(t->t.ship).toList());
            if(expected==null)assertNull(actual);else {assertNotNull(actual);assertSame(expected.ship,actual.target());assertEquals(best,actual.fraction(),0);assertEquals((float)(from.x+(to.x-from.x)*best),actual.point().x,0);}
        }
    }
}
