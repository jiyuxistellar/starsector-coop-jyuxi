package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.*;
import coop.save.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

/** Live TCP on loopback. The worlds, handshake transitions and gameplay objects are controlled. */
class DebrisMarketTcpTest {
    private final DebrisMarketRecoveryTest market = new DebrisMarketRecoveryTest();
    private final DebrisHostJournalTest f = market.f;
    private MissionTcpRoom312 room;
    private final Map<MissionTcpRoom312.End,SectorAPI> worlds=new LinkedHashMap<>();
    @BeforeEach void open() throws Exception { market.open(); }
    @AfterEach void close() { try { if (room!=null) room.close(); } finally { market.close(); } }

    private CareerChannel channel(MissionTcpRoom312.End end) throws Exception {
        var field=CoopNetPump.class.getDeclaredField("careerChannel");
        field.setAccessible(true);
        return (CareerChannel)field.get(end.pump);
    }
    private void until(BooleanSupplier done) throws Exception {
        var drain=CoopNetPump.class.getDeclaredMethod("drainInbound");
        drain.setAccessible(true);
        for (int i=0;i<500;i++) {
            room.io();
            for (var end : room.ends) {
                Global.setSector(worlds.get(end));
                drain.invoke(end.pump);
            }
            room.io();
            if (done.getAsBoolean()) return;
            Thread.sleep(3);
        }
        for (var e:room.ends) System.out.println("Market TCP "+e.id()+" got="+e.net.received.stream()
                .map(x->x.type().name()).toList()+" notice="+channel(e).notice());
        fail("market recovery not acknowledged");
    }

    @ParameterizedTest @CsvSource({"2,true","3,true","2,false","3,false"})
    void marketAfterRecovery(int seats,boolean accepted) throws Exception {
        room=new MissionTcpRoom312(seats==2?List.of("A"):List.of("A","B"),"seed");
        var a=room.ends.get(1);
        worlds.put(a,f.a.sector);
        worlds.put(room.host,market.port.hostSector(f.host));
        if (seats==3) worlds.put(room.ends.get(2),f.b.sector);
        for (var peer : room.ends.subList(1,seats))
            room.host.net.sendToPeerIfConnected(peer.id(),CoopMessages.ping(room.host.session.sessionId(),
                    room.host.net.nextSeq(),room.now.get()));
        until(()->a.net.isPeerConnected(room.host.id()));
        String b=f.archived("B").encodeBody();
        Global.setSector(f.a.sector);
        channel(a).accepted(null);
        market.port.notify(a.replicator(),f.a.sector,Map.of("supplies",2f),Map.of("ore",3f),-80f);
        if (!accepted) market.port.stock().put("supplies",1f);
        var row=channel(a).cards().stream().filter(c->c.id().equals(DebrisReturnTransfer.SLOT)).findFirst().orElseThrow();
        assertTrue(row.detail().contains("市场订单"));
        channel(a).request(row,row.choices().get(0));
        until(()->!CoopDebrisMarket.binding(market.save).isEmpty());
        assertTrue(CoopDebrisCargo.localHold(market.save));
        assertEquals(accepted?5f:1f,market.port.stock().get("supplies"));
        Global.setSector(f.a.sector);
        a.replicator().tickMarketSyncGate();
        until(()->!CoopDebrisCargo.localHold(market.save));
        if (seats==3 && accepted) until(()->room.ends.get(2).net.received.stream()
                .anyMatch(m->m.type()==CoopMessages.Type.MARKET_TXN));
        if (seats==3) for (var packet : room.ends.get(2).net.received) {
            if (packet.type()!=CoopMessages.Type.MARKET_TXN) continue;
            var body=DebrisMarketRecoveryTest.body(packet);
            assertEquals("UPDATE",body.get("state"));
            assertFalse(body.containsKey("binding") || body.containsKey("image") || body.containsKey("native"));
        }
        var receipts=a.net.received.stream().filter(m->m.type()==CoopMessages.Type.MARKET_TXN).toList();
        assertEquals(1,receipts.size());
        var receipt=DebrisMarketRecoveryTest.body(receipts.get(0));
        assertEquals(accepted?"ACCEPT":"REFUND",receipt.get("state"));
        assertEquals(b,f.archived("B").encodeBody());
        market.verify(accepted);
        System.out.println("B16 checkoutTCP seats="+seats+" op="+f.ticket.id()+" decision="+receipt.get("state")
                +" receipts="+receipts.size()+" credits="+f.a.hold.credits.get()+" stock="+new TreeMap<>(market.port.stock())
                +" bUnchanged=true");
    }
}
