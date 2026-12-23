package coop.career;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NexFragmentsFieldTest {
    @Test void failedTechnicalAttemptLocksOnlyTheOriginalMissionAndPreservesOldSavedMenus() {
        for (String actor : List.of("A", "B", "C")) {
            String id = "fragments-room." + java.util.UUID.randomUUID() + ".proof";
            var scene = new NexFragmentsSupport.Scene("system", 20, 20);
            var check = new CareerTransfers.Effect(id, actor, NexFragmentsSupport.CHECK, "TECH", scene.wire(), 1);
            var stamp = new CareerTransfers(new HashMap<>(), "host");
            stamp.queue(check);
            for (String other : List.of("H", "A", "B", "C")) if (!other.equals(actor))
                stamp.acknowledge(other, id, NexFragmentsSupport.TECH_FAILED);
            assertEquals("PENDING", stamp.status(id));
            stamp.acknowledge(actor, id, NexFragmentsSupport.TECH_FAILED);
            assertEquals(NexFragmentsSupport.TECH_FAILED, stamp.status(id));

            var fromOldSave = NexFragmentsField.Control.read("[\"" + actor + "\",1,0,{}]");
            assertFalse(fromOldSave.failedTech());
            var failed = new NexFragmentsField.Control(actor, true, false, null, true);
            var choices = new java.util.ArrayList<CareerBoard.Choice>();
            NexFragmentsField.controlChoices(NexFragmentsField.Control.read(failed.wire()), choices);
            assertEquals(List.of("THREAT", "EVAC"), choices.stream().map(CareerBoard.Choice::id).toList());
        }
    }

    @Test void aConfirmedSalvageHandoffAllowsDifferentBattleAndReturnSeats() {
        var seats = List.of("H", "A", "B", "C");
        for (String fighter : seats) for (String salvager : seats) {
            if (fighter.equals(salvager)) {
                assertFalse(NexFragmentsField.mayRecover(salvager, fighter, salvager, false, 1, 100, 30));
            } else {
                assertTrue(NexFragmentsField.mayRecover(salvager, fighter, salvager, true, 0, 100, 30));
                assertFalse(NexFragmentsField.mayRecover(salvager, fighter, null, false, 70, 99, 30));
                assertTrue(NexFragmentsField.mayRecover(salvager, fighter, null, false, 70, 100, 30));
                assertFalse(NexFragmentsField.mayRecover(salvager, fighter, null, true, 70, 100, 30));
            }
        }
    }

    @Test void theOriginalMissionFleetNeedsASettledVictoryFromTheActualInitiatingSeat() {
        var save=new HashMap<String,Object>();
        var seats=Set.of("H","A","B","C");
        for (String owner:List.of("H","A","B","C")) {
            var round=CoopEncounterRounds.seal(save,"round-"+owner,"",owner,owner,seats,Set.of("attacker-"+owner,"unrelated"));
            var target="attacker-"+owner;
            assertNull(CoopEncounterRounds.confirmDefeat(save,round.id(),"not-authority",target,10));
            assertFalse(NexFragmentsField.settledVictory(save,owner,target));
            assertNotNull(CoopEncounterRounds.confirmDefeat(save,round.id(),owner,target,10));
            assertFalse(NexFragmentsField.settledVictory(save,owner,target));
            assertNotNull(CoopEncounterRounds.settleDefeatReturn(save,round.id(),owner,target));
            assertTrue(NexFragmentsField.settledVictory(save,owner,target));
            assertFalse(NexFragmentsField.settledVictory(save,owner,"unrelated"));
            for (String observer:seats)
                if (!observer.equals(owner)) assertFalse(NexFragmentsField.settledVictory(save,observer,target));
        }
    }
}
