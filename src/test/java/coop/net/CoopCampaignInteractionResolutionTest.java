package coop.net;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.fleet.*;
import coop.interaction.*;
import coop.testing.*;
import org.junit.jupiter.api.*;

import java.util.*;
import java.util.concurrent.atomic.*;

import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;

/** Actual pump paths with engine-shaped APIs; counts native world lookups, not predicted FPS. */
class CoopCampaignInteractionResolutionTest {
    SettingsAPI oldSettings; SectorAPI oldSector; FactoryAPI oldFactory;
    final List<CoopNetPump> pumps = new ArrayList<>();
    @BeforeEach void setup() {
        oldSettings = Global.getSettings(); oldSector = Global.getSector(); oldFactory = Global.getFactory();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setFactory(api(FactoryAPI.class, (n, a) -> n.equals("createCargo") ? api(CargoAPI.class, (m, b) -> null) : null));
    }
    @AfterEach void restore() {
        for (var pump : pumps) pump.close();
        Global.setSettings(oldSettings); Global.setSector(oldSector); Global.setFactory(oldFactory);
    }
    static Object invoke(CoopNetPump pump, String name, Class<?>[] types, Object... args) throws Exception {
        var m = CoopNetPump.class.getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(pump, args);
    }
    static CoopInteractionGate gate(CoopNetPump pump) throws Exception {
        var f = CoopNetPump.class.getDeclaredField("interactionGate"); f.setAccessible(true); return (CoopInteractionGate) f.get(pump);
    }
    final class Scene {
        final AtomicLong now = new AtomicLong(1000);
        final AtomicInteger lookups = new AtomicInteger(), blocks = new AtomicInteger();
        final Map<String, SectorEntityToken> entities = new HashMap<>();
        final RecordingNetService service;
        final CoopNetPump pump;
        final SectorAPI sector;
        Scene(boolean host) {
            var ui = api(CampaignUIAPI.class, (n, a) -> { if (n.equals("setDisallowPlayerInteractionsForOneFrame")) blocks.incrementAndGet(); return null; });
            var saved = new HashMap<String, Object>();
            sector = api(SectorAPI.class, (n, a) -> switch (n) {
                case "getEntityById" -> { lookups.incrementAndGet(); yield entities.get(a[0]); }
                case "getCampaignUI" -> ui;
                case "getPersistentData" -> saved;
                default -> null;
            });
            Global.setSector(sector);
            service = new RecordingNetService(host ? CoopConnectionRole.HOST : CoopConnectionRole.GUEST);
            pump = new CoopNetPump(service, host ? TestSessions.activeHostSession() : TestSessions.activeGuestSession(), now::get);
            pumps.add(pump);
        }
        void frame() throws Exception { invoke(pump, "syncInteractionGate", new Class<?>[0]); }
        void claim(String id) throws Exception { gate(pump).applyAccepted(new CoopInteractionClaim(id, "another-player", "encounter", 1)); }
    }

    @Test void postBattleHostFleetIdAvoidsWorldScansWhileBlockingEveryFrame() throws Exception {
        var scene = new Scene(false);
        var registry = new CoopFleetMirrorRegistry(() -> new CoopNpcMirror() {
            public void applySnapshot(CoopNpcFleetSnapshot s, double t) {}
            public void applyMotion(CoopNpcFleetMotion m, double t) {}
            public void dispose() {}
        }, scene.now::get);
        var npc = CoopNpcFleetSnapshot.create("9908", "pirates", "fleet", "corvus", 0, 0, 0, 0,
                true, CoopSensorSync.Profile.UNKNOWN, "", List.of());
        registry.applySet(CoopNpcFleetSetSnapshot.create(List.of(npc)), 0);
        scene.pump.installNpcFleetRegistryForTest(registry);
        scene.claim("9908");
        for (int i = 0; i < 60; i++) { scene.now.addAndGet(16); scene.frame(); }
        assertEquals(0, scene.lookups.get(), "host mirror ids are not native guest ids");
        assertEquals(60, scene.blocks.get(), "world-input guard is still asserted every frame");
        gate(scene.pump).release("9908", "another-player"); scene.frame();
        assertEquals(60, scene.blocks.get(), "released claim immediately stops blocking");
        registry.disposeAll(); scene.claim("9908"); scene.frame();
        assertEquals(1, scene.lookups.get(), "departed mirror membership is not retained");
    }

    @Test void unknownPostBattleIdBoundsMissesAndResetReconnectsWithFreshResolution() throws Exception {
        var scene = new Scene(false); scene.claim("missing-host-id");
        for (int i = 0; i < 60; i++) { scene.now.set(1000 + i * 16); scene.frame(); }
        assertEquals(4, scene.lookups.get(), "one miss per 250 ms rather than twice per frame");
        assertEquals(60, scene.blocks.get());
        scene.service.connected = false; scene.frame();
        scene.service.connected = true; scene.claim("missing-host-id"); scene.frame();
        assertEquals(5, scene.lookups.get(), "same-sector reconnect clears old misses");
    }

    @Test void aWarmMissCannotBypassFreshMarketNormalizationAndExclusiveOwnership() throws Exception {
        var scene = new Scene(true);
        invoke(scene.pump, "interactionMarketTarget", new Class<?>[]{SectorAPI.class, String.class}, scene.sector, "station");
        var primary = new SectorEntityToken[1];
        var market = api(MarketAPI.class, (n, a) -> n.equals("getId") ? "jangala" : n.equals("getPrimaryEntity") ? primary[0] : null);
        primary[0] = api(SectorEntityToken.class, (n, a) -> n.equals("getId") ? "planet" : n.equals("getMarket") ? market : null);
        var station = api(SectorEntityToken.class, (n, a) -> n.equals("getId") ? "station" : n.equals("getMarket") ? market : null);
        scene.entities.put("station", station); scene.entities.put("planet", primary[0]);
        invoke(scene.pump, "arbitrateInteractionClaim", new Class<?>[]{CoopMessages.Message.class},
                CoopMessages.interactionClaim("session-a", 1, 1000, "station", "station", "guest-player").withSenderId("guest-player"));
        invoke(scene.pump, "arbitrateInteractionClaim", new Class<?>[]{CoopMessages.Message.class},
                CoopMessages.interactionClaim("session-a", 2, 1000, "planet", "planet", "B").withSenderId("B"));
        assertEquals("guest-player", gate(scene.pump).holderOf("planet"));
        assertNull(gate(scene.pump).holderOf("station"));
        assertEquals(1, scene.service.sent.stream().filter(m -> m.type() == CoopMessages.Type.INTERACTION_ACCEPT).count());
        assertEquals(1, scene.service.sent.stream().filter(m -> m.type() == CoopMessages.Type.INTERACTION_REJECT).count());
        assertEquals(3, scene.lookups.get(), "execution performs fresh native lookup despite warm miss");
    }
}
