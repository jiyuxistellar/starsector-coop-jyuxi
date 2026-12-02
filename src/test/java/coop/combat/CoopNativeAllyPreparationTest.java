package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.campaign.fleet.CrewComposition;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeAllyPreparationTest {
    private static final String ALLY = "actual-ally";
    private static final CoopNativeAllyLoss.Fleet BASELINE = new CoopNativeAllyLoss.Fleet(
            Map.of("host-member", new CoopNativeAllyLoss.Ship(0.429834f, 0.713406f, 21.25f, 4.125f)), 57, 7);

    @Test
    void onlyStartingAuthorityLeaseGetsTheOriginalHostFleetAndAReplayDoesNotReadItTwice() throws org.json.JSONException {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var reads = new AtomicInteger();
            var host = new CoopDelegatedBattleCoordinatorTest.End() {
                @Override public CoopNativeAllyLoss.Fleet prepareNativeAlly(
                        CoopDelegatedBattleCoordinator.Binding binding, String id) {
                    assertEquals(ALLY, id);
                    assertEquals(rig.a.id(), binding.authority());
                    reads.incrementAndGet();
                    return BASELINE;
                }
            };
            var received = new AtomicReference<CoopNativeAllyLoss.Fleet>();
            var guest = new CoopDelegatedBattleCoordinatorTest.End() {
                @Override public void activate(CoopDelegatedBattleCoordinator.Binding binding) {
                    rig.a.binding = binding;
                }
                @Override public void nativeAllyPrepared(
                        CoopDelegatedBattleCoordinator.Binding binding, String id, CoopNativeAllyLoss.Fleet baseline) {
                    assertEquals(ALLY, id);
                    received.set(baseline);
                }
            };
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net, rig.h.session, rig.now::get, host);
            rig.a.co = new CoopDelegatedBattleCoordinator(rig.a.net, rig.a.session, rig.now::get, guest);
            String round = rig.invite();
            rig.a.co.requestNativeAlly(round, ALLY);
            var request = rig.a.net.wire.get(0).m();
            rig.deliver(rig.a, rig.h);
            assertEquals(0, reads.get());
            rig.action(round, rig.b, CoopMessages.BattleTransitionAction.ACCEPT);
            rig.action(round, rig.a, CoopMessages.BattleTransitionAction.START);
            rig.h.co.handle(asSender(request, rig.b.id()));
            rig.h.co.handle(alter(request, "lease", "retired"));
            assertEquals(0, reads.get());
            rig.h.co.handle(request);
            rig.h.co.handle(request);
            assertEquals(1, reads.get());
            var reply = rig.h.net.wire.stream()
                    .filter(wire -> wire.m().type() == CoopMessages.Type.DELEGATED_BATTLE
                            && CoopMessages.payload(wire.m()).requiredString("action").equals("NATIVE_ALLY_PREPARED"))
                    .findFirst().orElseThrow();
            assertEquals(rig.a.id(), reply.to());
            rig.a.co.handle(asSender(reply.m(), rig.c.id()));
            rig.a.co.handle(alter(reply.m(), "lease", "retired"));
            rig.a.co.handle(alter(reply.m(), "battle", "prior-round"));
            assertNull(received.get());
            rig.deliver(rig.h, rig.a);
            assertEquals(BASELINE, received.get());
        }
    }

    @Test
    void provenMirrorRosterReceivesBitExactCrewMarinesAndShipHealth() {
        var mirror = new PersonnelFixture();
        var initial = mirror.state();
        assertFalse(CoopNativeAllyPreparation.apply(mirror.fleet, ignored -> "wrong", BASELINE));
        assertFalse(CoopNativeAllyPreparation.apply(mirror.fleet, ignored -> null, BASELINE));
        assertEquals(initial, mirror.state());
        assertTrue(CoopNativeAllyPreparation.apply(mirror.fleet, ignored -> "host-member", BASELINE));
        assertEquals(BASELINE, mirror.state());
        assertEquals(BASELINE.fingerprint(), mirror.state().fingerprint());
        assertSame(mirror.member, mirror.fleet.getFleetData().getMembersListCopy().get(0));
        assertTrue(CoopNativeAllyPreparation.apply(mirror.fleet, ignored -> "host-member", BASELINE));
        assertEquals(BASELINE, mirror.state());
        assertTrue(CoopNativeAllyPreparation.apply(mirror.fleet, ignored -> "host-member", initial));
        assertEquals(initial, mirror.state());
    }

    @Test
    void waitIsBoundToOriginalRoundDialogAndBattleAndIgnoresUnrequestedReplies() {
        var dialog = api(InteractionDialogAPI.class, (method, args) -> null);
        var battle = api(BattleAPI.class, (method, args) -> null);
        var ally = new PersonnelFixture().fleet;
        var pending = new CoopNativeAllyPreparation.Pending("round", dialog, battle, Map.of(ALLY, ally), 1);
        assertTrue(pending.matches("round", dialog, battle));
        assertFalse(pending.matches("later", dialog, battle));
        assertFalse(pending.matches("round", dialog, api(BattleAPI.class, (method, args) -> null)));
        pending.accept("other-fleet", BASELINE);
        assertFalse(pending.ready(CoopNativeAllyPreparation.WAIT_MILLIS));
        assertTrue(pending.ready(CoopNativeAllyPreparation.WAIT_MILLIS + 1));
        pending.accept(ALLY, null);
        pending.accept(ALLY, BASELINE);
        assertTrue(pending.ready(1));
        assertNull(pending.replies.get(ALLY));
    }

    @Test
    void restoredStateRequiresItsRequestNonceAndExactSavedPostReturnFingerprint() {
        var ally = new PersonnelFixture();
        var pending = new CoopNativeAllyPreparation.RestoredPending("prior-round",
                "0".repeat(36), "npc", Map.of(ALLY, BASELINE.fingerprint()), Map.of(ALLY, ally.fleet), 100);
        var query = new CoopNativeAllyPreparation.RestoredQuery(pending.round, pending.proof, pending.target, ALLY, pending.nonce);
        pending.accept(new CoopNativeAllyPreparation.RestoredQuery(pending.round, pending.proof, pending.target, ALLY,
                "1".repeat(36)), BASELINE, 101);
        pending.accept(query, ally.state(), 102);
        pending.accept(query, BASELINE, pending.deadline);
        assertTrue(pending.replies.isEmpty());
        pending.accept(query, BASELINE, 103);
        pending.accept(query, null, 104);
        assertEquals(BASELINE, pending.replies.get(ALLY));
        assertTrue(CoopNativeAllyPreparation.apply(ally.fleet, ignored -> "host-member", pending.replies.get(ALLY)));
        assertEquals(BASELINE, ally.state());
    }

    @Test
    void restoredReadUsesCurrentAuthenticatedLeaseWithoutReopeningTheOldRoom() throws org.json.JSONException {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var query = new CoopNativeAllyPreparation.RestoredQuery("prior-round", "2".repeat(36), "npc", ALLY, "3".repeat(36));
            var reads = new AtomicInteger();
            var host = new CoopDelegatedBattleCoordinatorTest.End() {
                @Override public CoopNativeAllyLoss.Fleet readRestoredNativeAlly(
                        String actor, CoopNativeAllyPreparation.RestoredQuery request) {
                    assertEquals(rig.a.id(), actor);
                    assertEquals(query, request);
                    reads.incrementAndGet();
                    return BASELINE;
                }
            };
            var received = new AtomicReference<CoopNativeAllyLoss.Fleet>();
            var guest = new CoopDelegatedBattleCoordinatorTest.End() {
                @Override public void restoredNativeAllyReceived(
                        CoopNativeAllyPreparation.RestoredQuery request, CoopNativeAllyLoss.Fleet state) {
                    assertEquals(query, request);
                    received.set(state);
                }
            };
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net, rig.h.session, rig.now::get, host);
            rig.a.co = new CoopDelegatedBattleCoordinator(rig.a.net, rig.a.session, rig.now::get, guest);
            rig.a.co.requestRestoredNativeAlly(query);
            var request = rig.a.net.wire.get(0).m();
            rig.h.co.handle(alter(request, "lease", "old-lease"));
            rig.h.co.handle(asSender(request, rig.b.id()));
            assertEquals(0, reads.get());
            rig.deliver(rig.a, rig.h);
            assertEquals(1, reads.get());
            var reply = rig.h.net.wire.get(0);
            assertEquals(rig.a.id(), reply.to());
            rig.a.co.handle(alter(reply.m(), "lease", "old-lease"));
            rig.a.co.handle(asSender(reply.m(), rig.b.id()));
            assertNull(received.get());
            rig.deliver(rig.h, rig.a);
            assertEquals(BASELINE, received.get());
            assertNull(rig.a.co.binding());
            assertNull(rig.h.co.binding());
        }
    }

    private static CoopMessages.Message alter(CoopMessages.Message message, String field, String value) throws org.json.JSONException {
        var payload = new org.json.JSONObject(message.payloadJson()).put(field, value);
        return new CoopMessages.Message(message.type(), message.sessionId(), message.seq(), message.sentAtMillis(),
                payload.toString(), message.senderId());
    }

    private static CoopMessages.Message asSender(CoopMessages.Message message, String sender) {
        return new CoopMessages.Message(message.type(), message.sessionId(), message.seq(), message.sentAtMillis(),
                message.payloadJson(), sender);
    }

    private static final class PersonnelFixture {
        int crew = 12;
        int marines = 19;
        float cr = 0.5f;
        float hull = 0.8f;
        final FleetMemberAPI member;
        final CampaignFleetAPI fleet;

        PersonnelFixture() {
            var cargo = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> crew;
                case "getMarines" -> marines;
                case "addCrew" -> { crew += (int) args[0]; yield null; }
                case "addMarines" -> { marines += (int) args[0]; yield null; }
                case "removeCrew" -> { crew -= (int) args[0]; yield null; }
                case "removeMarines" -> { marines -= (int) args[0]; yield null; }
                default -> null;
            });
            CrewCompositionAPI personnel = new CrewComposition();
            personnel.setCrew(8.75f);
            personnel.setMarines(11.25f);
            var repair = api(RepairTrackerAPI.class, (method, args) -> switch (method) {
                case "getCR" -> cr;
                case "setCR" -> { cr = (float) args[0]; yield null; }
                default -> null;
            });
            var status = api(FleetMemberStatusAPI.class, (method, args) -> switch (method) {
                case "getHullFraction" -> hull;
                case "setHullFraction" -> { hull = (float) args[0]; yield null; }
                default -> null;
            });
            member = api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> "mirror-member";
                case "getCrewComposition" -> personnel;
                case "getRepairTracker" -> repair;
                case "getStatus" -> status;
                default -> null;
            });
            var data = api(FleetDataAPI.class, (method, args) -> method.equals("getMembersListCopy") ? List.of(member) : null);
            fleet = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
        }

        CoopNativeAllyLoss.Fleet state() {
            return CoopNativeAllyLoss.read(fleet, ignored -> "host-member");
        }
    }
}
