package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** F38: loss of B after ABORT, and interruption of the neutral BATTLE_END transport. */
class CoopCancelledRetry55Test {
    @ParameterizedTest @ValueSource(strings={"send","flush","lost","renewed","normal"})
    void cancelledReplicaCompletesOnlyTheOriginalAdmission(String mode)throws Exception{
        var fixture=new CoopSecondScene53Test();
        fixture.setup();
        try(var room=new Rig(3)){
            var b=room.b;var sid=b.session.sessionId();var lease=b.session.peerSessionId();
            var interrupted=new AtomicBoolean();
            var net=new Net(b.net.role(),b.id()){
                boolean queued;
                public void send(CoopMessages.Message m){
                    if(m.type()==CoopMessages.Type.BATTLE_END){
                        if(mode.equals("send")&&!interrupted.getAndSet(true))throw new IllegalStateException("before enqueue");
                        queued=true;
                    }
                    super.send(m);
                }
                public void flushOutbound(){
                    if(queued&&mode.equals("flush")&&!interrupted.getAndSet(true))throw new IllegalStateException("after enqueue");
                    super.flushOutbound();
                }
            };
            net.connected.addAll(b.net.connected);b.net=net;
            String id=CoopBattleIdentity.createId(sid,room.h.id(),23205);
            try(var replica=fixture.new Replica(room,b,id,false)){
                var bridge=replica.bridge;
                room.now.set(10);replica.open(room);
                var original=(String)get(bridge,"localBattleId");
                var abort=CoopInvitationLifecycle293Test.message(room,replica.round,room.h,CoopMessages.BattleTransitionAction.ABORT,"A expired");
                room.now.set(25);replica.revoke(abort,25);
                var cut=get(bridge,"cancelledDelegatedScene");
                if(mode.equals("lost")||mode.equals("renewed")){
                    net.online=false;assertTrue(b.session.onChannelDisconnected());
                    if(mode.equals("renewed")){
                        b.session.guestAcceptLobby(room.h.session.provisionalLobbyId(),new CoopPlayerInfo(room.h.id(),"H"));
                        b.session.guestAcceptHandshake(sid,"replacement-lease");
                        assertNotEquals(lease,b.session.peerSessionId());net.online=true;
                    }
                }
                fixture.state.set(GameState.CAMPAIGN);Global.setCombatEngine(null);
                if(mode.equals("lost")){
                    bridge.tickCampaign(replica.localSector,false,30);
                    assertEquals("ACTIVE",bridge.saveHold("",""));
                }
                var result=api(EngagementResultAPI.class,(m,v)->null);
                assertTrue(bridge.onSharedGuestSettlement(replica.view.dialog,result));
                if(mode.equals("send")||mode.equals("flush")){
                    assertTrue(interrupted.get());assertEquals(false,get(cut,"cleaned"));assertEquals(false,get(cut,"returned"));
                    assertTrue(bridge.needsOriginalSceneForSave());
                    CoopD11CFMultiReturnTest.invoke(bridge,"observeCancelledReturn",new Class<?>[]{com.fs.starfarer.api.campaign.SectorAPI.class},replica.localSector);
                }
                boolean reject=mode.equals("renewed");
                assertEquals(!reject,get(cut,"returned"),mode);
                assertEquals(!reject,get(cut,"cleaned"),mode);
                assertEquals(reject,replica.view.showing.get());
                assertEquals(reject,bridge.needsOriginalSceneForSave());
                assertTrue(bridge.onSharedGuestSettlement(replica.view.dialog,result));
                var ends=net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_END).toList();
                assertEquals(mode.equals("lost")||reject?0:1,ends.size());
                if(!ends.isEmpty()){
                    assertTrue(ends.get(0).m().payloadJson().contains(original));
                    assertTrue(ends.get(0).m().payloadJson().contains("NOT_STARTED"));
                }
                assertNull(get(bridge,"pendingResult"));
                assertTrue(replica.round.committedParticipantPlayerIds().isEmpty());
                assertEquals(1,replica.ended.get());
                System.out.println("F38 controlled="+mode+" returned="+get(cut,"returned")+" hold="+bridge.saveHold("","")
                        +" BATTLE_END="+ends.size()+" commit=false");
            }
        }finally{fixture.reset();}
    }
}
