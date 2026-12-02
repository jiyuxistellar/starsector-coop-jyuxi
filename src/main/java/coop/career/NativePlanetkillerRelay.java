package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.RecoverAPlanetkiller;

import java.util.Comparator;
import java.util.Set;

/** Actor-authorized stock Tri-Tachyon route to the shared Nexus coordinates. */
final class NativePlanetkillerRelay {
    static final String REF = "$pk_ref";
    static final String ACTION_PREFIX = "PK_TT_RELAY:";
    static final String COORDINATES = "$pk_nexusDataGained";
    private static final String NEXUS_KEY = "$core_pkNexus";
    private static final Set<String> NATIVE_INPUT = Set.of("pk_hack", "pk_hackStory", "pk_hackStoryEnd");

    private NativePlanetkillerRelay() { }

    static boolean isNativeInput(String option) {
        return option != null && NATIVE_INPUT.contains(option);
    }

    static String action(SectorEntityToken relay) {
        return ACTION_PREFIX + CareerBoard.hash(relay.getId());
    }

    static SectorEntityToken available(SectorAPI sector, RecoverAPlanetkiller mission, String faction,
                                       CampaignFleetAPI actor) {
        if (!Factions.TRITACHYON.equals(faction) || actor == null || !actor.isAlive()
                || mission.getCurrentStage() != RecoverAPlanetkiller.Stage.GO_TO_NEXUS
                || mission.isEnding() || mission.isEnded()) return null;
        var global = sector.getMemoryWithoutUpdate();
        if (global == null || global.get(REF) != mission || !global.getBoolean("$pk_inProgress")
                || global.getBoolean(COORDINATES) || global.getBoolean("$pk_recovered")) return null;
        if (!(sector.getPersistentData().get(NEXUS_KEY) instanceof CampaignFleetAPI nexus) || !nexus.isAlive())
            return null;
        var system = nexus.getStarSystem();
        if (system == null || nexus.getContainingLocation() != system || actor.getContainingLocation() != system
                || system.getId() == null || !system.getId().equals(global.getString(NEXUS_KEY))) return null;
        boolean exactNexus = mission.getData(RecoverAPlanetkiller.Stage.GO_TO_NEXUS).important.stream()
                .anyMatch(role -> role.entity == nexus && "$pk_nexus".equals(role.flag));
        if (!exactNexus) return null;

        return system.getEntitiesWithTag(Tags.COMM_RELAY).stream()
                .filter(relay -> relay.getId() != null && !relay.getId().isBlank() && relay.isAlive()
                        && relay.getMemoryWithoutUpdate() != null
                        && !relay.getMemoryWithoutUpdate().getBoolean(MemFlags.OBJECTIVE_NON_FUNCTIONAL)
                        && NativeCareerMissions.near(actor, relay))
                .min(Comparator.comparing(SectorEntityToken::getId)).orElse(null);
    }

    static boolean contact(SectorAPI sector, RecoverAPlanetkiller mission, String faction,
                           CampaignFleetAPI actor, String option) {
        var relay = available(sector, mission, faction, actor);
        if (relay == null || !action(relay).equals(option)) return false;
        sector.getMemoryWithoutUpdate().set(COORDINATES, true);
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == RecoverAPlanetkiller.Stage.RECOVER_PK
                && sector.getMemoryWithoutUpdate().getBoolean(COORDINATES);
    }
}
