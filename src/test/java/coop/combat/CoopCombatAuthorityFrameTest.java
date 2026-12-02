package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatAuthorityFrameTest {
    @Test
    void roundTripsShipsWeaponsProjectilesAndHitEvents() {
        CoopCombatAuthorityFrame original = frame(17, 9100,
                List.of(ship("host-ship", "host", 1, 0), ship("guest-ship", "guest", .8f, .4f),
                        new CoopCombatAuthorityFrame.EntityState("missile-7", "", CoopSharedCombatFrame.EntityKind.MISSILE,
                                CoopSharedCombatFrame.Side.HOSTILE, "harpoon", "Harpoon | 7", 100, 40, -9, 2, -35, 0, 1, 0, 0, true)),
                List.of(new CoopCombatAuthorityFrame.WeaponState("host-ship", "WS0001", "heavy_autocannon", 240, 17, true, false)),
                List.of(new CoopCombatAuthorityFrame.HitEvent("hit-17-1", 17, "missile-7", "guest-ship", "missile-7", 321.5f, 17, true, false)));

        assertEquals(original, CoopCombatAuthorityFrame.decodeBody(original.encodeBody()));
        assertTrue(original.encodeBody().contains("W|"));
        assertTrue(original.encodeBody().contains("D|"));
    }

    @Test
    void rejectsDuplicateEntitiesDuplicateSlotsFutureHitEventsAndOversizedFrames() {
        var ship = ship("same", "host", 1, 0);
        assertThrows(IllegalArgumentException.class, () -> frame(1, 1, List.of(ship, ship), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> frame(1, 1, List.of(ship), List.of(
                new CoopCombatAuthorityFrame.WeaponState("same", "slot", "w1", 0, 1, false, false),
                new CoopCombatAuthorityFrame.WeaponState("same", "slot", "w2", 0, 1, false, false)), List.of()));
        assertThrows(IllegalArgumentException.class, () -> frame(1, 1, List.of(ship), List.of(),
                List.of(new CoopCombatAuthorityFrame.HitEvent("late", 2, "a", "same", "", 1, 0, false, false))));
        assertThrows(IllegalArgumentException.class, () -> CoopCombatAuthorityFrame.decodeBody("x".repeat(CoopCombatAuthorityFrame.MAX_BODY_CHARS + 1)));
    }

    @Test
    void shieldGeometrySurvivesAuthorityFrameWireRoundTripAndIsBounded() {
        var ship = new CoopCombatAuthorityFrame.EntityState("shielded", "host",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "onslaught", "Shielded", 1, 2, 3, 4, 40, 0, 0.8f, 0.3f,
                true, true, CoopShieldType.OMNI, 92f, 87f, 144f, true);
        var original = frame(3, 50, List.of(ship), List.of(), List.of());
        var decoded = CoopCombatAuthorityFrame.decodeBody(original.encodeBody());
        assertEquals(original, decoded);
        assertEquals(92f, decoded.entities().get(0).shieldFacing());
        assertEquals(87f, decoded.entities().get(0).shieldRadius());
        assertEquals(144f, decoded.entities().get(0).shieldArc());
        assertTrue(decoded.entities().get(0).shieldPresent());
        assertTrue(decoded.entities().get(0).shieldActive());
        assertEquals(CoopShieldType.OMNI, decoded.entities().get(0).shieldType());
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatAuthorityFrame.EntityState(
                "bad", "host", CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "wolf", "Bad", 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, -1, 90, true));
        assertThrows(IllegalArgumentException.class, () -> CoopCombatAuthorityFrame.decodeBody(
                "H|99|s|b|host|1|1|0|0|0"));
    }

    @Test
    void readsLegacyAuthorityFrameVersionsWithExplicitDegradedShieldState() {
        String v1 = "H|1|s|b|host|7|700|1|0|0\n"
                + "E|ship|host|SHIP|FRIENDLY|wolf|Wolf|1|2|3|4|90|0|0.8|0.2|1|1";
        var decodedV1 = CoopCombatAuthorityFrame.decodeBody(v1).entities().get(0);
        assertTrue(decodedV1.shieldPresent());
        assertTrue(decodedV1.shieldActive());
        assertEquals(CoopShieldType.UNKNOWN, decodedV1.shieldType());
        assertEquals(0f, decodedV1.shieldRadius());
        assertEquals(0f, decodedV1.shieldArc());

        String v2 = "H|2|s|b|host|7|700|1|0|0\n"
                + "E|ship|host|SHIP|FRIENDLY|wolf|Wolf|1|2|3|4|90|0|0.8|0.2|0|85|90|180|1";
        var decodedV2 = CoopCombatAuthorityFrame.decodeBody(v2).entities().get(0);
        assertTrue(decodedV2.shieldPresent());
        assertFalse(decodedV2.shieldActive());
        assertEquals(CoopShieldType.UNKNOWN, decodedV2.shieldType());
        assertEquals(85f, decodedV2.shieldFacing());
        assertEquals(90f, decodedV2.shieldRadius());
        assertEquals(180f, decodedV2.shieldArc());
    }

    @Test
    void rejectsInconsistentExplicitShieldStateAndBoundsGeometry() {
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatAuthorityFrame.EntityState(
                "bad", "host", CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "wolf", "Bad", 0, 0, 0, 0, 0, 0, 1, 0,
                false, true, CoopShieldType.FRONT, 0, 100, 120, true));
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatAuthorityFrame.EntityState(
                "bad", "host", CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "wolf", "Bad", 0, 0, 0, 0, 0, 0, 1, 0,
                true, true, CoopShieldType.FRONT, 0, 2_001, 120, true));
        var edge = new CoopCombatAuthorityFrame.EntityState("edge", "host",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "wolf", "Edge", 0, 0, 0, 0, 0, 0, 1, 0,
                true, true, CoopShieldType.OMNI, 359, 2_000, 360, true);
        assertEquals(359f, edge.shieldFacing());
        assertEquals(2_000f, edge.shieldRadius());
        assertEquals(360f, edge.shieldArc());
    }

    @Test
    void validatesNumbersOwnersAndOrderingIdentity() {
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatAuthorityFrame.EntityState("ship", "host",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "Wolf",
                Float.POSITIVE_INFINITY, 0, 0, 0, 0, 0, 1, 0, 0, true));
        var a = frame(2, 2, List.of(ship("host-ship", "host", 1, 0)), List.of(), List.of());
        var b = frame(3, 3, List.of(ship("host-ship", "host", 1, 0)), List.of(), List.of());
        var wrong = new CoopCombatAuthorityFrame("s", "other", "host", 999, 999, List.of(), List.of(), List.of());
        assertTrue(b.isNewerThan(a));
        assertFalse(a.isNewerThan(b));
        assertFalse(wrong.isNewerThan(a));
    }

    private static CoopCombatAuthorityFrame frame(long tick, long ms,
            List<CoopCombatAuthorityFrame.EntityState> entities,
            List<CoopCombatAuthorityFrame.WeaponState> weapons,
            List<CoopCombatAuthorityFrame.HitEvent> hits) {
        return new CoopCombatAuthorityFrame("s", "b", "host", tick, ms, entities, weapons, hits);
    }

    private static CoopCombatAuthorityFrame.EntityState ship(String id, String owner, float hull, float flux) {
        return new CoopCombatAuthorityFrame.EntityState(id, owner, CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "onslaught", id, 10, 20, -3, 4, 370, -2,
                hull, flux, .5f, 72f, 64f, 130f, true);
    }
}
