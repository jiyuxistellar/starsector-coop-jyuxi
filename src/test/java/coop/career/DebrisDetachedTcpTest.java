package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.save.*;
import java.lang.reflect.*;
import java.util.*;
import java.nio.file.Path;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisTcpHarness.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisDetachedTcpTest {
    final DebrisDeviceTcpTest device=new DebrisDeviceTcpTest();
    final DebrisVisitColdTest c=device.c;
    final DebrisVisitTcpTest v=c.v;
    final DebrisFirstVisitTest x=v.x;
    final DebrisNativeTcpTest t=v.t;
    final DebrisHostJournalTest f=v.f;
    @TempDir Path temp;
    @BeforeEach void open() throws Exception { device.temp=temp; device.open(); }
    @AfterEach void close() throws Exception { device.close(); }
    int hits;
    DebrisHostJournal.Ticket interrupt() throws Exception {
        return interrupt(2);
    }
    DebrisHostJournal.Ticket interrupt(int seats) throws Exception {
        var a=v.start(seats);
        var op=v.offer(a);
        var base=Global.getFactory();
        try {
            Global.setFactory((FactoryAPI)Proxy.newProxyInstance(FactoryAPI.class.getClassLoader(),new Class<?>[]{FactoryAPI.class},
                    (p,m,args)-> {
                if ("createCargo".equals(m.getName()) && StackWalker.getInstance().walk(frames->
                        frames.anyMatch(f->NativeDebrisRoll.class.getName().equals(f.getClassName()) && "compute".equals(f.getMethodName())))) {
                    hits++;
                    throw new IllegalStateException("B16_TEST_INSIDE_NATIVE_AFTER_ACCIDENT_BEFORE_POST");
                }
                return m.invoke(base,args);
            }));
            v.confirm(a,"coopDebrisRetry");
        } finally { Global.setFactory(base); }
        assertEquals(1,hits);
        assertTrue(CoopDebrisCargo.localHold(t.worlds.get(a).getPersistentData()));
        assertEquals(BEFORE,f.journal.inspect(op));
        var row=CoopDebrisFence.checked(CareerBoard.table(f.host,"debrisOperations").get(op.id()));
        assertEquals("CALCULATING_DETACHED",row.get("native"));
        assertEquals("GUEST",row.get("paired"));
        assertEquals(row.get("before"),CoopDebrisArchive.fingerprint(f.archived("A")));
        assertTrue(f.proofs().isEmpty());
        assertEquals(1000f,f.a.hold.resources());
        Global.setSector(t.worlds.get(t.room.host));
        return op;
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void blankDeviceDoesNotNeedTheLostHoldForAProvenUnchargedCall(int seats) throws Exception {
        var op=interrupt(seats);
        var xml=c.write(op);
        c.read(xml,op,0);
        f.a=device.fresh("A",false);
        x.dialogs.clear();
        x.setup.a=new DebrisFleetBindingTest.Endpoint(f,f.a);
        var a=v.start(seats);
        var receiver=channel(a);
        t.sync(a,a.session.peerSessionId());
        t.waitFor(()->!x.frames(a,"PAGE").isEmpty());
        assertEquals(ABORTED,f.journal.inspect(op));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(f.world.field.isScavenged());
        assertTrue(f.a.hold.goods.isEmpty());
        t.waitFor(()->receiver.cards().stream().anyMatch(DebrisDeviceTcpTest::available));
        Global.setSector(t.worlds.get(a));
        var card=receiver.cards().stream().filter(DebrisDeviceTcpTest::available).findFirst().orElseThrow();
        receiver.request(card,card.choices().stream().filter(o->"ARCHIVE_FETCH".equals(o.id())).findFirst().orElseThrow());
        t.waitFor(()->!parts(a).isEmpty());
        Global.setSector(t.worlds.get(a));
        var preview=receiver.cards().stream().filter(o->"fleetArchive:received".equals(o.id())).findFirst().orElseThrow();
        receiver.request(preview,preview.choices().stream().filter(o->"ARCHIVE_APPLY".equals(o.id())).findFirst().orElseThrow());
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"ore",20f),f.a.hold.goods);
        assertEquals(1000f,f.a.hold.credits.get());
        assertTrue(WreckLootReceipts.cards(t.worlds.get(a),f.a.transfers,"A").isEmpty());
        assertTrue(f.proofs().isEmpty());
        t.room.now.addAndGet(2000);
        var retry=v.offer(a);
        assertNotEquals(op.id(),retry.id());
        v.confirm(a,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(retry));
        v.receive(a,f.a,1);
        assertEquals(1,f.proofs().size());
        assertNull(f.proofs().get(op.id()));
        assertEquals(986f,f.a.hold.resources());
        assertEquals(5f,f.a.hold.goods.get("metals"));
        System.out.println("B16 DETACHED seats="+seats+" interrupted="+op.id()+" aborted uncharged=1000 refund=0 retry="+
                retry.id()+" proofs=1 final="+f.a.hold.goods);
    }

    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void cannotRelyOnCallFlagOrBalanceAlone(int fault) throws Exception {
        var op=interrupt();
        if (fault!=0) {
            var xml=c.write(op);
            c.read(xml,op,fault==1?1:fault==2?7:0);
        }
        if (fault==3) CareerBoard.table(f.host,"debrisResultCopies").put(op.id(),"unreadable");
        DebrisHostRecovery.resumePosted(f.host,"campaign","seed","A",()->true);
        assertNotEquals(ABORTED,f.journal.inspect(op));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(f.world.field.isScavenged());
        assertTrue(f.proofs().isEmpty());
    }
}
