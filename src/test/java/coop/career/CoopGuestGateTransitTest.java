package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import coop.net.CoopMessageTransport;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CoopGuestGateTransitTest {
    private SettingsAPI priorSettings;

    @BeforeEach
    void installGameSettings() {
        priorSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
    }

    @AfterEach
    void restoreGameSettings() {
        Global.setSettings(priorSettings);
    }

    @Test
    void actualCallbackAndCanonicalScannedEndpointsAreRequired() {
        var f = new Fixture();
        var mirror = fleet(f.origin.location, new Vector2f());
        f.gates.attach();
        f.gates.reportFleetTransitingGate(mirror, f.origin.token, f.destination.token);
        f.gates.reportFleetTransitingGate(f.player, f.origin.token, f.decoy.token);
        f.gates.reportFleetTransitingGate(f.player, f.origin.token, f.unscanned.token);
        assertTrue(f.outbound.isEmpty());

        f.gates.reportFleetTransitingGate(f.player, f.origin.token, f.destination.token);
        assertEquals(1, f.outbound.size());
        var sent = f.outbound.get(0);
        f.gates.retryLocal(300L);
        assertEquals(List.of(sent, sent), f.outbound);
        f.gates.acknowledge(sent);
        f.gates.retryLocal(400L);
        assertEquals(2, f.outbound.size());
        f.gates.reset();
        f.gates.reportFleetTransitingGate(f.player, f.origin.token, f.destination.token);
        assertEquals(2, f.outbound.size());
        assertTrue(f.listeners.isEmpty());
    }

    @Test
    void confirmedArrivalIsScopedToOnePlayersCurrentLeaseAndCampaignTimestamp() {
        var f = new Fixture();
        var from = fleet(f.origin.location, new Vector2f());
        var to = fleet(f.destination.location, new Vector2f());
        var trip = trip(f.origin.id, f.destination.id);
        f.gates.observe("A", "old", from, 1000L);
        f.gates.observe("B", "b", from, 1000L);
        f.gates.observe("C", "c", from, 1000L);
        assertFalse(f.gates.confirm("A", "old", trip, 1010L));
        f.gates.observe("A", "new", to, 2000L);
        f.gates.observe("B", "b", to, 2000L);
        assertFalse(f.gates.confirm("A", "old", trip, 2020L));
        assertFalse(f.gates.confirm("A", "new", trip, 2020L), "old lease origin cannot prove a new lease's arrival");
        assertFalse(f.gates.confirm("C", "c", trip, 2020L), "another player's arrival cannot confirm the trip");

        f.stamp = 7L;
        f.gates.observe("A", "new", from, 3000L);
        assertFalse(f.gates.confirm("A", "new", trip, 3010L));
        f.stamp = 12L;
        f.gates.observe("A", "new", to, 4000L);
        assertTrue(f.gates.confirm("A", "new", trip, 4010L));
        assertTrue(f.gates.confirm("A", "new", trip, 4020L));
        assertFalse(f.gates.confirm("A", "new", new CoopGuestGateTransit.Trip(trip.id(), trip.to(), trip.from()), 4020L));
        var accepted = CoopGuestGateTransit.confirmed(f.sector, "A", 7L);
        assertEquals(List.of(new CoopGuestGateTransit.Transit(f.origin.token, f.destination.token, 7L)), accepted);
        assertTrue(CoopGuestGateTransit.confirmed(f.sector, "A", 8L).isEmpty());
        assertTrue(CoopGuestGateTransit.confirmed(f.sector, "B", 0L).isEmpty());
        assertTrue(CoopGuestGateTransit.confirmed(f.sector, "C", 0L).isEmpty());
    }

    @Test
    void unscannedOrDistantOrStaleWorldStateCannotConfirmAGateReceipt() {
        var f = new Fixture();
        var from = fleet(f.origin.location, new Vector2f());
        var to = fleet(f.destination.location, new Vector2f());
        f.gates.observe("A", "a", from, 1L);
        f.gates.observe("A", "a", to, 200L);
        assertFalse(f.gates.confirm("A", "a", trip(f.origin.id, f.destination.id), 20_000L));
        var distant = fleet(f.origin.location, new Vector2f(12_000f, 0f));
        f.gates.observe("A", "a", distant, 20_001L);
        f.gates.observe("A", "a", to, 20_100L);
        assertFalse(f.gates.confirm("A", "a", trip(f.origin.id, f.destination.id), 20_110L));
        f.gates.observe("A", "a", from, 20_500L);
        assertFalse(f.gates.confirm("A", "a", trip(f.origin.id, f.unscanned.id), 20_510L));
    }

    @Test
    void careerMessageRepliesToTheAuthenticatedTravellerOnly() {
        var f = new Fixture();
        var session = new CoopSessionState();
        session.startHost("Host");
        session.adoptLocalPlayerId("host");
        for (String who : List.of("A", "B")) {
            session.hostAcceptGuest(new CoopPlayerInfo(who, who), 3);
            session.hostAcceptHandshakeForPeer(who);
            session.recordHostSeedLockOfferForPeer(who, 1, "seed", "fingerprint");
            assertTrue(session.confirmPeerSeedLock(who));
        }
        session.releaseLobby();
        var router = new GateRoom(f, session, CoopConnectionRole.HOST);
        router.channel.setGuestGateTransportProof(player -> true);
        var trip = trip(f.origin.id, f.destination.id);
        var arrived = fleet(f.destination.location, new Vector2f());
        CoopGuestMirrorHandle.publish("A", f.player);
        try {
            String lease = router.lease("A");
            router.read("A", lease, "KANTA_GATE_TRANSIT", trip.wire());
            assertTrue(router.sent.isEmpty(), "departure alone cannot prove a transit");
            CoopGuestMirrorHandle.publish("A", arrived);
            f.stamp = 2;
            router.read("A", lease + "-old", "KANTA_GATE_TRANSIT", trip.wire());
            router.read("B", lease, "KANTA_GATE_TRANSIT", trip.wire());
            router.read("B", router.lease("B"), "KANTA_GATE_TRANSIT", trip.wire());
            assertTrue(router.sent.isEmpty());
            router.read("A", lease, "KANTA_GATE_TRANSIT", trip.wire());
            var reply = new LinkedHashMap<String, Object>(trip.wire());
            reply.put("kind", "KANTA_GATE_CONFIRMED");
            reply.put("lease", lease);
            assertEquals(List.of(new Delivery("A", reply)), router.sent);
            assertEquals(1, CoopGuestGateTransit.confirmed(f.sector, "A", 0L).size());
            assertTrue(CoopGuestGateTransit.confirmed(f.sector, "B", 0L).isEmpty());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", f.player);
            CoopGuestMirrorHandle.clearIfSame("A", arrived);
        }
    }

    @Test
    void careerMessageConfirmationClearsOnlyTheCurrentHostsMatchingTrip() {
        var f = new Fixture();
        var session = new CoopSessionState();
        session.startGuest("A");
        session.adoptLocalPlayerId("A");
        session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
        session.guestAcceptHandshake("room", "guest-lease");
        session.recordSeedLock(1, "seed", "fingerprint");
        session.releaseLobby();
        var router = new GateRoom(f, session, CoopConnectionRole.GUEST);
        String lease = "room|guest-lease";
        router.read("host", lease, "KANTA_GATE_CONFIRMED", Map.of());
        var gates = f.listeners.stream().filter(CoopGuestGateTransit.class::isInstance)
                .map(CoopGuestGateTransit.class::cast).findFirst().orElseThrow();
        gates.reportFleetTransitingGate(f.player, f.origin.token, f.destination.token);
        var outgoing = router.sent.get(0);
        assertEquals("host", outgoing.player());
        assertEquals("KANTA_GATE_TRANSIT", outgoing.body().get("kind"));
        router.read("B", lease, "KANTA_GATE_CONFIRMED", outgoing.body());
        router.read("host", lease + "-old", "KANTA_GATE_CONFIRMED", outgoing.body());
        gates.retryLocal(router.now);
        assertEquals(List.of(outgoing, outgoing), router.sent);
        router.read("host", lease, "KANTA_GATE_CONFIRMED", outgoing.body());
        gates.retryLocal(router.now);
        assertEquals(2, router.sent.size());
    }

    private record Delivery(String player, Map<String, Object> body) {}

    private static final class GateRoom {
        final CoopSessionState session;
        final CareerChannel channel;
        final List<Delivery> sent = new ArrayList<>();
        long now = 1_000L;
        long seq;

        GateRoom(Fixture f, CoopSessionState session, CoopConnectionRole role) {
            this.session = session;
            var transport = proxy(CoopMessageTransport.class, (method, args) -> switch (method) {
                case "role" -> role;
                case "isConnected", "isPeerConnected" -> true;
                case "nextSeq" -> ++seq;
                case "sendToPeerIfConnected" -> {
                    sent.add(new Delivery((String) args[0], CoopJson.parseObject(((CoopMessages.Message) args[1]).payloadJson())));
                    yield true;
                }
                default -> throw new AssertionError(method);
            });
            channel = new CareerChannel(transport, session, () -> now, () -> true, () -> f.sector);
        }

        String lease(String player) {
            return session.sessionId() + "|" + session.peerRegistry().peerSessionId(player);
        }

        void read(String sender, String lease, String kind, Map<String, Object> message) {
            now += 300;
            var body = new LinkedHashMap<>(message);
            body.put("lease", lease);
            body.put("kind", kind);
            channel.handle(CoopMessages.career(session.sessionId(), ++seq, now,
                    CoopNexCommandLedger.json(body)).withSenderId(sender));
        }
    }

    private static CoopGuestGateTransit.Trip trip(String from, String to) {
        return new CoopGuestGateTransit.Trip("1202c083-375a-4f88-90cf-2fd593e4392e", from, to);
    }

    private static CampaignFleetAPI fleet(LocationAPI location, Vector2f position) {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getContainingLocation" -> location;
            case "getLocation" -> position;
            default -> null;
        });
    }

    private static final class Fixture {
        final Map<String, Object> saved = new HashMap<>();
        final List<Object> listeners = new ArrayList<>();
        final Map<String, SectorEntityToken> objects = new HashMap<>();
        final Gate origin = new Gate("origin", true);
        final Gate destination = new Gate("destination", true);
        final Gate unscanned = new Gate("unscanned", false);
        final Gate decoy = new Gate("destination", true);
        final CampaignFleetAPI player = fleet(origin.location, new Vector2f());
        final List<CoopGuestGateTransit.Trip> outbound = new ArrayList<>();
        long stamp = 1L;
        final CampaignClockAPI campaignClock = proxy(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? stamp : null);
        final ListenerManagerAPI manager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { listeners.add(args[0]); yield null; }
            case "removeListener" -> { listeners.remove(args[0]); yield null; }
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerFleet" -> player;
            case "getPersistentData" -> saved;
            case "getListenerManager" -> manager;
            case "getEntityById" -> objects.get(args[0]);
            case "getMemoryWithoutUpdate" -> ApiProxies.memory(new HashMap<>(Map.of(
                    GateEntityPlugin.GATES_ACTIVE, true, GateEntityPlugin.PLAYER_CAN_USE_GATES, true)));
            case "getClock" -> campaignClock;
            default -> null;
        });
        final CoopGuestGateTransit gates = new CoopGuestGateTransit(sector, () -> 100L, outbound::add);

        Fixture() {
            for (var gate : List.of(origin, destination, unscanned)) objects.put(gate.id, gate.token);
        }
    }

    private static final class Gate {
        final String id;
        final LocationAPI location;
        final SectorEntityToken token;

        Gate(String id, boolean scanned) {
            this.id = id;
            var memory = ApiProxies.memory(new HashMap<>(Map.of(GateEntityPlugin.GATE_SCANNED, scanned)));
            var nativeGate = new GateEntityPlugin();
            location = proxy(LocationAPI.class, this::entity);
            token = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getRadius" -> 400f;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCustomPlugin" -> nativeGate;
                default -> null;
            });
        }

        private Object entity(String name, Object[] args) {
            return name.equals("getEntityById") && id.equals(args[0]) ? token : null;
        }
    }

    static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (method.getName().equals("equals")) return self == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(self);
            Object value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
