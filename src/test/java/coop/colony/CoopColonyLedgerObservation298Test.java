package coop.colony;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** ANALYSIS ONLY: root adds Ledger.observe(Event); no production changes or execution here. */
class CoopColonyLedgerObservation298Test {
    static CoopColonySync.Event founded(String id,String planet){
        return new CoopColonySync.Event(id,CoopColonySync.Kind.FOUNDED,planet,"market_"+planet,
                "guest",planet,"player",3,false,"FULL",false,List.of(),List.of(),List.of(),List.of());
    }
    @Test void historicalObservationDoesNotConsumeTheReloadedNativeCounterAndRepeatedBaselineUpdatesLatestKind(){
        var ledger=new CoopColonySync.Ledger();
        ledger.observe(founded("guest:1","old-planet")); // Historical authoritative STATE after load.
        assertTrue(ledger.isApplied("guest:1"));assertEquals(1,ledger.size());
        var reloadedNative=founded("guest:1","new-planet"); // Native capture counter restarts.
        assertTrue(ledger.apply(reloadedNative),"observed historical ids are diagnostics, not this session's native replay gate");
        assertFalse(ledger.apply(reloadedNative),"a duplicate genuinely applied native event is still rejected");
        assertEquals(CoopColonySync.Kind.FOUNDED,ledger.latestKind("old-planet"));
        assertEquals(CoopColonySync.Kind.FOUNDED,ledger.latestKind("new-planet"));
        assertEquals(1,ledger.size(),"diagnostic size is the union of ids, not double-counted sets");

        var baseline=founded("baseline:old-planet","old-planet");
        ledger.observe(baseline);
        ledger.observe(CoopColonySync.Event.abandoned("native-loss:old-planet","host","old-planet","market_old-planet"));
        assertEquals(CoopColonySync.Kind.ABANDONED,ledger.latestKind("old-planet"));
        ledger.observe(baseline); // Same baseline id after a real authoritative H native rebuild.
        assertEquals(CoopColonySync.Kind.FOUNDED,ledger.latestKind("old-planet"),"an authoritative observation updates latest kind even when its baseline id repeats");
        assertEquals(3,ledger.size());
        ledger.clear();assertEquals(0,ledger.size());assertNull(ledger.latestKind("old-planet"));assertFalse(ledger.isApplied("guest:1"));
    }
}
