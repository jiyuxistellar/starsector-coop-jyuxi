package coop.session;

import coop.net.CoopNetService;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FourSeatAdmissionTest {
    @Test void hostAndThreeDistinctGuestsAreAdmittedAndAnExistingSeatCanReconnect(){
        var table=new CoopSessionState().peerRegistry();
        assertEquals(3,table.capacity());
        assertEquals(3,new CoopNetService(4).peerCapacity());
        for(String guest:List.of("A","B","C")) assertTrue(table.register(new CoopPlayerInfo(guest,guest)));
        assertFalse(table.canRegister("D"));
        assertFalse(table.register(new CoopPlayerInfo("D","D")));
        assertTrue(table.canRegister("B"));
        assertTrue(table.register(new CoopPlayerInfo("B","B-reconnected")));
        assertTrue(table.find("A").isPresent());assertTrue(table.find("C").isPresent());
    }
}
