package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.compat.CoopNexCommandLedger;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopZigguratRecoveryTest {
    @Test
    void pendingRecoveryIsScopedToOneOwnerAndOneConfirmedRoundAcrossReloads() {
        Map<String, Object> save = new HashMap<>();
        var sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPersistentData" -> save;
                    case "getAllLocations" -> java.util.List.of();
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                });
        var transfers = new CareerTransfers(save, "save");
        var assets = new CareerEntitlements(save, transfers, null);
        String target = "stock-z";
        CoopEncounterRounds.seal(save, "round", "", "A", "A", Set.of("A", "B"), Set.of(target));
        CoopEncounterRounds.confirmDefeat(save, "round", "A", target, 10);
        CoopEncounterRounds.confirmCasualties(save, "round", "A", target, 10, Set.of("boss-member"));
        CareerBoard.table(save, "zigguratVictories").put(target, CoopNexCommandLedger.json(
                Map.of("round", "round", "owner", "A", "member", "boss-member", "wreck", "stock-wreck",
                        "nativeRecovery", 1)));
        CoopZigguratRecovery.offer(sector, assets, (owner, member) -> false, id -> true);
        assertTrue(assets.cards("A").isEmpty());

        // Grace expiry can release the target before return completes. The earlier exact defeat is durable.
        CoopZigguratRecovery.offer(sector, assets, (owner, member) -> false, id -> false);
        CoopZigguratRecovery.offer(sector, assets, (owner, member) -> false, id -> false);
        assertEquals(1, assets.cards("A").size());
        assertTrue(assets.cards("B").isEmpty());
        var card = assets.cards("A").get(0);
        assets.execute("A", card, "CLAIM");
        var effect = transfers.pending("A").get(0);
        assertEquals(CoopZigguratRecovery.memberId(target), effect.item());
        assertTrue(transfers.pending("B").isEmpty());

        var resumed = new CareerEntitlements(save, new CareerTransfers(save, "save"), null);
        CoopZigguratRecovery.offer(sector, resumed, (owner, member) -> false, id -> false);
        assertEquals(1, resumed.cards("A").size());
        assertTrue(resumed.cards("A").get(0).choices().isEmpty());

        CoopZigguratRecovery.offer(sector, resumed,
                (owner, member) -> "A".equals(owner) && effect.item().equals(member), id -> false);
        assertTrue(transfers.pending("A").isEmpty());
        assertEquals("已处理", resumed.cards("A").get(0).state());
    }

    @Test
    void effectRequiresTheSameStableNativeRecoveryIdentity() {
        String target = "stock-z";
        String member = CoopZigguratRecovery.memberId(target);
        assertNotEquals(member, CoopZigguratRecovery.memberId("different-target"));
        assertDoesNotThrow(() -> new CareerTransfers.Effect("item", "A", "ZIGGURAT", member, target, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new CareerTransfers.Effect("item", "A", "ZIGGURAT", member, "different-target", 1));
        assertThrows(IllegalArgumentException.class,
                () -> new CareerTransfers.Effect("item", "A", "ZIGGURAT", member, target, 2));
    }
}
