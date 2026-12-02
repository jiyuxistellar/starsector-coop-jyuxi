package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class CoopEncounterContextSafetyTest {

    @Test
    void liveColocatedFleetsWithNoBattleAreAccepted() {
        LocationAPI location = location();
        CampaignFleetAPI player = fleet(location, false, null, false);
        CampaignFleetAPI target = fleet(location, false, null, false);
        SectorAPI sector = sector(player);

        assertEquals("", CoopBattleBridge.engagementContextBlockReason(sector, player, target));
    }

    @Test
    void targetThatMovedToAnotherLocationIsRejected() {
        CampaignFleetAPI player = fleet(location(), false, null, false);
        CampaignFleetAPI target = fleet(location(), false, null, false);

        String reason = CoopBattleBridge.engagementContextBlockReason(sector(player), player, target);

        assertNotNull(reason);
        assertFalse(reason.isEmpty());
    }

    @Test
    void alreadyAttachedTargetBattleIsRejected() {
        LocationAPI location = location();
        BattleAPI battle = (BattleAPI) Proxy.newProxyInstance(BattleAPI.class.getClassLoader(),
                new Class<?>[]{BattleAPI.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
        CampaignFleetAPI player = fleet(location, false, null, false);
        CampaignFleetAPI target = fleet(location, false, battle, false);

        String reason = CoopBattleBridge.engagementContextBlockReason(sector(player), player, target);

        assertNotNull(reason);
        assertFalse(reason.isEmpty());
    }

    @Test
    void engineStateReadFailureIsRejectedInsteadOfStartingBattleBlindly() {
        CampaignFleetAPI player = fleet(location(), false, null, true);
        CampaignFleetAPI target = fleet(location(), false, null, false);

        String reason = CoopBattleBridge.engagementContextBlockReason(sector(player), player, target);

        assertNotNull(reason);
        assertFalse(reason.isEmpty());
    }

    private static SectorAPI sector(CampaignFleetAPI player) {
        return (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getPlayerFleet" -> player;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static CampaignFleetAPI fleet(LocationAPI location, boolean hyperspaceTransition,
                                          BattleAPI battle, boolean failRead) {
        return (CampaignFleetAPI) Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                new Class<?>[]{CampaignFleetAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getContainingLocation" -> {
                        if (failRead) throw new IllegalStateException("simulated unavailable fleet context");
                        yield location;
                    }
                    case "isInHyperspaceTransition" -> hyperspaceTransition;
                    case "getBattle" -> battle;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static LocationAPI location() {
        return (LocationAPI) Proxy.newProxyInstance(LocationAPI.class.getClassLoader(),
                new Class<?>[]{LocationAPI.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
