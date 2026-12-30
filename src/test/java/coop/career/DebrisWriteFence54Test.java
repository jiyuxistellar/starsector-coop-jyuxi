package coop.career;

import com.fs.starfarer.api.Global;
import coop.save.CoopDebrisArchive;
import coop.save.CoopGuestSnapshotStore;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static org.junit.jupiter.api.Assertions.*;

/** Failed writes in a controlled B16 order. No inference about a historical campaign. */
class DebrisWriteFence54Test {
    static final String OPS="coop.career.debrisOperations.v1";
    static final String PROOF="coop.career.debrisNativeResults.v1";
    static final String BACKUP="coop.career.debrisResultCopies.v1";

    static final class Lost<V> extends LinkedHashMap<String,V> {
        final String match;
        boolean lost;
        Lost(String match) {this.match=match;}
        boolean drop(V v) {
            if(lost || !match.isEmpty() && !v.toString().contains(match))return false;
            return lost=true;
        }
        @Override public V put(String k,V v){return drop(v)?get(k):super.put(k,v);}
        @Override public V putIfAbsent(String k,V v){return drop(v)?get(k):super.putIfAbsent(k,v);}
    }

    @ParameterizedTest @ValueSource(strings={"primary","backup","abort","terrain","commit"})
    void nextBusinessEffectRequiresReadback(String cut)throws Exception {
        var f=new DebrisHostJournalTest();f.setUp();
        try {
            String key=switch(cut){case "primary"->PROOF;case "backup"->BACKUP;default->OPS;};
            var table=new Lost<String>(switch(cut){case "abort"->"ABORTED";case "terrain"->"writingField";
                    case "commit"->"COMMITTED";default->"";});
            f.host.put(key,table);
            var t=f.ticket;
            var j=new DebrisHostJournal(f.host,t.campaign(),t.branch());
            j.reserve(t,f.a.actor,f.world.field);
            if("abort".equals(cut)){
                assertThrows(IllegalStateException.class,()->j.cancel(t));
                assertTrue(table.lost);
                assertEquals(BEFORE,j.inspect(t));
                assertEquals(ABORTED,j.cancel(t));
                assertEquals(0,f.rolls.get());
                assertTrue(f.proofs().isEmpty());
                return;
            }
            if(key.equals(OPS))j.calculate(t,f.a.actor,f.target(0,true));
            else {
                assertThrows(IllegalStateException.class,()->j.calculate(t,f.a.actor,f.target(0,true)));
                assertTrue(table.lost);
                assertEquals(SEALED,j.inspect(t));
                assertEquals(new CoopDebrisArchive.Materials(500,500),CoopDebrisArchive.materials(f.archived("A")));
            }
            assertEquals(DEBIT,j.advance(t));
            assertEquals(MANIFEST,j.advance(t));
            if(key.equals(OPS)){
                assertThrows(IllegalStateException.class,()->j.advance(t));
                assertTrue(table.lost);
                assertEquals("commit".equals(cut),f.world.field.isScavenged());
                assertEquals(MANIFEST,j.inspect(t));
            }
            assertEquals(COMMITTED,j.advance(t));
            assertEquals(COMMITTED,j.advance(t));
            assertEquals(1,f.rolls.get());
            assertEquals(1,f.proofs().size());
            assertEquals(f.proofs(),f.host.get(BACKUP));
            assertEquals(new CoopDebrisArchive.Materials(497,489),CoopDebrisArchive.materials(f.archived("A")));
            var blank=f.new Guest("A",false);blank.restore(f.archived("A"));
            assertEquals(3,blank.cards().size());
        } finally { f.cleanUp(); }
    }

    @TempDir Path tmp;
    @ParameterizedTest @ValueSource(strings={"save","restore","repair","rejected"})
    void witnessOrBackupSurvivesLossForSameTicket(String cut)throws Exception{
        var c=new DebrisVisitColdTest();c.tmp=tmp;c.open();
        try {
            var op=c.interrupt(1);
            var f=c.f;var host=Global.getSector();
            String proof=f.proofs().get(op.id());
            String charged=f.archived("A").encodeBody();
            if("save".equals(cut)){
                var failed=new Lost<String>("");f.host.put(DebrisVisitSave.OBS,failed);
                assertThrows(IllegalStateException.class,()->DebrisVisitSave.before(host));
                assertTrue(failed.lost);
                DebrisVisitSave.restore(host);
                assertEquals(DEBIT,f.journal.inspect(op));
                f.host.put(DebrisVisitSave.OBS,new LinkedHashMap<>(failed));
            } else if("restore".equals(cut)){
                DebrisVisitSave.before(host);
                var failed=new Lost<Object>("");
                f.host.put(DebrisVisitSave.PINS,failed);
                DebrisVisitSave.restore(host);
                assertTrue(failed.lost);
                assertTrue(((Map<?,?>)f.host.get(DebrisVisitSave.OBS)).containsKey(op.id()));
                assertNotNull(f.world.field.getEntity().getMemoryWithoutUpdate().get(DebrisVisitSave.marker(op.id())));
                DebrisVisitSave.restore(host);
                assertSame(f.world.field,failed.get(op.id()));
                f.host.put(DebrisVisitSave.PINS,new LinkedHashMap<>(failed));
                f.journal=new DebrisHostJournal(f.host,op.campaign(),op.branch());
                assertEquals(DEBIT,f.journal.inspect(op));
            }
            c.read(c.write(op),op,0);
            assertEquals(charged,f.archived("A").encodeBody());
            if(Set.of("repair","rejected").contains(cut)){
                var failed=new Lost<String>("");
                f.host.put("repair".equals(cut)?PROOF:"coop.career.debrisRejectedResults.v1",failed);
                if("rejected".equals(cut))f.proofs().put(op.id(),"corrupt");
                var card=DebrisEvidence.cards(f.host,"H",true).get(0);
                var choice=card.choices().get(0);
                var answer=DebrisEvidence.request(f.host,"H",true,card,choice);
                assertTrue(failed.lost);
                assertFalse(answer.startsWith("已补回"),answer);
                assertEquals("repair".equals(cut)?null:"corrupt",f.proofs().get(op.id()));
                assertEquals(charged,f.archived("A").encodeBody());
                assertTrue(DebrisEvidence.request(f.host,"H",true,card,choice).startsWith("已补回"));
                if("rejected".equals(cut))assertTrue(failed.containsValue("corrupt"));
            }
            assertEquals(proof,f.proofs().get(op.id()));
            var a=c.x.connect(3);
            c.v.confirm(a,"salSalvage");
            assertEquals(COMMITTED,f.journal.inspect(op));
            c.v.receive(a,f.a,1);
            assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"ore",20f,"metals",5f),f.a.hold.goods);
            DebrisHostRecovery.resume(f.host,"campaign","seed","A",op.id(),true,()->true);
            var blank=f.new Guest("A",false);blank.restore(f.archived("A"));
            assertEquals(f.a.hold.goods,blank.hold.goods);
            assertTrue(blank.cards().isEmpty());
            assertEquals(Map.of(op.id(),proof),f.proofs());
        } finally { c.close(); }
    }

    @ParameterizedTest @ValueSource(strings={"pin","operation"})
    void failedInitialRegistrationIsNotAnIssuedOrder(String cut)throws Exception {
        var c=new DebrisLocalTcpTest();
        c.open();
        try {
            var failed=new Lost<Object>("");
            c.f.host.put("pin".equals(cut)?DebrisVisitSave.PINS:OPS,failed);
            var before=Map.copyOf(c.local.hold.goods);
            assertFalse(c.x.click(c.h,"salSalvage").contains("已结算"));
            assertTrue(failed.lost);
            assertEquals(before,c.local.hold.goods);
            assertFalse(c.f.host.containsKey(DebrisLocalVisit.ACTIVE));
            assertFalse(c.f.host.containsKey(DebrisLocalVisit.IMAGE));
            assertTrue(((Map<?,?>)c.f.host.get(DebrisVisitSave.PINS)).isEmpty());
            assertTrue(CareerBoard.table(c.f.host,"debrisOperations").isEmpty());
            assertFalse(c.f.world.field.isScavenged());
            assertTrue(c.f.proofs().isEmpty());
            assertTrue(c.x.click(c.h,"salSalvage").contains("已结算"));
            c.check();
        } finally {c.close();}
    }

    @ParameterizedTest @ValueSource(strings={CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,CoopGuestSnapshotStore.PERSISTENT_KEY})
    void originalManifestStaysPendingUntilBothApplicableSlotsReadBack(String key)throws Exception {
        var f=new DebrisHostJournalTest();
        f.setUp();
        try {
            var t=f.ticket;
            var a=f.archived("A");
            var b=f.archived("B");
            f.host.put(CoopGuestSnapshotStore.PERSISTENT_KEY,a);
            f.host.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,Map.of("A",a,"B",b));
            f.stage();
            assertEquals(DEBIT,f.journal.advance(t));
            assertEquals(MANIFEST,f.journal.advance(t));
            var posted=f.archived("A");
            var failed=new LinkedHashMap<String,Object>(f.host){
                boolean lost;
                @Override public Object put(String k,Object v) {
                    if(!lost && key.equals(k)){lost=true;return get(k);}
                    return super.put(k,v);
                }
            };
            var j=new DebrisHostJournal(failed,t.campaign(),t.branch());
            assertThrows(IllegalStateException.class,()->j.advance(t));
            assertTrue(failed.lost);
            assertEquals(MANIFEST,j.inspect(t));
            assertSame(posted,CoopGuestSnapshotStore.lastComplete(failed,"A"));
            assertEquals(COMMITTED,j.advance(t));
            assertEquals(COMMITTED,j.advance(t));
            assertSame(posted,failed.get(CoopGuestSnapshotStore.PERSISTENT_KEY));
            assertSame(posted,CoopGuestSnapshotStore.archived(failed,"A",false));
            assertSame(b,CoopGuestSnapshotStore.archived(failed,"B",false));
            assertEquals(1,f.rolls.get());
            var blank=f.new Guest("A",false);blank.restore(posted);
            assertEquals(3,blank.cards().size());
            assertEquals(986f,blank.hold.resources());
        } finally {f.cleanUp();}
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void interruptedRepairKeepsTheBackupAndReportsItsActualResult(boolean written)throws Exception {
        var d=new DebrisD17HandoffTest();
        d.open();
        try {
            d.cut();
            var f=d.f;
            var prior=f.archived("A").encodeBody();
            f.host.put(PROOF,new LinkedHashMap<String,String>(){
                boolean failed;
                @Override public String put(String key,String value){
                    if(failed)return super.put(key,value);
                    failed=true;
                    if(written)super.put(key,value);
                    throw new IllegalStateException("B16 receipt write fault");
                }
            });
            var card=DebrisEvidence.cards(f.host,"H",true).get(0);
            var choice=card.choices().get(0);
            String answer=DebrisEvidence.request(f.host,"H",true,card,choice);
            assertEquals(written,answer.startsWith("已补回"));
            assertEquals(d.original,CareerBoard.table(f.host,"debrisResultCopies").get(f.ticket.id()));
            if(!written)assertTrue(DebrisEvidence.request(f.host,"H",true,card,choice).startsWith("已补回"));
            assertEquals(prior,f.archived("A").encodeBody());
            assertEquals(d.original,f.proofs().get(f.ticket.id()));
            var t=f.ticket;
            var j=new DebrisHostJournal(f.host,t.campaign(),t.branch());
            assertEquals(DEBIT,j.inspect(t));
            assertEquals(MANIFEST,j.advance(t));
            assertEquals(COMMITTED,j.advance(t));
            assertEquals(COMMITTED,j.advance(t));
            assertEquals(new CoopDebrisArchive.Materials(258,29),CoopDebrisArchive.materials(f.archived("A")));
        } finally {d.close();}
    }
}
