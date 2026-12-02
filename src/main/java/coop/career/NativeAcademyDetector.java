package coop.career;

import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Skills;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddAbility;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

/** The RC8 Sebestyen briefing equips the captain accepting the actual gaDA commission. */
final class NativeAcademyDetector {
    static final String KIND = "ABILITY";
    static final String AWARD = "gaDA-detector";
    private static final String ABILITY = Abilities.GRAVITIC_SCAN;

    private NativeAcademyDetector() {}

    static boolean valid(String item, String payload, int quantity) {
        return ABILITY.equals(item) && payload.isEmpty() && quantity == 1;
    }

    static void reserve(SectorAPI sector, CareerEntitlements entitlements, BaseHubMission mission, String id,
                        String player, CampaignFleetAPI actor) {
        if (actor == null || mission.getClass() != GADerelictArtifact.class || !"gaDA".equals(mission.getMissionId())
                || sector.getMemoryWithoutUpdate().get("$gaDA_ref") != mission
                || mission.getCurrentStage() != GADerelictArtifact.Stage.GO_TO_DERELCIT) return;
        var stats = actor.getCommanderStats();
        if (stats == null || stats.getSkillLevel(Skills.SENSORS) >= 1f || actor.hasAbility(ABILITY)) return;
        entitlements.reserveAsset(id, AWARD, "塞贝斯蒂安的废船委托", "中微子探测器",
                player, KIND, ABILITY, "", 1, false);
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) {
            var receipt = CoopJson.parseObject(previous);
            return hash.equals(receipt.get("hash")) ? "APPLIED" : "REVIEW";
        }
        var character = sector.getCharacterData();
        if (character == null || character.getAbilities() == null) return "WAIT";
        if (!character.getAbilities().contains(ABILITY) && !fleet.hasAbility(ABILITY)) {
            var ui = sector.getUIData();
            if (ui == null || ui.getAbilitySlotsAPI() == null) return "WAIT";
            new AddAbility().execute(null, null, Misc.tokenize(ABILITY), Map.of());
            if (!character.getAbilities().contains(ABILITY)) return "WAIT";
        }
        // Knowledge from the Sensors skill satisfies the original briefing without making it permanent.
        receipts.put(effect.id(), CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}
