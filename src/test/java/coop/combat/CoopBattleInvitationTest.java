package coop.combat;

import coop.net.CoopMessages;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static coop.combat.CoopBattleInvitation.Origin.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopBattleInvitationTest {
    private static CoopBattleInvitation offer(String reason, String authority, String participant,
                                              String initiator, List<String> targets) {
        var data = new CoopMessages.BattleTransitionData("next", "next-battle",
                CoopMessages.BattleTransitionAction.OFFER, reason, "pirates", "system", String.join(",", targets));
        return new CoopBattleInvitation(data, authority, participant, initiator, "", targets);
    }

    @Test void onlyTheInitiatingGuestsOwnUnexpiredAttackCanSkipThePrompt() {
        var targets = new ArrayList<>(List.of("station", "wing"));
        var mine = offer("", "host", "guest", "guest", targets);
        targets.clear();
        assertTrue(mine.answersLocalAttack("wing", 0, 60000));
        assertTrue(mine.answersLocalAttack("station", 59999, 60000));
        assertFalse(mine.answersLocalAttack("station", 60000, 60000));
        assertFalse(mine.answersLocalAttack("station", -1, 60000));
        assertFalse(mine.answersLocalAttack("different", 0, 60000));
        assertFalse(offer("", "host", "guest", "host", mine.targets()).answersLocalAttack("station", 5, 60000));
    }

    @Test void oldOffersWithoutAnInitiatorBelongToTheAuthority() {
        var legacy = offer("", "host", "guest", "", List.of("pirates"));
        assertEquals("host", legacy.initiator());
        assertFalse(legacy.answersLocalAttack("pirates", 0, 60000));
        assertEquals(NEW_ENCOUNTER, legacy.origin(null, List.of()));
    }

    @Test void pursuitNeedsTheSameClosedRoundAuthorityParticipantAndAtLeastOneTarget() {
        var prior = new CoopBattleTransition("session", "entry", "first", "host", "guest", 0);
        var pursuit = offer("pursuit:first", "host", "guest", "host", List.of("old-wing","new-target"));
        var previousTargets = List.of("old-wing");
        assertEquals(INVALID_PURSUIT, pursuit.origin(null, previousTargets));
        prior.apply(OFFER, "host", "", 1); prior.apply(ACCEPT, "guest", "", 2);
        prior.apply(START, "host", "", 3); prior.apply(SCENE_READY, "guest", "", 4);
        prior.apply(COMMIT, "host", "", 5); prior.apply(RETURN_BEGIN, "host", "WIN", 6);
        prior.apply(RETURN_READY, "guest", "", 7);
        assertEquals(INVALID_PURSUIT, pursuit.origin(prior, previousTargets));
        prior.apply(RETURN_COMMIT, "host", "", 8);
        assertEquals(INHERITED_PURSUIT, pursuit.origin(prior, previousTargets));
        assertEquals(INVALID_PURSUIT, pursuit.origin(prior, List.of("other-fleet")));
        assertEquals(INVALID_PURSUIT, offer("pursuit:other", "host","guest","host",previousTargets).origin(prior, previousTargets));
        assertEquals(INVALID_PURSUIT, offer("pursuit:first", "other","guest","host",previousTargets).origin(prior, previousTargets));
        assertEquals(INVALID_PURSUIT, offer("pursuit:first", "host","spectator","host",previousTargets).origin(prior, previousTargets));
    }
}
