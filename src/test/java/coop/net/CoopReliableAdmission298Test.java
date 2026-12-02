package coop.net;

import com.fs.starfarer.api.Global;
import coop.campaign.CoopCampaignReplicator;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Unexecuted S298 draft. Actual inbound dispatch, real campaign delta ledger, real ACK builder.
 * No entity/renderer is supplied, so this validates protocol admission/dedup bookkeeping rather
 * than claiming native world mutation or reproducing the user's fatal load/all-fleet wipe.
 */
class CoopReliableAdmission298Test {
    final List<CoopNetPump> pumps=new ArrayList<>();
    com.fs.starfarer.api.SettingsAPI priorSettings;
    com.fs.starfarer.api.campaign.SectorAPI priorSector;
    @BeforeEach void setup(){priorSettings=Global.getSettings();priorSector=Global.getSector();Global.setSettings(coop.testing.ApiProxies.whiteSettings());Global.setSector(null);}
    @AfterEach void restore(){for(var p:pumps)p.close();Global.setSector(priorSector);Global.setSettings(priorSettings);coop.ui.CoopSessionIntelFeed.uninstall();coop.stats.CoopSessionStatsStore.clear();}
    static CoopSessionState guest(){var s=new CoopSessionState(()->"guest-player");s.startGuest("G");return s;}
    static void handshake(CoopSessionState s){s.guestAcceptLobby("lobby-a",new CoopPlayerInfo("host-player","H"));s.guestAcceptHandshake("session-a");}
    static void seedLock(CoopSessionState s){s.recordSeedLock(123456789L,"coop-seed","fingerprint-host");s.releaseLobby();}
    CoopNetPump pump(RecordingNetService net,CoopSessionState state){
        var p=new CoopNetPump(net,state,()->1000L,
                ()->new CoopHandshakeManifest("0.98a-RC8","0.2.98","fixture",List.of()),()->false,
                ()->new CoopSeedSync.SeedData(123456789L,"coop-seed","fingerprint-host"),
                ()->"fingerprint-host",()->"coop-seed");pumps.add(p);return p;
    }
    static CoopMessages.Message delta(String session,long seq){return CoopMessages.worldDelta(session,seq,1000L,"target","CONSUME",true,"","host-player").withSenderId("host-player");}
    static Object field(Object target,String name)throws Exception{var f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
    static void call(CoopNetPump p,String name,Class<?>[] types,Object... args)throws Exception{Method m=CoopNetPump.class.getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(p,args);}
    static void receive(CoopNetPump p,CoopMessages.Message m)throws Exception{call(p,"dispatchInbound",new Class<?>[]{CoopMessages.Message.class,boolean.class,long.class,Boolean.class},m,false,1L,null);}
    static void flush(CoopNetPump p)throws Exception{coop.testing.OwnedState.invokeChecked(p,"flushReliableAcks",new Class<?>[0]);}
    static int ledger(CoopNetPump p){return p.campaignReplicatorForBridge().worldLedger().size();}
    static List<Long> acked(RecordingNetService net){var out=new ArrayList<Long>();for(var m:net.sent)if(m.type()==CoopMessages.Type.RELIABLE_ACK)out.addAll(CoopMessages.parseReliableAckSeqs(m));return out;}

    @Test void noInitialSessionDoesNotRememberOrAcknowledgeAnUnappliedReliableDelta()throws Exception{
        var s=guest();var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        receive(p,delta("old-session",41));flush(p);
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("host-player"));assertTrue(acked(net).isEmpty());
    }
    @Test void handshakeWithoutSeedLockStillDoesNotConsumeTheReliableSequence()throws Exception{
        var s=guest();handshake(s);var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        receive(p,delta("session-a",42));flush(p);
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("host-player"));assertTrue(acked(net).isEmpty());
    }
    @Test void wrongSessionCannotPoisonTheMatchingCurrentSessionsSameSequence()throws Exception{
        var s=guest();handshake(s);seedLock(s);var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        receive(p,delta("old-session",43));flush(p);
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("host-player"));assertTrue(acked(net).isEmpty());
        receive(p,delta("session-a",43));flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("host-player"));assertEquals(List.of(43L),acked(net));
    }
    @Test void aPreAdmissionArrivalDoesNotSwallowTheLaterLegitimateReplay()throws Exception{
        var s=guest();var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        receive(p,delta("session-a",44));flush(p);assertEquals(0,ledger(p));assertTrue(acked(net).isEmpty());
        handshake(s);seedLock(s);receive(p,delta("session-a",44));flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("host-player"));assertEquals(List.of(44L),acked(net));assertEquals(0,p.reliableDuplicatesDropped());
    }
    @Test void matchingCurrentSessionStillAcknowledgesDuplicateWithoutApplyingTwice()throws Exception{
        var s=guest();handshake(s);seedLock(s);var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        receive(p,delta("session-a",45));flush(p);receive(p,delta("session-a",45));flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("host-player"));assertEquals(List.of(45L,45L),acked(net));assertEquals(1,p.reliableDuplicatesDropped());
    }

    /** Each iteration is one real host state containing one, two, or three registered guests.
     * The first guest makes the global session live; that must not admit each later peer early.
     */
    @ParameterizedTest @ValueSource(ints={2,3,4})
    void everyGuestHasToFinishItsOwnAdmissionAndEachSameSequenceAppliesOnce(int totalPlayers)throws Exception{
        var s=new CoopSessionState(TestSessions.sequencedIds("lobby-a","host-player","session-a"));
        s.startHost("H");
        var net=new RecordingNetService(CoopConnectionRole.HOST,3);
        for(int i=1;i<totalPlayers;i++){
            String id="guest-"+i;
            s.hostAcceptGuest(new CoopPlayerInfo(id,"G"+i),3);
            net.connectedPeerIds.add(id);
        }
        s.hostAcceptHandshakeForPeer("guest-1");
        s.recordSeedLock(123456789L,"coop-seed","fingerprint-host");
        var p=pump(net,s);
        for(int i=1;i<totalPlayers;i++){
            String id="guest-"+i;
            var current=CoopMessages.worldDelta(s.sessionId(),70L,1000L,"target-"+id,
                    "CONSUME",true,"",id).withSenderId(id);
            if(i>1){
                receive(p,current);flush(p);
                assertEquals(i-1,ledger(p));assertEquals(0,p.appliedReliableSeqCount(id));
                assertEquals(i-1,acked(net).size());
                s.hostAcceptHandshakeForPeer(id);
                s.recordHostSeedLockOfferForPeer(id,123456789L,"coop-seed","fingerprint-host");
                receive(p,current);flush(p);
                assertEquals(i-1,ledger(p));assertEquals(0,p.appliedReliableSeqCount(id));
                assertEquals(i-1,acked(net).size(),"an offer without this peer's ACK is insufficient");
                assertTrue(s.confirmPeerSeedLock(id));
            }
            var old=new CoopMessages.Message(current.type(),"old-session",current.seq(),
                    current.sentAtMillis(),current.payloadJson()).withSenderId(id);
            receive(p,old);flush(p);
            assertEquals(i-1,ledger(p));assertEquals(0,p.appliedReliableSeqCount(id));
            receive(p,current);flush(p);
            assertEquals(i,ledger(p));assertEquals(1,p.appliedReliableSeqCount(id));
            assertEquals(i,acked(net).size());
        }
        assertEquals(0,p.reliableDuplicatesDropped(),"each rejected first arrival leaves its seq available");
        for(int i=1;i<totalPlayers;i++){
            String id="guest-"+i;
            receive(p,CoopMessages.worldDelta(s.sessionId(),70L,1000L,"target-"+id,
                    "CONSUME",true,"",id).withSenderId(id));
            flush(p);
        }
        assertEquals(totalPlayers-1,ledger(p));
        assertEquals(totalPlayers-1,p.reliableDuplicatesDropped());
        assertEquals(2*(totalPlayers-1),acked(net).size(),"duplicates are ACKed without another application");
    }

    @Test void aGuestRejectsAnExplicitForeignSenderWithoutPoisoningTheHostsSameSequence()throws Exception{
        var s=guest();handshake(s);seedLock(s);var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        var original=delta("session-a",81);
        var foreign=new CoopMessages.Message(original.type(),original.sessionId(),original.seq(),original.sentAtMillis(),original.payloadJson(),"guest-b");
        assertEquals("guest-b",foreign.senderId());
        receive(p,foreign);flush(p);
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("guest-b"));assertTrue(acked(net).isEmpty());
        receive(p,delta("session-a",81));flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("host-player"));assertEquals(List.of(81L),acked(net));
    }

    @ParameterizedTest @ValueSource(ints={2,3,4})
    void anExplicitUnknownHostSideSenderNeverInheritsThePrimaryGuestsProof(int totalPlayers)throws Exception{
        var s=TestSessions.activeHostSession();var net=new RecordingNetService(CoopConnectionRole.HOST,3);
        net.connectedPeerIds.add("guest-player");
        for(int i=2;i<totalPlayers;i++){
            String id="guest-"+i;s.hostAcceptGuest(new CoopPlayerInfo(id,id),3);
            s.hostAcceptHandshakeForPeer(id);s.recordHostSeedLockOfferForPeer(id,123L,"seed-a","fingerprint-a");
            assertTrue(s.confirmPeerSeedLock(id));net.connectedPeerIds.add(id);
        }
        var p=pump(net,s);
        receive(p,CoopMessages.worldDelta(s.sessionId(),82L,1000L,"foreign-target","CONSUME",true,"","stranger").withSenderId("stranger"));flush(p);
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("stranger"));assertTrue(acked(net).isEmpty());
        receive(p,CoopMessages.worldDelta(s.sessionId(),82L,1000L,"valid-target","CONSUME",true,"","guest-player").withSenderId("guest-player"));flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("guest-player"));assertEquals(List.of(82L),acked(net));
    }

    @Test void initialControlExchangeStillAdvancesBeforeASeedLockExists()throws Exception{
        var s=guest();var net=new RecordingNetService(CoopConnectionRole.GUEST);var p=pump(net,s);
        receive(p,CoopMessages.lobbyAccept(1L,1000L,"lobby-a",new CoopPlayerInfo("host-player","H")).withSenderId("host-player"));
        assertEquals("host-player",s.remotePlayerId());assertFalse(s.handshakeValidated());
        receive(p,CoopMessages.handshakeResultAccept(2L,1000L,"session-a","peer-lease-a").withSenderId("host-player"));
        assertTrue(s.handshakeValidated());assertEquals("session-a",s.sessionId());assertNull(s.seedLong());
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("host-player"));assertTrue(acked(net).isEmpty());
    }

    @Test void aFrozenProvenTailCanStillApplyForItsReconnectingRegisteredMember()throws Exception{
        var s=TestSessions.activeHostSession();var net=new RecordingNetService(CoopConnectionRole.HOST);var p=pump(net,s);
        assertTrue(s.peerRegistry().markReconnecting("guest-player"));net.connected=false;
        var message=CoopMessages.worldDelta("session-a",83L,1000L,"tail-target","CONSUME",true,"","guest-player").withSenderId("guest-player");
        // The production dispatcher computes this flag from the frozen outgoing generation.
        call(p,"dispatchInbound",new Class<?>[]{CoopMessages.Message.class,boolean.class,long.class,Boolean.class},message,true,0L,null);
        flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("guest-player"));assertTrue(acked(net).isEmpty());
        net.connected=true;
        call(p,"dispatchInbound",new Class<?>[]{CoopMessages.Message.class,boolean.class,long.class,Boolean.class},message,true,0L,null);
        flush(p);
        assertEquals(1,ledger(p));assertEquals(List.of(83L),acked(net));
        var old=CoopMessages.worldDelta("old-session",84L,1000L,"old-tail","CONSUME",true,"","guest-player").withSenderId("guest-player");
        call(p,"dispatchInbound",new Class<?>[]{CoopMessages.Message.class,boolean.class,long.class,Boolean.class},old,true,0L,null);flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("guest-player"));
    }

    @ParameterizedTest @ValueSource(ints={3,4})
    void secondaryFrozenOldGenerationTailAppliesButReplacementCannotBorrowIt(int totalPlayers)throws Exception{
        var s=TestSessions.activeHostSession();var net=new RecordingNetService(CoopConnectionRole.HOST,3);
        net.connectedPeerIds.add("guest-player");
        for(int i=2;i<totalPlayers;i++){
            String id="guest-"+i;s.hostAcceptGuest(new CoopPlayerInfo(id,id),3);
            s.hostAcceptHandshakeForPeer(id);s.recordHostSeedLockOfferForPeer(id,123L,"seed-a","fingerprint-a");
            assertTrue(s.confirmPeerSeedLock(id));net.connectedPeerIds.add(id);
        }
        var p=pump(net,s);var peer=s.peerRegistry().find("guest-2").orElseThrow();
        var windows=p.peerReconnectGraceForTest();
        assertTrue(windows.begin("guest-2",s.sessionId(),peer.peerSessionId(),1000L,4L).isPresent());
        assertTrue(s.peerRegistry().markReconnecting("guest-2"));net.connectionGeneration=5L;
        var tail=CoopMessages.worldDelta(s.sessionId(),85L,1000L,"secondary-tail","CONSUME",true,"","guest-2").withSenderId("guest-2");
        call(p,"dispatchOneInbound",new Class<?>[]{CoopMessages.Message.class,long.class},tail,5L);flush(p);
        assertEquals(0,ledger(p));assertEquals(0,p.appliedReliableSeqCount("guest-2"));assertTrue(acked(net).isEmpty());
        call(p,"dispatchOneInbound",new Class<?>[]{CoopMessages.Message.class,long.class},tail,4L);flush(p);
        assertEquals(1,ledger(p));assertEquals(1,p.appliedReliableSeqCount("guest-2"));assertEquals(List.of(85L),acked(net));
        assertEquals(coop.session.CoopPeerSessionRegistry.Status.CONNECTED,s.peerRegistry().find("guest-player").orElseThrow().status());
        receive(p,CoopMessages.worldDelta(s.sessionId(),85L,1000L,"primary-live","CONSUME",true,"","guest-player").withSenderId("guest-player"));flush(p);
        assertEquals(2,ledger(p));assertEquals(1,p.appliedReliableSeqCount("guest-player"));
    }
}
