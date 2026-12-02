package coop.combat;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic presentation probes, not a Windows combat-engine acceptance test. */
class CoopD11AUMotionTest {
    static CoopCombatAuthorityFrame frame(long tick, long sim, float x) {
        var state = new CoopCombatAuthorityFrame.EntityState("ship", "guest",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "apogee", "ship", x, 0, 100, 0, 0, 0, 1, 0, 0, true);
        return new CoopCombatAuthorityFrame("s", "b", "host", tick, sim, List.of(state),
                List.of(), List.of(), List.of(), List.of(), List.of(), sim);
    }

    @Test void localConstantVelocityContinuesBetweenHundredMillisecondUpdates() {
        var buffer = new CoopCombatSnapshotBuffer();
        buffer.offer(frame(1, 0, 0), 0);
        var current = frame(2, 100, 10);
        buffer.offer(current, 100);
        for (int now = 100; now < 200; now += 10)
            assertEquals(now / 10f, buffer.pose(current.entities().get(0), now, true).x(), .01,
                    "the last 40ms of a normal 10Hz cycle must not freeze");
    }

    @Test void localOneMissedSnapshotDoesNotCreateARepeatedSixtyMillisecondPlateau() {
        var buffer = new CoopCombatSnapshotBuffer();
        buffer.offer(frame(1, 0, 0), 0);
        var current = frame(2, 100, 10);
        buffer.offer(current, 100);
        assertEquals(28, buffer.pose(current.entities().get(0), 280, true).x(), .01);
    }

    @Test void aDisconnectedShipStillHasABoundedPredictionHorizon() {
        var buffer = new CoopCombatSnapshotBuffer();
        var current = frame(1, 100, 10);
        buffer.offer(current, 100);
        float first = buffer.pose(current.entities().get(0), 5000, true).x();
        assertTrue(first <= 35, "no endless motion prediction after a disconnect");
        assertEquals(first, buffer.pose(current.entities().get(0), 10000, true).x(), .01);
    }

    @Test void remoteConstantMotionRemainsContinuousAcrossArrivalJitter() {
        var buffer = new CoopCombatSnapshotBuffer();
        buffer.offer(frame(1, 0, 0), 0);
        var current = frame(2, 100, 10);
        buffer.offer(current, 110);
        float previous = 0;
        for (int now = 200; now < 600; now += 10) {
            if (now == 220) { current = frame(3, 200, 20); buffer.offer(current, now); }
            if (now == 330) { current = frame(4, 300, 30); buffer.offer(current, now); }
            if (now == 400) { current = frame(5, 400, 40); buffer.offer(current, now); }
            if (now == 520) { current = frame(6, 500, 50); buffer.offer(current, now); }
            float x = buffer.pose(current.entities().get(0), now, false).x();
            assertTrue(x >= previous, "arrival jitter cannot rewind an ordinary constant-velocity ship");
            assertTrue(x - previous < 12, "a render frame must not consume a whole new snapshot as a teleport");
            previous = x;
        }
    }

    @Test void mixedBatchesDoNotRefreshAnOldEntitiesActualClock() {
        var buffer=new CoopCombatSnapshotBuffer();var first=frame(1,0,0);buffer.offer(first,0);
        var second=frame(2,100,10);buffer.offer(second,100);
        // Aggregated frame says x=16 at sim=200; its source sample remains x=10 at sim=100.
        var merged=frame(3,200,16);
        var raw=new CoopCombatSnapshotBuffer.MotionSample(second.entities().get(0),2,100,100);
        buffer.offer(merged,200,java.util.Map.of("ship",raw));
        assertEquals(30,buffer.pose(merged.entities().get(0),300,true).x(),.01);
        assertEquals(32,buffer.pose(merged.entities().get(0),1000,true).x(),.01);
        assertEquals(16,buffer.pose(merged.entities().get(0),1000,false).x(),.01,
                "remote interpolation must not extrapolate the already projected aggregate again");
    }
    @Test void lateAuthorityCorrectionBlendsThenConvergesWithoutUnboundedDrift() {
        var buffer=new CoopCombatSnapshotBuffer();var one=frame(1,100,10);buffer.offer(one,100);
        assertEquals(19,buffer.pose(one.entities().get(0),190,true).x(),.01);
        var two=frame(2,200,18);buffer.offer(two,200);
        assertEquals(20,buffer.pose(two.entities().get(0),200,true).x(),.01);
        assertEquals(26,buffer.pose(two.entities().get(0),280,true).x(),.01);
    }
    @Test void stoppedSimulationDoesNotExtrapolateAndClearAcceptsNewBattleTicks() {
        var buffer=new CoopCombatSnapshotBuffer();buffer.offer(frame(1,100,10).withAuthorityMillis(100),100);
        assertEquals(19,buffer.pose(frame(1,100,10).entities().get(0),190,true).x(),.01);
        var pause=frame(2,100,10).withAuthorityMillis(200);buffer.offer(pause,200);
        assertEquals(0,buffer.rate(),.01);assertEquals(10,buffer.pose(pause.entities().get(0),300,true).x(),.01);
        buffer.clear();assertEquals(0,buffer.size());assertTrue(buffer.offer(frame(1,0,0),400));
        assertEquals(0,buffer.pose(frame(1,0,0).entities().get(0),400,true).x(),.01);
    }
    @Test void rejectedOutOfOrderFrameCannotChangeMovement() {
        var buffer=new CoopCombatSnapshotBuffer();var current=frame(2,100,10);buffer.offer(current,100);
        assertFalse(buffer.offer(frame(1,0,-900),200));
        assertEquals(20,buffer.pose(current.entities().get(0),200,true).x(),.01);
    }
}
