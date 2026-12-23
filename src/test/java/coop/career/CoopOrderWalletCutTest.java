package coop.career;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopOrderWalletCutTest {
    Map<String,Object> save=new LinkedHashMap<>();
    CareerTransfers h;
    CareerOrders orders;
    final CareerAssetCheckpointTest.Assets a=new CareerAssetCheckpointTest.Assets("A",1000);
    final CareerAssetCheckpointTest.Assets newcomer=new CareerAssetCheckpointTest.Assets("C",1000);
    final CareerOrders.Yard yard=new CareerOrders.Yard(){
        public CareerOrders.Manifest produce(CareerOrders.Order o) {return fail("not funded");}
        public boolean ready(long time){return false;}
    };
    @BeforeEach void init(){h=new CareerTransfers(save,"same");orders=new CareerOrders(save,h);}
    @SuppressWarnings("unchecked") void cold() {
        var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        save=(Map<String,Object>)xs.fromXML(xs.toXML(save));init();
    }
    String open(int... parts) {
        var order=orders.open("yard","SHIP","wolf","wolf",1,1200,"A",1);
        for (int amount:parts) assertTrue(orders.pledge(orders.get(order.id()),"A",amount));
        return order.id();
    }
    void cancel(String id){orders.cancel(orders.get(id),"A");}
    void tick(){orders.advance(2,yard);}
    Map<String,Object> proof() {return CareerAssetCheckpoint.validate(a.image(),"A");}
    String posted(CareerTransfers.Effect effect) {
        var ticket=(String)h.transport(effect).get("assetAuthority");
        return a.transfers.applyHosted("A",effect,ticket,a.fleet);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void competingSameWalletReversedNoDebitAfterLostRefusalAndLaterRefund(boolean reverse) {
        String first=open(700),second=open(600);
        tick();cold();
        var debits=new ArrayList<>(h.pending("A"));
        debits.sort(Comparator.comparingInt(CareerTransfers.Effect::quantity));
        if (reverse) Collections.reverse(debits);
        var paid=debits.get(0);var refused=debits.get(1);
        assertEquals("APPLIED",posted(paid));assertEquals("REFUSED",posted(refused));
        var old=proof();
        assertEquals(1000+paid.quantity(),a.wallet.get());
        cold();
        assertTrue(h.pending("C").isEmpty());
        assertEquals("REVIEW",newcomer.transfers.applyHosted("C",paid,(String)h.transport(paid).get("assetAuthority"),newcomer.fleet));
        assertEquals(0,h.acceptCheckpoint("C",old));assertEquals(1000,newcomer.wallet.get());
        cancel(first);cancel(second);tick();
        assertTrue(h.pending("A").stream().noneMatch(e->e.quantity()>0));
        h.acceptCheckpoint("A",old);
        h.acknowledge("A",refused.id(),"REFUSED");
        tick();cold();
        assertEquals(1,h.pending("A").size());
        var back=h.pending("A").get(0);
        assertEquals(-paid.quantity(),back.quantity());
        assertEquals("APPLIED",posted(back));assertEquals(1000,a.wallet.get());
        assertEquals("REFUSED",posted(refused),"delayed debit must not consume a later deposit");
        assertEquals("APPLIED",posted(paid));
        assertEquals(1000,a.wallet.get());
        assertEquals("REVIEW",a.transfers.applyHosted("A",refused,UUID.randomUUID().toString(),a.fleet));
        var now=proof();
        for(int i=0;i<2;i++) {
            cold();h.acceptCheckpoint("A",now);h.acceptCheckpoint("A",old);tick();
            assertEquals("已退款",orders.get(first).state());
            assertEquals("已退款",orders.get(second).state());
            assertTrue(h.pending("A").isEmpty());
            assertEquals(-paid.quantity(),orders.payment(orders.get(first),"A").refunded()+orders.payment(orders.get(second),"A").refunded());
        }
        System.out.println("JOIN_WALLET reverse="+reverse+" before=1000 debit="+paid.quantity()+" refund="+back.quantity()+" after="+a.wallet.get());
    }
    @Test void multipleSlicesWithDisjointReceiptsNeverExceedCapturedAmount() {
        var id=open(240,310,80);tick();
        var debits=List.copyOf(h.pending("A"));
        for (var e:debits) assertEquals("APPLIED",posted(e));
        cancel(id);cold();
        assertEquals(3,h.acceptCheckpoint("A",proof()));tick();
        assertEquals(370,a.wallet.get());
        var refunds=new ArrayList<>(h.pending("A"));Collections.reverse(refunds);
        assertEquals(3,refunds.size());
        int total=0;
        for (var effect:refunds) {
            assertEquals("APPLIED",posted(effect));total+=effect.quantity();
            var image=proof();cold();
            assertEquals("APPLIED",posted(effect));
            assertEquals(1,h.acceptCheckpoint("A",image));assertEquals(0,h.acceptCheckpoint("A",image));
            tick();var row=orders.payment(orders.get(id),"A");
            assertEquals(total,row.refunded());assertTrue(row.refunded()<=row.locked());assertEquals(630-total,row.refundable());
        }
        assertEquals(1000,a.wallet.get());assertEquals(630,total);
        assertEquals("已退款",orders.get(id).state());assertTrue(h.pending("A").isEmpty());
    }
    @Test void staleStatusWithoutOriginalTermsCannotAuthorizeARefund() {
        String id=open(600);tick();var debit=h.pending("A").get(0);
        h.acknowledge("A",debit.id(),"APPLIED");
        CareerBoard.table(save,"effects").remove(debit.id());cold();cancel(id);tick();
        assertEquals("须核对扣款",orders.get(id).state());
        assertTrue(h.pending("A").isEmpty());assertEquals(0,orders.payment(orders.get(id),"A").locked());
    }
    @Test void changedTermsIsolateJustOneOrderAndNeverMintASecondRefund() {
        String aId=open(100),bId=open(300);tick();
        for(var e:h.pending("A")) assertEquals("APPLIED",posted(e));
        h.acceptCheckpoint("A",proof());cancel(aId);cancel(bId);
        var table=CareerBoard.table(save,"orders");
        var first=orders.get(aId);var second=orders.get(bId);
        table.put(bId,coop.compat.CoopNexCommandLedger.json(second.withPledges(first.pledges()).wire()));
        cold();tick();assertEquals("须核对扣款",orders.get(bId).state());
        var back=List.copyOf(h.pending("A"));assertEquals(1,back.size());assertEquals(100,back.get(0).quantity());
        posted(back.get(0));h.acceptCheckpoint("A",proof());cold();tick();
        assertEquals(700,a.wallet.get());assertEquals("已退款",orders.get(aId).state());
        assertTrue(h.pending("A").isEmpty());
    }

    @Test void conflictingPaymentAfterRefusalDoesNotFundOrRefund() {
        String id=open(1100);tick();var e=h.pending("A").get(0);
        String token=(String)h.transport(e).get("assetAuthority");
        assertEquals("REFUSED",posted(e));assertEquals(1,h.acceptCheckpoint("A",proof()));
        var second=new CareerAssetCheckpointTest.Assets("A",2000);
        assertEquals("APPLIED",second.transfers.applyHosted("A",e,token,second.fleet));
        assertEquals(0,h.acceptCheckpoint("A",second.image()));cold();tick();tick();
        assertEquals("REVIEW",h.status(e.id()));
        assertEquals("须核对扣款",orders.get(id).state());assertTrue(h.pending("A").isEmpty());
        assertEquals(0,orders.payment(orders.get(id),"A").refunded());
    }
}
