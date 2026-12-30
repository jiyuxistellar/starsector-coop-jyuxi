package coop.career;

import coop.net.MissionTcpRoom312;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.handshake.CoopChecksum.sha256Text;
import static org.junit.jupiter.api.Assertions.*;

/** One interrupted operation write through the ordinary two-seat request channel. */
class DebrisOfferRecoveryTest {
    final DebrisVisitTcpTest v=new DebrisVisitTcpTest();
    final DebrisFirstVisitTest x=v.x;
    final DebrisNativeTcpTest t=v.t;
    final DebrisHostJournalTest f=v.f;
    MissionTcpRoom312.End a;
    Trap rows;
    DebrisHostJournal.Ticket ticket;
    long at;
    String request,lease,nonce;
    @BeforeEach void open() throws Exception { v.open(); }
    @AfterEach void close() throws Exception { v.close(); }

    static final class Trap extends LinkedHashMap<String,String> {
        boolean hit;
        final boolean after;
        Trap(Map<String,String> src,boolean after){ super(src);this.after=after; }
        @Override public String put(String k,String value){
            if (hit) return super.put(k,value);
            hit=true;
            if (after) super.put(k,value);
            throw new IllegalStateException("B16 injected afterWrite="+after);
        }
    }

    void interrupt(boolean after) throws Exception {
        a=v.start(2);
        rows=new Trap(CareerBoard.table(f.host,"debrisOperations"),after);
        f.host.put("coop.career.debrisOperations.v1",rows);
        at=t.room.now.get();
        assertEquals("REFUSED",x.request(a).get("state"));
        assertEquals(at,t.room.now.get());
        assertTrue(rows.hit);
        var visit=x.visit("A");
        request=(String)visit.get("request");
        nonce=(String)visit.get("nonce");
        lease=(String)x.frames(t.room.host,DebrisFirstVisit.ASK).get(0).get("lease");
        String branch=(String)f.host.get(DebrisHostRecovery.BRANCH);
        ticket=new DebrisHostJournal.Ticket("campaign",branch,"A",f.ticket.location(),f.ticket.field(),(String)visit.get("id"));
        f.journal=new DebrisHostJournal(f.host,"campaign",branch);
        assertEquals(after,rows.containsKey(ticket.id()));
        assertEquals(after,CoopDebrisFence.busy(f.host,"A"));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.proofs().isEmpty());
    }
    void sync(long elapsed) throws Exception {
        t.room.now.set(at+elapsed);
        t.sync(a,a.session.peerSessionId());
        var polls=new java.util.concurrent.atomic.AtomicInteger();
        t.waitFor(()->polls.incrementAndGet()>=50);
        System.out.println("B16 elapsed="+elapsed+" step="+f.journal.inspect(ticket)
                +" busy="+CoopDebrisFence.busy(f.host,"A")+" resources="+f.a.hold.resources()+" proofs="+f.proofs().size());
    }
    @Test void beforeWriteNewConsentSingleDelivery() throws Exception {
        interrupt(false);
        var next=v.offer(a);
        assertNotEquals(ticket.id(),next.id());
        v.confirm(a,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(next));
        v.receive(a,f.a,1); // two claims, one credit
        assertEquals(5f,f.a.hold.goods.get("metals"));
        assertEquals(986f,f.a.hold.resources());
        assertEquals(1,f.proofs().size());
    }
    @Test void afterWriteHotDeadlineAndRepeatedSync() throws Exception {
        interrupt(true);
        String original=rows.get(ticket.id());
        sync(200);
        sync(15000);
        assertEquals(original,rows.get(ticket.id()));
        assertEquals(BEFORE,f.journal.inspect(ticket));
        sync(15001);
        assertAborted();
        String terminal=rows.get(ticket.id());
        sync(78200);
        assertEquals(terminal,rows.get(ticket.id()));
        assertAborted();
    }
    void assertAborted(){
        assertEquals(ABORTED,f.journal.inspect(ticket));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.proofs().isEmpty());
        assertEquals(1,rows.size());
    }
    @Test void afterWriteColdScan() throws Exception {
        interrupt(true);
        new DebrisVisitReservations().tick(f.host,0);
        assertAborted();
    }
    @Test void replayCannotRenewOrCancelNewTicket() throws Exception {
        interrupt(true);
        var index=new DebrisVisitReservations();
        index.recover(f.host,ticket,request,lease,at);
        index.recover(f.host,ticket,request,lease,at+14000);
        index.tick(f.host,at+15000);
        assertEquals(BEFORE,f.journal.inspect(ticket));
        index.tick(f.host,at+15001);
        assertAborted();
        var next=v.offer(a);
        var before=Map.copyOf(rows);
        index.created("A",next.id(),lease,at+15002);
        index.recover(f.host,ticket,request,lease,at+15003);
        index.leave(f.host,"A",lease,nonce);
        index.tick(f.host,at+15004);
        assertEquals(before,rows);
        assertEquals(BEFORE,f.journal.inspect(next));
        index.tick(f.host,at+30003);
        assertEquals(ABORTED,f.journal.inspect(next));
    }
    @Test void wrongRequestCannotArmExpiry() throws Exception {
        interrupt(true);
        var index=new DebrisVisitReservations();
        index.recover(f.host,ticket,"wrong",lease,at);
        index.check(f.host,"A",lease,at+15001);
        assertEquals(BEFORE,f.journal.inspect(ticket));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
    }
    @Test void proofPresentDuringRecoveryCannotArmExpiry() throws Exception {
        interrupt(true);
        var index=new DebrisVisitReservations();
        f.proofs().put(ticket.id(),"uncertain");
        index.recover(f.host,ticket,request,lease,at);
        assertEquals("uncertain",f.proofs().remove(ticket.id()));
        index.check(f.host,"A",lease,at+15001);
        assertEquals(BEFORE,f.journal.inspect(ticket));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
    }
    @ParameterizedTest
    @ValueSource(strings={"owner","branchPinned","visitDigest","ticket","paired","native","state","debit","seal","proof","copy"})
    void inconsistentEvidenceCannotRelease(String field) throws Exception {
        interrupt(true);
        var armed=new DebrisVisitReservations();
        armed.recover(f.host,ticket,request,lease,at);
        String id=ticket.id();
        if (field.equals("proof")) f.proofs().put(id,"uncertain");
        else if (field.equals("copy")) CareerBoard.table(f.host,"debrisResultCopies").put(id,"uncertain");
        else {
            var op=new LinkedHashMap<>(CoopDebrisFence.checked(rows.get(id)));
            op.put(field,switch(field){
                case "paired" -> "GUEST";
                case "native" -> "CALCULATING_DETACHED";
                case "state" -> "RECONCILING";
                default -> "unknown";
            });
            rows.put(id,json(Map.of("data",op,"hash",sha256Text(json(op)))));
        }
        var before=Map.copyOf(rows);
        armed.check(f.host,"A",lease,at+15001);
        assertEquals(before,rows);
        var warm=new DebrisVisitReservations();
        warm.recover(f.host,ticket,request,lease,at);
        warm.check(f.host,"A",lease,at+15001);
        assertEquals(before,rows);
        new DebrisVisitReservations().tick(f.host,0);
        assertEquals(before,rows);
        assertEquals(1000f,f.a.hold.resources());
    }
}
