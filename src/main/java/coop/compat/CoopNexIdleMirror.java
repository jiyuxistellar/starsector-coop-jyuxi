package coop.compat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.util.CoopLog;
import java.util.Iterator;

/** The D selector accepts a nearby fleet with a null AI order before it checks
 * FLEET_IGNORES_OTHER_FLEETS. Supply an inert, targetless order only for the
 * synchronous native selection. Nothing changes in an already assembled battle. */
final class CoopNexIdleMirror {
    private CoopNexIdleMirror() {}

    static void initialize(String delegate, Runnable init) {
        if (CoopNexerelinCompat.classifyDialogPluginName(delegate)
                != CoopNexerelinCompat.DialogKind.NEXERELIN_FLEET_INTERACTION) {
            init.run();
            return;
        }
        select(CoopGuestMirrorHandle.allCurrent().values().iterator(), init);
    }

    private static void select(Iterator<CampaignFleetAPI> mirrors, Runnable init) {
        while (mirrors.hasNext()) {
            var fleet = mirrors.next();
            var memory = fleet.getMemoryWithoutUpdate();
            if (fleet.getBattle() != null || memory == null
                    || !memory.getBoolean(CoopMirrorTags.PLAYER_MIRROR_TAG)
                    || !memory.getBoolean(MemFlags.FLEET_IGNORES_OTHER_FLEETS)) continue;
            var ai = fleet.getAI();
            if (ai == null || ai.getCurrentAssignment() != null || !ai.getAssignmentsCopy().isEmpty()) continue;

            // No campaign tick runs between add and remove. Never clear a real
            // order that the dialog or another mod might install in the interim.
            ai.addAssignment(FleetAssignment.HOLD, null, 0.01f, null);
            var temporary = ai.getCurrentAssignment();
            try {
                if (temporary == null || temporary.getAssignment() != FleetAssignment.HOLD) {
                    CoopLog.warn(CoopNexIdleMirror.class, "Coop idle mirror hold unavailable fleet=" + fleet.getId());
                } else {
                    CoopLog.info(CoopNexIdleMirror.class, "Coop idle mirror excluded from D auto-join fleet=" + fleet.getId());
                }
                select(mirrors, init);
            } finally {
                if (temporary != null && temporary.getAssignment() == FleetAssignment.HOLD
                        && ai.getAssignmentsCopy().stream().anyMatch(x -> x == temporary)) {
                    ai.removeAssignment(temporary);
                }
            }
            return;
        }
        init.run();
    }
}
