package coop.combat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.DynamicTest;
import java.util.List;
import com.fs.starfarer.api.combat.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;

class CoopRayShieldFrameTest {
    @Test void sharesNativeShieldGeometryWithinOneObservationCallback() {
        try(var rig=new RayShieldFrameProbe.Rig(64,40)) {
            rig.nativeWeapons.observe(1000);
            assertEquals(40,rig.centers(),"native shield centers allocate and rotate; sample once per callback");
            assertEquals(40,rig.radii());
            assertTrue(rig.removed.isEmpty());
        }
    }
    @Test void noRaysDoNotBuildAShieldSnapshot() {
        try(var rig=new RayShieldFrameProbe.Rig(0,40)) {
            rig.nativeWeapons.observe(1000);
            assertEquals(0,rig.centers());
        }
    }
    @Test void nextCallbackUsesMovedShieldCenterAndChangedRadius() {
        try(var rig=new RayShieldFrameProbe.Rig(1,1)) {
            rig.nativeWeapons.observe(1000); assertTrue(rig.removed.isEmpty());
            rig.heads.get(0).x=2;rig.targets.get(0).center.x=1.5f;rig.targets.get(0).radius=.1f;
            rig.nativeWeapons.observe(1016);
            assertTrue(rig.removed.contains(rig.rays.get(0)),"fresh geometry must produce the swept contact");
            assertEquals(2,rig.centers());
        }
    }
    @Test void nativeShieldArcStillRejectsThenAcceptsTheContact() {
        try(var rig=new RayShieldFrameProbe.Rig(1,1)) {
            var target=rig.targets.get(0);target.center.x=.5f;target.radius=.1f;target.arc=false;
            rig.nativeWeapons.observe(1000); assertTrue(rig.removed.isEmpty());assertEquals(1,target.arcReads);
            rig.heads.get(0).x=2;target.center.x=1.5f;target.arc=true;
            rig.nativeWeapons.observe(1016);assertEquals(2,target.arcReads);
            assertEquals(1.4f,target.lastArcPoint.x,.00001f,"native arc receives the exact swept intersection");
            assertTrue(rig.removed.contains(rig.rays.get(0)));
        }
    }
    @Test void preservesTheOriginalFirst128HullBudget() {
        try(var rig=new RayShieldFrameProbe.Rig(1,129)) {
            rig.targets.get(128).center.x=.5f;rig.targets.get(128).radius=.1f;
            rig.nativeWeapons.observe(1000);
            assertTrue(rig.removed.isEmpty());assertEquals(0,rig.targets.get(128).centerReads);
        }
    }
    @Test void failedGeometrySampleDoesNotPoisonThisOrTheNextCallback() {
        try(var rig=new RayShieldFrameProbe.Rig(3,1)) {
            var target=rig.targets.get(0);target.failNextCenter=true;
            rig.nativeWeapons.observe(1000);
            assertEquals(2,target.centerReads,"failed computation retries rather than caching a failed result");
            for(var h:rig.heads)h.x=2;
            rig.nativeWeapons.observe(1016);
            assertEquals(3,target.centerReads,"the next callback reads fresh geometry");
        }
    }
    @Test void failedRadiusAfterSuccessfulCenterDoesNotPublishAPartialCircle() {
        try(var rig=new RayShieldFrameProbe.Rig(3,1)) {
            var target=rig.targets.get(0);target.failNextRadius=true;
            rig.nativeWeapons.observe(1000);
            assertEquals(2,target.centerReads,"a failed radius must invalidate the entire sample");
            assertEquals(2,target.radiusReads);
            for(var h:rig.heads)h.x=2;rig.nativeWeapons.observe(1016);
            assertEquals(3,target.centerReads);assertEquals(3,target.radiusReads);
        }
    }
    @TestFactory List<DynamicTest> effectsCanMoveResizeOrThrowBeforeTheNextRay() {
        return List.of("move","resize","move-and-throw").stream().map(mode->DynamicTest.dynamicTest(mode,()->{
            try(var rig=new RayShieldFrameProbe.Rig(2,1)) {
                var target=rig.targets.get(0);target.center.x=.5f;target.radius=.1f;
                rig.onEffect=()->{
                    if(mode.equals("resize"))target.radius=0;else target.center.x=1000;
                    if(mode.equals("move-and-throw"))throw new IllegalStateException("mod particle hook");
                };
                rig.nativeWeapons.observe(1000);
                assertEquals(1,rig.removed.size(),"effect-mutated geometry must be fresh for the next pulse");
            }
        })).toList();
    }
    @Test void shieldReplacementAndMovementAreObservedAfterAnImpact() {
        try(var rig=new RayShieldFrameProbe.Rig(2,1)) {
            var target=rig.targets.get(0);target.center.x=.5f;target.radius=.1f;
            rig.onEffect=()->target.shield=RayShieldFrameProbe.api(ShieldAPI.class,(m,a)->switch(m) {
                case "isOn","isWithinArc"->true;case "getRadius"->.1f;
                case "getLocation"->new Vector2f(1000,1000);default->null;
            });
            rig.nativeWeapons.observe(1000);
            assertEquals(1,rig.removed.size());
        }
    }
    @Test void sourceFriendlyAndNativeTargetFiltersRemainLive() {
        for(String filter:List.of("source","friendly","dead","hulk","phased","collision","shield-off")) {
            try(var rig=new RayShieldFrameProbe.Rig(1,1)) {
                var t=rig.targets.get(0);t.center.x=.5f;t.radius=.1f;
                var originalSource=rig.source;
                switch(filter) {
                    case "source"->rig.source=t.ship;case "friendly"->t.owner=0;case "dead"->t.alive=false;
                    case "hulk"->t.hulk=true;case "phased"->t.phased=true;
                    case "collision"->t.collision=CollisionClass.NONE;case "shield-off"->t.on=false;
                }
                rig.nativeWeapons.observe(1000);assertTrue(rig.removed.isEmpty(),filter);
                rig.source=originalSource;t.owner=1;t.alive=true;t.hulk=false;t.phased=false;t.collision=CollisionClass.SHIP;t.on=true;
                rig.heads.get(0).x=2;t.center.x=1.5f;
                rig.nativeWeapons.observe(1016);assertEquals(1,rig.removed.size(),filter+" must refresh next callback");
            }
        }
    }
}
