package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import java.util.List;
import java.util.function.Function;

record NativeAcademyProjectChoices(SectorAPI sector, String host, AcademyBairdFlow baird,
                                  Function<String, CampaignFleetAPI> actorFleet, AcademyKallichoreMissionActions kallichore,
                                  ZigguratInvestigation investigation, ZigguratDebrief debrief) {
    void add(Card row, String player, IntelInfoPlugin intel, InteractionDialogAPI dialog, List<Choice> opts) {
        if (host.equals(player) || !row.owner().isEmpty() && !player.equals(row.owner())) return;
        opts.addAll(baird.choices(row.id(), intel, player, actorFleet.apply(player)));
        if (intel instanceof GAKallichore mission) kallichore.addChoices(row, player, mission, actorFleet.apply(player), opts);
        if (intel instanceof GAProjectZiggurat mission) addZiggurat(row, mission, player, actorFleet.apply(player), dialog, opts);
    }

    private void addZiggurat(Card row, GAProjectZiggurat mission, String player, CampaignFleetAPI fleet,
                             InteractionDialogAPI dialog, List<Choice> opts) {
        opts.addAll(investigation.choices(row.id(), mission, player, fleet));
        if (player.equals(row.owner()) && debrief.available(row.id(), mission, player, fleet))
            opts.add(new Choice(ZigguratDebrief.REPORT, ZigguratDebrief.LABEL));
        if (CoopZigguratEncounter.canScan(sector, mission, fleet)) {
            opts.add(new Choice(CoopZigguratEncounter.SCAN, "扫描黑站的未知舰船"));
        }
        var offers = CoopZigguratBlackmail.guestOffers(sector, mission, row.id(), player, fleet, investigation.docked());
        if (!offers.isEmpty()) {
            for (var offer : offers) opts.add(offer.option());
        } else {
            var offer = CoopZigguratBlackmail.available(sector, mission, row.id(), fleet, dialog);
            if (offer != null) opts.add(offer.option());
        }
    }
}
