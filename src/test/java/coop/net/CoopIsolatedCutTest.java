package coop.net;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.handshake.CoopChecksum.sha256Text;

class CoopIsolatedCutTest {
    private static Map<String,Object> capture(String seats) {
        Map<String,Object> data=new HashMap<>();
        var cut=new CoopRoomSaveCut();
        var source=new CoopRoomSaveCut.Source(){
            public void expire(long now){}
            public String state(long now){return seats;}
            public boolean localSceneRequired(){return false;}
        };
        cut.capture(data,source,()->10L);
        cut.finish(true);
        return data;
    }

    @Test void v3ConnectedSeedCannotGoMissingEvenWhenNoReplyWasStored() {
        var data=capture(json(Map.of("room","R")));
        assertTrue(CoopRoomSaveCut.intact(data));
        String raw=(String)data.get(CoopRoomSaveCut.KEY);
        var body=new TreeMap<>(CoopJson.parseObject(raw.substring(64)));
        body.put("seats",json(Map.of("room","R","peer/A",List.of("CONNECTED","seed","a".repeat(64)))));
        for(boolean missing:List.of(false,true)){
            if(missing)body.remove("responses");
            String encoded=json(body);
            data.put(CoopRoomSaveCut.KEY,sha256Text(encoded)+encoded);
            assertFalse(CoopRoomSaveCut.intact(data));
        }
    }

    @Test void legacyOpaqueAndPrimaryOnlyStillWork() {
        assertTrue(CoopRoomSaveCut.intact(capture("opaque")));
        String hash="b".repeat(64);
        var seats=new TreeMap<String,Object>();
        seats.put("room","R");
        seats.put("primaryOffline",List.of("A",hash));
        seats.put("primary",json(List.of("A",1L,15L)));
        seats.put("peer/A",List.of("RECONNECTING","seed",hash));
        assertTrue(CoopRoomSaveCut.intact(capture(json(seats))));
        seats.put("peer/B",List.of("CONNECTED","seed",hash));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(seats,Map.of(),10L));
        assertTrue(CoopRoomSaveCut.heldPrimaryMatches(seats,Map.of("B","proof"),10L));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(seats,Map.of("B","proof"),15L));
    }

    @Test void olderCancelDoesNotAbortRetryOrRenewPause() {
        var cut=new CoopGuestCut();
        String key=CoopSaveExchange.binding("batch","A","lease");
        assertTrue(cut.start("R","batch",key,1,0,null));
        assertTrue(cut.start("R","batch",key,4,9,null));
        assertFalse(cut.start("R","other",key,20,10,null));
        cut.cancel(key,3);
        assertTrue(cut.active());
        assertFalse(cut.hold("R","A","lease",CoopGuestCut.LIMIT));
        assertTrue(cut.parked());
        cut.cancel(key,5);
        assertFalse(cut.parked());
        assertTrue(cut.request().isEmpty());
    }

    @Test void malformedOrIncompleteSeatsNeverPassWithOtherReplies() {
        var hash="a".repeat(64);
        var ok=List.of("CONNECTED","seed",hash);
        for(Object b:List.of(ok,"bad",List.of(),List.of("CONNECTED","seed"),List.of("OTHER","seed",hash),
                List.of("CONNECTED","other",hash),List.of("CONNECTED","lobby","bad"))) {
            assertFalse(CoopRoomSaveCut.covered(Map.of("peer/A",ok,"peer/B",b),Map.of("A","proof")));
        }
        assertTrue(CoopRoomSaveCut.covered(Map.of("peer/A",ok,"peer/B",ok),Map.of("A","proof","B","proof")));
    }

    @Test void serializationFailureLeavesNoAbortTarget() {
        var exchange=new CoopSaveExchange("R","batch","c","s",
                Map.of("A",new CoopSaveExchange.Seat("lease",1,0)),()->0L);
        exchange.requireWorld(json(Map.of("relations","d","cursor","c")));
        var e=assertThrows(IllegalArgumentException.class,()->exchange.probe("A",7,"",
                List.of(Collections.singletonList((String)null))));
        assertEquals("unsupported JSON value",e.getMessage());
        exchange.cancelProbes((who,body)->fail("unexpected abort"));
    }

    @Test void failedProbeDoesNotScheduleAnAbort() {
        var exchange=new CoopSaveExchange("R","batch","c","s",
                Map.of("A",new CoopSaveExchange.Seat("lease",1,0)),()->0L);
        assertThrows(RuntimeException.class,()->exchange.probe("absent",7));
        var recipients=new ArrayList<String>();
        exchange.cancelProbes((who,body)->recipients.add(who));
        assertTrue(recipients.isEmpty());
        exchange.requireWorld("opaque");
        exchange.probe("A",8);
        exchange.cancelProbes((who,body)->recipients.add(who));
        assertEquals(List.of("A"),recipients);
    }
}
