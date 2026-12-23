package coop.net;

import com.fs.starfarer.api.Global;
import coop.testing.ApiProxies;
import coop.testing.OwnedState;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** V2-i1. A 2-seat host keeps the old authenticated lease so a return can be checked.
 * This is not evidence that the physical channel is available for the next cut. */
class CoopGraceRoster789Test {
    @BeforeEach void setup(){Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);}
    @AfterEach void cleanup(){Global.setSector(null);Global.setSettings(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    private static Map<?,?> seats(CoopRecoveryEquivalence311Test.Rig r) throws Throwable {
        return (Map<?,?>) CoopRecoveryEquivalence311Test.invoke(r.pump,"saveSeats");
    }
    @Test void reserveLeaseButDoNotRequireADisconnectedSocket() throws Throwable {
        try(var r=new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST,2)) {
            String id=r.session.remotePlayerId();String lease=r.lease(id);
            assertEquals(Set.of(id),seats(r).keySet());
            r.net.connected=false;
            assertThrows(IllegalStateException.class,()->seats(r));
            r.begin();assertTrue(r.reconnect().hostWaiting());
            assertTrue(seats(r).isEmpty());
            var source=(CoopRoomSaveCut.Source)OwnedState.get(r.pump,"saveSource");
            String observed=source.state(r.now.get());
            assertTrue(observed.contains("RECONNECTING"));assertFalse(observed.contains(lease));
            assertEquals(lease,r.lease(id));
            assertEquals("CONNECTED",r.session.peerRegistry().find(id).orElseThrow().status().name());
            r.net.connected=true;
            assertThrows(IllegalStateException.class,()->seats(r));
            r.reconnect().abandon();
            assertEquals(Set.of(id),seats(r).keySet());
        }
    }
    @Test void swappedLeaseOrExpiredWindowIsNotOfflineProof() throws Throwable {
        try(var r=new CoopRecoveryEquivalence311Test.Rig(CoopConnectionRole.HOST,2)) {
            String id=r.session.remotePlayerId(),prior=r.lease(id);
            r.net.connected=false;r.begin();
            OwnedState.set(r.peer(id),"peerSessionId","other-lease");
            assertThrows(IllegalStateException.class,()->seats(r));
            OwnedState.set(r.peer(id),"peerSessionId",prior);
            assertTrue(seats(r).isEmpty());
            r.now.addAndGet(60001);
            assertThrows(IllegalStateException.class,()->seats(r));
        }
    }

    @Test void historicalHoldNeedsMatchingLeaseOwnerAndCutWithoutAcknowledgement() {
        String lease = "a".repeat(64);
        var saved=new HashMap<String,Object>();
        saved.put("primaryOffline",List.of("A",lease));
        saved.put("room","r");
        saved.put("peer/A",List.of("RECONNECTING","seed",lease));
        saved.put("primary","[\"A\",100,60100]");
        assertTrue(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),100));
        assertTrue(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),60099));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),99));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),60100));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of("A","fake"),150));
        saved.put("peer/B",List.of("CONNECTED","seed","b".repeat(64)));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),150));
        saved.remove("peer/B");
        saved.put("peer/A",List.of("RECONNECTING","seed","f".repeat(64)));
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),150));
        saved.put("peer/A",List.of("RECONNECTING","seed",lease));
        saved.put("primary","[\"B\",100,60100]");
        assertFalse(CoopRoomSaveCut.heldPrimaryMatches(saved,Map.of(),150));
    }
}
