package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.handshake.CoopChecksum;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSectorFingerprint;
import coop.seed.CoopSeedSync;
import coop.session.*;
import coop.testing.ApiProxies;
import coop.testing.OwnedState;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.time.CoopTimeLock;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.Stream;
import org.apache.log4j.*;
import org.apache.log4j.spi.LoggingEvent;
import org.json.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual 110/candidate JAR entry points; no copied handshake implementation.
 * Random lease inputs are fixed by a preconfigured transport proof/token callback before
 * production reads/builds its output. Every emitted wire field remains in the observation.
 */
class CoopHandshakeFlowEquivalence311Test {
    static final String H="host-player", G="guest-player", SID="session-a", SEED="seed-a", CAMPAIGN="campaign-a";
    static final String CANON="entry-1\nentry-2", FP=CoopChecksum.sha256Text(CANON);
    static final CoopHandshakeManifest MANIFEST=new CoopHandshakeManifest("0.98a-RC8","fixture","fixture","fork-fixture",List.of());
    @AfterEach void clean(){Global.setSector(null);coop.ui.CoopSessionIntelFeed.uninstall();coop.presence.CoopPresenceRegistry.clear();}
    @FunctionalInterface interface Action { void run(Rig r)throws Throwable; }
    record Scenario(String id,boolean host,String mode,Action action) { }
    @TestFactory Stream<DynamicTest> handshakeAndSeedScenarios(){ return handshakeAndSeedScenarios(4); }
    @TestFactory Stream<DynamicTest> smallHandshake() { return handshakeAndSeedScenarios(3); }
    private Stream<DynamicTest> handshakeAndSeedScenarios(int max) {
        var cases=new ArrayList<Scenario>();
        for(String mode:List.of("valid","not-connected","already-sent","already-valid","before-lobby","manifest-throw","iron-guest"))
            cases.add(new Scenario("send-manifest-"+mode,false,mode,r->{
                r.guest(!mode.equals("before-lobby"),mode.equals("already-valid"));
                if(mode.equals("not-connected"))r.net.connected=false;
                if(mode.equals("already-sent"))OwnedState.set(r.pump,"handshakeManifestSent",true);
                r.start();r.call("maybeSendHandshakeManifest");
                assertEquals(Set.of("valid","iron-guest").contains(mode)?1:0,count(r.net,CoopMessages.Type.HANDSHAKE_MANIFEST));
            }));
        for(int players:java.util.stream.IntStream.rangeClosed(2,max).toArray())for(String mode:List.of("valid-primary","valid-secondary","no-proof","accepted-socket","foreign","host-iron","guest-iron","bad-manifest","proof-fails","lease-vanishes","returning","wrong-old-window","expired-window")){
            if(players==2&&Set.of("valid-secondary","returning","wrong-old-window","expired-window").contains(mode))continue;
            int n=players;
            cases.add(new Scenario("receive-manifest-"+players+"-"+mode,true,mode,r->{
                r.host(n-1,true,true);
                String peer=Set.of("valid-secondary","returning","wrong-old-window","expired-window").contains(mode)?"guest-2":G;
                if(mode.equals("foreign"))peer="foreign";
                r.net.remoteSenderId=peer;
                if(mode.equals("no-proof")||mode.equals("accepted-socket"))r.net.proven=false;
                if(mode.equals("accepted-socket"))admitted(r.pump).put(7L,peer);
                if(mode.equals("proof-fails"))r.net.markAllowed=false;
                if(mode.equals("lease-vanishes"))r.net.removeOnProof=true;
                if(mode.contains("window")||mode.equals("returning")){
                    String lease=mode.equals("wrong-old-window")?"foreign-lease":r.session.peerRegistry().peerSessionId(peer);
                    recovery(r.pump).registry().begin(peer,SID,lease,mode.equals("expired-window")?-1_000_000:900,6);
                    recovery(r.pump).registry().begin(G,SID,r.session.peerRegistry().peerSessionId(G),900,6);
                }
                CoopMessages.Message m=CoopMessages.handshakeManifest(500,900,
                        mode.equals("bad-manifest")?new CoopHandshakeManifest("0.97a","fixture","fixture","fork-fixture",List.of()):MANIFEST,
                        mode.equals("guest-iron")).withSenderId(peer);
                r.start();r.call("handleHandshakeManifest",m);
                int accepted=count(r.net,CoopMessages.Type.HANDSHAKE_RESULT);
                if(Set.of("no-proof","foreign","proof-fails","lease-vanishes").contains(mode))assertEquals(0,accepted);
                else assertEquals(1,accepted);
                if(mode.equals("returning"))assertTrue(recovery(r.pump).registry().find(peer).isEmpty());
                if(mode.equals("wrong-old-window")||mode.equals("expired-window"))assertTrue(recovery(r.pump).registry().find(peer).isPresent());
                if(mode.contains("window")||mode.equals("returning"))assertTrue(recovery(r.pump).registry().find(G).isPresent(),"another peer's window is untouched");
            }));
        }
        for(String mode:List.of("accept","reject","bad-payload","wrong-role"))
            cases.add(new Scenario("handshake-result-"+mode,mode.equals("wrong-role"),mode,r->{
                if(r.host)r.host(1,false,false);else r.guest(true,false);
                CoopMessages.Message m=mode.equals("bad-payload")?msg(CoopMessages.Type.HANDSHAKE_RESULT,"{}",H)
                        :mode.equals("reject")?CoopMessages.handshakeResultReject(500,900,"gameVersion: host=0.98 guest=0.97").withSenderId(H)
                        :CoopMessages.handshakeResultAccept(500,900,SID,"wire-guest-lease").withSenderId(H);
                r.start();r.callAllowing("handleHandshakeResult",mode.equals("bad-payload"),m);
                if(mode.equals("accept"))assertEquals("wire-guest-lease",r.session.peerSessionId());
            }));
        for(String mode:List.of("valid","fallback-fingerprint","sent","not-connected","before-handshake","host-seed-throw","marker-write-fails","birth-roundtrip","birth-store-fails"))
            cases.add(new Scenario("host-seed-"+mode,true,mode,r->{
                r.host(1,!mode.equals("before-handshake"),false);
                if(mode.equals("sent"))OwnedState.set(r.pump,"seedLockRequestSent",true);
                if(mode.equals("not-connected"))r.net.connected=false;
                if(mode.startsWith("birth-")){r.stored.set("");OwnedState.set(r.pump,"mintedCampaignId","minted-campaign");OwnedState.set(r.pump,"birthLobbyCampaignId","minted-campaign");OwnedState.set(r.pump,"birthLobbySessionId",SID);}
                r.start();r.call("maybeSendSeedLockRequest");
                if(Set.of("valid","fallback-fingerprint","marker-write-fails","birth-roundtrip","birth-store-fails").contains(mode))assertEquals(1,count(r.net,CoopMessages.Type.SEED_LOCK_REQUEST));
                if(mode.startsWith("birth-")){
                    r.trace.add("after-offer:"+r.state());
                    r.callAllowing("handleSeedLockAck",mode.equals("birth-store-fails"),CoopMessages.seedLockAck(SID,501,900,FP).withSenderId(G));
                    if(mode.equals("birth-roundtrip"))assertEquals("minted-campaign",r.stored.get());
                }
            }));
        for(int guests:java.util.stream.IntStream.range(2,max).toArray())cases.add(new Scenario("late-seed-offers-"+(guests+1),true,"late-offers",r->{
            r.host(guests,true,false);r.start();r.call("maybeSendSeedLockRequest");
            assertEquals(1,count(r.net,CoopMessages.Type.SEED_LOCK_REQUEST));
            assertEquals(true,OwnedState.get(r.pump,"seedLockRequestSent"));
            r.trace.add("after-canonical-offer:"+r.state());
            r.call("maybeSendSeedLockRequest");
            assertEquals(guests,count(r.net,CoopMessages.Type.SEED_LOCK_REQUEST),"latched primary send must not prevent later per-peer offers");
            for(var peer:r.session.peerRegistry().snapshot()){assertTrue(peer.hasSeedLockOffer());assertFalse(peer.seedLocked());}
        }));
        for(String mode:List.of("matching","minted-adopt","migration-adopt","consent-fresh","consent-mismatch","fresh-reject","mismatch-reject","seed-mismatch","fingerprint-mismatch","consent-consumer-throw","campaign-store-throw","snapshot-null","snapshot-returns-null","snapshot-throw","canonical-throw","no-handshake","malformed"))
            cases.add(new Scenario("guest-seed-"+mode,false,mode,r->{
                r.guest(true,!mode.equals("no-handshake"));
                if(Set.of("minted-adopt","migration-adopt","consent-fresh","fresh-reject").contains(mode))r.stored.set("");
                if(Set.of("consent-mismatch","mismatch-reject","consent-consumer-throw","campaign-store-throw").contains(mode))r.stored.set("another-campaign");
                if(mode.startsWith("consent-")||mode.equals("campaign-store-throw"))r.consent.set(true);
                CoopMessages.Message request=mode.equals("malformed")?msg(CoopMessages.Type.SEED_LOCK_REQUEST,"{}",H)
                        :CoopMessages.seedLockRequest(SID,500,900,123,mode.equals("seed-mismatch")?"different-seed":SEED,
                                mode.equals("fingerprint-mismatch")||mode.equals("canonical-throw")?"wrong-fingerprint":FP,CAMPAIGN,mode.equals("minted-adopt")).withSenderId(H);
                r.start();r.callAllowing("handleSeedLockRequest",Set.of("malformed","campaign-store-throw").contains(mode),request);
                boolean accepted=Set.of("matching","minted-adopt","migration-adopt","consent-fresh","consent-mismatch","consent-consumer-throw","snapshot-null","snapshot-returns-null","snapshot-throw").contains(mode);
                assertEquals(accepted?1:0,count(r.net,CoopMessages.Type.SEED_LOCK_ACK));
                if(mode.equals("fresh-reject")||mode.equals("mismatch-reject"))assertTrue(r.session.rejectTerminal());
            }));
        for(int players:java.util.stream.IntStream.rangeClosed(2,max).toArray())for(String mode:List.of("primary-ok","secondary-ok","wrong-session","foreign","before-handshake","bad-fingerprint","no-offer")){
            if(players==2&&mode.equals("secondary-ok"))continue;
            int n=players;
            cases.add(new Scenario("seed-ack-"+players+"-"+mode,true,mode,r->{
                r.host(n-1,!mode.equals("before-handshake"),!mode.equals("before-handshake")&&!mode.equals("no-offer"));
                String peer=mode.equals("secondary-ok")||n>2&&(mode.equals("bad-fingerprint")||mode.equals("no-offer"))?"guest-2":mode.equals("foreign")?"foreign":G;
                if(mode.equals("no-offer")){
                    r.session.recordHostSeedLockOfferForPeer(G,123,SEED,FP);
                    if(n==2){
                        r.session.hostAcceptGuest(new CoopPlayerInfo("temporary-peer","Temporary"),3);
                        r.session.hostAcceptHandshakeForPeer("temporary-peer");
                        r.session.removePeer(G);r.session.hostAcceptGuest(new CoopPlayerInfo(G,"Guest-1"),3);
                        r.session.hostAcceptHandshakeForPeer(G);fixLease(r.session,G,"fresh-no-offer-lease");
                        r.session.removePeer("temporary-peer");
                    }
                }
                r.net.remoteSenderId=peer;r.start();
                r.call("handleSeedLockAck",CoopMessages.seedLockAck(mode.equals("wrong-session")?"foreign-session":SID,500,900,mode.equals("bad-fingerprint")?"bad-fp":FP).withSenderId(peer));
                if(mode.equals("primary-ok"))assertEquals(true,OwnedState.get(r.pump,"guestSeedLockAcked"));
                if(mode.equals("no-offer")){assertFalse(r.session.peerRegistry().find(peer).orElseThrow().seedLocked());assertTrue(r.logs.stream().anyMatch(v->v.contains("without a pending offer")),"must reach the offer-specific permission gate");}
                if(mode.equals("secondary-ok"))assertTrue(r.session.peerRegistry().find(peer).orElseThrow().seedLocked());
                if(n>2&&mode.equals("bad-fingerprint")){assertNotNull(r.session.sessionId());assertTrue(r.session.peerRegistry().find(peer).isEmpty());}
            }));
        }
        for(String mode:List.of("guest-reject","guest-before-handshake","host-primary","host-secondary","host-foreign","host-before-handshake"))
            cases.add(new Scenario("seed-reject-"+mode,mode.startsWith("host"),mode,r->{
                if(r.host)r.host(max-1,!mode.equals("host-before-handshake"),!mode.equals("host-before-handshake"));else r.guest(true,!mode.equals("guest-before-handshake"));
                String peer=mode.equals("host-secondary")?"guest-2":mode.equals("host-foreign")?"foreign":r.host?G:H;
                r.net.remoteSenderId=peer;r.start();r.call("handleSeedLockReject",CoopMessages.seedLockReject(SID,500,900,"sectorFingerprint: host=A guest=B").withSenderId(peer));
                if(mode.equals("host-secondary")){assertEquals(SID,r.session.sessionId());assertTrue(r.session.peerRegistry().find(peer).isEmpty());}
            }));
        for(boolean host:List.of(true,false))cases.add(new Scenario("close-retains-handshake-"+(host?"host":"guest"),host,"close",r->{
            if(host)r.host(max-1,true,true);else r.guest(true,true);
            OwnedState.set(r.pump,"handshakeManifestSent",true);OwnedState.set(r.pump,"seedLockRequestSent",true);
            OwnedState.set(r.pump,"guestSeedLockAcked",true);OwnedState.set(r.pump,"mintedCampaignId","uncommitted-campaign");
            OwnedState.set(r.pump,"birthLobbyCampaignId","birth-campaign");OwnedState.set(r.pump,"birthLobbySessionId","birth-session");
            String before=r.handshakeState().toString();r.start();r.pump.close();
            assertEquals(before,r.handshakeState().toString(),"closing has no handshake cleanup in the original lifecycle");
            String firstClose=r.output().toString();r.pump.close();
            assertEquals(firstClose,r.output().toString(),"repeated close has no additional state or external effects");
        }));
        return cases.stream().map(c->DynamicTest.dynamicTest(c.id,()->{try(var r=new Rig(c.host,c.mode)){
            c.action.run(r);emit(c.id,r.output());
        }}));
    }
    static final class Rig implements AutoCloseable {
        final boolean host;final String mode;final List<String> trace=new ArrayList<>();final AtomicLong now=new AtomicLong(1000);
        final AtomicReference<String> stored=new AtomicReference<>(CAMPAIGN);final AtomicBoolean consent=new AtomicBoolean();
        final CoopSessionState session;final Net net;final CoopNetPump pump;final AtomicReference<CoopNetPump> pumpRef=new AtomicReference<>();final Disk disk=new Disk(trace);final List<String> logs=new ArrayList<>();
        final AppenderSkeleton appender=new AppenderSkeleton(){protected void append(LoggingEvent event){logs.add(event.getLevel()+":"+event.getRenderedMessage());}public void close(){}public boolean requiresLayout(){return false;}};
        String failure="";
        Rig(boolean host,String mode){
            this.host=host;this.mode=mode;Global.setSettings(ApiProxies.whiteSettings());
            Global.setSector((SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},(proxy,m,a)->{if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "toString"->"sector";case "hashCode"->311;case "equals"->proxy==a[0];default->null;};trace.add("sector."+m.getName()+"("+Arrays.toString(a)+")");return switch(m.getName()){
                case "getPersistentData"->{if(pumpRef.get()!=null)trace.add("checkpoint.lastHandled@store:"+OwnedState.get(pumpRef.get().saveCheckpointForTest(),"lastHandledCheckpointId"));yield disk;}case "getCampaignUI"->null;default->coop.testing.ProxyDefaults.defaultValue(m.getReturnType());};}));
            session=new CoopSessionState(TestSessions.sequencedIds(host?new String[]{"lobby-a",H,SID}:new String[]{G}));
            net=new Net(host?CoopConnectionRole.HOST:CoopConnectionRole.GUEST,trace,session);net.connectionGeneration=7;
            Supplier<CoopHandshakeManifest> manifest=()->{trace.add("input.manifest");if(mode.equals("manifest-throw"))throw new IllegalStateException("manifest unavailable");return MANIFEST;};
            BooleanSupplier iron=()->{trace.add("input.iron");return mode.equals("host-iron")||mode.equals("iron-guest");};
            Supplier<CoopSectorFingerprint.Snapshot> snapshots=mode.equals("snapshot-null")?null:()->{trace.add("input.snapshot");if(mode.equals("snapshot-throw"))throw new IllegalStateException("snapshot unavailable");return mode.equals("snapshot-returns-null")?null:new CoopSectorFingerprint.Snapshot(FP,CANON,2);};
            pump=new CoopNetPump(net,session,()->{long n=now.getAndIncrement();trace.add("clock:"+n);return n;},manifest,iron,
                ()->{trace.add("input.seed");if(mode.equals("host-seed-throw"))throw new IllegalStateException("seed unavailable");return new CoopSeedSync.SeedData(123,SEED,mode.equals("fallback-fingerprint")?"":FP);},
                ()->{trace.add("input.fingerprint");return FP;},()->{trace.add("input.seedString");return SEED;},new CoopTimeLock(),
                ()->{trace.add("input.campaign");return stored.get();},id->{trace.add("store.campaign:"+id);if(mode.equals("campaign-store-throw")||mode.equals("birth-store-fails"))throw new IllegalStateException("campaign store refused");stored.set(id);},
                ()->{trace.add("input.consent");return consent.get();},()->{trace.add("input.canonical");if(mode.equals("canonical-throw"))throw new IllegalStateException("canonical unavailable");return CANON;},
                ()->{trace.add("input.prior");return mode.equals("migration-adopt");},()->{trace.add("consume.consent");if(mode.equals("consent-consumer-throw"))throw new IllegalStateException("consent store refused");consent.set(false);},snapshots);
            pumpRef.set(pump);OwnedState.set(pump,"dispatchingConnectionGeneration",7L);
            Logger.getLogger(CoopNetPump.class).addAppender(appender);Logger.getLogger(CoopSeedSync.class).addAppender(appender);
            disk.fail=mode.equals("marker-write-fails");
        }
        void host(int guests,boolean handshake,boolean seeded){
            session.startHost("Host");for(int i=1;i<=guests;i++){String id=i==1?G:"guest-"+i;session.hostAcceptGuest(new CoopPlayerInfo(id,"Guest-"+i),3);net.connectedPeerIds.add(id);
                if(handshake){session.hostAcceptHandshakeForPeer(id);fixLease(session,id,"lease-before-"+id);if(seeded)session.recordHostSeedLockOfferForPeer(id,123,SEED,FP);}
            }
            net.remoteSenderId=G;
        }
        void guest(boolean lobby,boolean handshake){session.startGuest("Guest");if(lobby)session.guestAcceptLobby("lobby-a",new CoopPlayerInfo(H,"Host"));if(handshake){session.guestAcceptHandshake(SID,"guest-wire-lease");fixLease(session,H,"lease-before-host");}net.remoteSenderId=H;}
        void start(){trace.clear();logs.clear();net.sent.clear();net.flushed.clear();net.expectedTokens.clear();now.set(1000);var checkpoint=pump.saveCheckpointForTest();
            OwnedState.set(checkpoint,"nextCheckpointId",10L);OwnedState.set(checkpoint,"lastSentAtMillis",99L);
            OwnedState.set(checkpoint,"autosavePending",true);OwnedState.set(checkpoint,"pendingReason","old-checkpoint");
            OwnedState.set(checkpoint,"pendingSinceMillis",88L);OwnedState.set(checkpoint,"pendingCheckpointId",9L);
            OwnedState.set(checkpoint,"deferralReported",true);OwnedState.set(checkpoint,"lastHandledCheckpointId",12L);
        }
        void call(String name,Object... args)throws Throwable{callAllowing(name,false,args);}
        void callAllowing(String name,boolean expectedError,Object... args)throws Throwable{
            Throwable caught=null;try{OwnedState.invoke(pump,name,args.length==0?new Class<?>[0]:new Class<?>[]{CoopMessages.Message.class},args);}catch(RuntimeException ex){caught=ex;failure=ex.getClass().getName()+":"+ex.getMessage();}
            if(expectedError)assertNotNull(caught,"expected a real input/store failure");else assertNull(caught,"valid fixture must reach production");
        }
        JSONArray state(){var rows=new JSONArray();for(var p:session.peerRegistry().snapshot())rows.put(new JSONArray(Arrays.asList(p.playerId(),p.name(),p.status().name(),p.handshakeValidated(),p.sessionId(),p.peerSessionId(),p.seedLong(),p.seedString(),p.sectorFingerprint(),p.seedLockConfirmed())));
            return new JSONArray().put(new JSONArray(Arrays.asList(session.role().name(),session.connectionState().name(),session.sessionId(),session.peerSessionId(),session.handshakeValidated(),session.seedLong(),session.seedString(),session.sectorFingerprint(),session.rejectReason(),session.rejectTerminal(),session.handshakeRejectReason(),session.lobbyReleased())))
                .put(rows).put(handshakeState());}
        JSONArray handshakeState(){return new JSONArray(Arrays.asList(OwnedState.get(pump,"handshakeManifestSent"),OwnedState.get(pump,"seedLockRequestSent"),OwnedState.get(pump,"guestSeedLockAcked"),OwnedState.get(pump,"mintedCampaignId"),OwnedState.get(pump,"birthLobbyCampaignId"),OwnedState.get(pump,"birthLobbySessionId")));}
        JSONArray output(){var sent=new JSONArray();for(var m:net.sent)sent.put(wire(m));return new JSONArray().put(new JSONArray(trace)).put(new JSONArray(logs)).put(sent).put(new JSONArray(net.expectedTokens)).put(state())
            .put(stored.get()).put(consent.get()).put(new JSONObject(disk)).put(failure).put(recovery(pump).registry().snapshot().toString()).put(checkpointState());}
        JSONArray checkpointState(){var data=new JSONArray();for(String key:List.of("nextCheckpointId","lastSentAtMillis","autosavePending","pendingReason","pendingSinceMillis","pendingCheckpointId","deferralReported","lastHandledCheckpointId"))data.put(new JSONArray().put(key).put(OwnedState.get(pump.saveCheckpointForTest(),key)));return data;}
        public void close(){Logger.getLogger(CoopNetPump.class).removeAppender(appender);Logger.getLogger(CoopSeedSync.class).removeAppender(appender);pump.close();Global.setSector(null);}
    }
    static final class Net extends RecordingNetService {
        final List<String> trace;final CoopSessionState session;boolean proven=true,markAllowed=true,removeOnProof;int rotations;
        Net(CoopConnectionRole role,List<String> trace,CoopSessionState session){super(role,3);this.trace=trace;this.session=session;}
        public boolean isConnected(){trace.add("connected:"+connected);return connected;}
        public long nextSeq(){long seq=super.nextSeq();trace.add("seq:"+seq);return seq;}
        public void send(CoopMessages.Message m){trace.add("send:"+wire(m));super.send(m);}
        public void sendTo(String id,CoopMessages.Message m){trace.add("sendTo:"+id+":"+wire(m));super.sendTo(id,m);}
        public boolean sendToConnection(long gen,String id,CoopMessages.Message m){trace.add("sendConnection:"+gen+":"+id+":"+wire(m));return super.sendToConnection(gen,id,m);}
        public boolean hasOtherPeerConnection(long gen,String id){trace.add("otherSocket:"+gen+":"+id);return false;}
        public boolean isPeerConnectionProven(long gen,String id){trace.add("proof:"+gen+":"+id+":"+proven);return proven&&connected&&gen==7;}
        public boolean markPeerProven(long gen,String id){trace.add("prove:"+gen+":"+id+":"+markAllowed);if(!markAllowed)return false;
            provenPeers.add(id);fixLease(session,id,"lease-after-"+id+"-"+(++rotations));if(removeOnProof)session.removePeer(id);return true;}
        public void setExpectedSessionToken(String token){trace.add("token:"+token);if(role()==CoopConnectionRole.GUEST&&session.remotePlayerId()!=null&&session.peerRegistry().find(session.remotePlayerId()).isPresent())fixLease(session,session.remotePlayerId(),"registry-host-lease");super.setExpectedSessionToken(token);}
        public boolean isPeerConnected(String id){trace.add("peerConnected:"+id);return super.isPeerConnected(id);}
        public boolean sendToPeerIfConnected(String id,CoopMessages.Message message){trace.add("sendPeer:"+id+":"+wire(message));return super.sendToPeerIfConnected(id,message);}
        public void flushOutbound(){trace.add("flush");super.flushOutbound();}
        public boolean dropActiveConnection(String reason){trace.add("drop:"+reason);connected=false;return true;}
    }
    static final class Disk extends LinkedHashMap<String,Object>{final List<String> trace;boolean fail;Disk(List<String> t){trace=t;}public Object put(String key,Object value){trace.add("disk.put:"+key+"="+value);if(fail)throw new IllegalStateException("marker store refused");return super.put(key,value);}}
    static void fixLease(CoopSessionState session,String player,String value){try{Field f=CoopPeerSessionRegistry.class.getDeclaredField("peers");f.setAccessible(true);Object peer=((Map<?,?>)f.get(session.peerRegistry())).get(player);assertNotNull(peer);f=peer.getClass().getDeclaredField("peerSessionId");f.setAccessible(true);f.set(peer,value);}catch(ReflectiveOperationException ex){throw new AssertionError(ex);}}
    @SuppressWarnings("unchecked") static Map<Long,String> admitted(CoopNetPump p){return(Map<Long,String>)OwnedState.get(p,"admittedLobbyConnections");}
    static CoopPeerRecoveryRuntime recovery(CoopNetPump p){return(CoopPeerRecoveryRuntime)OwnedState.get(p,"peerRecovery");}
    static int count(Net n,CoopMessages.Type t){return(int)n.sent.stream().filter(m->m.type()==t).count();}
    static CoopMessages.Message msg(CoopMessages.Type type,String body,String sender){return new CoopMessages.Message(type,SID,500,900,body,sender);}
    static JSONArray wire(CoopMessages.Message m){return new JSONArray(Arrays.asList(m.type().name(),m.sessionId(),m.seq(),m.sentAtMillis(),m.senderId(),m.payloadJson()));}
    static void emit(String name,Object data){System.out.println("COOP_EQUIVALENCE handshake311/"+name+" "+Base64.getEncoder().encodeToString(data.toString().getBytes(StandardCharsets.UTF_8)));}
}
