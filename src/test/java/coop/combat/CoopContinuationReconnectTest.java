package coop.combat;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopContinuationReconnectTest {
    @Test
    void selectedChoiceReloadsOnlyForTheStillHeldNativeStageAndNewLease() {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig(2)) {
            var ui = new CoopD11BFContinuationTest.UI();
            ui.wrapper.attachExisting(ui.dialog);
            var host = new CoopEncounterContinuation(r.h.net, r.h.session);
            var guest = new CoopEncounterContinuation(r.a.net, r.a.session);
            assertTrue(host.offerCopy(ui.dialog, r.a.id()));
            var first = r.h.net.wire.remove(0).m();
            guest.handle(first);
            r.a.net.online = false;
            choose(guest, OptionId.LET_THEM_GO);
            assertTrue(r.a.net.wire.isEmpty());
            assertEquals(0, ui.menu.calls);

            r.h.session.hostAcceptHandshakeForPeer(r.a.id());
            r.h.session.peerRegistry().recordSeedLock(r.a.id(), 123, "seed", "fp");
            host.tick(null);
            var renewed = r.h.net.wire.remove(0).m();
            assertNotEquals(token(first), token(renewed));
            assertEquals(CoopMessages.payload(first).requiredString("handoff"),
                    CoopMessages.payload(renewed).requiredString("handoff"));
            host.handle(CoopD11BFContinuationTest.choice(r, r.a.id(), token(first), "LET_THEM_GO"));
            assertEquals(0, ui.menu.calls);

            r.a.net.online = true;
            var restoredGuest = new CoopEncounterContinuation(r.a.net, r.a.session);
            restoredGuest.handle(renewed);
            var selection = r.a.net.wire.remove(0).m();
            assertEquals(token(renewed), token(selection));
            assertEquals("LET_THEM_GO", CoopMessages.payload(selection).requiredString("choices"));
            host.handle(selection);
            r.h.net.wire.clear(); // lost completion response
            host.handle(selection);
            assertEquals(1, ui.menu.calls);
            assertEquals("CANCEL", action(r.h.net.wire.get(0).m()));
            restoredGuest.handle(r.h.net.wire.remove(0).m());

            var secondGuest = new CoopEncounterContinuation(r.a.net, r.a.session);
            secondGuest.handle(renewed);
            assertTrue(r.a.net.wire.isEmpty(), "acknowledged choice must not be retransmitted");
        }
    }

    @Test
    void closingTheTransportOfferAfterAThrownNativeCallbackPreservesTheSelectionAcrossReload() {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig(2)) {
            var ui = new CoopD11BFContinuationTest.UI();
            ui.menu = new CoopD11BFContinuationTest.Menu(ui.menu.getContext()) {
                @Override public void optionSelected(String label, Object option) {
                    calls++;
                    throw new IllegalStateException("original native callback was interrupted");
                }
            };
            ui.wrapper = new coop.compat.CoopFleetInteractionDialogWrapper(ui.menu, null);
            ui.wrapper.attachExisting(ui.dialog);
            var host = new CoopEncounterContinuation(r.h.net, r.h.session);
            host.settlementRound(dialog -> "exact-previous-round");
            var guest = new CoopEncounterContinuation(r.a.net, r.a.session);
            assertTrue(host.offerCopy(ui.dialog, r.a.id()));
            guest.handle(r.h.net.wire.remove(0).m());
            choose(guest, OptionId.LET_THEM_GO);
            var selection = r.a.net.wire.remove(0).m();
            var savedBefore = Map.copyOf(r.saved);
            assertThrows(IllegalStateException.class, () -> host.handle(selection));
            var retired = r.h.net.wire.remove(0).m();
            assertEquals("CANCEL", action(retired));
            assertEquals("", CoopMessages.payload(retired).requiredString("choices"));
            guest.handle(retired);
            assertFalse(r.saved.containsKey("coop.career.pendingContinuationChoice.v1"), "runtime retries end after retirement");
            assertNotNull(savedBefore.get("coop.career.closedBattleFollowups.v2"));
            assertEquals(savedBefore.get("coop.career.closedBattleFollowups.v2"), r.saved.get("coop.career.closedBattleFollowups.v2"));
            host.handle(selection);
            assertEquals(1, ui.menu.calls, "an interrupted native call cannot be replayed");
        }
    }

    @Test
    void replacedHostNativeStageNeverConsumesSavedChoice() {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig(2)) {
            var ui = new CoopD11BFContinuationTest.UI();
            ui.wrapper.attachExisting(ui.dialog);
            var oldHost = new CoopEncounterContinuation(r.h.net, r.h.session);
            var guest = new CoopEncounterContinuation(r.a.net, r.a.session);
            assertTrue(oldHost.offerCopy(ui.dialog, r.a.id()));
            var initial = r.h.net.wire.remove(0).m();
            guest.handle(initial);
            r.a.net.online = false;
            choose(guest, OptionId.PURSUE);
            var replacement = new CoopD11BFContinuationTest.UI();
            replacement.wrapper.attachExisting(replacement.dialog);
            var hostReload = new CoopEncounterContinuation(r.h.net, r.h.session);
            assertTrue(hostReload.offerCopy(replacement.dialog, r.a.id()));
            var fresh = r.h.net.wire.remove(0).m();
            assertNotEquals(CoopMessages.payload(initial).requiredString("handoff"),
                    CoopMessages.payload(fresh).requiredString("handoff"));
            r.a.net.online = true;
            new CoopEncounterContinuation(r.a.net, r.a.session).handle(fresh);
            assertTrue(r.a.net.wire.isEmpty());
            assertEquals(0, replacement.menu.calls);
        }
    }

    @Test
    void delegatedPursuitRetriesTheOriginalChoiceInsideReconnectGrace() {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String battle = r.invite();
            finish(r, battle);
            r.a.net.online = false;
            assertTrue(r.a.co.requestPursuit("npc"));
            assertTrue(r.a.net.wire.isEmpty());
            r.now.addAndGet(1001);
            r.a.net.online = true;
            r.a.co.tick(null);
            assertTrue(r.a.net.wire.stream().anyMatch(row -> "PURSUIT".equals(action(row.m()))));
            r.deliver(r.a, r.h);
            r.h.co.tick(null);
            r.deliver(r.h, r.a);
            r.deliver(r.h, r.b);
            assertNotEquals(battle, r.a.binding.battleId());
            assertEquals(r.a.binding, r.b.binding);
        }
    }

    @Test
    void readyLinkAfterExpiredGraceCannotCreateAPursuitBeforeTheNextHostTick() {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String battle = r.invite();
            finish(r, battle);
            r.h.net.connected.remove(r.a.id());
            r.now.addAndGet(1001);
            r.h.co.tick(null);
            r.now.addAndGet(r.h.reconnectGraceMillis() + 1);
            r.h.net.connected.add(r.a.id());
            assertTrue(r.a.co.requestPursuit());
            r.deliver(r.a, r.h);
            r.h.co.tick(null);
            r.deliver(r.h, r.a);
            assertFalse(r.a.co.pursuitPending());
            assertEquals(battle, r.a.binding.battleId());
        }
    }

    @Test
    void delegatedFullDefeatCannotStartAnotherPursuitOnTheDestroyedTarget() {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            String battle = r.invite();
            r.active(battle);
            r.a.co.reportTargetDefeat(battle, "npc");
            r.deliver(r.a, r.h);
            finishActive(r, battle);
            assertTrue(r.a.co.requestPursuit());
            r.deliver(r.a, r.h);
            r.h.co.tick(null);
            r.deliver(r.h, r.a);
            assertFalse(r.a.co.pursuitPending());
            assertEquals(battle, r.a.binding.battleId());
        }
    }

    private static void choose(CoopEncounterContinuation guest, OptionId option) {
        InteractionDialogPlugin[] popup = {null};
        var panel = api(OptionPanelAPI.class, (method, args) -> null);
        var text = api(TextPanelAPI.class, (method, args) -> null);
        var dialog = api(InteractionDialogAPI.class, (method, args) -> switch (method) {
            case "getOptionPanel" -> panel;
            case "getTextPanel" -> text;
            case "getPlugin" -> popup[0];
            default -> null;
        });
        var campaign = api(CampaignUIAPI.class, (method, args) -> switch (method) {
            case "showInteractionDialog" -> {
                popup[0] = (InteractionDialogPlugin) args[0];
                popup[0].init(dialog);
                yield true;
            }
            case "getCurrentInteractionDialog" -> popup[0] == null ? null : dialog;
            default -> null;
        });
        guest.tick(api(SectorAPI.class, (method, args) -> method.equals("getCampaignUI") ? campaign : null));
        assertNotNull(popup[0]);
        popup[0].optionSelected(option.name(), option);
    }

    private static void finish(CoopDelegatedBattleCoordinatorTest.Rig r, String battle) {
        r.active(battle);
        finishActive(r, battle);
    }

    private static void finishActive(CoopDelegatedBattleCoordinatorTest.Rig r, String battle) {
        r.action(battle, r.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        r.loss(battle);
        r.action(battle, r.b, CoopMessages.BattleTransitionAction.RETURN_READY);
        r.action(battle, r.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        r.a.co.localClosed();
        r.b.co.localClosed();
    }

    private static String action(CoopMessages.Message message) {
        return CoopMessages.payload(message).requiredString("action");
    }

    private static String token(CoopMessages.Message message) {
        return CoopMessages.payload(message).requiredString("token");
    }
}
