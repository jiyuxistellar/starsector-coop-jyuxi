package coop.combat;

import com.fs.starfarer.api.campaign.*;
import coop.net.CoopMessages;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopDelegatedInvitationPromptTest {
    private final List<InteractionDialogPlugin> shown = new ArrayList<>();
    private final TextPanelAPI text = api(TextPanelAPI.class, (m, args) -> null);
    private final OptionPanelAPI options = api(OptionPanelAPI.class, (m, args) -> null);
    private final InteractionDialogAPI dialog = api(InteractionDialogAPI.class, (m, args) -> switch (m) {
        case "getTextPanel" -> text;
        case "getOptionPanel" -> options;
        default -> null;
    });
    private final CampaignUIAPI ui = api(CampaignUIAPI.class, (m, args) -> {
        if (!m.equals("showInteractionDialog")) return null;
        var plugin = (InteractionDialogPlugin) args[0];
        shown.add(plugin);
        plugin.init(dialog);
        return true;
    });
    private final SectorAPI sector = api(SectorAPI.class, (m, args) -> m.equals("getCampaignUI") ? ui : null);

    @Test void spectatorCanJoinTheFollowingOfferAfterDeclining() { verifyNextOffer(true); }
    @Test void expiredVisiblePromptCannotSuppressOrAnswerTheFollowingOffer() { verifyNextOffer(false); }

    private void verifyNextOffer(boolean declineFirst) {
        try (var r = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            assertTrue(r.h.co.offer("first", r.a.id(), 1, "First", "Corvus"));
            var first = r.h.net.wire.stream().filter(w -> w.to().equals(r.b.id())).findFirst().orElseThrow().m();
            r.deliver(r.h, r.b);
            r.b.co.tick(sector);
            r.b.co.handle(first);
            r.b.co.tick(sector);
            assertEquals(1, shown.size());
            assertTrue(r.b.net.wire.isEmpty(), "Repeated delivery must retain the open question");
            if (declineFirst) {
                shown.get(0).optionSelected(null, CoopBattleJoinDialog.DECLINE);
                r.deliver(r.b, r.h);
            }
            r.now.addAndGet(46_000);
            r.h.co.tick(null);
            r.deliver(r.h, r.b);
            assertTrue(r.h.co.offer("second", r.a.id(), 2, "Second", "Smok"));
            r.deliver(r.h, r.b);
            r.b.co.tick(sector);
            assertEquals(2, shown.size());
            shown.get(0).optionSelected(null, CoopBattleJoinDialog.JOIN);
            assertTrue(r.b.net.wire.isEmpty());
            shown.get(1).optionSelected(null, CoopBattleJoinDialog.JOIN);
            r.b.co.tick(sector);
            assertEquals(2, shown.size());
            assertEquals(1, r.b.net.wire.size());
            var decision = CoopMessages.payload(r.b.net.wire.get(0).m());
            assertEquals("1", decision.requiredString("accept"));
            assertNotEquals(CoopMessages.payload(first).requiredString("battle"), decision.requiredString("battle"));
        }
    }
}
