package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import coop.net.CoopJson;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.testing.ApiProxies.proxy;
import static coop.save.CoopGuestSnapshotStore.*;
import static coop.compat.CoopNexCommandLedger.json;

/** One H, two separate guest archives, one and the same native terrain throughout. */
class DebrisHandoffTest {
    final DebrisHostJournalTest f = new DebrisHostJournalTest();
    DebrisHostJournal.Ticket b;
    SharedDebrisSalvageTest.Hold extra;
    @BeforeEach void open() throws Exception {
        clear();
        f.setUp();
        f.host.put("coop.campaignId","campaign");
        b=f.newTicket("B","debris");
        for (var guest:List.of(f.a,f.b)) {
            var save=guest.sector.getPersistentData();
            save.put("coop.campaignId","campaign");
            save.put("coop.localPlayerId",guest.id);
            save.put("coop.seedString","seed");
        }
        f.a.hold.credits.set(1000f);
        f.a.hold.goods.put("ore",20f);
        assertTrue(rememberComplete(f.host,f.a.capture(200)));
    }
    @AfterEach void close() { clear(); f.cleanUp(); }

    SectorEntityToken target() {
        var source=f.target(0,true);
        var flags=f.world.field.getEntity().getMemoryWithoutUpdate();
        flags.set(MemFlags.SALVAGE_DEBRIS_FIELD,f.world.field);
        return proxy(SectorEntityToken.class,(name,args) -> switch (name) {
            case "getMemoryWithoutUpdate" -> flags;
            case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
            case "getDropRandom" -> source.getDropRandom();
            case "getDropValue" -> List.of();
            default -> null;
        });
    }
    static Map<String,String> stringify(Map<String,Float> input) {
        var out=new TreeMap<String,String>();
        input.forEach((k,v)->out.put(k,v.toString()));
        return out;
    }
    void cut() {
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        f.journal.calculate(f.ticket,f.a.actor,target());
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        assertTrue(CoopGuestFleetImage.portableSalvage(f.archived("A")).isEmpty());
        assertEquals(new CoopDebrisArchive.Materials(497,489),CoopDebrisArchive.materials(f.archived("A")));
    }
    void addStock() {
        extra=new SharedDebrisSalvageTest.Hold();
        extra.goods.put("supplies",7f);
        extra.goods.put("metals",2f);
        BaseSalvageSpecial.addExtraSalvage(f.world.field.getEntity(),extra.cargo);
    }
    void reload() {
        var shelf=BaseSalvageSpecial.getExtraSalvage(f.world.field.getEntity());
        var market=f.host.get(DebrisMarketRecoveryTest.HOST);
        f.coldRead();
        if (shelf!=null) BaseSalvageSpecial.addExtraSalvage(f.world.field.getEntity(),shelf.cargo.createCopy());
        f.host.put("coop.campaignId","campaign");
        if (market!=null) f.host.put(DebrisMarketRecoveryTest.HOST,CoopJson.parseObject(json(market)));
    }
    CampaignFleetAPI visitor() {
        return SharedDebrisSalvageTest.nativeSector(f.host,f.world.location,f.b.hold).getPlayerFleet();
    }
    void book() {
        f.journal.reserve(b,visitor(),f.world.field);
        f.journal.holdGuest(b,f.b.sector,"B");
    }
    void handOver() {
        book();
        f.journal.calculate(b,visitor(),target());
        assertEquals(DEBIT,f.journal.advance(b));
        assertEquals(1,f.rolls.get());
        assertNull(BaseSalvageSpecial.getExtraSalvage(f.world.field.getEntity()));
        f.finish(b);
    }
    @ParameterizedTest @ValueSource(strings={"owner","credits","truncated","before"})
    void obsStaleSalvageCannotSignAfterProofInputsChange(String variation){
        cut();
        assertEquals(MANIFEST,f.journal.advance(f.ticket));
        var parent=f.archived("A");
        var received=CoopGuestSnapshot.decodeBody(parent.encodeBody());
        var expected=CoopGuestFleetImage.portableSalvage(received);
        assertFalse(expected.isEmpty());
        switch(variation){
            case "owner" -> received.setPlayerId("B");
            case "credits" -> received.setCredits(received.getCredits()+1);
            case "truncated" -> received.setFleetImage("bad");
            case "before" -> received.setFleetImage(f.archived("B").getFleetImage());
        }
        assertTrue(CoopGuestFleetImage.portableSalvage(received).isEmpty());
        assertEquals(expected,CoopGuestFleetImage.portableSalvage(parent));
        assertEquals(MANIFEST,f.journal.inspect(f.ticket));
    }

    void denied() {
        assertThrows(IllegalStateException.class,()->f.journal.reserve(f.newTicket("B","debris"),visitor(),f.world.field));
    }
    Map<String,Float> receive(DebrisHostJournalTest.Guest g,long clock,int count) throws Exception {
        var cards=g.cards();
        assertEquals(count,cards.size());
        for (var card:cards) {
            assertEquals(g.id,card.owner());
            assertEquals("打捞物资已入舱",g.claim(card));
            var once=Map.copyOf(g.hold.goods);
            g.claim(card);
            assertEquals(once,g.hold.goods);
            assertTrue(rememberComplete(f.host,g.capture(clock++)));
        }
        assertTrue(g.cards().isEmpty());
        return Map.copyOf(g.hold.goods);
    }
    @ParameterizedTest @ValueSource(strings={"original","backup","none","damaged","wrongBatch","conflictingPrimary"})
    void postedParentCannotDonateItsOwnRollOrBorrowAProof(String mode) throws Exception {
        cut();assertEquals(MANIFEST,f.journal.advance(f.ticket));
        String id=f.ticket.id(),proof=f.proofs().get(id);
        var copies=CareerBoard.table(f.host,"debrisResultCopies");
        var parent=Map.copyOf(CoopGuestFleetImage.portableSalvage(f.archived("A")));
        String posted=f.archived("A").encodeBody();
        denied();addStock();
        if(!mode.equals("original"))f.proofs().remove(id);
        if(mode.equals("none"))copies.remove(id);
        if(mode.equals("damaged"))copies.put(id,proof+" ");
        if(mode.equals("wrongBatch"))copies.put(id,proof.replace(id,b.id()));
        if(mode.equals("conflictingPrimary"))f.proofs().put(id,"contradiction");
        if(!Set.of("original","backup").contains(mode)){
            denied();assertEquals(posted,f.archived("A").encodeBody());assertEquals(1,f.rolls.get());return;
        }
        handOver();
        assertEquals(posted,f.archived("A").encodeBody());
        assertEquals(parent,CoopGuestFleetImage.portableSalvage(f.archived("A")));
        assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"metals",2f,"supplies",7f),receive(f.b,300,2));
        if(mode.equals("backup")){
            assertEquals(RECONCILING,f.journal.inspect(f.ticket));
            assertFalse(f.journal.restoreEvidence(f.ticket,f.proofs().get(b.id())));
            assertTrue(f.journal.restoreEvidence(f.ticket,proof));
        }
        assertEquals(MANIFEST,f.journal.inspect(f.ticket));
        assertEquals(MANIFEST,f.journal.cancel(f.ticket));
        assertEquals(COMMITTED,f.journal.advance(f.ticket));
        assertEquals(COMMITTED,f.journal.advance(f.ticket));
        assertEquals(COMMITTED,f.journal.cancel(f.ticket));
        assertTrue(f.journal.syncGuest(f.ticket,f.a.sector,"A"));
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"ore",20f),receive(f.a,400,1));
        for(int pass=0;pass<2;pass++){
            reload();
            assertEquals(COMMITTED,f.journal.advance(b));assertEquals(COMMITTED,f.journal.advance(f.ticket));
            assertEquals(1,f.rolls.get());
            for(var owner:List.of(f.a,f.b)){
                var blank=f.new Guest(owner.id,false);blank.restore(f.archived(owner.id));
                assertTrue(blank.cards().isEmpty());assertEquals(owner.hold.goods,blank.hold.goods);
            }
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void sameFieldFrozenDebitThenRemainingFixedStacksAndLateOwner(int variant) throws Exception {
        cut();
        if (variant!=0) reload();
        String pre=f.archived("A").encodeBody();
        String proof=f.proofs().get(f.ticket.id());
        denied();
        if (variant>=2) {
            f.proofs().remove(f.ticket.id());
            if (variant==3) f.proofs().put(f.ticket.id(),"corrupt");
            assertEquals(RECONCILING,f.journal.advance(f.ticket));
            denied();
        }
        var start=SharedDebrisSalvage.cursor(f.world.field,false);
        addStock();
        handOver();
        assertEquals(start,SharedDebrisSalvage.cursor(f.world.field,false));
        assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"metals",2f,"supplies",7f),receive(f.b,300,2));
        assertEquals(pre,f.archived("A").encodeBody());
        assertEquals(COMMITTED,f.journal.advance(b));
        assertFalse(f.journal.syncGuest(f.ticket,f.b.sector,"B"));
        denied();
        reload();
        if (variant>=2) {
            assertEquals(RECONCILING,f.journal.cancel(f.ticket));
            assertFalse(f.journal.restoreEvidence(f.ticket,f.proofs().get(b.id())));
            var cards=DebrisEvidence.cards(f.host,"H",true);
            assertEquals(1,cards.size());
            var card=cards.get(0);
            assertTrue(DebrisEvidence.request(f.host,"H",true,card,card.choices().get(0)).contains("已补回"));
        }
        assertEquals(proof,f.proofs().get(f.ticket.id()));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        f.finish(f.ticket);
        var late=f.a;
        if ((variant&1)==1) {
            late=f.new Guest("A",false);
            late.restore(f.archived("A"));
        } else assertTrue(f.journal.syncGuest(f.ticket,late.sector,"A"));
        var aGoods=receive(late,400,1);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"ore",20f),aGoods);
        var end=SharedDebrisSalvage.cursor(f.world.field,false);
        assertTrue(end.scavenged());
        assertEquals(CoopJson.parseObject(proof).get("end"),end.wire());
        reload();
        for (var t:List.of(f.ticket,b)) {
            var blank=f.new Guest(t.owner(),false);
            blank.restore(f.archived(t.owner()));
            assertTrue(blank.cards().isEmpty());
            assertEquals(t.owner().equals("A")?aGoods:f.b.hold.goods,blank.hold.goods);
            f.journal.reserve(t,null,null);
            f.journal.calculate(t,null,null);
            assertEquals(COMMITTED,f.journal.advance(t));
            assertEquals(COMMITTED,f.journal.cancel(t));
            assertFalse(CoopDebrisFence.busy(f.host,t.owner()));
        }
        assertEquals(end,SharedDebrisSalvage.cursor(f.world.field,false));
        assertEquals(1,f.rolls.get());
        assertEquals(2,f.proofs().size());
        System.out.println("B16 SAME "+json(Map.of("variant",variant,"site",b.site(),"a",f.ticket.id(),"b",b.id(),
                "goodsA",stringify(aGoods),"goodsB",stringify(f.b.hold.goods),"start",start.wire(),"end",end.wire(),"proofs",f.proofs(),"rolls",1)));
    }
    @Test void noStealingPriorExtraOrResettingDensity() {
        addStock();
        cut();
        denied();
        f.finish(f.ticket);
        assertNull(BaseSalvageSpecial.getExtraSalvage(f.world.field.getEntity()));
        denied();
    }

    @Test void differentOrDisappearingStockIsNotAValidReceipt() {
        cut();
        addStock();
        book();
        extra.goods.put("metals",3f);
        assertThrows(IllegalStateException.class,()->f.journal.calculate(b,visitor(),target()));
        assertEquals(BEFORE,f.journal.inspect(b));
        assertEquals(ABORTED,f.journal.cancel(b));
        assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
        b=f.newTicket("B","debris");
        book();
        f.journal.calculate(b,visitor(),target());
        String original=f.archived("B").encodeBody();
        BaseSalvageSpecial.clearExtraSalvage(f.world.field.getEntity());
        assertThrows(IllegalStateException.class,()->f.journal.advance(b));
        assertEquals(original,f.archived("B").encodeBody());
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
    }

    @Test void noRebindOfParentIdOrLateTemporaryStack() {
        cut();
        var swapped=new DebrisHostJournal.Ticket("campaign","branch-1","B","system","debris",f.ticket.id());
        assertThrows(IllegalStateException.class,()->f.journal.reserve(swapped,visitor(),f.world.field));
        assertEquals(RECONCILING,f.journal.advance(swapped));
        addStock();
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        mem.set(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE,new BaseSalvageSpecial.ExtraSalvage(extra.cargo));
        denied();
        mem.unset(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE);
        mem.set(MemFlags.SALVAGE_SPECIAL_DATA,"quest");
        denied();
        assertEquals(1,f.proofs().size());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void ifParentFinishesFirstChildCanReleaseOrPostOnlyItsOwnStock(boolean sealed) throws Exception {
        cut();
        addStock();
        book();
        if (sealed) f.journal.calculate(b,visitor(),target());
        f.finish(f.ticket);
        reload();
        var end=SharedDebrisSalvage.cursor(f.world.field,false);
        if (sealed) {
            assertEquals(DEBIT,f.journal.advance(b));
            f.finish(b);
            assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
            assertEquals(7f,receive(f.b,600,2).get("supplies"));
        } else {
            assertEquals(ABORTED,f.journal.cancel(b));
            assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
            assertEquals(7f,BaseSalvageSpecial.getExtraSalvage(f.world.field.getEntity()).cargo.getCommodityQuantity("supplies"));
        }
        assertEquals(end,SharedDebrisSalvage.cursor(f.world.field,false));
        assertEquals(1,f.rolls.get());
    }

    @Test void parentMayFinishWhileChildIsPostingWithoutChangingCursorBack() throws Exception {
        cut();
        addStock();
        book();
        f.journal.calculate(b,visitor(),target());
        assertEquals(DEBIT,f.journal.advance(b));
        f.finish(f.ticket);
        var end=SharedDebrisSalvage.cursor(f.world.field,false);
        reload();
        f.finish(b);
        assertEquals(end,SharedDebrisSalvage.cursor(f.world.field,false));
        assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
        assertEquals(7f,receive(f.b,600,2).get("supplies"));
        assertEquals(1,f.rolls.get());
    }

    @Test void delayedOwnerAndRepeatedHandoffDoNotUndoSettledMarketTransaction() throws Exception {
        cut();
        var port=new coop.campaign.DebrisCheckoutPort();
        port.trade(f.a.sector,Map.of("supplies",2f),Map.of("ore",3f),-80f);
        addStock();
        handOver();
        f.finish(f.ticket);
        var original=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        assertNotNull(original);
        Global.setSector(f.a.sector);
        assertTrue(DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),
                original.wire(),()->true).contains("原市场订单"));
        port.restart();
        var paid=port.poll(f.a.sector).get(0);
        var lost=port.deliver(f.host,paid).get(0);
        assertEquals(3f,port.stock().get("supplies"));
        var evidence=json(f.host.get(DebrisMarketRecoveryTest.HOST));
        var repeated=port.deliver(f.host,paid).get(0);
        port.finish(f.a.sector,repeated);
        port.finish(f.a.sector,lost);
        assertTrue(rememberComplete(f.host,f.a.capture(30000)));
        assertTrue(f.journal.syncGuest(b,f.b.sector,"B"));
        assertEquals(7f,receive(f.b,30100,2).get("supplies"));
        assertEquals(2f,receive(f.a,30200,1).get("supplies"));
        reload();
        for (var t:List.of(b,f.ticket,b,f.ticket)) assertEquals(COMMITTED,f.journal.advance(t));
        var blank=f.new Guest("A",false);
        blank.restore(f.archived("A"));
        assertEquals(920f,blank.hold.credits.get());
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"ore",17f,"supplies",2f),blank.hold.goods);
        assertTrue(blank.cards().isEmpty());
        assertEquals(evidence,json(f.host.get(DebrisMarketRecoveryTest.HOST)));
        assertEquals(13f,port.stock().get("ore"));
        assertEquals(3f,port.stock().get("supplies"));
        System.out.println("B16 SAME-MARKET "+json(Map.of("credits","920","goods",stringify(blank.hold.goods),
                "stock",stringify(port.stock()),"receipts",evidence)));
    }

    @ParameterizedTest @ValueSource(floats={0f,.5f,Float.NaN,Float.POSITIVE_INFINITY})
    void ordinarySlotNeedsPermanentExpiryWitness(float days) throws Exception {
        cut();
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        var stock=new SharedDebrisSalvageTest.Hold();
        stock.goods.put("supplies",7f);
        BaseSalvageSpecial.addExtraSalvage(stock.cargo,mem,days);
        assertTrue(mem.contains(BaseSalvageSpecial.EXTRA_SALVAGE));
        assertEquals(days,mem.getExpire(BaseSalvageSpecial.EXTRA_SALVAGE));
        String owner=f.archived("A").encodeBody(), other=f.archived("B").encodeBody();
        denied();
        assertEquals(owner,f.archived("A").encodeBody());
        assertEquals(other,f.archived("B").encodeBody());
        assertEquals(7f,BaseSalvageSpecial.getExtraSalvage(mem).cargo.getCommodityQuantity("supplies"));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
        assertEquals(1,f.proofs().size());
    }

    @Test void originalVisitCannotRollAnExpiringExtraStack() {
        var stock=new SharedDebrisSalvageTest.Hold();
        stock.goods.put("supplies",7f);
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        BaseSalvageSpecial.addExtraSalvage(stock.cargo,mem,0f);
        assertThrows(IllegalStateException.class,()->f.journal.reserve(f.ticket,f.a.actor,f.world.field));
        assertEquals(0,f.rolls.get());
        assertTrue(f.proofs().isEmpty());
        assertEquals(7f,BaseSalvageSpecial.getExtraSalvage(mem).cargo.getCommodityQuantity("supplies"));
    }

    @Test void stockRetimedBetweenSealAndDebitMustNotPayOut() throws Exception {
        cut();
        addStock();
        book();
        f.journal.calculate(b,visitor(),target());
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        assertEquals(-1f,mem.getExpire(BaseSalvageSpecial.EXTRA_SALVAGE));
        String a0=f.archived("A").encodeBody(), b0=f.archived("B").encodeBody();
        mem.expire(BaseSalvageSpecial.EXTRA_SALVAGE,.5f);
        assertThrows(IllegalStateException.class,()->f.journal.advance(b));
        assertEquals(SEALED,f.journal.inspect(b));
        assertEquals(a0,f.archived("A").encodeBody());
        assertEquals(b0,f.archived("B").encodeBody());
        assertEquals(7f,BaseSalvageSpecial.getExtraSalvage(mem).cargo.getCommodityQuantity("supplies"));
        assertEquals(1,f.rolls.get());
    }
}
