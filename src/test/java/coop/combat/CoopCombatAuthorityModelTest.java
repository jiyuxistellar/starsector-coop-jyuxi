package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatAuthorityModelTest {
    @Test
    void onlyAuthenticatedOwnerCanSubmitIntentForAssignedEntity() {
        CoopCombatAuthorityModel model = model();
        assertEquals(CoopCombatAuthorityModel.InputStatus.ACCEPTED,
                model.submitInput(input("guest", 1, 100, "guest-ship"), "guest", 110).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.SENDER_MISMATCH,
                model.submitInput(input("guest", 2, 101, "guest-ship"), "host", 111).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.NOT_ENTITY_OWNER,
                model.submitInput(input("host", 2, 101, "guest-ship"), "host", 111).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.UNKNOWN_ENTITY,
                model.submitInput(input("guest", 2, 101, "enemy-ai"), "guest", 111).status());
        assertEquals(1, model.latestInputs().get("guest-ship").inputSequence());
    }

    @Test
    void dynamicallyRegistersDeployedRemoteShipsWithoutAllowingOwnerChanges() {
        CoopCombatAuthorityModel model = new CoopCombatAuthorityModel("s", "b", "host", Map.of());
        model.registerControlledEntity("guest-ship", "guest");
        model.registerControlledEntity("guest-ship", "guest");
        assertTrue(model.submitInput(input("guest", 1, 10, "guest-ship"), "guest", 11).accepted());
        assertThrows(IllegalArgumentException.class,
                () -> model.registerControlledEntity("guest-ship", "host"));
        assertEquals("guest", model.entityOwners().get("guest-ship"));
    }

    @Test
    void inputSequencesAndClientClockAreMonotonicAndFreshnessUsesAuthorityClock() {
        CoopCombatAuthorityModel model = model();
        assertTrue(model.submitInput(input("guest", 10, 100, "guest-ship"), "guest", 500).accepted());
        assertEquals(CoopCombatAuthorityModel.InputStatus.DUPLICATE,
                model.submitInput(input("guest", 10, 100, "guest-ship"), "guest", 501).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.STALE,
                model.submitInput(input("guest", 9, 101, "guest-ship"), "guest", 502).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.CLIENT_TIME_REVERSED,
                model.submitInput(input("guest", 11, 99, "guest-ship"), "guest", 503).status());
        assertNotNull(model.latestFreshInput("guest-ship", 600, 150));
        assertNull(model.latestFreshInput("guest-ship", 651, 150));
        assertNull(model.latestFreshInput("missing", 600, 150));
    }

    @Test
    void onlyAuthorityCanPublishNewResolvedFramesAndOwnerTagsMustMatchRegistry() {
        CoopCombatAuthorityModel model = model();
        CoopCombatAuthorityFrame frame = frame(1, "guest");
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.WRONG_AUTHORITY,
                model.publishResolvedFrame(frame, "guest").status());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.OWNER_MISMATCH,
                model.publishResolvedFrame(frame(1, "host"), "host").status());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.ACCEPTED,
                model.publishResolvedFrame(frame, "host").status());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.STALE_TICK,
                model.publishResolvedFrame(frame, "host").status());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.WRONG_BATTLE,
                model.publishResolvedFrame(new CoopCombatAuthorityFrame("s", "b2", "host", 2, 2,
                        List.of(), List.of(), List.of()), "host").status());
        assertEquals(1, model.latestResolvedFrame().authorityTick());
    }

    @Test
    void fourVisitorsHaveIndependentPeerLeasesAndCannotControlEachOthersShips() {
        Map<String, String> owners = Map.of(
                owned("p2", "ship-2"), "p2",
                owned("p3", "ship-3"), "p3",
                owned("p4", "ship-4"), "p4",
                owned("p5", "ship-5"), "p5");
        CoopCombatAuthorityModel model = new CoopCombatAuthorityModel("shared-session", "battle", "host", owners);
        model.requirePeerSessionAuthorization();
        model.requireNamespacedPlayerEntities();
        model.syncPeerSessionBindings(Map.of(
                "p2", "lease-p2", "p3", "lease-p3", "p4", "lease-p4", "p5", "lease-p5"));

        assertTrue(model.submitInput(leasedInput("p2", "lease-p2", 1, owned("p2", "ship-2")), "p2", 20).accepted());
        assertTrue(model.submitInput(leasedInput("p3", "lease-p3", 1, owned("p3", "ship-3")), "p3", 21).accepted());
        assertTrue(model.submitInput(leasedInput("p4", "lease-p4", 1, owned("p4", "ship-4")), "p4", 22).accepted());
        assertTrue(model.submitInput(leasedInput("p5", "lease-p5", 1, owned("p5", "ship-5")), "p5", 23).accepted());

        assertEquals(CoopCombatAuthorityModel.InputStatus.PEER_SESSION_MISMATCH,
                model.submitInput(leasedInput("p2", "lease-p3", 2, owned("p2", "ship-2")), "p2", 24).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.ENTITY_IDENTITY_MISMATCH,
                model.submitInput(leasedInput("p2", "lease-p2", 2, owned("p3", "ship-3")), "p2", 25).status());
        assertEquals(CoopCombatAuthorityModel.InputStatus.ENTITY_IDENTITY_MISMATCH,
                model.submitInput(leasedInput("p3", "lease-p3", 2, owned("p2", "ship-2")), "p3", 26).status(),
                "a valid player session must not control a ship whose identity namespace belongs to another player");
    }

    @Test
    void rejoinRotatesOnlyThatPlayersLeaseAndInvalidatesItsQueuedInput() {
        String ship = owned("p2", "ship-2");
        CoopCombatAuthorityModel model = new CoopCombatAuthorityModel("shared-session", "battle", "host", Map.of(ship, "p2"));
        model.requirePeerSessionAuthorization();
        model.requireNamespacedPlayerEntities();
        model.syncPeerSessionBindings(Map.of("p2", "lease-before", "p3", "lease-p3"));
        assertTrue(model.submitInput(leasedInput("p2", "lease-before", 90, ship), "p2", 100).accepted());
        assertNotNull(model.latestFreshInput(ship, 101, 500));

        model.syncPeerSessionBindings(Map.of("p2", "lease-after", "p3", "lease-p3"));

        assertFalse(model.hasActivePeerSession("missing"));
        assertNull(model.latestFreshInput(ship, 102, 500), "queued intent from the previous connection must be removed");
        assertEquals(CoopCombatAuthorityModel.InputStatus.PEER_SESSION_MISMATCH,
                model.submitInput(leasedInput("p2", "lease-before", 91, ship), "p2", 103).status());
        assertTrue(model.submitInput(leasedInput("p2", "lease-after", 1, ship), "p2", 104).accepted(),
                "a new connection starts its own input sequence space");
    }

    @Test
    void runtimeFrameOwnershipRequiresOwnerAndNamespacedEntityIdentityToAgree() {
        String hostShip = owned("host", "fleet-member:host-1");
        String guestShip = owned("p2", "fleet-member:guest-1");
        String missile = owned("host", "transient:42");
        String npcShip = owned("host", "fleet-member:npc-1");
        CoopCombatAuthorityModel model = new CoopCombatAuthorityModel("s", "b", "host",
                Map.of(hostShip, "host", guestShip, "p2"));
        model.requireNamespacedPlayerEntities();
        CoopCombatAuthorityFrame valid = new CoopCombatAuthorityFrame("s", "b", "host", 1, 16,
                List.of(entity(hostShip, "host"), entity(guestShip, "p2"), entity(npcShip, ""),
                        entity(missile, "")), List.of(), List.of());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.ACCEPTED, model.publishResolvedFrame(valid, "host").status());

        CoopCombatAuthorityModel wrongTagModel = new CoopCombatAuthorityModel("s", "b", "host",
                Map.of(hostShip, "host", guestShip, "p2"));
        wrongTagModel.requireNamespacedPlayerEntities();
        CoopCombatAuthorityFrame wrongTag = new CoopCombatAuthorityFrame("s", "b", "host", 1, 16,
                List.of(entity(hostShip, "host"), entity(guestShip, "host"), entity(missile, "")), List.of(), List.of());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.OWNER_MISMATCH,
                wrongTagModel.publishResolvedFrame(wrongTag, "host").status());

        CoopCombatAuthorityFrame strippedGuestOwner = new CoopCombatAuthorityFrame("s", "b", "host", 1, 16,
                List.of(entity(hostShip, "host"), entity(guestShip, ""), entity(missile, "")), List.of(), List.of());
        assertEquals(CoopCombatAuthorityModel.SnapshotStatus.OWNER_MISMATCH,
                wrongTagModel.publishResolvedFrame(strippedGuestOwner, "host").status(),
                "a remote-player namespace must not be accepted after its owner tag is removed");
    }

    private static String owned(String playerId, String localId) {
        return new CoopBattleEntityId(playerId, localId).wireKey();
    }
    private static CoopCombatInputCommand leasedInput(String player, String lease, long seq, String entity) {
        return new CoopCombatInputCommand("shared-session", "battle", player, lease, seq, seq * 10,
                entity, 0.2f, 0.1f, -0.1f, 0, -1, false, false, "");
    }
    private static CoopCombatAuthorityModel model() {
        return new CoopCombatAuthorityModel("s", "b", "host", Map.of("host-ship", "host", "guest-ship", "guest"));
    }
    private static CoopCombatInputCommand input(String player, long sequence, long time, String entity) {
        return new CoopCombatInputCommand("s", "b", player, sequence, time, entity,
                0.8f, -0.2f, 0.5f, 3, -1, false, false, "enemy-ai");
    }
    private static CoopCombatAuthorityFrame frame(long tick, String guestOwner) {
        return new CoopCombatAuthorityFrame("s", "b", "host", tick, tick * 16,
                List.of(entity("host-ship", "host"), entity("guest-ship", guestOwner), entity("enemy-ai", "")),
                List.of(new CoopCombatAuthorityFrame.WeaponState("guest-ship", "WS1", "laser", 0, -1, true, false)),
                List.of());
    }
    private static CoopCombatAuthorityFrame.EntityState entity(String id, String owner) {
        return new CoopCombatAuthorityFrame.EntityState(id, owner, CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", id, 0, 0, 0, 0, 0, 0, 1, 0, 0, true);
    }
}
