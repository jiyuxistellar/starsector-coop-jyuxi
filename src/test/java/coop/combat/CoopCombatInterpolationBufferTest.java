package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatInterpolationBufferTest {

    @Test
    void interpolatesBetweenSnapshotsAtTheConfiguredRenderDelay() {
        CoopCombatInterpolationBuffer buffer = new CoopCombatInterpolationBuffer(
                "session", "battle", "guest", 100, 100, 8);
        assertTrue(buffer.offer(frame(1, 0, 0f, 359f), "guest", 1_000));
        assertTrue(buffer.offer(frame(2, 100, 100f, 1f), "guest", 1_100));

        // now=1,150 => render cursor=1,050, midway between snapshots.
        var sampled = buffer.sample(1_150);
        var entity = sampled.entities().get(new CoopBattleEntityId("guest", "ship-1").wireKey());
        assertNotNull(entity);
        assertEquals(50f, entity.state().x(), 0.001f);
        assertEquals(0f, entity.state().facing(), 0.001f,
                "rotation must use the shortest path across 360 degrees");
        assertFalse(entity.stale());
        assertFalse(entity.extrapolated());
    }

    @Test
    void shieldGeometryIsPreservedDuringInterpolationAndBoundedExtrapolation() {
        CoopCombatInterpolationBuffer buffer = new CoopCombatInterpolationBuffer(
                "session", "battle", "guest", 100, 100, 8);
        assertTrue(buffer.offer(frameWithShield(1, 0, 100f, 70f, 140f), "guest", 1_000));
        assertTrue(buffer.offer(frameWithShield(2, 100, 120f, 80f, 160f), "guest", 1_100));
        var sample = buffer.sample(1_150).entities().get(new CoopBattleEntityId("guest", "ship-1").wireKey());
        assertNotNull(sample);
        assertTrue(sample.state().shieldPresent());
        assertTrue(sample.state().shieldActive());
        assertEquals(CoopShieldType.UNKNOWN, sample.state().shieldType());
        assertEquals(70f, sample.state().shieldFacing(), 0.001f);
        assertEquals(100f, sample.state().shieldRadius(), 0.001f);
        assertEquals(140f, sample.state().shieldArc(), 0.001f);
    }

    @Test
    void rejectsWrongSessionBattleSenderAndOutOfOrderFrames() {
        CoopCombatInterpolationBuffer buffer = new CoopCombatInterpolationBuffer(
                "session", "battle", "guest", 100, 100, 8);
        assertFalse(buffer.offer(frame("other", "battle", "guest", 1, 1, 1f, 0f), "guest", 100));
        assertFalse(buffer.offer(frame("session", "other", "guest", 1, 1, 1f, 0f), "guest", 100));
        assertFalse(buffer.offer(frame(1, 10, 1f, 0f), "intruder", 100));
        assertTrue(buffer.offer(frame(2, 20, 2f, 0f), "guest", 200));
        assertFalse(buffer.offer(frame(1, 10, 1f, 0f), "guest", 210));
        assertEquals(1, buffer.size());
    }

    @Test
    void extrapolationIsBoundedAndStaleEntitiesStopDrifting() {
        CoopCombatInterpolationBuffer buffer = new CoopCombatInterpolationBuffer(
                "session", "battle", "guest", 50, 100, 8);
        assertTrue(buffer.offer(frameWithVelocity(1, 0, 10f, 20f), "guest", 1_000));

        // render cursor is now-50; 80 ms after receipt => 1.6 units extrapolation.
        var extrapolated = buffer.sample(1_130).entities().get(new CoopBattleEntityId("guest", "ship-1").wireKey());
        assertNotNull(extrapolated);
        assertTrue(extrapolated.extrapolated());
        assertFalse(extrapolated.stale());
        assertEquals(11.6f, extrapolated.state().x(), 0.01f);

        // 500 ms after receipt means target time is 450 ms past the sample, so hold and flag stale.
        var stale = buffer.sample(1_550).entities().get(new CoopBattleEntityId("guest", "ship-1").wireKey());
        assertNotNull(stale);
        assertFalse(stale.extrapolated());
        assertTrue(stale.stale());
        assertEquals(10f, stale.state().x(), 0.001f);
    }

    @Test
    void bufferIsBoundedAndDelayAdaptsToRttAndJitterWithinSafeLimits() {
        CoopCombatInterpolationBuffer buffer = new CoopCombatInterpolationBuffer(
                "session", "battle", "guest", 100, 100, 2);
        buffer.offer(frame(1, 1, 1f, 0f), "guest", 100);
        buffer.offer(frame(2, 2, 2f, 0f), "guest", 110);
        buffer.offer(frame(3, 3, 3f, 0f), "guest", 120);
        assertEquals(2, buffer.size());
        assertEquals(50, CoopCombatInterpolationBuffer.recommendedDelayMillis(20, 0));
        assertEquals(180, CoopCombatInterpolationBuffer.recommendedDelayMillis(200, 40));
        assertEquals(500, CoopCombatInterpolationBuffer.recommendedDelayMillis(2_000, 500));
    }

    private static CoopSharedCombatFrame frame(long seq, long sim, float x, float facing) {
        return frame("session", "battle", "guest", seq, sim, x, facing);
    }

    private static CoopSharedCombatFrame frame(String session, String battle, String sender,
                                               long seq, long sim, float x, float facing) {
        return new CoopSharedCombatFrame(session, battle, sender, seq, sim,
                List.of(new CoopSharedCombatFrame.EntityState("ship-1",
                        CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                        "frigate", "Guest ship", x, 0f, 10f, 0f, facing, 0f,
                        1f, 0f, true)));
    }

    private static CoopSharedCombatFrame frameWithShield(long seq, long sim, float x, float shieldFacing, float shieldArc) {
        return new CoopSharedCombatFrame("session", "battle", "guest", seq, sim,
                List.of(new CoopSharedCombatFrame.EntityState("ship-1",
                        CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                        "frigate", "Guest ship", x, 0f, 10f, 0f, 0f, 0f,
                        1f, 0f, 1f, shieldFacing, 100f, shieldArc, true)));
    }

    private static CoopSharedCombatFrame frameWithVelocity(long seq, long sim, float x, float velocityX) {
        return new CoopSharedCombatFrame("session", "battle", "guest", seq, sim,
                List.of(new CoopSharedCombatFrame.EntityState("ship-1",
                        CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                        "frigate", "Guest ship", x, 0f, velocityX, 0f, 0f, 0f,
                        1f, 0f, true)));
    }
}
