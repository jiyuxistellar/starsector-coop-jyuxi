package coop.career;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NexPersonalDebtTest {
    @Test void onlyASettledWinForTheOwnersExactCollectorClearsTheDebt() {
        var save = new HashMap<String,Object>();
        var target = "original-collector";
        for (var seat : List.of("H","A","B","C")) {
            String battle = "pursuit-"+seat;
            CoopEncounterRounds.seal(save,battle,"",seat,seat,Set.of(seat),List.of(target));
            long time = "C".equals(seat) ? 120 : 90;
            assertNotNull(CoopEncounterRounds.confirmDefeat(save,battle,seat,target,time));
            assertFalse(NexPersonalDebt.won(save,target,seat,100));
            assertNotNull(CoopEncounterRounds.settleDefeatReturn(save,battle,seat,target));
        }
        assertTrue(NexPersonalDebt.won(save,target,"C",100));
        for (var other : List.of("H","A","B")) assertFalse(NexPersonalDebt.won(save,target,other,100));
        assertFalse(NexPersonalDebt.won(save,"other-collector","C",100));
        assertFalse(NexPersonalDebt.won(save,target,"C",130));
    }

    @Test void theStoryPointAndDebtReleaseCannotBeExchanged() {
        String prefix = "nex-debt.88888888-1888-4888-8888-888888888888.";
        assertTrue(NexPersonalDebt.valid(prefix+"story","","",-1));
        assertFalse(NexPersonalDebt.valid(prefix+"story","","",1));
        assertFalse(NexPersonalDebt.valid(prefix+"settle","","",1));
        assertTrue(NexPersonalDebt.valid(prefix+"settle","system","original-collector",1));
    }
}
