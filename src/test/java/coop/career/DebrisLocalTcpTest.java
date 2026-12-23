package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournalTest.with;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class DebrisLocalTcpTest {
    final DebrisVisitTcpTest v=new DebrisVisitTcpTest();
    final DebrisFirstVisitTest x=v.x;
    final DebrisNativeTcpTest t=v.t;
    final DebrisHostJournalTest f=v.f;
    DebrisHostJournalTest.Guest local;
    MissionTcpRoom312.End h,a;
    SectorAPI sector;
    @BeforeEach void open() throws Exception {
        v.open();
        a=v.start(3);
        h=t.room.host;
        local=f.new Guest(h.id(),true);
        var ui=proxy(CampaignUIAPI.class,(n,args)->"getCurrentInteractionDialog".equals(n)?x.dialogs.get(h.id()):null);
        var fleet=with(CampaignFleetAPI.class,local.sector.getPlayerFleet(),
                Map.of("getStats",local.actor.getStats(),"getContainingLocation",f.world.location));
        f.host=local.sector.getPersistentData();
        f.host.put("coop.localPlayerId",h.id());
        f.host.put("coop.seedString","seed");
        f.host.put("coop.campaignId","campaign");
        sector=with(SectorAPI.class,local.sector,Map.of("getPlayerFleet",fleet,"getCampaignUI",ui,
                "getEconomy",t.worlds.get(h).getEconomy(),"getAllLocations",List.of(f.world.location),"getScripts",List.of()));
        t.worlds.put(h,sector);
        target(0);
    }
    void target(int index) {
        x.dialogs.remove(h.id());
        var field=f.world.fields.get(index);
        var mem=field.getEntity().getMemoryWithoutUpdate();
        mem.set(MemFlags.SALVAGE_DEBRIS_FIELD,field);
        x.nativeTargets.put(h.id(),proxy(SectorEntityToken.class,(n,args)->switch (n) {
            case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
            case "getMemoryWithoutUpdate","getMemory" -> mem;
            default -> null;
        }));
    }
    @AfterEach void close() throws Exception { v.close(); }
    void check() throws Exception {
        assertFalse(CoopDebrisCargo.localHold(f.host));
        assertFalse(f.host.containsKey(DebrisLocalVisit.ACTIVE));
        assertNull(CoopGuestSnapshotStore.lastComplete(f.host,h.id()));
        assertNull(CoopGuestSnapshotStore.latest(h.id()));
        assertEquals(1000f,f.a.hold.resources());
        assertEquals(1000f,f.b.hold.resources());
        assertTrue(f.world.field.isScavenged());
        var cards=WreckLootReceipts.cards(sector,local.transfers,h.id());
        assertEquals(1,cards.size());
        for (int n=0;n<2;n++) WreckLootReceipts.claim(sector,local.transfers,h.id(),cards.get(0),"CLAIM");
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f),local.hold.goods);
        assertEquals(1,f.proofs().size());
        var after=Map.copyOf(local.hold.goods);
        assertFalse(x.click(h,"coopDebrisRetry").contains("已结算"));
        assertEquals(after,local.hold.goods);
        System.out.println("B16 HOST privateImage=true noGuestSlot=true owner="+h.id()+" cargo="+after);
    }
    @Test void hostOwnShipThenDifferentField() throws Exception {
        var msg=x.click(h,"salSalvage");
        assertTrue(msg.contains("已结算"),msg);
        check();
        target(1);
        var next=x.click(h,"salSalvage");
        assertTrue(next.contains("已结算"),next);
        assertEquals(2,f.proofs().size());
    }
    @Test void hostCannotTakeAnUnansweredGuestOffer() throws Exception {
        var op=v.offer(a);
        assertFalse(x.click(h,"salSalvage").contains("已结算"));
        assertFalse(f.host.containsKey(DebrisLocalVisit.ACTIVE));
        assertEquals(DebrisHostJournal.Step.BEFORE,f.journal.inspect(op));
        assertEquals(1000f,local.hold.resources());
        assertTrue(f.proofs().isEmpty());
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void interruptedHostRetriesSameOperation(int stage) throws Exception {
        f.host.put("coop.career.debrisOperations.v1",new LinkedHashMap<String,String>() {
            @Override public String put(String id,String raw) {
                var old=super.put(id,raw);
                var row=CoopDebrisFence.checked(raw);
                if (v.cuts==0 && switch(stage) {
                    case 0 -> "SEALED".equals(row.get("native")) && !row.containsKey("inline");
                    case 1 -> row.containsKey("emptyAfterDebit");
                    case 2 -> row.containsKey("writingField");
                    default -> "COMMITTED".equals(row.get("state"));
                }) {
                    v.cuts++;
                    throw new IllegalStateException("B16_LOCAL_CUT_"+stage);
                }
                return old;
            }
        });
        assertTrue(x.click(h,"salSalvage").contains("待核"));
        assertEquals(1,v.cuts);
        assertTrue(CoopDebrisCargo.localHold(f.host));
        var proof=Map.copyOf(f.proofs());
        assertEquals(1,proof.size());
        assertEquals(1000f,local.hold.resources());
        // Save the persistent order, local hold, private complete image and independent terrain mark.
        DebrisVisitSave.before(sector);
        var key=proof.keySet().iterator().next();
        assertTrue(((Map<?,?>)f.host.get(DebrisVisitSave.PINS)).isEmpty());
        var graph=new LinkedHashMap<String,Object>();
        for (var entry:f.host.entrySet()) {
            String name=entry.getKey();
            if (name.startsWith("coop.career.debris") || name.contains("debrisHold"))
                graph.put(name, name.endsWith("Operations.v1")?new LinkedHashMap<>((Map<?,?>)entry.getValue()):entry.getValue());
        }
        var xml=DebrisVisitColdTest.codec().toXML(graph);
        var copy=(Map<?,?>)DebrisVisitColdTest.codec().fromXML(xml);
        for (var e:copy.entrySet()) f.host.put((String)e.getKey(),e.getValue());
        assertNotSame(graph.get(DebrisLocalVisit.IMAGE),f.host.get(DebrisLocalVisit.IMAGE));
        DebrisVisitSave.loaded(sector);
        if (stage==1) {
            f.proofs().remove(key);
            assertTrue(x.click(h,"coopDebrisRetry").contains("待核"));
            assertEquals(1000f,local.hold.resources());
            var card=DebrisEvidence.cards(f.host,h.id(),true).get(0);
            assertTrue(DebrisEvidence.request(f.host,h.id(),true,card,card.choices().get(0)).contains("已补回"));
        }
        assertTrue(x.click(h,"coopDebrisRetry").contains("已结算"));
        assertEquals(proof,f.proofs());
        check();
    }
}
