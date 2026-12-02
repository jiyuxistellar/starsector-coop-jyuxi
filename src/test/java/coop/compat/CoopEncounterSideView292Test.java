package coop.compat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic weak-key clearing between GC reference clearing and queue processing. */
class CoopEncounterSideView292Test {
    @SuppressWarnings("unchecked")
    static Map<BattleAPI, Object> cache() throws Exception {
        Field field = CoopEncounterSideView.class.getDeclaredField("remembered");
        field.setAccessible(true);
        return (Map<BattleAPI, Object>) field.get(null);
    }

    static BattleAPI battle(CampaignFleetAPI player, CampaignFleetAPI enemy) {
        return api(BattleAPI.class, (method, args) -> switch (method) {
            case "getPlayerSideSnapshot", "getPlayerSide", "getSnapshotSideOne", "getSideOne" -> List.of(player);
            case "getNonPlayerSideSnapshot", "getNonPlayerSide", "getSnapshotSideTwo", "getSideTwo" -> List.of(enemy);
            default -> null;
        });
    }

    @Test void clearedWeakKeysCannotPreventRememberingTheNextNativeBattle() throws Exception {
        Map<BattleAPI, Object> cache = cache();
        synchronized (cache) {
            var previous = new IdentityHashMap<>(cache);
            try {
                cache.clear();
                var player = api(CampaignFleetAPI.class, (method, args) -> null);
                var enemy = api(CampaignFleetAPI.class, (method, args) -> null);
                var strongBattles = new ArrayList<BattleAPI>();
                for (int i = 0; i < 8; i++) {
                    BattleAPI battle = battle(player, enemy);
                    strongBattles.add(battle);
                    CoopEncounterSideView.remember(battle);
                }
                assertEquals(8, cache.size());
                Field delegate = cache.getClass().getDeclaredField("m");
                delegate.setAccessible(true);
                Object weakMap = delegate.get(cache);
                assertInstanceOf(WeakHashMap.class, weakMap);
                Field table = WeakHashMap.class.getDeclaredField("table");
                table.setAccessible(true);
                int cleared = 0;
                for (Object entry : (Object[]) table.get(weakMap)) {
                    Object cursor = entry;
                    while (cursor != null) {
                        ((Reference<?>) cursor).clear();
                        cleared++;
                        Field next = cursor.getClass().getDeclaredField("next");
                        next.setAccessible(true);
                        cursor = next.get(cursor);
                    }
                }
                assertEquals(8, cleared);
                // Reference.clear() does not enqueue. WeakHashMap.size still sees the old
                // entries while its iterator cannot return any live key.
                assertEquals(8, cache.size());
                assertFalse(cache.keySet().iterator().hasNext());
                BattleAPI next = battle(player, enemy);
                assertDoesNotThrow(() -> CoopEncounterSideView.remember(next));
                assertTrue(cache.containsKey(next));
                var view = CoopEncounterSideView.view(next);
                assertEquals(List.of(player), view.getPlayerSideSnapshot());
                assertEquals(List.of(enemy), view.getNonPlayerSideSnapshot());
                assertEquals(8, strongBattles.size());
            } finally {
                cache.clear();
                cache.putAll(previous);
            }
        }
    }

    @Test void liveHistoryRemainsBoundedAndTheNewestBattleRetainsBothSides() throws Exception {
        Map<BattleAPI, Object> cache = cache();
        synchronized (cache) {
            var previous = new IdentityHashMap<>(cache);
            try {
                cache.clear();
                var player = api(CampaignFleetAPI.class, (method, args) -> null);
                var enemy = api(CampaignFleetAPI.class, (method, args) -> null);
                var strongBattles = new ArrayList<BattleAPI>();
                for (int i = 0; i < 9; i++) {
                    BattleAPI next = battle(player, enemy);
                    strongBattles.add(next);
                    CoopEncounterSideView.remember(next);
                    assertTrue(cache.size() <= 8);
                    assertTrue(cache.containsKey(next));
                }
                assertEquals(8, cache.size());
                var newest = CoopEncounterSideView.view(strongBattles.get(8));
                assertEquals(List.of(player), newest.getPlayerSideSnapshot());
                assertEquals(List.of(enemy), newest.getNonPlayerSideSnapshot());
            } finally {
                cache.clear();
                cache.putAll(previous);
            }
        }
    }
}
