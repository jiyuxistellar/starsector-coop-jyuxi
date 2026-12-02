package coop.combat;

import coop.combat.CoopBattleTransition.Phase;

/** When the room may release a replica without applying a battle result. */
enum CoopDelegatedExit {
    WITHDRAWAL,
    AUTHORITY_EXPIRED;

    boolean allows(Phase phase, boolean committedParticipant) {
        if (this == WITHDRAWAL) return !committedParticipant;
        if (committedParticipant) return phase == Phase.ACTIVE;
        return !phase.hasReturnMenu();
    }
}
