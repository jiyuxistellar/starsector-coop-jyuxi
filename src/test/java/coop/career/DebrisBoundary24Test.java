package coop.career;
import java.nio.file.*;
import java.util.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.net.CoopJson;
import coop.save.*;
import coop.save.CoopDebrisArchive.Materials;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static coop.career.DebrisHostJournal.Step.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisBoundary24Test {
    @TempDir Path temp;
    @Test void originalSealedNonzeroOrderReadOnly() throws Exception {
        var lines=Files.readAllLines(Path.of("src/test/resources/room33/D12-176.order"));
        var op=CoopDebrisFence.checked(lines.get(1));
        var raw=lines.get(2);
        var ticket=(String)op.get("ticket");
        var result=DebrisEvidence.verified(ticket,op,raw);
        assertEquals("COMMITTED",op.get("state"));
        assertEquals(new Materials(316,63),Materials.read(op.get("inventory")));
        assertEquals(new Materials(0,5),Materials.read(result.get("debit")));
        assertEquals(result.get("charged"),op.get("emptyAfterDebit"));
        assertNotEquals(result.get("charged"),result.get("posted"));
        var amounts=new TreeMap<String,Long>();var ids=new HashSet<String>();
        for(var obj:(List<?>)CoopJson.parseObject((String)result.get("batch")).get("assets")){
            var item=(Map<?,?>)obj;
            assertEquals(op.get("owner"),item.get("player"));
            assertTrue(ids.add((String)item.get("id")));
            assertNull(amounts.put((String)item.get("item"),(Long)item.get("qty")));
        }
        assertEquals(Map.of("supplies",22L,"fuel",20L,"heavy_machinery",1L,"metals",42L),amounts);
        assertThrows(IllegalStateException.class,()->DebrisEvidence.verified(ticket,op,raw+" "));
        assertThrows(IllegalStateException.class,()->DebrisEvidence.verified(ticket+"/other",op,raw));
        System.out.println("B16 D12/176 source="+lines.get(0)+" charged="+result.get("charged")+" posted="+result.get("posted")+" goods="+amounts);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"2,false","2,true","3,false","3,true"})
    void sameTicketObservations(int seats,boolean blank) throws Exception {
        var device=new DebrisDeviceTcpTest();device.temp=temp;device.open();
        var c=device.c;
        try{
            var f=c.f;
            f.a.hold.goods.put("crew",316f);f.a.hold.goods.put("heavy_machinery",63f);
            for(var w:List.of(f.world,c.x.setup.a.map,c.x.setup.b.map)){
                w.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,-5792447049969895686L);
                w.field.getParams().density=0x1.08fc6ep-1f;
                w.field.getParams().bandWidthInEngine=509.54767f;w.field.getParams().baseDensity=1f;
            }
            var a=c.v.start(seats);
            var basic=new com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData();
            basic.group="basic";basic.value=7547;
            f.world.terrainValue.add(basic);f.world.terrainRandom.clear();
            var t=c.t;var initial=t.worlds.get(t.room.host);var economy=DebrisHistoricTerrainTest.prices();
            t.worlds.put(t.room.host,DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,
                    t.worlds.get(t.room.host),Map.of("getEconomy",economy)));
            c.v.cut(0);var op=c.v.offer(a);c.v.confirm(a,"coopDebrisRetry");
            t.worlds.put(t.room.host,initial);
            Global.setSector(t.worlds.get(t.room.host));
            assertEquals(SEALED,f.journal.inspect(op));
            var proof=f.proofs().get(op.id());
            var loss=Materials.read(CoopJson.parseObject(proof).get("debit"));
            System.out.println("B16 recorded "+loss+" "+CoopJson.parseObject(proof).get("batch"));
            assertEquals(new Materials(0,5),loss);
            var inputs=new TreeMap<>(Map.of("crew",316f,"heavy_machinery",63f,"ore",20f));
            var output=new TreeMap<>(Map.of("crew",316f,"heavy_machinery",59f,"ore",20f,
                    "metals",42f,"supplies",22f,"fuel",20f));
            assertEquals(inputs,f.a.hold.goods);
            for(var stage:List.of(SEALED,DEBIT,MANIFEST)){
                assertEquals(stage,f.journal.inspect(op));
                var shot=f.archived("A");
                assertEquals(new Materials(316,stage==SEALED?63:58),CoopDebrisArchive.materials(shot));
                var manifest=CoopGuestFleetImage.portableSalvage(shot);
                assertEquals(stage!=MANIFEST,manifest.isEmpty());
                var file=c.write(op);
                System.out.println("B16-CUT id="+op.id()+" seats="+seats+" blank="+blank+" phase="+stage
                        +" hash="+CoopDebrisArchive.fingerprint(shot)+" posted="+!manifest.isEmpty());
                export(file,op.id()+"-"+stage);
                c.read(file,op,stage==DEBIT && blank?8:0);
                if(stage==DEBIT && blank){
                    assertEquals(RECONCILING,f.journal.advance(op));
                    assertFalse(f.journal.restoreEvidence(op,proof+" "));
                    assertEquals(shot.encodeBody(),f.archived("A").encodeBody());
                    var card=DebrisEvidence.cards(f.host,"H",true).stream().filter(o->o.id().equals(DebrisEvidence.PREFIX+op.id())).findFirst().orElseThrow();
                    assertTrue(DebrisEvidence.request(f.host,"H",true,card,card.choices().get(0)).contains("已补回"));
                }
                assertEquals(stage,f.journal.inspect(op));
                assertEquals(proof,f.proofs().get(op.id()));
                if(stage==DEBIT && seats==3){
                    c.x.dialogs.clear();
                    f.b=device.fresh("B",true);
                    c.x.setup.b=new DebrisFleetBindingTest.Endpoint(f,f.b);
                    c.x.setup.b.map.field.getParams().baseDensity=1f;
                    c.x.setup.b.map.field.getParams().density=f.world.field.getParams().density;
                    c.x.setup.b.map.field.getParams().bandWidthInEngine=509.54767f;
                    c.x.connect(3);
                    var b=t.room.ends.get(2);
                    assertEquals("REFUSED",c.x.request(b).get("state"));
                    Global.setSector(t.worlds.get(t.room.host));
                    t.same.addStock();
                    var second=c.v.offer(b);
                    c.v.confirm(b,"coopDebrisRetry");
                    assertEquals(COMMITTED,f.journal.inspect(second));
                    c.v.receive(b,f.b,2);
                    assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"supplies",7f,"metals",2f),f.b.hold.goods);
                    assertEquals(shot.encodeBody(),f.archived("A").encodeBody());
                    Global.setSector(t.worlds.get(t.room.host));
                }
                if(stage==SEALED)assertEquals(DEBIT,f.journal.advance(op));
                if(stage==DEBIT)assertEquals(MANIFEST,f.journal.advance(op));
            }
            c.x.dialogs.clear();
            if(blank)f.a=device.fresh("A",false);
            c.x.setup.a=new DebrisFleetBindingTest.Endpoint(f,f.a);
            var back=c.x.connect(seats);
            if(blank){
                var receiver=DebrisTcpHarness.channel(back);
                assertTrue(f.a.hold.goods.isEmpty());
                t.sync(back,back.session.peerSessionId());
                t.waitFor(()->f.journal.inspect(op)==COMMITTED);
                device.applyArchive(back,receiver);
            }else c.v.confirm(back,"salSalvage");
            assertEquals(COMMITTED,f.journal.inspect(op));
            assertEquals(58f,f.a.hold.goods.get("heavy_machinery"));
            c.v.receive(back,f.a,4);
            assertEquals(output,f.a.hold.goods);
            assertEquals(1000f,f.a.hold.credits.get());
            assertEquals(proof,f.proofs().get(op.id()));
            assertEquals(seats==3?2:1,f.proofs().size());
            assertEquals(COMMITTED,f.journal.advance(op));
            device.terminalRead(op,seats==3);
            export(temp.resolve("after-claims.xml"),op.id()+"-RECEIVED");
            System.out.println("B16-RETURN id="+op.id()+" seats="+seats+" blank="+blank+" receipts=4 repeat=0 "+output);
        } finally{device.close();}
    }

    // Synthetic XStream test records only. Keep the exact cuts for independent verification.
    private static void export(Path file,String id) throws Exception {
        var out=System.getProperty("coop.test.cutDir");
        if(out!=null) Files.copy(file,Files.createDirectories(Path.of(out)).resolve(id+".xml"));
    }
}
