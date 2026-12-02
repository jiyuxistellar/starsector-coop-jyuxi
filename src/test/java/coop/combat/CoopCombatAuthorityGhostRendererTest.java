package coop.combat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Validates authority gates/lifetime on the rendering adapter without requiring an OpenGL game window. */
class CoopCombatAuthorityGhostRendererTest {
    @Test
    void presentationConversionPreservesShieldPresenceActivityTypeAndGeometry() {
        var authority = new CoopCombatAuthorityFrame.EntityState("host:ship", "host",
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "onslaught", "Flagship", 1, 2, 3, 4, 5, 6, .9f, .2f,
                true, true, CoopShieldType.PHASE, 270f, 155f, 240f, true);
        var rendered = CoopCombatAuthorityGhostRenderer.toSharedEntity(authority);
        assertTrue(rendered.shieldPresent());
        assertTrue(rendered.shieldActive());
        assertEquals(CoopShieldType.PHASE, rendered.shieldType());
        assertEquals(270f, rendered.shieldFacing());
        assertEquals(155f, rendered.shieldRadius());
        assertEquals(240f, rendered.shieldArc());
    }

    @Test
    void acceptsOnlyConfiguredAuthorityAndExpiresPermanently() {
        CoopCombatAuthorityGhostRenderer renderer = new CoopCombatAuthorityGhostRenderer(
                "session", "battle", "host", "guest");
        CoopCombatAuthorityFrame first = frame(1, "battle");

        assertFalse(renderer.offer(first, "guest", 101), "guest must not feed a host-authority renderer");
        assertFalse(renderer.offer(first, "host", -1), "negative local receive times are invalid");
        assertTrue(renderer.offer(first, "host", 101));
        assertFalse(renderer.isExpired());

        renderer.expire();
        assertTrue(renderer.isExpired());
        assertFalse(renderer.offer(frame(2, "battle"), "host", 117),
                "a renderer from an ended battle must never accept late frames");
    }

    @Test
    void rejectsWrongBattleAndDuplicateOrReorderedFrames() {
        CoopCombatAuthorityGhostRenderer renderer = new CoopCombatAuthorityGhostRenderer(
                "session", "battle", "host", "guest");
        assertFalse(renderer.offer(frame(1, "other-battle"), "host", 100));
        assertTrue(renderer.offer(frame(2, "battle"), "host", 110));
        assertFalse(renderer.offer(frame(2, "battle"), "host", 120));
        assertFalse(renderer.offer(frame(1, "battle"), "host", 121));
    }


    @Test
    void newHitEventsActivateBoundedTimedFlashAndDuplicateIdsDoNotReplay() {
        CoopCombatAuthorityGhostRenderer renderer = new CoopCombatAuthorityGhostRenderer(
                "session", "battle", "host", "guest");
        CoopCombatAuthorityFrame.HitEvent hit = new CoopCombatAuthorityFrame.HitEvent(
                "host:battle:hit-1", 1, "host:weapon-ship", "host:ship-1", "",
                24f, 3f, true, false);

        assertTrue(renderer.offer(frame(1, "battle", List.of(hit)), "host", 101, List.of(hit)));
        assertEquals(1, renderer.activeHitFlashCount(320));
        assertEquals(0, renderer.activeHitFlashCount(321), "hit tint must expire after its short display window");

        assertTrue(renderer.offer(frame(2, "battle", List.of(hit)), "host", 400, List.of(hit)));
        assertEquals(0, renderer.activeHitFlashCount(400),
                "repeated snapshot events with the same event ID must not create a second flash");
        renderer.expire();
        assertEquals(0, renderer.activeHitFlashCount(401), "battle teardown clears queued hit presentation state");
    }


    @Test
    void recoveredOldHitEventDoesNotFlashAsIfItJustHappened() {
        CoopCombatAuthorityGhostRenderer renderer = new CoopCombatAuthorityGhostRenderer(
                "session", "battle", "host", "guest");
        CoopCombatAuthorityFrame.HitEvent oldHit = new CoopCombatAuthorityFrame.HitEvent(
                "host:battle:old-hit", 1, "host:weapon-ship", "host:ship-1", "",
                24f, 3f, true, false);
        assertTrue(renderer.offer(frame(4, "battle", List.of(oldHit)), "host", 500, List.of(oldHit)));
        assertEquals(0, renderer.activeHitFlashCount(500),
                "an event recovered from the rolling retransmission window is too old for a fresh flash");
    }

    private static CoopCombatAuthorityFrame frame(long tick, String battleId) {
        var ship = new CoopCombatAuthorityFrame.EntityState(
                "host:ship-1", "host", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "Wolf",
                10, 20, 1, 2, 30, 0, 1, .1f, .5f, true);
        return frame(tick, battleId, List.of());
    }

    private static CoopCombatAuthorityFrame frame(long tick, String battleId,
                                                   List<CoopCombatAuthorityFrame.HitEvent> hits) {
        var ship = new CoopCombatAuthorityFrame.EntityState(
                "host:ship-1", "host", CoopSharedCombatFrame.EntityKind.SHIP,
                CoopSharedCombatFrame.Side.FRIENDLY, "wolf", "Wolf",
                10, 20, 1, 2, 30, 0, 1, .1f, .5f, true);
        return new CoopCombatAuthorityFrame("session", battleId, "host", tick,
                tick * 16, List.of(ship), List.of(), hits);
    }
}
