package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopReturnedGuestPursuitTest {
    private final CampaignFleetAPI target = api(CampaignFleetAPI.class, (method,args) -> null);
    private final BattleAPI battle = api(BattleAPI.class, (method,args) -> null);
    private final CoopReturnedGuestPursuit state = new CoopReturnedGuestPursuit();
    private final EnumSet<OptionId> options = EnumSet.of(OptionId.PURSUE, OptionId.AUTORESOLVE_PURSUE,
            OptionId.FORCE_ENGAGE, OptionId.HARRY_PURSUE, OptionId.LET_THEM_GO, OptionId.RECOVERY_SELECT);
    private final OptionPanelAPI panel = api(OptionPanelAPI.class, (method,args) -> switch (method) {
        case "hasOption" -> options.contains(args[0]);
        case "removeOption" -> options.remove(args[0]);
        default -> null;
    });
    private InteractionDialogAPI dialog(CampaignFleetAPI fleet) {
        return api(InteractionDialogAPI.class, (method,args) -> switch (method) {
            case "getInteractionTarget" -> fleet;
            case "getOptionPanel" -> panel;
            default -> null;
        });
    }

    @Test void aResumableVictoryRetainsEveryOriginalChoice() {
        var dialog = dialog(target);
        state.won("round-one", dialog, battle);
        state.removeExpiredOptions(dialog, battle);
        assertEquals(6, options.size());
        assertFalse(state.blocks(dialog,battle,OptionId.PURSUE));
    }

    @Test void expiredAuthorityCannotReinviteFromTheReturnedPageOrRepeatTheStockCallback() {
        var original = dialog(target);
        state.won("round-one", original, battle);
        assertEquals("round-one",state.expire());
        state.won("round-one", original, battle);
        assertEquals("",state.expire());
        var rewrapped = dialog(target);
        assertTrue(state.blocks(rewrapped,battle,OptionId.PURSUE));
        assertTrue(state.blocks(original,null,OptionId.FORCE_ENGAGE));
        assertFalse(state.blocks(rewrapped,battle,OptionId.LET_THEM_GO));
        state.removeExpiredOptions(rewrapped,battle);
        state.removeExpiredOptions(rewrapped,battle);
        assertEquals(EnumSet.of(OptionId.LET_THEM_GO,OptionId.RECOVERY_SELECT),options);
    }

    @Test void anotherTargetOrFreshEncounterWithTheSameFleetKeepsItsNativeOptions() {
        var original = dialog(target);
        state.won("round-one",original,battle);
        state.expire();
        var otherBattle = api(BattleAPI.class,(m,a)->null);
        var otherTarget = dialog(api(CampaignFleetAPI.class,(m,a)->null));
        state.removeExpiredOptions(original,otherBattle);
        state.removeExpiredOptions(otherTarget,battle);
        assertFalse(state.blocks(original,otherBattle,OptionId.PURSUE));
        assertFalse(state.blocks(otherTarget,battle,OptionId.PURSUE));
        assertEquals(6,options.size());
        state.clear();
        state.removeExpiredOptions(original,battle);
        assertEquals(6,options.size());
    }
}
