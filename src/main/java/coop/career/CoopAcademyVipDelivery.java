package coop.career;

import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;

/** RC8 VIP hand-in retains destination, native docking permission and personal cargo ownership. */
public final class CoopAcademyVipDelivery {
    static final String REFERENCE = "$gaVIP_ref";
    static final String CHOICE = "DELIVER_VIP";
    private static final String DESTINATION = "$gaVIP_target";
    private static final String DELIVERED = "$gaVIP_delivered";
    private static final String FAILED = "$gaVIP_failed";

    record Dock(String market, String mode) {}

    private CoopAcademyVipDelivery() {}

    static boolean validMode(String mode) {
        return "OPEN".equals(mode) || "SNEAK".equals(mode);
    }

    static Dock localDock(SectorAPI sector) {
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog == null || !(dialog.getPlugin() instanceof RuleBasedDialog)) return null;
        var there = dialog.getInteractionTarget();
        if (there == null || there.getMarket() == null || there.getMemoryWithoutUpdate() == null) return null;
        String market = there.getMarket().getId();
        var memory = sector.getMemoryWithoutUpdate();
        // The Academy has its own approved arrival dialog rather than the generic market trade mode.
        if (CoopKallichoreAction.ACADEMY_MARKET.equals(market)) {
            return there == sector.getEntityById(CoopKallichoreAction.ACADEMY) && there.getMarket().getPrimaryEntity() == there
                    && memory != null && !memory.getBoolean("$isInTutorial") ? new Dock(market, "OPEN") : null;
        }
        String mode = there.getMemoryWithoutUpdate().get("$tradeMode") instanceof String value ? value : "";
        return validMode(mode) && market != null && !market.isBlank() ? new Dock(market, mode) : null;
    }

    static MarketAPI destination(GADeliverVIP mission) {
        for (var row : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (DESTINATION.equals(row.flag) && row.market != null) return row.market;
        }
        return null;
    }

    static boolean carrying(SectorAPI sector, GADeliverVIP mission) {
        if (mission.getCurrentStage() != GADeliverVIP.Stage.DELIVER_VIP || mission.isEnded() || mission.isEnding()
                || mission.getElapsedInCurrentStage() > GADeliverVIP.MISSION_DAYS) return false;
        var memory = sector.getMemoryWithoutUpdate();
        var market = destination(mission);
        return memory.get(REFERENCE) == mission && !memory.getBoolean(DELIVERED) && !memory.getBoolean(FAILED)
                && market != null && market.isInEconomy()
                && market.getMemoryWithoutUpdate().getBoolean(DESTINATION);
    }

    static boolean deliver(SectorAPI sector, GADeliverVIP mission) {
        if (!carrying(sector, mission)) return false;
        var offerData = Global.getFactory().createMemory();
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, offerData));
        if (!(offerData.get("$gaVIP_VIP") instanceof PersonAPI person)
                || person.getFaction() == null || person.getFaction().getId() == null) return false;
        String faction = person.getFaction().getId();
        sector.getMemoryWithoutUpdate().set(DELIVERED, true);
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != GADeliverVIP.Stage.COMPLETED) {
            throw new IllegalStateException("The native VIP contract did not settle");
        }
        sector.adjustPlayerReputation(impact(0.05f), person);
        sector.adjustPlayerReputation(impact(0.01f), faction);
        return true;
    }

    private static RepActionEnvelope impact(float amount) {
        var impact = new CustomRepImpact();
        impact.limit = RepLevel.COOPERATIVE;
        impact.delta = amount;
        return new RepActionEnvelope(RepActions.CUSTOM, impact, null, null, true);
    }

    public static boolean blocksLocalCompletion(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        return CoopAcademyResearchAuthority.blocksLocalOperation(sector,
                sector.getMemoryWithoutUpdate().get(REFERENCE));
    }

    public static boolean blocksLocalSurrender(SectorAPI sector, InteractionDialogAPI dialog, String branch) {
        if (sector == null || dialog == null || branch == null) return true;
        String flag = switch (branch) {
            case "pirate" -> "$gaVIP_pirate";
            case "merc" -> "$gaVIP_merc";
            default -> null;
        };
        if (flag == null) return true;
        var memory = sector.getMemoryWithoutUpdate();
        var ui = sector.getCampaignUI();
        if (memory == null || memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                || ui == null || ui.getCurrentInteractionDialog() != dialog
                || !(memory.get(REFERENCE) instanceof GADeliverVIP mission) || !carrying(sector, mission)
                || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet) || !fleet.isAlive()
                || fleet.getMemoryWithoutUpdate() == null || !fleet.getMemoryWithoutUpdate().getBoolean(flag)) {
            return true;
        }
        // The native trigger records the spawned fleet on the mission. A matching flag alone does not identify the instance.
        if (mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important.stream()
                .noneMatch(row -> row.entity == fleet)) return true;

        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null) return false;
        var saved = sector.getPersistentData();
        if (!(saved.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String local) || local.isBlank()
                || !(saved.get(ResearchCustody.KEY) instanceof Map<?, ?> custody)
                || !(custody.get(id) instanceof String raw)) return true;
        try {
            var record = ResearchCustody.Entry.from(raw);
            // Escrow allows hand-in at the destination, while surrender spends the original holder's passenger.
            return !"DELIVER_VIP".equals(record.stage()) || !"HELD".equals(record.state())
                    || record.deliveryPending() || !local.equals(record.holder()) || !local.equals(record.executor());
        } catch (RuntimeException malformedCustody) {
            return true;
        }
    }
}
