package coop.career;

import coop.combat.CoopBattleResult;
import coop.fleet.CoopFleetSnapshot;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatBattleProofTest {
    private final Map<String, Object> save = new HashMap<>();
    private final NativeDiktatHandoverLedger.Offer transfer = new NativeDiktatHandoverLedger.Offer(
            "handover", "A", "original-patrol", "captain", "original-ziggurat",
            NativeDiktatHandoverLedger.Choice.DIRECT);

    @Test
    void oldPatrolLossBeforeHandoverCannotProveDestructionOfTheSurrenderedShip() {
        round("before-transfer", "host", Set.of("another-ship"));
        returnFrom("before-transfer", "host");
        assertFalse(NativeDiktatBattleProof.destroyed(save, "host", transfer));
    }

    @Test
    void hostAuthorityCanProveTheOriginalHullOnlyAfterTheWinningReturn() {
        round("host-round", "host", Set.of("original-ziggurat", "another-ship"));
        assertFalse(NativeDiktatBattleProof.destroyed(save, "host", transfer));
        returnFrom("host-round", "host");
        var evidence = NativeDiktatBattleProof.defeat(save, "host", transfer);
        assertNotNull(evidence);
        assertEquals(new NativeDiktatBattleProof.Defeat("host-round", "host", Set.of("original-ziggurat", "another-ship")), evidence);
        assertEquals(evidence, NativeDiktatBattleProof.Defeat.read(evidence.wire()));
    }

    @Test
    void anotherGuestsTacticalOutcomeRequiresTheRoomsFinalWinningRecord() {
        round("guest-round", "B", Set.of("original-ziggurat"));
        returnFrom("guest-round", "B");
        assertFalse(NativeDiktatBattleProof.destroyed(save, "host", transfer));
        save.put("coop.delegatedBattleJournal.v1", Map.of("guest-round:phase", "CLOSED",
                "guest-round:settlement", "READY", "guest-round:outcome", "WIN",
                "guest-round:targetDefeated", transfer.patrol()));
        assertTrue(NativeDiktatBattleProof.destroyed(save, "host", transfer));
    }

    @Test
    void survivingPatrolRequiresTheCommittedAuthorityExactMembersAndSealedLosses() {
        String round = "guest-damage";
        CoopEncounterRounds.seal(save,round,"","B","B",Set.of("B","C"),Set.of(transfer.patrol()));
        CoopEncounterRounds.confirmCasualties(save,round,"B",transfer.patrol(),16,Set.of("escort"));
        var member = new CoopFleetSnapshot.Member(transfer.member(),"ziggurat","ziggurat_Standard","Ziggurat","",.43f,.61f);
        var fleet = new CoopBattleResult.SurvivingFleet(transfer.patrol(),List.of(member),true);
        var result = new CoopBattleResult(round,"B","WIN",1,List.of(),List.of(fleet));
        assertNull(NativeDiktatBattleProof.surviving(save,"host",transfer,result));
        save.put("coop.delegatedBattleJournal.v1",Map.of(round + ":phase","CLOSED",
                round + ":settlement","READY",round + ":outcome","WIN"));
        assertNull(NativeDiktatBattleProof.surviving(save,"host",transfer,result));
        CoopEncounterRounds.settleCasualtyReturn(save,round,"B",transfer.patrol());
        var damage = NativeDiktatBattleProof.surviving(save,"host",transfer,result);
        assertEquals(new NativeDiktatBattleProof.Damage(round,"B",Set.of("escort"),
                Map.of(transfer.member(),new NativeDiktatBattleProof.Injury(.61f,.43f))),damage);
        assertEquals(damage,NativeDiktatBattleProof.Damage.read(damage.wire()));
        assertNull(NativeDiktatBattleProof.surviving(save,"host",transfer,
                new CoopBattleResult(round,"C","WIN",1,List.of(),List.of(fleet))));
        assertNull(NativeDiktatBattleProof.surviving(save,"host",transfer,
                new CoopBattleResult(round,"B","WIN",1,List.of(),List.of(new CoopBattleResult.SurvivingFleet(
                        transfer.patrol(),List.of(member),false)))));
        assertTrue(NativeDiktatBattleProof.retainDamage(save,transfer,damage));
        assertEquals(damage,NativeDiktatBattleProof.pendingDamage(new HashMap<>(save),transfer));
        assertFalse(NativeDiktatBattleProof.acknowledgeDamage(save,transfer,new NativeDiktatBattleProof.Damage(
                round,"B",Set.of("escort"),Map.of(transfer.member(),new NativeDiktatBattleProof.Injury(.71f,.43f)))));
        assertTrue(NativeDiktatBattleProof.acknowledgeDamage(save,transfer,damage));
        assertTrue(NativeDiktatBattleProof.retainDamage(save,transfer,damage));
        assertNull(NativeDiktatBattleProof.pendingDamage(save,transfer));
    }

    @Test
    void nativeDefeatSurvivesReloadAndDoesNotAllowConflictingLateSurvivors() {
        var win = new NativeDiktatBattleProof.Defeat("native", "host", Set.of(transfer.member(), "escort"));
        assertTrue(NativeDiktatBattleProof.retainNativeDefeat(save, transfer, win));
        var restored = new HashMap<>(save);
        assertEquals(win, NativeDiktatBattleProof.defeat(restored, "host", transfer));
        assertNull(NativeDiktatBattleProof.defeat(restored, "another-host", transfer));
        assertTrue(NativeDiktatBattleProof.retainNativeDefeat(restored, transfer, win));
        assertFalse(NativeDiktatBattleProof.retainNativeDefeat(restored, transfer,
                new NativeDiktatBattleProof.Defeat("late", "host", Set.of(transfer.member()))));
        assertFalse(NativeDiktatBattleProof.retainDamage(restored, transfer, new NativeDiktatBattleProof.Damage(
                "native", "host", Set.of(), Map.of(transfer.member(), new NativeDiktatBattleProof.Injury(1, .6f)))));
        assertNull(NativeDiktatBattleProof.pendingDamage(restored, transfer));
    }

    @Test
    void lastEscortLossRequiresAcknowledgingTheSurrenderedShipInAnEarlierRound() {
        var finalLoss = new NativeDiktatBattleProof.Defeat("second", "host", Set.of("escort"));
        assertFalse(NativeDiktatBattleProof.retainNativeDefeat(save, transfer, finalLoss));
        var first = new NativeDiktatBattleProof.Damage("first", "host", Set.of(transfer.member()),
                Map.of("escort", new NativeDiktatBattleProof.Injury(.5f, .4f)));
        assertTrue(NativeDiktatBattleProof.retainDamage(save, transfer, first));
        assertFalse(NativeDiktatBattleProof.retainNativeDefeat(save, transfer, finalLoss));
        assertTrue(NativeDiktatBattleProof.acknowledgeDamage(save, transfer, first));
        assertFalse(NativeDiktatBattleProof.retainNativeDefeat(save, transfer,
                new NativeDiktatBattleProof.Defeat("first", "host", Set.of("escort"))));
        assertTrue(NativeDiktatBattleProof.retainNativeDefeat(save, transfer, finalLoss));
        assertTrue(NativeDiktatBattleProof.retainDamage(save, transfer, first));
        assertNull(NativeDiktatBattleProof.pendingDamage(save, transfer));
    }

    private void round(String id, String authority, Set<String> members) {
        CoopEncounterRounds.seal(save, id, "", authority, authority, Set.of(authority, "C"), Set.of(transfer.patrol()));
        CoopEncounterRounds.confirmCasualties(save, id, authority, transfer.patrol(), 15, members);
        CoopEncounterRounds.confirmDefeat(save, id, authority, transfer.patrol(), 15);
    }

    private void returnFrom(String id, String authority) {
        CoopEncounterRounds.settleCasualtyReturn(save, id, authority, transfer.patrol());
        CoopEncounterRounds.settleDefeatReturn(save, id, authority, transfer.patrol());
    }
}
