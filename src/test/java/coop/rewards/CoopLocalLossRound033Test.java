package coop.rewards;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.combat.CoopBattleBridge;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.rewards.CoopSharedRewardServiceTest.api;
import static coop.rewards.CoopD11AHRewardAuthorityTest.Party;
import static coop.rewards.CoopCrossRoundRecovery285Test.*;
import static coop.rewards.CoopRoundCustody033Test.enemy;
import static org.junit.jupiter.api.Assertions.*;

/** D3-cn1. The local hull has no remote loss receipt. Its native casualty
 * must retain the source round even if recovery is chosen after pursuit. */
class CoopLocalLossRound033Test {
    private static final class Scene implements AutoCloseable {
        final Party p=new Party(3);
        final BattleAPI battle=Coop274RecoverySettlementTest.battle();
        final Set<String> first=Set.of(p.host.id(),p.a.id(),p.b.id());
        final Set<String> child=Set.of(p.host.id(),p.a.id());
        final CoopSharedRewardService service=p.host.rewards;
        final Field active;
        final Object previous;
        final CoopBattleBridge bridge;
        final InteractionDialogAPI dialog;
        final Method capture;
        EngagementResultAPI lastResult;
        final AtomicInteger callbacks=new AtomicInteger();

        Scene() throws Exception {
            active=CoopBattleBridge.class.getDeclaredField("activeBridge");
            active.setAccessible(true);
            previous=active.get(null);
            bridge=new CoopBattleBridge(p.host.net,p.host.session,()->1000L,new CoopSharedPauseCoordinator());
            var rewards=CoopBattleBridge.class.getDeclaredField("rewards");
            rewards.setAccessible(true);
            rewards.set(bridge,service);
            capture=CoopBattleBridge.class.getDeclaredMethod("captureNativeReturn",InteractionDialogAPI.class,EngagementResultAPI.class);
            capture.setAccessible(true);
            var context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);
            var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);
            dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?plugin:null);
            service.bindRecoveryEncounter(battle,"round-2025",first,"");
        }
        void returned(List<FleetMemberAPI> destroyed,List<FleetMemberAPI> disabled) throws Exception {
            returned(true,battle,destroyed,disabled);
        }
        void returned(boolean won,BattleAPI source,List<FleetMemberAPI> destroyed,List<FleetMemberAPI> disabled) throws Exception {
            var ours=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
                case "getDestroyed" -> destroyed;
                case "getDisabled" -> disabled;
                default -> null;
            });
            var other=api(EngagementResultForFleetAPI.class,(m,a)->null);
            var result=api(EngagementResultAPI.class,(m,a)->switch(m){
                case "didPlayerWin" -> won;
                case "getBattle" -> source;
                case "getWinnerResult" -> won ? ours : other;
                case "getLoserResult" -> won ? other : ours;
                default -> null;
            });
            lastResult=result;
            capture.invoke(bridge,dialog,result);
            service.finishRecoveryRound(battle);
        }
        void advance(){service.bindRecoveryEncounter(battle,"round-23882",child,"",true);}
        void recover(FleetMemberAPI... hulls) {
            service.inNativeEncounter(battle,"",()->service.captureShips(List.of(hulls),items->{
                callbacks.incrementAndGet();
                p.host.world.ships.addAll(items);
            },child));
        }
        void assertPool(String id,String round,Set<String> participants) {
            var entries=pools(p.host).stream().filter(pool->pool.getJSONArray("items")
                    .getJSONObject(0).getString("memberId").equals(id)).toList();
            assertEquals(1,entries.size());
            var pool=entries.get(0);
            var row=pool.getJSONArray("items").getJSONObject(0);
            assertEquals(round,row.getString("recoveryOrigin"));
            assertEquals(participants,players(pool));
            assertEquals(1,pool.getJSONArray("items").length());
            assertEquals(p.host.id(),row.getString("fixedOwner"));
            assertFalse(row.has("requiredLossLedger"));
        }
        public void close() throws Exception {active.set(null,previous);p.close();}
    }

    @Test void firstDestroyedIsNotAttributedToTheRecoveryScreen() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.returned(List.of(a),List.of());s.advance();
            s.returned(List.of(),List.of());s.recover(a);s.recover(a);
            s.assertPool("a310","round-2025",s.first);
            assertEquals(1,s.callbacks.get());assertTrue(s.p.host.world.ships.isEmpty());
        }
    }
    @Test void cumulativeListAndSameNameKeepTwoOriginalRosters() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");var b=enemy("a312");
            assertEquals(a.getShipName(),b.getShipName());
            s.p.host.world.snapshot.addAll(List.of(a,b));
            s.returned(List.of(),List.of(a));s.advance();
            s.returned(List.of(b),List.of(a));s.recover(b,a);s.recover(a,b);
            assertEquals(2,pools(s.p.host).size());
            s.assertPool("a310","round-2025",s.first);
            s.assertPool("a312","round-23882",s.child);
            assertEquals(1,s.callbacks.get());
        }
    }
    @Test void lossSeenOnlyInChildRemainsInChild() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.returned(List.of(),List.of());s.advance();s.returned(List.of(a),List.of());
            s.recover(a);s.assertPool("a310","round-23882",s.child);
        }
    }

    @Test void nonTerminalDefeatAlsoRetainsTheFirstLoss() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.returned(false,s.battle,List.of(),List.of(a));s.advance();
            s.returned(List.of(),List.of());s.recover(a);
            s.assertPool("a310","round-2025",s.first);
        }
    }
    @Test void replayAcrossHandoffCannotPerformNativeRecoveryTwice() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.returned(List.of(a),List.of());
            s.service.inNativeEncounter(s.battle,"",()->s.service.captureShips(List.of(a),items->{
                s.callbacks.incrementAndGet();s.p.host.world.ships.addAll(items);
            },s.first));
            s.advance();s.returned(List.of(a),List.of());s.recover(a);
            assertEquals(1,s.callbacks.get());s.assertPool("a310","round-2025",s.first);
        }
    }
    @Test void missingProofLeavesAnUnrelatedCandidateOutOfEscrowToo() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");var b=enemy("a312");
            s.p.host.world.snapshot.addAll(List.of(a,b));
            var disabled=new ArrayList<FleetMemberAPI>();
            s.returned(List.of(a),List.of());s.advance();s.returned(List.of(),disabled);
            assertThrows(IllegalStateException.class,()->s.recover(a,b));
            assertTrue(pools(s.p.host).isEmpty());assertEquals(0,s.callbacks.get());
            // Enrich this same native result. A distinct result at this point
            // legitimately opens another solo round after the guests have left.
            disabled.add(b);
            s.capture.invoke(s.bridge,s.dialog,s.lastResult);
            s.recover(a,b);
            s.assertPool("a310","round-2025",s.first);
            s.assertPool("a312","round-23882",s.child);
        }
    }
    @Test void conflictingHostileIdCannotOverrideLocalProvenance() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.returned(List.of(a),List.of());s.advance();s.returned(List.of(),List.of());
            s.service.noteEnemyLoss(s.battle,"round-23882","a310");
            assertThrows(IllegalStateException.class,()->s.recover(a));
            assertTrue(pools(s.p.host).isEmpty());assertEquals(0,s.callbacks.get());
        }
    }
    @Test void staleReturnCannotCreateFriendlyProofForAnotherEncounter() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.returned(true,Coop274RecoverySettlementTest.battle(),List.of(a),List.of());s.advance();
            s.returned(List.of(),List.of());
            assertThrows(IllegalStateException.class,()->s.recover(a));
            assertTrue(pools(s.p.host).isEmpty());assertEquals(0,s.callbacks.get());
        }
    }
    @Test void ownerEvidenceDoesNotGrantAnUnrelatedRemoteLoss() throws Exception {
        try(var s=new Scene()){
            var a=enemy("a310");s.p.host.world.snapshot.add(a);
            s.service.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(s.p.a.id(),"foreign"));
            s.returned(List.of(a),List.of());s.advance();s.returned(List.of(),List.of());
            assertThrows(IllegalStateException.class,()->s.recover(a));
            assertTrue(pools(s.p.host).isEmpty());assertEquals(0,s.callbacks.get());
        }
    }
}
