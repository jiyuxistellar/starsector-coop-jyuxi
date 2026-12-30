package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Reconstruction of the 1270 native inputs. Order, dispatch and depletion are controlled. */
class DebrisSpecialCursor53Test {
    private final com.fs.starfarer.api.SettingsAPI settings=Global.getSettings();
    @BeforeEach void prepare(){Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setSettings(settings);}

    @ParameterizedTest @ValueSource(strings={"beforeDebit","afterDebit","afterManifest"})
    void specialAttachedAfterRegistrationMustNotBeErasedByJournalCommit(String cut)throws Exception {
        var fixture=new DebrisD17HandoffTest();fixture.open();
        try {
            var f=fixture.f;
            fixture.pair(f.ticket,f.a);
            var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
            var cursor=SharedDebrisSalvage.cursor(f.world.field,false);
            if(!cut.equals("beforeDebit"))assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.advance(f.ticket));
            if(cut.equals("afterManifest"))assertEquals(DebrisHostJournal.Step.MANIFEST,f.journal.advance(f.ticket));
            var a=f.archived("A").encodeBody();
            var special=new Object();mem.set(SPECIAL,special);
            assertEquals(DebrisHostJournal.Step.RECONCILING,f.journal.advance(f.ticket));
            assertSame(special,mem.get(SPECIAL));
            assertEquals(cursor,SharedDebrisSalvage.cursor(f.world.field,false));
            assertEquals(a,f.archived("A").encodeBody());
            mem.unset(SPECIAL); // remove only the injected concurrent mutation
            if(cut.equals("beforeDebit"))assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.advance(f.ticket));
            if(!cut.equals("afterManifest"))assertEquals(DebrisHostJournal.Step.MANIFEST,f.journal.advance(f.ticket));
            assertEquals(DebrisHostJournal.Step.COMMITTED,f.journal.advance(f.ticket));
            assertEquals(1,f.proofs().size());
        }finally{fixture.close();}
    }
    // The synthetic system is deliberately outside the persistent world index.
    // A separate permanent system makes cold identity reconstruction available.
    static String stamp(SharedDebrisSalvageTest.World w){
        var indexed=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.StarSystemAPI.class,(n,args)->switch(n){
            case "getId"->"permanent";
            case "getPlanets","getEntitiesWithTag","getAllEntities","getCustomEntities"->List.of();
            case "getLocation"->new org.lwjgl.util.vector.Vector2f(50f,40f);
            default->null;
        });
        var sector=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,w.sector,
                Map.of("getStarSystems",List.of(indexed)));
        return DebrisTransmitter.stamp(sector);
    }
    static final long SEED=-359216493168868283L;
    static final String SPECIAL=MemFlags.SALVAGE_SPECIAL_DATA;
    static final SharedDebrisSalvage.Cursor END=new SharedDebrisSalvage.Cursor(0f,389L,true);
    static Object arm(SharedDebrisSalvageTest.World world) {
        var t=new TransmitterTrapSpecialData();t.prob=.5f;t.nearbyFleetFaction="remnant";
        t.minRange=2500;t.maxRange=5000;t.useAllFleetsInRange=true;
        t.params=new FleetParamsV3();t.params.combatPts=40;t.params.factionId="remnant";t.params.fleetType="patrolSmall";
        world.originalId="1270";
        var mem=world.field.getEntity().getMemoryWithoutUpdate();
        mem.set(MemFlags.SALVAGE_SEED,SEED);mem.set(SPECIAL,t);
        return t;
    }

    @ParameterizedTest @ValueSource(strings={"late","first","missing","other","changed"})
    void ordinarySnapshotCannotSubstituteForAReceipt(String order) {
        var prior=Global.getSector();
        try {
            var h=new SharedDebrisSalvageTest.World(2);
            var a=new SharedDebrisSalvageTest.World(2);
            Global.setSector(h.sector);
            arm(h);
            var input=DebrisTransmitter.request(h.field);
            var id=DebrisTransmitter.key(input);
            var count=new java.util.concurrent.atomic.AtomicInteger();
            var rows=CareerBoard.table(h.sector.getPersistentData(),DebrisTransmitter.TABLE);
            var reply=DebrisTransmitter.dispatch(rows,id,input,"A",DebrisTransmitter.triggered(SEED,.5f),count::incrementAndGet);
            DebrisTransmitter.apply(h.sector,reply);
            assertEquals(1,count.get());
            for(var field:h.fields)SharedDebrisSalvage.applyCursor(field,END,true);
            var page=h.salvage.snapshots(h.location).get(0);
            Global.setSector(a.sector);
            var mem=a.field.getEntity().getMemoryWithoutUpdate();
            var attachment=arm(a);
            if("changed".equals(order))((TransmitterTrapSpecialData)attachment).params.combatPts=120;
            if("other".equals(order)){attachment=new Object();mem.set(SPECIAL,attachment);}
            var before=SharedDebrisSalvage.cursor(a.field,false);
            if("first".equals(order))DebrisTransmitter.apply(a.sector,reply);
            a.salvage.applySnapshot(page);
            a.salvage.applySnapshot(page);
            System.out.println("N13 order="+order+" 1270 after first pages="+SharedDebrisSalvage.cursor(a.field,false)
                    +" special="+mem.contains(SPECIAL)+" adjacent="+SharedDebrisSalvage.cursor(a.fields.get(1),false));
            assertEquals(END,SharedDebrisSalvage.cursor(a.fields.get(1),false));
            if(!"first".equals(order)){
                assertEquals(before,SharedDebrisSalvage.cursor(a.field,false));
                assertSame(attachment,mem.get(SPECIAL));
                assertFalse(mem.contains("$scavenged"));
                if("missing".equals(order))return;
                if(Set.of("other","changed").contains(order)){
                    assertThrows(IllegalStateException.class,()->DebrisTransmitter.apply(a.sector,reply));
                    assertSame(attachment,mem.get(SPECIAL));
                    assertEquals(before,SharedDebrisSalvage.cursor(a.field,false));
                    return;
                }
            }
            DebrisTransmitter.apply(a.sector,reply);
            a.salvage.applySnapshot(page);a.salvage.applySnapshot(page);
            DebrisTransmitter.apply(a.sector,reply);
            assertFalse(mem.contains(SPECIAL));
            assertEquals(END,SharedDebrisSalvage.cursor(a.field,false));
            var ledger=CareerBoard.table(a.sector.getPersistentData(),DebrisTransmitter.TABLE);
            assertEquals(Map.of(id,reply),ledger);
            assertEquals(stamp(h),stamp(a));
            ledger.remove(id);
            assertThrows(DebrisTransmitter.MissingReceipt.class,()->stamp(a));
            DebrisTransmitter.apply(a.sector,reply);
            assertEquals(stamp(h),stamp(a));
            assertEquals(1,count.get());
        } finally { Global.setSector(prior);CoopWorldIdentityRegistry.invalidate(); }
    }

    @ParameterizedTest @ValueSource(strings={"CLAIM","BEGIN","FINISH","RECONCILE"})
    void noLegacyMutationThroughSpecial(String cut){
        var w=new SharedDebrisSalvageTest.World();
        var mem=w.field.getEntity().getMemoryWithoutUpdate();
        var nonce=UUID.randomUUID().toString();
        if(cut.equals("CLAIM"))mem.set(SPECIAL,new Object());
        var grant=w.operation("A",nonce,"CLAIM","");
        if(cut.equals("CLAIM")){assertEquals("DENIED",grant.get("decision"));return;}
        assertEquals("GRANTED",grant.get("decision"));
        if(cut.equals("BEGIN"))mem.set(SPECIAL,new Object());
        var auth=w.operation("A",nonce,"BEGIN","");
        if(cut.equals("BEGIN")){assertEquals("DENIED",auth.get("decision"));return;}
        assertEquals("AUTHORIZED",auth.get("decision"));
        var special=new Object();
        mem.set(SPECIAL,special);
        if(cut.equals("RECONCILE")){
            w.field.setScavenged(true);w.field.params.density=0f;mem.set(MemFlags.SALVAGE_SEED,389L);
            w.salvage.reconcileAuthority();
        }
        assertEquals("REVIEW",w.operation("A",nonce,"FINISH",END.wire()).get("decision"));
        assertSame(special,mem.get(SPECIAL));
        mem.unset(SPECIAL);
        assertEquals("DONE",w.operation("A",nonce,"FINISH",END.wire()).get("decision"));
        assertEquals(END,SharedDebrisSalvage.cursor(w.field,false));
    }
}
