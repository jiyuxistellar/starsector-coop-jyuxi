package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class Coop275CoordinationFailureTest {
    static final class Menu implements InteractionDialogPlugin {
        int calls;
        public void init(InteractionDialogAPI d) { }
        public void optionSelected(String text, Object data) { calls++; }
        public void optionMousedOver(String text, Object data) { }
        public void advance(float amount) { }
        public void backFromEngagement(EngagementResultAPI result) { }
        public Object getContext() { return null; }
        public Map<String, MemoryAPI> getMemoryMap() { return Map.of(); }
    }
    @Test void linkedCoordinationExceptionDoesNotStartParallelNativeBattleAndCanRetry() {
        var fail = new AtomicBoolean(true); var menu = new Menu();
        var wrapper = new CoopFleetInteractionDialogWrapper(menu, new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
            public boolean onEngage(InteractionDialogAPI d, String id, Object option, String plugin) {
                if (fail.get()) throw new IllegalStateException("native optional hook unavailable"); return true;
            }
            public boolean requiresBattleCoordination(InteractionDialogAPI d) { return true; }
        });
        wrapper.optionSelected("交战", OptionId.ENGAGE); assertEquals(0, menu.calls);
        fail.set(false); wrapper.optionSelected("交战", OptionId.ENGAGE); assertEquals(1, menu.calls);
    }
    @Test void failedDeferGuardHoldsTheOptionUntilRealGateCancelsIt() {
        var menu = new Menu();
        var wrapper = new CoopFleetInteractionDialogWrapper(menu, new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
            public boolean onEngage(InteractionDialogAPI d, String id, Object o, String p) { return true; }
            public boolean requiresBattleCoordination(InteractionDialogAPI d) { return true; }
            public boolean shouldDeferNativeEngage(InteractionDialogAPI d, String id, Object o, String p) { throw new IllegalStateException("gate unavailable"); }
            public CoopFleetInteractionDialogWrapper.DeferredEngageState deferredEngageState(InteractionDialogAPI d, String id, Object o, String p) { return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED; }
        });
        wrapper.optionSelected("交战", OptionId.ENGAGE); assertTrue(wrapper.hasDeferredEngage()); assertEquals(0, menu.calls);
        wrapper.advance(.01f); assertFalse(wrapper.hasDeferredEngage()); assertEquals(0, menu.calls);
    }
    @Test void failedStaleGuardCannotAuthorizeUncoordinatedCombat() {
        var menu = new Menu();
        var wrapper = new CoopFleetInteractionDialogWrapper(menu, new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
            public boolean onEngage(InteractionDialogAPI d, String id, Object o, String p) { return false; }
            public boolean requiresBattleCoordination(InteractionDialogAPI d) { return true; }
            public boolean shouldBlockNativeEngage(InteractionDialogAPI d, String id, Object o, String p) { throw new IllegalStateException("stale guard unavailable"); }
        });
        wrapper.optionSelected("交战", OptionId.ENGAGE); assertEquals(0, menu.calls);
    }
    @Test void ordinaryNonCoopHookFailureRetainsNativePlay() {
        var menu = new Menu();
        var wrapper = new CoopFleetInteractionDialogWrapper(menu, (d, id, o, p) -> { throw new IllegalStateException("non-coop optional observer"); });
        wrapper.optionSelected("交战", OptionId.ENGAGE); assertEquals(1, menu.calls);
    }
}
