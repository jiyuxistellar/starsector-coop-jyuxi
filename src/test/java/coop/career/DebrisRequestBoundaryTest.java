package coop.career;

import com.fs.starfarer.api.Global;
import coop.net.*;
import coop.save.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisTcpHarness.*;
import static org.junit.jupiter.api.Assertions.*;

/** Distinguish a local stop, a refusal delivered over TCP and a lost answer after publication. */
class DebrisRequestBoundaryTest {
    final DebrisDeviceTcpTest d=new DebrisDeviceTcpTest();
    final DebrisVisitTcpTest v=d.v;
    final DebrisFirstVisitTest x=d.x;
    final DebrisNativeTcpTest t=d.t;
    final DebrisHostJournalTest f=d.f;
    @BeforeEach void open(@TempDir Path temp)throws Exception { d.temp=temp; d.open(); }
    @AfterEach void close()throws Exception { d.close(); }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void localStopAndTheHostsRejectionBelongToSeparateAttempts(boolean depleted)throws Exception {
        var a=v.start(depleted?3:2);
        var actor=depleted?t.room.ends.get(2):a;
        var seat=depleted?f.b:f.a;
        var local=x.endpoint(actor).map.field;
        var host=f.world.field;
        var reason=depleted?"耗尽":"经验";
        var before=Map.copyOf(seat.hold.goods);
        if(depleted)local.setScavenged(true);else local.getParams().baseSalvageXP=1;
        var msg=x.click(actor,"salSalvage");
        assertTrue(msg.contains(reason) && !msg.contains("缺少"),msg);
        assertTrue(x.frames(t.room.host,DebrisFirstVisit.ASK).isEmpty());
        assertTrue(x.frames(actor,DebrisFirstVisit.REPLY).isEmpty());
        assertEquals(before,seat.hold.goods);
        // A different simulated history: the applicant's view has not received H's new state.
        local.setScavenged(false); local.getParams().baseSalvageXP=0;
        if(depleted)host.setScavenged(true);else host.getParams().baseSalvageXP=1;
        var reply=x.request(actor);
        var asks=x.frames(t.room.host,DebrisFirstVisit.ASK);
        assertEquals(1,asks.size());
        assertEquals(asks.get(0).get("nonce"),reply.get("nonce"));
        assertEquals("REFUSED",reply.get("state"));
        assertTrue(String.valueOf(reply.get("reason")).contains(reason),reply.toString());
        assertTrue(x.lines.get(actor.id()).stream().anyMatch(line->line.contains("未扣料")
                && line.contains(reason) && !line.contains("缺少")));
        assertTrue(CareerBoard.table(f.host,"debrisOperations").isEmpty());
        assertFalse(CoopDebrisCargo.localHold(seat.sector.getPersistentData()));
        assertEquals(before,seat.hold.goods);
        assertTrue(f.proofs().isEmpty());
        System.out.println("B16 first click "+actor.id()+" local="+msg+" delivered="+reply.get("reason"));
        if(depleted)return;
        host.getParams().baseSalvageXP=0;
        var op=v.offer(actor);
        assertEquals(2,x.frames(t.room.host,DebrisFirstVisit.ASK).size());
        assertEquals(BEFORE,f.journal.inspect(op));
        assertEquals(before,seat.hold.goods);
        v.confirm(actor,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(op));
        v.receive(actor,seat,1);
        d.terminalRead(op,false);
    }

    @Test void lostFirstResponseReachesTheOwnerBetweenTwoClaims()throws Exception {
        for(var world:List.of(f.world,x.setup.a.map,x.setup.b.map))DebrisD17TcpTest.field(world);
        var economy=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,
                DebrisHistoricTerrainTest.prices(),Map.of("getMarketsCopy",List.of()));
        Global.setSector(DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,
                Global.getSector(),Map.of("getEconomy",economy)));
        f.a.hold.goods.clear();
        f.a.hold.goods.putAll(Map.of("crew",258f,"heavy_machinery",33f,"fuel",93f,"supplies",51f));
        var a=v.start(2);
        var op=v.offer(a);
        assertTrue(x.click(a,"coopDebrisRetry").contains("本人原预约"));
        t.waitFor(()->!x.frames(a,"DEBRIS_DEBIT_RECORDED").isEmpty());
        assertEquals(DEBIT,f.journal.inspect(op));
        assertTrue(parts(a).isEmpty());
        var local=t.worlds.remove(a);
        try {
            t.waitFor(()->{
                while(a.net.pollInboundEntry()!=null){ /* withhold the first result from the receiving pump */ }
                return !parts(a).isEmpty();
            });
        }finally {t.worlds.put(a,local);}
        assertEquals(COMMITTED,f.journal.inspect(op));
        var proof=Map.copyOf(f.proofs());
        var late=parts(a).get(0).payloadJson();
        var request=CoopJson.parseObject(late).get("request");
        t.room.now.addAndGet(3500);
        Global.setSector(local);
        channel(a).tick();
        t.waitFor(()->!CoopDebrisCargo.localHold(local.getPersistentData()));
        assertEquals(29f,f.a.hold.goods.get("heavy_machinery"));
        Global.setSector(local);
        var cards=WreckLootReceipts.cards(local,f.a.transfers,"A");
        assertEquals(3,cards.size());
        assertEquals("打捞物资已入舱",WreckLootReceipts.claim(local,f.a.transfers,"A",cards.get(0),"CLAIM"));
        var remaining=WreckLootReceipts.cards(local,f.a.transfers,"A");
        assertEquals(2,remaining.size());
        var afterFirst=Map.copyOf(f.a.hold.goods);
        var host=t.room.host;
        int n=parts(a).size();
        assertTrue(host.net.sendToPeerIfConnected("A",CoopMessages.career(host.session.sessionId(),
                host.net.nextSeq(),t.room.now.get(),late)));
        t.waitFor(()->parts(a).size()>n);
        assertEquals(late,parts(a).get(n).payloadJson());
        assertEquals(3,x.frames(host,CareerFleetRecovery.PULL).stream().filter(m->request.equals(m.get("request"))).count());
        assertEquals(afterFirst,f.a.hold.goods);
        assertEquals(remaining,WreckLootReceipts.cards(local,f.a.transfers,"A"));
        v.receive(a,f.a,2);
        assertEquals(Map.of("crew",258f,"heavy_machinery",31f,"fuel",96f,"metals",8f,"supplies",51f),f.a.hold.goods);
        assertEquals(proof,f.proofs());
        assertEquals(1,proof.size());
        System.out.println("B16 receipt replay delivered between claims op="+op.id()+" paid="+afterFirst+" final="+f.a.hold.goods);
        d.terminalRead(op,false);
    }
}
