package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignEntityPickerListener;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI.JumpDestination;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyMagecGate;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.util.Misc;
import coop.career.fixtures.CareerEngineFixture;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import coop.net.CoopMessageTransport;
import coop.seed.CoopSeedSync;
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
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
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
    void temporaryJanusPassageUsesOnlyTheOriginalRouteAndRestoresBothEndsAfterReload() throws Exception {
        var prior = Global.getSector();
        var priorFactory = Global.getFactory();
        try {
            var host = new Fixture();
            var guest = new Fixture();
            host.flags.clear();
            guest.flags.clear();
            Global.setSector(host.sector);
            Global.setFactory(CareerEngineFixture.factory());
            host.currentLocation = host.destination.location;
            var mission = new MagecMission(host.origin.token, host.destination.token);
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.GO_TO_MAGEC_GATE);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            mission.connectWithEnteredLocation(GAAtTheGates.Stage.GO_TO_MAGEC_GATE, GAAtTheGates.Stage.ZAL_TO_GALATIA, host.destination.location);
            host.saved.put(NativeCareerMissions.REFERENCES, Map.of("the-original", mission));
            CareerBoard.table(host.saved, "owners").put("the-original", "A");
            host.flags.put("$gaATG_ref", mission);
            host.flags.put("$gaATG_foundZal", true);
            CoopGuestMirrorHandle.publish("A", fleet(host.origin.location, new Vector2f()), Map.of());
            CoopGuestMirrorHandle.publish("B", fleet(host.destination.location, new Vector2f()), Map.of());
            CoopGuestMirrorHandle.publish("C", fleet(host.origin.location, new Vector2f()), Map.of());
            var authority = new AcademyMagecPassage(host.sector, "H", "authority");
            AcademyMagecPassage.resume(host.sector, "H", "the-original", mission);
            mission.checkStageChangesAndTriggers(null, null);
            assertEquals(GAAtTheGates.Stage.GO_TO_MAGEC_GATE, mission.getCurrentStage(), "host and B reaching Galatia do not move A's mission");
            assertNull(authority.offer("H", host.player));
            assertNull(authority.offer("B", CoopGuestMirrorHandle.current("B")));
            assertNull(authority.offer("C", CoopGuestMirrorHandle.current("C")));
            var permit = authority.offer("A", CoopGuestMirrorHandle.current("A"));
            assertNotNull(permit);
            assertEquals(permit, authority.offer("A", CoopGuestMirrorHandle.current("A")));
            assertFalse(authority.acceptArrival("A", permit, CoopGuestMirrorHandle.current("A")));
            assertFalse(authority.acceptArrival("B", permit, CoopGuestMirrorHandle.current("B")));
            var reversed = new AcademyMagecPassage.Route(permit.mission(), "A", permit.to(), permit.from());
            assertFalse(authority.acceptArrival("A", reversed, CoopGuestMirrorHandle.current("A")));

            var local = new AcademyMagecPassage(guest.sector, "H", "room.A");
            local.receive("B", permit, true);
            assertNull(local.guestDestination(guest.origin.token));
            local.receive("A", permit, true);
            assertNull(local.guestDestination(guest.decoy.token));
            assertSame(guest.destination.token, local.guestDestination(guest.origin.token));
            assertTrue(local.departed(guest.origin.token, guest.destination.token));
            assertFalse(local.departed(guest.origin.token, guest.destination.token));
            assertTrue(local.pending("A").isEmpty());
            assertNull(local.guestDestination(guest.origin.token));

            // Both sides recreate their channels before the world frame arrives.
            authority = new AcademyMagecPassage(host.sector, "H", "authority");
            local = new AcademyMagecPassage(guest.sector, "H", "room.A");
            guest.localFleet = fleet(guest.destination.location, new Vector2f());
            assertEquals(List.of(permit), local.pending("A"));
            assertTrue(local.pending("B").isEmpty());
            assertFalse(authority.acceptArrival("A", permit, fleet(host.destination.location, new Vector2f(4000f, 0f))));
            assertFalse(host.flags.containsKey(AcademyMagecPassage.USED_GATE));
            CoopGuestMirrorHandle.publish("A", fleet(host.destination.location, new Vector2f()), Map.of());
            var session = new CoopSessionState();
            session.startHost("Host");
            session.adoptLocalPlayerId("H");
            for (String player : List.of("A", "B", "C")) {
                session.hostAcceptGuest(new CoopPlayerInfo(player, player), 3);
                session.hostAcceptHandshakeForPeer(player);
                session.recordHostSeedLockOfferForPeer(player, 1, "seed", "fingerprint");
                assertTrue(session.confirmPeerSeedLock(player));
            }
            session.releaseLobby();
            var room = new GateRoom(host, session, CoopConnectionRole.HOST);
            room.channel.setGuestGateTransportProof(player -> true);
            room.read("A", room.lease("A") + "-old", AcademyMagecPassage.ARRIVAL, permit.wire());
            room.read("B", room.lease("B"), AcademyMagecPassage.ARRIVAL, permit.wire());
            room.read("C", room.lease("C"), AcademyMagecPassage.ARRIVAL, permit.wire());
            assertTrue(room.sent.isEmpty());
            room.read("A", room.lease("A"), AcademyMagecPassage.ARRIVAL, permit.wire());
            assertEquals(1, room.sent.size());
            assertEquals("A", room.sent.get(0).player());
            assertEquals(AcademyMagecPassage.CONFIRMED, room.sent.get(0).body().get("kind"));
            assertEquals(GAAtTheGates.Stage.ZAL_TO_GALATIA, mission.getCurrentStage());
            assertEquals(Boolean.TRUE, host.flags.get(AcademyMagecPassage.USED_GATE));
            assertFalse(host.flags.containsKey(GateEntityPlugin.GATES_ACTIVE));
            assertFalse(guest.flags.containsKey(GateEntityPlugin.PLAYER_CAN_USE_GATES));
            assertTrue(authority.acceptArrival("A", permit, null));
            local.acknowledge(permit);
            assertTrue(local.pending("A").isEmpty());
            assertEquals("A", CareerBoard.table(host.saved, "owners").get("the-original"));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(prior);
            Global.setFactory(priorFactory);
        }
    }

    @Test void theOriginalPilotCanScanAnUnvisitedMagecGateAndDepartWithoutActivatingTheRoom() throws Exception {
        var previousSector = Global.getSector();
        var previousFactory = Global.getFactory();
        try {
            var host = new Fixture();
            var guest = new Fixture();
            host.flags.clear();
            guest.flags.clear();
            host.origin.token.getMemoryWithoutUpdate().unset(GateEntityPlugin.GATE_SCANNED);
            host.destination.token.getMemoryWithoutUpdate().unset(GateEntityPlugin.GATE_SCANNED);
            guest.origin.token.getMemoryWithoutUpdate().unset(GateEntityPlugin.GATE_SCANNED);
            guest.destination.token.getMemoryWithoutUpdate().unset(GateEntityPlugin.GATE_SCANNED);
            Global.setSector(host.sector);
            Global.setFactory(CareerEngineFixture.factory());
            var mission = new MagecMission(host.origin.token, host.destination.token);
            mission.setMissionId("gaATG");
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.GO_TO_MAGEC_GATE);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            mission.connectWithEnteredLocation(GAAtTheGates.Stage.GO_TO_MAGEC_GATE, GAAtTheGates.Stage.ZAL_TO_GALATIA, host.destination.location);
            host.saved.put(NativeCareerMissions.REFERENCES, Map.of("the-original", mission));
            CareerBoard.table(host.saved, "owners").put("the-original", "A");
            host.flags.put("$gaATG_ref", mission);
            host.flags.put("$gaATG_foundZal", true);
            assertTrue(AcademyMagecPassage.prepareDeparture(host.sector, mission));
            CoopGuestMirrorHandle.publish("A", fleet(host.origin.location, new Vector2f()), Map.of());
            CoopGuestMirrorHandle.publish("B", fleet(host.origin.location, new Vector2f()), Map.of());
            var authority = new AcademyMagecPassage(host.sector, "H", "authority");
            AcademyMagecPassage.resume(host.sector, "H", "the-original", mission);
            var permit = authority.offer("A", CoopGuestMirrorHandle.current("A"));
            assertNotNull(permit);
            assertEquals("false", authority.grantMessage(permit).get("sourceScanned"));
            assertNull(authority.offer("B", CoopGuestMirrorHandle.current("B")));
            assertFalse(authority.acceptArrival("A", permit, fleet(host.destination.location, new Vector2f())));
            var local = new AcademyMagecPassage(guest.sector, "H", "room.A");
            local.receive("A", permit, false);
            assertEquals(permit, local.guestScanRequest(guest.origin.token));
            assertNull(local.guestScanRequest(guest.decoy.token));
            assertNull(local.guestDestination(guest.origin.token));

            var session = new CoopSessionState();
            session.startHost("Host");
            session.adoptLocalPlayerId("H");
            for (String player : List.of("A", "B")) {
                session.hostAcceptGuest(new CoopPlayerInfo(player, player), 3);
                session.hostAcceptHandshakeForPeer(player);
                session.recordHostSeedLockOfferForPeer(player, 1, "seed", "fingerprint");
                assertTrue(session.confirmPeerSeedLock(player));
            }
            session.releaseLobby();
            var room = new GateRoom(host, session, CoopConnectionRole.HOST);
            room.channel.setGuestGateTransportProof(player -> true);
            room.read("B", room.lease("B"), AcademyMagecPassage.SCAN, permit.wire());
            room.read("A", room.lease("A") + "-old", AcademyMagecPassage.SCAN, permit.wire());
            assertTrue(room.sent.isEmpty());
            room.read("A", room.lease("A"), AcademyMagecPassage.SCAN, permit.wire());
            room.read("A", room.lease("A"), AcademyMagecPassage.SCAN, permit.wire());
            assertEquals(2, room.sent.size());
            assertEquals(1, host.worldMemory.getInt(GateEntityPlugin.NUM_GATES_SCANNED));
            assertEquals(Set.of(host.origin.token), GateEntityPlugin.getGateData().scanned);
            assertFalse(host.worldMemory.getBoolean(GateEntityPlugin.GATES_ACTIVE));
            var confirmation = room.sent.get(0).body();
            assertEquals(AcademyMagecPassage.GRANT, confirmation.get("kind"));
            assertEquals("true", confirmation.get("sourceScanned"));

            Global.setSector(guest.sector);
            local = new AcademyMagecPassage(guest.sector, "H", "room.A");
            local.receive("A", AcademyMagecPassage.Route.read(confirmation), true);
            assertSame(guest.destination.token, local.guestDestination(guest.origin.token));
            assertSame(guest.destination.token, local.guestDestination(guest.origin.token));
            assertNull(local.guestScanRequest(guest.origin.token));
            assertEquals(1, guest.worldMemory.getInt(GateEntityPlugin.NUM_GATES_SCANNED));
            assertEquals(Set.of(guest.origin.token), GateEntityPlugin.getGateData().scanned);
            assertFalse(guest.worldMemory.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));
            assertTrue(local.departed(guest.origin.token, guest.destination.token));
            Global.setSector(host.sector);
            CoopGuestMirrorHandle.publish("A", fleet(host.destination.location, new Vector2f()), Map.of());
            room.read("A", room.lease("A"), AcademyMagecPassage.ARRIVAL, permit.wire());
            assertEquals(GAAtTheGates.Stage.ZAL_TO_GALATIA, mission.getCurrentStage());
            assertTrue(host.worldMemory.getBoolean(AcademyMagecPassage.USED_GATE));
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
        }
    }

    @Test
    void temporaryGateDialogUsesNativeFuelCostOnceAndJumpsToItsGrantedGate() {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        var f = new Fixture();
        Global.setSector(f.sector);
        float oldFuelMultiplier = Misc.GATE_FUEL_COST_MULT;
        try {
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 0f;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            Misc.GATE_FUEL_COST_MULT = 1f;
            f.flags.clear();
            var session = new CoopSessionState();
            session.startGuest("Guest A");
            session.adoptLocalPlayerId("A");
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("room", "lease-A");
            session.recordSeedLock(1, "seed", "fingerprint");
            session.releaseLobby();
            var room = new GateRoom(f, session, CoopConnectionRole.GUEST);
            CoopCareerIntel.attach(f.sector, room.channel);
            var route = new AcademyMagecPassage.Route("original", "A", f.origin.id, f.destination.id);
            var grant = new LinkedHashMap<>(route.wire());
            grant.put("sourceScanned", "true");
            room.read("host", "room|lease-A", AcademyMagecPassage.GRANT, grant);
            var jumpHistory = new ArrayList<SectorEntityToken>();
            f.jump = (gate, destination) -> {
                assertSame(f.origin.token, gate);
                jumpHistory.add(destination.getDestination());
            };
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> f.origin.token;
                case "getTextPanel" -> proxy(com.fs.starfarer.api.campaign.TextPanelAPI.class, (method, input) -> null);
                default -> null;
            });
            int cost = GateCMD.computeFuelCost(f.destination.token);
            assertTrue(cost > 0);
            f.fuel = cost - 1;
            var command = new CoopAcademyMagecGate();
            var select = List.of(new Misc.Token("select", Misc.TokenType.LITERAL));
            assertFalse(command.execute("coopAcademyMagecTransit", dialog, select, Map.of()));
            assertTrue(jumpHistory.isEmpty());
            assertEquals((float) (cost - 1), f.fuel);
            f.fuel = cost + 3;
            assertTrue(command.execute("coopAcademyMagecTransit", dialog, select, Map.of()));
            assertEquals(List.of(f.destination.token), jumpHistory);
            assertEquals(3f, f.fuel);
            assertFalse(command.execute("coopAcademyMagecTransit", dialog, select, Map.of()));
            assertEquals(3f, f.fuel);
            assertFalse(f.flags.containsKey(GateEntityPlugin.GATES_ACTIVE));
        } finally {
            Misc.GATE_FUEL_COST_MULT = oldFuelMultiplier;
            Global.setSettings(oldSettings);
            Global.setSector(oldSector);
        }
    }

    private static final class MagecMission extends GAAtTheGates {
        MagecMission(SectorEntityToken from, SectorEntityToken to) {
            magecGate = from;
            galatiaGate = to;
        }
    }

    @Test
    void theLateGuestUsesTheStockGatePickerAndReopensTheSameTripAfterReconnecting() {
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        float oldFuelMultiplier = Misc.GATE_FUEL_COST_MULT;
        try {
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 0f;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            Misc.GATE_FUEL_COST_MULT = 1f;
            var host = new Fixture();
            var late = new Fixture();
            host.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "same-sector");
            late.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "same-sector");
            host.flags.put("$gaATG_missionCompleted", true);
            late.flags.clear();
            late.origin.token.getMemoryWithoutUpdate().unset(GateEntityPlugin.GATE_SCANNED);
            late.destination.token.getMemoryWithoutUpdate().unset(GateEntityPlugin.GATE_SCANNED);
            assertFalse(late.sector.getMemoryWithoutUpdate().getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));
            Global.setSector(host.sector);
            GateEntityPlugin.getGateData().scanned.addAll(List.of(host.origin.token, host.destination.token));
            var sync = new HashMap<String, Object>();
            var hostTransfers = new CareerTransfers(host.saved, "host");
            new JanusGateAccess(host.sector).snapshot("C", Map.of(), sync,
                    new CareerEntitlements(host.saved, hostTransfers, null), true);
            Global.setSector(late.sector);
            new JanusGateAccess(late.sector).receive("C", sync);
            assertTrue(late.sector.getMemoryWithoutUpdate().getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));

            var clock = new AtomicLong(1_000L);
            String hostScope = "same-sector|H|H";
            String guestScope = "same-sector|H|C";
            var authority = new CoopGuestGateTransit(host.sector, clock::get, unused -> fail(), hostScope, 60_000);
            var guest = new CoopGuestGateTransit(late.sector, clock::get, late.outbound::add, guestScope, 60_000);
            guest.attach();
            host.stamp = 60L;
            authority.observe("C", "original", fleet(host.origin.location, new Vector2f()), clock.get());
            authority.observe("A", "a", fleet(host.unscanned.location, new Vector2f()), clock.get());
            authority.observe("B", "b", fleet(host.destination.location, new Vector2f()), clock.get());
            var picker = new AtomicReference<CampaignEntityPickerListener>();
            var opened = new ArrayList<>();
            var jumps = new ArrayList<SectorEntityToken>();
            late.jump = (from, to) -> {
                assertSame(late.origin.token, from);
                jumps.add(to.getDestination());
                late.playerLocation = to.getDestination().getContainingLocation();
            };
            var dialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> late.origin.token;
                case "showCampaignEntityPicker" -> {
                    opened.addAll((List<?>) args[4]);
                    picker.set((CampaignEntityPickerListener) args[5]);
                    yield null;
                }
                default -> null;
            });
            var command = new GateCMD();
            assertTrue(command.execute("gateOptionsActivate", dialog,
                    List.of(new Misc.Token("selectDestination", Misc.TokenType.LITERAL)), Map.of()));
            assertEquals(List.of(late.destination.token), opened);
            int cost = GateCMD.computeFuelCost(late.destination.token);
            assertTrue(cost > 0);
            late.fuel = cost - 1;
            assertFalse(picker.get().canConfirmSelection(late.destination.token));
            assertTrue(late.outbound.isEmpty());
            late.fuel = cost + 3;
            assertTrue(picker.get().canConfirmSelection(late.destination.token));
            picker.get().pickedEntity(late.destination.token);
            assertEquals(3f, late.fuel);
            assertEquals(List.of(late.destination.token), jumps);
            assertSame(late.destination.location, late.player.getContainingLocation());
            assertEquals(1, late.outbound.size());
            var trip = late.outbound.get(0);
            assertFalse(authority.confirm("C", "original", trip, 1050L));
            authority.reset();
            guest.reset();
            clock.set(16_000L);
            var restored = new CoopGuestGateTransit(late.sector, clock::get, late.outbound::add, guestScope, 60_000);
            restored.retryLocal(clock.get());
            assertEquals(List.of(trip, trip), late.outbound);
            new CoopGuestGateTransit(late.sector, clock::get, late.outbound::add, "different-sector|H|C", 60_000).retryLocal(clock.get());
            assertEquals(2, late.outbound.size());
            host.stamp = 61L;
            var resumed = new CoopGuestGateTransit(host.sector, clock::get, unused -> fail(), hostScope, 60_000);
            var after = fleet(host.destination.location, new Vector2f());
            resumed.observe("C", "reconnected", after, clock.get());
            resumed.observe("B", "b", after, clock.get());
            assertFalse(resumed.confirm("C", "original", trip, clock.get()));
            assertFalse(resumed.confirm("B", "b", trip, clock.get()));
            assertTrue(resumed.confirm("C", "reconnected", trip, clock.get()));
            assertTrue(resumed.confirm("C", "reconnected", trip, clock.get()));
            restored.acknowledge(trip);
            restored.retryLocal(clock.get());
            assertEquals(2, late.outbound.size());
            assertEquals(List.of(new CoopGuestGateTransit.Transit(host.origin.token, host.destination.token, 60L)),
                    CoopGuestGateTransit.confirmed(host.sector, "C", 60L));
            for (var player : List.of("H", "A", "B")) assertTrue(CoopGuestGateTransit.confirmed(host.sector, player, 0).isEmpty());
            assertEquals(3f, late.fuel);
        } finally {
            Misc.GATE_FUEL_COST_MULT = oldFuelMultiplier;
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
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
        float fuel;
        LocationAPI playerLocation = origin.location;
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getFuel" -> fuel;
            case "removeFuel" -> { fuel -= ((Number) args[0]).floatValue(); yield null; }
            case "addFuel" -> { fuel += ((Number) args[0]).floatValue(); yield null; }
            default -> null;
        });
        final CampaignFleetAPI player = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getContainingLocation" -> playerLocation;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f();
            case "getCargo" -> cargo;
            case "getLogistics" -> proxy(FleetLogisticsAPI.class, (method, input) -> method.equals("getFuelCostPerLightYear") ? 10f : null);
            default -> null;
        });
        final com.fs.starfarer.api.campaign.comm.IntelManagerAPI intel = CareerEngineFixture.sector(saved, new ArrayList<>()).getIntelManager();
        CampaignFleetAPI localFleet = player;
        LocationAPI currentLocation = origin.location;
        BiConsumer<SectorEntityToken, JumpDestination> jump = (from, to) -> { };
        final Map<String,Object> flags = new HashMap<>(Map.of(GateEntityPlugin.GATES_ACTIVE, true, GateEntityPlugin.PLAYER_CAN_USE_GATES, true));
        final MemoryAPI worldMemory = proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "get" -> flags.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(flags.get(args[0]));
            case "getInt" -> flags.get(args[0]) instanceof Number value ? value.intValue() : 0;
            case "getExpire" -> flags.containsKey(args[0]) ? -1f : 0f;
            case "contains" -> flags.containsKey(args[0]);
            case "set" -> { flags.put((String) args[0], args[1]); yield null; }
            case "unset" -> { flags.remove(args[0]); yield null; }
            default -> null;
        });
        final List<CoopGuestGateTransit.Trip> outbound = new ArrayList<>();
        long stamp = 1L;
        final CampaignClockAPI campaignClock = proxy(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? stamp : null);
        final ListenerManagerAPI manager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { listeners.add(args[0]); yield null; }
            case "removeListener" -> { listeners.remove(args[0]); yield null; }
            case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerFleet" -> localFleet;
            case "getCurrentLocation" -> currentLocation;
            case "getIntelManager" -> intel;
            case "getPersistentData" -> saved;
            case "getListenerManager" -> manager;
            case "getEntityById" -> objects.get(args[0]);
            case "getMemoryWithoutUpdate" -> worldMemory;
            case "getClock" -> campaignClock;
            case "doHyperspaceTransition" -> { jump.accept((SectorEntityToken) args[1], (JumpDestination) args[2]); yield null; }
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
            var nativeGate = new GateEntityPlugin() {
                @Override public void advance(float amount) { }
                @Override public void showBeingUsed(float distance) { }
            };
            location = proxy(LocationAPI.class, this::entity);
            token = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> new Vector2f("destination".equals(id) ? 5000f : 0f, 0f);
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
