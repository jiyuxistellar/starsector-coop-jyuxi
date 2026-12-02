package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.*;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Observable bridge behavior, run unchanged before and after the input refactor. */
class CoopCombatInputFlow306Test {
    static final class Net extends CoopNetService {
        final Set<String> connected = new HashSet<>();
        public CoopConnectionRole role() { return CoopConnectionRole.HOST; }
        public boolean isConnected() { return true; }
        public boolean isPeerConnected(String player) { return connected.contains(player); }
    }

    static final class Hull {
        final String id;
        final Vector2f location = new Vector2f(), velocity = new Vector2f(12, 34);
        final List<ShipCommand> commands = new ArrayList<>();
        int nativeAdvances;
        boolean alive = true, hulk, ally;
        final ShipAIPlugin nativeAI = api(ShipAIPlugin.class, (m, a) -> {
            if (m.equals("advance")) nativeAdvances++;
            return null;
        });
        ShipAIPlugin ai = nativeAI;
        final ShipAPI ship;
        Hull(String id) { this.id = id; ship = createShip(); }
        private ShipAPI createShip() { return api(ShipAPI.class, (m, a) -> switch (m) {
            case "getFleetMemberId" -> id;
            case "isAlive" -> alive;
            case "isHulk" -> hulk;
            case "getLocation" -> location;
            case "getVelocity", "getMouseTarget" -> velocity;
            case "getCollisionRadius" -> 50f;
            case "getShipAI" -> ai;
            case "setShipAI" -> { ai = (ShipAIPlugin) a[0]; yield null; }
            case "getAllWeapons", "getWeaponGroupsCopy" -> List.of();
            case "giveCommand" -> { commands.add((ShipCommand) a[0]); yield null; }
            case "setAlly" -> { ally = (boolean) a[0]; yield null; }
            case "isAlly" -> ally;
            default -> null;
        }); }
    }

    static final class Rig implements AutoCloseable {
        final Net net = new Net();
        final CoopSessionState session;
        final CoopBattleBridge bridge;
        final List<ShipAPI> ships = new ArrayList<>();
        final Map<ShipAPI, String> identities = new IdentityHashMap<>();
        final Map<String, FleetMemberAPI> members = new LinkedHashMap<>();
        final Map<FleetMemberAPI, Hull> deployed = new IdentityHashMap<>();
        final List<String> spawned = new ArrayList<>();
        final List<String> reservations = new ArrayList<>();
        final List<FleetMemberAPI> reserves = new ArrayList<>();
        final List<Hull> hulls = new ArrayList<>();
        boolean failSpawn, failShipRead;
        float mapWidth = 20000;
        final CombatFleetManagerAPI manager = api(CombatFleetManagerAPI.class, (m, a) -> switch (m) {
            case "getReservesCopy" -> new ArrayList<>(reserves);
            case "addToReserves" -> { reserves.add((FleetMemberAPI) a[0]); reservations.add(((FleetMemberAPI) a[0]).getId()); yield null; }
            case "getShipFor" -> deployed.containsKey(a[0]) ? deployed.get(a[0]).ship : null;
            case "spawnFleetMember" -> {
                var member = (FleetMemberAPI) a[0];
                spawned.add(member.getId());
                if (failSpawn) throw new IllegalStateException("injected spawn failure");
                var hull = add(member.getId());
                hull.location.set((Vector2f) a[1]);
                deployed.put(member, hull);
                yield hull.ship;
            }
            default -> null;
        });
        final CombatEngineAPI engine = api(CombatEngineAPI.class, (m, a) -> switch (m) {
            case "getShips" -> { if (failShipRead) throw new IllegalStateException("injected getShips failure"); yield ships; }
            case "getFleetManager" -> manager;
            case "getMapWidth" -> mapWidth;
            case "getMapHeight" -> 20000f;
            case "isEntityInPlay" -> ships.contains(a[0]) || deployed.values().stream().anyMatch(h -> h.ship == a[0]);
            case "removeEntity" -> { ships.remove(a[0]); yield null; }
            default -> null;
        });
        Rig(int guests) throws Exception {
            var ids = new ArrayDeque<>(List.of("lobby", "host", "session"));
            session = new CoopSessionState(ids::removeFirst);
            session.startHost("H");
            for (int n = 0; n < guests; n++) {
                String player = "p" + n;
                session.hostAcceptGuest(new CoopPlayerInfo(player, player), 3);
                session.hostAcceptHandshakeForPeer(player);
                session.peerRegistry().recordSeedLock(player, 1, "seed", "fingerprint");
                net.connected.add(player);
            }
            session.recordSeedLock(1, "seed", "fingerprint");
            bridge = new CoopBattleBridge(net, session, () -> 100L, new CoopSharedPauseCoordinator());
            var transition = new CoopBattleTransition("session", "transition", "battle", "host",
                    new TreeSet<>(net.connected), 0);
            transition.apply(CoopBattleTransition.Action.OFFER, "host", "", 0);
            for (String player : new TreeSet<>(net.connected)) transition.apply(CoopBattleTransition.Action.ACCEPT, player, "", 0);
            transition.apply(CoopBattleTransition.Action.START, "host", "", 0);
            for (String player : new TreeSet<>(net.connected)) transition.apply(CoopBattleTransition.Action.SCENE_READY, player, "", 0);
            transition.apply(CoopBattleTransition.Action.COMMIT, "host", "", 0);
            field("sharedBattleTransition", transition);
            field("localBattleActive", true);
            field("sawCombatFrame", true);
            field("localBattleSharesTransition", true);
            bridge.setCombatEntityMapper(identities::get);
            bridge.setRemoteCombatMemberResolver(members::get);
        }
        void field(String name, Object value) throws Exception {
            var field = CoopBattleBridge.class.getDeclaredField(name);
            field.setAccessible(true); field.set(bridge, value);
        }
        String id(String player, String member) { return new CoopBattleEntityId(player, member).wireKey(); }
        Hull add(String entity) {
            var hull = new Hull(entity); hulls.add(hull); ships.add(hull.ship); identities.put(hull.ship, entity); return hull;
        }
        FleetMemberAPI member(String entity) {
            var spec = api(ShipHullSpecAPI.class, (m, a) -> m.equals("getCollisionRadius") ? 50f : null);
            var member = api(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId" -> entity; case "getHullSpec" -> spec; default -> null;
            });
            members.put(entity, member); return member;
        }
        CoopCombatInputCommand input(String player, String member, long sequence, float throttle) {
            return new CoopCombatInputCommand("session", "battle", player,
                    session.peerRegistry().find(player).orElseThrow().peerSessionId(), sequence, 100,
                    id(player, member), throttle, 0, 0, 0, -1, false, false, "");
        }
        void queue(CoopCombatInputCommand input, long received) { bridge.enqueueCombatInput(input.playerId(), input, received); }
        void frame(long now) throws Exception {
            var method = CoopBattleBridge.class.getDeclaredMethod("applyQueuedCombatInputs", CombatEngineAPI.class, long.class, String.class);
            method.setAccessible(true);
            try { method.invoke(bridge, engine, now, "battle"); }
            catch (InvocationTargetException error) { throw new AssertionError(error.getCause()); }
        }
        void advance() { for (var hull : hulls) if (hull.ai != null) hull.ai.advance(.01f); }
        public void close() { bridge.close(); }
    }

    @TestFactory List<DynamicTest> sameMemberNamesStayIsolatedInThreeAndFourPlayerRooms() {
        var cases = new ArrayList<DynamicTest>();
        for (int guests : new int[]{2, 3}) cases.add(DynamicTest.dynamicTest("players=" + (guests + 1), () -> {
            try (var r = new Rig(guests)) {
                for (int n = 0; n < guests; n++) {
                    r.add(r.id("p" + n, "same"));
                    r.queue(r.input("p" + n, "same", 1, n == 0 ? 1 : -1), 100);
                }
                r.frame(100); r.advance();
                assertTrue(r.hulls.get(0).commands.contains(ShipCommand.ACCELERATE));
                for (int n = 1; n < guests; n++) assertTrue(r.hulls.get(n).commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
                r.net.connected.remove("p0");
                for (var hull : r.hulls) hull.commands.clear();
                r.frame(110); r.advance();
                assertTrue(r.hulls.get(0).commands.isEmpty());
                for (int n = 1; n < guests; n++) assertTrue(r.hulls.get(n).commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
            }
        }));
        return cases;
    }

    @Test void duplicateStableIdentityRestoresBothShipsAndCannotSteerEither() throws Exception {
        try (var r = new Rig(1)) {
            var first = r.add(r.id("p0", "a")); r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            assertNotSame(first.nativeAI, first.ai);
            var second = r.add(r.id("p0", "a")); r.frame(110); r.advance();
            assertSame(first.nativeAI, first.ai); assertSame(second.nativeAI, second.ai);
            assertTrue(first.commands.isEmpty()); assertTrue(second.commands.isEmpty());
        }
    }

    @Test void switchingPilotReturnsPreviousShipToNativeAiAndCloseRestoresBoth() throws Exception {
        try (var r = new Rig(1)) {
            var a = r.add(r.id("p0", "a")); var b = r.add(r.id("p0", "b"));
            r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100); r.advance(); a.commands.clear();
            assertSame(b.nativeAI, b.ai, "unpiloted escorts keep their AI");
            r.queue(r.input("p0", "b", 2, -1), 110); r.frame(110); r.advance();
            assertTrue(a.commands.isEmpty()); assertEquals(1, a.nativeAdvances);
            assertTrue(b.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
            r.bridge.close(); assertSame(a.nativeAI, a.ai); assertSame(b.nativeAI, b.ai);
        }
    }

    @Test void staleFutureAndRenewedLeasePacketsNeverDeploy() throws Exception {
        try (var r = new Rig(1)) {
            r.member(r.id("p0", "a"));
            r.queue(r.input("p0", "a", 1, 1), 0); r.frame(1001);
            r.queue(r.input("p0", "a", 2, 1), 2000); r.frame(1100);
            r.queue(r.input("p0", "a", 3, 1), 1200);
            r.session.peerRegistry().markHandshakeValidated("p0", "session"); r.frame(1200);
            assertTrue(r.spawned.isEmpty()); assertTrue(r.reserves.isEmpty());
        }
    }

    @Test void directAndManifestDeploymentShareTwoAttemptsInQueueOrder() throws Exception {
        try (var r = new Rig(1)) {
            for (String member : List.of("a", "b", "c")) r.member(r.id("p0", member));
            r.queue(r.input("p0", "a", 1, 1).withDeployment(List.of("a", "b", "c")), 100);
            r.frame(100);
            assertEquals(List.of(r.id("p0", "a"), r.id("p0", "b")), r.spawned);
            assertEquals(new Vector2f(), r.hulls.get(0).velocity);
            r.frame(110);
            assertEquals(List.of(r.id("p0", "a"), r.id("p0", "b"), r.id("p0", "c")), r.spawned);
            assertEquals(3, r.hulls.size());
        }
    }

    @Test void manifestReusesInPlayNativeMemberWithoutMovingIt() throws Exception {
        try (var r = new Rig(1)) {
            var member = r.member(r.id("p0", "a"));
            var existing = new Hull(r.id("p0", "a")); existing.location.set(17, 29);
            r.deployed.put(member, existing);
            var observer = new CoopCombatInputCommand("session", "battle", "p0",
                    r.session.peerRegistry().find("p0").orElseThrow().peerSessionId(), 1, 100,
                    CoopCombatInputCommand.deploymentIdentity("p0"), 0, 0, 0, 0, -1, false, false, "")
                    .withAutopilot(true).withDeployment(List.of("a"));
            r.queue(observer, 100); r.frame(100);
            assertTrue(r.spawned.isEmpty()); assertTrue(r.reserves.isEmpty());
            assertEquals(new Vector2f(17, 29), existing.location);
            assertEquals(new Vector2f(12, 34), existing.velocity);
            assertSame(existing.nativeAI, existing.ai); assertTrue(existing.ally);
        }
    }

    @Test void failedSpawnWaitsForCooldownThenRetriesSameMember() throws Exception {
        try (var r = new Rig(1)) {
            r.member(r.id("p0", "a")); r.failSpawn = true;
            r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            r.queue(r.input("p0", "a", 2, 1), 1099); r.frame(1099);
            assertEquals(1, r.spawned.size());
            r.failSpawn = false; r.queue(r.input("p0", "a", 3, 1), 1100); r.frame(1100);
            assertEquals(2, r.spawned.size()); assertEquals(1, r.hulls.size());
            assertEquals(List.of(r.id("p0", "a")), r.reservations);
        }
    }

    @Test void directDeploymentAddsReserveBeforeNoSafeSlotAndStillHonorsCooldown() throws Exception {
        try (var r = new Rig(1)) {
            r.member(r.id("p0", "a")); r.mapWidth = 100;
            r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            assertEquals(1, r.reserves.size()); assertTrue(r.spawned.isEmpty());
            r.mapWidth = 20000; r.queue(r.input("p0", "a", 2, 1), 1099); r.frame(1099);
            assertTrue(r.spawned.isEmpty());
            r.queue(r.input("p0", "a", 3, 1), 1100); r.frame(1100);
            assertEquals(1, r.spawned.size());
        }
    }

    @Test void failedShipReadClearsPreviousPilotInputWithoutConsumingQueue() throws Exception {
        try (var r = new Rig(1)) {
            var ship = r.add(r.id("p0", "a")); r.queue(r.input("p0", "a", 1, 1), 100); r.frame(100);
            r.failShipRead = true; r.queue(r.input("p0", "a", 2, -1), 110); r.frame(110); r.advance();
            assertTrue(ship.commands.isEmpty());
            r.failShipRead = false; r.frame(120); r.advance();
            assertTrue(ship.commands.contains(ShipCommand.ACCELERATE_BACKWARDS));
        }
    }
}
