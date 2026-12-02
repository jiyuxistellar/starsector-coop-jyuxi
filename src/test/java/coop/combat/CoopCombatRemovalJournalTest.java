package coop.combat;

import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopCombatRemovalJournalTest {
    static class Fixture {
        boolean alive=true,unreadable,retreating;List<ShipAPI> ships=new ArrayList<>();
        ShipAPI ship=CoopCombatEngineReplicaTest.api(ShipAPI.class,(m,a)->switch(m) {
            case "getFleetMemberId","getId"->"stable";case "isAlive"->alive;case "isRetreating"->retreating;default->null;
        });
        CombatEngineAPI engine=CoopCombatEngineReplicaTest.api(CombatEngineAPI.class,(m,a)->switch(m) {
            case "getShips"->{if(unreadable)throw new IllegalStateException("injected missing engine roster");yield ships;}
            case "getMissiles","getProjectiles"->List.of();default->null;
        });
        CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();
        CoopCombatAuthorityFrame frame(long tick) { return capture.capture(engine,"s","b","host",tick,s->null); }
        Fixture(){ships.add(ship);capture.setRemovalRecipients(Set.of("guest"));}
    }
    @Test void wingMembersSharingFleetMemberIdRemainSeparateEntities() {
        Fixture f=new Fixture();f.ships.clear();
        for (String id : List.of("fighter-one","fighter-two")) f.ships.add(CoopCombatEngineReplicaTest.api(ShipAPI.class,
                (m,a)->switch(m) {case "getFleetMemberId"->"same-wing";case "getId"->id;
                    case "isAlive","isFighter"->true;default->null;}));
        var frame=f.frame(1);assertEquals(2,frame.entities().size());
        assertNotEquals(frame.entities().get(0).entityId(),frame.entities().get(1).entityId());
        assertTrue(frame.entities().stream().allMatch(e->e.ownerPlayerId().isEmpty()));
    }
    @Test void repeatsExplicitDestructionUntilTheCorrectParticipantAcknowledgesItsExactTick() {
        Fixture f=new Fixture();f.frame(1);f.alive=false;f.ships.clear();
        var removal=f.frame(2).removals().get(0);assertTrue(removal.destroyed());
        assertFalse(f.capture.acknowledgeRemoval(removal.entityId(),2,"intruder"));
        assertFalse(f.capture.acknowledgeRemoval(removal.entityId(),1,"guest"));
        assertEquals(List.of(removal),f.frame(3).removals());
        assertTrue(f.capture.acknowledgeRemoval(removal.entityId(),2,"guest"));
        assertTrue(f.frame(4).removals().isEmpty());assertEquals(0,f.capture.pendingRemovalCount());
    }
    @Test void unreadableRosterDoesNotTurnEveryShipIntoADestructionAndRetreatIsSeparate() {
        Fixture f=new Fixture();f.frame(1);f.unreadable=true;
        assertThrows(IllegalStateException.class,()->f.frame(2));assertEquals(0,f.capture.pendingRemovalCount());
        f.unreadable=false;f.ships.clear();assertTrue(f.frame(3).removals().isEmpty(),"unconfirmed omission is not a permanent retirement");f.retreating=true;var removal=f.frame(4).removals().get(0);
        assertFalse(removal.destroyed(),"alive object leaving the engine is a removal/retreat, not a kill");
    }
    @Test void destroyedHulkDoesNotCreateAnotherTombstoneAfterAckAndLaterDisappearance() {
        Fixture f=new Fixture();f.frame(1);f.alive=false;var removal=f.frame(2).removals().get(0);
        assertTrue(f.capture.acknowledgeRemoval(removal.entityId(),2,"guest"));
        f.ships.clear();assertTrue(f.frame(3).removals().isEmpty());
    }
}
