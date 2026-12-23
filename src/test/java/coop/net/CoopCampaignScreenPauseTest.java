package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopCampaignScreenPauseTest {
    private enum Screen {
        MARKET(null, false, false, "marketOpenCoreUI"),
        CARGO(CoreUITabId.CARGO, false, false, "marketOpenCoreUI"),
        BAR_ACK(null, true, false, "barContinue"),
        BAR(null, true, true, "barContinue", "barLeave"),
        COLONY(CoreUITabId.OUTPOSTS, false, true, "marketOpenCoreUI"),
        CONTACT(null, false, true, "cutCommLink"),
        MAP(null, false, false);

        final CoreUITabId tab;
        final boolean bar, worldPaused;
        final Set<String> options;

        Screen(CoreUITabId tab, boolean bar, boolean worldPaused, String... options) {
            this.tab = tab;
            this.bar = bar;
            this.worldPaused = worldPaused;
            this.options = Set.of(options);
        }

        void show(CoopCampaignClockAcrossBattleTest.Campaign campaign) {
            campaign.tab = tab;
            if (options.isEmpty()) {
                campaign.dialog = null;
                return;
            }
            var market = proxy(MarketAPI.class, (name, args) -> name.equals("getId") ? "test-market" : null);
            var target = proxy(SectorEntityToken.class, (name, args) -> name.equals("getMarket") ? market : null);
            var panel = proxy(OptionPanelAPI.class, (name, args) -> name.equals("hasOption") ? options.contains(args[0]) : null);
            InteractionDialogPlugin plugin = bar ? new BarCMD() : new RuleBasedInteractionDialogPluginImpl();
            campaign.dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> target;
                case "getPlugin" -> plugin;
                case "getOptionPanel" -> panel;
                default -> null;
            });
            campaign.paused = true;
        }
    }

    private SectorAPI original;
    private SettingsAPI settings;

    @BeforeEach void setup() {
        original = Global.getSector();
        settings = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void cleanup() {
        Global.setSector(original);
        Global.setSettings(settings);
        coop.ui.CoopSessionIntelFeed.uninstall();
    }

    @Test void theHostKeepsManualPauseAcrossStockScreensAndRestoresTravelWhenClosed() throws Exception {
        var engine = new CoopCampaignClockAcrossBattleTest.Campaign();
        engine.use();
        var state = activeHostSession();
        state.releaseLobby();
        try (var pump = new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST), state, () -> 1_000L)) {
            call(pump, "syncHostSharedPause");
            for (Screen screen : Screen.values()) {
                screen.show(engine);
                call(pump, "syncHostSharedPause");
                assertEquals(screen.worldPaused, engine.paused, screen.name());
                long before = engine.clockTime;
                engine.elapsed(100L);
                assertEquals(before + (screen.worldPaused ? 0L : 100L), engine.clockTime, screen.name());
            }
            pump.pauseCoordinatorForBridge().onHostPauseKey();
            Screen.CARGO.show(engine);
            call(pump, "syncHostSharedPause");
            assertTrue(engine.paused);
            Screen.MAP.show(engine);
            call(pump, "syncHostSharedPause");
            assertTrue(engine.paused);
            pump.pauseCoordinatorForBridge().onHostPauseKey();
            call(pump, "syncHostSharedPause");
            assertFalse(engine.paused);
        }
    }

    @Test void theGuestScreenIntentAndPauseKeyStaySeparateFromTheLocalDialogClock() throws Exception {
        var guestWorld = new CoopCampaignClockAcrossBattleTest.Campaign();
        var hostWorld = new CoopCampaignClockAcrossBattleTest.Campaign();
        var hostState = activeHostSession();
        var guestState = activeGuestSession();
        hostState.releaseLobby();
        guestState.releaseLobby();
        var guestWire = new RecordingNetService(CoopConnectionRole.GUEST);
        try (var host = new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST), hostState, () -> 1_000L);
             var guest = new CoopNetPump(guestWire, guestState, () -> 1_000L)) {
            hostWorld.use();
            call(host, "syncHostSharedPause");
            for (Screen screen : Screen.values()) {
                guestWorld.use();
                screen.show(guestWorld);
                call(guest, "syncGuestSharedPauseIntent");
                assertEquals(screen.worldPaused, guest.pauseCoordinatorForBridge().guestScreenLevel(), screen.name());
                if (guestWorld.dialog != null) assertTrue(guestWorld.paused);
                hostWorld.use();
                deliver(host, guestWire);
                assertEquals(screen.worldPaused, hostWorld.paused, screen.name());
            }
            guestWorld.use();
            guest.pauseCoordinatorForBridge().recordGuestPauseKeyPress();
            call(guest, "syncGuestSharedPauseIntent");
            hostWorld.use();
            deliver(host, guestWire);
            assertTrue(hostWorld.paused);
            assertTrue(host.pauseCoordinatorForBridge().removeGuestIntent("guest-player"));
            call(host, "syncHostSharedPause");
            assertFalse(hostWorld.paused);
        }
    }

    private static void deliver(CoopNetPump host, RecordingNetService guestWire) throws Exception {
        var inbound = CoopNetPump.class.getDeclaredMethod("applyPauseIntent", CoopMessages.Message.class);
        inbound.setAccessible(true);
        for (var packet : guestWire.sent) {
            if (packet.type() == CoopMessages.Type.PAUSE_INTENT) inbound.invoke(host, packet.withSenderId("guest-player"));
        }
        guestWire.sent.clear();
        call(host, "syncHostSharedPause");
    }

    private static void call(CoopNetPump pump, String name) throws Exception {
        var method = CoopNetPump.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(pump);
    }
}
