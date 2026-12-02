package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;

import java.util.EnumSet;

/** The native campaign dialog can outlive the guest's authenticated battle lease. */
final class CoopReturnedGuestPursuit {
    private static final EnumSet<OptionId> PURSUIT = EnumSet.of(
            OptionId.PURSUE, OptionId.AUTORESOLVE_PURSUE, OptionId.FORCE_ENGAGE, OptionId.HARRY_PURSUE);
    private record Return(String round, InteractionDialogAPI dialog, CampaignFleetAPI target, BattleAPI battle) {
        boolean matches(InteractionDialogAPI current, BattleAPI currentBattle) {
            return current != null && current.getInteractionTarget() == target
                    && (currentBattle == battle || current == dialog && currentBattle == null);
        }
    }
    private Return returned;
    private Return expired;

    void won(String round, InteractionDialogAPI dialog, BattleAPI battle) {
        if (round == null || round.isBlank() || battle == null || dialog == null
                || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI target)) return;
        if (expired != null && expired.round.equals(round)) return;
        returned = new Return(round, dialog, target, battle);
    }

    String expire() {
        if (returned == null) return "";
        expired = returned;
        returned = null;
        return expired.round;
    }

    boolean expired() { return expired != null; }

    boolean hasReturn() { return returned != null || expired != null; }

    boolean matchesEncounter(InteractionDialogAPI dialog, BattleAPI battle) {
        return (returned != null && returned.matches(dialog, battle))
                || (expired != null && expired.matches(dialog, battle));
    }

    boolean blocks(InteractionDialogAPI current, BattleAPI battle, Object choice) {
        return choice instanceof OptionId id && PURSUIT.contains(id)
                && expired != null && expired.matches(current, battle);
    }

    boolean removeExpiredOptions(InteractionDialogAPI current, BattleAPI battle) {
        if (expired == null || !expired.matches(current, battle)) return false;
        var panel = current.getOptionPanel();
        if (panel == null) return false;
        boolean changed = false;
        for (OptionId id : PURSUIT) {
            if (panel.hasOption(id)) {
                panel.removeOption(id);
                changed = true;
            }
        }
        return changed;
    }

    void clear() { returned = null; expired = null; }
}
