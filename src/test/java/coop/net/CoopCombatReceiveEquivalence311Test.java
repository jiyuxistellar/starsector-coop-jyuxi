package coop.net;

import com.fs.starfarer.api.Global;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.CoopSessionState;
import coop.testing.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.apache.log4j.*;
import org.apache.log4j.spi.LoggingEvent;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite frame/boundary probes against actual packaged code. No load/performance loop or native game. */
class CoopCombatReceiveEquivalence311Test {
    private static final String SID="session-a",PEER="guest-player";
    @BeforeEach void settings(){Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);}
    @AfterEach void cleanup(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    interface Run {void apply(Rig r)throws Throwable;}
    record Case(String id,Run run){}
    @TestFactory Stream<DynamicTest> finiteFrames(){
        var cases=new ArrayList<Case>();
        cases.add(new Case("two-control-sources-shared-48",r->{
            for(int i=0;i<26;i++){r.defer(control(1000+i),1,true);r.net.controls.add(new CoopNetService.Inbound(control(2000+i),1));}
            for(int i=0;i<3;i++)r.defer(ping(3000+i),1,true);
            r.net.inbound.add(ping(4000));r.frame();
            var expected=new ArrayList<Long>();for(int i=0;i<24;i++){expected.add(1000L+i);expected.add(2000L+i);}
            assertEquals(expected,r.dispatches());assertEquals(5,r.queue().size());assertEquals(2,r.net.controls.size());assertEquals(1,r.net.inbound.size());
        }));
        cases.add(new Case("deferred-48-stops-before-extra-transport-poll",r->{
            for(int i=0;i<49;i++)r.defer(control(1000+i),1,true);r.net.inbound.add(ping(4000));r.frame();
            assertEquals(java.util.stream.LongStream.range(1000,1048).boxed().toList(),r.dispatches());assertEquals(47,r.net.controlPolls);assertEquals(1,r.queue().size());assertEquals(1,r.net.inbound.size());
        }));
        cases.add(new Case("control-first-ordinary-shares-remainder",r->{
            r.defer(control(1000),1,true);r.net.controls.add(new CoopNetService.Inbound(control(2000),1));
            for(int i=0;i<50;i++)r.defer(ping(3000+i),1,true);r.net.inbound.add(ping(4000));r.frame();
            var expected=new ArrayList<Long>(List.of(1000L,2000L));expected.addAll(java.util.stream.LongStream.range(3000,3046).boxed().toList());
            assertEquals(expected,r.dispatches());assertEquals(4,r.queue().size());assertEquals(1,r.net.inbound.size());
        }));
        cases.add(new Case("campaign-fifo-keeps-generation-with-indexed-removal",r->{
            r.defer(campaign(1000),4,false);r.defer(ping(3000),1,true);r.defer(campaign(1001),5,false);
            r.net.inbound.addAll(List.of(campaign(2000),ping(4000),campaign(2001)));r.net.inboundGenerations.addAll(List.of(6L,1L,7L));r.frame();
            assertEquals(List.of(3000L,4000L),r.dispatches());
            assertEquals(List.of(1000L,1001L,2000L,2001L),r.queueSeqs());assertEquals(List.of(4L,5L,6L,7L),r.queueGenerations());
        }));
        cases.add(new Case("regular-poll-64-keeps-65th-unconsumed",r->{
            for(int i=0;i<65;i++)r.net.inbound.add(campaign(1000+i));r.frame();
            assertEquals(64,r.net.regularPolls);assertEquals(64,r.queue().size());assertEquals(1064,r.net.inbound.peek().seq());assertTrue(r.dispatches().isEmpty());
        }));
        cases.add(new Case("fresh-combat-48-keeps-49th-unconsumed",r->{
            for(int i=0;i<49;i++)r.net.inbound.add(ping(1000+i));r.frame();
            assertEquals(48,r.net.regularPolls);assertEquals(48,r.dispatches().size());assertEquals(1048,r.net.inbound.peek().seq());assertEquals(0,r.queue().size());
        }));
        for(int initial:List.of(8191,8192))cases.add(new Case("capacity-"+initial,r->{
            for(int i=0;i<initial;i++)r.defer(campaign(1000+i),1,false);
            r.net.controls.add(new CoopNetService.Inbound(control(20000),1));r.net.inbound.addAll(List.of(campaign(20001),campaign(20002)));r.frame();
            assertEquals(8192,r.queue().size());assertEquals(initial==8191?1:0,r.net.regularPolls);assertEquals(1,r.logs.capWarnings());
            assertEquals(List.of(20000L),r.dispatches());r.captureBoundary();r.frame();assertEquals(1,r.logs.capWarnings());
            r.queue().clear();r.net.inbound.clear();r.frame();assertEquals(false,OwnedState.get(r.pump,"combatDeferredOverflowWarned"));
        }));
        cases.add(new Case("capacity-flag-committed-before-throwing-log",r->{
            for(int i=0;i<8192;i++)r.defer(campaign(1000+i),1,false);r.logs.throwOnCapacity=true;r.frame();
            assertEquals(true,OwnedState.get(r.pump,"combatDeferredOverflowWarned"));assertEquals(1,r.logs.capWarnings());
            r.logs.throwOnCapacity=false;r.frame();assertEquals(1,r.logs.capWarnings());assertEquals(8192,r.queue().size());
        }));
        var tests=new ArrayList<DynamicTest>();
        for(var c:cases)tests.add(DynamicTest.dynamicTest(c.id,()->{try(var r=new Rig(false)){c.run.apply(r);emit(c.id,r.output());}catch(Throwable t){rethrow(t);}}));
        tests.add(DynamicTest.dynamicTest("combat-type-complete-matrix",()->{
            var result=new JSONArray();int count=0;
            for(var t:CoopMessages.Type.values()){boolean accepted=CoopMessageRoutingPolicy.isCombatInboundType(t);if(accepted)count++;result.put(new JSONArray().put(t.name()).put(accepted));}
            assertTrue(CoopMessageRoutingPolicy.isCombatInboundType(CoopMessages.Type.REMOTE_CONTROL));
            assertEquals(29,count-1,"all prior combat types");assertFalse(CoopMessageRoutingPolicy.isCombatInboundType(null));result.put(new JSONArray().put("<null>").put(false));emit("combat-type-complete-matrix",result);
        }));
        for(String failure:List.of("begin-runtime","poll-linkage"))tests.add(DynamicTest.dynamicTest("finally-browser-"+failure,()->emit("finally-browser-"+failure,isolatedBrowser(failure))));
        return tests.stream();
    }
    static class Rig implements AutoCloseable {
        final AtomicLong now=new AtomicLong(1000);final List<String> trace=new ArrayList<>();final JSONArray boundaries=new JSONArray();final Net net=new Net(trace);
        final CoopSessionState session=TestSessions.activeHostSession();final CoopNetPump pump;final Logs logs;
        Rig(boolean browser)throws Throwable{
            net.connectionGeneration=1;net.connectedPeerIds.add(PEER);
            pump=browser?new BrowserPump(net,session,now):new CoopNetPump(net,session,now::get,
                ()->new CoopHandshakeManifest("0.98a-RC8","test","commit-a",List.of()),()->false,
                ()->new CoopSeedSync.SeedData(123L,"seed-a","fp-a"),()->"fp-a",()->"seed-a");
            OwnedState.set(pump,"nextPingAtMillis",Long.MAX_VALUE);OwnedState.set(pump,"guestSeedLockAcked",true);
            logs=new Logs();logs.attach();
        }
        @SuppressWarnings("unchecked") CoopReconnectInbox<Object> queue(){return (CoopReconnectInbox<Object>)OwnedState.get(pump,"deferredInbound");}
        void defer(CoopMessages.Message message,long generation,boolean selected)throws Exception{
            Object receipt;
            try {
                Class<?> oldType=Class.forName("coop.net.CoopNetPump$DeferredInbound");
                var constructor=oldType.getDeclaredConstructor(CoopMessages.Message.class,long.class);
                constructor.setAccessible(true);
                receipt=constructor.newInstance(message,generation);
            } catch(ClassNotFoundException current) {
                receipt=new CoopNetService.Inbound(message,generation);
            }
            queue().add(CoopReconnectInbox.isControl(message.type())?0:1,receipt,selected);
        }
        void frame()throws Throwable{OwnedState.invoke(pump,"drainCombatInbound",new Class<?>[0]);}
        List<Long> dispatches(){var out=new ArrayList<Long>();for(String m:logs.lines){String marker=" inbound ";int i=m.indexOf(marker);if(i>=0&&m.startsWith("Coop net HOST inbound "))out.add(Long.parseLong(m.substring(m.lastIndexOf("seq=")+4)));}return out;}
        List<Object> queueItems()throws Throwable{
            // The queue has no iterator. Snapshot via its actual FIFO, then restore every node and its selected lane.
            var out=new ArrayList<Object>();Object e;while((e=queue().poll())!=null)out.add(e);
            for(Object value:out){var m=(CoopMessages.Message)member(value,"message");queue().add(CoopReconnectInbox.isControl(m.type())?0:1,value,CoopMessageRoutingPolicy.isCombatInboundType(m.type()));}
            return out;
        }
        List<Long> queueSeqs()throws Throwable{var out=new ArrayList<Long>();for(Object e:queueItems())out.add(((CoopMessages.Message)member(e,"message")).seq());return out;}
        List<Long> queueGenerations()throws Throwable{var out=new ArrayList<Long>();for(Object e:queueItems())out.add((Long)member(e,"connectionGeneration"));return out;}
        JSONArray queuedWires()throws Throwable{var a=new JSONArray();for(Object e:queueItems())a.put(new JSONArray().put(wire((CoopMessages.Message)member(e,"message"))).put(member(e,"connectionGeneration")));return a;}
        void captureBoundary()throws Throwable{boundaries.put(queuedWires());}
        Object output()throws Throwable{
            var deferred=queuedWires();
            var controls=new JSONArray();for(var e:net.controls)controls.put(new JSONArray().put(wire(e.message())).put(e.connectionGeneration()));
            var pending=new JSONArray();for(var m:net.inbound)pending.put(wire(m));
            return new JSONArray().put(new JSONArray(trace)).put(new JSONArray(logs.lines)).put(messages(net.sent)).put(messages(net.flushed))
                .put(deferred).put(controls).put(pending).put(boundaries).put(OwnedState.get(pump,"combatDeferredOverflowWarned"))
                .put(new JSONArray().put(net.controlPolls).put(net.regularPolls).put(session.connectionState().name()).put(session.sessionId()).put(pump.reconnectCoordinatorForTest().state().name()));
        }
        public void close(){logs.detach();pump.close();}
    }
    static final class Net extends RecordingNetService {
        final Queue<Inbound> controls=new ArrayDeque<>();final List<String> trace;int controlPolls,regularPolls;String fail="";
        Net(List<String> trace){super(CoopConnectionRole.HOST);this.trace=trace;}
        @Override public void beginFrame(){trace.add("begin");if(fail.equals("begin-runtime"))throw new IllegalStateException("fixture begin failed");}
        @Override public Inbound pollReconnectControlInboundEntry(){controlPolls++;var e=controls.poll();trace.add("control:"+(e==null?"null":wire(e.message())+":"+e.connectionGeneration()));return e;}
        @Override public Inbound pollInboundEntry(){regularPolls++;if(fail.equals("poll-linkage"))throw new NoSuchMethodError("fixture poll unavailable");var e=super.pollInboundEntry();trace.add("regular:"+(e==null?"null":wire(e.message())+":"+e.connectionGeneration()));return e;}
        @Override public void send(CoopMessages.Message m){trace.add("send:"+wire(m));super.send(m);}
        @Override public void sendTo(String id,CoopMessages.Message m){trace.add("sendTo:"+id+":"+wire(m));super.sendTo(id,m);}
        @Override public void flushOutbound(){trace.add("flush");super.flushOutbound();}
        @Override void diagnosticDeferred(long count){trace.add("deferred:"+count);}
    }
    static final class Logs extends AppenderSkeleton {
        final List<String> lines=new ArrayList<>();final Logger logger=Logger.getLogger(CoopNetPump.class);Level previous;boolean throwOnCapacity;
        void attach(){previous=logger.getLevel();logger.setLevel(Level.DEBUG);logger.addAppender(this);}
        void detach(){logger.removeAppender(this);logger.setLevel(previous);}
        int capWarnings(){return (int)lines.stream().filter(s->s.startsWith("Coop combat inbound deferral reached its safety cap=")).count();}
        @Override protected void append(LoggingEvent e){String s=e.getRenderedMessage();lines.add(s);if(throwOnCapacity&&s.startsWith("Coop combat inbound deferral reached its safety cap="))throw new IllegalStateException("fixture logger failed");}
        @Override public void close(){}@Override public boolean requiresLayout(){return false;}
    }
    static final class BrowserPump extends CoopNetPump {
        int captures;BrowserStatusSnapshot snapshot;
        BrowserPump(Net n,CoopSessionState s,AtomicLong now){super(n,s,now::get,
            ()->new CoopHandshakeManifest("0.98a-RC8","test","commit-a",List.of()),()->false,
            ()->new CoopSeedSync.SeedData(123L,"seed-a","fp-a"),()->"fp-a",()->"seed-a");}
        @Override BrowserStatusSnapshot captureBrowserStatus(long now){captures++;return snapshot=super.captureBrowserStatus(now);}
    }
    /** A fresh loader makes browser configuration a genuine pre-classload input in a cumulative runner. */
    static Object isolatedBrowser(String failure)throws Exception{
        String property="coop.browser.statusFile",before=System.getProperty(property);Path root=Files.createTempDirectory("coop-receive-browser-");
        ClassLoader previous=Thread.currentThread().getContextClassLoader();
        try{
            Path common=Files.createDirectories(root.resolve("saves/common"));Files.write(root.resolve("starfarer_obf.jar"),new byte[]{1});
            System.setProperty(property,common.resolve("coop_browser_status.json").toString());
            var urls=Arrays.stream(System.getProperty("java.class.path").split(java.io.File.pathSeparator)).map(Path::of).map(Path::toAbsolutePath).map(p->{try{return p.toUri().toURL();}catch(Exception e){throw new IllegalArgumentException(e);}}).toArray(URL[]::new);
            try(var loader=new URLClassLoader(urls,ClassLoader.getPlatformClassLoader())){
                Thread.currentThread().setContextClassLoader(loader);
                var type=Class.forName("coop.net.CoopCombatReceiveEquivalence311Test$BrowserProbe",true,loader);
                try{return new JSONArray((String)type.getMethod("run",String.class).invoke(null,failure));}
                catch(InvocationTargetException e){throw new AssertionError("browser probe failed",e.getCause());}
            }
        }finally{
            Thread.currentThread().setContextClassLoader(previous);if(before==null)System.clearProperty(property);else System.setProperty(property,before);
            try(var files=Files.walk(root)){for(var p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
    }
    public static final class BrowserProbe {
        public static String run(String failure)throws Throwable{
            Global.setSettings(ApiProxies.whiteSettings());Global.setSector(null);
            try(var r=new Rig(true)){
                r.net.fail=failure;r.frame();var p=(BrowserPump)r.pump;
                assertEquals(1,p.captures);assertNotNull(p.snapshot);assertNotEquals(0L,OwnedState.get(p,"nextBrowserStatusAtNanos"));
                assertTrue(r.logs.lines.stream().anyMatch(s->s.startsWith("Coop combat inbound drain failed;")));
                return new JSONArray().put(r.output()).put(new JSONArray().put(p.captures).put(true).put(p.snapshot.connectionStatus()).put(p.snapshot.role()).put(p.snapshot.players())).toString();
            }finally{
                var holder=Class.forName("coop.presence.CoopBrowserStatusFile$Holder");var f=holder.getDeclaredField("INSTANCE");f.setAccessible(true);Object publisher=f.get(null);
                if(publisher!=null){var close=publisher.getClass().getDeclaredMethod("close");close.setAccessible(true);close.invoke(publisher);var worker=publisher.getClass().getDeclaredField("worker");worker.setAccessible(true);assertTrue(((java.util.concurrent.ExecutorService)worker.get(publisher)).awaitTermination(3,java.util.concurrent.TimeUnit.SECONDS));}
                coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();Global.setSector(null);
            }
        }
    }
    static CoopMessages.Message control(long seq){return CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(SID,seq,1000,PEER).withSenderId(PEER),"lease-guest");}
    static CoopMessages.Message ping(long seq){return CoopMessages.ping(SID,seq,1000).withSenderId(PEER);}
    static CoopMessages.Message campaign(long seq){return CoopMessages.worldDelta(SID,seq,1000,"entity-"+seq,"CONSUME",true,"",PEER).withSenderId(PEER);}
    static Object member(Object e,String name)throws Throwable{var m=e.getClass().getDeclaredMethod(name);m.setAccessible(true);return m.invoke(e);}
    static JSONArray wire(CoopMessages.Message m){return new JSONArray().put(m.type().name()).put(m.sessionId()).put(m.seq()).put(m.sentAtMillis()).put(m.senderId()).put(m.payloadJson());}
    static JSONArray messages(List<CoopMessages.Message> list){var a=new JSONArray();for(var m:list)a.put(wire(m));return a;}
    static void emit(String id,Object value){System.out.println("COOP_EQUIVALENCE receive311/"+id+" "+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));}
    static void rethrow(Throwable t)throws Exception{if(t instanceof Exception e)throw e;if(t instanceof Error e)throw e;throw new AssertionError(t);}
}
