package coop.combat;

import coop.net.*;
import coop.session.*;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Bridge creation/cleanup callbacks and an already-admitted first-stream reconnect. */
class CoopCombatRecipientHistoryTest {
    static final String DEAD=new CoopBattleEntityId("host","doomed").wireKey();
    static CoopCombatAuthorityFrame frame(int tick) {
        var alive=new CoopCombatAuthorityFrame.EntityState(new CoopBattleEntityId("host","survivor").wireKey(),"",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"test_ship","Survivor",tick,0,1,0,0,0,1,0,false,false,CoopShieldType.NONE,0,0,0,true);
        var doomed=new CoopCombatAuthorityFrame.EntityState(DEAD,"",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"test_ship","Doomed",0,0,0,0,0,0,1,0,false,false,CoopShieldType.NONE,0,0,0,true);
        var death=new CoopCombatAuthorityFrame.Removal(DEAD,2,true);
        return new CoopCombatAuthorityFrame("s","b","host",tick,tick*33L,tick==1?List.of(alive,doomed):List.of(alive),List.of(),List.of(),List.of(),tick==2?List.of(death):List.of(),List.of(),100000+tick*33L);
    }
    static Object get(Object object,String name) throws Exception {return coop.testing.CoopBattleStreamTestFields.get(object,name);}
    static void set(Object object,String name,Object value) throws Exception {coop.testing.CoopBattleStreamTestFields.set(object,name,value);}
    static Object call(CoopBattleBridge bridge,String name,Class<?>[] types,Object... arguments) throws Exception {var method=CoopBattleBridge.class.getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(bridge,arguments);}
    static CoopCombatReliableEvents journal(CoopCombatRecoveryRegressionTest.Rig rig) throws Exception {return (CoopCombatReliableEvents)get(rig.server,"events");}
    static void publish(CoopCombatRecoveryRegressionTest.Rig rig,int tick) {var frame=frame(tick);rig.now=frame.authorityMillis();rig.current=frame;rig.server.capture(frame,rig.now);rig.server.normal(new CoopCombatEncodeWorker.Output(frame,rig.source.encode(frame,Map.of(),rig.now),0,"",null),rig.now);rig.server.tick(rig.now);rig.drain();}
    static void history(CoopCombatRecoveryRegressionTest.Rig rig) throws Exception {rig.stallEvents=false;for(int tick=1;tick<=100;tick++)publish(rig,tick);assertEquals(0,journal(rig).pending());assertEquals(3,journal(rig).sequence());assertEquals(1,journal(rig).tombstones().size());for(String id:List.of("p0","p1"))assertEquals(3,rig.server.state(id).eventAck);}
    static CoopCombatSyncClient replaceWithoutDriver(CoopCombatRecoveryRegressionTest.Rig rig,String next) {
        rig.clients.remove("p2").close();var client=new CoopCombatSyncClient("s","b","host","p2",next,data->rig.server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++rig.sequence,rig.now,data.toString(),"p2"),rig.now),false,()->0L);rig.clients.put("p2",client);rig.publications.remove("p2");rig.server.recipients(Map.of("p0","lease0","p1","lease1","p2",next),rig.now);return client;
    }
    static AtomicInteger failRecovery(CoopCombatRecoveryRegressionTest.Rig rig,int failures) throws Exception {
        var calls=new AtomicInteger();var original=(CoopCombatSyncServer.Port)get(rig.server,"port");
        set(rig.server,"port",new CoopCombatSyncServer.Port() {
            public void control(String player,CoopCombatSyncJson data){original.control(player,data);}public boolean datagram(String player,String packet){return original.datagram(player,packet);}public CoopNetService.PeerPressure pressure(String player){return original.pressure(player);}public boolean input(CoopCombatInputCommand input,long now){return original.input(input,now);}
            public List<CoopCombatEncodeWorker.Input> recovery(long now){if(calls.incrementAndGet()<=failures)throw new IllegalStateException("injected transient recovery capture failure");return original.recovery(now);}
        });return calls;
    }
    static final class Guest implements AutoCloseable {
        final CoopSessionState session=new CoopSessionState(()->"p2");final List<String> outgoing=new ArrayList<>();final CoopBattleBridge bridge;
        Guest(CoopCombatRecoveryRegressionTest.Rig rig,String lease) {
            session.startGuest("Guest");session.guestAcceptLobby("lobby",new CoopPlayerInfo("host","Host"));session.guestAcceptHandshake("s",lease);session.recordSeedLock(1,"seed","fp");session.releaseLobby();
            var net=new RecordingNetService(CoopConnectionRole.GUEST) {@Override public void send(CoopMessages.Message message){super.send(message);if(message.type()==CoopMessages.Type.COMBAT_SYNC){outgoing.add(new CoopCombatSyncJson(message.payloadJson()).getString("action"));rig.server.handle(message,rig.now);}}};bridge=new CoopBattleBridge(net,session,()->rig.now,new CoopSharedPauseCoordinator());
        }
        CoopCombatSyncClient ensure() throws Exception {call(bridge,"ensureSyncClient",new Class<?>[]{String.class,String.class},"host","b");return (CoopCombatSyncClient)get(bridge,"syncClient");}
        void attach(CoopCombatRecoveryRegressionTest.Rig rig) throws Exception {var old=rig.clients.put("p2",ensure());if(old!=null)old.close();rig.publications.remove("p2");}
        public void close(){bridge.close();}
    }
    /** Current production admits this bounded reconnect; it does not invent a late invitation. */
    @SuppressWarnings("unchecked") static String admittedFirstStreamLease() throws Exception {
        var host=new CoopSessionState(TestSessions.sequencedIds("lobby","host","s"));host.startHost("Host");for(String peer:List.of("p0","p1","p2")){host.hostAcceptGuest(new CoopPlayerInfo(peer,peer),3);host.hostAcceptHandshakeForPeer(peer);host.peerRegistry().recordSeedLock(peer,1,"seed","fp");}host.releaseLobby();
        var net=new RecordingNetService(CoopConnectionRole.HOST,3);net.connectedPeerIds.addAll(List.of("p0","p1"));var bridge=new CoopBattleBridge(net,host,()->100000L,new CoopSharedPauseCoordinator());
        try {
            var model=new CoopBattleTransition("s","st1.b","b","host",List.of("p0","p1","p2"),100000);model.apply(CoopBattleTransition.Action.OFFER,"host","",100000);for(String peer:List.of("p0","p1","p2"))model.apply(CoopBattleTransition.Action.ACCEPT,peer,"",100000);model.apply(CoopBattleTransition.Action.START,"host","",100000);for(String peer:List.of("p0","p1","p2"))model.apply(CoopBattleTransition.Action.SCENE_READY,peer,"",100000);
            set(bridge,"sharedBattleTransition",model);set(bridge,"localBattleActive",true);set(bridge,"sawCombatFrame",true);set(bridge,"localBattleId","b");set(bridge,"localBattleLocationName","Corvus");set(bridge,"sharedTransitionLocationName","Corvus");((List<String>)get(bridge,"localBattleNpcFleetIds")).add("npc");((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("npc");
            assertTrue(host.peerRegistry().markReconnecting("p2"));call(bridge,"pruneDisconnectedBattleGuests",new Class<?>[]{long.class},100000L);assertTrue(model.isParticipant("p2"));assertEquals(CoopBattleTransition.Phase.SCENE_READY,model.phase());call(bridge,"tryCommitHostSharedTransitionWhenReady",new Class<?>[]{String.class},"first-stream regression");assertEquals(CoopBattleTransition.Phase.ACTIVE,model.phase());assertTrue(model.isParticipant("p2"));assertTrue(CoopCombatFrameRecipientPolicy.readyRecipients(host.peerRegistry(),"s").stream().noneMatch(p->p.playerId().equals("p2")));
            host.peerRegistry().register(new CoopPlayerInfo("p2","p2"));host.hostAcceptHandshakeForPeer("p2");host.peerRegistry().recordSeedLock("p2",1,"seed","fp");net.connectedPeerIds.add("p2");assertTrue(model.isParticipant("p2"));assertTrue(CoopCombatFrameRecipientPolicy.readyRecipients(host.peerRegistry(),"s").stream().anyMatch(p->p.playerId().equals("p2")));return host.peerRegistry().peerSessionId("p2");
        } finally {bridge.close();}
    }

    @Test void firstBattleRecipientsStillInitializeNormallyWithoutBaselines() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {history(rig);for(String id:List.of("p0","p1","p2")){assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,rig.server.state(id).mode);assertEquals(0,rig.server.state(id).baselineRecoveries);assertFalse(rig.actions.get(id).contains("BEGIN"));}}
    }
    @Test void actualBridgeRemembersScopeAcrossDecoderCleanupAndRequestsItsOldDeathCut() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig();var guest=new Guest(rig,"lease2")) {
            assertFalse(guest.ensure().holding());guest.attach(rig);history(rig);assertEquals(3,rig.server.state("p2").eventAck);assertEquals("s|b",get(guest.bridge,"previousReplicaSyncScope"));call(guest.bridge,"resetCombatAuthorityState",new Class<?>[]{boolean.class},false);assertNull(get(guest.bridge,"syncClient"));assertEquals("s|b",get(guest.bridge,"previousReplicaSyncScope"));guest.session.guestAcceptHandshake("s","replacement");var replacement=guest.ensure();assertTrue(replacement.holding());assertTrue(replacement.failure().contains("authenticated baseline required"));guest.attach(rig);rig.server.recipients(Map.of("p0","lease0","p1","lease1","p2","replacement"),rig.now);
            for(int tick=101;tick<=130;tick++)publish(rig,tick);assertEquals(1,rig.server.state("p2").baselineRecoveries);assertEquals(3,rig.server.state("p2").eventAck);assertEquals(List.of(new CoopCombatAuthorityFrame.Removal(DEAD,2,true)),rig.publications.get("p2").removals());assertFalse(replacement.holding(),replacement.failure());rig.healthyGuestsRemainNormal(120);
        }
    }
    @Test void alreadyReadyGuestWhoseFirstStreamArrivesAfterReconnectGetsThePrunedDeathCut() throws Exception {
        String lease=admittedFirstStreamLease();try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {
            rig.server.recipients(Map.of("p0","lease0","p1","lease1"),rig.now);history(rig);
            try(var guest=new Guest(rig,lease)) {assertEquals("",get(guest.bridge,"previousReplicaSyncScope"));assertFalse(guest.ensure().holding());guest.attach(rig);rig.server.recipients(Map.of("p0","lease0","p1","lease1","p2",lease),rig.now);assertEquals(CoopCombatPeerSyncState.Mode.HELD,rig.server.state("p2").mode);publish(rig,101);assertFalse(rig.publications.containsKey("p2"));for(int tick=102;tick<=130;tick++)publish(rig,tick);assertEquals(1,rig.server.state("p2").baselineRecoveries);assertEquals(3,rig.server.state("p2").eventAck);assertEquals(List.of(new CoopCombatAuthorityFrame.Removal(DEAD,2,true)),rig.publications.get("p2").removals());assertFalse(guest.ensure().holding(),guest.ensure().failure());rig.healthyGuestsRemainNormal(120);assertFalse(guest.outgoing.contains("REQUEST"),"server initiates the historical cut without fixture requests");}
        }
    }
    @Test void changedLeaseCannotReuseTheOldCredentialToCommitOrRequestRecovery() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {
            history(rig);replaceWithoutDriver(rig,"replacement");var peer=rig.server.state("p2");assertEquals(CoopCombatPeerSyncState.Mode.HELD,peer.mode);
            for(String action:List.of("REQUEST","EVENT_ACK","ACK"))rig.server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",999,rig.now,new CoopCombatSyncJson().put("action",action).put("battleId","b").put("epoch",rig.server.epoch).put("lease","lease2").put("target","host").put("sequence",3).put("token","stale").put("base",1).toString(),"p2"),rig.now);assertEquals(0,peer.eventAck);assertEquals(0,peer.baselineAttempts);assertEquals(0,peer.baselineRecoveries);for(int tick=101;tick<=130;tick++)publish(rig,tick);assertEquals(1,peer.baselineRecoveries);assertEquals(3,peer.eventAck);assertEquals(1,rig.publications.get("p2").removals().size());rig.healthyGuestsRemainNormal(120);
        }
    }
    @Test void failedInitialPreparationCannotPublishIncompletePictureBeforeSuccessfulRetry() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {
            history(rig);var calls=failRecovery(rig,1);var client=replaceWithoutDriver(rig,"replacement");int tick=101;for(;tick<=110&&calls.get()==0;tick++)publish(rig,tick);assertEquals(1,calls.get());assertEquals(CoopCombatPeerSyncState.Mode.REDUCED,rig.server.state("p2").mode);assertTrue(client.holding());assertFalse(rig.publications.containsKey("p2"));for(;tick<=180;tick++)publish(rig,tick);assertEquals(2,calls.get());assertEquals(1,rig.server.state("p2").baselineRecoveries);assertEquals(3,rig.server.state("p2").eventAck);assertEquals(List.of(new CoopCombatAuthorityFrame.Removal(DEAD,2,true)),rig.publications.get("p2").removals());assertFalse(client.holding(),client.failure());rig.healthyGuestsRemainNormal(155);
        }
    }
    @Test void repeatedPreparationFailureHonorsTheRetryCapAndNeverPublishesIncompletePicture() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {history(rig);var calls=failRecovery(rig,Integer.MAX_VALUE);var client=replaceWithoutDriver(rig,"replacement");for(int tick=101;tick<=340;tick++){publish(rig,tick);assertFalse(rig.publications.containsKey("p2"));}var peer=rig.server.state("p2");assertEquals(3,calls.get());assertEquals(4,peer.baselineAttempts);assertEquals(0,peer.baselineRecoveries);assertEquals(CoopCombatPeerSyncState.Mode.HELD,peer.mode);assertEquals("baseline retry limit",peer.failure);assertTrue(client.holding());rig.healthyGuestsRemainNormal(310);}
    }
    @Test void delayedHeldControlCannotLetDatagramsBypassTheInitialBaselineBarrier() throws Exception {
        try(var rig=new CoopCombatRecoveryRegressionTest.Rig()) {
            history(rig);var calls=failRecovery(rig,1);var original=(CoopCombatSyncServer.Port)get(rig.server,"port");var held=new ArrayList<CoopCombatSyncJson>();var datagrams=new AtomicInteger();
            set(rig.server,"port",new CoopCombatSyncServer.Port() {
                public void control(String player,CoopCombatSyncJson data){if(player.equals("p2")&&data.getString("action").equals("HELD"))held.add(data);else original.control(player,data);}public boolean datagram(String player,String packet){if(player.equals("p2"))datagrams.incrementAndGet();return original.datagram(player,packet);}public CoopNetService.PeerPressure pressure(String player){return original.pressure(player);}public boolean input(CoopCombatInputCommand input,long now){return original.input(input,now);}public List<CoopCombatEncodeWorker.Input> recovery(long now){return original.recovery(now);}
            });
            var client=replaceWithoutDriver(rig,"replacement");int tick=101;for(;tick<=110&&calls.get()==0;tick++)publish(rig,tick);assertEquals(1,calls.get());assertFalse(held.isEmpty());assertFalse(client.holding(),"HELD control is still in flight");assertEquals(0,datagrams.get(),"server barrier must hold even when UDP could overtake HELD");assertFalse(rig.publications.containsKey("p2"));for(var control:held)original.control("p2",control);held.clear();rig.drain();assertTrue(client.holding());for(;tick<=180;tick++)publish(rig,tick);assertEquals(2,calls.get());assertEquals(1,rig.server.state("p2").baselineRecoveries);assertEquals(3,rig.server.state("p2").eventAck);assertTrue(datagrams.get()>0,"valid ACK reopens datagrams");assertEquals(1,rig.publications.get("p2").removals().size());assertFalse(client.holding(),client.failure());rig.healthyGuestsRemainNormal(155);
        }
    }
}
