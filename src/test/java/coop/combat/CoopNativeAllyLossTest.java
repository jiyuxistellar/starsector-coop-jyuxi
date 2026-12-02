package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import coop.career.CoopEncounterRounds;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeAllyLossTest {
    @Test
    void onlySealedOriginalAuthorityCanApplyAnExactAllyLossAndNativeCrewReadback() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var fleet = new FleetFixture();
            var baseline = fleet.state();
            var hooks = new AllyHooks(rig, fleet, baseline);
            String round = rig.invite();
            rig.active(round);
            CoopEncounterRounds.seal(rig.saved, round, "", rig.a.id(), rig.a.id(),
                    Set.of(rig.a.id(), rig.b.id()), Set.of("npc"));
            var begin = CoopMessages.battleBegin(rig.h.session.sessionId(), rig.a.net.nextSeq(), rig.now.get(),
                    round, rig.a.id(), "location", "enemy", "npc", CoopMessages.BattleKind.PLAYER).withSenderId(rig.a.id());
            rig.h.co.presence(begin);
            rig.a.co.reportNativeAlly(round, "stock-ally", "0".repeat(64));
            rig.deliver(rig.a, rig.h);
            assertFalse(hooks.bound);
            rig.a.co.reportNativeAlly(round, "stock-ally", baseline.fingerprint());
            rig.h.co.handle(from(rig.a.net.wire.get(0).m(), rig.c.id()));
            assertFalse(hooks.bound);
            rig.deliver(rig.a, rig.h);
            assertTrue(hooks.bound);

            var survivors = new CoopNativeAllyLoss.Fleet(Map.of("ally-survivor",
                    new CoopNativeAllyLoss.Ship(0.49f, 0.75f, 7.4f, 1.0f)), 46, 15);
            var outcome = new CoopNativeAllyLoss.Outcome(survivors, Set.of("ally-lost"));
            assertEquals(outcome, CoopNativeAllyLoss.Outcome.parse(outcome.wire()));
            rig.a.co.reportNativeAllyOutcome(round, "stock-ally", outcome);
            var wire = rig.a.net.wire.get(0).m();
            rig.h.co.handle(from(wire, rig.b.id()));
            rig.deliver(rig.a, rig.h);
            assertEquals(baseline, fleet.state());
            rig.action(round, rig.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(round);
            rig.action(round, rig.b, CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(round, rig.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);

            assertEquals(survivors, fleet.state());
            assertEquals(List.of(fleet.survivor), fleet.members, "the host retains the actual surviving native ship");
            assertEquals(1, fleet.removed);
            assertEquals(1, hooks.applied);
            rig.h.co.handle(wire.withSenderId(rig.a.id()));
            assertEquals(1, hooks.applied, "same receipt cannot remove the ship or personnel a second time");
            assertEquals(Set.of("npc"), CoopEncounterRounds.get(rig.saved, round).targets());
            assertNull(CoopEncounterRounds.casualties(rig.saved, round, "stock-ally"));
            assertNull(CoopEncounterRounds.defeat(rig.saved, round, "stock-ally"));
        }
    }

    @Test
    void originalAuthorityCanTeardownOnlyAnEntireStockAllyRosterOnceAfterSealedReturn() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var fleet = new FleetFixture();
            var original = fleet.state();
            var hooks = new AllyHooks(rig, fleet, original);
            String round = rig.invite();
            rig.active(round);
            CoopEncounterRounds.seal(rig.saved, round, "", rig.a.id(), rig.a.id(),
                    Set.of(rig.a.id(), rig.b.id()), Set.of("npc"));
            var begin = CoopMessages.battleBegin(rig.h.session.sessionId(), rig.a.net.nextSeq(), rig.now.get(),
                    round, rig.a.id(), "location", "enemy", "npc", CoopMessages.BattleKind.PLAYER).withSenderId(rig.a.id());
            rig.h.co.presence(begin);
            rig.a.co.reportNativeAlly(round, "stock-ally", original.fingerprint());
            rig.deliver(rig.a, rig.h);
            var none = new CoopNativeAllyLoss.Fleet(Map.of(), 17, 3);
            var full = new CoopNativeAllyLoss.Outcome(none, original.members().keySet());
            assertEquals(full, CoopNativeAllyLoss.Outcome.parse(full.wire()));
            assertFalse(new CoopNativeAllyLoss.Outcome(none, Set.of("ally-survivor")).agreesWith(original));
            assertThrows(IllegalArgumentException.class, () -> new CoopNativeAllyLoss.Outcome(none, Set.of()));
            rig.a.co.reportNativeAllyOutcome(round, "stock-ally", full);
            var report = rig.a.net.wire.get(0).m();
            rig.h.co.handle(from(report, rig.c.id()));
            rig.deliver(rig.a, rig.h);
            assertEquals(original, fleet.state());
            assertEquals(0, fleet.despawns);
            rig.action(round, rig.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(round);
            rig.action(round, rig.b, CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(round, rig.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);

            assertEquals(none, fleet.state());
            assertEquals(2, fleet.removed);
            assertEquals(1, fleet.despawns);
            assertTrue(fleet.api.isDespawning());
            rig.h.co.handle(from(report, rig.a.id()));
            assertEquals(1, fleet.despawns);
            assertEquals(1, hooks.applied);
            assertNull(CoopEncounterRounds.defeat(rig.saved, round, "stock-ally"));
        }
    }

    @Test
    void nativeDespawnVetoRemainsUnacknowledgedWithoutReplayingNativeListeners() {
        var fleet = new FleetFixture();
        var original = fleet.state();
        var full = new CoopNativeAllyLoss.Outcome(new CoopNativeAllyLoss.Fleet(Map.of(), 17, 3), original.members().keySet());
        var terminal = new CoopNativeAllyLoss.TerminalDespawn();
        fleet.abortDespawn = true;
        assertFalse(terminal.apply(fleet.api, original, full));
        assertEquals(original, fleet.state());
        assertEquals(0, fleet.despawns);

        fleet.abortDespawn = false;
        fleet.vetoDuringDespawn = true;
        assertFalse(terminal.apply(fleet.api, original, full));
        assertFalse(terminal.apply(fleet.api, original, full));
        assertEquals(1, fleet.despawns);
        assertFalse(fleet.api.isDespawning());
    }

    private static CoopMessages.Message from(CoopMessages.Message message, String sender) {
        return new CoopMessages.Message(message.type(), message.sessionId(), message.seq(), message.sentAtMillis(),
                message.payloadJson(), sender);
    }

    @Test
    void unrelatedHostStateOrPeopleAddedByAReportIsRejectedBeforeAnyWrite() {
        var fleet = new FleetFixture();
        var before = fleet.state();
        var survivor = new CoopNativeAllyLoss.Ship(0.48f, 0.71f, 10.1f, 1f);
        var forbidden = new CoopNativeAllyLoss.Outcome(new CoopNativeAllyLoss.Fleet(
                Map.of("ally-survivor", survivor), 46, 15), Set.of("ally-lost"));
        assertFalse(CoopNativeAllyLoss.reconcile(fleet.api, before, forbidden));
        assertEquals(before, fleet.state());

        fleet.survivor.getRepairTracker().setCR(0.2f);
        var changed = fleet.state();
        var lawful = new CoopNativeAllyLoss.Outcome(new CoopNativeAllyLoss.Fleet(
                Map.of("ally-survivor", new CoopNativeAllyLoss.Ship(0.48f, 0.71f, 10f, 1f)), 46, 15), Set.of("ally-lost"));
        assertFalse(CoopNativeAllyLoss.reconcile(fleet.api, before, lawful));
        assertEquals(changed, fleet.state());
        assertEquals(0, fleet.removed);
    }

    private static final class AllyHooks extends CoopDelegatedBattleCoordinatorTest.End {
        final FleetFixture fleet;
        final CoopNativeAllyLoss.Fleet original;
        boolean bound;
        int applied;
        final CoopNativeAllyLoss.TerminalDespawn terminal = new CoopNativeAllyLoss.TerminalDespawn();

        AllyHooks(CoopDelegatedBattleCoordinatorTest.Rig rig, FleetFixture fleet, CoopNativeAllyLoss.Fleet original) {
            this.fleet = fleet;
            this.original = original;
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net, rig.h.session, rig.now::get, this);
        }

        @Override public boolean holdNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id, String baseline) {
            bound = id.equals("stock-ally") && original.fingerprint().equals(baseline);
            return bound;
        }

        @Override public boolean applyNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id,
                                                 CoopNativeAllyLoss.Outcome outcome) {
            if (!bound || !id.equals("stock-ally")) return false;
            boolean done = outcome.destroyed() ? terminal.apply(fleet.api, original, outcome)
                    : CoopNativeAllyLoss.reconcile(fleet.api, original, outcome);
            if (!done) return false;
            applied++;
            return true;
        }
    }

    private static final class FleetFixture {
        int remainingCrew = 57;
        int remainingMarines = 21;
        int removed;
        int despawns;
        boolean despawning;
        boolean abortDespawn;
        boolean vetoDuringDespawn;
        final FleetMemberAPI survivor = member("ally-survivor");
        final List<FleetMemberAPI> members = new ArrayList<>(List.of(survivor, member("ally-lost")));
        final CampaignFleetAPI api;

        FleetFixture() {
            var cargo = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> remainingCrew;
                case "getMarines" -> remainingMarines;
                case "removeItems" -> { remainingCrew -= ((Float) args[2]).intValue(); yield true; }
                case "removeMarines" -> { remainingMarines -= (int) args[0]; yield null; }
                default -> null;
            });
            var data = api(FleetDataAPI.class, (method, args) -> method.equals("getMembersListCopy") ? List.copyOf(members) : null);
            api = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                case "isAlive" -> true;
                case "isDespawning" -> despawning;
                case "getAbortDespawn" -> abortDespawn;
                case "despawn" -> {
                    assertEquals(FleetDespawnReason.DESTROYED_BY_BATTLE, args[0]);
                    assertNull(args[1]);
                    assertTrue(members.isEmpty());
                    despawns++;
                    despawning = !vetoDuringDespawn;
                    yield null;
                }
                case "removeFleetMemberWithDestructionFlash" -> { if (members.remove(args[0])) removed++; yield null; }
                default -> null;
            });
        }

        CoopNativeAllyLoss.Fleet state() { return CoopNativeAllyLoss.read(api, FleetMemberAPI::getId); }

        private static FleetMemberAPI member(String id) {
            float[] state = {0.7f, 1f, 10f, 3f};
            var repair = api(RepairTrackerAPI.class, (method, args) -> switch (method) {
                case "getCR" -> state[0];
                case "setCR" -> { state[0] = (float) args[0]; yield null; }
                default -> null;
            });
            var status = api(FleetMemberStatusAPI.class, (method, args) -> switch (method) {
                case "getHullFraction" -> state[1];
                case "setHullFraction" -> { state[1] = (float) args[0]; yield null; }
                default -> null;
            });
            var personnel = api(CrewCompositionAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> state[2];
                case "setCrew" -> { state[2] = (float) args[0]; yield null; }
                case "getMarines" -> state[3];
                case "setMarines" -> { state[3] = (float) args[0]; yield null; }
                default -> null;
            });
            return api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getCrewComposition" -> personnel;
                case "getStatus" -> status;
                case "getRepairTracker" -> repair;
                default -> null;
            });
        }
    }
}
