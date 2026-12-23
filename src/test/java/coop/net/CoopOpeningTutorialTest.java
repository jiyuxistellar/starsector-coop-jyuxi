package coop.net;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.tutorial.CampaignTutorialScript;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.ui.HintPanelAPI;
import coop.handshake.CoopHandshakeManifest;
import coop.newgame.CoopOpeningTutorial;
import coop.seed.CoopSeedSync;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.time.CoopTimeLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.net.CoopMessages.Type.*;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopOpeningTutorialTest {
    private static final String SEED = "flight-seed", FINGERPRINT = "flight-fingerprint";
    private static final String HOST = "host-player", GUEST = "guest-player";
    private final SectorAPI previous = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void setStockSettings() { Global.setSettings(coop.testing.ApiProxies.whiteSettings()); }

    @AfterEach void restoreGlobals() {
        Global.setSector(previous);
        Global.setSettings(previousSettings);
    }

    @Test void hostAndGuestCanConnectBeforeEitherNativeMissionExists() {
        try (var host = new Seat(CoopConnectionRole.HOST); var guest = new Seat(CoopConnectionRole.GUEST)) {
            connectDuringFlight(host, guest);
            host.createNativeMission();
            guest.createNativeMission();
            var hostMission = host.originalMission();
            var guestMission = guest.originalMission();
            assertDistinctOriginalMissions(hostMission, guestMission);

            // INIT already exists, but stock still needs the player to toggle the transponder.
            host.advance();
            guest.advance();
            assertTrue(CoopOpeningTutorial.waitsForLocalFlight(host.sector));
            assertFalse(host.paused);
            assertFalse(guest.paused);
            assertEquals(0, host.count(SEED_LOCK_REQUEST));

            host.finishNativeFlight();
            host.advance();
            assertTrue(host.paused);
            assertEquals(1, host.count(SEED_LOCK_REQUEST));
            host.sendLast(SEED_LOCK_REQUEST, guest);
            guest.advance();
            assertEquals(0, guest.count(SEED_LOCK_ACK));
            assertNull(guest.session.seedLong());
            assertFalse(guest.paused);
            assertFalse(guest.pump.connectingDialogRequestedForTest());

            guest.finishNativeFlight();
            guest.advance();
            assertEquals(123L, guest.session.seedLong());
            assertEquals(1, guest.count(SEED_LOCK_ACK));
            guest.sendLast(SEED_LOCK_ACK, host);
            host.advance();
            guest.advance();
            assertTrue(host.session.peerRegistry().find(GUEST).orElseThrow().seedLocked());
            assertTrue(host.pump.lobbyDialogRequestedForTest());
            assertSame(hostMission, host.originalMission());
            assertSame(guestMission, guest.originalMission());
            assertEquals(1, guest.count(SEED_LOCK_ACK));
        }
    }

    @Test void guestCanFinishFirstAndBothWaitIfARequiredOriginalEntityIsMissing() {
        try (var host = new Seat(CoopConnectionRole.HOST); var guest = new Seat(CoopConnectionRole.GUEST)) {
            connectDuringFlight(host, guest);
            guest.createNativeMission();
            guest.finishNativeFlight();
            guest.advance();
            assertTrue(guest.paused);
            assertEquals(0, guest.count(SEED_LOCK_ACK));

            host.createNativeMission();
            host.finishNativeFlight();
            var original = host.sites.remove("galatia_jump_point_fringe");
            host.advance();
            assertEquals(0, host.count(SEED_LOCK_REQUEST));
            assertFalse(host.paused);
            host.sites.put("galatia_jump_point_fringe", original);
            host.advance();
            host.sendLast(SEED_LOCK_REQUEST, guest);
            guest.advance();
            assertEquals(1, guest.count(SEED_LOCK_ACK));
            assertDistinctOriginalMissions(host.originalMission(), guest.originalMission());
        }
    }

    @Test void aDelayedSeedOfferCannotCrossAReplacedConnectionOrAnUnrelatedSession() {
        try (var host = new Seat(CoopConnectionRole.HOST); var guest = new Seat(CoopConnectionRole.GUEST)) {
            connectDuringFlight(host, guest);
            host.createNativeMission();
            host.finishNativeFlight();
            host.advance();
            var oldOffer = host.net.lastOfType(SEED_LOCK_REQUEST).withSenderId(HOST);
            guest.receive(oldOffer);
            guest.receive(CoopMessages.seedLockRequest("another-session", 88, 100, 3, SEED, FINGERPRINT,
                    "another-campaign", true).withSenderId(HOST));
            guest.receive(oldOffer.withSenderId("unexpected-host"));
            guest.advance();
            assertEquals(0, guest.count(SEED_LOCK_ACK));
            assertNull(guest.session.seedLong());

            guest.net.connectionGeneration++;
            guest.advance();
            guest.createNativeMission();
            guest.finishNativeFlight();
            guest.advance();
            assertNull(guest.session.seedLong());
            assertEquals(0, guest.count(SEED_LOCK_ACK));
            assertNull(guest.save.get("test-campaign"));

            host.net.connectionGeneration++;
            host.advance();
            guest.sendLast(LOBBY_HELLO, host);
            host.advance();
            host.sendLast(LOBBY_ACCEPT, guest);
            guest.advance();
            guest.sendLast(HANDSHAKE_MANIFEST, host);
            host.advance();
            host.sendLast(HANDSHAKE_RESULT, guest);
            host.sendLast(SEED_LOCK_REQUEST, guest);
            guest.advance();
            assertEquals(1, guest.count(SEED_LOCK_ACK));
            assertNotNull(guest.save.get("test-campaign"));
        }
    }

    @Test void skippedOrGeneratedCampaignDoesNotNeedTutorialObjects() {
        var flags = memory(new HashMap<>());
        var sector = proxy(SectorAPI.class, (name, args) -> "getMemoryWithoutUpdate".equals(name) ? flags : null);
        flags.set("$spacerStart", true);
        assertFalse(CoopOpeningTutorial.waitsForLocalFlight(sector));
        assertTrue(flags.getBoolean("$spacerStart"));
    }

    @Test void launcherCanOpenTheSocketBeforeTheOriginalMissionAppears() {
        try (var host = new Seat(CoopConnectionRole.HOST)) {
            host.flags.unset(CoopNetStartupConfig.HOST_PORT_PROPERTY);
            var property = CoopNetStartupConfig.HOST_PORT_PROPERTY;
            var prior = System.setProperty(property, "27015");
            try {
                host.advance();
            } finally {
                if (prior == null) System.clearProperty(property);
                else System.setProperty(property, prior);
            }
            assertEquals(CoopConnectionRole.HOST, host.net.role());
            assertFalse(host.paused);
            assertNull(host.originalMission());
            assertFalse(host.pump.lobbyDialogRequestedForTest());
        }
    }

    private static void connectDuringFlight(Seat host, Seat guest) {
        host.advance();
        guest.advance();
        assertEquals(CoopConnectionRole.HOST, host.net.role());
        assertEquals(CoopConnectionRole.GUEST, guest.net.role());
        assertNull(host.originalMission());
        assertNull(guest.originalMission());
        assertEquals(1, host.notices.size());
        assertEquals(1, guest.notices.size());
        assertFalse(host.flags.contains("coop.hostPort"));
        assertFalse(guest.flags.contains("coop.connectHost"));
        assertFalse(host.paused);
        assertFalse(guest.paused);
        guest.sendLast(LOBBY_HELLO, host);
        host.advance();
        host.sendLast(LOBBY_ACCEPT, guest);
        guest.advance();
        guest.sendLast(HANDSHAKE_MANIFEST, host);
        host.advance();
        host.sendLast(HANDSHAKE_RESULT, guest);
        guest.advance();
        assertTrue(host.session.handshakeValidated());
        assertTrue(guest.session.handshakeValidated());
        assertFalse(host.pump.lobbyDialogRequestedForTest());
        assertFalse(guest.pump.connectingDialogRequestedForTest());
        assertNull(host.session.seedLong());
        assertNull(guest.session.seedLong());
    }

    private static void assertDistinctOriginalMissions(TutorialMissionIntel host, TutorialMissionIntel guest) {
        assertNotNull(host);
        assertNotNull(guest);
        assertEquals(TutorialMissionIntel.class, host.getClass());
        assertEquals(TutorialMissionIntel.class, guest.getClass());
        assertNotSame(host, guest);
        assertNotSame(host.getMainContact(), guest.getMainContact());
    }

    private static final class Flight extends CampaignTutorialScript {
        Flight(StarSystemAPI system) { super(system); }

        void createOriginalMission() {
            ancyra = (PlanetAPI) system.getEntityById("ancyra");
            orbitalResetDone = true;
            stage = CampaignTutorialStage.SHOW_LAY_IN_COURSE_DIALOG;
            elapsed = 1;
            advance(1);
        }

        void finishWithTransponder() {
            stage = CampaignTutorialStage.WAIT_TRANSPONDER_USE;
            advance(1);
        }
    }

    private static final class Seat implements AutoCloseable {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, SectorEntityToken> sites = new HashMap<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<TutorialMissionIntel> intel = new ArrayList<>();
        final List<String> notices = new ArrayList<>();
        final MemoryAPI flags = memory(new HashMap<>());
        final CoopSessionState session = new CoopSessionState();
        final RecordingNetService net;
        final CoopNetPump pump;
        final StarSystemAPI system;
        final SectorAPI sector;
        final Flight flight;
        boolean paused;
        boolean transponder;

        Seat(CoopConnectionRole role) {
            boolean hosting = role == CoopConnectionRole.HOST;
            net = new RecordingNetService(role) {
                private CoopConnectionRole currentRole = CoopConnectionRole.NONE;
                @Override public CoopConnectionRole role() { return currentRole; }
                @Override public void startHost(int port) { currentRole = CoopConnectionRole.HOST; }
                @Override public void connect(String host, int port) { currentRole = CoopConnectionRole.GUEST; }
            };
            net.connectionGeneration = 4;
            net.connectedPeerIds.add(hosting ? GUEST : HOST);
            if (hosting) flags.set("coop.hostPort", 27015);
            else {
                flags.set("coop.connectHost", "local-transport-fixture");
                flags.set("coop.connectPort", 27015);
            }
            system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getEntityById" -> sites.get(args[0]);
                case "getAllEntities" -> List.copyOf(sites.values());
                case "hasTag" -> Tags.SYSTEM_CUT_OFF_FROM_HYPER.equals(args[0]);
                case "getId" -> "galatia";
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "addIntel" -> {
                    if (args[0] instanceof TutorialMissionIntel mission) intel.add(mission);
                    yield null;
                }
                case "getIntel" -> args == null || args[0] == TutorialMissionIntel.class ? intel : List.of();
                default -> null;
            });
            var faction = proxy(FactionAPI.class, (name, args) -> "createRandomPerson".equals(name) ? newContact() : null);
            var hints = proxy(HintPanelAPI.class, (name, args) -> null);
            var ui = proxy(CampaignUIAPI.class, (name, args) -> switch (name) {
                case "getHintPanel" -> hints;
                case "addMessage" -> { if (args[0] instanceof String msg) notices.add(msg); yield null; }
                case "showInteractionDialog" -> args[0] instanceof InteractionDialogPlugin
                        && args[0].getClass().getSimpleName().equals("TutorialLayInCourseDialogPluginImpl");
                default -> null;
            });
            var ability = proxy(AbilityPlugin.class,
                    (name, args) -> "isActive".equals(name) && transponder);
            var fleetData = proxy(FleetDataAPI.class, (name, args) ->
                    "getMembersListCopy".equals(name) ? List.of() : null);
            var fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getAbility" -> ability;
                case "getFleetData" -> fleetData;
                case "getLocation" -> new Vector2f(10, 0);
                case "getContainingLocation" -> system;
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (name, args) -> null);
            var characterMemory = memory(new HashMap<>());
            var character = proxy(CharacterDataAPI.class,
                    (name, args) -> "getMemoryWithoutUpdate".equals(name) ? characterMemory : null);
            var listeners = proxy(ListenerManagerAPI.class, (name, args) ->
                    "getListeners".equals(name) ? List.of() : null);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getStarSystem" -> system;
                case "getAllLocations" -> List.of(system);
                case "getStarSystems" -> List.of(system);
                case "getMemoryWithoutUpdate" -> flags;
                case "getPersistentData" -> save;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getIntelManager" -> manager;
                case "getFaction" -> faction;
                case "getPlayerFleet" -> fleet;
                case "getCharacterData" -> character;
                case "getListenerManager" -> listeners;
                case "getCampaignUI" -> ui;
                case "getClock" -> clock;
                case "isPaused" -> paused;
                case "setPaused" -> { paused = (boolean) args[0]; yield null; }
                default -> null;
            });
            Global.setSector(sector);
            flight = new Flight(system);
            scripts.add(flight);
            pump = new CoopNetPump(net, session, () -> 1_000_000L,
                    () -> new CoopHandshakeManifest("0.98a-RC8", "flight", "flight", "fixture", List.of()),
                    () -> false, () -> new CoopSeedSync.SeedData(123L, SEED, FINGERPRINT),
                    () -> FINGERPRINT, () -> SEED, new CoopTimeLock(),
                    () -> (String) save.get("test-campaign"), id -> save.put("test-campaign", id),
                    () -> false, () -> "", () -> false);
            pump.setLocalPlayerIdStoreForTest(() -> hosting ? HOST : GUEST, id -> {});
            pump.setPortMapperFactory(port -> CoopPortMapper.startOffline(port, () -> 1_000_000L));
        }

        void createNativeMission() {
            Global.setSector(sector);
            var directory = proxy(CommDirectoryAPI.class, (name, args) -> null);
            var market = proxy(MarketAPI.class, (name, args) -> "getCommDirectory".equals(name) ? directory : null);
            for (String id : List.of("ancyra", "pontus", "tetra", "derinkuyu_station", "galatia_probe",
                    "galatia_jump_point_alpha", "galatia_jump_point_fringe", "tutorial_security_detachment", "ancyra_relay")) {
                var tokenMemory = memory(new HashMap<>());
                var type = List.of("ancyra", "pontus", "tetra").contains(id) ? PlanetAPI.class : SectorEntityToken.class;
                sites.put(id, proxy(type, (name, args) -> switch (name) {
                    case "getLocation" -> new Vector2f();
                    case "getMarket" -> market;
                    case "getFaction" -> sector.getFaction("hegemony");
                    case "getMemoryWithoutUpdate" -> tokenMemory;
                    default -> null;
                }));
            }
            flight.createOriginalMission();
            assertEquals("INIT", flags.get(TutorialMissionIntel.TUT_STAGE));
            assertFalse(flight.isDone());
        }

        void finishNativeFlight() {
            Global.setSector(sector);
            transponder = true;
            flight.finishWithTransponder();
            assertTrue(flight.isDone());
        }

        TutorialMissionIntel originalMission() { return CoopOpeningTutorial.originalMission(sector); }
        void advance() {
            Global.setSector(sector);
            pump.advance(.016f);
            assertEquals(0, pump.frameFailureCount());
        }
        long count(CoopMessages.Type type) {
            return net.sent.stream().filter(message -> message.type() == type).count();
        }
        void sendLast(CoopMessages.Type type, Seat recipient) {
            assertNotNull(session.localPlayerId());
            recipient.receive(net.lastOfType(type).withSenderId(session.localPlayerId()));
        }
        void receive(CoopMessages.Message message) {
            net.inbound.add(CoopMessages.decode(CoopMessages.encode(message)));
        }
        @Override public void close() { Global.setSector(sector); pump.close(); }
    }

    private static PersonAPI newContact() {
        var flags = memory(new HashMap<>());
        return proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getNameString" -> "Galatia station commander";
            case "getMemoryWithoutUpdate" -> flags;
            default -> null;
        });
    }
}
