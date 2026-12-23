package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant.Stage;

/** Mazalot decisions whose native rules change the shared Knight Errant mission. */
final class NativeKnightOptions {
    static final String MARKET = "mazalot";
    static final String REF = "$lke_ref";
    static final String CONTACT = "lke_mazFreebie3";
    static final String FOLLOW_LEAD = "lke_virensEndingOut1";
    static final String FOLLOW_RAID_LEAD = "lke_virensRaidJethroFree2b";
    static final String ESCORT = "lke_jethroLeave";
    static final String RELEASE = "lke_jethroDeadOut3c";
    static final String SUBSTITUTION = "lke_jethroDeadOut4";
    static final List<String> OPTIONS = List.of(CONTACT, FOLLOW_LEAD, FOLLOW_RAID_LEAD, ESCORT, RELEASE, SUBSTITUTION);

    private static final String VIRENS = "$lke_contactVirens";
    private static final String BORNANEW = "$lke_contactBornanew";
    private static final String ESCORTED = "$lke_foundBornanew";
    private static final String RELEASED = "$lke_foundBornanew2";

    private record Transition(Stage before, Stage after, String proof) {}

    private static final Transition LEAD = new Transition(Stage.CONTACT_VIRENS, Stage.CONTACT_BORNANEW, BORNANEW);
    private static final Map<String, Transition> TRANSITIONS = Map.of(
            CONTACT, new Transition(Stage.GO_TO_MAZALOT, Stage.CONTACT_VIRENS, "$lke_gotVirensContactFreebie"),
            FOLLOW_LEAD, LEAD,
            FOLLOW_RAID_LEAD, LEAD,
            ESCORT, new Transition(Stage.CONTACT_BORNANEW, Stage.RETURN_TO_GILEAD, ESCORTED),
            RELEASE, new Transition(Stage.CONTACT_BORNANEW, Stage.RETURN_TO_GILEAD2, RELEASED),
            SUBSTITUTION, new Transition(Stage.RETURN_TO_GILEAD2, Stage.RETURN_TO_GILEAD2, "$lke_helpedFakeBornanewDeath"));
    // Alternate native answers share the same stage. Some also increase the local player's ethos.
    // Block unauthorized native input for these answers without relaying their personal effects.
    private static final Set<String> ALTERNATIVE_INPUT = Set.of(
            "lke_mazalotPMquietly", "lke_mazQMTryYaribayA3b", "lke_mazalotAskBornanewPL2",
            "lke_mazBarAgentHelp1", "lke_mazBarAgentRespBribe4", "lke_mazBarAgentRespSiyavong4",
            "lke_virensRaidJethroFree2a", "lke_jethroDeadOut3a", "lke_jethroDeadOut3b");

    private NativeKnightOptions() { }

    static boolean isBranchInput(String option) {
        return option != null && (TRANSITIONS.containsKey(option) || ALTERNATIVE_INPUT.contains(option) || NativeKnightField.guards(option));
    }

    static boolean permits(LuddicKnightErrant mission, SectorAPI sector, SectorEntityToken target, String option) {
        var transition = TRANSITIONS.get(option);
        var global = sector.getMemoryWithoutUpdate();
        var economy = sector.getEconomy();
        var mazalot = economy == null ? null : economy.getMarket(MARKET);
        if (transition == null || global == null || target == null || mazalot == null || target.getMarket() != mazalot
                || global.get(REF) != mission || mission.isEnding() || mission.isEnded()
                || mission.getCurrentStage() != transition.before() || global.getBoolean(transition.proof())) return false;
        boolean escorted = global.getBoolean(ESCORTED);
        boolean released = global.getBoolean(RELEASED);
        return switch (option) {
            case CONTACT -> !global.getBoolean(VIRENS) && !global.getBoolean(BORNANEW);
            case FOLLOW_LEAD, FOLLOW_RAID_LEAD -> global.getBoolean(VIRENS) && !global.getBoolean(BORNANEW);
            case ESCORT, RELEASE -> global.getBoolean(BORNANEW) && !escorted && !released
                    && target.getActivePerson() != null && "bornanew".equals(target.getActivePerson().getId());
            case SUBSTITUTION -> released && !escorted;
            default -> false;
        };
    }

    static boolean verified(LuddicKnightErrant mission, MemoryAPI global, String option) {
        var transition = TRANSITIONS.get(option);
        if (transition == null || global == null || global.get(REF) != mission
                || mission.getCurrentStage() != transition.after() || !global.getBoolean(transition.proof())) return false;
        return switch (option) {
            case CONTACT -> global.getBoolean(VIRENS);
            case FOLLOW_LEAD, FOLLOW_RAID_LEAD -> !global.getBoolean(VIRENS);
            case ESCORT -> !global.getBoolean(RELEASED);
            case RELEASE, SUBSTITUTION -> !global.getBoolean(ESCORTED);
            default -> false;
        };
    }
}
