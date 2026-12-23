package coop.career;

import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.save.*;
import java.util.*;
import java.nio.file.Path;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisTcpHarness.*;
import static org.junit.jupiter.api.Assertions.*;

/** Discard a complete TCP frame after H has committed, before the recipient pump sees it. */
class DebrisLostReceiptTcpTest {
    final DebrisDeviceTcpTest d=new DebrisDeviceTcpTest();
    final DebrisVisitTcpTest v=d.v;
    final DebrisFirstVisitTest x=d.x;
    final DebrisNativeTcpTest t=d.t;
    final DebrisHostJournalTest f=d.f;
    @TempDir Path tmp;
    @BeforeEach void open() throws Exception { d.temp=tmp; d.open(); }
    @AfterEach void close() throws Exception { d.close(); }

    @ParameterizedTest @ValueSource(ints={0,1,2})
    void syncCannotGiveConsentOrMoveItToAnotherDialog(int mode) throws Exception {
        var a=v.start(2);
        var order=v.offer(a);
        if (mode==1) x.dialogs.clear();
        if (mode==2) {
            t.room.now.addAndGet(14000);
            t.sync(a,a.session.peerSessionId());
            t.waitFor(()->DebrisNativeTcpTest.offers(a).size()>1);
            t.room.now.addAndGet(1001);
        }
        assertFalse(x.click(a,mode==0?"salSalvage":"coopDebrisRetry").contains("本人原预约"));
        assertFalse(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()));
        assertTrue(x.frames(t.room.host,CareerFleetRecovery.PULL).isEmpty());
        assertEquals(BEFORE,f.journal.inspect(order));
        assertTrue(f.proofs().isEmpty());
        assertEquals(1000f,f.a.hold.resources());
    }

    @ParameterizedTest @ValueSource(ints={2,3})
    void lostResponseThenTimerRetryAndLateResponseAfterClaim(int seats) throws Exception {
        var a=v.start(seats);
        var op=v.offer(a);
        assertTrue(x.click(a,"coopDebrisRetry").contains("本人原预约"));
        // Pass the debit notice to the real client once. Discard only the first PART.
        t.waitFor(()->!x.frames(a,"DEBRIS_DEBIT_RECORDED").isEmpty());
        assertTrue(parts(a).isEmpty());
        assertEquals(DEBIT,f.journal.inspect(op));
        var local=t.worlds.remove(a);
        try {
            t.waitFor(()->{
                while (a.net.pollInboundEntry()!=null) { /* consume without dispatch */ }
                return !parts(a).isEmpty();
            });
        } finally { t.worlds.put(a,local); }
        var lost=parts(a).get(0);
        var first=CoopJson.parseObject(lost.payloadJson());
        assertTrue(first.containsKey("part"));
        assertTrue(CoopDebrisCargo.localHold(local.getPersistentData()));
        assertEquals(COMMITTED,f.journal.inspect(op));
        var proof=f.proofs().get(op.id());
        String hash=CoopDebrisArchive.fingerprint(f.archived("A"));
        assertEquals(1000f,f.a.hold.resources());
        assertEquals(new CoopDebrisArchive.Materials(497,489),CoopDebrisArchive.materials(f.archived("A")));
        t.room.now.addAndGet(3500);
        Global.setSector(local);
        channel(a).tick();
        t.waitFor(()->!CoopDebrisCargo.localHold(local.getPersistentData()));
        assertEquals(hash,CoopDebrisArchive.fingerprint(f.archived("A")));
        var pulls=x.frames(t.room.host,CareerFleetRecovery.PULL).stream()
                .filter(m->first.get("request").equals(m.get("request"))).toList();
        assertEquals(3,pulls.size());
        assertEquals(1,pulls.stream().filter(m->m.containsKey("nativeReservation")).count());
        assertFalse(pulls.get(0).containsKey("debitEcho"));
        var echo=x.frames(a,"DEBRIS_DEBIT_RECORDED").get(0).get("debitEcho");
        assertNotNull(echo);
        for(int index : List.of(1,2)) assertEquals(echo,pulls.get(index).get("debitEcho"));
        assertEquals(proof,f.proofs().get(op.id()));
        v.receive(a,f.a,1);
        var finalImage=CoopDebrisArchive.fingerprint(f.archived("A"));
        var host=t.room.host;
        int n=parts(a).size();
        assertTrue(host.net.sendToPeerIfConnected("A",CoopMessages.career(host.session.sessionId(),
                host.net.nextSeq(),t.room.now.get(),lost.payloadJson())));
        t.waitFor(()->parts(a).size()>n);
        assertEquals(finalImage,CoopDebrisArchive.fingerprint(f.archived("A")));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"ore",20f,"metals",5f),f.a.hold.goods);
        assertEquals(1,f.proofs().size());
        assertEquals(proof,f.proofs().get(op.id()));
        assertTrue(WreckLootReceipts.cards(local,f.a.transfers,"A").isEmpty());
        System.out.println("B16 DROP_AFTER_COMMIT retry=3500 lateReplayAfterUpload=true op="+op.id()+
                " seats="+seats+" paid="+hash+" claimed="+finalImage+" owner=A "+f.a.hold.goods);
        d.terminalRead(op,false);
    }

    @ParameterizedTest @ValueSource(ints={2,3})
    void chargedNoSaveDisconnectAndReturnOriginal(int seats) throws Exception {
        var a=v.start(seats);
        v.cut(1);
        var op=v.offer(a);
        v.confirm(a,"coopDebrisRetry");
        assertEquals(DEBIT,f.journal.inspect(op));
        var proof=f.proofs().get(op.id());
        var host=t.worlds.get(t.room.host);
        t.closeRoom(); t.worlds.clear(); x.dialogs.clear();
        Global.setSector(host);
        var back=v.start(seats);
        v.confirm(back,"salSalvage");
        assertEquals(COMMITTED,f.journal.inspect(op));
        assertEquals(proof,f.proofs().get(op.id()));
        v.receive(back,f.a,1);
        assertEquals(1,f.proofs().size());
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"ore",20f,"metals",5f),f.a.hold.goods);
        d.terminalRead(op,false);
    }
}
