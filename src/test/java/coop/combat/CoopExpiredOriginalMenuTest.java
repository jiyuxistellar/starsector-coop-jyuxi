package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.combat.CoopVictoryTriggerContinuation296Test.Scene;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static coop.combat.CoopVictoryTriggerContinuation296Test.TRIGGER_CONTINUE;
import static org.junit.jupiter.api.Assertions.*;

/** G16e decision order on actual host wrapper. The game renderer and physical campaign return are not simulated. */
class CoopExpiredOriginalMenuTest {
    @ParameterizedTest @ValueSource(strings={"hidden","visible","hiddenClear","hiddenDeployed","hiddenWrongTarget","hiddenWrongBattle",
            "hiddenForeign","liveThird","liveThirdDeployed","liveThirdRenewed","liveThirdMixed"})
    void expiryBeforeNativeVictoryNeverReopensAZeroDeploymentDecision(String path)throws Exception{
        boolean three=path.startsWith("liveThird"), deployed=path.endsWith("Deployed");
        try(var s=new Scene(three?3:2,0,false,false)){
            var host=s.room.h;var guest=s.room.a;
            String sid=host.session.sessionId(), round=CoopBattleIdentity.createId(sid,host.id(),1156);
            Set<String> replicas=three?Set.of(guest.id(),s.room.b.id()):Set.of(guest.id());
            var t=CoopCombatPause280Test.activate(s.bridge,host.session,host.id(),replicas,round);
            set(s.bridge,"localBattleId",round);set(s.bridge,"sharedEncounterInitiator",guest.id());
            @SuppressWarnings("unchecked") var battles=(Deque<BattleAPI>)get(s.bridge,"sharedCampaignBattles");battles.add(s.battle);
            var original=t.committedRound().rewardPlayers();
            var rewards=s.bridge.sharedRewards(s.page.dialog);
            rewards.bindRecoveryEncounter(s.battle,round,original,"");
            set(s.bridge,"rewards",rewards);set(s.bridge,"recoveryBattle",s.battle);set(s.bridge,"recoveryRound",round);
            var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.<ShipAPI>of():null);
            var commit=CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",CombatEngineAPI.class,String.class);
            commit.setAccessible(true);commit.invoke(s.bridge,engine,host.id());
            if(deployed){
                var key=new CoopBattleEntityId(guest.id(),"fleet-member:owner-original").wireKey();
                ((CoopCombatParticipantDeployer)get(s.bridge,"participantDeployer")).recordDeployed(key);
                var member=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->m.equals("getId")?"mirror-original":null);
                var damage=api(ShipAPI.class,(m,a)->switch(m){
                    case "getFleetMember"->member;case "getCurrentCR"->.60f;case "getMaxHitpoints"->100f;
                    case "getHitpoints"->50f;default->null;
                });
                rewards.observeRecoveryParticipant(s.battle,round,key,damage);
            }
            s.page.show(OptionId.ENGAGE,OptionId.DISENGAGE);
            s.bridge.refreshEncounterContinuation(s.page.dialog);s.page.waiting();
            var controller=(CoopEncounterContinuation)get(s.bridge,"continuation");
            if(!path.equals("visible"))s.current.set(null);
            s.bridge.observeDelegatedDrop(sid,guest.id(),guest.session.peerSessionId(),190963L);
            host.net.connected.remove(guest.id());host.session.peerRegistry().markReconnecting(guest.id());
            var tick=CoopBattleBridge.class.getDeclaredMethod("finishExpiredSeats",CombatEngineAPI.class,long.class);
            tick.setAccessible(true);tick.invoke(s.bridge,engine,190962L);assertTrue(t.isParticipant(guest.id()));
            if(path.equals("hiddenWrongTarget"))s.page.target.set(s.player);
            if(path.equals("hiddenWrongBattle"))set(s.bridge,"recoveryBattle",api(BattleAPI.class,(m,a)->null));
            if(path.equals("hiddenForeign"))s.current.set(api(InteractionDialogAPI.class,(m,a)->null));
            if(three)tick.invoke(s.bridge,engine,190987L);
            else s.bridge.beforeHostGraceExpires(sid,guest.id(),190987L);
            if(path.equals("hiddenWrongTarget")||path.equals("hiddenWrongBattle")||path.equals("hiddenForeign")){
                assertFalse(s.wrapper.settlementOnly());s.page.waiting();return;
            }
            assertFalse(t.isParticipant(guest.id()));
            assertEquals(deployed,t.committedRound().rewardPlayers().contains(guest.id()));
            assertEquals(replicas,t.committedParticipantPlayerIds());
            assertEquals(t.committedRound().rewardPlayers(),s.bridge.rewardPlayers(s.page.dialog));
            if(!three){
                assertTrue(host.session.onChannelDisconnected());
                if(path.equals("hiddenClear"))controller.clear();
            }
            if(path.equals("liveThirdRenewed"))CoopMultiplayerLifecycle285Test.renew(s.room,guest);
            assertFalse(t.isParticipant(guest.id()));
            assertTrue(t.apply(RETURN_BEGIN,host.id(),"WIN",430169L));
            if(three)assertTrue(t.apply(RETURN_READY,s.room.b.id(),"",434777L));
            assertTrue(t.apply(RETURN_COMMIT,host.id(),"",434778L));
            set(s.bridge,"localBattleActive",false);
            s.current.set(s.page.dialog);s.room.now.set(434781L);
            int[] callbacks={0};
            s.wrapper.runNativeCall(false,()->{
                callbacks[0]++;
                if(path.equals("liveThirdMixed"))s.page.show(TRIGGER_CONTINUE,OptionId.RECOVERY_SELECT);
                else s.page.show(TRIGGER_CONTINUE);
            });
            assertEquals(1,callbacks[0],"legitimate native return must run when the host FID becomes current again");
            s.bridge.refreshEncounterContinuation(s.page.dialog);
            if(path.equals("liveThirdMixed")){
                assertFalse(s.wrapper.settlementOnly());s.page.waiting();assertEquals(0,s.context.generations);return;
            }
            assertTrue(s.wrapper.settlementOnly(),"an expired initiator cannot gain a new pursuit");
            assertFalse(s.page.panel.hasOption("coop.awaitInitiator"),"no wait for a timed-out owner after a committed victory");
            assertTrue(s.page.panel.hasOption(TRIGGER_CONTINUE));assertEquals(0,s.context.generations);
            assertTrue(s.offers().isEmpty());assertEquals(0,s.context.reputation);
            s.wrapper.optionSelected("late pursuit",OptionId.PURSUE);
            assertEquals(0,s.context.generations);
            s.wrapper.optionSelected("legitimate terminal continuation",TRIGGER_CONTINUE);
            assertEquals(1,s.context.generations);assertEquals(1,s.context.reputation);
            assertTrue(s.page.panel.hasOption(OptionId.LEAVE));
            assertFalse(s.page.panel.hasOption("coop.awaitInitiator"));
            assertEquals(t.committedRound().rewardPlayers(),s.bridge.rewardPlayers(s.page.dialog));
            assertEquals(0,s.offers().size());
            s.wrapper.optionSelected("replayed expired victory",TRIGGER_CONTINUE);
            assertEquals(1,s.context.generations,"stale callback cannot mint another pool");
            assertEquals(1,s.context.reputation);
            var sealed=rewards.finishRecoveryRound(s.battle);
            var loss=sealed.stream().filter(o->o.ownerPlayerId().equals(guest.id())).findFirst().orElseThrow();
            assertEquals(deployed?List.of(new CoopAllyBattleOutcome.Survivor("owner-original",.5f,.6f)):List.of(),loss.survivors());
            rewards.captureBattleExperience(s.battle,"retired-return","",original,233L);
            var xp=(Map<?,?>)s.room.saved.get("coop.sharedBattleXp.v1");assertNotNull(xp);
            assertEquals(1,xp.size());
            var text=(String)xp.values().iterator().next();
            assertEquals(deployed,text.contains(guest.id()),text);
            if(three)assertTrue(text.contains(s.room.b.id()));
            assertSame(sealed,rewards.finishRecoveryRound(s.battle));
        }
    }
}
