package coop.util;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.util.CoopNetworkDiagnostics.Event.*;
import static coop.util.CoopNetworkDiagnostics.Failure.*;

class CoopNetworkDiagnosticsTest {
    @Test void firstDropSurvivesRetriesAndSnapshotResetsOnlyWindowCounters() {
        var d=new CoopNetworkDiagnostics("HOST",2);
        d.queue(0,2,true,true,9000,2,35,10000);d.deferred(8192);
        d.event(0,2,TCP_READ_FAILURE,SOCKET);d.event(0,2,CHANNEL_CLOSED,NONE);
        d.event(0,3,ATTACH,NONE);d.event(0,3,RESUME_REQUEST_SENT,NONE);
        String rows=String.join("\n",d.drainRows());
        assertTrue(rows.contains("firstDrop=TCP_READ_FAILURE"));assertTrue(rows.contains("failure=SOCKET"));
        assertTrue(rows.contains("inboundTotalPeak=9000"));assertTrue(rows.contains("deferredPeak=8192"));
        assertTrue(rows.contains("firstDropGeneration=2"));assertTrue(rows.contains("lastDrop=CHANNEL_CLOSED"));assertTrue(rows.contains("lastDropGeneration=2"));
        assertTrue(rows.contains("last=RESUME_REQUEST_SENT"));assertTrue(d.drainRows().isEmpty());
        d.queue(0,3,true,true,1,0,0,0);d.deferred(0);
        assertFalse(String.join("\n",d.drainRows()).contains("TCP_READ_FAILURE"));
    }
    @Test void shutdownAndOtherSlotsCannotErasePendingFirstCause() {
        var d=new CoopNetworkDiagnostics("GUEST",2);
        d.event(0,1,OUTBOUND_QUEUE_CAP,NONE);d.event(1,2,PEER_LEFT,NONE);d.close();
        d.event(0,3,RESUME_ACCEPTED,NONE);
        String rows=String.join("\n",d.drainRows());assertTrue(rows.contains("OUTBOUND_QUEUE_CAP=1"));
        assertTrue(rows.contains("PEER_LEFT=1"));assertFalse(rows.contains("RESUME_ACCEPTED"));
        assertTrue(d.closed());assertTrue(d.drainRows().isEmpty());
    }
    @Test void onlyClosedVocabularyCanReachHistoryAndEveryLifecycleIsDistinct() {
        String secret="password=private nonce=secret 203.0.113.42 player-private";
        assertEquals(SOCKET,CoopNetworkDiagnostics.failure(new java.net.SocketException(secret)));
        var a=new CoopNetworkDiagnostics(secret,1);var b=new CoopNetworkDiagnostics(secret,1);
        for(var d:java.util.List.of(a,b))d.event(0,1,TCP_READ_FAILURE,CoopNetworkDiagnostics.failure(new IllegalStateException(secret)));
        String left=String.join("\n",a.drainRows()),right=String.join("\n",b.drainRows());
        assertFalse(left.contains(secret));assertTrue(left.contains("role=NONE"));assertTrue(left.contains("failure=RUNTIME"));
        assertNotEquals(left,right,"numeric lifecycle distinguishes service restarts");
    }
    @Test void cleanExitDoesNotReportUnexpectedDropAndMetricsDoNotReadObjects() {
        var d=new CoopNetworkDiagnostics("HOST",1);d.event(0,2,PEER_LEFT,NONE);
        String rows=String.join("\n",d.drainRows());assertTrue(rows.contains("firstDrop=NONE"));
        assertFalse(rows.contains("firstDrop=CHANNEL_CLOSED"));
        d.queue(-1,0,false,false,0,0,0,0);d.queue(99,0,false,false,0,0,0,0);assertTrue(d.drainRows().isEmpty());
    }
}
