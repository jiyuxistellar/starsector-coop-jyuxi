package coop.career;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.handshake.CoopChecksum.sha256Text;

/** Direct timer checks supplement the unchanged TCP fault probes. */
class DebrisOfferRetryTest {
    final DebrisOfferRecoveryTest run=new DebrisOfferRecoveryTest();
    final DebrisVisitReservations orders=new DebrisVisitReservations();
    final DebrisHostJournalTest f=run.f;
    String id;
    static class Faults extends LinkedHashMap<String,String> {
        int reads,drops;
        public String get(Object key) {
            if (reads>0 && containsKey(key)) { reads--; throw new IllegalStateException("read interrupted"); }
            return super.get(key);
        }
        public String put(String key,String raw) {
            if (drops>0 && raw.contains("ABORTED")) { drops--; return null; }
            return super.put(key,raw);
        }
    }
    final Faults rows=new Faults();
    @BeforeEach void start() throws Exception {
        run.open();
        run.interrupt(true);
        id=run.ticket.id();
        rows.putAll(run.rows);
        f.host.put("coop.career.debrisOperations.v1",rows);
        f.journal=new DebrisHostJournal(f.host,run.ticket.campaign(),run.ticket.branch());
        assertSame(rows,CareerBoard.table(f.host,"debrisOperations"));
    }
    @AfterEach void close() throws Exception { run.close(); }
    void arm(long elapsed) {
        orders.recover(f.host,run.ticket,run.request,run.lease,run.at+elapsed);
    }
    void tick(long elapsed) { orders.tick(f.host,run.at+elapsed); }
    @Test void interruptedRecoveryKeepsFirstDeadline() {
        rows.reads=1;
        arm(0);
        assertEquals(0,rows.reads);
        arm(14000);
        tick(15000);
        assertEquals(BEFORE,f.journal.inspect(run.ticket));
        tick(15001);
        run.assertAborted();
    }
    @Test void stalePriorDoesNotLoseInterruptedCandidate() {
        orders.created("A",UUID.randomUUID().toString(),run.lease,run.at-1);
        rows.reads=2;
        arm(0);
        tick(15000);
        assertEquals(0,rows.reads);
        assertEquals(BEFORE,f.journal.inspect(run.ticket));
        tick(15001);
        run.assertAborted();
    }
    @Test void coldReadThenTwoDroppedCancelsRetryWithoutAnotherRequest() {
        rows.reads=1;
        rows.drops=2;
        tick(0);
        assertEquals(0,rows.reads);
        for (int n=1;n<=2;n++){
            tick(n);
            assertEquals(2-n,rows.drops);
            assertEquals(BEFORE,f.journal.inspect(run.ticket));
        }
        tick(3);
        run.assertAborted();
    }
    @ParameterizedTest @ValueSource(strings={"original","copy","paired","request","replacement"})
    void retryRechecksEvidence(String change) {
        arm(0);
        rows.drops=1;
        tick(15001);
        assertEquals(0,rows.drops);
        assertEquals(BEFORE,f.journal.inspect(run.ticket));
        switch(change) {
            case "original" -> f.proofs().put(id,"uncertain");
            case "copy" -> CareerBoard.table(f.host,"debrisResultCopies").put(id,"uncertain");
            case "paired" -> replace(rows,id,"paired","GUEST");
            case "request" -> {
                replace(rows,id,"visitDigest","a".repeat(64));
                replace(CareerBoard.table(f.host,DebrisFirstVisit.TABLE),"A","request","a".repeat(64));
            }
            case "replacement" -> {
                String replacement=UUID.randomUUID().toString();
                var ticket=new DebrisHostJournal.Ticket(run.ticket.campaign(),run.ticket.branch(),"A",
                        run.ticket.location(),run.ticket.field(),replacement);
                rows.put(replacement,rows.get(id));
                replace(rows,replacement,"ticket",ticket.binding());
                var visits=CareerBoard.table(f.host,DebrisFirstVisit.TABLE);
                replace(visits,"A","id",replacement);
                replace(visits,"A","ticket",ticket.binding());
            }
        }
        var before=Map.copyOf(rows);
        tick(16000);
        tick(78200);
        assertEquals(before,rows);
        assertEquals(1000f,f.a.hold.resources());
    }
    static void replace(Map<String,String> table,String key,String field,String value) {
        var row=new LinkedHashMap<>(coop.save.CoopDebrisFence.checked(table.get(key)));
        row.put(field,value);
        table.put(key,json(Map.of("data",row,"hash",sha256Text(json(row)))));
    }
}
