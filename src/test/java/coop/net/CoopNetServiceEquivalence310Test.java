package coop.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.SelectorProvider;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static org.junit.jupiter.api.Assertions.*;

/** Replays unchanged 109 transport entry points against actual old/new production JARs.
 * Scripted channel I/O makes boundaries, partial writes and failures deterministic without sleeps.
 */
class CoopNetServiceEquivalence310Test {
    @TestFactory Stream<DynamicTest> transportScenarios() {
        List<Scenario> cases = new ArrayList<>();
        for (String bound : Arrays.asList(null, "", "A", " ")) {
            for (String claimed : Arrays.asList(null, "", "A", "B", " ")) {
                cases.add(new Scenario("identity-" + cases.size(), rig -> {
                    CoopPeerLink p = rig.peer(0); set(p,"senderId",bound);
                    rig.frame(0, message(CoopMessages.Type.PING, 1, claimed));
                    boolean rejected = bound != null && !bound.isEmpty() && claimed != null
                            && !claimed.isEmpty() && !bound.equals(claimed);
                    assertEquals(rejected ? 0 : 1, rig.inbox().size());
                    assertEquals(rejected ? 1 : 0, p.invalidFrames());
                }));
            }
        }
        for(String invalid:List.of("", " ", "{broken")) {
            cases.add(new Scenario("malformed-"+cases.size(),rig->{
                invoke(rig.net,"handleFrame",new Class<?>[]{CoopPeerLink.class,String.class},rig.peer(0),invalid);
                assertEquals(1,rig.peer(0).invalidFrames());assertEquals(0,rig.inbox().size());
            }));
        }
        for(String state:List.of("null","closed","disconnected")) {
            cases.add(new Scenario("unusable-channel-"+state,rig->{
                var p=rig.peer(0);p.outbound().add(message(CoopMessages.Type.PING,1,"H"));
                if(state.equals("null"))p.detach();
                if(state.equals("closed"))try{rig.channel(0).close();}catch(IOException ex){throw new AssertionError(ex);}
                if(state.equals("disconnected"))rig.channel(0).connected=false;
                rig.read(0);rig.flush(0);assertEquals(0,rig.channel(0).readCalls);
                assertEquals(1,p.outbound().size());assertEquals(0,rig.channel(0).wire.size());
            }));
        }
        for (boolean proven : List.of(false,true)) {
            cases.add(new Scenario("leave-proof-" + proven, rig -> {
                CoopPeerLink p=rig.peer(0); p.learnSenderId("A"); if(proven)p.markProven();
                var leave=message(CoopMessages.Type.SESSION_LEAVE,5,null);
                rig.frame(0,leave);
                assertTrue(p.peerAnnouncedLeave());
                assertEquals(proven,rig.net.hasPendingSessionLeave("A","s"));
                var receipt=rig.inbox().poll(); assertNotNull(receipt);
                boolean unproven=rig.net.sessionLeaveWasUnproven(receipt.message(),receipt.connectionGeneration());
                assertEquals(!proven,unproven);
                rig.events.add("leave-unproven="+unproven);
                rig.inbox().add(0,receipt,false);
            }));
        }
        cases.add(new Scenario("fragments-and-first-read-clock", rig -> {
            var p=rig.peer(0); rig.channel(0).reads.add(bytes(message(CoopMessages.Type.PING,1,"A"),false));
            rig.channel(0).reads.add("\n".getBytes(StandardCharsets.UTF_8));
            rig.channel(0).reads.add(bytes(message(CoopMessages.Type.PONG,2,null),true));
            rig.read(0); assertEquals(2,rig.inbox().size());
            assertEquals(1001,p.lastInboundFrameAtMillis(),"only initial successful socket read refreshes the silence clock");
        }));
        cases.add(new Scenario("residual-frame-then-next-call", rig -> {
            byte[] wire=bytes(message(CoopMessages.Type.PING,1,"A"),true);
            rig.channel(0).reads.add(Arrays.copyOf(wire,wire.length-3));rig.read(0);
            assertEquals(0,rig.inbox().size()); rig.events.add("boundary-partial");
            rig.channel(0).reads.add(Arrays.copyOfRange(wire,wire.length-3,wire.length));rig.read(0);
            assertEquals(1,rig.inbox().size());
        }));
        cases.add(new Scenario("frame-budget-deferred-order", rig -> {
            set(rig.net,"framesThisPoll",CoopNetService.MAX_FRAMES_PER_POLL-1);
            rig.channel(0).reads.add(concat(bytes(message(CoopMessages.Type.PING,1,"A"),true),bytes(message(CoopMessages.Type.PONG,2,null),true)));
            rig.read(0); assertEquals(1,rig.inbox().size()); assertNotNull(rig.peer(0).deferredInbound());
            rig.events.add("boundary-budget");rig.net.beginFrame();rig.read(0);
            assertEquals(2,rig.inbox().size());assertNull(rig.peer(0).deferredInbound());
        }));
        cases.add(new Scenario("deferred-respects-spent-budget", rig -> {
            rig.peer(0).deferInbound(ByteBuffer.wrap(bytes(message(CoopMessages.Type.PING,1,"A"),true)));
            set(rig.net,"framesThisPoll",CoopNetService.MAX_FRAMES_PER_POLL);rig.read(0);
            assertNotNull(rig.peer(0).deferredInbound());assertEquals(0,rig.channel(0).readCalls);
        }));
        cases.add(new Scenario("already-charged-deferred-frames-before-byte-budget", rig -> {
            set(rig.net,"inboundBytesThisFrame",(long)CoopNetService.MAX_INBOUND_BYTES_PER_FRAME);
            rig.peer(0).deferInbound(ByteBuffer.wrap(bytes(message(CoopMessages.Type.PING,1,"A"),true)));
            rig.read(0);assertEquals(1,rig.inbox().size());assertEquals(0,rig.channel(0).readCalls);
        }));
        cases.add(new Scenario("shared-frame-budget-does-not-reset-for-second-peer", rig -> {
            set(rig.net,"framesThisPoll",CoopNetService.MAX_FRAMES_PER_POLL-1);
            rig.channel(0).reads.add(bytes(message(CoopMessages.Type.PING,1,"A"),true));
            rig.channel(1).reads.add(bytes(message(CoopMessages.Type.PING,2,"B"),true));
            rig.read(0);rig.read(1);assertEquals(1,rig.inbox().size());assertEquals(0,rig.channel(1).readCalls);
        }));
        cases.add(new Scenario("byte-budget-initially-spent", rig -> {
            set(rig.net,"inboundBytesThisFrame",(long)CoopNetService.MAX_INBOUND_BYTES_PER_FRAME);rig.read(0);
            assertEquals(0,rig.channel(0).readCalls);
        }));
        cases.add(new Scenario("byte-budget-after-first-read", rig -> {
            set(rig.net,"inboundBytesThisFrame",(long)CoopNetService.MAX_INBOUND_BYTES_PER_FRAME-1);
            rig.channel(0).reads.add("unframed".getBytes(StandardCharsets.UTF_8));rig.channel(0).reads.add("unread".getBytes(StandardCharsets.UTF_8));
            rig.read(0); assertEquals(1,rig.channel(0).readCalls);assertEquals(1,rig.channel(0).reads.size());
        }));
        cases.add(new Scenario("invalid-frame-closes-mid-buffer", rig -> {
            set(rig.peer(0),"invalidFrames",CoopNetService.PRE_SESSION_INVALID_FRAME_LIMIT-1);
            rig.channel(0).reads.add(concat("\n".getBytes(StandardCharsets.UTF_8),bytes(message(CoopMessages.Type.PING,1,"A"),true)));
            rig.read(0);assertNull(rig.peer(0).channel());assertEquals(0,rig.inbox().size());
        }));
        for(boolean leave:List.of(false,true)) for(boolean exception:List.of(false,true)) {
            cases.add(new Scenario("read-end-"+leave+"-"+exception,rig -> {
                if(leave)rig.peer(0).notePeerAnnouncedLeave();
                rig.peer(0).learnSenderId("A");rig.peer(0).markProven();
                rig.channel(0).reads.add(exception ? new IOException("scripted-read") : Integer.valueOf(-1));
                rig.read(0);assertNull(rig.peer(0).channel());
            }));
        }
        for(String end:List.of("idle","eof","exception","leave-eof")) {
            cases.add(new Scenario("discard-fault-"+end,rig->{
                set(rig.net,"netFault",CoopNetFault.discard(1000,60));
                rig.peer(0).deferInbound(ByteBuffer.wrap(new byte[]{1,2,3}));
                if(end.equals("leave-eof"))rig.peer(0).notePeerAnnouncedLeave();
                rig.channel(0).reads.add(bytes(message(CoopMessages.Type.PING,1,"A"),true));
                rig.channel(0).reads.add(end.equals("exception")?new IOException("discard-read"):
                        Integer.valueOf(end.contains("eof")?-1:0));
                rig.read(0);assertEquals(0,rig.inbox().size());assertEquals(0,rig.net.framesInLastPoll());
                assertEquals(0,rig.net.inboundBytesInLastFrame());assertEquals(1000,rig.peer(0).lastInboundFrameAtMillis());
                assertNull(rig.peer(0).deferredInbound());
            }));
        }
        cases.add(new Scenario("separate-peer-framers-and-generations",rig -> {
            for(int i=0;i<3;i++)rig.channel(i).reads.add(bytes(message(CoopMessages.Type.PING,i+1,"G"+i),true));
            rig.read(2);rig.read(0);rig.read(1);assertEquals(3,rig.inbox().size());
            assertEquals("G0",rig.peer(0).senderId());assertEquals("G2",rig.peer(2).senderId());
        }));
        for(boolean token:List.of(false,true))for(boolean proven:List.of(false,true))for(boolean gate:List.of(false,true)) {
            cases.add(new Scenario("queue-admission-"+token+"-"+proven+"-"+gate,rig -> {
                if(token)set(rig.net,"expectedSessionToken","t");if(proven)rig.peer(0).markProven();
                if(gate)rig.net.setOutboundWriteGate(type->{rig.events.add("gate="+type);return type!=CoopMessages.Type.PING;});
                rig.peer(0).outbound().addAll(List.of(message(CoopMessages.Type.PING,1,"H"),message(CoopMessages.Type.SESSION_RESUME_REQUEST,2,"H"),message(CoopMessages.Type.PONG,3,"H"),message(CoopMessages.Type.MARKET_TXN,4,"H")));
                rig.flush(0);
                assertNull(rig.peer(0).pendingWrite());
                assertEquals((token&&!proven?1:0)+(gate?1:0),rig.peer(0).outbound().size());
            }));
        }
        cases.add(new Scenario("pending-tail-before-current-queue",rig -> {
            var prior=message(CoopMessages.Type.PING,1,"H");rig.peer(0).setPendingWrite(ByteBuffer.wrap(new byte[]{7,8,9}),prior);
            rig.peer(0).outbound().add(message(CoopMessages.Type.PONG,2,"H"));rig.channel(0).writes.add(1);rig.channel(0).writes.add(0);
            rig.flush(0);assertEquals(2,rig.peer(0).pendingWrite().remaining());assertEquals(1,rig.peer(0).outbound().size());
            rig.events.add("boundary-pending");rig.flush(0);assertNull(rig.peer(0).pendingWrite());assertTrue(rig.peer(0).outbound().isEmpty());
        }));
        cases.add(new Scenario("new-write-parks-before-next-queue-message",rig -> {
            rig.peer(0).outbound().addAll(List.of(message(CoopMessages.Type.PING,1,"H"),message(CoopMessages.Type.PONG,2,"H")));
            rig.channel(0).writes.add(5);rig.channel(0).writes.add(0);rig.flush(0);
            assertNotNull(rig.peer(0).pendingWrite());assertEquals(1,rig.peer(0).outbound().size());
            rig.events.add("boundary-partial-write");rig.flush(0);assertNull(rig.peer(0).pendingWrite());assertTrue(rig.peer(0).outbound().isEmpty());
        }));
        cases.add(new Scenario("write-failure-requeues-current-before-following",rig -> {
            rig.peer(0).outbound().addAll(List.of(message(CoopMessages.Type.MARKET_TXN,1,"H"),message(CoopMessages.Type.PING,2,"H")));
            rig.channel(0).writes.add(new IOException("scripted-write"));rig.flush(0);
            assertNull(rig.peer(0).channel());assertEquals(List.of(1L,2L),rig.peer(0).outbound().stream().map(CoopMessages.Message::seq).toList());
        }));
        cases.add(new Scenario("gate-failure-keeps-queue-and-closes",rig -> {
            rig.peer(0).outbound().addAll(List.of(message(CoopMessages.Type.PING,1,"H"),message(CoopMessages.Type.PONG,2,"H")));
            rig.net.setOutboundWriteGate(type->{rig.events.add("gate-throws="+type);throw new IllegalStateException("scripted-gate");});rig.flush(0);
            assertNull(rig.peer(0).channel());assertEquals(2,rig.peer(0).outbound().size());
        }));
        cases.add(new Scenario("oversized-outbound-dropped-next-message-survives",rig -> {
            rig.peer(0).outbound().add(new CoopMessages.Message(CoopMessages.Type.PING,"s",1,100,"x".repeat(CoopNetService.MAX_FRAME_BYTES),"H"));
            rig.peer(0).outbound().add(message(CoopMessages.Type.PONG,2,"H"));rig.flush(0);
            assertTrue(rig.peer(0).outbound().isEmpty());assertTrue(rig.channel(0).wire.toString(StandardCharsets.UTF_8).contains("PONG"));
            assertFalse(rig.channel(0).wire.toString(StandardCharsets.UTF_8).contains("PING"));
        }));
        cases.add(new Scenario("queue-flush-peer-isolation",rig -> {
            for(int i=0;i<3;i++)rig.peer(i).outbound().add(message(CoopMessages.Type.PING,i+1,"H"));
            rig.channel(1).writes.add(0);rig.flush(1);rig.flush(2);rig.flush(0);
            assertNotNull(rig.peer(1).pendingWrite());assertNull(rig.peer(0).pendingWrite());assertNull(rig.peer(2).pendingWrite());
        }));
        return cases.stream().map(c->DynamicTest.dynamicTest(c.id,()->{
            try(Rig rig=new Rig()) {c.run.accept(rig);emit(c.id,rig.snapshot());}
        }));
    }
    record Scenario(String id, Consumer<Rig> run){}
    static void emit(String id,JSONArray value){System.out.println("COOP_EQUIVALENCE netservice/"+id+" "+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));}
    static CoopMessages.Message message(CoopMessages.Type type,long seq,String sender){return new CoopMessages.Message(type,"s",seq,100+seq,"{\"n\":"+seq+"}",sender);}
    static byte[] bytes(CoopMessages.Message m,boolean newline){return (CoopMessages.encode(m)+(newline?"\n":"")).getBytes(StandardCharsets.UTF_8);}
    static byte[] concat(byte[] a,byte[] b){byte[] r=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,r,a.length,b.length);return r;}
    static Object get(Object obj,String name){try{Field f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(obj);}catch(Exception ex){throw new AssertionError(ex);}}
    static void set(Object obj,String name,Object value){try{Field f=obj.getClass().getDeclaredField(name);f.setAccessible(true);f.set(obj,value);}catch(Exception ex){throw new AssertionError(ex);}}
    static void invoke(CoopNetService service,String name,Class<?>[] types,Object... values){try{Method m=CoopNetService.class.getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(service,values);}catch(InvocationTargetException ex){throw new AssertionError(ex.getCause());}catch(Exception ex){throw new AssertionError(ex);}}
    static Object nullable(Object o){return o==null?JSONObject.NULL:o;}
    static JSONArray messageData(CoopMessages.Message m){return m==null?null:new JSONArray(Arrays.asList(m.type().name(),nullable(m.sessionId()),m.seq(),m.sentAtMillis(),m.payloadJson(),nullable(m.senderId())));}
    static Object bufferData(ByteBuffer b){if(b==null)return JSONObject.NULL;ByteBuffer view=b.asReadOnlyBuffer();byte[] bytes=new byte[view.remaining()];view.get(bytes);return Base64.getEncoder().encodeToString(bytes);}
    static final class Rig implements AutoCloseable {
        final List<String> events=new ArrayList<>(); long clock=1000;
        final CoopNetService net=new CoopNetService(()->{events.add("clock="+(++clock));return clock;},3);
        final List<ScriptChannel> channels=new ArrayList<>();
        Rig(){set(net,"role",CoopConnectionRole.HOST);for(int i=0;i<3;i++){var c=new ScriptChannel(i,events);channels.add(c);peer(i).attach(c,InetAddress.getLoopbackAddress(),1000,true,10+i);inbox().connection(i,10+i);}}
        CoopPeerLink peer(int i){return net.peerForTest(i);} ScriptChannel channel(int i){return channels.get(i);}
        @SuppressWarnings("unchecked") CoopReconnectInbox<CoopNetService.Inbound> inbox(){return (CoopReconnectInbox<CoopNetService.Inbound>)get(net,"inbound");}
        void frame(int i,CoopMessages.Message m){invoke(net,"handleFrame",new Class<?>[]{CoopPeerLink.class,String.class},peer(i),CoopMessages.encode(m));}
        void read(int i){invoke(net,"readAvailableLocked",new Class<?>[]{CoopPeerLink.class},peer(i));}
        void flush(int i){invoke(net,"flushOutboundLocked",new Class<?>[]{CoopPeerLink.class},peer(i));}
        JSONArray snapshot(){
            JSONArray peers=new JSONArray();for(int i=0;i<3;i++){var p=peer(i);JSONArray queued=new JSONArray();for(var m:p.outbound())queued.put(messageData(m));
                JSONArray unacked=new JSONArray();for(Object m:((Map<?,?>)get(p,"unacked")).values())unacked.put(messageData((CoopMessages.Message)m));
                peers.put(new JSONArray(Arrays.asList(i,p.attachGeneration(),nullable(p.senderId()),p.proven(),p.peerAnnouncedLeave(),p.channel()!=null,p.invalidFrames(),p.lastInboundFrameAtMillis(),bufferData(p.deferredInbound()),bufferData(p.pendingWrite()),nullable(messageData(p.pendingWriteMessage())),queued,unacked,Base64.getEncoder().encodeToString(channel(i).wire.toByteArray()))));}
            JSONArray inbound=new JSONArray();CoopNetService.Inbound entry;while((entry=inbox().poll())!=null)inbound.put(new JSONArray().put(entry.connectionGeneration()).put(messageData(entry.message())));
            JSONArray disconnect=new JSONArray();for(var d:net.drainPeerDisconnectEvents())disconnect.put(new JSONArray().put(d.playerId()).put(d.attachGeneration()).put(d.disconnectedAtMillis()));
            CoopNetFault fault=(CoopNetFault)get(net,"netFault");
            Object faultData=fault==null?JSONObject.NULL:new JSONArray().put(fault.mode().name()).put(fault.discardedBytes()).put(fault.droppedDatagrams());
            return new JSONArray().put(new JSONArray(events)).put(peers).put(inbound).put(disconnect).put(net.framesInLastPoll()).put(net.inboundBytesInLastFrame()).put(get(net,"invalidFrames")).put(get(net,"connectionsDroppedForGarbage")).put(faultData);
        }
        public void close(){net.shutdown();}
    }
    static final class ScriptChannel extends SocketChannel {
        final int slot;final List<String> trace;final Deque<Object> reads=new ArrayDeque<>(),writes=new ArrayDeque<>();final ByteArrayOutputStream wire=new ByteArrayOutputStream();int readCalls;boolean connected=true;
        ScriptChannel(int slot,List<String> trace){super(SelectorProvider.provider());this.slot=slot;this.trace=trace;}
        public int read(ByteBuffer dst)throws IOException{readCalls++;Object item=reads.isEmpty()?Integer.valueOf(0):reads.removeFirst();if(item instanceof IOException ex){trace.add("read-throw="+slot+":"+ex.getMessage());throw ex;}if(item instanceof Integer n){trace.add("read="+slot+":"+n);return n;}byte[] b=(byte[])item;int n=Math.min(dst.remaining(),b.length);dst.put(b,0,n);if(n<b.length)reads.addFirst(Arrays.copyOfRange(b,n,b.length));trace.add("read="+slot+":"+n+":"+Base64.getEncoder().encodeToString(Arrays.copyOf(b,n)));return n;}
        public int write(ByteBuffer src)throws IOException{Object item=writes.isEmpty()?Integer.valueOf(src.remaining()):writes.removeFirst();if(item instanceof IOException ex){trace.add("write-throw="+slot+":"+ex.getMessage());throw ex;}int n=Math.min(src.remaining(),(Integer)item);byte[] b=new byte[n];src.get(b);wire.write(b);trace.add("write="+slot+":"+n+":"+Base64.getEncoder().encodeToString(b));return n;}
        public boolean isConnected(){trace.add("connected="+slot+":"+connected);return connected;}
        protected void implCloseSelectableChannel(){trace.add("close="+slot);}protected void implConfigureBlocking(boolean b){}
        public Socket socket(){return new Socket();}public SocketChannel bind(SocketAddress a){return this;}public <T> SocketChannel setOption(SocketOption<T> n,T v){return this;}public <T>T getOption(SocketOption<T> n){return null;}public Set<SocketOption<?>> supportedOptions(){return Set.of();}public SocketChannel shutdownInput(){return this;}public SocketChannel shutdownOutput(){return this;}public boolean isConnectionPending(){return false;}public boolean connect(SocketAddress a){return true;}public boolean finishConnect(){return true;}public SocketAddress getRemoteAddress(){return new InetSocketAddress(InetAddress.getLoopbackAddress(),10000+slot);}public SocketAddress getLocalAddress(){return new InetSocketAddress(InetAddress.getLoopbackAddress(),20000+slot);}public long read(ByteBuffer[] b,int o,int l){throw new UnsupportedOperationException();}public long write(ByteBuffer[] b,int o,int l){throw new UnsupportedOperationException();}
    }
}
