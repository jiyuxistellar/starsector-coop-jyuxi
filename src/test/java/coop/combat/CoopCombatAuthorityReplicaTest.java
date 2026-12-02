package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatAuthorityReplicaTest {
    @Test
    void onlyConfiguredAuthorityAndMatchingSessionBattleCanUpdateReplica() {
        CoopCombatAuthorityReplica replica = new CoopCombatAuthorityReplica("s", "b", "host");
        assertEquals(CoopCombatAuthorityReplica.Status.WRONG_SENDER, replica.apply(frame(1), "guest").status());
        assertEquals(CoopCombatAuthorityReplica.Status.WRONG_SESSION, replica.apply(
                new CoopCombatAuthorityFrame("x", "b", "host", 1, 1, List.of(), List.of(), List.of()), "host").status());
        assertEquals(CoopCombatAuthorityReplica.Status.WRONG_BATTLE, replica.apply(
                new CoopCombatAuthorityFrame("s", "x", "host", 1, 1, List.of(), List.of(), List.of()), "host").status());
        assertNull(replica.latestFrame());
        assertTrue(replica.apply(frame(1), "host").applied());
    }

    @Test
    void tickOrderingIsLatestWinsAndHitEventsAreDeliveredExactlyOnceAcrossRepeatedFrames() {
        CoopCombatAuthorityReplica replica = new CoopCombatAuthorityReplica("s", "b", "host");
        var first = hit("hit-1", 1);
        var second = hit("hit-2", 2);
        assertEquals(List.of("hit-1"), replica.apply(frame(1, List.of(first)), "host")
                .newHitEvents().stream().map(CoopCombatAuthorityFrame.HitEvent::eventId).toList());
        assertEquals(CoopCombatAuthorityReplica.Status.DUPLICATE_TICK,
                replica.apply(frame(1, List.of(first)), "host").status());
        var update = replica.apply(frame(2, List.of(first, second)), "host");
        assertEquals(List.of("hit-2"), update.newHitEvents().stream().map(CoopCombatAuthorityFrame.HitEvent::eventId).toList());
        assertEquals(CoopCombatAuthorityReplica.Status.STALE_TICK,
                replica.apply(frame(1, List.of(first)), "host").status());
        assertEquals(2, replica.rememberedHitEventCount());
    }

    @Test
    void repeatedReliableEventWindowRecoversAHitAfterAnIntermediateSnapshotWasDropped() {
        CoopCombatAuthorityReplica replica = new CoopCombatAuthorityReplica("s", "b", "host");
        var hit3 = hit("hit-3", 3);
        // tick 3 packet is assumed lost; tick 4 repeats the not-yet-acknowledged event.
        assertEquals(List.of("hit-3"), replica.apply(frame(4, List.of(hit3)), "host")
                .newHitEvents().stream().map(CoopCombatAuthorityFrame.HitEvent::eventId).toList());
        assertTrue(replica.apply(frame(5, List.of(hit3)), "host").newHitEvents().isEmpty(),
                "the repeated event window repairs packet loss without replaying the visible hit twice");
        assertEquals(1, replica.rememberedHitEventCount());
    }

    @Test
    void strictRuntimeReplicaRejectsFramesWhoseOwnerTagDoesNotMatchEntityNamespace() {
        CoopCombatAuthorityReplica replica = new CoopCombatAuthorityReplica("s", "b", "host", true);
        String goodHost = new CoopBattleEntityId("host", "fleet-member:host").wireKey();
        String goodGuest = new CoopBattleEntityId("guest", "fleet-member:guest").wireKey();
        var hostEntity = new CoopCombatAuthorityFrame.EntityState(goodHost, "host", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "host", 0, 0, 0, 0, 0, 0, 1, 0, false, false,
                CoopShieldType.NONE, 0, 0, 0, true);
        var wrongGuestEntity = new CoopCombatAuthorityFrame.EntityState(goodGuest, "host", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "guest", 0, 0, 0, 0, 0, 0, 1, 0, false, false,
                CoopShieldType.NONE, 0, 0, 0, true);
        String hostNpc = new CoopBattleEntityId("host", "fleet-member:npc").wireKey();
        String hostTransient = new CoopBattleEntityId("host", "transient:1").wireKey();
        var npcEntity = new CoopCombatAuthorityFrame.EntityState(hostNpc, "", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.HOSTILE, "pirate", "NPC", 0, 0, 0, 0, 0, 0, 1, 0, false, false,
                CoopShieldType.NONE, 0, 0, 0, true);
        var transientEntity = new CoopCombatAuthorityFrame.EntityState(hostTransient, "", CoopSharedCombatFrame.EntityKind.PROJECTILE,
                CoopSharedCombatFrame.Side.HOSTILE, "proj", "", 0, 0, 0, 0, 0, 0, 1, 0, false, false,
                CoopShieldType.NONE, 0, 0, 0, true);
        var validFrame = new CoopCombatAuthorityFrame("s", "b", "host", 1, 16,
                List.of(hostEntity, npcEntity, transientEntity), List.of(), List.of());
        assertTrue(replica.apply(validFrame, "host").applied(),
                "reporter-namespaced NPCs and transients with no player owner must remain valid");

        var frame = new CoopCombatAuthorityFrame("s", "b", "host", 2, 32,
                List.of(hostEntity, wrongGuestEntity), List.of(), List.of());
        assertEquals(CoopCombatAuthorityReplica.Status.ENTITY_OWNER_MISMATCH, replica.apply(frame, "host").status());
        assertEquals(1, replica.latestFrame().authorityTick(),
                "invalid ownership must fail before advancing the accepted tick watermark");

        var strippedRemoteOwner = new CoopCombatAuthorityFrame.EntityState(goodGuest, "", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "guest", 0, 0, 0, 0, 0, 0, 1, 0, false, false,
                CoopShieldType.NONE, 0, 0, 0, true);
        var frameWithStrippedOwner = new CoopCombatAuthorityFrame("s", "b", "host", 2, 32,
                List.of(hostEntity, strippedRemoteOwner), List.of(), List.of());
        assertEquals(CoopCombatAuthorityReplica.Status.ENTITY_OWNER_MISMATCH,
                replica.apply(frameWithStrippedOwner, "host").status(),
                "a non-authority namespace must not bypass owner validation by omitting its owner tag");
    }

    private static CoopCombatAuthorityFrame frame(long tick) { return frame(tick, List.of()); }
    private static CoopCombatAuthorityFrame frame(long tick, List<CoopCombatAuthorityFrame.HitEvent> hits) {
        return new CoopCombatAuthorityFrame("s", "b", "host", tick, tick * 16, List.of(), List.of(), hits);
    }
    private static CoopCombatAuthorityFrame.HitEvent hit(String id, long tick) {
        return new CoopCombatAuthorityFrame.HitEvent(id, tick, "missile", "ship", "missile", 20, 3, true, false);
    }
}
