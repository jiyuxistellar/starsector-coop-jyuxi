package coop.campaign;

import java.util.Map;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.util.Misc;

import coop.util.CoopLog;

/** The live native task that owns a bar option after the player opens its conversation. */
record CoopActiveBarOffer(InteractionDialogAPI dialog, RuleBasedInteractionDialogPluginImpl page,
        BarCMD bar, SectorEntityToken target, MarketAPI market, Map<String, MemoryAPI> memory,
        HubMissionBarEventWrapper wrapper, HubMission mission, PersonAPI giver,
        MemoryAPI personMemory, MemoryAPI targetMemory) {

    private static final String RETURN = "$BarCMD";

    static CoopActiveBarOffer capture(InteractionDialogAPI dialog, HubMissionBarEventWrapper wrapper) {
        try {
            if (dialog == null || !(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl page))
                return null;
            var target = dialog.getInteractionTarget();
            if (target == null || target instanceof CampaignFleetAPI) return null;
            var market = target.getMarket();
            var mission = wrapper.getMission();
            var memory = page.getMemoryMap();
            if (market == null || mission == null || memory == null) return null;
            var giver = mission.getPerson();
            var personMemory = memory.get(MemKeys.LOCAL);
            var targetMemory = memory.get(MemKeys.ENTITY);
            if (giver == null || personMemory == null || targetMemory == null
                    || !(targetMemory.get(RETURN) instanceof BarCMD bar)) return null;
            var offer = new CoopActiveBarOffer(dialog, page, bar, target, market, memory, wrapper, mission,
                    giver, personMemory, targetMemory);
            return offer.ownsTask(dialog) && bar.getWrapperFor(mission.getTriggerPrefix()) == wrapper ? offer : null;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    boolean ownsTask(InteractionDialogAPI current) {
        try {
            return current == dialog && dialog.getPlugin() == page && dialog.getInteractionTarget() == target
                    && target.getMarket() == market && wrapper.getShownAt() == market && wrapper.getMission() == mission
                    && page.getMemoryMap() == memory && bar.getMemoryMap() == memory
                    && target.getActivePerson() == giver && mission.getPerson() == giver
                    && memory.get(MemKeys.LOCAL) == personMemory && giver.getMemoryWithoutUpdate() == personMemory
                    && wrapper.getBarEventId().equals(personMemory.getString("$missionId"))
                    && memory.get(MemKeys.ENTITY) == targetMemory && target.getMemoryWithoutUpdate() == targetMemory
                    && targetMemory.get(RETURN) == bar;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    void returnToBar(InteractionDialogAPI current) {
        if (!ownsTask(current)) return;
        try {
            // The stock return clears stale choices and restores the market's scope.
            // The removed wrapper was already detached, so the stock abort pass cannot reach it.
            if (new BarCMD().execute(null, dialog, Misc.tokenize("returnFromEvent true"), memory))
                wrapper.abortMission();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopActiveBarOffer.class, "Could not return from a replaced bar offer", ex);
        }
    }
}
