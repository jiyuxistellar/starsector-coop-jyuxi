package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;

import java.lang.invoke.VarHandle;

/** Identifies the original Academy report that doubles the quoted reward. */
public final class AcademyOutpostReward {
    private static final VarHandle VARIATION = NativeIndependentStory.field(GAOutpost.class, "variation", GAOutpost.Variation.class);

    private AcademyOutpostReward() { }

    static GAOutpost.Variation variation(GAOutpost mission) {
        return VARIATION == null || mission.getClass() != GAOutpost.class ? null : (GAOutpost.Variation) VARIATION.get(mission);
    }

    public static boolean doublesOnReturn(GAOutpost mission) {
        return variation(mission) == GAOutpost.Variation.ROGUE_AI;
    }
}
