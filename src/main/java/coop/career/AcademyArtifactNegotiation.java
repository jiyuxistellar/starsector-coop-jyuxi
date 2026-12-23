package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;

/** Original pirate and scavenger alternatives on the Academy's derelict mission. */
final class AcademyArtifactNegotiation {
    static final String KANTA = "gaDA_kantaSentMe";
    static final String SCAVENGER = "gaDA_scavBluff";
    static final String BLUFF_COUNT = "ACADEMY_ARTIFACT_KANTA_BLUFF";
    static final String NATIVE_CONTACT = "COOP_GADA_CONTACT";
    private static final VarHandle PIRATE_LOW = price("piratePaymentLow");
    private static final VarHandle SCAVENGER_HIGH = price("scavPaymentHigh");

    record Quote(String option, String text, int credits) { }

    private AcademyArtifactNegotiation() {}

    private static VarHandle price(String name) {
        try {
            return MethodHandles.privateLookupIn(GADerelictArtifact.class, MethodHandles.lookup())
                    .findVarHandle(GADerelictArtifact.class, name, int.class);
        } catch (ReflectiveOperationException incompatible) {
            return null;
        }
    }

    static List<Quote> quotes(GADerelictArtifact mission, CampaignFleetAPI target, CampaignFleetAPI actor) {
        if (target == null || actor == null || target == actor) return List.of();
        boolean pirate = mission.getCurrentStage() == GADerelictArtifact.Stage.GET_IT_FROM_PIRATES;
        if (!pirate && mission.getCurrentStage() != GADerelictArtifact.Stage.GET_IT_FROM_SCAVENGER) return List.of();
        var choices = new ArrayList<Quote>();
        choices.add(pirate ? new Quote("KANTA", "用 1 故事点冒称坎塔派来取物", 0)
                : new Quote("BLUFF", "用 1 故事点说服拾荒者交出物件", 0));
        CampaignFleetAIAPI ai = target.getAI();
        if (ai == null || target.getBattle() != null || actor.getBattle() != null) return choices;
        var response = ai.pickEncounterOption(null, actor, true);
        if (response == null) return choices;
        boolean weaker = switch (response) {
            case DISENGAGE, HOLD_VS_STRONGER -> true;
            default -> false;
        };
        if (weaker) {
            choices.add(new Quote("SURRENDER", "以本人舰队的优势要求免费交出物件", 0));
            if (pirate && PIRATE_LOW != null) {
                int amount = (int) PIRATE_LOW.get(mission);
                if (amount > 0 && amount <= 100_000_000)
                    choices.add(new Quote("COUNTER", "按海盗退让后的报价取回物件", amount));
            }
        } else if (!pirate && SCAVENGER_HIGH != null) {
            int amount = (int) SCAVENGER_HIGH.get(mission);
            if (amount > 0 && amount <= 100_000_000 && target.getCommander() != null)
                choices.add(new Quote("STANDOFF", "按拾荒者在威胁下提出的报价付费，承担个人关系损失", amount));
        }
        return choices;
    }

    static String story(String action) {
        if (action.endsWith(".KANTA")) return KANTA;
        if (action.endsWith(".BLUFF")) return SCAVENGER;
        return "";
    }

    static boolean validCount(String id, String item, String data, int quantity) {
        return quantity == 1 && item.isEmpty() && data.isEmpty() && id.matches("[a-f0-9-]{36}\\.kantaBluff");
    }
}
