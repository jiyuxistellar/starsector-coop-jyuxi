package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.impl.campaign.abilities.FractureJumpAbility;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import coop.fleet.CoopFleetSnapshotFactory;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotStore;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopTransverseTravelTest {
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private static final String CAMPAIGN = "transverse-campaign";
    private static final String A = "guest-player", B = "second-guest";
    private static final String HYPER = "hyperspace";
    private static final float WINDUP = 0.6f;

    private static final class Traveller {
        float fuel;
        int transitions, fuelCharges;
        boolean inTransition;
        LocationAPI location;
        SectorEntityToken arrival;
        final Vector2f position = new Vector2f(1000f, 1000f);
        final Map<String, Object> data = new HashMap<>();
        final FractureJumpAbility ability = new FractureJumpAbility();
        final StarSystemAPI system;
        final LocationAPI hyper;
        final SectorAPI sector;
        final CampaignFleetAPI fleet;

        Traveller(String id, float systemX, float startingFuel, boolean startsInHyper) {
            fuel = startingFuel;
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "convertToDays" -> args[0];
                case "getSecondsPerDay" -> 1f;
                default -> null;
            });
            var memory = memory(new HashMap<>());
            var ui = proxy(CampaignUIAPI.class, (name, args) -> null);
            var depot = proxy(CargoStackAPI.class, (name, args) -> switch (name) {
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "isCommodityStack" -> true;
                case "getCommodityId" -> Commodities.FUEL;
                case "getSize" -> fuel;
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getFuel" -> fuel;
                case "getStacksCopy" -> fuel > 0 ? List.of(depot) : List.of();
                case "removeFuel" -> { fuelCharges++; fuel = Math.max(0, fuel - (float) args[0]); yield null; }
                default -> null;
            });
            var logistics = proxy(FleetLogisticsAPI.class, (name, args) ->
                    name.equals("getFuelCostPerLightYear") ? 7f : null);
            var dynamic = proxy(DynamicStatsAPI.class, (name, args) -> null);
            var stats = proxy(MutableFleetStatsAPI.class, (name, args) -> name.equals("getDynamic") ? dynamic : null);
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> List.of());
            var center = proxy(SectorEntityToken.class, (name, args) -> name.equals("getLocation") ? new Vector2f() : null);
            system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getLocation" -> new Vector2f(systemX, 0f);
                case "getCenter" -> center;
                case "createToken" -> token(systemForToken(), (float) args[0], (float) args[1]);
                default -> null;
            });
            var well = proxy(NascentGravityWellAPI.class, (name, args) -> switch (name) {
                case "getLocation" -> new Vector2f(1000f, 1000f);
                case "getTarget" -> token(system, 200f, 300f);
                default -> null;
            });
            hyper = proxy(LocationAPI.class, (name, args) -> switch (name) {
                case "getId" -> HYPER;
                case "isHyperspace" -> true;
                case "getEntities" -> List.of(well);
                case "createToken" -> token(hyperForToken(), (float) args[0], (float) args[1]);
                default -> null;
            });
            location = startsInHyper ? hyper : system;
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> "local-" + id;
                case "getAbility" -> Abilities.TRANSVERSE_JUMP.equals(args[0]) ? ability : null;
                case "getAbilities" -> Map.of(Abilities.TRANSVERSE_JUMP, ability);
                case "isAlive", "isPlayerFleet" -> true;
                case "isInHyperspace" -> location == hyper;
                case "isInHyperspaceTransition" -> inTransition;
                case "getContainingLocation" -> location;
                case "getLocation" -> position;
                case "getVelocity" -> new Vector2f();
                case "getLogistics" -> logistics;
                case "getCargo" -> cargo;
                case "getStats" -> stats;
                case "getFleetData" -> fleetData;
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> fleet;
                case "getCampaignUI" -> ui;
                case "getPersistentData" -> data;
                case "getCurrentLocation" -> location;
                case "getMemory", "getMemoryWithoutUpdate" -> memory;
                case "getClock" -> clock;
                case "getHyperspace" -> hyper;
                case "doHyperspaceTransition" -> {
                    assertSame(fleet, args[0]);
                    assertSame(fleet, args[1]);
                    arrival = ((JumpPointAPI.JumpDestination) args[2]).getDestination();
                    inTransition = true;
                    transitions++;
                    yield null;
                }
                default -> null;
            });
            use();
            CoopSeedSync.storeCampaignId(CAMPAIGN);
            ability.init(Abilities.TRANSVERSE_JUMP, fleet);
        }

        private StarSystemAPI systemForToken() { return system; }
        private LocationAPI hyperForToken() { return hyper; }
        private static SectorEntityToken token(LocationAPI where, float x, float y) {
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getLocation" -> new Vector2f(x, y);
                case "getContainingLocation" -> where;
                default -> null;
            });
        }

        void use() { Global.setSector(sector); }
        void start() { use(); ability.pressButton(); }
        void tick(float amount) { use(); ability.advance(amount); }
        void arrive() {
            assertTrue(inTransition);
            position.set(arrival.getLocation());
            location = arrival.getContainingLocation();
            inTransition = false;
        }

        CoopGuestSnapshot archive(String player, long now) {
            use();
            return CoopGuestSnapshotFactory.capture(sector, "session-a", player, player, CAMPAIGN, "seed-a", now);
        }
    }

    @BeforeEach void setUp() {
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        var spec = proxy(AbilitySpecAPI.class, (name, args) -> switch (name) {
            case "getActivationDays" -> .4f;
            case "getDurationDays" -> .001f;
            case "getDeactivationDays" -> .1f;
            case "getDeactivationCooldown" -> .5f;
            default -> null;
        });
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getAbilitySpec" -> spec;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
    }

    @AfterEach void tearDown() {
        CoopGuestSnapshotStore.clear();
        coop.ui.CoopSessionIntelFeed.uninstall();
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void twoIndependentNativeDestinationsAndFuelReceiptsReachTheAuthority() throws Exception {
        var a = new Traveller("a-system", 6000f, 14f, false);
        var b = new Traveller("b-system", -8000f, 4f, true);
        a.start();
        b.start();
        a.tick(WINDUP);
        b.tick(WINDUP);
        assertSame(a.hyper, a.arrival.getContainingLocation());
        assertTrue(a.arrival.getLocation().x > 6000f);
        assertSame(b.system, b.arrival.getContainingLocation());
        assertEquals(200f, distance(b.arrival.getLocation(), new Vector2f(200f, 300f)), .01f);
        a.arrive();
        b.arrive();
        assertEquals(1, a.fuelCharges);
        assertEquals(0, b.fuelCharges);
        assertEquals(HYPER, CoopFleetSnapshotFactory.captureLocalPlayer(a.sector, A, "A").locationId());
        assertEquals("b-system", CoopFleetSnapshotFactory.captureLocalPlayer(b.sector, B, "B").locationId());

        var imageA = a.archive(A, 1_000);
        var imageB = b.archive(B, 1_000);
        var host = new Traveller("host-system", 0, 33, false);
        var session = activeHostSession();
        session.hostAcceptGuest(new CoopPlayerInfo(B, "B"), 2);
        session.hostAcceptHandshakeForPeer(B);
        session.recordHostSeedLockOfferForPeer(B, SEED, "seed-a", "fingerprint-a");
        assertTrue(session.confirmPeerSeedLock(B));
        session.releaseLobby();
        var wire = new RecordingNetService(CoopConnectionRole.HOST, 2);
        wire.connectedPeerIds.addAll(List.of(A, B));
        try (var pump = new CoopNetPump(wire, session, () -> 1_000L)) {
            acceptArchive(pump, B, 3, imageB);
            acceptArchive(pump, A, 3, imageA);
            assertArchive(A, HYPER, 7f);
            assertArchive(B, "b-system", 4f);
            assertEquals(33f, host.fuel);
        }
    }

    @Test void insufficientFuelInitiallyForEachGuestLeavesTheOriginalSystemAndCargo() throws Exception {
        var a = new Traveller("a-system", 6000f, 6f, false);
        var b = new Traveller("b-system", -8000f, 4f, false);
        a.start();
        b.start();
        a.tick(WINDUP);
        b.tick(WINDUP);
        assertEquals(0, a.transitions);
        assertEquals(0, b.transitions);
        assertEquals(0, a.fuelCharges + b.fuelCharges);
        assertEquals("a-system", a.archive(A, 1_000).getLocationId());
        assertEquals("b-system", b.archive(B, 1_000).getLocationId());
        assertEquals(6f, a.fuel);
        assertEquals(4f, b.fuel);
    }

    @Test void disconnectBetweenButtonPressAndFirstWindupTickCancelsOnlyThatGuestsJump() throws Exception {
        var a = new Traveller("a-system", 6000f, 14f, false);
        var b = new Traveller("b-system", -8000f, 11f, false);
        var session = activeGuestSession();
        session.releaseLobby();
        var wire = new RecordingNetService(CoopConnectionRole.GUEST);
        a.use();
        try (var pump = new CoopNetPump(wire, session, () -> 1_000L)) {
            detectConnection(pump);
            a.start();
            b.start();
            a.use();
            assertTrue(a.ability.showProgressIndicator());
            assertFalse(a.ability.isInProgress());
            wire.connected = false;
            detectConnection(pump);
            assertFalse(a.ability.showProgressIndicator(), "connection loss must clear the queued native jump");
            a.tick(WINDUP);
            assertEquals(0, a.transitions);
            assertEquals(0, a.fuelCharges);
            assertEquals(14f, a.fuel);
            assertSame(a.system, a.location);
            b.tick(WINDUP);
            b.arrive();
            assertEquals(1, b.transitions);
            assertEquals(4f, b.fuel);
            a.use();
        }
    }

    @Test void aJumpAlreadyCommittedByTheGuestIsNotChargedAgainAtTheDropEdge() throws Exception {
        var guest = new Traveller("departing-system", 6000f, 14f, false);
        var session = activeGuestSession();
        session.releaseLobby();
        var wire = new RecordingNetService(CoopConnectionRole.GUEST);
        try (var pump = new CoopNetPump(wire, session, () -> 1_000L)) {
            detectConnection(pump);
            guest.start();
            guest.tick(WINDUP);
            assertTrue(guest.inTransition);
            wire.connected = false;
            detectConnection(pump);
            guest.arrive();
            guest.tick(WINDUP);
            assertEquals(HYPER, guest.archive(A, 1_100).getLocationId());
            assertEquals(1, guest.transitions);
            assertEquals(1, guest.fuelCharges);
            assertEquals(7f, guest.fuel);
        }
    }

    @Test void arrivalPublishesFuelAndLocationImmediatelyWithoutAnInFlightImage() throws Exception {
        var guest = new Traveller("departing-system", 6000f, 14f, false);
        var session = activeGuestSession();
        session.releaseLobby();
        var wire = new RecordingNetService(CoopConnectionRole.GUEST);
        var now = new AtomicLong(1_000);
        try (var pump = new CoopNetPump(wire, session, now::get)) {
            publishArchive(pump);
            var before = wire.lastOfType(CoopMessages.Type.GUEST_SNAPSHOT);
            assertEquals("departing-system", decodeArchive(before).getLocationId());
            guest.start();
            guest.tick(WINDUP);
            now.set(1_200);
            publishArchive(pump);
            assertSame(before, wire.lastOfType(CoopMessages.Type.GUEST_SNAPSHOT));
            guest.arrive();
            now.set(1_300);
            publishArchive(pump);
            var after = wire.lastOfType(CoopMessages.Type.GUEST_SNAPSHOT);
            assertNotSame(before, after, "the movement tick must not outrun the fuel archive by the normal 30 second cadence");
            assertEquals(HYPER, decodeArchive(after).getLocationId());
            assertEquals(7f, archivedFuel(decodeArchive(after)), .001f);
            now.set(1_400);
            publishArchive(pump);
            assertSame(after, wire.lastOfType(CoopMessages.Type.GUEST_SNAPSHOT));
        }
    }

    private static float distance(Vector2f a, Vector2f b) {
        return Vector2f.sub(a, b, new Vector2f()).length();
    }

    private static void acceptArchive(CoopNetPump pump, String actor, long sequence, CoopGuestSnapshot archive) throws Exception {
        var handle = CoopNetPump.class.getDeclaredMethod("handleGuestSnapshot", CoopMessages.Message.class);
        handle.setAccessible(true);
        handle.invoke(pump, CoopMessages.guestSnapshot("session-a", sequence, 1_000, archive.encodeBody()).withSenderId(actor));
    }

    private static void assertArchive(String player, String location, float fuel) {
        var accepted = CoopGuestSnapshotStore.latest(player);
        assertNotNull(accepted);
        assertEquals(location, accepted.getLocationId());
        assertEquals(fuel, archivedFuel(accepted), .001f);
    }

    private static double archivedFuel(CoopGuestSnapshot archive) {
        return archive.getCargo().stream().filter(item -> Commodities.FUEL.equals(item.getId()))
                .findFirst().orElseThrow().getQuantity();
    }

    private static CoopGuestSnapshot decodeArchive(CoopMessages.Message packet) {
        return CoopGuestSnapshot.decodeBody(CoopMessages.requiredPayloadString(packet, "body"));
    }

    private static void publishArchive(CoopNetPump pump) throws Exception {
        var send = CoopNetPump.class.getDeclaredMethod("maybeSendGuestSnapshot");
        send.setAccessible(true);
        send.invoke(pump);
    }

    private static void detectConnection(CoopNetPump pump) throws Exception {
        var field = CoopNetPump.class.getDeclaredField("primaryRecovery");
        field.setAccessible(true);
        ((CoopPrimaryRecoveryFlow) field.get(pump)).detectPeerDisconnect();
    }
}
