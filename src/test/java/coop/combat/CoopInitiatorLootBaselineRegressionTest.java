package coop.combat;

import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Same public/package API fixture runs unchanged on old 0.2.70 and the fixed production JAR. */
class CoopInitiatorLootBaselineRegressionTest {
    @Test void returnedLootOnlyMenuMustReachGuestInitiatorWithoutHostClick() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);ui.wrapper.attachExisting(ui.dialog);
            var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()),"CONTINUE_LOOT must be part of the initiator's native continuation flow");
            assertEquals(r.a.id(),r.h.net.wire.get(0).to());assertEquals(0,ui.menu.calls,"no native loot is selected without the initiator's explicit intent");
        }
    }

    @Test void sameEncounterCanProgressFromEndPursuitToLootWithoutHostClick() {
        try(var r=new Rig()) {
            var ui=new CoopD11BFContinuationTest.UI();ui.wrapper.attachExisting(ui.dialog);var controller=new CoopEncounterContinuation(r.h.net,r.h.session);
            controller.offerCopy(ui.dialog,r.a.id());var token=coop.net.CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");
            controller.handle(CoopD11BFContinuationTest.choice(r,r.a.id(),token,"LET_THEM_GO"));assertEquals(1,ui.menu.calls);
            ui.options.clear();ui.options.add(OptionId.CONTINUE_LOOT);
            assertTrue(controller.offerCopy(ui.dialog,r.a.id()),"native next loot stage must receive a fresh token");
            assertEquals(1,ui.menu.calls);
        }
    }
}
