package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.CoopModPlugin;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopLocations;
import coop.save.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisHostJournalTest.with;
import static org.junit.jupiter.api.Assertions.*;

/** RC8 XStream and simulated sectors. Neither a full engine save nor separate game clients. */
class DebrisVisitColdTest {
    final DebrisVisitTcpTest v=new DebrisVisitTcpTest();
    final DebrisFirstVisitTest x=v.x;
    final DebrisNativeTcpTest t=v.t;
    final DebrisHostJournalTest f=v.f;
    @TempDir Path tmp;
    @BeforeEach void open() throws Exception { v.open(); }
    @AfterEach void close() throws Exception { v.close(); }
    static XStream codec() {
        var stream=new XStream(new DomDriver());
        new CoopModPlugin().configureXStream(stream);
        stream.allowTypesByWildcard(new String[]{"coop.save.**","java.util.**","java.lang.**"});
        return stream;
    }
    DebrisHostJournal.Ticket interrupt(int stage) throws Exception {
        return interrupt(stage,3);
    }
    DebrisHostJournal.Ticket interrupt(int stage,int seats) throws Exception {
        var a=v.start(seats);
        v.cut(stage);
        var op=v.offer(a);
        if (stage>=0) {
            v.confirm(a,"coopDebrisRetry");
            assertEquals(1,v.cuts);
        }
        assertEquals(List.of(BEFORE,SEALED,DEBIT,MANIFEST).get(stage+1),f.journal.inspect(op));
        Global.setSector(t.worlds.get(t.room.host));
        return op;
    }
    Path write(DebrisHostJournal.Ticket op) throws Exception {
        var sector=Global.getSector();
        var image=f.archived("A");
        CoopGuestSnapshotStore.writeIntoCurrentSector();
        DebrisVisitSave.before(sector);
        assertFalse(((Map<?,?>)f.host.get(DebrisVisitSave.PINS)).containsKey(op.id()));
        assertTrue(((Map<?,?>)f.host.get(DebrisVisitSave.OBS)).containsKey(op.id()));
        assertSame(image,f.archived("A"));
        var graph=new LinkedHashMap<String,Object>();
        var data=new LinkedHashMap<String,Object>();
        for (var item:f.host.entrySet()) {
            var key=item.getKey();
            if (key.startsWith("coop.career.debris") || key.startsWith("coop.guest") || key.equals("coop.campaignId"))
                data.put(key,key.equals("coop.career.debrisOperations.v1")?
                        new LinkedHashMap<>((Map<?,?>)item.getValue()):item.getValue());
        }
        graph.put("persistentData",data);
        graph.put("terrainMemory",f.world.field.getEntity().getMemoryWithoutUpdate().get(DebrisVisitSave.marker(op.id())));
        graph.put("terrainCursor",SharedDebrisSalvage.cursor(f.world.field,false).wire());
        if(!f.world.terrainValue.isEmpty()){
            var drop=f.world.terrainValue.get(0);
            assertEquals("basic",drop.group);
            graph.put("basic",Integer.toString(drop.value));
            graph.put("width",Float.toHexString(f.world.field.getParams().bandWidthInEngine));
            graph.put("base",Float.toHexString(f.world.field.getParams().baseDensity));
        }
        var path=tmp.resolve(op.id()+"-"+f.journal.inspect(op)+".xml");
        Files.writeString(path,codec().toXML(graph));
        assertTrue(Files.readString(path).contains("coopGuestSnap"));
        assertFalse(Files.readString(path).contains("SharedDebrisSalvageTest"));
        System.out.println("B16 COLD RC8 XStream xml="+Files.size(path)+" bytes hash="+
                coop.handshake.CoopChecksum.sha256Text(Files.readString(path))+" id="+op.id());
        DebrisVisitSave.restore(sector);
        assertSame(f.world.field,((Map<?,?>)f.host.get(DebrisVisitSave.PINS)).get(op.id()));
        return path;
    }
    @SuppressWarnings("unchecked")
    void read(Path path,DebrisHostJournal.Ticket op,int fault) throws Exception {
        var previous=f.archived("A");
        var host=Global.getSector();
        t.closeRoom();
        t.room=null;
        t.worlds.clear();
        CoopGuestSnapshotStore.clear();
        CoopGuestMirrorHandle.clear();
        CoopLocations.invalidate();
        var graph=(Map<String,Object>)codec().fromXML(Files.readString(path));
        var world=new SharedDebrisSalvageTest.World(2);
        if(graph.containsKey("basic")){
            var drop=new com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData();
            drop.group="basic";drop.value=Integer.parseInt((String)graph.get("basic"));
            world.terrainValue.add(drop);
            world.field.getParams().baseDensity=Float.parseFloat((String)graph.get("base"));
            world.field.getParams().bandWidthInEngine=Float.parseFloat((String)graph.get("width"));
        }else world.terrainRandom.add(DebrisNativeTcpTest.drop("metals"));
        var data=world.sector.getPersistentData();
        data.putAll((Map<String,Object>)graph.get("persistentData"));
        var memory=world.field.getEntity().getMemoryWithoutUpdate();
        SharedDebrisSalvage.applyCursor(world.field,SharedDebrisSalvage.Cursor.read((String)graph.get("terrainCursor")),false);
        if (fault!=1) memory.set(DebrisVisitSave.marker(op.id()),graph.get("terrainMemory"));
        if (fault==2) memory.set(DebrisVisitSave.marker(op.id()),UUID.randomUUID().toString());
        if (fault==3) world.field.getParams().density-=0.01f;
        if (fault==4) world.terrainRandom.get(0).chances+=1;
        if (fault==5) data.put(DebrisHostRecovery.BRANCH,"another");
        if (fault==6) data.remove(DebrisVisitSave.OBS);
        if (fault==7) CareerBoard.table(data,"debrisVisitSaves").put(op.id(),"changed");
        if (fault==8) CareerBoard.table(data,"debrisNativeResults").remove(op.id());
        if (fault==9) data.remove("coop.guestSnapshots.lastComplete.v1");
        if (fault==10) {
            data.remove(DebrisVisitSave.OBS);
            ((Map<String,Object>)data.get(DebrisVisitSave.PINS)).put(op.id(),world.field);
        }
        var sector=with(SectorAPI.class,host,Map.of("getPersistentData",data,"getAllLocations",List.of(world.location)));
        Global.setSector(sector);
        f.host=data;
        f.world=world;
        DebrisVisitSave.loaded(sector);
        DebrisVisitSave.restore(sector);
        f.journal=new DebrisHostJournal(data,op.campaign(),op.branch());
        if (fault!=9) {
            assertNotSame(previous,f.archived("A"));
            assertEquals(previous.encodeBody(),f.archived("A").encodeBody());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void saveReadReconnectByOriginalHolderAtEachBoundary(int stage) throws Exception {
        var op=interrupt(stage);
        var proof=f.proofs().get(op.id());
        var before=f.journal.inspect(op);
        var path=write(op);
        read(path,op,0);
        assertEquals(before,f.journal.inspect(op));
        var a=x.connect(3);
        v.confirm(a,"salSalvage");
        assertEquals(COMMITTED,f.journal.inspect(op));
        assertEquals(proof,f.proofs().get(op.id()));
        v.receive(a,f.a,1);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"ore",20f,"metals",5f),f.a.hold.goods);
        assertEquals(1,f.proofs().size());
        assertTrue(f.world.field.isScavenged());
        for (int i=0;i<2;i++) {
            DebrisHostRecovery.resume(f.host,"campaign","seed","A",op.id(),true,()->true);
            var blank=f.new Guest("A",false);
            blank.restore(f.archived("A"));
            assertEquals(f.a.hold.goods,blank.hold.goods);
            assertTrue(blank.cards().isEmpty());
        }
        System.out.println("B16 COLD stage="+before+" -> COMMITTED originalHolder=true H+2 reconnectTCP=true goods="+f.a.hold.goods);
    }
    @ParameterizedTest @ValueSource(ints={1,2,3,4,5,6,7,9,10})
    void mismatchedOrMissingObservationsCannotRebind(int fault) throws Exception {
        var op=interrupt(1);
        var path=write(op);
        read(path,op,fault);
        var old=CareerBoard.table(f.host,"debrisOperations").get(op.id());
        assertEquals(RECONCILING,f.journal.inspect(op));
        DebrisHostRecovery.resume(f.host,"campaign","seed","A",op.id(),true,()->true);
        assertEquals(old,CareerBoard.table(f.host,"debrisOperations").get(op.id()));
        var notice=DebrisEvidence.cards(f.host,"H",true).get(0);
        assertTrue(notice.choices().isEmpty());
        assertEquals(op.id(),notice.target());
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(f.world.field.isScavenged());
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(f.a.cards().isEmpty());
    }
    @Test void delayedFieldLookupCanReleaseAProvenUnansweredOffer() throws Exception {
        var op=interrupt(-1);
        var path=write(op);
        read(path,op,1);
        var orders=new DebrisVisitReservations();
        orders.tick(f.host,0L);
        assertEquals(RECONCILING,f.journal.inspect(op));
        var graph=(Map<?,?>)codec().fromXML(Files.readString(path));
        f.world.field.getEntity().getMemoryWithoutUpdate().set(DebrisVisitSave.marker(op.id()),graph.get("terrainMemory"));
        DebrisVisitSave.restore(Global.getSector());
        orders.check(f.host,"A","new",50L);
        assertEquals(ABORTED,f.journal.inspect(op));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
    }
    @Test void interruptedHostSaveCanBeAbandonedAndRetried() throws Exception {
        var op=interrupt(1);
        var host=Global.getSector();
        DebrisVisitSave.before(host);
        assertEquals(RECONCILING,f.journal.inspect(op));
        DebrisVisitSave.restore(host);
        assertEquals(DEBIT,f.journal.inspect(op));
        var path=write(op);
        read(path,op,0);
        assertEquals(DEBIT,f.journal.inspect(op));
    }
    @Test void unansweredOfferOnReloadHasNoAuthorityToPost() throws Exception {
        var op=interrupt(-1);
        var path=write(op);
        read(path,op,0);
        assertEquals(BEFORE,f.journal.inspect(op));
        new DebrisVisitReservations().tick(f.host,0L);
        assertEquals(ABORTED,f.journal.inspect(op));
        assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(f.archived("A")));
        assertTrue(f.proofs().isEmpty());
    }
    @Test void missingProofAfterReadStaysIsolatedUntilHostUsesMatchingBackup() throws Exception {
        var op=interrupt(1);
        var proof=f.proofs().get(op.id());
        var path=write(op);
        read(path,op,8);
        assertEquals(RECONCILING,f.journal.inspect(op));
        var charged=f.archived("A").encodeBody();
        DebrisHostRecovery.resumePosted(f.host,"campaign","seed","A",()->true);
        assertEquals(charged,f.archived("A").encodeBody());
        assertFalse(f.world.field.isScavenged());
        var card=DebrisEvidence.cards(f.host,"H",true).get(0);
        var choice=card.choices().get(0);
        DebrisEvidence.request(f.host,"A",false,card,choice);
        assertNull(f.proofs().get(op.id()));
        assertTrue(DebrisEvidence.request(f.host,"H",true,card,choice).contains("已补回"));
        assertEquals(proof,f.proofs().get(op.id()));
        assertEquals(DEBIT,f.journal.inspect(op));
        DebrisHostRecovery.resumePosted(f.host,"campaign","seed","A",()->true);
        assertEquals(COMMITTED,f.journal.inspect(op));
        var blank=f.new Guest("A",false);
        blank.restore(f.archived("A"));
        assertEquals(986f,blank.hold.resources());
        assertEquals(1,blank.cards().size());
        assertEquals("打捞物资已入舱",blank.claim(blank.cards().get(0)));
        assertEquals(5f,blank.hold.goods.get("metals"));
        assertEquals(1,f.proofs().size());
    }
}
