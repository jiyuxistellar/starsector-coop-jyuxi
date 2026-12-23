package coop.career;

import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.save.CoopGuestSnapshotStore;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.campaign.intel.agents.CovertActionIntel;
import exerelin.campaign.intel.agents.LowerRelations;
import exerelin.campaign.intel.agents.RaiseRelations;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.career.NexAgentAutomationFlowTest.installCooldown;
import static coop.career.NexAgentCovertActionsTest.resolve;
import static coop.career.NexAgentCovertActionsTest.start;
import static coop.career.NexAgentLifecycleTest.card;
import static coop.career.NexAgentLifecycleTest.hire;
import static coop.career.NexAgentLifecycleTest.pending;
import static coop.career.NexAgentLifecycleTest.quote;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class NexAgentDiplomacyRecoveryTest {
    @Test void bothDiplomaticDirectionsRepeatTwiceAndAnOfflineOwnerReceivesTheOriginalResult() throws Exception {
        try (var f = new NexAgentOfflineFixture()) {
            var firstPort = f.world.port("raise-port", Factions.TRITACHYON, true);
            var secondPort = f.world.port("lower-port", Factions.DIKTAT, 4, true, f.world.system("lower-system"));
            var raised = installCooldown(f, firstPort.getFaction());
            var lowered = installCooldown(f, secondPort.getFaction());
            CareerBoard.table(f.world.save, "commissions").clear();
            f.assign("A", firstPort);
            f.assign("B", secondPort);
            f.credits("A", 500_000);
            f.credits("B", 400_000);
            var a = hire(f, "A");
            var b = hire(f, "B");
            var aStanding = new NexAgentAutomationFlowTest.PrivateRelations(f, "A", raised, -.6f);
            var bStanding = new NexAgentAutomationFlowTest.PrivateRelations(f, "B", lowered, .6f);
            var orders = new HashSet<String>();
            aStanding.publish();
            bStanding.publish();
            assertEquals(60_000, start(f, "A", label -> label.equals("提高与" + raised.getDisplayName() + "的关系")));
            assertEquals(60_000, start(f, "B", label -> label.equals("降低与" + lowered.getDisplayName() + "的关系")));
            settle(f, aStanding, finish(f, "A", assertInstanceOf(RaiseRelations.class, a.active())), true, orders);
            settle(f, bStanding, finish(f, "B", assertInstanceOf(LowerRelations.class, b.active())), false, orders);

            for (var actor : new String[]{"A", "B"}) {
                NexSpecialForcesNavigationTest.publishProfile(actor, f.credits(actor));
                assertEquals("已开启本人特工自动外交", f.roster.execute(actor, card(f, actor, "REPEAT_DIPLOMACY"), "REPEAT_DIPLOMACY"));
            }
            f.roster.advance();
            assertTrue(f.world.book.pending("A").isEmpty());
            assertTrue(f.world.book.pending("B").isEmpty());

            expireCooldown(f);
            payRepeat(f, "A", orders);
            payRepeat(f, "B", orders);
            var firstRepeat = assertInstanceOf(RaiseRelations.class, a.active());
            f.disconnect("A");
            f.reload();
            var deferred = finish(f, "A", firstRepeat);
            settle(f, bStanding, finish(f, "B", assertInstanceOf(LowerRelations.class, b.active())), false, orders);

            expireCooldown(f);
            assertEquals(List.of(deferred), f.world.book.pending("A"));
            payRepeat(f, "B", orders);
            settle(f, bStanding, finish(f, "B", assertInstanceOf(LowerRelations.class, b.active())), false, orders);
            f.present("A");
            settle(f, aStanding, deferred, true, orders);
            f.world.time += 3;
            f.roster.advance();
            f.roster.advance();
            payRepeat(f, "A", orders);
            settle(f, aStanding, finish(f, "A", assertInstanceOf(RaiseRelations.class, a.active())), true, orders);
            assertEquals(6, orders.size());
            assertEquals(312_000, f.credits("A"));
            assertEquals(212_000, f.credits("B"));
            assertEquals(0, f.world.sector.getPlayerFaction().getRelationship(raised.getId()));
            assertEquals(0, f.world.sector.getPlayerFaction().getRelationship(lowered.getId()));
            assertTrue(f.world.book.pending("A").isEmpty());
            assertTrue(f.world.book.pending("B").isEmpty());
        } finally { CoopGuestSnapshotStore.clear(); }
    }

    @Test void aStartedOrderSettlesForItsOriginalEmployerAndPaidRepeatRefundsAfterChangingCommission() throws Exception {
        try (var f = new NexAgentOfflineFixture()) {
            var port = f.world.port("commission-target", Factions.TRITACHYON, true);
            var target = installCooldown(f, port.getFaction());
            var commissions = CareerBoard.table(f.world.save, "commissions");
            commissions.remove("A");
            f.assign("A", port);
            f.assign("B", f.world.port("other-port", Factions.PIRATES, 4, true, f.world.system("other-system")));
            f.credits("A", 400_000);
            var a = hire(f, "A");
            var privateStanding = new NexAgentAutomationFlowTest.PrivateRelations(f, "A", target, -.4f);
            privateStanding.publish();
            assertEquals(60_000, start(f, "A", label -> label.equals("提高与" + target.getDisplayName() + "的关系")));
            var initial = assertInstanceOf(RaiseRelations.class, a.active());
            var orders = new HashSet<String>();
            settle(f, privateStanding, finish(f, "A", initial), true, orders);
            NexSpecialForcesNavigationTest.publishProfile("A", f.credits("A"));
            assertEquals("已开启本人特工自动外交", f.roster.execute("A", card(f, "A", "REPEAT_DIPLOMACY"), "REPEAT_DIPLOMACY"));
            expireCooldown(f);
            var fee = pending(f, "A", "agent.fee.");
            f.disconnect("A");
            commissions.put("A", json(Map.of("faction", Factions.HEGEMONY)));
            f.reload();
            f.acknowledge("A", fee);
            f.roster.advance();
            f.roster.advance();
            assertNull(a.active());
            var refund = pending(f, "A", "agent.refund.");
            assertEquals(fee.id().replace("agent.fee.", "agent.refund."), refund.id());
            f.present("A");
            f.acknowledge("A", refund);
            assertEquals("APPLIED", f.apply("A", refund));
            expireCooldown(f);
            assertTrue(f.world.book.pending("A").isEmpty());
            assertEquals(332_000, f.credits("A"));

            commissions.remove("A");
            privateStanding.publish();
            assertEquals(60_000, start(f, "A", label -> label.equals("降低与" + target.getDisplayName() + "的关系")));
            var active = assertInstanceOf(LowerRelations.class, a.active());
            f.disconnect("A");
            commissions.put("A", json(Map.of("faction", Factions.DIKTAT)));
            f.reload();
            var deferred = finish(f, "A", active);
            expireCooldown(f);
            assertEquals(List.of(deferred), f.world.book.pending("A"));
            f.present("A");
            settle(f, privateStanding, deferred, false, orders);
            expireCooldown(f);
            assertTrue(f.world.book.pending("A").isEmpty());
            assertEquals(0, target.getRelationship(Factions.DIKTAT));
            assertEquals(272_000, f.credits("A"));
        } finally { CoopGuestSnapshotStore.clear(); }
    }

    @Test void twoMarketsOfOneFactionCannotRunOpposingPaidOrdersAtTheSameTime() throws Exception {
        try (var f = new NexAgentOfflineFixture()) {
            var firstPort = f.world.port("first-port", Factions.TRITACHYON, true);
            var secondPort = f.world.port("second-port", Factions.TRITACHYON, 4, true, f.world.system("second-system"));
            var target = installCooldown(f, firstPort.getFaction());
            CareerBoard.table(f.world.save, "commissions").clear();
            f.assign("A", firstPort);
            f.assign("B", secondPort);
            var a = hire(f, "A");
            var b = hire(f, "B");
            quote(f, "A", label -> label.equals("提高与" + target.getDisplayName() + "的关系"));
            quote(f, "B", label -> label.equals("降低与" + target.getDisplayName() + "的关系"));
            f.acknowledge("A", pending(f, "A", "agent.fee."));
            f.acknowledge("B", pending(f, "B", "agent.fee."));
            f.roster.advance();
            assertInstanceOf(RaiseRelations.class, a.active());
            assertNull(b.active());
            f.roster.advance();
            var refund = pending(f, "B", "agent.refund.");
            f.acknowledge("B", refund);
            f.roster.advance();
            assertEquals(32_000, f.credits("A"));
            assertEquals(92_000, f.credits("B"));
            assertTrue(f.world.book.pending("A").isEmpty());
            assertTrue(f.world.book.pending("B").isEmpty());
        }
    }

    private static void expireCooldown(NexAgentOfflineFixture f) {
        f.world.time += RaiseRelations.MODIFY_RELATIONS_COOLDOWN + 10;
        f.roster.advance();
        f.roster.advance();
    }

    private static void payRepeat(NexAgentOfflineFixture f, String actor, Set<String> orders) {
        var fee = pending(f, actor, "agent.fee.");
        assertEquals(-60_000, fee.quantity());
        assertFalse(orders.contains(fee.id().substring("agent.fee.".length())));
        f.acknowledge(actor, fee);
        f.roster.advance();
    }

    private static CareerTransfers.Effect finish(NexAgentOfflineFixture f, String actor, CovertActionIntel action) {
        assertEquals(CovertActionResult.SUCCESS, resolve(action, true));
        f.roster.advance();
        return pending(f, actor, "agent.standing.");
    }

    private static void settle(NexAgentOfflineFixture f, NexAgentAutomationFlowTest.PrivateRelations standing,
                               CareerTransfers.Effect effect, boolean raises, Set<String> orders) {
        float before = standing.value.get();
        assertTrue(orders.add(AgentStandingReceipt.Terms.read(effect.payload()).order()));
        standing.receive(effect);
        assertTrue(raises ? standing.value.get() > before : standing.value.get() < before);
        assertEquals("APPLIED", f.world.book.status(effect.id()));
    }
}
