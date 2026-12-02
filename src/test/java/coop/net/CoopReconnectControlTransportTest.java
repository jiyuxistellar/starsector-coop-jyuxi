package coop.net;

import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopReconnectControlTransportTest {
    static final class Rig implements AutoCloseable {
        final CoopNetService host=new CoopNetService(3);final List<Socket> sockets=new ArrayList<>();final int port;
        Rig(int peers)throws Exception{
            try(var reserve=new ServerSocket(0)){port=reserve.getLocalPort();}host.startHost(port);
            for(int i=0;i<peers;i++){
                Socket socket=new Socket("127.0.0.1",port);socket.setTcpNoDelay(true);sockets.add(socket);host.flushOutbound();
                send(i,CoopMessages.ping(null,1,1000).withSenderId("peer-"+i));host.flushOutbound();
                assertNotNull(host.pollInbound());assertTrue(host.markPeerProven("peer-"+i));
            }
        }
        void send(int slot,CoopMessages.Message... messages)throws Exception{
            StringBuilder wire=new StringBuilder();for(var m:messages)wire.append(CoopMessages.encode(m)).append('\n');
            sockets.get(slot).getOutputStream().write(wire.toString().getBytes(StandardCharsets.UTF_8));sockets.get(slot).getOutputStream().flush();
        }
        void ingest(){host.beginFrame();host.flushOutbound();}
        @Override public void close()throws Exception{host.shutdown();for(var s:sockets)s.close();}
    }
    static CoopMessages.Message ordinary(int slot,long seq){return CoopMessages.marketTxn("s",seq,1000,"m","open_market","commodity","supplies",1,1,"peer-"+slot).withSenderId("peer-"+slot);}
    static CoopMessages.Message resume(int slot,long seq){return CoopMessages.sessionResumeRequest("s",seq,1000,"peer-"+slot).withSenderId("peer-"+slot);}
    @Test void priorityExtractsAdmittedPeersFairlyAndLeavesEveryOrdinaryRecordInFifo()throws Exception{
        try(var r=new Rig(3)){
            var burst=new CoopMessages.Message[513];for(int i=0;i<512;i++)burst[i]=ordinary(0,i+10);burst[512]=resume(0,900);
            r.send(0,burst);r.send(1,resume(1,901));r.send(2,resume(2,902));
            for(int i=0;i<5;i++)r.ingest();
            for(int i=0;i<3;i++){var control=r.host.pollReconnectControlInboundEntry();assertNotNull(control);assertEquals("peer-"+i,control.message().senderId());assertTrue(r.host.isCurrentInboundConnection(control.connectionGeneration(),control.message().senderId()));}
            assertNull(r.host.pollReconnectControlInboundEntry());
            for(int i=0;i<512;i++)assertEquals(i+10,r.host.pollInboundEntry().message().seq());assertNull(r.host.pollInboundEntry());
            for(int i=0;i<3;i++)assertTrue(r.host.isPeerConnected("peer-"+i));
        }
    }
    @Test void unusedPriorityApiPreservesOriginalMixedFifoExactly()throws Exception{
        try(var r=new Rig(1)){r.send(0,ordinary(0,10),resume(0,11),ordinary(0,12));r.ingest();
            assertEquals(10,r.host.pollInbound().seq());assertEquals(11,r.host.pollInbound().seq());assertEquals(12,r.host.pollInbound().seq());assertNull(r.host.pollReconnectControlInboundEntry());}
    }
    @Test void priorityPollingCannotBuyAnotherFrameOrByteBudget()throws Exception{
        try(var r=new Rig(1)){
            var burst=new CoopMessages.Message[1024];for(int i=0;i<burst.length;i++)burst[i]=resume(0,i+10);r.send(0,burst);r.ingest();
            int frames=r.host.framesInLastPoll();long bytes=r.host.inboundBytesInLastFrame();assertTrue(frames>0&&frames<=CoopNetService.MAX_FRAMES_PER_POLL);
            int controls=0;while(r.host.pollReconnectControlInboundEntry()!=null)controls++;
            assertEquals(frames,controls);for(int i=0;i<1000;i++)assertNull(r.host.pollReconnectControlInboundEntry());
            assertEquals(frames,r.host.framesInLastPoll());assertEquals(bytes,r.host.inboundBytesInLastFrame());
            r.ingest();assertNotNull(r.host.pollReconnectControlInboundEntry());assertTrue(r.host.framesInLastPoll()<=CoopNetService.MAX_FRAMES_PER_POLL);
        }
    }
    @Test void changedSenderNeverEntersControlIndexOrConsumesAnotherSlotsProof()throws Exception{
        try(var r=new Rig(3)){
            r.send(1,resume(0,10));r.send(2,resume(2,11));r.ingest();
            var c=r.host.pollReconnectControlInboundEntry();assertNotNull(c);assertEquals("peer-2",c.message().senderId());
            assertNull(r.host.pollReconnectControlInboundEntry());assertTrue(r.host.isPeerConnected("peer-0"));assertTrue(r.host.isPeerConnected("peer-1"));
            assertTrue(r.host.datagramStats().invalidFrames()>0);
        }
    }
    @Test void retiringOneConnectionIndexRetainsOldReliableDataAndOtherPeersControl()throws Exception{
        try(var r=new Rig(2)){
            long old=r.host.peerConnectionGeneration("peer-0");r.send(0,ordinary(0,10),resume(0,11));r.send(1,resume(1,12));r.ingest();
            r.host.removePeerConnection("peer-0","test departure");
            var c=r.host.pollReconnectControlInboundEntry();assertNotNull(c);assertEquals("peer-1",c.message().senderId());assertNull(r.host.pollReconnectControlInboundEntry());
            var event=r.host.pollInboundEntry();assertEquals(10,event.message().seq());assertEquals(old,event.connectionGeneration());
            var stale=r.host.pollInboundEntry();assertEquals(11,stale.message().seq());assertFalse(r.host.isCurrentInboundConnection(stale.connectionGeneration(),stale.message().senderId()));
        }
    }
    @Test void duplicateProvenLeavesRetainTheirBarrierUntilEachExactGenerationIsConsumed()throws Exception{
        try(var r=new Rig(1)){
            var leave=CoopMessages.sessionLeave("s",40,1000,CoopMessages.LEAVE_REASON_MENU).withSenderId("peer-0");
            r.send(0,leave,leave);r.ingest();
            var first=r.host.pollInboundEntry();var second=r.host.pollInboundEntry();
            assertTrue(r.host.hasPendingSessionLeave("peer-0","s"));assertFalse(r.host.hasPendingSessionLeave("peer-1","s"));
            assertFalse(r.host.hasPendingSessionLeave("peer-0","other"));
            r.host.consumedSessionLeave(first.message(),first.connectionGeneration()+1);
            assertTrue(r.host.hasPendingSessionLeave("peer-0","s"),"foreign generation cannot spend the receipt");
            r.host.consumedSessionLeave(first.message(),first.connectionGeneration());assertTrue(r.host.hasPendingSessionLeave("peer-0","s"));
            r.host.consumedSessionLeave(second.message(),second.connectionGeneration());assertFalse(r.host.hasPendingSessionLeave("peer-0","s"));
            r.send(0,leave);r.ingest();assertTrue(r.host.hasPendingSessionLeave("peer-0","s"));r.host.shutdown();
            assertFalse(r.host.hasPendingSessionLeave("peer-0","s"),"service shutdown releases accepted receipts with its queue");
        }
    }

}
