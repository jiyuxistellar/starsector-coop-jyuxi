package coop.career;

import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.save.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisTcpHarness.*;
import static org.junit.jupiter.api.Assertions.*;

/** New order -> cold host -> device without hold/snapshot -> authenticated preview + apply -> cold host. */
class DebrisDeviceTcpTest {
    final DebrisVisitColdTest c=new DebrisVisitColdTest();
    final DebrisVisitTcpTest v=c.v;
    final DebrisFirstVisitTest x=c.x;
    final DebrisNativeTcpTest t=c.t;
    final DebrisHostJournalTest f=c.f;
    @TempDir Path temp;
    @BeforeEach void open() throws Exception { c.tmp=temp; c.open(); }
    @AfterEach void close() throws Exception { c.close(); }

    DebrisHostJournalTest.Guest fresh(String id,boolean stocked) {
        var g=f.new Guest(id,stocked);
        var data=g.sector.getPersistentData();
        data.put("coop.campaignId","campaign");
        data.put("coop.seedString","seed");
        data.put("coop.localPlayerId",id);
        assertFalse(CoopDebrisCargo.localHold(data));
        assertNull(CoopGuestSnapshotStore.lastComplete(data,id));
        return g;
    }

    @SuppressWarnings("unchecked")
    void terminalRead(DebrisHostJournal.Ticket op,boolean twoOwners) throws Exception {
        Global.setSector(t.worlds.get(t.room.host));
        CoopGuestSnapshotStore.writeIntoCurrentSector();
        DebrisVisitSave.before(Global.getSector());
        var data=new LinkedHashMap<String,Object>();
        for (var entry:f.host.entrySet()) {
            var key=entry.getKey();
            if (key.startsWith("coop.career.debris") || key.startsWith("coop.guest") || key.equals("coop.campaignId"))
                data.put(key,key.equals("coop.career.debrisOperations.v1")?
                        new LinkedHashMap<>((Map<?,?>)entry.getValue()):entry.getValue());
        }
        var xml=temp.resolve("after-claims.xml");
        Files.writeString(xml,DebrisVisitColdTest.codec().toXML(data));
        CoopGuestSnapshotStore.clear();
        for(int pass=0;pass<2;pass++) {
        var after=(Map<String,Object>)DebrisVisitColdTest.codec().fromXML(Files.readString(xml));
        var journal=new DebrisHostJournal(after,op.campaign(),op.branch());
        assertEquals(COMMITTED,journal.inspect(op));
        for (var owner:twoOwners?List.of(f.a,f.b):List.of(f.a)) {
            var checked=CoopGuestSnapshotStore.lastComplete(after,owner.id);
            assertTrue(CoopDebrisFence.confirmedImage(after,checked));
            assertFalse(CoopDebrisFence.busy(after,owner.id));
            var probe=f.new Guest(owner.id,false);
            probe.restore(checked);
            assertTrue(probe.cards().isEmpty());
            assertEquals(owner.hold.goods,probe.hold.goods);
        }
        CoopGuestSnapshotStore.clear();
        }
        System.out.println("B16 DEVICE terminalXML="+coop.handshake.CoopChecksum.sha256Text(Files.readString(xml))+
                " owners="+(twoOwners?2:1)+" pending=0");
    }
    static boolean available(CareerBoard.Card card) {
        return card.id().startsWith("fleetArchive:") && card.choices().stream().anyMatch(o->"ARCHIVE_FETCH".equals(o.id()));
    }
    void fetchAndApply(MissionTcpRoom312.End a,CareerChannel receiver) throws Exception {
        applyArchive(a,receiver);
        assertEquals(497f,f.a.hold.goods.get("crew"),receiver.notice());
        assertEquals(489f,f.a.hold.goods.get("heavy_machinery"));
        assertEquals(20f,f.a.hold.goods.get("ore"));
        v.receive(a,f.a,1);
        assertEquals(5f,f.a.hold.goods.get("metals"));
    }
    void applyArchive(MissionTcpRoom312.End a,CareerChannel receiver) throws Exception {
        t.waitFor(()->receiver.cards().stream().anyMatch(DebrisDeviceTcpTest::available));
        Global.setSector(t.worlds.get(a));
        var card=receiver.cards().stream().filter(DebrisDeviceTcpTest::available).findFirst().orElseThrow();
        assertEquals("A",card.owner());
        receiver.request(card,card.choices().stream().filter(o->"ARCHIVE_FETCH".equals(o.id())).findFirst().orElseThrow());
        t.waitFor(()->!parts(a).isEmpty());
        Global.setSector(t.worlds.get(a));
        assertTrue(f.a.hold.goods.isEmpty());
        var preview=receiver.cards().stream().filter(o->"fleetArchive:received".equals(o.id())).findFirst()
                .orElseThrow(()->new AssertionError(receiver.notice()));
        receiver.request(preview,preview.choices().stream().filter(o->"ARCHIVE_APPLY".equals(o.id())).findFirst().orElseThrow());
    }

    @ParameterizedTest @CsvSource({"2,2,true,false","3,2,true,false","3,2,false,true","3,2,true,true"})
    void postedBeforeAckMissingProofOrLaterHandoff(int seats,int stage,boolean missing,boolean handoff) throws Exception {
        coldFirstOrder(seats,stage,missing,handoff);
    }

    @ParameterizedTest @CsvSource({"2,0,false,false","2,1,false,false","2,2,false,false","2,1,true,false",
        "3,0,false,false","3,1,false,false","3,2,false,false","3,1,true,false","3,1,true,true","3,1,false,true"})
    void coldFirstOrder(int seats,int stage,boolean missing,boolean handoff) throws Exception {
        var op=c.interrupt(stage,seats);
        var proof=f.proofs().get(op.id());
        var path=c.write(op);
        c.read(path,op,missing?8:0);
        var initial=f.archived("A").encodeBody();
        f.a=fresh("A",false);
        assertTrue(f.a.hold.goods.isEmpty());
        x.dialogs.clear();
        x.setup.a=new DebrisFleetBindingTest.Endpoint(f,f.a);
        if (seats==3) {
            f.b=fresh("B",true);
            x.setup.b=new DebrisFleetBindingTest.Endpoint(f,f.b);
        }
        var a=handoff?v.start(seats):x.connect(seats);
        if (handoff) {
            var b=t.room.ends.get(2);
            assertEquals("REFUSED",x.request(b).get("state"));
            Global.setSector(t.worlds.get(t.room.host));
            t.same.addStock();
            var second=v.offer(b);
            v.confirm(b,"coopDebrisRetry");
            assertEquals(COMMITTED,f.journal.inspect(second));
            v.receive(b,f.b,2);
            assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"supplies",7f,"metals",2f),f.b.hold.goods);
            assertFalse(f.world.field.isScavenged());
            assertEquals(initial,f.archived("A").encodeBody());
        }
        assertTrue(f.a.hold.goods.isEmpty());
        var receiver=channel(a);
        t.sync(a,a.session.peerSessionId());
        if (missing) {
            t.waitFor(()->!x.frames(a,"PAGE").isEmpty());
            assertEquals(RECONCILING,f.journal.inspect(op));
            assertEquals(initial,f.archived("A").encodeBody());
            assertTrue(f.a.hold.goods.isEmpty());
            assertTrue(receiver.cards().stream().noneMatch(DebrisDeviceTcpTest::available));
            Global.setSector(t.worlds.get(t.room.host));
            var host=channel(t.room.host);
            var card=host.cards().stream().filter(o->o.id().equals(DebrisEvidence.PREFIX+op.id())).findFirst().orElseThrow();
            host.request(card,card.choices().get(0));
            assertEquals(proof,f.proofs().get(op.id()));
            t.sync(a,a.session.peerSessionId());
        }
        t.waitFor(()->f.journal.inspect(op)==COMMITTED);
        assertTrue(f.world.field.isScavenged());
        fetchAndApply(a,receiver);
        assertEquals(proof,f.proofs().get(op.id()));
        assertEquals(handoff?2:1,f.proofs().size());
        System.out.println("B16 DEVICE seats="+seats+" stage="+stage+" repaired="+missing+" handoff="+handoff+
                " id="+op.id()+" freshBefore=0 A="+f.a.hold.goods+(handoff?" B="+f.b.hold.goods:""));
        terminalRead(op,handoff);
    }
}
