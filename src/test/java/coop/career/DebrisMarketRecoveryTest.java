package coop.career;

import com.fs.starfarer.api.Global;
import coop.campaign.DebrisCheckoutPort;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.save.CoopGuestSnapshotStore.*;
import static org.junit.jupiter.api.Assertions.*;

class DebrisMarketRecoveryTest {
    static final String LOCAL = "coop.marketCommodityCheckouts.local.v1";
    static final String HOST = "coop.marketCommodityCheckouts.host.v1";
    static final String HOLD = "coop.guestSnapshots.debrisHold.v1";
    final DebrisHostJournalTest f = new DebrisHostJournalTest();
    DebrisCheckoutPort port;
    Map<String,Object> save;

    @BeforeEach void open() throws Exception {
        clear();
        f.setUp();
        port = new DebrisCheckoutPort();
        save = f.a.sector.getPersistentData();
        save.put("coop.localPlayerId","A");
        save.put("coop.campaignId","campaign");
        save.put("coop.seedString","seed");
        f.host.put("coop.campaignId","campaign");
        f.a.hold.credits.set(1000f);
        f.a.hold.goods.put("ore",20f);
        assertTrue(rememberComplete(f.host,f.a.capture(200)));
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
        f.stage();
        assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.advance(f.ticket));
        f.finish(f.ticket);
    }
    @AfterEach void close() { clear(); f.cleanUp(); }
    String trade() {
        port.trade(f.a.sector,Map.of("supplies",2f),Map.of("ore",3f),-80f);
        assertEquals(920f,f.a.hold.credits.get());
        assertTrue(port.poll(f.a.sector).isEmpty());
        return (String)((Map<?,?>)save.get(LOCAL)).keySet().iterator().next();
    }
    String pull() {
        var original = DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        assertNotNull(original);
        Global.setSector(f.a.sector);
        return DebrisReturnTransfer.apply(f.a.sector,"campaign","seed","A",f.ticket.id(),original.wire(),()->true);
    }
    CoopMessages.Message request() {
        port.restart();
        var packets=port.poll(f.a.sector);
        assertEquals(1,packets.size(),"B16 recovery and market checkout both waiting for each other");
        return packets.get(0);
    }
    CoopMessages.Message deliver(CoopMessages.Message request) {
        var replies=port.deliver(f.host,request);
        assertEquals(1,replies.size());
        return replies.get(0);
    }
    void verify(boolean accepted) throws Exception {
        assertFalse(CoopDebrisCargo.localHold(save));
        assertTrue(((Map<?,?>)save.get(LOCAL)).isEmpty());
        assertEquals(accepted?920f:1000f,f.a.hold.credits.get());
        assertEquals(accepted?2f:0f,f.a.hold.goods.getOrDefault("supplies",0f));
        assertEquals(accepted?17f:20f,f.a.hold.goods.get("ore"));
        assertEquals(497f,f.a.hold.goods.get("crew"));
        assertEquals(489f,f.a.hold.goods.get("heavy_machinery"));
        assertEquals(accepted?3f:1f,port.stock().get("supplies"));
        assertEquals(accepted?13f:10f,port.stock().get("ore"));
        assertEquals(1,f.rolls.get());
        assertTrue(rememberComplete(f.host,f.a.capture(30000)));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(3,f.a.cards().size());
    }
    @Test void approvedOrderAfterLostReplyAndControllerRestartIsNotBoughtTwice() throws Exception {
        String id=trade();
        System.out.println("B16 paid before H result "+id+" "+pull());
        var first=request();
        var lost=deliver(first);
        var retry=request();
        var answer=deliver(retry);
        port.finish(f.a.sector,answer);
        port.finish(f.a.sector,lost);
        verify(true);
    }
    @Test void outOfStockReversesOnlyTheNativeOrderOnce() throws Exception {
        String id=trade();
        port.stock().put("supplies",1f);
        System.out.println("B16 stock conflict "+id+" "+pull());
        var answer=deliver(request());
        port.finish(f.a.sector,answer);
        port.finish(f.a.sector,answer);
        verify(false);
    }

    static Map<String,Object> body(CoopMessages.Message msg) {
        return CoopJson.parseObject(CoopMessages.payload(msg).requiredString("detail"));
    }
    static CoopMessages.Message fromB(CoopMessages.Message msg) {
        var other=new CoopMessages.Message(msg.type(),msg.sessionId(),msg.seq(),msg.sentAtMillis(),msg.payloadJson(),"B");
        assertNotEquals(msg.senderId(),other.senderId());
        return other;
    }
    static CoopMessages.Message replace(CoopMessages.Message msg,String field,Object value) {
        var payload = CoopJson.parseObject(msg.payloadJson());
        var inner = body(msg);
        inner.put(field,value);
        payload.put("detail",coop.compat.CoopNexCommandLedger.json(inner));
        String old=CoopMessages.payload(msg).requiredString("detail");
        String json=msg.payloadJson().replace(CoopJson.escape(old),CoopJson.escape((String)payload.get("detail")));
        return new CoopMessages.Message(msg.type(),msg.sessionId(),msg.seq(),msg.sentAtMillis(),json,msg.senderId());
    }
    @Test void delayedUnrelatedWalletOrInventoryChangeIsNeverInferred() {
        trade();
        f.a.hold.credits.add(1);
        assertTrue(pull().contains("保留"));
        assertEquals(921f,f.a.hold.credits.get());
        f.a.hold.credits.add(-1);
        f.a.hold.goods.put("metals",20f);
        assertTrue(pull().contains("保留"));
        assertEquals(500f,f.a.hold.goods.get("crew"));
        assertTrue(port.poll(f.a.sector).isEmpty());
        assertTrue(CoopDebrisCargo.localHold(save));
        f.a.hold.goods.remove("metals");
        assertTrue(pull().contains("原市场订单"));
    }
    @Test void priorSaveWithoutNativePaymentProofStaysLocked() {
        trade();
        var held=CoopDebrisFence.checked((String)save.get(HOLD));
        held.remove("checkout");
        String raw=coop.compat.CoopNexCommandLedger.json(held);
        save.put(HOLD,coop.compat.CoopNexCommandLedger.json(Map.of("data",held,
                "hash",coop.handshake.CoopChecksum.sha256Text(raw))));
        assertTrue(pull().contains("保留"));
        assertTrue(port.poll(f.a.sector).isEmpty());
        assertEquals(920f,f.a.hold.credits.get());
        assertEquals(500f,f.a.hold.goods.get("crew"));
        assertEquals(5f,port.stock().get("supplies"));
    }
    @Test void walletOnlyFallbackDuringHoldCannotAdvanceTheRevision() {
        trade();
        String identity=CoopGuestFleetImage.assetRevision(f.a.sector,"A");
        var snap=CoopGuestSnapshotFactory.capture(f.a.sector,"session","A","A","campaign","seed",500);
        assertTrue(snap.getWalletImage().isEmpty());
        assertTrue(snap.getFleetImage().isEmpty());
        assertEquals(identity,CoopGuestFleetImage.assetRevision(f.a.sector,"A"));
        assertTrue(pull().contains("原市场订单"));
    }
    @Test void overlappingNativeOrderStaysIsolated() {
        trade();
        port.trade(f.a.sector,Map.of("supplies",1f),Map.of(),-40f);
        assertEquals(2,((Map<?,?>)save.get(LOCAL)).size());
        assertTrue(pull().contains("保留"));
        assertTrue(port.poll(f.a.sector).isEmpty());
        assertEquals(880f,f.a.hold.credits.get());
        assertEquals(500f,f.a.hold.goods.get("crew"));
    }
    @Test void wrongOwnerLeaseBindingAndSnapshotDoNotWriteStock() throws Exception {
        trade(); pull();
        var first=request();
        String other=f.archived("B").encodeBody();
        for (var fake : List.of(fromB(first),replace(first,"lease","stale"),
                replace(first,"binding","a".repeat(64)),replace(first,"image",other),
                replace(first,"archive","b".repeat(64)))) {
            assertNotEquals(first,fake);
            assertTrue(port.deliver(f.host,fake).isEmpty());
            assertEquals(5f,port.stock().get("supplies"));
            assertEquals(other,f.archived("B").encodeBody());
        }
        var reply=deliver(first);
        for (var fake : List.of(fromB(reply),replace(reply,"binding","b".repeat(64)),
                replace(reply,"lease","stale"))) {
            port.finish(f.a.sector,fake);
            assertTrue(CoopDebrisCargo.localHold(save));
            assertEquals(920f,f.a.hold.credits.get());
        }
        port.finish(f.a.sector,reply);
        verify(true);
    }
    @Test void noStockOrRefundWhenAuthoritativeProofIsMissing() throws Exception {
        trade(); pull();
        var first=request();
        String raw=f.proofs().remove(f.ticket.id());
        assertTrue(port.deliver(f.host,first).isEmpty());
        assertEquals(5f,port.stock().get("supplies"));
        assertEquals(920f,f.a.hold.credits.get());
        assertTrue(CoopDebrisCargo.localHold(save));
        assertTrue(f.journal.restoreEvidence(f.ticket,raw));
        port.finish(f.a.sector,deliver(request()));
        verify(true);
    }
    @Test void interruptionAfterCargoDebitResumesTheOriginalMarketOrder() throws Exception {
        trade();
        f.a.hold.interruptAfterLoss=true;
        assertTrue(pull().contains("保留"));
        assertEquals(497f,f.a.hold.goods.get("crew"));
        assertEquals(500f,f.a.hold.goods.get("heavy_machinery"));
        assertTrue(port.poll(f.a.sector).isEmpty());
        assertTrue(pull().contains("原市场订单"));
        port.finish(f.a.sector,deliver(request()));
        verify(true);
    }
    @Test void marketAfterPartialAccidentDoesNotChargeCrewTwice() throws Exception {
        f.a.hold.interruptAfterLoss=true;
        assertThrows(IllegalStateException.class,()->f.journal.syncGuest(f.ticket,f.a.sector,"A"));
        trade(); pull();
        port.finish(f.a.sector,deliver(request()));
        verify(true);
    }
    @Test void rejectedOrderInterruptedReturningSoldOre() throws Exception {
        trade(); pull();
        port.stock().put("supplies",1f);
        var answer=deliver(request());
        f.a.hold.interruptAfterDeposit=true;
        port.finish(f.a.sector,answer);
        assertEquals(20f,f.a.hold.goods.get("ore"));
        assertEquals(920f,f.a.hold.credits.get());
        assertTrue(CoopDebrisCargo.localHold(save));
        port.restart();
        assertTrue(port.poll(f.a.sector).isEmpty());
        port.finish(f.a.sector,answer);
        verify(false);
    }
    @Test void rejectedOrderInterruptedRemovingPurchase() throws Exception {
        trade(); pull();
        port.stock().put("supplies",1f);
        var answer=deliver(request());
        f.a.hold.interruptAfterLoss=true;
        port.finish(f.a.sector,answer);
        assertEquals(0f,f.a.hold.goods.get("supplies"));
        assertEquals(920f,f.a.hold.credits.get());
        assertTrue(CoopDebrisCargo.localHold(save));
        port.restart();
        assertTrue(port.poll(f.a.sector).isEmpty());
        verify(false);
    }
    @Test void alreadyClaimedOnOtherDeviceKeepsItsOwnSupplies() throws Exception {
        trade();
        var blank=f.new Guest("A",false);
        blank.restore(f.archived("A"));
        for (var card : blank.cards()) blank.claim(card);
        assertTrue(rememberComplete(f.host,blank.capture(400)));
        assertTrue(pull().contains("原市场订单"));
        assertEquals(4.75f,f.a.hold.goods.get("supplies"));
        port.stock().put("supplies",1f);
        port.finish(f.a.sector,deliver(request()));
        assertEquals(2.75f,f.a.hold.goods.get("supplies"));
        assertEquals(1000f,f.a.hold.credits.get());
        assertEquals(blank.hold.goods,f.a.hold.goods);
        assertTrue(f.a.cards().isEmpty());
        assertTrue(rememberComplete(f.host,f.a.capture(40000)));
        assertEquals(1,f.rolls.get());
    }
    @Test void saleIsNotPaidTwiceAndColdDeviceReceivesTheSameOrder() throws Exception {
        port.trade(f.a.sector,Map.of(),Map.of("ore",5f),90f);
        assertTrue(pull().contains("原市场订单"));
        var answer=deliver(request());
        var cold=f.new Guest("A",false);
        cold.restore(f.archived("A"));
        assertEquals(1090f,cold.hold.credits.get());
        assertEquals(15f,cold.hold.goods.get("ore"));
        port.finish(f.a.sector,answer);
        port.finish(f.a.sector,answer);
        assertEquals(cold.hold.goods,f.a.hold.goods);
        assertEquals(1090f,f.a.hold.credits.get());
        assertEquals(15f,port.stock().get("ore"));
    }
    @Test void boughtReplacementCrewIsAccountedSeparatelyFromTheLoss() throws Exception {
        port.stock().put("crew",10f);
        port.trade(f.a.sector,Map.of("crew",3f),Map.of(),-30f);
        assertTrue(pull().contains("原市场订单"));
        assertEquals(500f,f.a.hold.goods.get("crew"));
        port.finish(f.a.sector,deliver(request()));
        assertEquals(7f,port.stock().get("crew"));
        assertEquals(970f,f.a.hold.credits.get());
        assertEquals(500f,f.a.hold.goods.get("crew"));
        assertTrue(rememberComplete(f.host,f.a.capture(30000)));
    }
    @Test void damagedReceiptOrSwappedDecisionCannotAuthorizeARefund() throws Exception {
        trade(); pull();
        var msg=request();
        var answer=deliver(msg);
        for (var damaged : List.of(replace(answer,"state","REFUND"),replace(answer,"proof","{}"))) {
            port.finish(f.a.sector,damaged);
            assertTrue(CoopDebrisCargo.localHold(save));
            assertEquals(920f,f.a.hold.credits.get());
            assertEquals(2f,f.a.hold.goods.get("supplies"));
        }
        port.finish(f.a.sector,deliver(request()));
        verify(true);
    }
    @Test void staleInputAndOtherOrderNumbersDoNotReplaceTheOriginal() throws Exception {
        String id=trade(); pull();
        var msg=request();
        var original=body(msg);
        var witness=coop.compat.CoopNexCommandLedger.map(original.get("native"));
        var different=new LinkedHashMap<>(witness);
        different.put("nativeStock","c".repeat(64));
        var wrong=replace(msg,"native",different);
        assertTrue(port.deliver(f.host,wrong).isEmpty());
        assertEquals(5f,port.stock().get("supplies"));
        var answer=deliver(msg);
        assertTrue(port.deliver(f.host,wrong).isEmpty());
        String another=UUID.randomUUID().toString();
        String altered=msg.payloadJson().replace(id,another);
        assertNotEquals(msg.payloadJson(),altered);
        var other=new CoopMessages.Message(msg.type(),msg.sessionId(),msg.seq()+50,msg.sentAtMillis(),altered,msg.senderId());
        assertTrue(port.deliver(f.host,other).isEmpty());
        assertEquals(1,((Map<?,?>)f.host.get(HOST)).size());
        port.finish(f.a.sector,answer);
        verify(true);
    }
    @Test void originalBlackMarketTradeWithFractionalQuantities() throws Exception {
        port=new DebrisCheckoutPort(com.fs.starfarer.api.impl.campaign.ids.Submarkets.SUBMARKET_BLACK);
        port.trade(f.a.sector,Map.of("supplies",2.5f),Map.of("ore",1.25f),-80.5f);
        assertTrue(pull().contains("原市场订单"));
        port.finish(f.a.sector,deliver(request()));
        assertFalse(CoopDebrisCargo.localHold(save));
        assertEquals(919.5f,f.a.hold.credits.get());
        assertEquals(2.5f,f.a.hold.goods.get("supplies"));
        assertEquals(18.75f,f.a.hold.goods.get("ore"));
        assertEquals(11.25f,port.stock().get("ore"));
        assertEquals(2.5f,port.stock().get("supplies"));
        assertTrue(rememberComplete(f.host,f.a.capture(60000)));
    }
    @Test void changedBalanceJustBeforeAnswerKeepsOriginalRequestForRetry() throws Exception {
        trade(); pull();
        var answer=deliver(request());
        f.a.hold.credits.add(12f);
        port.finish(f.a.sector,answer);
        assertEquals(932f,f.a.hold.credits.get());
        assertTrue(CoopDebrisCargo.localHold(save));
        port.restart();
        assertTrue(port.poll(f.a.sector).isEmpty());
        f.a.hold.credits.add(-12f);
        port.finish(f.a.sector,deliver(request()));
        verify(true);
    }
    @Test void damagedHostCheckoutIsNeverExecutedAgain() throws Exception {
        String id=trade(); pull();
        var msg=request();
        deliver(msg);
        var rows=coop.compat.CoopNexCommandLedger.map(f.host.get(HOST));
        Object receipt=rows.put("A/"+id,"damaged");
        assertTrue(port.deliver(f.host,msg).isEmpty());
        assertEquals(3f,port.stock().get("supplies"));
        assertTrue(CoopDebrisCargo.localHold(save));
        rows.put("A/"+id,receipt);
        port.finish(f.a.sector,deliver(request()));
        verify(true);
    }

    private void interruptOn(String stage) {
        f.host.put(HOST,new LinkedHashMap<String,String>() {
            boolean once=true;
            @Override public String put(String key,String raw) {
                if (once && stage.equals(CoopDebrisFence.checked(raw).get("stage"))) {
                    once=false;
                    throw new IllegalStateException("stop before host saves "+stage);
                }
                return super.put(key,raw);
            }
        });
    }
    @Test void interruptedAfterHostArchiveBeforeFinalMarketReceiptOnlyFinishesReceipt() throws Exception {
        trade(); pull();
        interruptOn("ACCEPT");
        assertTrue(port.deliver(f.host,request()).isEmpty());
        assertEquals(3f,port.stock().get("supplies"));
        assertEquals(920f,f.archived("A").getCredits());
        assertTrue(CoopDebrisFence.confirmedImage(f.host,f.archived("A")));
        f.host.put(HOST,CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(f.host.get(HOST))));
        var answer=deliver(request());
        assertEquals("ACCEPT",body(answer).get("state"));
        port.finish(f.a.sector,answer);
        verify(true);
    }

    @Test void unprovenShelfWriteIsNeverRunAgainOrGuessedFromQuantities() {
        trade(); pull();
        interruptOn("STOCK");
        assertTrue(port.deliver(f.host,request()).isEmpty());
        assertEquals(3f,port.stock().get("supplies"));
        var decision=deliver(request());
        assertEquals("REVIEW",body(decision).get("state"));
        port.finish(f.a.sector,decision);
        assertTrue(CoopDebrisCargo.localHold(save));
        assertEquals(920f,f.a.hold.credits.get());
        assertEquals(1000f,f.archived("A").getCredits());
        assertEquals(3f,port.stock().get("supplies"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"accept-save","refund-save","accept-unlock","refund-unlock"})
    void marketReceiptMustSurviveInterruptedPublicationAndRestart(String cut) throws Exception {
        boolean accepted=cut.startsWith("accept");
        String id=trade();
        if(!accepted)port.stock().put("supplies",1f);
        assertTrue(pull().contains("原市场订单"));
        var answer=deliver(request());
        String key="coop.marketCommodityCheckouts.recovered.v1";
        var fault=new java.util.AbstractMap<String,Object>(){
            boolean dropped;
            public java.util.Set<Map.Entry<String,Object>> entrySet(){return save.entrySet();}
            @Override public Object put(String k,Object v){
                if(!dropped && cut.endsWith("save") && k.equals(key)){
                    dropped=true;return save.get(k);
                }
                return save.put(k,v);
            }
            @Override public Object remove(Object k){
                if(!dropped && cut.endsWith("unlock") && k.equals("coop.guestSnapshots.debrisHold.v1")){
                    dropped=true;return save.get(k);
                }
                return save.remove(k);
            }
        };
        var wrapped=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,
                f.a.sector,Map.of("getPersistentData",fault));
        port.finish(wrapped,answer);
        assertTrue(fault.dropped);
        assertTrue(CoopDebrisCargo.localHold(save),"lost market receipt must not release the salvage lock");
        assertTrue(((Map<?,?>)save.get(LOCAL)).containsKey(id),"original order required on retry");
        assertEquals(accepted?920f:1000f,f.a.hold.credits.get());
        port.restart();
        port.poll(f.a.sector);
        port.finish(f.a.sector,answer);
        port.finish(f.a.sector,answer);
        assertTrue(((Map<?,?>)save.get(key)).containsKey(id));
        verify(accepted);
    }
}
