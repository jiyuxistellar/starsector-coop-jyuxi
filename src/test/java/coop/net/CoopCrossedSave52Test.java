package coop.net;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import coop.save.CoopGuestSnapshotStore;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CoopCrossedSave52Test {
    @ParameterizedTest @CsvSource({"2,true","2,false","3,true","3,false"})
    void deadlineWhileCollectingDoesNotRestoreTheLostSeat(int players,boolean interrupted){
        var source=new CoopRoomSaveCutTest.Source(){
            public String state(long at){
                Map<String,Object> facts=new LinkedHashMap<>();
                facts.put("room","sid");facts.put("hostSent",80L);facts.put("decision",verdict);
                if(players==3)facts.put("peer/B",List.of("CONNECTED","seed",coop.handshake.CoopChecksum.sha256Text("b")));
                return coop.compat.CoopNexCommandLedger.json(facts);
            }
        };
        var data=new LinkedHashMap<String,Object>();
        var cut=new CoopRoomSaveCut();
        cut.capture(data,new CoopRoomSaveCutTest.Source(),()->2000L);cut.finish(true);
        var prior=new LinkedHashMap<>(data);
        long start=55000;
        cut.inspect(data,source,start);var request=cut.request();
        AtomicLong clock=new AtomicLong();
        var seats=players==3?Map.of("B",new CoopSaveExchange.Seat("b",2,1)):Map.<String,CoopSaveExchange.Seat>of();
        var ex=new CoopSaveExchange("sid",request,"campaign","seed",seats,clock::get);
        var guest=coop.career.CoopFreeRecoveryFixture.snapshot("sid","B",start);
        try{
            CoopGuestSnapshotStore.clear();CoopGuestSnapshotStore.bindSession("sid");
            ex.collect(id->ex.probe(id,34L),()->{
                long at=start+clock.get()/1_000_000L;
                source.expire(at);
                if(at>=60000L){
                    assertEquals(1,source.events);
                    String ack=CoopSaveExchange.response(request,"B","b",guest,34L);
                    ex.accept(new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"sid",51L,at,ack,"B"),2,at);
                }
            },()->clock.addAndGet(1_000_000_000L));
            assertEquals(players==3?5_000_000_000L:0L,clock.get());
            ex.validate(seats);
            if(players==3){
                ex.stage(data,(owner,reply)->CoopGuestSnapshotStore.publish(owner,reply.image()));
                assertTrue(CoopGuestSnapshotStore.writeInto(data));cut.peers(ex.proofs(data));
            }
            // There is no second guest to wait for in the two-seat case.
            // Inject a local pause before capture, not a fabricated network reply.
            long at=players==3?60000L:60001L;
            cut.capture(data,source,()->at);
            assertEquals(1,source.events);
            assertTrue(data.get(CoopRoomSaveCut.KEY).toString().contains("expired"));
            cut.finish(!interrupted);
            if(interrupted){
                assertEquals(prior.get(CoopRoomSaveCut.KEY),data.get(CoopRoomSaveCut.KEY));
                assertEquals(prior.get(CoopRoomSaveCut.PAIR),data.get(CoopRoomSaveCut.PAIR));
                assertTrue(CoopRoomSaveCut.intact(prior));
                assertTrue(source.grace.resume("A","sid","first",at+1).isEmpty());
                cut.inspect(data,source,at+2);assertNotEquals(request,cut.request());
                if(players==3){
                    var next=cut.request();
                    var fresh=new CoopSaveExchange("sid",next,"campaign","seed",seats,clock::get);
                    fresh.collect(id->fresh.probe(id,50L),()->{
                        var body=CoopSaveExchange.response(next,"B","b",guest,50L);
                        fresh.accept(new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"sid",61L,at+3,body,"B"),2,at+3);
                    },()->fail("B did not confirm the new request"));
                    fresh.stage(data,(owner,reply)->CoopGuestSnapshotStore.publish(owner,reply.image()));
                    assertTrue(CoopGuestSnapshotStore.writeInto(data));cut.peers(fresh.proofs(data));
                }
                cut.capture(data,source,()->at+3);cut.finish(true);
                assertTrue(CoopRoomSaveCut.intact(data));assertEquals(1,source.events);
            }else{
                assertTrue(CoopRoomSaveCut.intact(data));assertEquals(request,data.get(CoopRoomSaveCut.PAIR));
                if(players==3)assertEquals("B",CoopGuestSnapshotStore.savedPlayers(data,false).get("B").getPlayerId());
            }
        }finally{CoopGuestSnapshotStore.clear();}
    }
}
