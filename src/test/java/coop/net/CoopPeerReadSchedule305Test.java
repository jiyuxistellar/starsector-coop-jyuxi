package coop.net;

import java.io.ByteArrayOutputStream;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.channels.spi.SelectorProvider;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopPeerReadSchedule305Test {
    @Test void everySlotStartsOncePerCycleAndRepeatedPollsKeepTheSameOrder() {
        var order=new CoopPeerReadSchedule();
        for(int frame=0;frame<6;frame++) {
            order.beginFrame(3);
            for(int repeat=0;repeat<3;repeat++)
                assertEquals(List.of(frame%3,(frame+1)%3,(frame+2)%3),
                        List.of(order.slot(0,3),order.slot(1,3),order.slot(2,3)));
        }
        order.clear();order.beginFrame(3);assertEquals(0,order.slot(0,3));
    }

    @Test void busyFirstPeerCannotStarveOtherSeatsBeyondOneRotation() throws Exception {
        var service=new CoopNetService(()->1000L,3);
        var a=new Fixed();var b=new Fixed();var c=new Fixed();
        service.peerForTest(0).attach(a,InetAddress.getLoopbackAddress(),1000,false,1);
        service.peerForTest(1).attach(b,InetAddress.getLoopbackAddress(),1000,false,2);
        service.peerForTest(2).attach(c,InetAddress.getLoopbackAddress(),1000,false,3);
        b.feed(frame("B"));c.feed(frame("C"));var senders=new HashSet<String>();
        for(int tick=0;tick<3;tick++) {
            var burst=new ByteArrayOutputStream();for(int i=0;i<256;i++)burst.write(frame("A"));
            a.feed(burst.toByteArray());service.beginFrame();service.flushOutbound();
            int delivered=0;CoopNetService.Inbound incoming;
            while((incoming=service.pollInboundEntry())!=null){senders.add(incoming.message().senderId());delivered++;}
            assertTrue(delivered<=256,"global receive ceiling is still per frame");
        }
        assertTrue(senders.containsAll(Set.of("A","B","C")));
        assertTrue(b.reads>0&&c.reads>0);
    }

    static byte[] frame(String sender) {
        return (CoopMessages.encode(new CoopMessages.Message(CoopMessages.Type.PING,"s",1,1000,"{}",sender))+"\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    static final class Fixed extends SocketChannel {
        ByteBuffer pending=ByteBuffer.allocate(0);int reads;
        Fixed(){super(SelectorProvider.provider());}
        void feed(byte[] bytes){pending=ByteBuffer.wrap(bytes);}
        public int read(ByteBuffer out){reads++;int n=Math.min(out.remaining(),pending.remaining());for(int i=0;i<n;i++)out.put(pending.get());return n;}
        public long read(ByteBuffer[] out,int offset,int length){return read(out[offset]);}
        public int write(ByteBuffer in){int n=in.remaining();in.position(in.limit());return n;}
        public long write(ByteBuffer[] in,int offset,int length){return write(in[offset]);}
        protected void implCloseSelectableChannel(){} protected void implConfigureBlocking(boolean block){}
        public SocketChannel bind(SocketAddress address){return this;} public <T>SocketChannel setOption(SocketOption<T> key,T value){return this;}
        public SocketChannel shutdownInput(){return this;} public SocketChannel shutdownOutput(){return this;}
        public Socket socket(){return new Socket();} public boolean isConnected(){return true;} public boolean isConnectionPending(){return false;}
        public boolean connect(SocketAddress address){return true;} public boolean finishConnect(){return true;}
        public SocketAddress getRemoteAddress(){return new InetSocketAddress("127.0.0.1",1234);} public SocketAddress getLocalAddress(){return null;}
        public <T>T getOption(SocketOption<T> key){return null;} public Set<SocketOption<?>> supportedOptions(){return Set.of();}
    }
}
