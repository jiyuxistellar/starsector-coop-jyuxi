package coop.net;

import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaveExchangeTest {
    final AtomicLong clock=new AtomicLong();
    final Map<String,CoopSaveExchange.Seat> seats=Map.of("A",new CoopSaveExchange.Seat("one",2,3),
            "B",new CoopSaveExchange.Seat("two",8,6));
    final CoopSaveExchange exchange=new CoopSaveExchange("s","r","campaign","seed",seats,clock::get);
    static CoopMessages.Message packet(String who,String lease,String request,long seq) {
        return new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"s",seq,10,
                CoopSaveExchange.response(request,who,lease,null),who);
    }
    @Test void timeoutAllRetriesShareBudgetOldGenerationOldLeaseRequestAndStaleIgnored() {
        var probes=new HashMap<String,Integer>();
        assertThrows(IllegalStateException.class,()->exchange.collect(id->{exchange.probe(id,0);probes.merge(id,1,Integer::sum);},()->{
            exchange.accept(packet("A","one","r",4),2,1);
            exchange.accept(packet("B","old","r",10),8,1);
            exchange.accept(packet("B","two","r",9),7,1);
            exchange.accept(packet("B","two","r",6),8,1);
            exchange.accept(packet("B","two","old",8),8,1);
        },()->clock.addAndGet(1_000_000_000L)));
        assertEquals(15_000_000_000L,clock.get());assertEquals(Map.of("A",1,"B",8),probes);
        exchange.accept(packet("B","two","r",17),8,1);
        assertThrows(IllegalStateException.class,()->exchange.validate(seats));
        assertThrows(IllegalStateException.class,()->exchange.collect(x->{},()->{},()->{}));
    }
    @Test void bothRepliesNoEvidenceForHeldStateAndRotatedLease() {
        exchange.collect(id->exchange.probe(id,0),()->{
            exchange.accept(packet("A","one","r",4),2,1);
            exchange.accept(packet("B","two","r",7),8,1);
        },()->fail("unnecessary wait"));
        exchange.validate(seats);
        assertThrows(IllegalStateException.class,()->exchange.stage(new HashMap<>(),(id,reply)->fail("issued")));
        var after=new HashMap<>(seats);
        after.put("B",new CoopSaveExchange.Seat("new",8,6));
        assertThrows(IllegalStateException.class,()->exchange.validate(after));
        after.put("B",new CoopSaveExchange.Seat("two",8,100));
        assertThrows(IllegalStateException.class,()->exchange.validate(after));
    }
    @Test void receiptMustHaveSeenTheActualHostRequest() {
        assertThrows(IllegalStateException.class,()->exchange.collect(id->exchange.probe(id,37),()->{
            exchange.accept(packet("A","one","r",4),2,1);
            exchange.accept(packet("B","two","r",8),8,1);
        },()->clock.set(CoopSaveExchange.LIMIT)));
        assertThrows(IllegalStateException.class,()->exchange.validate(seats));
    }
    @Test void localSnapshotCannotCarryPriorRoomProofOrOverwriteNewCut() {
        var data=new HashMap<String,Object>();
        String body=coop.compat.CoopNexCommandLedger.json(Map.of("sequence",17L,"responses",Map.of(),"request","old"));
        String original=coop.handshake.CoopChecksum.sha256Text(body)+body;
        data.put(CoopRoomSaveCut.KEY,original);
        var restore=CoopNetPump.localSaveMarker(data);
        assertFalse(data.get(CoopRoomSaveCut.KEY).toString().contains("responses"));
        assertTrue(CoopNetPump.verifySavedRoom(data));
        restore.run();assertEquals(original,data.get(CoopRoomSaveCut.KEY));
        var conflict=CoopNetPump.localSaveMarker(data);
        data.put(CoopRoomSaveCut.KEY,"foreign");
        assertThrows(IllegalStateException.class,conflict::run);
        assertEquals("foreign",data.get(CoopRoomSaveCut.KEY));
    }
    @TestFactory List<DynamicTest> cutoff() {
        var cases=new ArrayList<DynamicTest>();
        for(long offset:List.of(-1L,0L,1L)) cases.add(DynamicTest.dynamicTest("budget "+offset,()->{
            AtomicLong time=new AtomicLong();
            var ex=new CoopSaveExchange("s","r","campaign","seed",seats,time::get);
            Runnable collect=()->ex.collect(id->ex.probe(id,0),()->{
                time.set(CoopSaveExchange.LIMIT+offset);
                ex.accept(packet("A","one","r",4),2,1);
                ex.accept(packet("B","two","r",7),8,1);
            },()->fail("late"));
            if (offset<0) {collect.run();ex.validate(seats);}
            else assertThrows(IllegalStateException.class,collect::run);
        }));
        return cases;
    }

    @Test void probeCarriesOnlyTheDigestAndCursorNotMarketOrAssetClaims(){
        var digest="2".repeat(64);
        exchange.requireWorld(coop.compat.CoopNexCommandLedger.json(Map.of("relations",digest,
                "cursor","verified/1","events.market","conflict")));
        var p=CoopJson.parseObject(exchange.probe("A",4));
        assertEquals(digest,p.get("relations"));assertEquals("verified/1",p.get("cursor"));
        assertFalse(p.containsKey("events.market"));
    }

    private static coop.save.CoopGuestSnapshot machinery(int count) {
        var snapshot=new coop.save.CoopGuestSnapshot();
        snapshot.setSessionId("s");snapshot.setCampaignId("campaign");snapshot.setPlayerId("A");
        snapshot.setSeedString("seed");snapshot.setFleetImage("archive");
        snapshot.setCargo(List.of(new coop.save.CoopGuestSnapshot.CargoStack("RESOURCES","heavy_machinery",count)));
        return snapshot;
    }
    private static Map<String,Object> interruptedOrder() {
        var row=Map.of("state","COMMITTED","owner","A","paired","GUEST",
                "seal",coop.handshake.CoopChecksum.sha256Text("native"));
        String checked=coop.compat.CoopNexCommandLedger.json(Map.of("data",row,
                "hash",coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(row))));
        var data=new HashMap<String,Object>();
        data.put("coop.career.debrisOperations.v1",Map.of("order",checked));
        data.put("coop.career.debrisNativeResults.v1",Map.of("order","native"));
        data.put("coop.guestSnapshots.lastComplete.v1",Map.of("A",machinery(29)));
        assertTrue(coop.save.CoopDebrisFence.busy(data,"A"));
        return data;
    }
    private CoopSaveExchange returned(boolean held) {
        var ex=new CoopSaveExchange("s","r","campaign","seed",Map.of("A",seats.get("A")),clock::get);
        var frame=new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"s",252,10,
                CoopSaveExchange.response("r","A","one",held?null:machinery(33),986),"A");
        ex.collect(id->ex.probe(id,986),()->ex.accept(frame,2,1),()->fail("lost reply"));
        ex.validate(Map.of("A",seats.get("A")));
        return ex;
    }
    @Test void oldLocalSaveCannotMaskUnacknowledgedDebrisBySendingAnOrdinaryImage() {
        var data=interruptedOrder();
        var evidence=Map.copyOf(data);
        var stale=returned(false);
        var failure=assertThrows(IllegalStateException.class,()->stale.stage(data,(id,reply)->fail("stale publish")));
        assertTrue(failure.getMessage().contains("B16"));
        assertThrows(IllegalStateException.class,()->stale.proofs(data));
        assertEquals(evidence,data);
    }
    @Test void mereHeldFlagWithoutOriginalReceiptCannotCertifyAReconciliationCheckpoint() {
        var data=interruptedOrder();
        var original=returned(true);
        assertThrows(IllegalStateException.class,()->original.stage(data,(id,reply)->fail("no write")));
        assertThrows(IllegalStateException.class,()->original.proofs(data));
    }

    @Test void secondReplyCannotReplaceTheReservationUnderOneLease() {
        var ex=new CoopSaveExchange("s","r","campaign","seed",Map.of("A",seats.get("A")),clock::get);
        ex.probe("A",986);
        for (int i=0;i<2;i++) {
            var packet=new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"s",252+i,10,
                CoopSaveExchange.response("r","A","one",null,986,"",(i==0?"a":"b").repeat(64)),"A");
            if (i==0) ex.accept(packet,2,1);
            else assertThrows(IllegalStateException.class,()->ex.accept(packet,2,2));
        }
    }
}
