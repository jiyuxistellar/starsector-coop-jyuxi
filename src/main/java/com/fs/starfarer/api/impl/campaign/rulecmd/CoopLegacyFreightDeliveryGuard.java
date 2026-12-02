package com.fs.starfarer.api.impl.campaign.rulecmd;

import java.util.List;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.DeliveryMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import coop.career.NativeLegacyFreight;

/** Keep stock dockside settlement available for all freight except a sealed co-op shipment. */
public final class CoopLegacyFreightDeliveryGuard extends DeliveryMission {
    @Override
    protected boolean checkCompletion() {
        var shipments = shipments();
        if (shipments.stream().noneMatch(this::reserved)) return super.checkCompletion();
        return shipments.stream().anyMatch(this::conventional);
    }

    @Override
    protected void completeMissions() {
        var shipments = shipments();
        if (shipments.stream().noneMatch(this::reserved)) {
            super.completeMissions();
            return;
        }
        var eligible = shipments.stream().filter(this::conventional).toList();
        if (!eligible.isEmpty()) {
            text.addPara("You contact the relevant parties and drop off the cargo at the agreed-upon dockside locations.");
            for (var mission : eligible) {
                // Several contracts may consume the same commodity in this dialog.
                if (mission.hasEnough()) mission.performDelivery(dialog);
            }
        }
        options.clearOptions();
        options.addOption("Continue", MarketCMD.DEBT_RESULT_CONTINUE);
    }

    private List<DeliveryMissionIntel> shipments() {
        return Global.getSector().getIntelManager().getIntel(DeliveryMissionIntel.class).stream()
                .map(DeliveryMissionIntel.class::cast)
                .filter(mission -> mission.getEvent() != null && mission.getEvent().getDestination() == market).toList();
    }

    private boolean reserved(DeliveryMissionIntel mission) {
        return NativeLegacyFreight.blocksStock(Global.getSector(), mission);
    }

    private boolean conventional(DeliveryMissionIntel mission) {
        return mission.isAccepted() && !mission.isEnding() && !reserved(mission) && mission.hasEnough();
    }
}
