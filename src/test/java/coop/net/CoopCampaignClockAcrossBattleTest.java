package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopBattleIdentity;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.time.CoopTimeLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopCampaignClockAcrossBattleTest {
    private static final String A = "guest-player", B = "guest-in-other-system";
    private SettingsAPI oldSettings;
    private SectorAPI oldSector;
    private final AtomicLong wall = new AtomicLong(1_000L);

    static final class Campaign {
        final HashMap<String, Object> save = new HashMap<>();
        boolean paused;
        long clockTime = 1_700L;
        int writes;
        InteractionDialogAPI dialog;
        CoreUITabId tab;
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
            case "getTimestamp" -> clockTime;
            case "getDay" -> 7;
            default -> null;
        });
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (name, args) -> switch (name) {
            case "getCurrentInteractionDialog" -> dialog;
            case "isShowingDialog" -> dialog != null;
            case "getCurrentCoreTab" -> tab;
            default -> null;
        });
        final com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI listeners =
                coop.testing.ApiProxies.listenerManager(new ArrayList<>());
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getClock" -> clock;
            case "getCampaignUI" -> ui;
            case "getPersistentData" -> save;
            case "getListenerManager" -> listeners;
            case "isPaused" -> paused;
            case "setPaused" -> { writes++; paused = (Boolean) args[0]; yield null; }
            default -> null;
        });

        void elapsed(long amount) { if (!paused) clockTime += amount; }
        void use() { Global.setSector(sector); }
    }

    @BeforeEach void setup() {
        oldSettings = Global.getSettings();
        oldSector = Global.getSector();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void cleanup() {
        coop.ui.CoopSessionIntelFeed.uninstall();
        Global.setSettings(oldSettings);
        Global.setSector(oldSector);
    }

    @Test void theSelectedGuestBattleReleasesItsHandoffAndANonParticipantReceivesTheRunningClock() throws Exception {
        var h = new Campaign();
        h.use();
        var state = room();
        var net = new RecordingNetService(CoopConnectionRole.HOST, 2);
        net.connectedPeerIds.add(A);
        net.connectedPeerIds.add(B);
        try (var host = new CoopNetPump(net, state, wall::get)) {
            call(host, "syncHostSharedPause");
            assertEquals(true, call(host, "beginEncounterHandoffHold", long.class, wall.get()));
            h.elapsed(100);
            assertEquals(1_700L, h.clockTime);
            assertTrue(h.paused);
            var bridge = bridge(host);
            assertFalse(bridge.isRemotePlayerInCombat(A));
            bridge.handle(begin(state, A));
            assertTrue(bridge.isRemotePlayerInCombat(A));
            call(host, "syncHostSharedPause");
            assertFalse(h.paused, "the exact guest's battle lets the other campaign seats run");
            h.elapsed(100);
            wall.set(1_500L);
            call(host, "maybeSendTimeSnapshot");
            var packet = net.lastOfType(CoopMessages.Type.TIME_SNAPSHOT);
            var clock = CoopTimeLock.fromMessage(packet);
            assertEquals(1_800L, clock.timestampMillis());
            assertFalse(clock.paused());

            var b = new Campaign();
            b.use();
            b.paused = true;
            var guestState = new CoopSessionState(sequencedIds(B));
            guestState.startGuest("B");
            guestState.guestAcceptLobby("lobby-a", new CoopPlayerInfo("host-player", "Host"));
            guestState.guestAcceptHandshake("session-a");
            guestState.recordSeedLock(SEED, "seed-a", "fingerprint-a");
            guestState.releaseLobby();
            try (var guest = new CoopNetPump(new RecordingNetService(CoopConnectionRole.GUEST), guestState, wall::get)) {
                b.tab = CoreUITabId.CARGO;
                call(guest, "syncGuestSharedPauseIntent");
                assertFalse(guest.pauseCoordinatorForBridge().guestScreenLevel());
                b.tab = null;
                b.dialog = proxy(InteractionDialogAPI.class, (name, args) -> null);
                call(guest, "handleTimeSnapshot", CoopMessages.Message.class, packet.withSenderId("host-player"));
                call(guest, "maybeApplyTimeSnapshot");
                assertEquals(0, b.writes, "the local dialog keeps its native pause state");
                b.dialog = null;
                call(guest, "maybeApplyTimeSnapshot");
                assertFalse(b.paused);
                assertEquals(1, b.writes);
                b.elapsed(100);
                assertEquals(1_800L, b.clockTime);
            } finally {
                h.use();
            }
        }
    }

    @Test void anotherGuestClosingAMenuCannotReleaseTheSelectedGuestsPreBattleHold() throws Exception {
        var campaign = new Campaign();
        campaign.use();
        var state = room();
        var net = new RecordingNetService(CoopConnectionRole.HOST, 2);
        try (var host = new CoopNetPump(net, state, wall::get)) {
            call(host, "syncHostSharedPause");
            call(host, "beginEncounterHandoffHold", long.class, wall.get());
            call(host, "applyPauseIntent", CoopMessages.Message.class, screen(state, B, 1L, true));
            call(host, "applyPauseIntent", CoopMessages.Message.class, screen(state, B, 2L, false));
            call(host, "syncHostSharedPause");
            assertTrue(campaign.paused, "an unrelated screen does not acknowledge the encounter handoff");
            bridge(host).handle(begin(state, B));
            call(host, "syncHostSharedPause");
            assertTrue(campaign.paused, "an unrelated battle does not acknowledge the encounter handoff");
            call(host, "applyPauseIntent", CoopMessages.Message.class, screen(state, A, 1L, true));
            call(host, "syncHostSharedPause");
            assertTrue(campaign.paused);
            assertFalse(host.pauseCoordinatorForBridge().encounterHandoffHold());
            call(host, "applyPauseIntent", CoopMessages.Message.class, screen(state, A, 2L, false));
            call(host, "syncHostSharedPause");
            assertFalse(campaign.paused);
        }
    }

    @Test void theSelectedGuestDisconnectFreesOnlyTheHandoffHold() throws Exception {
        var h = new Campaign();
        h.use();
        var state = room();
        var net = new RecordingNetService(CoopConnectionRole.HOST, 2);
        try (var host = new CoopNetPump(net, state, wall::get)) {
            call(host, "syncHostSharedPause");
            call(host, "beginEncounterHandoffHold", long.class, wall.get());
            call(host, "applyPauseIntent", CoopMessages.Message.class, screen(state, B, 1L, true));
            assertTrue(host.pauseCoordinatorForBridge().removeGuestIntent(A));
            call(host, "syncHostSharedPause");
            assertTrue(h.paused);
            assertFalse(host.pauseCoordinatorForBridge().encounterHandoffHold());
            call(host, "applyPauseIntent", CoopMessages.Message.class, screen(state, B, 2L, false));
            call(host, "syncHostSharedPause");
            assertFalse(h.paused);
        }
    }

    private static CoopSessionState room() {
        var state = activeHostSession();
        state.hostAcceptGuest(new CoopPlayerInfo(B, "B"), 2);
        state.hostAcceptHandshakeForPeer(B);
        state.recordHostSeedLockOfferForPeer(B, SEED, "seed-a", "fingerprint-a");
        assertTrue(state.confirmPeerSeedLock(B));
        state.releaseLobby();
        return state;
    }

    private static CoopMessages.Message screen(CoopSessionState session, String player, long seq, boolean open) {
        return CoopMessages.pauseIntent(session.sessionId(), seq, 1_000L, CoopMessages.PauseSource.SCREEN, open, seq)
                .withSenderId(player);
    }

    private static CoopMessages.Message begin(CoopSessionState session, String player) {
        var id = CoopBattleIdentity.createId(session.sessionId(), player, 1L);
        return CoopMessages.battleBegin(session.sessionId(), 8L, 1_000L, id, player, "separate system", "local patrol",
                "original-fleet-for-" + player, CoopMessages.BattleKind.PLAYER).withSenderId(player);
    }

    private static CoopBattleBridge bridge(CoopNetPump pump) throws ReflectiveOperationException {
        var field = CoopNetPump.class.getDeclaredField("battleBridge");
        field.setAccessible(true);
        return (CoopBattleBridge) field.get(pump);
    }

    private static Object call(CoopNetPump pump, String name) throws ReflectiveOperationException {
        var method = CoopNetPump.class.getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(pump);
    }

    private static Object call(CoopNetPump pump, String name, Class<?> type, Object argument) throws ReflectiveOperationException {
        var method = CoopNetPump.class.getDeclaredMethod(name, type);
        method.setAccessible(true);
        return method.invoke(pump, argument);
    }
}
