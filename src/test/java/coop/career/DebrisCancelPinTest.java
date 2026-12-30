package coop.career;

import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.save.CoopGuestSnapshotStore;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static coop.career.DebrisHostJournal.Step.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisCancelPinTest {
    private static final String ROWS="coop.career.debrisOperations.v1", PINS="coop.career.debrisJournalPins.v1";
    final DebrisHostJournalTest f=new DebrisHostJournalTest();
    enum Cut { NORMAL, AFTER, BEFORE, DROP, SECOND_READ, READ_AFTER_THROW, REMOVE_LOST,
        OTHER_FIELD, OTHER_ROWS, OTHER_PINS, PROOF, COPY, ALTERED, AFTER_OTHER_FIELD, AFTER_OTHER_ROWS }
    @BeforeEach void open()throws Exception{
        CoopGuestSnapshotStore.clear();
        f.setUp();
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
    }
    @AfterEach void close(){
        CoopGuestSnapshotStore.clear();
        f.cleanUp();
    }

    @ParameterizedTest @EnumSource(Cut.class)
    void onlyRemoveTheVerifiedOperation(Cut cut){
        var id=f.ticket.id();
        var other=f.newTicket("B","debris").id();
        var field=f.world.field;
        var replacement=f.world.fields.get(1);
        assertNotSame(field,replacement);
        var interrupted=new IllegalStateException("write interrupted");
        var unreadable=new IllegalStateException("read interrupted");
        var pins=new LinkedHashMap<String,DebrisFieldTerrainPlugin>(){
            @Override public boolean remove(Object key,Object expected){
                if(cut==Cut.REMOVE_LOST)return true;
                return super.remove(key,expected);
            }
        };
        pins.put(id,field);
        pins.put(other,field);
        f.host.put(PINS,pins);
        var rows=new LinkedHashMap<String,String>(CareerBoard.table(f.host,"debrisOperations")){
            boolean written;
            int reads;
            @Override public String get(Object key){
                if(written && id.equals(key)){
                    reads++;
                    if(cut==Cut.SECOND_READ && reads==2 || cut==Cut.READ_AFTER_THROW && reads==1)throw unreadable;
                }
                return super.get(key);
            }
            @Override public String put(String key,String value){
                if(!id.equals(key) || !value.contains("ABORTED"))return super.put(key,value);
                if(cut==Cut.BEFORE)throw interrupted;
                if(cut==Cut.DROP)return null;
                var old=super.put(key,cut==Cut.ALTERED?value+" ":value);
                written=true;
                switch(cut){
                    case OTHER_FIELD, AFTER_OTHER_FIELD -> pins.put(key,replacement);
                    case OTHER_ROWS, AFTER_OTHER_ROWS -> f.host.put(ROWS,new LinkedHashMap<>(this));
                    case OTHER_PINS -> f.host.put(PINS,new LinkedHashMap<>(pins));
                    case PROOF -> CareerBoard.table(f.host,"debrisNativeResults").put(id,"conflicting proof");
                    case COPY -> CareerBoard.table(f.host,"debrisResultCopies").put(id,"conflicting copy");
                    default -> {}
                }
                if(cut==Cut.AFTER || cut==Cut.READ_AFTER_THROW || cut==Cut.AFTER_OTHER_FIELD
                        || cut==Cut.AFTER_OTHER_ROWS)throw interrupted;
                return old;
            }
        };
        f.host.put(ROWS,rows);
        var journal=new DebrisHostJournal(f.host,"campaign","branch-1");
        assertEquals(BEFORE,journal.inspect(f.ticket));
        if(cut==Cut.NORMAL)assertEquals(ABORTED,journal.cancel(f.ticket));
        else {
            var ex=assertThrows(IllegalStateException.class,()->journal.cancel(f.ticket));
            if(cut==Cut.AFTER || cut==Cut.BEFORE || cut==Cut.READ_AFTER_THROW
                    || cut==Cut.AFTER_OTHER_FIELD || cut==Cut.AFTER_OTHER_ROWS)assertSame(interrupted,ex);
            if(cut==Cut.READ_AFTER_THROW)assertArrayEquals(new Throwable[]{unreadable},ex.getSuppressed());
            if(cut==Cut.SECOND_READ)assertSame(unreadable,ex);
        }
        var current=(Map<?,?>)f.host.get(PINS);
        assertSame(field,current.get(other));
        assertSame(field,pins.get(other));
        if(cut==Cut.NORMAL || cut==Cut.AFTER){
            assertFalse(current.containsKey(id));
            assertEquals(ABORTED,journal.inspect(f.ticket));
            assertEquals(ABORTED,journal.cancel(f.ticket));
        }else{
            var expected=cut==Cut.OTHER_FIELD || cut==Cut.AFTER_OTHER_FIELD?replacement:field;
            assertSame(expected,current.get(id));
            assertSame(expected,pins.get(id));
        }
        assertEquals(1000f,f.a.hold.resources());
        assertEquals(0,f.rolls.get());
        if(cut==Cut.PROOF)assertEquals("conflicting proof",f.proofs().get(id));
        if(cut==Cut.COPY)assertEquals("conflicting copy",CareerBoard.table(f.host,"debrisResultCopies").get(id));
    }
}
