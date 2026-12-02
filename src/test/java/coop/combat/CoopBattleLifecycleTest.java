package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.MutableStat;
import coop.debug.CoopOwnFleetProbe;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

/** Game-thread lifecycle and real local codec leases; no graphical game or socket is started. */
class CoopBattleLifecycleTest {
    private final List<AutoCloseable> owners = new ArrayList<>();
    private CombatEngineAPI previousEngine;
    private SettingsAPI previousSettings;
    private SectorAPI previousSector;
    private java.util.function.BooleanSupplier previousProbe;

    @BeforeEach
    void setup() throws Exception {
        previousEngine = Global.getCombatEngine();
        previousSettings = Global.getSettings();
        previousSector = Global.getSector();
        Field probe = CoopOwnFleetProbe.class.getDeclaredField("battleSource");
        probe.setAccessible(true);
        previousProbe = (java.util.function.BooleanSupplier) probe.get(null);
        Global.setCombatEngine(null);
        Global.setSector(null);
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach
    void cleanup() throws Exception {
        for (int i = owners.size() - 1; i >= 0; i--) owners.get(i).close();
        CoopOwnFleetProbe.setBattleSource(previousProbe);
        Global.setCombatEngine(previousEngine);
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    private CoopBattleBridge bridge(RecordingNetService service) {
        var bridge = new CoopBattleBridge(service, new CoopSessionState(), () -> 1000L,
                new CoopSharedPauseCoordinator());
        owners.add(bridge);
        return bridge;
    }

    /** Resources normally allocated on the first authority/replica frame, without constructing UI. */
    private static void attachCodecs(CoopBattleBridge bridge) throws Exception {
        var sender = new CoopCombatEntityStream.Sender("session", "battle", "host");
        put(bridge, "encodeWorker", new CoopCombatEncodeWorker(sender, true));
        put(bridge, "syncClient", new CoopCombatSyncClient("session", "battle", "host", "guest", "lease",
                ignored -> { }, true));
    }

    private static Executor observePoolWithoutOwningIt() {
        Executor executor = CoopCombatWorkPool.acquire();
        CoopCombatWorkPool.release();
        return executor;
    }

    @Test
    void duplicateOldCloseCannotClearTheNewBridgeOrReleaseItsWorkerLeases() throws Exception {
        var old = bridge(new RecordingNetService(CoopConnectionRole.HOST));
        attachCodecs(old);
        Executor sharedPool = observePoolWithoutOwningIt();
        var current = bridge(new RecordingNetService(CoopConnectionRole.GUEST));
        attachCodecs(current);

        old.close();
        old.close();

        assertSame(current, CoopBattleBridge.active());
        CountDownLatch work = new CountDownLatch(1);
        sharedPool.execute(work::countDown);
        assertTrue(work.await(2, TimeUnit.SECONDS), "the surviving runtime still owns the shared codec pool");
        current.close();
        assertNull(CoopBattleBridge.active());
        assertThrows(RejectedExecutionException.class, () -> sharedPool.execute(() -> { }),
                "the last runtime must release both its encoder and decoder leases");
    }

    @Test
    void closeCleansOnlyCapturedEnginesEvenAfterGlobalHasMovedToTheNewGame() throws Exception {
        var bridge = bridge(new RecordingNetService(CoopConnectionRole.HOST));
        var oldTime = new MutableStat(1f);
        oldTime.modifyMult("phase", .5f);
        CombatEngineAPI oldEngine = engine((method, args) -> method.equals("getTimeMult") ? oldTime : null);
        CoopCombatClock.maintain(oldEngine);
        assertNotNull(oldTime.getMultStatMod(CoopCombatClock.KEY));
        put(bridge, "fleetCommandEngine", oldEngine);
        AtomicInteger newEngineReads = new AtomicInteger();
        Global.setCombatEngine(engine((method, args) -> { newEngineReads.incrementAndGet(); return null; }));

        bridge.close();

        assertNull(oldTime.getMultStatMod(CoopCombatClock.KEY));
        assertEquals(.5f, oldTime.getModifiedValue(), .0001f);
        assertEquals(0, newEngineReads.get(), "old cleanup must never discover its engine through Global");
    }

    @Test
    void oldCloseCannotClearTheCurrentOwnersSharedPauseOrClock() throws Exception {
        var pause = new CoopSharedPauseCoordinator();
        var service = new RecordingNetService(CoopConnectionRole.HOST);
        var old = new CoopBattleBridge(service, new CoopSessionState(), () -> 1000L, pause);
        owners.add(old);
        var time = new MutableStat(1f);
        time.modifyMult("phase", .5f);
        CombatEngineAPI sharedEngine = engine((method, args) -> method.equals("getTimeMult") ? time : null);
        put(old, "fleetCommandEngine", sharedEngine);
        var current = new CoopBattleBridge(service, new CoopSessionState(), () -> 1000L, pause);
        owners.add(current);
        put(current, "fleetCommandEngine", sharedEngine);
        CoopCombatClock.maintain(sharedEngine);
        pause.setEitherInCombat(true);

        old.close();

        assertSame(current, CoopBattleBridge.active());
        assertTrue(pause.eitherInCombat());
        assertNotNull(time.getMultStatMod(CoopCombatClock.KEY));
        current.close();
        assertFalse(pause.eitherInCombat());
        assertNull(time.getMultStatMod(CoopCombatClock.KEY));
    }

    @Test
    void nativeCleanupFailureCannotKeepCodecWorkersAlive() throws Exception {
        var bridge = bridge(new RecordingNetService(CoopConnectionRole.HOST));
        attachCodecs(bridge);
        Executor pool = observePoolWithoutOwningIt();
        put(bridge, "fleetCommandEngine", engine((method, args) -> {
            if (method.equals("getTimeMult")) throw new IllegalStateException("old engine already disposed");
            return null;
        }));

        assertDoesNotThrow(bridge::close);

        assertNull(CoopBattleBridge.active());
        assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> { }));
    }

    @Test
    void lateCallbacksOnClosedBridgeDoNotReadEnginesSendTrafficOrRestartWorkers() throws Exception {
        var service = new RecordingNetService(CoopConnectionRole.HOST);
        var bridge = bridge(service);
        AtomicInteger callbacks = new AtomicInteger();
        bridge.setCombatInboundDrainer(callbacks::incrementAndGet);
        bridge.setRewardAssetSync(callbacks::incrementAndGet);
        put(bridge, "localBattleActive", true);
        bridge.close();
        CombatEngineAPI unreadable = engine((method, args) -> { throw new AssertionError("late engine read: " + method); });

        bridge.onCombatFrame(unreadable, 1000L);
        bridge.captureCombatInputEvents(unreadable, List.of());
        bridge.prepareDeploymentUi(unreadable);
        bridge.renderDeploymentButton(unreadable);
        bridge.tickCampaign(null, true, 1000L);
        bridge.handle(null);
        bridge.enqueueCombatInput("guest", null, 1000L);
        bridge.enqueueAuthorityFrameChunk("host", "not a packet", 0, 0, 1000L);
        bridge.onBattleOccurred(true);
        bridge.onPlayerEngagement("WIN");
        bridge.refreshDelegatedAssets();

        assertFalse(bridge.isAnyCoopBattleActive());
        assertFalse(bridge.guaranteedCampaignEscape());
        assertEquals(0, callbacks.get());
        assertTrue(service.sent.isEmpty());
        assertTrue(service.datagrams.isEmpty());
        assertNull(CoopBattleBridge.active());
    }

    @Test
    void ordinaryDisconnectedFrameDoesNotPermanentlyCloseTheRuntime() {
        var service = new RecordingNetService(CoopConnectionRole.GUEST);
        var bridge = bridge(service);
        service.connected = false;

        bridge.onCombatFrame(null, 1000L);

        assertSame(bridge, CoopBattleBridge.active());
        service.connected = true;
        bridge.tickCampaign(null, false, 2000L);
        assertSame(bridge, CoopBattleBridge.active(), "reconnect reuses the same non-disposed owner");
    }

    @Test
    void oldPumpCloseLeavesNewProbeAndBridgeInstalledAndBecomesDone() throws Exception {
        var oldService = new RecordingNetService(CoopConnectionRole.HOST);
        var old = new CoopNetPump(oldService, () -> 1000L);
        owners.add(old);
        var current = new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST), () -> 1000L);
        owners.add(current);
        var currentBridge = CoopBattleBridge.active();
        put(currentBridge, "localBattleActive", true);
        assertTrue(CoopOwnFleetProbe.battleActive());

        old.close();
        old.close();
        int previousTraffic = oldService.sent.size();
        old.advance(1f);

        assertTrue(old.isDone());
        assertFalse(current.isDone());
        assertSame(currentBridge, CoopBattleBridge.active());
        assertTrue(CoopOwnFleetProbe.battleActive());
        assertEquals(previousTraffic, oldService.sent.size(), "a retired campaign script cannot continue pumping");
        current.close();
        assertFalse(CoopOwnFleetProbe.battleActive());
    }

    @Test
    void pumpCloseDoesNotShutDownItsBorrowedTransport() {
        AtomicInteger shutdowns = new AtomicInteger();
        var service = new RecordingNetService(CoopConnectionRole.HOST) {
            @Override public void shutdown() { shutdowns.incrementAndGet(); }
        };
        var pump = new CoopNetPump(service, () -> 1000L);
        owners.add(pump);

        pump.close();
        pump.close();

        assertTrue(pump.isDone());
        assertEquals(0, shutdowns.get(), "the mod plugin owns final-leave and socket shutdown ordering");
    }

    private static void put(Object target, String name, Object value) throws Exception {
        coop.testing.CoopBattleStreamTestFields.set(target, name, value);
    }

    private static CombatEngineAPI engine(java.util.function.BiFunction<String, Object[], Object> answer) {
        return (CombatEngineAPI) Proxy.newProxyInstance(CoopBattleLifecycleTest.class.getClassLoader(),
                new Class<?>[]{CombatEngineAPI.class}, (proxy, method, arguments) -> {
                    Object result = answer.apply(method.getName(), arguments);
                    return result == null ? defaultValue(method.getReturnType()) : result;
                });
    }
}
