package coop.combat;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopRosterIsolationTest {
    @Test void badRecipientUpdateCannotReplaceThreeLiveRoutes() {
        try (var rig = new CoopD11DYSyncTest.Rig(3)) {
            var original = List.of(rig.server.state("p0"),rig.server.state("p1"),rig.server.state("p2"));
            var update = new LinkedHashMap<String,String>();
            for (String p : List.of("new","p0","p1","p2")) update.put(p,"changed");
            assertThrows(IllegalArgumentException.class,() -> rig.server.recipients(update,111));
            for(int i=0;i<3;i++) assertSame(original.get(i),rig.server.state("p"+i));
            assertNull(rig.server.state("new"));
        }
    }

    @Test void authorityIsNeverARemoteSyncRecipient() {
        try (var rig = new CoopD11DYSyncTest.Rig(3)) {
            assertThrows(IllegalArgumentException.class,() -> rig.server.recipients(Map.of("host","bad"),111));
            assertTrue(rig.server.readyForInput("p0","lease0"));
        }
    }

    @Test void delegatedRosterDoesNotAdmitAnExtraLease() {
        assertThrows(IllegalArgumentException.class,() -> new CoopDelegatedBattleCoordinator.Binding(
                "battle","A",Set.of("A","B"),Map.of("A","l1","B","l2","C","l3"),"t","e","s","p"));
    }

    @Test void repeatedGuestCannotStandForAnotherParticipant() {
        assertThrows(IllegalArgumentException.class,() -> new CoopBattleTransition(
                "session","transition","battle","H",List.of("A","A","C"),0L));
    }
}
