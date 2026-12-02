package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopSharedCombatFrameTest {

    @Test
    void completeFrameRoundTripsTransformsAndIdentity() {
        CoopSharedCombatFrame original = new CoopSharedCombatFrame(
                "session-α", "battle-42", "player-host", 17L, 9100L,
                List.of(
                        entity("ship-1", CoopSharedCombatFrame.EntityKind.SHIP,
                                CoopSharedCombatFrame.Side.FRIENDLY, "onslaught", "Host | flagship\nI",
                                1024.25f, -32.5f, -11f, 4.5f, 725f, -2f, 0.75f, 0.22f, true),
                        entity("missile-2", CoopSharedCombatFrame.EntityKind.MISSILE,
                                CoopSharedCombatFrame.Side.HOSTILE, "harpoon", "Missile\\2",
                                9f, 10f, 1f, 2f, 90f, 0f, 1f, 0f, true)));

        CoopSharedCombatFrame decoded = CoopSharedCombatFrame.decodeBody(original.encodeBody());

        assertEquals(original, decoded);
        assertEquals(new CoopBattleEntityId("player-host", "ship-1").wireKey(),
                decoded.entities().get(0).wireEntityId(decoded.sourcePlayerId()));
    }

    @Test
    void shieldStateRoundTripsThroughSharedFrameCodec() {
        var shielded = new CoopSharedCombatFrame.EntityState("shielded",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.HOSTILE,
                "onslaught", "Shielded", 5, 6, 7, 8, 20, 0, .9f, .2f,
                true, true, CoopShieldType.FRONT, 95f, 113f, 220f, true);
        var original = new CoopSharedCombatFrame("s", "b", "host", 1, 10, List.of(shielded));
        var decoded = CoopSharedCombatFrame.decodeBody(original.encodeBody());
        assertEquals(original, decoded);
        assertTrue(decoded.entities().get(0).shieldPresent());
        assertTrue(decoded.entities().get(0).shieldActive());
        assertEquals(CoopShieldType.FRONT, decoded.entities().get(0).shieldType());
        assertEquals(95f, decoded.entities().get(0).shieldFacing());
        assertEquals(113f, decoded.entities().get(0).shieldRadius());
        assertEquals(220f, decoded.entities().get(0).shieldArc());
    }

    @Test
    void readsLegacySharedFrameVersionsWithSafeShieldDefaults() {
        String v1 = "F|1|s|b|host|1|10|1\nE|ship|SHIP|FRIENDLY|wolf|Wolf|1|2|3|4|90|0|0.8|0.2|1";
        var decodedV1 = CoopSharedCombatFrame.decodeBody(v1).entities().get(0);
        assertFalse(decodedV1.shieldPresent());
        assertFalse(decodedV1.shieldActive());
        assertEquals(CoopShieldType.NONE, decodedV1.shieldType());

        String v2 = "F|2|s|b|host|1|10|1\nE|ship|SHIP|FRIENDLY|wolf|Wolf|1|2|3|4|90|0|0.8|0.2|1|85|90|180|1";
        var decodedV2 = CoopSharedCombatFrame.decodeBody(v2).entities().get(0);
        assertTrue(decodedV2.shieldPresent());
        assertTrue(decodedV2.shieldActive());
        assertEquals(CoopShieldType.UNKNOWN, decodedV2.shieldType());
        assertEquals(90f, decodedV2.shieldRadius());
        assertEquals(180f, decodedV2.shieldArc());
    }

    @Test
    void explicitShieldStateRejectsImpossibleFlagCombinations() {
        assertThrows(IllegalArgumentException.class, () -> new CoopSharedCombatFrame.EntityState(
                "ship", CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "wolf", "Wolf", 0, 0, 0, 0, 0, 0, 1, 0,
                false, true, CoopShieldType.FRONT, 0, 100, 120, true));
    }

    @Test
    void frameRequiresExactAuthenticatedSourceAndBattleIdentity() {
        CoopSharedCombatFrame frame = new CoopSharedCombatFrame(
                "s", "b", "host", 1, 2, List.of());

        assertTrue(frame.belongsTo("s", "b", "host"));
        assertFalse(frame.belongsTo("wrong", "b", "host"));
        assertFalse(frame.belongsTo("s", "other-battle", "host"));
        assertFalse(frame.belongsTo("s", "b", "guest"));
    }

    @Test
    void onlyHigherSequenceFromSameLogicalBattleIsNewer() {
        CoopSharedCombatFrame base = new CoopSharedCombatFrame("s", "b", "host", 12, 500, List.of());
        CoopSharedCombatFrame newer = new CoopSharedCombatFrame("s", "b", "host", 13, 550, List.of());
        CoopSharedCombatFrame duplicate = new CoopSharedCombatFrame("s", "b", "host", 12, 600, List.of());
        CoopSharedCombatFrame otherBattle = new CoopSharedCombatFrame("s", "b2", "host", 1, 5, List.of());
        CoopSharedCombatFrame otherSender = new CoopSharedCombatFrame("s", "b", "guest", 99, 999, List.of());

        assertTrue(newer.isNewerThan(base));
        assertFalse(duplicate.isNewerThan(base));
        assertFalse(otherBattle.isNewerThan(base));
        assertFalse(otherSender.isNewerThan(base));
        assertTrue(base.isNewerThan(null));
    }

    @Test
    void rejectsDuplicateIdsAndNonFiniteTransforms() {
        CoopSharedCombatFrame.EntityState first = entity("same", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "Wolf", 0, 0, 0, 0, 0, 0, 1, 0, true);
        CoopSharedCombatFrame.EntityState second = entity("same", CoopSharedCombatFrame.EntityKind.MISSILE,
                CoopSharedCombatFrame.Side.HOSTILE, "missile", "Missile", 0, 0, 0, 0, 0, 0, 1, 0, true);

        assertThrows(IllegalArgumentException.class,
                () -> new CoopSharedCombatFrame("s", "b", "host", 1, 0, List.of(first, second)));
        assertThrows(IllegalArgumentException.class,
                () -> entity("bad", CoopSharedCombatFrame.EntityKind.SHIP,
                        CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "Wolf",
                        Float.NaN, 0, 0, 0, 0, 0, 1, 0, true));
    }

    @Test
    void fractionClampsAndFacingNormalizes() {
        CoopSharedCombatFrame.EntityState entity = entity("ship", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "Wolf", 0, 0, 0, 0,
                -45, 0, 1.5f, -0.2f, true);

        assertEquals(315f, entity.facing());
        assertEquals(1f, entity.hullFraction());
        assertEquals(0f, entity.fluxLevel());
    }

    @Test
    void rejectsUnsupportedVersionMalformedCountAndOversizedBody() {
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedCombatFrame.decodeBody("F|99|s|b|host|1|10|0"));
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedCombatFrame.decodeBody("F|1|s|b|host|1|10|2\nE|one"));
        assertThrows(IllegalArgumentException.class,
                () -> CoopSharedCombatFrame.decodeBody("x".repeat(CoopSharedCombatFrame.MAX_BODY_CHARS + 1)));
    }

    @Test
    void sequenceAndSimulationTimeMustBeNonNegative() {
        assertThrows(IllegalArgumentException.class,
                () -> new CoopSharedCombatFrame("s", "b", "host", -1, 0, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new CoopSharedCombatFrame("s", "b", "host", 1, -1, List.of()));
    }

    private static CoopSharedCombatFrame.EntityState entity(
            String id, CoopSharedCombatFrame.EntityKind kind, CoopSharedCombatFrame.Side side,
            String specId, String displayName, float x, float y, float vx, float vy,
            float facing, float angularVelocity, float hull, float flux, boolean alive) {
        return new CoopSharedCombatFrame.EntityState(id, kind, side, specId, displayName,
                x, y, vx, vy, facing, angularVelocity, hull, flux, alive);
    }
}
