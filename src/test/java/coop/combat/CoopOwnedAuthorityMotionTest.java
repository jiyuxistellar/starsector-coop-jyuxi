package coop.combat;

import java.util.*;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Production EngineReplica routing with explicitly simulated native vector integration. */
class CoopOwnedAuthorityMotionTest {
    static CoopCombatAuthorityFrame frame(long tick, long sim, float x, float velocity) {
        var base = CoopD11AERuntimeTest.frame(tick, x);
        var e = base.entities().get(0);
        var state = new CoopCombatAuthorityFrame.EntityState(e.entityId(), e.ownerPlayerId(), e.kind(), e.side(),
                e.specId(), e.displayName(), x, 2, velocity, 0, 0, 0, 1, 0, 0, true);
        return new CoopCombatAuthorityFrame(base.sessionId(), base.battleId(), base.authorityPlayerId(), tick, sim,
                List.of(state), base.weapons(), List.of(), base.shipStates(), List.of());
    }
    static final class Rig implements AutoCloseable {
        final CoopD11AVRuntimeTest.Rig r = new CoopD11AVRuntimeTest.Rig();
        final CoopCombatEngineReplica replica = r.replica("host");
        Rig() {
            var original=r.f.weapon;
            r.f.weapon=(WeaponAPI)java.lang.reflect.Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),new Class[]{WeaponAPI.class},(self,method,args)->switch(method.getName()){
                case "getMaxAmmo" -> 100;
                case "getAmmo" -> (Integer)r.f.writes.getOrDefault("setAmmo",17);
                case "getCooldown" -> 1f;
                default -> method.invoke(original,args);
            });
        }
        void offer(long tick, long sim, float x, float velocity, long now) {
            replica.offer(frame(tick, sim, x, velocity), now); replica.advance(now);
        }
        public void close() { replica.cleanup(); }
    }
    @Test void ownAutopilotKeepsNativeVectorsBetweenAuthoritySamples() {
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true); f.offer(7, 0, 0, 100, 1000);
            f.r.f.location.x = 5; f.r.f.velocity.x = 123;
            f.replica.advance(1016);
            assertEquals(5, f.r.f.location.x, .001, "own autopilot must not rewrite a native render frame to an old predicted pose");
            assertEquals(123, f.r.f.velocity.x, .001, "a repeated packet must not rewrite native velocity");
            assertTrue(f.r.blocked.contains(ShipCommand.ACCELERATE), "authority still owns autopilot commands");
            assertEquals(123f, f.r.f.writes.get("setHitpoints"));
            assertEquals(0, f.r.f.stats.get("getHullDamageTakenMult").getModifiedValue());
        }
    }
    @Test void unrelatedNewGlobalBatchCannotReapplyOldOwnedAutopilotPose() {
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true);
            var first = frame(7, 0, 0, 100); var e = first.entities().get(0);
            var sample = new CoopCombatSnapshotBuffer.MotionSample(e, 7, 0, 1000);
            f.replica.offer(first, 1000, Map.of(e.entityId(), sample)); f.replica.advance(1000);
            f.r.f.location.x = 17;
            f.replica.offer(frame(8, 33, 3.3f, 100), 1016, Map.of(e.entityId(), sample)); f.replica.advance(1016);
            assertEquals(17, f.r.f.location.x, .001);
        }
    }
    @Test void authorityUiGatePreservesExistingManualPoseAndBlocksInput() {
        try (var f = new Rig()) {
            f.offer(7, 0, 0, 100, 1000);
            f.r.f.location.x = 5; f.replica.localPilotReady(false, false); f.r.blocked.clear();
            f.replica.advance(1016);
            assertTrue(f.r.f.location.x > 4, "switching to authority display must blend, not snap to a reused sample");
            assertTrue(f.r.blocked.contains(ShipCommand.ACCELERATE));
        }
    }
    @Test void returningFromAutopilotDoesNotReuseAncientManualSourceHistory() {
        try (var f = new Rig()) {
            f.offer(7, 0, 0, 100, 1000);
            f.replica.localPilotReady(true, true); f.offer(8, 3000, 2000, 100, 4000);
            f.r.f.location.x = 2050; f.replica.localPilotReady(true, false);
            f.offer(9, 3016, 2001.6f, 100, 4016);
            assertTrue(f.r.f.location.x > 2040, "normal mode handoff must not look like a 2000-unit authority teleport");
            assertTrue(f.replica.statistics().contains("nativePilotHardCorrections=1"));
            f.r.blocked.clear(); f.replica.advance(4032);
            assertFalse(f.r.blocked.contains(ShipCommand.ACCELERATE));
        }
    }
    @Test void realAuthorityDiscontinuityStillAppliesDuringAutopilotAndManualHandoff() {
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true); f.offer(7, 0, 0, 100, 1000);
            f.offer(8, 33, 2000, 100, 1033); assertEquals(2000, f.r.f.location.x, .001);
            f.replica.localPilotReady(true, false); f.offer(9, 66, 5000, 100, 1066);
            assertEquals(5000, f.r.f.location.x, .001, "a fresh real teleport cannot be hidden by handoff seeding");
        }
    }
    @Test void freshAuthoritativeHealthAndAmmoRemainImmediateOnAutopilot() {
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true); f.offer(7, 0, 0, 100, 1000);
            f.r.f.location.x = 5; f.offer(8, 33, 3.3f, 100, 1033);
            assertEquals(123f, f.r.f.writes.get("setHitpoints")); assertEquals(17, f.r.f.writes.get("setAmmo"));
            assertEquals(true, f.r.f.writes.get("setForceNoFireOneFrame"));
            assertEquals(0, f.r.f.stats.get("getHullDamageTakenMult").getModifiedValue());
        }
    }
    @Test void ownAutopilotCorrectionsCannotReverseOrdinaryForwardNativeTravel() {
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true); f.offer(7, 0, 0, 100, 1000);
            float last = f.r.f.location.x;
            for (int i = 1; i <= 60; i++) {
                f.r.f.location.x += 1.6f;
                if (i % 6 == 0) f.offer(7 + i / 6, i * 16, Math.max(0, i * 1.6f - 12), 100, 1000 + i * 16);
                else f.replica.advance(1000 + i * 16);
                assertTrue(f.r.f.location.x >= last, "bounded stale-position correction must not reverse a moving own autopilot ship");
                last = f.r.f.location.x;
            }
        }
    }
    @Test void baselineAndFreshBattleKeepAuthorityCorrectionAlive() {
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true); f.offer(7, 0, 0, 100, 1000);
            f.replica.baseline(1100, 100); f.offer(8, 100, 30, 100, 1100);
            assertTrue(f.r.f.location.x > 0 && f.r.f.location.x < 30);
            assertEquals(100, f.r.f.velocity.x);
        }
        try (var f = new Rig()) {
            f.replica.localPilotReady(true, true); f.offer(1, 0, 4000, 100, 2000);
            assertEquals(4000, f.r.f.location.x, .001);
        }
    }
}
