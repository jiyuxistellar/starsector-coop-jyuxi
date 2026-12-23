package coop.net;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopSaveReceiptsTest {
    private final CoopSaveReceipts h=new CoopSaveReceipts("room","r",Map.of(
        "A",new CoopSaveExchange.Seat("l1",1,0),"B",new CoopSaveExchange.Seat("l2",2,0)));
    private final String a=CoopSaveExchange.binding("r","A","l1"), b=CoopSaveExchange.binding("r","B","l2");
    @Test void refusalIsTerminalEvenIfAnotherSeatSucceededAndOldSuccessArrives(){
        h.sent(1);
        assertTrue(h.record("room","r",1,"B",b,"deferred"));
        assertTrue(h.record("room","r",1,"A",a,"saved"));
        assertFalse(h.complete());
        assertTrue(h.record("room","r",1,"B",b,"abandoned"));
        assertFalse(h.record("room","r",1,"B",b,"saved"));
        assertFalse(h.complete());
    }
    @Test void onlyAllCurrentSeatsCount(){
        h.sent(2);
        assertFalse(h.record("room","r",2,"A",b,"saved"));
        assertFalse(h.record("room","old",2,"B",b,"saved"));
        assertFalse(h.record("room","r",1,"B",b,"saved"));
        assertFalse(h.record("other","r",2,"B",b,"saved"));
        assertFalse(h.record("room","r",2,"B",b,"unknown"));
        assertTrue(h.record("room","r",2,"B",b,"saved"));
        assertFalse(h.complete());
        assertTrue(h.record("room","r",2,"A",a,"saved"));
        assertTrue(h.complete());
        assertFalse(h.record("room","r",2,"A",a,"saved"));
    }
}
