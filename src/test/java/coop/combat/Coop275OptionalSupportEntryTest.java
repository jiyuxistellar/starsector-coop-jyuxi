package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real Bridge/wrapper plus original optional native types and simulated API/network endpoints. */
class Coop275OptionalSupportEntryTest {
    final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() {
        settings.setup();
        var manager = api(ModManagerAPI.class, (m, a) -> m.equals("isModEnabled") ? true
                : m.equals("getModSpec") ? api(ModSpecAPI.class, (n, b) -> n.equals("getVersion")
                    ? a[0].equals("nexerelin") ? "0.12.2d" : "1.5.6" : null) : null);
        Global.setSettings(api(SettingsAPI.class, (m, a) -> m.equals("getModManager") ? manager
                : m.equals("getColor") ? java.awt.Color.WHITE : null));
    }
    @AfterEach void reset() { settings.reset(); }
    static InteractionDialogPlugin raw(String name) throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); field.setAccessible(true);
        return (InteractionDialogPlugin) ((sun.misc.Unsafe) field.get(null)).allocateInstance(Class.forName(name));
    }
    @TestFactory Stream<DynamicTest> allGuestSlotsStageOriginalNexAndMagicMenusOnce() {
        return IntStream.range(0, 6).mapToObj(index -> DynamicTest.dynamicTest("guest=" + index % 3 + " plugin=" + index / 3, () -> {
            try (var r = new Rig()) {
                var end = List.of(r.a, r.b, r.c).get(index % 3);
                var ui = new CoopD11CXSupportEntryTest.UI(end, r, "npc"); ui.confirm = true;
                var transition = ui.consent(end, r, true, false);
                String plugin = index < 3 ? CoopNexerelinCompat.NEX_FLEET_DIALOG_CLASS : "org.magiclib.bounty.MagicBountyFleetInteractionDialogPlugin";
                var wrapper = CoopFleetInteractionCampaignPlugin.wrap(ui.bridge, raw(plugin));
                wrapper.attachExisting(ui.dialog); ui.dialog.setPlugin(wrapper);
                assertTrue(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));
                assertTrue(wrapper.hasDeferredEngage(), "original native option waits for the authority START");
                assertFalse(ui.bridge.dispatchAcceptedGuestEntry(ui.dialog));
                assertEquals(CoopBattleTransition.Phase.ACCEPTED, transition.phase());
                assertSame(transition, get(ui.bridge, "sharedBattleTransition"));
                assertTrue(end.net.wire.stream().noneMatch(w -> w.m().type() == CoopMessages.Type.BATTLE_INVITE_REQUEST), "consenting support does not create another battle request");
            }
        }));
    }
    @Test void socketDropBeforeEngageDoesNotReleaseThePendingNativeBattle() throws Exception {
        try (var r = new Rig()) {
            var linkUp = new AtomicBoolean(true);
            r.a.net = new Net(CoopConnectionRole.GUEST, r.a.id()) { public boolean isConnected() { return linkUp.get(); } };
            var ui = new CoopD11CXSupportEntryTest.UI(r.a, r, "npc"); ui.consent(r.a, r, true, false);
            linkUp.set(false);
            assertTrue(ui.bridge.requiresBattleCoordination(ui.dialog));
            assertTrue(ui.bridge.shouldBlockStaleGuestEngage(ui.dialog, OptionId.ENGAGE));
            ui.wrapper.optionSelected("交战", OptionId.ENGAGE);
            assertEquals(0, ui.menu.calls);
        }
    }
    @Test void canonicalDisconnectBeforeEngageAlsoKeepsTheOldMenuGuarded() throws Exception {
        try (var r = new Rig()) {
            var ui = new CoopD11CXSupportEntryTest.UI(r.a, r, "npc"); ui.consent(r.a, r, true, false);
            r.a.session.onChannelDisconnected();
            assertTrue(ui.bridge.shouldBlockStaleGuestEngage(ui.dialog, OptionId.ENGAGE));
            ui.wrapper.optionSelected("交战", OptionId.ENGAGE);
            assertEquals(0, ui.menu.calls);
        }
    }
}
