package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static coop.combat.CoopCombatDisconnectedReturnTest.component;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Product bridge and recorded wires. No simulated keys, no automatic native return claim. */
class CoopExpiryContinuity53Test {
    @ParameterizedTest @CsvSource({"LOSS,0","WIN,1","LOSS,1","DISENGAGED,0"})
    void retainedNativeEngagementOutranksStaleEngineSample(String result,int staleWinner)throws Exception{
        try (var f = new CoopCombatDisconnectedReturnTest.FourPlayer(2)) {
            f.recordParticipantShips();
            var a=f.room.a;
            var sid=f.room.h.session.sessionId();
            f.host.observeDelegatedDrop(sid,a.id(),a.session.peerSessionId(),60000);
            f.disconnect(a,true);f.net.linkUp=false;
            f.host.beforeHostGraceExpires(sid,a.id(),60000);
            assertTrue(f.room.h.session.onChannelDisconnected());
            f.room.now.set(60010);
            f.host.tickCampaign(Global.getSector(),false,f.room.now.get());
            assertTrue((boolean)get(f.host,"localBattleActive"));
            // Inject a controlled engagement result, then a contradictory retained engine sample.
            // This tests receipt priority, not the delivery or closure of a native panel.
            f.host.onPlayerEngagement(result);
            f.nativeHost.frames=6;f.nativeHost.winner=staleWinner;
            f.host.tickCampaign(Global.getSector(),false,f.room.now.incrementAndGet());
            var entries=(Map<?,?>)get(get(f.host,"returnJournal"),"entries");
            var receipt=entries.get(f.battle);
            assertNotNull(receipt);
            assertEquals(result,component(receipt,"outcome"));
            assertEquals(true,component(receipt,"closed"));
            assertEquals(true,component(receipt,"journalSealed"));
            assertEquals(1,((List<?>)component(receipt,"results")).size());
            f.host.tickCampaign(Global.getSector(),false,f.room.now.addAndGet(61000));
            assertSame(receipt,entries.get(f.battle));
        }
    }

    @ParameterizedTest @CsvSource({"true,false","false,false","true,true"})
    void v2RequestThenSeatExpiresBeforeHostDefeat(boolean deploy,boolean loseAfterQueue,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        throughDefeat(deploy,loseAfterQueue,false,dir);
    }

    @org.junit.jupiter.api.Test
    void v2LastShipLostThenEngineReplacesFleet(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        throughDefeat(true,false,true,dir);
    }

    private void throughDefeat(boolean deploy,boolean loseAfterQueue,boolean wipe,java.nio.file.Path dir)throws Exception{
        try(var f=new CoopCombatDisconnectedReturnTest.FourPlayer(2)){
            var h=f.room.h;var a=f.room.a;
            var client=f.clients.get(a.id());
            var sid=h.session.sessionId();
            var oldLease=a.session.peerSessionId();
            boolean replay=deploy&&!loseAfterQueue;
            var recovery=api(com.fs.starfarer.api.campaign.BattleAPI.class,(m,v)->null);
            var rewards=new coop.rewards.CoopSharedRewardService(h.net,h.session);
            if(replay){
                var inv=new CoopExpiredHostPayout52Test.Inventory("H1");
                Global.setSector(api(com.fs.starfarer.api.campaign.SectorAPI.class,(m,v)->switch(m){
                    case "getPlayerFleet"->inv.fleet;case "getPlayerStats"->inv.stats;
                    case "getPersistentData"->f.room.saved;default->null;
                }));
                rewards.bindRecoveryEncounter(recovery,f.battle,Set.of(h.id(),a.id()),"");
                set(f.host,"recoveryRound",f.battle);set(f.host,"recoveryBattle",recovery);set(f.host,"rewards",rewards);
            }
            var world=new CoopFleetCommandScopeBridgeTest.World();
            var own=world.add(a.id(),"lost",false);
            own.deployedNow=deploy;
            if(!deploy) world.vessels.remove(own);
            world.nativeRetreat=true;
            var over=new java.util.concurrent.atomic.AtomicBoolean();
            var engine=CombatEngineAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(
                    CombatEngineAPI.class.getClassLoader(),new Class<?>[]{CombatEngineAPI.class},
                    (p,m,v)->switch(m.getName()){
                        case "isInCampaign"->true;
                        case "isCombatOver"->over.get();
                        case "getWinningSideId"->1;
                        default->m.invoke(world.engine,v);
                    }));
            f.host.setCombatEntityMapper(world::entityId);
            set(f.host,"fleetCommandEngine",engine);set(f.host,"fleetCommandEngineBattleId",f.battle);
            invoke(f.host,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,h.id());
            assertTrue(client.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",100));
            var requests=a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.FLEET_COMMAND_REQUEST).toList();
            assertEquals(1,requests.size());
            var req=requests.get(0);
            assertEquals(f.battle,CoopMessages.parseFleetCommandRequest(req).battleId());
            assertEquals(a.id(),req.senderId());
            f.host.handle(req);
            var first=f.net.wire.stream().filter(w->w.to().equals(a.id())&&w.m().type()==CoopMessages.Type.FLEET_COMMAND_RESULT)
                    .map(Wire::m).findFirst().orElseThrow();
            var firstCode=CoopMessages.parseFleetCommandResult(first).code();
            assertEquals(deploy?CoopFleetCommand.Code.QUEUED:CoopFleetCommand.Code.UNAUTHORIZED,firstCode);
            client.handle(first);
            if(deploy&&!loseAfterQueue){
                invoke(f.host,"applyPendingFleetCommands",new Class<?>[]{CombatEngineAPI.class,long.class},engine,101L);
                var done=f.net.wire.stream().filter(w->w.to().equals(a.id())&&w.m().type()==CoopMessages.Type.FLEET_COMMAND_RESULT)
                        .map(Wire::m).reduce((x,y)->y).orElseThrow();
                assertEquals(CoopFleetCommand.Code.APPLIED,CoopMessages.parseFleetCommandResult(done).code());
                client.handle(done);
                assertNull(get(client,"pendingFleetCommand"));
                f.host.handle(req);
            }
            f.host.observeDelegatedDrop(sid,a.id(),a.session.peerSessionId(),60100);
            f.disconnect(a,true);f.net.linkUp=false;a.net.online=false;
            invoke(f.host,"applyPendingFleetCommands",new Class<?>[]{CombatEngineAPI.class,long.class},engine,120L);
            assertEquals(deploy&&!loseAfterQueue?List.of("normal:orderRetreat:lost"):List.of(),world.calls);
            if(deploy){
                own.alive=false;own.hulk=true;
                ((CoopCombatParticipantJournal)get(f.host,"participantJournal")).observe(List.of(own.ship),world::entityId);
            }
            if(replay){
                // The order was scoped to the only deployed ship at admission.
                // A later survivor must not inherit its command or identity.
                var participants=wipe?List.of(own):List.of(own,world.add(a.id(),"damaged",false));
                for(var v:participants){
                    var endState=api(ShipAPI.class,(m,x)->switch(m){
                        case "getFleetMember"->v.deployed.getMember();
                        case "getHitpoints"->v.hulk?0f:45f;case "getMaxHitpoints"->100f;
                        case "getCurrentCR"->.61f;case "isHulk"->v.hulk;default->null;
                    });
                    rewards.observeRecoveryParticipant(recovery,f.battle,v.entityId(),endState);
                }
            }
            f.room.now.set(60099);
            f.host.beforeHostGraceExpires(sid,a.id(),60099);
            assertTrue(f.model(f.host).isParticipant(a.id()));
            f.room.now.incrementAndGet();
            f.host.beforeHostGraceExpires(sid,a.id(),60100);
            assertFalse(f.model(f.host).isParticipant(a.id()));
            assertEquals(deploy,f.model(f.host).committedRound().rewardPlayers().contains(a.id()));
            assertTrue(a.session.onChannelDisconnected());
            assertFalse(client.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",60101));
            assertTrue(h.session.onChannelDisconnected());
            over.set(true);
            f.host.tickCampaign(Global.getSector(),false,f.room.now.incrementAndGet());
            assertEquals(f.battle,get(f.host,"withdrawalRound"));
            assertTrue((boolean)get(f.host,"localBattleActive"));
            // Only the campaign disposition may settle a full retreat.
            f.host.onPlayerEngagement("LOSS");
            f.host.tickCampaign(Global.getSector(),false,f.room.now.incrementAndGet());
            assertFalse((boolean)get(f.host,"localBattleActive"));
            var entries=(Map<?,?>)get(get(f.host,"returnJournal"),"entries");
            var receipt=entries.get(f.battle);assertNotNull(receipt);
            assertEquals("LOSS",component(receipt,"outcome"));
            assertEquals(true,component(receipt,"closed"));
            assertEquals(true,component(receipt,"journalSealed"));
            var rows=(List<?>)component(receipt,"results");
            if(deploy){
                assertEquals(1,rows.size());
                var alive=replay&&!wipe?List.of(new CoopAllyBattleOutcome.Survivor("damaged",.45f,.61f)):List.<CoopAllyBattleOutcome.Survivor>of();
                assertEquals(new CoopAllyBattleOutcome(a.id(),List.of("lost"),alive),rows.get(0));
            }else for(var item:rows) assertTrue(((CoopAllyBattleOutcome)item).isEmpty());
            f.host.handle(req);
            f.host.tickCampaign(Global.getSector(),false,f.room.now.addAndGet(61000));
            assertSame(receipt,entries.get(f.battle));
            assertEquals(deploy&&!loseAfterQueue?1:0,world.calls.size());
            if(replay){
                var ledger="shared:"+f.battle+":"+a.id();
                String out="coop.ownerLossOutbox.v1";
                assertTrue(((Map<?,?>)f.room.saved.get(out)).containsKey(ledger));
                f.room.saved.put(out,coop.net.CoopExpiredLossReceive.readBack(Map.of(out,f.room.saved.get(out)),dir.resolve("H.xml")).get(out));
                a.session.guestAcceptLobby(h.session.provisionalLobbyId(),new coop.session.CoopPlayerInfo(h.id(),"H"));
                a.net.online=true;f.net.linkUp=true;
                assertNotEquals(oldLease,CoopMultiplayerLifecycle285Test.renew(f.room,a));
                assertNotEquals(sid,h.session.sessionId());
                h.session.recordSeedLock(123,"seed","fp");
                a.session.releaseLobby();h.session.releaseLobby();
                f.net.wire.clear();a.net.wire.clear();
                var restored=new coop.rewards.CoopSharedRewardService(h.net,h.session);
                restored.tick();
                var state=f.net.wire.stream().filter(w->w.to().equals(a.id())).map(Wire::m)
                        .filter(m->m.type()==CoopMessages.Type.REWARD_POOL && m.payloadJson().contains("LOSS_STATE")).toList();
                assertEquals(1,state.size());
                if(wipe)coop.career.CoopRespawnArchivePublicationTest.afterRetreat(a.net,a.session,state.get(0),ledger,
                        ()->a.net.wire.stream().map(Wire::m).toList(),dir);
                else coop.net.CoopExpiredLossReceive.check(a.net,a.session,state.get(0),
                        new CoopMessages.AllyBattleResult(ledger,h.id(),(CoopAllyBattleOutcome)rows.get(0)),dir);
                var ack=a.net.wire.stream().map(Wire::m).filter(m->m.payloadJson().contains("LOSS_ACK")).findFirst().orElseThrow();
                restored.handle(ack);restored.handle(ack);
                assertTrue(((Map<?,?>)f.room.saved.get("coop.ownerLossAcks.v1")).containsKey(ledger));
                assertEquals(1,world.calls.size());
                var next=new CoopCombatAuthorityExit281Test.Engine();
                next.target="next-after-loss";
                f.net.wire.clear();
                f.host.onCombatFrame(next.api,f.room.now.incrementAndGet());
                var invitation=CoopUnusedSeat53Test.last(h,CoopMessages.BattleTransitionAction.OFFER);
                var nextRound=CoopMessages.parseBattleTransition(invitation).battleId();
                assertNotEquals(f.battle,nextRound);
                assertEquals(h.session.sessionId(),invitation.sessionId());
                assertEquals(1,f.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_BEGIN).count());
                f.host.handle(req);
                assertEquals(nextRound,f.model(f.host).battleId());
                assertEquals(CoopBattleTransition.Phase.OFFERED,f.model(f.host).phase());
                assertEquals(1,world.calls.size());
                assertEquals(0,next.ends);
                System.out.println("F32 renewed session replayed original loss after XML, later repair and same-ID rescue intact, ACK="+ledger+" H next="+nextRound);
            }
            System.out.println("F32 deploy="+deploy+" lossBeforeExecution="+loseAfterQueue+" H="+firstCode+
                    " retreatCalls="+world.calls+" campaign=LOSS sealed="+rows);
        }
    }
}
