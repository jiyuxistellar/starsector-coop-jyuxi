package coop.career;

import exerelin.campaign.intel.missions.remnant.RemnantDeadDropMission;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NexNativeDeadDropTest {
    @Test void originalRemnantContactIssuesTheDropToAAndOnlyBFinishesAfterHandoff() throws Exception {
        NativeDeadDropTest.finishDrop(RemnantDeadDropMission::new, "nex_ddroRem");
    }

    @Test void originalRemnantDropRefusesAnExpiredSavedCard() throws Exception {
        NativeDeadDropTest.rejectExpired(RemnantDeadDropMission::new, "nex_ddroRem");
    }

    @Test void theRewardPolicyRecognizesOnlyTheNativeRemnantDeadDropSpec() {
        String type = RemnantDeadDropMission.class.getName();
        assertTrue(coop.rewards.CoopMissionPolicy.acceptsSpec(type, "nex_ddroRem"));
        assertFalse(coop.rewards.CoopMissionPolicy.acceptsSpec(type, "ddro"));
        assertFalse(coop.rewards.CoopMissionPolicy.acceptsSpec("com.fs.starfarer.api.impl.campaign.missions.DeadDropMission", "nex_ddroRem"));
        assertFalse(coop.rewards.CoopMissionPolicy.sharesComponent(type, coop.rewards.CoopMissionPolicy.Component.PROGRESSION_ITEM));
    }
}
