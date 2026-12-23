package coop.career;

import org.junit.jupiter.api.Test;
import java.util.HashMap;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatEncounterTest {
    private NativeDiktatEncounter.Orders orders(java.util.Map<String,Object> save, String token) {
        var transfer = new NativeDiktatHandoverLedger.Offer(token, "owner", "patrol", "commander", "ziggurat",
                NativeDiktatHandoverLedger.Choice.DIRECT);
        return new NativeDiktatEncounter.Orders(save, NativeDiktatHandoverLedger.Escrow.capture(transfer, "condition"));
    }

    @Test void acceptedBaselineBelongsToOneTransferAuthorityAndRoundAcrossReload() {
        var save = new HashMap<String,Object>();
        var journal = orders(save, "transfer-1");
        var first = journal.request("encounter", "round1", "guest-a");
        var state = new NativeDiktatPatrolState("askonia", 11, 22, Set.of("escort"), null);
        assertNull(journal.request("encounter", "round1", "guest-b"));
        assertNull(journal.request("encounter", "round2", "guest-a"));
        assertTrue(journal.accept(first, state));
        assertFalse(journal.accept(first, new NativeDiktatPatrolState("askonia", 55, 22, Set.of("escort"), null)));
        var restored = orders(new HashMap<>(save), "transfer-1");
        assertEquals(state, restored.baseline(first));
        assertNull(orders(save, "transfer-2").baseline(first));
        restored.close("another");
        assertEquals(first, restored.current());
        restored.close("encounter");
        assertFalse(restored.accept(first, state));
        assertNull(restored.baseline(first));
        assertNull(restored.request("encounter", "round2", "guest-a"));
        assertTrue(restored.acknowledgeClose(first.close()));
        assertNull(restored.request("encounter", "round1", "guest-a"));
        var pursuit = restored.request("encounter", "round2", "guest-a");
        assertTrue(pursuit.revision() > first.revision());
        assertFalse(restored.acknowledgeClose(first.close()));
        assertNull(restored.baseline(pursuit));
        assertTrue(restored.accept(pursuit, state));
    }

    @Test void originalOrderVersionIsStableAcrossColdOnlyForSameNativeReceipt() {
        var save=new HashMap<String,Object>();
        var journal=orders(save,"grant");
        var order=journal.request("enc","round","A");
        var ship=new NativeDiktatPatrolState.Ship("wolf",.8f,.6f,10f,0);
        assertTrue(journal.accept(order,new NativeDiktatPatrolState("loc",1,2,Set.of("id"),null,java.util.Map.of("id",ship))));
        String expected=journal.delegatedVersion("enc","round","A");
        assertFalse(expected.isBlank());
        var reloaded=new HashMap<>(save);
        var saved=orders(reloaded,"grant");
        assertEquals(expected,saved.delegatedVersion("enc","round","A"));
        assertEquals("",saved.delegatedVersion("enc","round","B"));
        assertEquals("",saved.delegatedVersion("enc2","round","A"));
        assertEquals("",orders(reloaded,"unrelated").delegatedVersion("enc","round","A"));
        assertNotNull(saved.pursue(order,"next"));
        assertEquals("",saved.delegatedVersion("enc","round","A"));
        assertEquals("",saved.delegatedVersion("enc","next","A"));
        journal.close("enc");
        assertEquals("",journal.delegatedVersion("enc","round","A"));
    }

    @Test void finalResultRequiresAllFrozenIdsExactConditionAndTheMatchingNativeReceipt() {
        var ship = new NativeDiktatPatrolState.Ship("ziggurat", .8f, .7f, 50, 0);
        var state = new NativeDiktatPatrolState("askonia", 0, 0, Set.of("a", "b"), null,
                java.util.Map.of("a", ship, "b", ship));
        var injury = new NativeDiktatBattleProof.Injury(.45f, .3f);
        var receipt = new NativeDiktatBattleProof.Damage("r", "pilot", Set.of("b"), java.util.Map.of("a",injury));
        var row = new coop.fleet.CoopFleetSnapshot.Member("a","ziggurat","", "", "", .3f,.45f);
        var roster = new coop.combat.CoopBattleResult.SurvivingFleet("target", java.util.List.of(row),true);
        var result = new coop.combat.CoopBattleResult("r","pilot","LOSS", 1,java.util.List.of(),java.util.List.of(roster));
        assertTrue(NativeDiktatBattleProof.matchesRoundRoster(result,"target",state,receipt));
        assertFalse(NativeDiktatBattleProof.matchesRoundRoster(result,"target",state,null));
        for (var bad : java.util.List.of(
                new NativeDiktatBattleProof.Damage("r","pilot",Set.of(),java.util.Map.of("a",injury)),
                new NativeDiktatBattleProof.Damage("r","pilot",Set.of("b"),java.util.Map.of("a",new NativeDiktatBattleProof.Injury(.45f,.35f))),
                new NativeDiktatBattleProof.Damage("another","pilot",Set.of("b"),java.util.Map.of("a",injury)),
                new NativeDiktatBattleProof.Damage("r","bystander",Set.of("b"),java.util.Map.of("a",injury)))) {
            assertFalse(NativeDiktatBattleProof.matchesRoundRoster(result,"target",state,bad));
        }
        var raw = coop.compat.CoopNexCommandLedger.json(receipt.wire());
        var message = coop.net.CoopMessages.battleResult("sid",1,1,"r","pilot","LOSS",1,result.encodeBody(),"",raw);
        var fields = coop.net.CoopMessages.payload(message);
        assertEquals(raw, fields.requiredString("patrolReceiptV1"));
        assertEquals(result, coop.combat.CoopBattleResult.decode("r","pilot","LOSS",1,fields.requiredString("body")));
        assertFalse(coop.net.CoopMessages.payload(coop.net.CoopMessages.battleResult("sid",1,1,"r","pilot","LOSS",1,""))
                .raw().containsKey("patrolReceiptV1"));
    }

    @Test void staleFreezeReleaseAndChangedAuthorityCannotReplaceAnOwnerHold() {
        var order = new NativeDiktatEncounter.Order(4,"enc","round","a",false);
        var other = new NativeDiktatEncounter.Order(4,"enc","round","b",true);
        var next = new NativeDiktatEncounter.Order(5,"enc","pursuit","a",false);
        assertFalse(other.follows(order));
        assertTrue(order.close().follows(order));
        assertFalse(order.follows(order.close()));
        assertFalse(next.follows(order));
        assertTrue(next.follows(order.close()));
        assertFalse(order.close().follows(next));
    }
}
