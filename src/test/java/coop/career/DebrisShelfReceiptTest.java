package coop.career;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial.ExtraSalvage;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.converters.*;
import com.thoughtworks.xstream.io.*;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.save.CoopDebrisFence;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static org.junit.jupiter.api.Assertions.*;

/** Only test-produced maps go through XStream. The game engine's save callback is not invoked. */
class DebrisShelfReceiptTest {
    static final String MOVES="coop.career.debrisExtraMoves.v1";
    final DebrisHandoffTest h=new DebrisHandoffTest();
    final DebrisHostJournalTest f=h.f;
    int cuts;
    static class Interrupted extends RuntimeException {}

    @BeforeEach void start() throws Exception { h.open(); }
    @AfterEach void stop() { h.close(); }
    void interruptReceipt(boolean afterWrite) { interruptReceipt("DONE",afterWrite); }
    void interruptReceipt(String stage,boolean afterWrite) {
        f.host.put("coop.career.debrisOperations.v1",new LinkedHashMap<String,String>() {
            @Override public String put(String key,String value) {
                if (h.b.id().equals(key) && cuts==0 && stage.equals(CoopDebrisFence.checked(value).get("taken"))) {
                    if (afterWrite) super.put(key,value);
                    cuts++;
                    throw new Interrupted();
                }
                return super.put(key,value);
            }
        });
        f.journal=new DebrisHostJournal(f.host,"campaign","branch-1");
        h.cut();
        h.addStock();
        h.book();
        f.journal.calculate(h.b,h.visitor(),h.target());
        assertThrows(Interrupted.class,()->f.journal.advance(h.b));
        assertEquals(1,cuts);
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(SEALED,f.journal.inspect(h.b));
    }
    private ExtraSalvage slot() { return BaseSalvageSpecial.getExtraSalvage(f.world.field.getEntity()); }
    void loadMoves() {
        var stream=new XStream(new DomDriver());
        stream.setMode(XStream.ID_REFERENCES);
        // Use a small value converter only for mocked CargoAPI. ExtraSalvage and identity paths
        // are stock types and are handled by the game's XStream dependency.
        stream.registerLocalConverter(ExtraSalvage.class,"cargo",new Converter(){
            public boolean canConvert(Class type) {return true;} // scoped only to the fixture cargo field
            public void marshal(Object obj,HierarchicalStreamWriter w,MarshallingContext ctx) {
                for (var stack:((CargoAPI)obj).getStacksCopy()) {
                    w.startNode("item");
                    w.addAttribute("key",stack.getCommodityId());
                    w.setValue(Float.toHexString(stack.getSize()));
                    w.endNode();
                }
            }
            public Object unmarshal(HierarchicalStreamReader r,UnmarshallingContext ctx) {
                var hold=new SharedDebrisSalvageTest.Hold();
                while (r.hasMoreChildren()) {
                    r.moveDown();
                    hold.goods.put(r.getAttribute("key"),Float.valueOf(r.getValue()));
                    r.moveUp();
                }
                return hold.cargo;
            }
        });
        var graph=new LinkedHashMap<String,Object>();
        graph.put("moves",f.host.get(MOVES));
        graph.put("slot",slot());
        var xml=stream.toXML(graph);
        var recovered=(Map<?,?>)stream.fromXML(xml);
        f.coldRead();
        f.host.put("coop.campaignId","campaign");
        if (recovered.get("moves")!=null) f.host.put(MOVES,recovered.get("moves"));
        if (recovered.get("slot")!=null) f.world.field.getEntity().getMemoryWithoutUpdate()
                .set(BaseSalvageSpecial.EXTRA_SALVAGE,recovered.get("slot"),-1f);
        System.out.println("B16 SHELF XML "+coop.handshake.CoopChecksum.sha256Text(xml)+" op="+h.b.id());
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void interruptedBetweenSlotAndReceipt(int mode) throws Exception {
        interruptReceipt(mode%2==1);
        var seal=f.proofs().get(h.b.id());
        String a=f.archived("A").encodeBody();
        if (mode>=2) loadMoves();
        assertEquals(DEBIT,f.journal.advance(h.b));
        assertNull(slot());
        assertEquals(a,f.archived("A").encodeBody());
        f.finish(h.b);
        assertEquals(seal,f.proofs().get(h.b.id()));
        assertTrue(f.journal.syncGuest(h.b,f.b.sector,"B"));
        var received=h.receive(f.b,900,2);
        assertEquals(Map.of("supplies",7f,"metals",2f,"crew",500f,"heavy_machinery",500f),received);
        f.finish(f.ticket);
        assertEquals(1,f.rolls.get());
        assertTrue(f.host.get(MOVES)==null || ((Map<?,?>)f.host.get(MOVES)).isEmpty());
        System.out.println("B16 SHELF mode="+mode+" B="+h.b.id()+" goods="+received);
    }
    @Test void foreignReplacementIsNotProofEvenWithIdenticalAmounts() {
        interruptReceipt(false);
        var owned=slot();
        var unchanged=f.archived("B").encodeBody();
        BaseSalvageSpecial.clearExtraSalvage(f.world.field.getEntity());
        h.addStock();
        var foreign=slot();
        assertThrows(IllegalStateException.class,()->f.journal.advance(h.b));
        assertSame(foreign,slot());
        assertEquals(unchanged,f.archived("B").encodeBody());
        f.world.field.getEntity().getMemoryWithoutUpdate().set(BaseSalvageSpecial.EXTRA_SALVAGE,owned,-1f);
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
    }
    @Test void laterAdditionToOwnedEmptyContainerIsLeftUntouched() {
        interruptReceipt(false);
        var extra=new SharedDebrisSalvageTest.Hold();
        extra.goods.put("supplies",13f);
        BaseSalvageSpecial.addExtraSalvage(f.world.field.getEntity(),extra.cargo);
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
        assertEquals(13f,slot().cargo.getCommodityQuantity("supplies"));
        assertEquals(0f,slot().cargo.getCommodityQuantity("metals"));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void beforeReplacingOriginalSlotSurvivesReceiptCut(boolean stored) {
        interruptReceipt("BOUND",stored);
        assertEquals(7f,slot().cargo.getCommodityQuantity("supplies"));
        loadMoves();
        assertEquals(DEBIT,f.journal.advance(h.b));
        assertNull(slot());
        f.finish(h.b);
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
    }
    @Test void missingBindingFailsClosedUntilTheActualLinkIsRestored() {
        interruptReceipt(false);
        var a=f.archived("A").encodeBody();
        var b=f.archived("B").encodeBody();
        var proof=f.host.remove(MOVES);
        assertNotNull(proof);
        assertThrows(IllegalStateException.class,()->f.journal.advance(h.b));
        assertEquals(a,f.archived("A").encodeBody());
        assertEquals(b,f.archived("B").encodeBody());
        f.host.put(MOVES,proof);
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
        assertNull(slot());
        assertEquals(1,f.rolls.get());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void changedExpiryWitnessDoesNotAuthorizeAnInterruptedSlot(boolean written) {
        interruptReceipt(written);
        var replacement=slot();
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        var old=f.archived("B").encodeBody();
        mem.expire(BaseSalvageSpecial.EXTRA_SALVAGE,0f);
        assertThrows(IllegalStateException.class,()->f.journal.advance(h.b));
        assertSame(replacement,slot());
        assertEquals(old,f.archived("B").encodeBody());
        assertEquals(SEALED,f.journal.inspect(h.b));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertTrue(f.host.containsKey(MOVES));
        assertEquals(1,f.rolls.get());
    }
    @Test void newWrapperCannotResellOriginalCargoAfterStockDebitReceipt() throws Exception {
        interruptReceipt(true);
        var owned=slot();
        var link=(List<?>)((Map<?,?>)f.host.get(MOVES)).get(h.b.id());
        var original=(ExtraSalvage)link.get(2);
        var alias=new ExtraSalvage(original.cargo);
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        mem.set(BaseSalvageSpecial.EXTRA_SALVAGE,alias,-1f);
        assertSame(original.cargo,slot().cargo);
        assertNotSame(original,slot());
        String a=f.archived("A").encodeBody(), b=f.archived("B").encodeBody();
        assertThrows(IllegalStateException.class,()->f.journal.advance(h.b));
        assertEquals(a,f.archived("A").encodeBody());
        assertEquals(b,f.archived("B").encodeBody());
        assertSame(alias,slot());
        assertEquals(SEALED,f.journal.inspect(h.b));
        assertTrue(f.host.containsKey(MOVES));
        mem.set(BaseSalvageSpecial.EXTRA_SALVAGE,owned,-1f);
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
        assertEquals(COMMITTED,f.journal.advance(h.b));
        assertTrue(f.journal.syncGuest(h.b,f.b.sector,"B"));
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"metals",2f,"supplies",7f),h.receive(f.b,370,2));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
    }

    @Test void sameContentsCannotTurnHostFleetIntoReservedExtraCargo() {
        h.cut();
        var stock=new SharedDebrisSalvageTest.Hold();
        stock.goods.put("crew",870f);
        BaseSalvageSpecial.addExtraSalvage(f.world.field.getEntity(),stock.cargo);
        var original=slot();
        var host=com.fs.starfarer.api.Global.getSector().getPlayerFleet().getCargo();
        assertNotSame(host,original.cargo);
        assertEquals(870f,host.getCommodityQuantity("crew"));
        h.book();
        f.journal.calculate(h.b,h.visitor(),h.target());
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        mem.set(BaseSalvageSpecial.EXTRA_SALVAGE,new ExtraSalvage(host),-1f);
        String before=f.archived("B").encodeBody();
        assertThrows(IllegalStateException.class,()->f.journal.advance(h.b));
        assertEquals(before,f.archived("B").encodeBody());
        assertEquals(SEALED,f.journal.inspect(h.b));
        assertSame(host,slot().cargo);
        assertFalse(f.host.containsKey(MOVES));
        mem.set(BaseSalvageSpecial.EXTRA_SALVAGE,original,-1f);
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
        assertNull(slot());
        assertEquals(870f,host.getCommodityQuantity("crew"));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
    }

    @Test void sameContentsCannotTurnGuestFleetIntoExtraDuringCalculation() {
        h.cut();
        var stock=new SharedDebrisSalvageTest.Hold();
        stock.goods.putAll(f.b.hold.goods);
        BaseSalvageSpecial.addExtraSalvage(f.world.field.getEntity(),stock.cargo);
        var original=slot();
        h.book();
        var mem=f.world.field.getEntity().getMemoryWithoutUpdate();
        mem.set(BaseSalvageSpecial.EXTRA_SALVAGE,new ExtraSalvage(f.b.hold.cargo),-1f);
        var before=f.archived("B").encodeBody();
        assertThrows(IllegalStateException.class,()->f.journal.calculate(h.b,h.visitor(),h.target()));
        assertEquals(before,f.archived("B").encodeBody());
        assertEquals(BEFORE,f.journal.inspect(h.b));
        assertSame(f.b.hold.cargo,slot().cargo);
        mem.set(BaseSalvageSpecial.EXTRA_SALVAGE,original,-1f);
        f.journal.calculate(h.b,h.visitor(),h.target());
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
        assertNull(slot());
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void nearbyFleetCannotShareTheOriginalOnEitherSideOfReceipt(boolean written) {
        interruptReceipt(written);
        var link=(List<?>)((Map<?,?>)f.host.get(MOVES)).get(h.b.id());
        var original=(ExtraSalvage)link.get(2);
        var foreign=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,
                f.world.fleet,Map.of("getCargo",original.cargo));
        f.world.nearby.add(foreign);
        var before=f.archived("B").encodeBody();
        assertThrows(IllegalStateException.class,()->f.journal.advance(h.b));
        assertEquals(before,f.archived("B").encodeBody());
        assertSame(original.cargo,foreign.getCargo());
        assertEquals(7f,foreign.getCargo().getCommodityQuantity("supplies"));
        assertEquals(SEALED,f.journal.inspect(h.b));
        assertTrue(f.host.containsKey(MOVES));
        f.world.nearby.clear();
        assertEquals(DEBIT,f.journal.advance(h.b));
        f.finish(h.b);
        assertEquals(COMMITTED,f.journal.advance(h.b));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(1,f.rolls.get());
    }
}
