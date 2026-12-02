package coop.campaign;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopCampaignEventListenerTest {

    @Test
    void missingPrimaryWinnerDoesNotInventPlayerLoss() {
        OutcomeSink sink = new OutcomeSink();
        CoopCampaignEventListener listener = new CoopCampaignEventListener(sink.proxy());

        listener.reportBattleOccurred(null, battle(true, null, false, false));

        assertEquals(0, sink.calls.get(), "unknown winner must remain unknown, not become LOSS");
    }

    @Test
    void missingWinnerSideDoesNotInventPlayerLoss() {
        OutcomeSink sink = new OutcomeSink();
        CoopCampaignEventListener listener = new CoopCampaignEventListener(sink.proxy());
        CampaignFleetAPI winner = fleet();

        listener.reportBattleOccurred(winner, battle(true, null, false, false));

        assertEquals(0, sink.calls.get(), "empty or unavailable winner side must not be reported as LOSS");
    }

    @Test
    void throwingWinnerSideLookupLeavesOutcomeUnknown() {
        OutcomeSink sink = new OutcomeSink();
        CoopCampaignEventListener listener = new CoopCampaignEventListener(sink.proxy());
        CampaignFleetAPI winner = fleet();

        listener.reportBattleOccurred(winner, battle(true, winner, true, false));

        assertEquals(0, sink.calls.get(), "getSideFor failure is not evidence that the player lost");
    }

    @Test
    void knownWinnerSideReportsTheActualPlayerSideResult() {
        OutcomeSink sink = new OutcomeSink();
        CoopCampaignEventListener listener = new CoopCampaignEventListener(sink.proxy());
        CampaignFleetAPI winner = fleet();

        listener.reportBattleOccurred(winner, battle(true, winner, false, true));

        assertEquals(1, sink.calls.get());
        assertTrue(Boolean.TRUE.equals(sink.playerWon.get()));
    }

    @Test
    void nonPlayerBattleDoesNotPublishPlayerOutcome() {
        OutcomeSink sink = new OutcomeSink();
        CoopCampaignEventListener listener = new CoopCampaignEventListener(sink.proxy());

        listener.reportBattleOccurred(fleet(), battle(false, fleet(), false, true));

        assertEquals(0, sink.calls.get());
        assertFalse(Boolean.TRUE.equals(sink.playerWon.get()));
    }

    private static BattleAPI battle(boolean playerInvolved, CampaignFleetAPI winner,
                                    boolean throwOnSide, boolean winnerIsPlayerSide) {
        return (BattleAPI) Proxy.newProxyInstance(BattleAPI.class.getClassLoader(),
                new Class<?>[]{BattleAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "isPlayerInvolved" -> playerInvolved;
                    case "getSideFor" -> {
                        if (throwOnSide) throw new IllegalStateException("simulated removed fleet");
                        yield winner == null ? List.of() : List.of(winner);
                    }
                    case "isPlayerSide" -> winnerIsPlayerSide;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "battleProxy";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static CampaignFleetAPI fleet() {
        return (CampaignFleetAPI) Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                new Class<?>[]{CampaignFleetAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "fleetProxy";
                    default -> defaultValue(method.getReturnType());
                });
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

    private static final class OutcomeSink implements java.lang.reflect.InvocationHandler {
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<Boolean> playerWon = new AtomicReference<>();

        CoopCampaignEventListener.Sink proxy() {
            return (CoopCampaignEventListener.Sink) Proxy.newProxyInstance(
                    CoopCampaignEventListener.Sink.class.getClassLoader(),
                    new Class<?>[]{CoopCampaignEventListener.Sink.class}, this);
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            if ("onBattleOccurred".equals(method.getName())) {
                calls.incrementAndGet();
                playerWon.set((Boolean) args[0]);
                return null;
            }
            return defaultValue(method.getReturnType());
        }
    }
}
