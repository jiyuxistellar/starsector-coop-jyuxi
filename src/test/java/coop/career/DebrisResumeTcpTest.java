package coop.career;

import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.save.CoopGuestSnapshotStore.*;
import static coop.compat.CoopNexCommandLedger.json;

class DebrisResumeTcpTest extends DebrisTcpHarness {
    final DebrisHandoffTest same;
    DebrisResumeTcpTest() { same=new DebrisHandoffTest(); f=same.f; }
    @BeforeEach void open() throws Exception { same.open(); }
    @AfterEach void close() throws Exception { try { closeRoom(); } finally { same.close(); } }

    CoopGuestSnapshot stale;
    void saveAndRead() throws Exception {
        var state=f.journal.inspect(f.ticket);
        var row=f.archived("A").encodeBody();
        publish("B",f.b.capture(450));
        publish("A",stale);
        assertTrue(writeInto(f.host));
        assertNull(archived(f.host,"A",false));
        assertNotNull(archived(f.host,"B",false));
        assertEquals(row,f.archived("A").encodeBody());
        clear();
        same.reload();
        assertEquals(state,f.journal.inspect(f.ticket));
        assertEquals(row,f.archived("A").encodeBody());
    }

    void pull(MissionTcpRoom312.End actor,String slot,String stamp,String lease) {
        var s=actor.session.sessionId();
        var q=json(Map.of("kind",CareerFleetRecovery.PULL,"lease",s+"|"+lease,"slot",slot,
                "request",UUID.randomUUID().toString(),"stamp",stamp,"offset",0));
        assertTrue(actor.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(s,actor.net.nextSeq(),room.now.get(),q)));
    }

    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6})
    void pickupRecoversExactlyOneInterruptedOperation(int where) throws Exception {
        stale=f.archived("A");
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        if (where>0) f.journal.calculate(f.ticket,f.a.actor,same.target());
        if (where>=2) assertEquals(DEBIT,f.journal.advance(f.ticket));
        if (where==3) assertEquals(MANIFEST,f.journal.advance(f.ticket));
        if (where>=4) saveAndRead();
        if (where==5 || where==6) {
            if (where==6) f.proofs().remove(f.ticket.id());
            same.addStock();
            same.book();
            f.journal.calculate(same.b,same.visitor(),same.target());
            assertEquals(DEBIT,f.journal.advance(same.b));
        }
        var at=f.journal.inspect(f.ticket);
        var a=connect(where>=5?3:2);
        if (where>=5) {
            var b=room.ends.get(2);
            Global.setSector(f.b.sector);
            channel(b).accepted(null);
            request(b);
            waitFor(()->!parts(b).isEmpty());
            assertFalse(CoopDebrisCargo.localHold(f.b.sector.getPersistentData()),channel(b).notice());
            assertEquals(7f,same.receive(f.b,600,2).get("supplies"));
            assertEquals(at,f.journal.inspect(f.ticket));
        }
        request(a);
        waitFor(()->!parts(a).isEmpty());
        if (where==6) {
            assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
            assertTrue(channel(a).notice().contains("补证"));
            assertEquals(RECONCILING,f.journal.inspect(f.ticket));
            Global.setSector(worlds.get(room.host));
            var h=channel(room.host);
            var card=h.cards().stream().filter(c -> c.id().equals(DebrisEvidence.PREFIX+f.ticket.id())).findFirst().orElseThrow();
            h.request(card,card.choices().get(0));
            int n=parts(a).size();
            request(a);
            waitFor(()->parts(a).size()>n);
        }
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()),channel(a).notice());
        assertEquals(where==0?ABORTED:COMMITTED,f.journal.inspect(f.ticket));
        if (where==0) {
            assertEquals(1000f,f.a.hold.resources());
            assertTrue(f.a.cards().isEmpty());
            assertFalse(f.world.field.isScavenged());
            assertFalse(CoopDebrisFence.busy(f.host,"A"));
        } else {
            assertEquals(5f,same.receive(f.a,800,1).get("metals"));
            assertEquals(497f,f.a.hold.goods.get("crew"));
            assertEquals(489f,f.a.hold.goods.get("heavy_machinery"));
            assertTrue(f.world.field.isScavenged());
        }
        var end=f.archived("A").encodeBody();
        int n=parts(a).size();
        pull(a,DebrisReturnTransfer.SLOT,f.ticket.id(),a.session.peerSessionId());
        waitFor(()->parts(a).size()>n);
        assertEquals(end,f.archived("A").encodeBody());
        same.reload();
        assertEquals(where==0?ABORTED:COMMITTED,f.journal.inspect(f.ticket));
        assertEquals(where==0?0:1,f.rolls.get());
        assertEquals(end,f.archived("A").encodeBody());
        System.out.println("B16 PULL cut="+where+" before="+at+" after="+f.journal.inspect(f.ticket)
                +" owner=A id="+f.ticket.id()+" parts="+parts(a).size()+" rolls="+f.rolls.get()+" cargo="+f.a.hold.goods);
    }

    @Test void wrongOwnerAndOldLeaseCannotAdvanceOrCancel() throws Exception {
        same.cut();
        var a=connect(3);
        var b=room.ends.get(2);
        pull(a,DebrisReturnTransfer.SLOT,f.ticket.id(),"old");
        pull(b,DebrisReturnTransfer.SLOT,f.ticket.id(),b.session.peerSessionId());
        waitFor(()->!parts(b).isEmpty());
        assertTrue(parts(a).isEmpty());
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertTrue(CoopJson.parseObject(parts(b).get(0).payloadJson()).containsKey("error"));
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"2,false","3,false","2,true","3,true"})
    void freshDeviceAfterHostCheckpointUsesOnlyHostArchive(int seats,boolean repair) throws Exception {
        stale=f.archived("A");
        same.cut();
        saveAndRead();
        if (repair) f.proofs().remove(f.ticket.id());
        f.a=f.new Guest("A",false);
        var local=f.a.sector.getPersistentData();
        local.put("coop.localPlayerId","A");
        local.put("coop.campaignId","campaign");
        local.put("coop.seedString","seed");
        assertFalse(CoopDebrisCargo.localHold(local));
        assertTrue(f.a.hold.goods.isEmpty());
        Global.setSector(coop.career.fixtures.CareerEngineFixture.sector(f.host,new ArrayList<>()));
        var a=connect(seats);
        String s=a.session.sessionId();
        var sync=json(Map.of("kind","SYNC","cursor",0,"view","","lease",s+"|"+a.session.peerSessionId()));
        assertTrue(a.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(s,a.net.nextSeq(),room.now.get(),sync)));
        if (repair) {
            waitFor(()->a.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.CAREER
                    && "PAGE".equals(CoopJson.parseObject(m.payloadJson()).get("kind"))));
            assertEquals(RECONCILING,f.journal.inspect(f.ticket));
            assertTrue(f.a.hold.goods.isEmpty());
            assertTrue(channel(a).cards().stream().noneMatch(c->c.id().startsWith("fleetArchive:")
                    && c.choices().stream().anyMatch(k->"ARCHIVE_FETCH".equals(k.id()))));
            Global.setSector(worlds.get(room.host));
            var h=channel(room.host);
            var source=h.cards().stream().filter(c -> c.id().equals(DebrisEvidence.PREFIX+f.ticket.id())).findFirst().orElseThrow();
            h.request(source,source.choices().get(0));
            assertTrue(a.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(s,a.net.nextSeq(),room.now.get(),sync)));
        }
        waitFor(()->f.journal.inspect(f.ticket)==COMMITTED);
        Global.setSector(f.a.sector);
        var receiver=channel(a);
        waitFor(()->receiver.cards().stream().anyMatch(c->c.id().startsWith("fleetArchive:")
                && c.choices().stream().anyMatch(k->"ARCHIVE_FETCH".equals(k.id()))));
        var card=receiver.cards().stream().filter(c->c.id().startsWith("fleetArchive:")
                && c.choices().stream().anyMatch(k->"ARCHIVE_FETCH".equals(k.id()))).findFirst().orElseThrow();
        Global.setSector(f.a.sector);
        receiver.request(card,card.choices().stream().filter(c->c.id().equals("ARCHIVE_FETCH")).findFirst().orElseThrow());
        waitFor(()->!parts(a).isEmpty());
        Global.setSector(f.a.sector);
        var preview=receiver.cards().stream().filter(c->c.id().equals("fleetArchive:received")).findFirst()
                .orElseThrow(()->new AssertionError(receiver.notice()));
        receiver.request(preview,preview.choices().stream().filter(c->c.id().equals("ARCHIVE_APPLY")).findFirst().orElseThrow());
        assertEquals(497f,f.a.hold.goods.get("crew"),receiver.notice());
        assertEquals(489f,f.a.hold.goods.get("heavy_machinery"));
        assertEquals(5f,same.receive(f.a,1200,1).get("metals"));
        assertEquals(1,f.rolls.get());
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        same.reload();
        var last=f.new Guest("A",false);
        last.restore(f.archived("A"));
        assertEquals(f.a.hold.goods,last.hold.goods);
        assertTrue(last.cards().isEmpty());
        System.out.println("B16 BLANK seats="+seats+" repair="+repair+" id="+f.ticket.id()+" preview="+card.id()
                +" parts="+parts(a).size()+" saved="+f.archived("A").getCapturedAtMillis()+" cargo="+last.hold.goods);
    }

    @Test void missingBranchCannotUseClientIdAsEvidence() throws Exception {
        same.cut();
        var a=connect(2);
        f.host.remove("coop.career.debrisBranch.v1");
        request(a);
        waitFor(()->!parts(a).isEmpty());
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
    }

    @Test void beforeDebitInsideDetachedCallMayReleaseButNeverRefund() throws Exception {
        stale=f.archived("A");
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        var factory=Global.getFactory();
        try {
            Global.setFactory(coop.testing.ApiProxies.proxy(com.fs.starfarer.api.FactoryAPI.class,(name,args)->{
                throw new IllegalStateException("detached-call-stop");
            }));
            var fault=assertThrows(IllegalStateException.class,()->f.journal.calculate(f.ticket,f.a.actor,same.target()));
            assertEquals("detached-call-stop",fault.getMessage());
        } finally { Global.setFactory(factory); }
        assertTrue(CareerBoard.table(f.host,"debrisOperations").get(f.ticket.id()).contains("CALCULATING_DETACHED"));
        saveAndRead();
        var a=connect(2);
        request(a);
        waitFor(()->!parts(a).isEmpty());
        assertEquals(ABORTED,f.journal.inspect(f.ticket));
        assertEquals(1000f,f.a.hold.resources());
        assertEquals(1000f,f.a.hold.credits.get());
        assertTrue(f.a.cards().isEmpty());
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(0,f.rolls.get());
        assertEquals(stale.encodeBody(),f.archived("A").encodeBody());
        System.out.println("B16 PRE-DEBIT before=CALCULATING_DETACHED after=ABORTED id="+f.ticket.id()+" rolls=0 refund=0");
    }
}
