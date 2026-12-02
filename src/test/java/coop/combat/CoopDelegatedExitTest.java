package coop.combat;

import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopDelegatedExit.*;
import static coop.combat.CoopBattleTransition.Phase.*;
import coop.combat.CoopBattleTransition.Phase;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

class CoopDelegatedExitTest {
    @Test void hostCanOnlyWithdrawAnUncommittedReplica() {
        for (Phase phase : Phase.values()) {
            assertTrue(WITHDRAWAL.allows(phase, false), phase.name());
            assertFalse(WITHDRAWAL.allows(phase, true), phase.name());
        }
    }

    @Test void expiredAuthorityCanReleaseACommittedReplicaOnlyDuringActiveCombat() {
        for (Phase phase : Phase.values()) {
            assertEquals(phase == ACTIVE, AUTHORITY_EXPIRED.allows(phase, true), phase.name());
        }
    }

    @Test void expiryCannotReopenASettledOrReturningRoundForAnUncommittedReplica() {
        var protectedPhases = EnumSet.of(RETURNING, RETURN_READY, CLOSED);
        for (Phase phase : Phase.values()) {
            assertEquals(!protectedPhases.contains(phase), AUTHORITY_EXPIRED.allows(phase, false), phase.name());
        }
    }
}
