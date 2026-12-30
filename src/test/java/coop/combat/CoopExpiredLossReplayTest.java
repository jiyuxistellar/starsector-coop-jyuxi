package coop.combat;

import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import coop.net.CoopMessages;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** F30. Actual bridge transition, deployment entry and replica teardown, simulated native campaign. */
class CoopExpiredLossReplayTest {
    @ParameterizedTest @ValueSource(ints={2,3})
    void guestMissesLossDuringGraceThenOriginalEngineClosesWithoutWriting(int count,@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)throws Exception{
        var prior=Global.getCombatEngine();
        try(var f=new CoopCombatDisconnectedReturnTest.FourPlayer(count)){
            var a=f.room.a;String aid=a.id();var b=f.clients.get(aid);var h=f.room.h;
            var entry=new AtomicReference<BattleAPI>();
            var map=api(LocationAPI.class,(m,x)->m.equals("getName")?"Corvus":null);
            var fleet=api(CampaignFleetAPI.class,(m,x)->switch(m){case "getContainingLocation"->map;case "getBattle"->entry.get();default->null;});
            int[] effects={0,0,0};var enemy=CoopCombatAuthorityExit281Test.enemy("npc");
            var original=api(BattleAPI.class,(m,x)->switch(m){
                case "finish"->{assertEquals(BattleAPI.BattleSide.NO_JOIN,x[0]);assertEquals(false,x[1]);effects[1]++;yield null;}
                case "getPlayerCombined"->fleet;
                case "leave"->{assertSame(fleet,x[0]);entry.set(null);yield null;}
                case "isDone"->effects[1]==1;
                case "isInvolved"->entry.get()!=null && x[0]==fleet;
                case "getPlayerSide"->List.of(fleet);
                case "getNonPlayerCombined"->enemy;default->null;
            });
            var engine=api(CombatEngineAPI.class,(m,x)->switch(m){
                case "isInCampaign"->true;
                case "getContext"->new BattleCreationContext(fleet,FleetGoal.ATTACK,enemy,FleetGoal.ESCAPE);
                case "endCombat"->{assertNull(x[1],"replica teardown cannot award a native winner");effects[0]++;yield null;}
                case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
                case "getCombatUI"->api(CombatUIAPI.class,(n,y)->null);default->null;
            });
            var context=api(FleetEncounterContextPlugin.class,(m,x)->m.equals("getBattle")?original:null);
            var plugin=api(InteractionDialogPlugin.class,(m,x)->m.equals("getContext")?context:null);
            var dialog=api(InteractionDialogAPI.class,(m,x)->switch(m){
                case "getPlugin"->plugin;case "dismiss"->{effects[2]++;yield null;}default->null;
            });
            var ui=api(CampaignUIAPI.class,(m,x)->m.equals("getCurrentInteractionDialog")&&effects[2]==0?dialog:null);
            Global.setSector(api(SectorAPI.class,(m,x)->switch(m){
                case "getPlayerFleet"->fleet;case "getPersistentData"->f.room.saved;case "getCampaignUI"->ui;default->null;
            }));
            invoke(b,"ensureAuthorityEngineReplica",new Class<?>[]{CombatEngineAPI.class,String.class},engine,f.battle);
            invoke(b,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,aid);
            Global.setCombatEngine(engine);
            b.prepareCombatScene(engine);
            assertSame(engine,get(b,"deploymentEntryEngine"));
            var listener=get(b,"deploymentEntry");assertNotNull(listener);
            entry.set(original);
            b.prepareCombatScene(engine);
            assertSame(listener,get(b,"deploymentEntry"));
            var journal=(CoopCombatParticipantJournal)get(f.host,"participantJournal");
            String oldLease=a.session.peerSessionId();
            var rewards=new coop.rewards.CoopSharedRewardService(h.net,h.session);
            var hostBattle=api(BattleAPI.class,(m,x)->null);
            rewards.bindRecoveryEncounter(hostBattle,f.battle,f.model(f.host).committedRound().rewardPlayers(),"");
            for(boolean lost:List.of(false,true)){
                var member=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,x)->m.equals("getId")?(lost?"LOST":"DAMAGED"):null);
                var ship=api(ShipAPI.class,(m,x)->switch(m){
                    case "getFleetMember"->member;
                    case "getHitpoints"->lost?0f:45f;case "getMaxHitpoints"->100f;
                    case "getCurrentCR"->.61f;case "isHulk"->lost;default->null;
                });
                rewards.observeRecoveryParticipant(hostBattle,f.battle,new CoopBattleEntityId(aid,lost?"fleet-member:lost":"fleet-member:damaged").wireKey(),ship);
                journal.observe(List.of(ship),ignored->new CoopBattleEntityId(aid,lost?"lost":"damaged").wireKey());
            }
            for(var guest:f.guests)f.disconnect(guest,true);
            f.net.linkUp=false;a.net.online=false;f.room.now.addAndGet(12000);
            f.host.onCombatFrame(f.nativeHost.engine,f.room.now.get());
            f.host.onPlayerEngagement("LOSS");
            invoke(f.host,"endLocalBattle",new Class<?>[]{String.class},"LOSS");
            assertEquals(CoopBattleTransition.Phase.CLOSED,f.model(f.host).phase());
            var receipts=f.net.wire.stream().map(Wire::m).filter(msg->msg.type()==CoopMessages.Type.ALLY_BATTLE_RESULT)
                    .map(CoopMessages::parseAllyBattleResult).filter(row->row.outcome().ownerPlayerId().equals(aid)).toList();
            assertEquals(1,receipts.size());
            var row=receipts.get(0);assertEquals("shared:"+f.battle+":"+aid,row.ledgerId());assertEquals(h.id(),row.pilotPlayerId());
            assertEquals(List.of("lost"),row.outcome().destroyedMemberIds());
            assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("damaged",.45f,.61f)),row.outcome().survivors());
            var sealed=rewards.finishRecoveryRound(hostBattle);
            assertEquals(row.outcome(),sealed.stream().filter(x->x.ownerPlayerId().equals(aid)).findFirst().orElseThrow());
            b.onCombatFrame(engine,f.room.now.get());assertEquals(0,effects[0]);
            f.room.now.addAndGet(52000);a.net.wire.clear();a.session.onChannelDisconnected();
            for(int i=0;i<4;i++)b.onCombatFrame(engine,f.room.now.addAndGet(1));
            assertEquals(1,effects[0],"release only the expiring replica, never its host journal");
            for(int i=0;i<2;i++)assertTrue(b.onSharedGuestSettlement(dialog,null));
            assertArrayEquals(new int[]{1,0,0},effects);
            assertTrue(b.needsOriginalSceneForSave());
            var settings=Global.getSettings();
            try {
                Global.setCombatEngine(null);
                Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,x)->m.equals("getCurrentState")?com.fs.starfarer.api.GameState.CAMPAIGN:null));
                invoke(b,"observeCancelledReturn",new Class<?>[]{SectorAPI.class},Global.getSector());
            }finally{Global.setSettings(settings);}
            assertArrayEquals(new int[]{1,1,1},effects);assertFalse((Boolean)get(b,"localBattleActive"));
            assertTrue(a.net.wire.isEmpty());assertFalse(f.room.saved.containsKey("coop.sharedRewardPools.v1"));
            invoke(f.host,"endLocalBattle",new Class<?>[]{String.class},"LOSS");
            assertEquals(1,f.net.wire.stream().map(Wire::m).filter(msg->msg.type()==CoopMessages.Type.ALLY_BATTLE_RESULT)
                    .map(CoopMessages::parseAllyBattleResult).filter(item->item.ledgerId().equals(row.ledgerId())).count());
            Global.setCombatEngine(null);
            a.session.guestAcceptLobby(h.session.provisionalLobbyId(),new coop.session.CoopPlayerInfo(h.id(),"H"));
            a.net.online=true;f.net.linkUp=true;
            assertNotEquals(oldLease,CoopMultiplayerLifecycle285Test.renew(f.room,a));
            a.session.releaseLobby();h.session.releaseLobby();
            f.net.wire.clear();a.net.wire.clear();
            String out="coop.ownerLossOutbox.v1";
            var hostDisk=coop.net.CoopExpiredLossReceive.readBack(Map.of(out,f.room.saved.get(out)),dir.resolve("H.xml"));
            f.room.saved.put(out,hostDisk.get(out));
            var restored=new coop.rewards.CoopSharedRewardService(h.net,h.session);
            restored.tick();
            var state=f.net.wire.stream().filter(w->w.to().equals(aid)).map(Wire::m)
                    .filter(m->m.type()==CoopMessages.Type.REWARD_POOL && m.payloadJson().contains("LOSS_STATE")).toList();
            assertEquals(1,state.size());
            coop.net.CoopExpiredLossReceive.check(a.net,a.session,state.get(0),row,dir);
            var ack=a.net.wire.stream().map(Wire::m).filter(m->m.payloadJson().contains("LOSS_ACK")).findFirst().orElseThrow();
            restored.handle(ack);restored.handle(ack);
            assertTrue(((Map<?,?>)f.room.saved.get("coop.ownerLossAcks.v1")).containsKey(row.ledgerId()));
            System.out.println("F30 sealed+renewed original ledger="+row.ledgerId()+" loss=1 damage=.45/.61 freshPumps=3 replay=0 ack=accepted");
        }finally{Global.setCombatEngine(prior);}
    }
}
