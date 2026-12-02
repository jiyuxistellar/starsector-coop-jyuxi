package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic model-only wire simulation. No live Starsector CombatEngine is created here. */
class CoopCombatAuthoritySimulationTest {
    @Test
    void randomizedDelayDropDuplicateAndReorderNeverLetsGuestAuthoritativeStateWin() {
        for (int seed = 0; seed < 200; seed++) {
            Random random = new Random(seed);
            Map<String, String> owners = Map.of("host-ship", "host", "guest-ship", "guest");
            CoopCombatAuthorityModel authority = new CoopCombatAuthorityModel("s", "b", "host", owners);
            CoopCombatAuthorityReplica replica = new CoopCombatAuthorityReplica("s", "b", "host");
            List<CoopCombatAuthorityFrame> packets = new ArrayList<>();
            List<CoopCombatAuthorityFrame.HitEvent> eventWindow = new ArrayList<>();
            float x = 0;
            long clientSeq = 0;
            long lastInputTime = -1;

            for (int tick = 1; tick <= 40; tick++) {
                // Input is a request. Some samples duplicate or arrive after a newer sample.
                clientSeq++;
                long inputTime = tick * 16L;
                CoopCombatInputCommand input = new CoopCombatInputCommand("s", "b", "guest", clientSeq,
                        inputTime, "guest-ship", random.nextFloat() * 2 - 1,
                        random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1,
                        random.nextLong() & 0xff, -1, false, random.nextInt(8) == 0, "enemy");
                assertTrue(authority.submitInput(input, "guest", tick * 16L + 2).accepted(), "seed=" + seed);
                if (random.nextBoolean()) {
                    assertEquals(CoopCombatAuthorityModel.InputStatus.DUPLICATE,
                            authority.submitInput(input, "guest", tick * 16L + 3).status(), "seed=" + seed);
                }
                if (random.nextInt(6) == 0 && clientSeq > 1) {
                    CoopCombatInputCommand old = new CoopCombatInputCommand("s", "b", "guest", clientSeq - 1,
                            inputTime - 16, "guest-ship", 1, 0, 0, 0, -1, false, false, "enemy");
                    assertEquals(CoopCombatAuthorityModel.InputStatus.STALE,
                            authority.submitInput(old, "guest", tick * 16L + 4).status(), "seed=" + seed);
                }
                CoopCombatInputCommand fresh = authority.latestFreshInput("guest-ship", tick * 16L + 5, 100);
                assertNotNull(fresh);
                assertTrue(fresh.clientSimulationMillis() >= lastInputTime);
                lastInputTime = fresh.clientSimulationMillis();
                x += fresh.throttle() * 2f; // deterministic stand-in for authority-side engine integration

                if (tick % 4 == 0) {
                    eventWindow.add(new CoopCombatAuthorityFrame.HitEvent("hit-" + tick, tick,
                            "host-ship", "guest-ship", "projectile-" + tick, 14f, 2f, tick % 8 == 0, false));
                }
                List<CoopCombatAuthorityFrame.EntityState> entities = List.of(
                        ship("host-ship", "host", -x, 1f),
                        ship("guest-ship", "guest", x, 1f - Math.min(.8f, tick / 100f)),
                        new CoopCombatAuthorityFrame.EntityState("projectile-" + tick, "",
                                CoopSharedCombatFrame.EntityKind.PROJECTILE, CoopSharedCombatFrame.Side.FRIENDLY,
                                "test-projectile", "P" + tick, x, 10, 3, 0, 0, 0, 1, 0, 0, tick % 4 != 0));
                CoopCombatAuthorityFrame frame = new CoopCombatAuthorityFrame("s", "b", "host", tick,
                        tick * 16L, entities,
                        List.of(new CoopCombatAuthorityFrame.WeaponState("guest-ship", "WS0001", "laser",
                                Math.max(0, 100 - tick), -1, tick % 2 == 0, false)),
                        List.copyOf(eventWindow));
                assertTrue(authority.publishResolvedFrame(frame, "host").accepted(), "seed=" + seed + ", tick=" + tick);
                packets.add(frame);
            }

            // Simulate a lossy/reordered latest-wins stream. Some frames vanish, some repeat.
            List<CoopCombatAuthorityFrame> delivered = new ArrayList<>();
            for (CoopCombatAuthorityFrame packet : packets) {
                if (random.nextInt(5) != 0) delivered.add(packet);
                if (random.nextInt(9) == 0) delivered.add(packet);
            }
            Collections.shuffle(delivered, random);
            for (CoopCombatAuthorityFrame frame : delivered) {
                replica.apply(frame, "host");
            }
            // The next periodic snapshot is the recovery point and carries an overlapping event window.
            CoopCombatAuthorityFrame finalFrame = packets.get(packets.size() - 1);
            CoopCombatAuthorityReplica.ApplyResult finalApply = replica.apply(finalFrame, "host");
            if (replica.latestFrame().authorityTick() < 40) {
                assertTrue(finalApply.applied() || finalApply.status() == CoopCombatAuthorityReplica.Status.STALE_TICK,
                        "final snapshot should either repair state or be older than a frame already applied; seed=" + seed);
            }
            assertEquals(40, replica.latestFrame().authorityTick(), "seed=" + seed);
            assertEquals(finalFrame.entities(), replica.latestFrame().entities(), "seed=" + seed);
            assertEquals(eventWindowIds(eventWindow), eventWindowIds(replica.latestFrame().hitEvents()), "seed=" + seed);
        }
    }

    @Test
    void invalidGuestSnapshotAndUnownedInputCannotForgeResolvedState() {
        CoopCombatAuthorityModel authority = new CoopCombatAuthorityModel("s", "b", "host",
                Map.of("host-ship", "host", "guest-ship", "guest"));
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.WRONG_AUTHORITY,
                authority.publishResolvedFrame(new CoopCombatAuthorityFrame("s", "b", "guest", 1, 1,
                        List.of(ship("guest-ship", "guest", 0, 1)), List.of(), List.of()), "guest").status());
        CoopCombatInputCommand forged = new CoopCombatInputCommand("s", "b", "guest", 1, 1,
                "host-ship", 1, 0, 0, -1, -1, false, false, "enemy");
        assertEquals(CoopCombatAuthorityModel.InputStatus.NOT_ENTITY_OWNER,
                authority.submitInput(forged, "guest", 1).status());
    }

    private static List<String> eventWindowIds(List<CoopCombatAuthorityFrame.HitEvent> hits) {
        return hits.stream().map(CoopCombatAuthorityFrame.HitEvent::eventId).toList();
    }
    private static CoopCombatAuthorityFrame.EntityState ship(String id, String owner, float x, float hull) {
        return new CoopCombatAuthorityFrame.EntityState(id, owner, CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "test-hull", id, x, 0, 1, 0, 0, 0,
                hull, .1f, .5f, true);
    }
}
