package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.handshake.CoopChecksum;
import coop.handshake.CoopHandshakeManifest;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import coop.session.CoopLobbyState;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.GraphWorld301;
import coop.testing.GraphWorld301.World;
import coop.testing.RecordingNetService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Finite tests of audited S4 native-save primitives through the production identity and
 * SeedSync/SEED_LOCK handlers. These do not replay a native save loader, renderer or sockets.
 * Campaign identity is explicit test scaffolding; physical rows retain all saved systems/bodies.
 *
 * Baseline: select only savedTemporaryLocationsReproduceBaselineFaultAndConvergeAfterFix with
 * -Dcoop301.expectBaselineFault=true. Final: run the entire class with the property absent/false.
 * The author writes this draft only; the integration owner compiles and executes both stages.
 */
class CoopTemporaryWorld301Test {
    private static final String HOST_FULL =
            "b7de3b57e3cbd336bc4bdc76a857feba6251c9760499aadd61f1dc8ceae70b44";
    private static final String GUEST_FULL =
            "d23d6785765ebc7b7e2fb97b54d20f4767eea5f5242f788e7454c730643038af";
    private static final String PERMANENT =
            "f928efc73432f373a89f8d881df64e095e47b860ac4df8e3e324621701db3162";
    private static final String SEED = "MN-220607366152335781";
    private static final String TEMPORARY_TAG = "temporary_location";
    private static final boolean EXPECT_BASELINE_FAULT =
            Boolean.getBoolean("coop301.expectBaselineFault");

    private SettingsAPI previousSettings;
    private SectorAPI previousSector;
    private final List<End> opened = new ArrayList<>();

    @BeforeEach void before() {
        previousSettings = Global.getSettings();
        previousSector = Global.getSector();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void after() {
        try {
            for (var end : opened) {
                end.world().use();
                end.pump().close();
            }
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            coop.ui.CoopSessionIntelFeed.uninstall();
        }
    }

    private static JSONObject fixture(String alias) throws Exception {
        String path = "/coop301/structure/" + alias + "-structure.json";
        try (var in = CoopTemporaryWorld301Test.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing audited fixture " + path);
            var value = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(alias, value.getString("alias"));
            assertEquals(alias.equals("S4-H") ? HOST_FULL : GUEST_FULL,
                    value.getString("expectedFullV3Fingerprint"));
            assertEquals(PERMANENT, value.getString("expectedPermanentV3Fingerprint"));
            assertEquals(243, value.getJSONArray("systems").length());
            assertEquals(1103, bodyCount(value));
            assertEquals(1, temporaryCount(value));
            return value;
        }
    }

    private static World world(JSONObject input) throws Exception {
        var value = new JSONObject(input.toString());
        if (!value.has("seedString")) value.put("seedString", SEED);
        if (!value.has("coopCampaignId"))
            value.put("coopCampaignId", "fixture301-shared-campaign");
        return new World(value);
    }

    private static CoopSectorFingerprint.Snapshot snapshot(World world) {
        world.use();
        var value = CoopSeedSync.currentSectorFingerprintSnapshot();
        assertTrue(value.isAvailable(), "a real physical capture must be available");
        assertTrue(value.canonical().startsWith("coop-structure-v3\n"));
        assertEquals(CoopChecksum.sha256Text(value.canonical()), value.fingerprint());
        assertEquals(CoopWorldIdentity.capture(world.sector).canonical(), value.canonical());
        return value;
    }

    private static void requireFinalRuntime() {
        assertFalse(EXPECT_BASELINE_FAULT,
                "baseline must select only savedTemporaryLocationsReproduceBaselineFaultAndConvergeAfterFix");
    }

    @Test void savedTemporaryLocationsReproduceBaselineFaultAndConvergeAfterFix() throws Exception {
        var hostData = fixture("S4-H");
        var guestData = fixture("S4-G");
        var host = snapshot(world(hostData));
        var guest = snapshot(world(guestData));
        if (EXPECT_BASELINE_FAULT) {
            assertEquals(HOST_FULL, host.fingerprint(), "exact 0.2.100 host fault");
            assertEquals(GUEST_FULL, guest.fingerprint(), "exact 0.2.100 guest fault");
            assertNotEquals(host.fingerprint(), guest.fingerprint());
            assertNotEquals(PERMANENT, host.fingerprint());
            assertNotEquals(PERMANENT, guest.fingerprint());
            assertEquals(243 + 1103, host.entryCount());
            assertEquals(243 + 1103, guest.entryCount());
        } else {
            assertEquals(PERMANENT, host.fingerprint());
            assertEquals(PERMANENT, guest.fingerprint());
            assertEquals(host.canonical(), guest.canonical());
            assertEquals(242 + 1102, host.entryCount());
            assertEquals(242 + 1102, guest.entryCount());
        }
        // Independent physical subset proves the saved permanent world itself agrees in BOTH
        // baseline and final. Only the explicitly tagged temporary location is removed here.
        removeTemporarySystems(hostData);
        removeTemporarySystems(guestData);
        assertEquals(242, hostData.getJSONArray("systems").length());
        assertEquals(1102, bodyCount(hostData));
        assertEquals(PERMANENT, snapshot(world(hostData)).fingerprint());
        assertEquals(PERMANENT, snapshot(world(guestData)).fingerprint());
    }

    @ParameterizedTest @ValueSource(strings = {"remove", "append", "mutate"})
    void temporaryLifecycleAndPhysicalShapeDoNotChangePermanentIdentity(String change) throws Exception {
        requireFinalRuntime();
        for (String alias : List.of("S4-H", "S4-G")) {
            var value = fixture(alias);
            changeTemporary(value, change);
            var changed = snapshot(world(value));
            assertEquals(PERMANENT, changed.fingerprint(), alias + ": " + change);
            assertEquals(242 + 1102, changed.entryCount());
        }
    }

    @Test void bothPermanentDeepSpacesKeepDistinctAddressesBesideTemporaryDeepSpace() throws Exception {
        requireFinalRuntime();
        var host = world(fixture("S4-H"));
        var guest = world(fixture("S4-G"));
        var h = CoopWorldIdentity.capture(host.sector);
        var g = CoopWorldIdentity.capture(guest.sector);
        var keys = new ArrayList<String>();
        int permanentDeep = 0;
        for (int i = 0; i < host.systems.size(); i++) {
            var row = host.definition.getJSONArray("systems").getJSONObject(i);
            if (!row.getString("systemId").equals("deep space")) continue;
            String key = h.locationKey(host.systems.get(i));
            assertFalse(keys.contains(key), "same native name cannot merge different places");
            keys.add(key);
            assertSame(host.systems.get(i), h.location(key));
            if (!temporary(row)) {
                permanentDeep++;
                assertEquals(key, g.locationKey(guest.systems.get(i)));
                assertSame(guest.systems.get(i), g.location(key));
            }
        }
        assertEquals(3, keys.size());
        assertEquals(2, permanentDeep, "both actual permanent deep spaces remain indexed");
        assertEquals(PERMANENT, h.fingerprint());
        assertEquals(PERMANENT, g.fingerprint());
    }

    @Test void malformedTemporaryGraphCannotBlockPermanentCaptureOrExposeItsAddresses() throws Exception {
        requireFinalRuntime();
        var value = fixture("S4-H");
        int temporaryIndex = firstTemporaryIndex(value);
        var planets = value.getJSONArray("systems").getJSONObject(temporaryIndex).getJSONArray("planets");
        // Two distinct native bodies have identical physical signatures: the temporary graph is
        // genuinely ambiguous, rather than merely having a different transient physical shape.
        planets.put(new JSONObject(planets.getJSONObject(0).toString()).put("id", "temporary301-ambiguous-body"));
        var loaded = world(value);
        var index = CoopWorldIdentity.capture(loaded.sector);
        assertEquals(PERMANENT, snapshot(loaded).fingerprint());
        assertEquals(242 + 1102, index.snapshot().entryCount());
        assertTemporaryAddressUnavailable(index, loaded, temporaryIndex);
    }

    @Test void identicalTemporaryGraphsAreBothUnavailableWithoutFirstWinsAddressing() throws Exception {
        requireFinalRuntime();
        var value = fixture("S4-H");
        int first = firstTemporaryIndex(value);
        var systems = value.getJSONArray("systems");
        systems.put(new JSONObject(systems.getJSONObject(first).toString()));
        int second = systems.length() - 1;
        var loaded = world(value);
        var index = CoopWorldIdentity.capture(loaded.sector);
        assertEquals(PERMANENT, snapshot(loaded).fingerprint());
        assertEquals(242 + 1102, index.snapshot().entryCount());
        assertTemporaryAddressUnavailable(index, loaded, first);
        assertTemporaryAddressUnavailable(index, loaded, second);
    }

    @Test void identicalPermanentGraphsStillInvalidateTheCapture() throws Exception {
        requireFinalRuntime();
        var value = fixture("S4-H");
        var systems = value.getJSONArray("systems");
        JSONObject permanentDeep = null;
        for (int i = 0; i < systems.length(); i++) {
            var row = systems.getJSONObject(i);
            if (row.getString("systemId").equals("deep space") && !temporary(row)) {
                permanentDeep = row;
                break;
            }
        }
        assertNotNull(permanentDeep);
        systems.put(new JSONObject(permanentDeep.toString()));
        var loaded = world(value);
        assertThrows(IllegalStateException.class, () -> CoopWorldIdentity.capture(loaded.sector));
        loaded.use();
        assertFalse(CoopSeedSync.currentSectorFingerprintSnapshot().isAvailable(),
                "permanent ambiguity must never be silently excluded like a transient location");
    }

    @ParameterizedTest @ValueSource(strings = {"invalid", "duplicate"})
    void deniedTemporaryExternalFocusCannotPassRawAliasesOrRedirectToPermanentBody(String mode) throws Exception {
        requireFinalRuntime();
        // The second focus ID intentionally collides with a real permanent planet's native ID.
        // Its stable/object mapping must survive while raw aliases fail closed in both directions.
        for (String centerId : List.of("temporary301-external-center", "planet_3_0")) {
            var data = GraphWorld301.minimal();
            var permanentOnly = world(data);
            var permanentIndex = CoopWorldIdentity.capture(permanentOnly.sector);
            String permanentBodyKey = permanentIndex.entityKey(permanentOnly.systems.get(0).getPlanets().get(1));
            var coordinates = new JSONArray(List.of(123000, 456000));
            var orbit = new JSONObject().put("class", "COrbt").put("focusId", centerId)
                    .put("radius", 4000).put("period", 100);
            var body = new JSONObject().put("id", "temporary301-orbit-body").put("type", "barren")
                    .put("isStar", false).put("radius", 120).put("orbit", orbit);
            var bodies = new JSONArray().put(body);
            if (mode.equals("invalid"))
                bodies.put(new JSONObject(body.toString()).put("id", "temporary301-duplicate-signature"));
            var temporary = new JSONObject().put("systemId", "temporary301-focus-zone")
                    .put("systemType", "DEEP_SPACE").put("anchor", coordinates)
                    .put("tags", new JSONArray().put(TEMPORARY_TAG)).put("planets", bodies)
                    .put("nativePrimaryStarId", "");
            data.getJSONArray("systems").put(temporary);
            if (mode.equals("duplicate")) data.getJSONArray("systems").put(new JSONObject(temporary.toString()));
            data.getJSONArray("externalFocusEntities").put(new JSONObject()
                    .put("systemId", "temporary301-focus-zone").put("systemAnchor", coordinates)
                    .put("id", centerId).put("location", new JSONArray(List.of(0, 0)))
                    .put("hasOrbit", false));
            var loaded = world(data);
            var index = CoopWorldIdentity.capture(loaded.sector);
            assertEquals(permanentIndex.canonical(), index.canonical());
            assertEquals(permanentIndex.snapshot().entryCount(), index.snapshot().entryCount());
            assertThrows(IllegalArgumentException.class, () -> index.toWireEntity(centerId), mode + ": " + centerId);
            assertThrows(IllegalArgumentException.class, () -> index.toLocalEntity(centerId), mode + ": " + centerId);
            var permanentPlanet = loaded.systems.get(0).getPlanets().get(1);
            assertEquals(permanentBodyKey, index.entityKey(permanentPlanet));
            assertSame(permanentPlanet, index.entity(permanentBodyKey));
            for (int i = 1; i < loaded.systems.size(); i++) {
                var system = loaded.systems.get(i);
                assertThrows(IllegalArgumentException.class, () -> index.locationKey(system));
                assertNotNull(system.getCenter());
                assertThrows(IllegalArgumentException.class, () -> index.entityKey(system.getCenter()));
            }
        }
    }

    private static void assertTemporaryAddressUnavailable(CoopWorldIdentity.Index index,
            World loaded, int position) {
        var system = loaded.systems.get(position);
        assertThrows(IllegalArgumentException.class, () -> index.locationKey(system));
        for (var body : system.getPlanets()) {
            assertThrows(IllegalArgumentException.class, () -> index.entityKey(body));
            assertThrows(IllegalArgumentException.class, () -> index.toWireEntity(body.getId()));
            if (body.getMarket() != null) {
                assertThrows(IllegalArgumentException.class, () -> index.marketKey(body.getMarket()));
                assertThrows(IllegalArgumentException.class, () -> index.toWireMarket(body.getMarket().getId()));
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {2, 3, 4})
    void twoThroughFourPlayersSeedLockDespiteIndependentTemporaryLocations(int players) throws Exception {
        requireFinalRuntime();
        var host = endpoint(world(fixture("S4-H")), CoopConnectionRole.HOST, hostState());
        var guests = new ArrayList<End>();
        String[] changes = {"remove", "append", "mutate"};
        for (int seat = 1; seat < players; seat++) {
            var input = fixture("S4-G");
            changeTemporary(input, changes[seat - 1]);
            var loaded = world(input);
            assertEquals(PERMANENT, snapshot(loaded).fingerprint());
            guests.add(register(host, "ABC".substring(seat - 1, seat), loaded));
        }
        for (var offer : offersForWholeLobby(host, guests)) exchange(host, offer, true);
        assertEquals(PERMANENT, host.state().sectorFingerprint());
        assertEquals(players - 1, host.state().peerRegistry().snapshot().size());
        assertTrue(host.state().peerRegistry().snapshot().stream()
                .allMatch(peer -> peer.seedLocked() && peer.handshakeValidated()));
        for (var guest : guests) assertEquals(PERMANENT, guest.state().sectorFingerprint());
    }

    static Stream<Arguments> permanentChanges() {
        var cases = new ArrayList<Arguments>();
        for (int players : List.of(2, 3, 4))
            for (String change : List.of("removeIceDeep", "removeRockDeep", "moveDeep",
                    "deepPlanet", "ordinaryPlanet"))
                cases.add(Arguments.of(players, change));
        return cases.stream();
    }

    @ParameterizedTest(name = "{0} players: permanent {1} remains a rejection")
    @MethodSource("permanentChanges")
    void permanentPhysicalChangesStillRejectAtSeedLock(int players, String change) throws Exception {
        requireFinalRuntime();
        var host = endpoint(world(fixture("S4-H")), CoopConnectionRole.HOST, hostState());
        var guests = new ArrayList<End>();
        for (int seat = 1; seat < players - 1; seat++)
            guests.add(register(host, "ABC".substring(seat - 1, seat), world(fixture("S4-G"))));
        var badData = fixture("S4-G");
        changePermanent(badData, change);
        var badWorld = world(badData);
        assertNotEquals(PERMANENT, snapshot(badWorld).fingerprint(), change);
        var wrong = register(host, "ABC".substring(players - 2, players - 1), badWorld);
        guests.add(wrong);
        var offers = offersForWholeLobby(host, guests);
        for (int i = 0; i < offers.size(); i++) exchange(host, offers.get(i), i < offers.size() - 1);
        assertTrue(wrong.state().handshakeRejectReason().startsWith("sectorFingerprint:"),
                wrong.state().handshakeRejectReason());
        for (int i = 0; i < guests.size() - 1; i++) {
            var good = guests.get(i);
            assertTrue(host.state().peerRegistry().find(good.state().localPlayerId()).orElseThrow().seedLocked());
            assertEquals(PERMANENT, good.state().sectorFingerprint());
            assertNotEquals(CoopLobbyState.REJECTED, good.state().connectionState());
        }
        if (players > 2) {
            assertEquals(PERMANENT, host.state().sectorFingerprint());
            assertTrue(host.state().handshakeValidated());
            assertTrue(host.state().peerRegistry().find(wrong.state().localPlayerId()).isEmpty());
        }
    }

    private static boolean temporary(JSONObject row) throws Exception {
        var tags = row.optJSONArray("tags");
        if (tags == null) return false;
        for (int i = 0; i < tags.length(); i++)
            if (TEMPORARY_TAG.equals(tags.getString(i))) return true;
        return false;
    }

    private static int temporaryCount(JSONObject value) throws Exception {
        int count = 0;
        var systems = value.getJSONArray("systems");
        for (int i = 0; i < systems.length(); i++) if (temporary(systems.getJSONObject(i))) count++;
        return count;
    }

    private static int firstTemporaryIndex(JSONObject value) throws Exception {
        var systems = value.getJSONArray("systems");
        for (int i = 0; i < systems.length(); i++) if (temporary(systems.getJSONObject(i))) return i;
        throw new AssertionError("no audited temporary system in fixture");
    }

    private static int bodyCount(JSONObject value) throws Exception {
        int count = 0;
        var systems = value.getJSONArray("systems");
        for (int i = 0; i < systems.length(); i++) count += systems.getJSONObject(i).getJSONArray("planets").length();
        return count;
    }

    private static void removeTemporarySystems(JSONObject value) throws Exception {
        var keep = new JSONArray();
        var systems = value.getJSONArray("systems");
        for (int i = 0; i < systems.length(); i++) {
            var row = systems.getJSONObject(i);
            if (!temporary(row)) keep.put(row);
        }
        value.put("systems", keep);
    }

    private static void changeTemporary(JSONObject value, String change) throws Exception {
        if (change.equals("remove")) {
            removeTemporarySystems(value);
            assertEquals(0, temporaryCount(value));
            return;
        }
        var systems = value.getJSONArray("systems");
        JSONObject row = null;
        for (int i = 0; i < systems.length(); i++)
            if (temporary(systems.getJSONObject(i))) { row = systems.getJSONObject(i); break; }
        assertNotNull(row);
        if (change.equals("append")) {
            row = new JSONObject(row.toString());
            systems.put(row);
        } else assertEquals("mutate", change);
        row.put("anchor", new JSONArray(List.of(15321.75, -43210.5)));
        row.put("systemId", "temporary301-alternate-location");
        row.put("systemType", "NEBULA");
        row.put("nativePrimaryStarId", "");
        row.put("planets", new JSONArray().put(new JSONObject().put("id", "temporary301-body")
                .put("type", "gas_giant").put("isStar", false).put("radius", 999.25)));
        assertEquals(change.equals("append") ? 2 : 1, temporaryCount(value));
    }

    private static void changePermanent(JSONObject value, String change) throws Exception {
        var systems = value.getJSONArray("systems");
        for (int i = 0; i < systems.length(); i++) {
            var row = systems.getJSONObject(i);
            if (temporary(row)) continue;
            var planets = row.getJSONArray("planets");
            if (change.equals("ordinaryPlanet") && row.getString("systemId").equals("corvus")) {
                var planet = planets.getJSONObject(1);
                assertFalse(planet.getBoolean("isStar"));
                planet.put("radius", planet.getDouble("radius") + 17.5);
                return;
            }
            if (!row.getString("systemId").equals("deep space")) continue;
            String bodyId = planets.getJSONObject(0).getString("id");
            if ((change.equals("removeIceDeep") && bodyId.equals("nameless_ice_giant"))
                    || (change.equals("removeRockDeep") && bodyId.equals("nameless_rock"))) {
                var keep = new JSONArray();
                for (int n = 0; n < systems.length(); n++) if (n != i) keep.put(systems.getJSONObject(n));
                value.put("systems", keep);
                return;
            }
            if (change.equals("moveDeep")) {
                var anchor = row.getJSONArray("anchor");
                anchor.put(0, anchor.getDouble(0) + 321.5);
                return;
            }
            if (change.equals("deepPlanet")) {
                planets.getJSONObject(0).put("type", "lava");
                return;
            }
        }
        fail("no permanent fixture row changed for " + change);
    }

    private record End(World world, RecordingNetService net, CoopSessionState state, CoopNetPump pump) {}
    private record Pending(End guest, CoopMessages.Message request) {}

    private static CoopHandshakeManifest manifest() {
        return new CoopHandshakeManifest("0.98a-RC8", "0.2.101", "fixture", List.of());
    }

    private End endpoint(World world, CoopConnectionRole role, CoopSessionState state) {
        world.use();
        var net = new RecordingNetService(role, 3);
        // Production constructor chooses actual SeedSync providers; no fingerprint supplier stub.
        var pump = new CoopNetPump(net, state, () -> 1000L, CoopTemporaryWorld301Test::manifest, () -> false);
        var result = new End(world, net, state, pump);
        opened.add(result);
        return result;
    }

    private static CoopSessionState hostState() {
        var ids = new AtomicLong();
        var state = new CoopSessionState(() -> "H301-" + ids.incrementAndGet());
        state.startHost("H");
        return state;
    }

    private static CoopSessionState guestState(String name) {
        var ids = new AtomicLong();
        var state = new CoopSessionState(() -> name + "301-" + ids.incrementAndGet());
        state.startGuest(name);
        return state;
    }

    private static void frame(End end) { end.world().use(); end.pump().advance(0f); }

    private End register(End host, String name, World input) {
        var state = guestState(name);
        String id = state.localPlayerId();
        host.state().hostAcceptGuest(new CoopPlayerInfo(id, name), 3);
        host.net().connectedPeerIds.add(id);
        String session = host.state().hostAcceptHandshakeForPeer(id);
        String lease = host.state().peerRegistry().peerSessionId(id);
        state.guestAcceptLobby(host.state().provisionalLobbyId(),
                new CoopPlayerInfo(host.state().localPlayerId(), "H"));
        state.guestAcceptHandshake(session, lease);
        var guest = endpoint(input, CoopConnectionRole.GUEST, state);
        guest.net().remoteSenderId = host.state().localPlayerId();
        return guest;
    }

    private static List<Pending> offersForWholeLobby(End host, List<End> guests) {
        assertEquals(guests.size(), host.state().peerRegistry().snapshot().size());
        assertTrue(host.state().peerRegistry().snapshot().stream()
                .allMatch(peer -> peer.handshakeValidated() && !peer.seedLocked() && !peer.hasSeedLockOffer()));
        host.net().remoteSenderId = guests.get(0).state().localPlayerId();
        frame(host);
        frame(host);
        var primary = host.net().sent.stream().filter(message -> message.type() == CoopMessages.Type.SEED_LOCK_REQUEST)
                .findFirst().orElseThrow(() -> new AssertionError("no primary SEED_LOCK offer"));
        var offers = new ArrayList<Pending>();
        for (int i = 0; i < guests.size(); i++) {
            var guest = guests.get(i);
            String id = guest.state().localPlayerId();
            var request = i == 0 ? primary : host.net().strictRoutes.getOrDefault(id, List.of()).stream()
                    .filter(message -> message.type() == CoopMessages.Type.SEED_LOCK_REQUEST)
                    .findFirst().orElseThrow(() -> new AssertionError("no per-peer SEED_LOCK offer for " + id));
            assertTrue(host.state().peerRegistry().find(id).orElseThrow().hasSeedLockOffer());
            offers.add(new Pending(guest, request));
        }
        return offers;
    }

    private static void exchange(End host, Pending pending, boolean accept) throws Exception {
        var guest = pending.guest();
        guest.net().inbound.add(pending.request().withSenderId(host.state().localPlayerId()));
        frame(guest);
        var response = guest.net().lastOfType(accept
                ? CoopMessages.Type.SEED_LOCK_ACK : CoopMessages.Type.SEED_LOCK_REJECT);
        String id = guest.state().localPlayerId();
        host.net().remoteSenderId = id;
        host.net().inbound.add(response.withSenderId(id));
        frame(host);
        if (accept) {
            assertNotNull(guest.state().seedLong());
            assertTrue(host.state().peerRegistry().find(id).orElseThrow().seedLocked());
            assertEquals(PERMANENT, CoopMessages.payload(response).requiredString("sectorFingerprint"));
            assertEquals(CoopMessages.payload(pending.request()).requiredString("sectorFingerprint"),
                    CoopMessages.payload(response).requiredString("sectorFingerprint"));
        } else {
            assertEquals(CoopLobbyState.REJECTED, guest.state().connectionState());
            assertNull(guest.state().seedLong());
            assertTrue(guest.net().sent.stream().noneMatch(message -> message.type() == CoopMessages.Type.SEED_LOCK_ACK));
        }
    }
}
