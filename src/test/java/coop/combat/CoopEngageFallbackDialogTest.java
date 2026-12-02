package coop.combat;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression coverage for the fail-closed encounter-dialog path. */
class CoopEngageFallbackDialogTest {

    @Test void fallbackWaitsForHostChoiceAndDoesNotDuplicateRequests() {
        Fixture f=new Fixture();var engage=new AtomicInteger();var requests=new AtomicInteger();var plugin=f.plugin(engage,new AtomicInteger(),new AtomicInteger());
        var gate=new AtomicReference<>(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING);
        plugin.setConsentGate(d->requests.incrementAndGet(),d->gate.get(),()->{});plugin.init(f.dialog);
        plugin.optionSelected("engage",CoopEngageFallbackDialog.OPTION_ENGAGE);plugin.optionSelected("engage",CoopEngageFallbackDialog.OPTION_ENGAGE);
        plugin.advance(.1f);assertEquals(1,requests.get());assertEquals(0,engage.get());
        gate.set(coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY);plugin.advance(.1f);plugin.advance(.1f);assertEquals(1,engage.get());
    }
    @Test void fallbackDeclineCancelsPendingConsentWithoutStartingCombat() {
        Fixture f=new Fixture();var engage=new AtomicInteger();var cancel=new AtomicInteger();var plugin=f.plugin(engage,new AtomicInteger(),new AtomicInteger());
        plugin.setConsentGate(d->{},d->coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING,cancel::incrementAndGet);plugin.init(f.dialog);
        plugin.optionSelected("engage",CoopEngageFallbackDialog.OPTION_ENGAGE);plugin.optionSelected("leave",CoopEngageFallbackDialog.OPTION_DECLINE);plugin.advance(.1f);
        assertEquals(1,cancel.get());assertEquals(0,engage.get());
    }
    @Test void fallbackConsentFailureCannotStartAnIndependentBattle() {
        Fixture f=new Fixture();var engage=new AtomicInteger();var plugin=f.plugin(engage,new AtomicInteger(),new AtomicInteger());
        plugin.setConsentGate(d->{throw new IllegalStateException("broken gate");},d->coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.READY,()->{});plugin.init(f.dialog);
        plugin.optionSelected("engage",CoopEngageFallbackDialog.OPTION_ENGAGE);assertEquals(0,engage.get());
    }

    @Test
    void openingFallbackDoesNotStartCombatAndEscapeIsBoundToDecline() {
        Fixture f = new Fixture();
        AtomicInteger engageCalls = new AtomicInteger();
        AtomicInteger retryCalls = new AtomicInteger();
        AtomicInteger declineCalls = new AtomicInteger();
        CoopEngageFallbackDialog plugin = f.plugin(engageCalls, retryCalls, declineCalls);

        plugin.init(f.dialog);

        assertEquals(0, engageCalls.get(), "opening a fallback must never imply consent to fight");
        assertEquals(0, f.startBattleCalls.get());
        assertEquals(3, f.options.size());
        assertSame(CoopEngageFallbackDialog.OPTION_DECLINE, f.escapeAction.get(),
                "Escape must select a no-battle path");
        assertTrue(f.options.stream().anyMatch(o -> o.data() == CoopEngageFallbackDialog.OPTION_ENGAGE));
        assertTrue(f.options.stream().anyMatch(o -> o.data() == CoopEngageFallbackDialog.OPTION_RETRY));
        assertTrue(f.options.stream().anyMatch(o -> o.data() == CoopEngageFallbackDialog.OPTION_DECLINE));

        plugin.optionSelected(CoopEngageFallbackDialog.DECLINE_TEXT, CoopEngageFallbackDialog.OPTION_DECLINE);

        assertEquals(1, declineCalls.get());
        assertEquals(0, engageCalls.get());
        assertEquals(0, retryCalls.get());
        assertEquals(1, f.dismissCalls.get());
        assertEquals(0, f.startBattleCalls.get());
    }

    @Test
    void battleStartsOnlyAfterExplicitEngageSelection() {
        Fixture f = new Fixture();
        AtomicInteger engageCalls = new AtomicInteger();
        CoopEngageFallbackDialog plugin = new CoopEngageFallbackDialog("Raiders", dialog -> {
            engageCalls.incrementAndGet();
            dialog.startBattle(null);
        }, () -> { }, () -> { });
        plugin.init(f.dialog);

        assertEquals(0, f.startBattleCalls.get());
        plugin.optionSelected(CoopEngageFallbackDialog.ENGAGE_TEXT, CoopEngageFallbackDialog.OPTION_ENGAGE);

        assertEquals(1, engageCalls.get());
        assertEquals(1, f.startBattleCalls.get(), "the explicit engage callback owns the only startBattle call");
        assertFalse(f.escapeAction.get() == CoopEngageFallbackDialog.OPTION_RETRY);
    }

    @Test
    void retryOnlyCallsRetryCallbackAndNeverImplicitlyEngages() {
        Fixture f = new Fixture();
        AtomicInteger engageCalls = new AtomicInteger();
        AtomicInteger retryCalls = new AtomicInteger();
        AtomicInteger declineCalls = new AtomicInteger();
        CoopEngageFallbackDialog plugin = f.plugin(engageCalls, retryCalls, declineCalls);
        plugin.init(f.dialog);

        plugin.optionSelected(CoopEngageFallbackDialog.RETRY_TEXT, CoopEngageFallbackDialog.OPTION_RETRY);

        assertEquals(1, retryCalls.get());
        assertEquals(0, engageCalls.get());
        assertEquals(0, declineCalls.get());
        assertEquals(0, f.startBattleCalls.get());
        assertEquals(1, f.dismissCalls.get());
    }

    private record Option(String text, Object data) { }

    private static final class Fixture {
        final List<Option> options = new ArrayList<>();
        final AtomicInteger startBattleCalls = new AtomicInteger();
        final AtomicInteger dismissCalls = new AtomicInteger();
        final AtomicReference<Object> escapeAction = new AtomicReference<>();
        final OptionPanelAPI optionPanel = proxy(OptionPanelAPI.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "clearOptions" -> options.clear();
                case "addOption" -> options.add(new Option((String) args[0], args[1]));
                case "hasOptions" -> { return !options.isEmpty(); }
                default -> { }
            }
            return defaultValue(method.getReturnType());
        });
        final TextPanelAPI textPanel = proxy(TextPanelAPI.class, (proxy, method, args) ->
                defaultValue(method.getReturnType()));
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getOptionPanel" -> { return optionPanel; }
                case "getTextPanel" -> { return textPanel; }
                case "setOptionOnEscape" -> { escapeAction.set(args[1]); return null; }
                case "dismiss", "dismissAsCancel" -> { dismissCalls.incrementAndGet(); return null; }
                case "startBattle" -> { startBattleCalls.incrementAndGet(); return null; }
                default -> { }
            }
            return defaultValue(method.getReturnType());
        });

        CoopEngageFallbackDialog plugin(AtomicInteger engage, AtomicInteger retry, AtomicInteger decline) {
            return new CoopEngageFallbackDialog("Raiders", dialog -> {
                engage.incrementAndGet();
                dialog.startBattle(null);
            }, retry::incrementAndGet, decline::incrementAndGet);
        }

        private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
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
}
