package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopHostedParticipationTest {
    @ParameterizedTest @CsvSource({"2,zero","3,zero","2,deployed","3,deployed","2,early","3,early",
            "2,stale","3,stale","2,unreadable","3,unreadable","2,at","3,at"})
    void hostedExpiry(int count,String mode) throws Exception {
        try(var r=new Rig(count)) {
            var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
            String h=r.h.id(),a=r.a.id(),sid=r.h.session.sessionId();
            var guests=count==2?Set.of(a):Set.of(a,r.b.id());
            var t=new CoopBattleTransition(sid,"st1.round","round",h,guests,1);
            t.apply(OFFER,h,"",1);
            for (String id:guests) t.apply(ACCEPT,id,"",1);
            t.apply(START,h,"",1);
            for (String id:guests) t.apply(SCENE_READY,id,"",1);
            t.apply(COMMIT,h,"",1);
            var engine=api(CombatEngineAPI.class,(m,x)->m.equals("getShips")&&!mode.equals("unreadable")?new ArrayList<ShipAPI>():null);
            var battle=api(BattleAPI.class,(m,x)->null);
            var fleet=api(CampaignFleetAPI.class,(m,x)->m.equals("getBattle")?battle:null);
            Global.setSector(api(SectorAPI.class,(m,x)->m.equals("getPlayerFleet")?fleet:m.equals("getPersistentData")?r.saved:null));
            var rewards=new coop.rewards.CoopSharedRewardService(r.h.net,r.h.session);
            var original=t.committedRound().rewardPlayers();
            rewards.bindRecoveryEncounter(battle,"round",original,"");
            set(bridge,"sharedBattleTransition",t);
            set(bridge,"recoveryBattle",battle);
            set(bridge,"recoveryRound","round");
            set(bridge,"rewards",rewards);
            set(bridge,"localBattleId","round");
            var commit=CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",CombatEngineAPI.class,String.class);
            commit.setAccessible(true);
            commit.invoke(bridge,engine,h);
            var tick=CoopBattleBridge.class.getDeclaredMethod("finishExpiredSeats",CombatEngineAPI.class,long.class);
            tick.setAccessible(true);
            var old=r.a.session.peerSessionId();
            if (mode.equals("deployed")) {
                var deployer=(CoopCombatParticipantDeployer)get(bridge,"participantDeployer");
                deployer.recordDeployed(new CoopBattleEntityId(a,"fleet-member:alpha").wireKey());
            }
            if (!mode.equals("stale")) {
                bridge.observeDelegatedDrop(sid,a,old,2001);
                bridge.observeDelegatedDrop(sid,a,old,9999);
                r.h.net.connected.remove(a);
            }
            bridge.observeDelegatedDrop("other",a,old,2);
            bridge.observeDelegatedDrop(sid,a,"old",2);
            tick.invoke(bridge,api(CombatEngineAPI.class,(m,x)->null),8000L);
            if (mode.equals("early")) CoopMultiplayerLifecycle285Test.renew(r,r.a);
            tick.invoke(bridge,engine,2000L);
            assertEquals(guests,t.participantPlayerIds());
            if (mode.equals("at")) CoopMultiplayerLifecycle285Test.renew(r,r.a);
            tick.invoke(bridge,engine,2001L);
            bridge.observeDelegatedDrop(sid,a,mode.equals("stale")?"old":old,2001);
            tick.invoke(bridge,engine,2002L);
            boolean retained=Set.of("early","stale").contains(mode);
            boolean earned=!Set.of("zero","at").contains(mode);
            assertEquals(retained,t.isParticipant(a));
            assertEquals(original.size()-(earned?0:1),rewards.boundRecoveryPlayers(battle).size());
            assertEquals(earned,t.committedRound().rewardPlayers().contains(a));
            assertEquals(t.committedRound().rewardPlayers(),rewards.boundRecoveryPlayers(battle));
            assertEquals(guests,t.committedParticipantPlayerIds());
            assertFalse(rewards.markUnusedSeat(battle,"other",a));
            assertFalse(rewards.markUnusedSeat(battle,"round",h));
            t.apply(RETURN_BEGIN,h,"WIN",2003);
            for (var id:t.participantPlayerIds()) t.apply(RETURN_READY,id,"",2003);
            t.apply(RETURN_COMMIT,h,"",2004);
            assertTrue(t.returnedVictory());
            assertEquals(guests,t.committedParticipantPlayerIds());
            assertEquals(earned,t.committedRound().rewardPlayers().contains(a));
            System.out.println("ACTIVE_RETURN seats="+count+" mode="+mode+" live="+retained+" earned="+earned);
        }
    }

    @Test void retreatAndDestructionRemainDifferentAfterShipDisappears() {
        var journal=new CoopCombatParticipantJournal();
        var survivor=api(ShipAPI.class,(m,x)->switch(m) {
            case "getMaxHitpoints"->100f; case "getHitpoints"->53f; case "getCurrentCR"->0.21f; default->null; });
        var hulk=api(ShipAPI.class,(m,x)->m.equals("isHulk")?true:null);
        journal.observe(List.of(survivor,hulk),ship->new CoopBattleEntityId("A",ship==survivor?"fleet-member:alpha":"fleet-member:beta").wireKey());
        journal.observe(List.of(),s->null);
        var outcome=journal.finish().get(0);
        assertEquals(List.of("beta"),outcome.destroyedMemberIds());
        assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("alpha",.53f,.21f)),outcome.survivors());
        assertEquals(outcome,journal.finish().get(0));
    }
}
