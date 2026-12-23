package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static coop.combat.CoopBattleTransition.Action.ACCEPT;
import static coop.combat.CoopBattleTransition.Action.COMMIT;
import static coop.combat.CoopBattleTransition.Action.OFFER;
import static coop.combat.CoopBattleTransition.Action.RETURN_BEGIN;
import static coop.combat.CoopBattleTransition.Action.SCENE_READY;
import static coop.combat.CoopBattleTransition.Action.START;
import static coop.combat.CoopD11BTAllySurvivalTest.api;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uses the active transition roster, as supplied by the combat frame coordinator. */
class CoopSharedRetreatReminder122Test {
    private static final String AUTHORITY = "authority";
    private static final String REPLICA = "guest-1";
    private static final Function<ShipAPI,String> NO_REMOTE_OWNER = ignored -> "";

    private static CoopBattleTransition activeBattle(int seats) {
        var guests = IntStream.range(1, seats).mapToObj(index -> "guest-" + index).toList();
        var battle = new CoopBattleTransition("session", "transition", "battle", AUTHORITY, guests, 0L);
        battle.apply(OFFER, AUTHORITY, "", 1L);
        for (String guest : guests) battle.apply(ACCEPT, guest, "", 2L);
        battle.apply(START, AUTHORITY, "", 3L);
        for (String guest : guests) battle.apply(SCENE_READY, guest, "", 4L);
        battle.apply(COMMIT, AUTHORITY, "", 5L);
        return battle;
    }

    private static CombatEngineAPI engine(ShipAPI... vessels) {
        return api(CombatEngineAPI.class, Map.of("getShips", List.of(vessels)));
    }

    private static ShipAPI ally() {
        return api(ShipAPI.class, Map.of("isAlive", true, "isAlly", true));
    }

    @TestFactory Stream<DynamicTest> automaticPopupFollowsTheSharedRoster() {
        return reminders(4);
    }

    @TestFactory Stream<DynamicTest> smallRoomReminders() { return reminders(3); }

    Stream<DynamicTest> reminders(int max) {
        return IntStream.rangeClosed(2, max).mapToObj(seats -> DynamicTest.dynamicTest(seats + " seats", () -> {
            var battle = activeBattle(seats);
            ShipAPI ally = ally();
            assertTrue(CoopCombatAllySurvival.suppressReminder(engine(ally), AUTHORITY, battle,
                    ship -> REPLICA), "a surviving committed replica counts for the authority");
            assertTrue(CoopCombatAllySurvival.suppressReminder(engine(ally), REPLICA, battle,
                    ship -> AUTHORITY), "the authority is a committed ally even though it is not in the guest list");

            var enemy = api(ShipAPI.class, Map.of("getOwner", 1, "isAlive", true));
            var hulk = api(ShipAPI.class, Map.of("isAlive", true, "isHulk", true));
            var escapePod = api(ShipAPI.class, Map.of("isAlive", true, "isShuttlePod", true));
            var drone = api(ShipAPI.class, Map.of("isAlive", true, "isDrone", true));
            var fighter = api(ShipAPI.class, Map.of("isAlive", true, "isFighter", true));
            var wiped = engine(enemy, hulk, escapePod, drone, fighter);
            assertTrue(CoopCombatAllySurvival.suppressReminder(wiped, AUTHORITY, battle, NO_REMOTE_OWNER));
            assertTrue(CoopCombatAllySurvival.suppressReminder(wiped, REPLICA, battle, NO_REMOTE_OWNER));

            var localVessel = api(ShipAPI.class, Map.of("isAlive", true));
            assertFalse(CoopCombatAllySurvival.suppressReminder(engine(localVessel, ally), AUTHORITY, battle,
                    ship -> ship == ally ? REPLICA : ""), "the native mode stays active while a local ship survives");
            assertFalse(CoopCombatAllySurvival.suppressReminder(engine(ally), AUTHORITY, battle,
                    NO_REMOTE_OWNER), "a native NPC ally does not grant spectator protection");
            assertFalse(CoopCombatAllySurvival.suppressReminder(engine(ally), AUTHORITY, battle,
                    ship -> "declined"), "a declined peer does not grant spectator protection");
            assertFalse(CoopCombatAllySurvival.suppressReminder(wiped, "lobby-peer", battle, NO_REMOTE_OWNER));

            battle.apply(RETURN_BEGIN, AUTHORITY, "LOSS", 6L);
            assertFalse(CoopCombatAllySurvival.suppressReminder(wiped, REPLICA, battle, NO_REMOTE_OWNER));
        }));
    }

    @Test void soloAndResolvedNativeCombatKeepTheirOwnUI() {
        assertFalse(CoopCombatAllySurvival.suppressReminder(engine(), AUTHORITY, activeBattle(1), NO_REMOTE_OWNER));
        assertFalse(CoopCombatAllySurvival.suppressReminder(engine(), AUTHORITY, null, NO_REMOTE_OWNER));
        var resolved = api(CombatEngineAPI.class, Map.of("getShips", List.of(), "isCombatOver", true));
        assertFalse(CoopCombatAllySurvival.suppressReminder(resolved, AUTHORITY, activeBattle(2), NO_REMOTE_OWNER));
    }
}
