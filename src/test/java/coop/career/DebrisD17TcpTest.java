package coop.career;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisHostJournalTest.with;
import static coop.career.DebrisTcpHarness.*;
import static org.junit.jupiter.api.Assertions.*;

/** D17e1 live TCP loopback and production channel. Three simulated sectors, no game.
 * The field values match D17cut. The local supply steps are measured alternatives. */
class DebrisD17TcpTest {
    final DebrisVisitColdTest c=new DebrisVisitColdTest();
    final DebrisVisitTcpTest v=c.v;
    final DebrisNativeTcpTest t=c.t;
    final DebrisFirstVisitTest x=c.x;
    final DebrisHostJournalTest f=c.f;
    @BeforeEach void open(@TempDir java.nio.file.Path tmp)throws Exception{c.tmp=tmp;c.open();}
    @AfterEach void close()throws Exception{c.close();}
    static void field(SharedDebrisSalvageTest.World w){
        var field=w.field;
        var params=field.getParams();params.bandWidthInEngine=238.58966f;
        params.baseDensity=1f;params.baseSalvageXP=0;params.density=0x1.9a0a62p-4f;
        var basic=new SalvageEntityGenDataSpec.DropData();basic.group="basic";basic.value=6192;
        w.terrainRandom.clear();w.terrainValue.add(basic);
        field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,DebrisD17HandoffTest.SEED);
    }
    private static void sync(DebrisNativeTcpTest t,MissionTcpRoom312.End a){
        String s=a.session.sessionId();
        var request=coop.compat.CoopNexCommandLedger.json(Map.of("kind","SYNC","cursor",0,"view","","lease",s+"|"+a.session.peerSessionId()));
        assertTrue(a.net.sendToPeerIfConnected(t.room.host.id(),CoopMessages.career(s,a.net.nextSeq(),t.room.now.get(),request)));
    }

    void prepare()throws Exception{
        for(var w:List.of(f.world,x.setup.a.map,x.setup.b.map))field(w);
        for(var g:List.of(f.a,f.b)){
            g.hold.goods.remove("ore");
            g.hold.goods.putAll(Map.of("crew",258f,"heavy_machinery",33f,"fuel",93f,"supplies",g==f.a?52f:77f));
            g.hold.credits.set(250000f);
        }
        var economy=with(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,DebrisHistoricTerrainTest.prices(),
                Map.of("getMarketsCopy",List.of()));
        Global.setSector(with(SectorAPI.class,Global.getSector(),Map.of("getEconomy",economy)));
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void sameNonzeroOrderAcrossEveryInterruptedSave(int stage)throws Exception{
        prepare();
        f.a.hold.goods.put("supplies",51f);
        var op=c.interrupt(stage);
        var original=f.proofs().get(op.id());
        assertEquals(new CoopDebrisArchive.Materials(0,4),CoopDebrisArchive.Materials.read(CoopJson.parseObject(original).get("debit")));
        var before=f.journal.inspect(op);
        assertEquals(new CoopDebrisArchive.Materials(258,stage==0?33:29),CoopDebrisArchive.materials(f.archived("A")));
        var path=c.write(op);
        c.read(path,op,0);
        assertEquals(before,f.journal.inspect(op));
        var a=x.connect(3);
        v.confirm(a,"salSalvage");
        assertEquals(COMMITTED,f.journal.inspect(op));
        assertEquals(original,f.proofs().get(op.id()));
        assertEquals(1,f.proofs().size());
        assertTrue(f.world.field.isScavenged());
        v.receive(a,f.a,3);
        assertEquals(Map.of("fuel",96f,"crew",258f,"heavy_machinery",31f,"supplies",51f,"metals",8f),f.a.hold.goods);
        System.out.println("D17 TCP saved="+before+" -> COMMITTED originalHolder=true H+2 reconnectTCP=true goods="+f.a.hold.goods);
        verifyTerminal(op,original,false);
    }
    @SuppressWarnings("unchecked")
    void verifyTerminal(DebrisHostJournal.Ticket op,String original,boolean bReceived)throws Exception{
        Global.setSector(t.worlds.get(t.room.host));
        CoopGuestSnapshotStore.writeIntoCurrentSector();
        var data=new LinkedHashMap<String,Object>();
        for(var item:f.host.entrySet()){
            var k=item.getKey();
            if ((k.startsWith("coop.career.debris")&&!k.equals(DebrisVisitSave.PINS))||k.startsWith("coop.guest")||k.equals("coop.campaignId"))
                data.put(k,k.equals("coop.career.debrisOperations.v1")?new LinkedHashMap<>((Map<?,?>)item.getValue()):item.getValue());
        }
        t.closeRoom();t.room=null;t.worlds.clear();
        var path=c.tmp.resolve("terminal.xml");
        for(int n=1;n<=2;n++){
            var previous=CoopGuestSnapshotStore.lastComplete(data,"A");
            java.nio.file.Files.writeString(path,DebrisVisitColdTest.codec().toXML(data));
            CoopGuestSnapshotStore.clear();
            data=(LinkedHashMap<String,Object>)DebrisVisitColdTest.codec().fromXML(java.nio.file.Files.readString(path));
            assertNotSame(previous,CoopGuestSnapshotStore.lastComplete(data,"A"));
            assertEquals(COMMITTED,new DebrisHostJournal(data,op.campaign(),op.branch()).inspect(op));
            DebrisHostRecovery.resume(data,op.campaign(),"seed","A",op.id(),true,()->true);
            assertEquals(original,CareerBoard.table(data,"debrisNativeResults").get(op.id()));
            for(var g:bReceived?List.of(f.a,f.b):List.of(f.a)){
                var fresh=f.new Guest(g.id,false);
                fresh.restore(CoopGuestSnapshotStore.lastComplete(data,g.id));
                assertEquals(g.hold.goods,fresh.hold.goods);
                assertEquals(g.hold.credits.get(),fresh.hold.credits.get());
                assertTrue(fresh.cards().isEmpty());
                assertFalse(CoopDebrisFence.busy(data,g.id));
            }
            System.out.println("D17 terminal archive="+n+" op="+op.id()+" verified="+(bReceived?"A+B":"A")+" no duplicate claims");
        }
    }

    @ParameterizedTest @ValueSource(strings={"original","positive","repair","blank"})
    void recoverOneOperationFromRuleClickAfterHostReload(String mode)throws Exception{
        boolean repair=mode.equals("repair"),blank=mode.equals("blank");
        prepare();
        var old=f.a.capture(310);
        var oldB=f.b.capture(310);
        f.a.hold.goods.put("supplies",51f);
        var first=c.interrupt(1);
        var original=f.proofs().get(first.id());
        var proof=CoopJson.parseObject(original);
        assertEquals(new CoopDebrisArchive.Materials(0,4),CoopDebrisArchive.Materials.read(proof.get("debit")));
        assertEquals(new CoopDebrisArchive.Materials(258,29),CoopDebrisArchive.materials(f.archived("A")));
        assertEquals("0x0.0p0:811218241962667596:1",proof.get("end"));
        var source=f.archived("A").encodeBody();
        var file=c.write(first);c.read(file,first,repair?8:0);
        assertEquals(repair?RECONCILING:DEBIT,f.journal.inspect(first));
        f.a=f.new Guest("A",false);
        var save=f.a.sector.getPersistentData();
        save.put("coop.localPlayerId","A");save.put("coop.campaignId","campaign");save.put("coop.seedString","seed");
        if(!blank)f.a.restore(old);
        f.b=f.new Guest("B",false);
        f.b.sector.getPersistentData().putAll(Map.of("coop.localPlayerId","B","coop.campaignId","campaign","coop.seedString","seed"));
        f.b.restore(oldB);
        x.setup.a=new DebrisFleetBindingTest.Endpoint(f,f.a);x.setup.b=new DebrisFleetBindingTest.Endpoint(f,f.b);
        x.dialogs.clear();
        for(var w:List.of(x.setup.a.map,x.setup.b.map))field(w);
        var a=v.start(3);
        var b=t.room.ends.get(2);
        var rejected=x.request(b);
        assertEquals("REFUSED",rejected.get("state"));
        assertTrue(String.valueOf(rejected.get("reason")).contains("独立余量"),rejected.toString());
        assertFalse(CoopDebrisCargo.localHold(f.b.sector.getPersistentData()));
        assertEquals(33f,f.b.hold.goods.get("heavy_machinery"));
        if(!mode.equals("original")){
            Global.setSector(t.worlds.get(t.room.host));
            t.same.addStock();
            var second=v.offer(b);
            assertNotEquals(first.id(),second.id());
            v.confirm(b,"coopDebrisRetry");
            assertEquals(COMMITTED,f.journal.inspect(second));
            v.receive(b,f.b,2);
            assertEquals(Map.of("fuel",93f,"crew",258f,"heavy_machinery",33f,"supplies",84f,"metals",2f),f.b.hold.goods);
        }
        assertEquals(source,f.archived("A").encodeBody());
        if(repair){
            Global.setSector(t.worlds.get(t.room.host));
            var host=channel(t.room.host);
            var card=host.cards().stream().filter(row->row.id().equals(DebrisEvidence.PREFIX+first.id())).findFirst().orElseThrow();
            host.request(card,card.choices().get(0));
            assertEquals(original,f.proofs().get(first.id()));
        }
        if(!blank)for(float n:new float[]{49,46,45}){
            f.a.hold.goods.put("supplies",n);x.setup.a.capture(700+(long)(52-n));
        }
        sync(t,a);
        t.waitFor(()->f.journal.inspect(first)==COMMITTED);
        Global.setSector(t.worlds.get(a));
        var receiver=channel(a);
        String choice=blank?"ARCHIVE_FETCH":"RESTORE_PAIRED_OP";
        java.util.function.Predicate<CareerBoard.Card> offered=row->row.choices().stream().anyMatch(k->choice.equals(k.id()))
                && (blank?row.id().startsWith("fleetArchive:"):row.id().equals(DebrisReturnTransfer.SLOT)&&row.target().equals(first.id()));
        t.waitFor(()->receiver.cards().stream().anyMatch(offered));
        Global.setSector(t.worlds.get(a));
        var card=receiver.cards().stream().filter(offered).findFirst().orElseThrow();
        receiver.request(card,card.choices().stream().filter(k->choice.equals(k.id())).findFirst().orElseThrow());
        t.waitFor(()->!parts(a).isEmpty());
        Global.setSector(t.worlds.get(a));
        if(blank){
            var preview=receiver.cards().stream().filter(k->k.id().equals("fleetArchive:received")).findFirst().orElseThrow();
            receiver.request(preview,preview.choices().stream().filter(k->k.id().equals("ARCHIVE_APPLY")).findFirst().orElseThrow());
        }
        assertEquals(29f,f.a.hold.goods.get("heavy_machinery"),receiver.notice());
        var savedSupplies=blank?51f:45f;
        assertEquals(savedSupplies,f.a.hold.goods.get("supplies"));
        v.receive(a,f.a,3);
        assertEquals(Map.of("fuel",96f,"crew",258f,"heavy_machinery",31f,"supplies",savedSupplies,"metals",8f),f.a.hold.goods);
        assertEquals(250000f,f.a.hold.credits.get());
        assertEquals(original,f.proofs().get(first.id()));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        System.out.println("D17 TCP mode="+mode+" op="+first.id()+" A="+f.a.hold.goods+" B="+f.b.hold.goods
                +" proofCount="+f.proofs().size()+" restoredAt="+f.archived("A").getCapturedAtMillis());
        verifyTerminal(first,original,!mode.equals("original"));
    }
}
