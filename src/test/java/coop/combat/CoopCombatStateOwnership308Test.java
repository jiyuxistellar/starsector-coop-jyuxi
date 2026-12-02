package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Observable owner lifecycles, composed with native API fakes rather than a network subclass. */
class CoopCombatStateOwnership308Test {
    private static String id(String player, String member) {
        return new CoopBattleEntityId(player, member).wireKey();
    }

    private static final class Hull {
        final FleetMemberAPI member;
        final Vector2f location = new Vector2f(), velocity = new Vector2f();
        final List<ShipCommand> commands = new ArrayList<>();
        final ShipAIPlugin nativeAI = api(ShipAIPlugin.class, (method, args) -> null);
        ShipAIPlugin ai = nativeAI;
        final ShipAPI ship;

        Hull(FleetMemberAPI member) {
            this.member = member;
            ship = api(ShipAPI.class, (method, args) -> switch (method) {
                case "getFleetMember" -> member;
                case "getFleetMemberId" -> member.getId();
                case "getLocation", "getMouseTarget" -> location;
                case "getVelocity" -> velocity;
                case "getCollisionRadius" -> 50f;
                case "isAlive" -> true;
                case "getShipAI" -> ai;
                case "setShipAI" -> { ai = (ShipAIPlugin) args[0]; yield null; }
                case "giveCommand" -> { commands.add((ShipCommand) args[0]); yield null; }
                case "getAllWeapons", "getWeaponGroupsCopy" -> List.of();
                default -> null;
            });
        }
    }

    private static final class Scene {
        final Map<String, FleetMemberAPI> roster = new LinkedHashMap<>();
        final Map<FleetMemberAPI, Hull> deployed = new IdentityHashMap<>();
        final List<FleetMemberAPI> reserves = new ArrayList<>();
        final List<ShipAPI> ships = new ArrayList<>();
        final Map<String, Object> customData = new HashMap<>();
        final AtomicInteger lookups = new AtomicInteger();
        final List<String> spawns = new ArrayList<>();
        final CombatFleetManagerAPI manager = api(CombatFleetManagerAPI.class, (method, args) -> switch (method) {
            case "getReservesCopy" -> new ArrayList<>(reserves);
            case "addToReserves" -> { reserves.add((FleetMemberAPI) args[0]); yield null; }
            case "getDeployedCopy" -> new ArrayList<>(deployed.keySet());
            case "getShipFor" -> deployed.containsKey(args[0]) ? deployed.get(args[0]).ship : null;
            case "spawnFleetMember" -> {
                FleetMemberAPI member = (FleetMemberAPI) args[0];
                var hull = new Hull(member);
                hull.location.set((Vector2f) args[1]);
                deployed.put(member, hull);
                ships.add(hull.ship);
                spawns.add(member.getId());
                yield hull.ship;
            }
            default -> null;
        });
        final CombatEngineAPI engine = api(CombatEngineAPI.class, (method, args) -> switch (method) {
            case "getShips" -> ships;
            case "getFleetManager" -> manager;
            case "getMapWidth", "getMapHeight" -> 20000f;
            case "isEntityInPlay" -> ships.contains(args[0]);
            case "getCustomData" -> customData;
            default -> null;
        });

        FleetMemberAPI member(String key) {
            var spec = api(ShipHullSpecAPI.class, (method, args) -> method.equals("getCollisionRadius") ? 50f : null);
            var member = api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> key;
                case "getHullSpec" -> spec;
                default -> null;
            });
            roster.put(key, member);
            return member;
        }

        CoopCombatParticipantDeployer owner() {
            return new CoopCombatParticipantDeployer(key -> { lookups.incrementAndGet(); return roster.get(key); });
        }

        void removeNativeShips() { ships.clear(); deployed.clear(); }
    }

    @Test void authorityResetRetainsManifestAndReservationsWhileFullInputResetReleasesThem() {
        var scene = new Scene();
        String a = id("p0", "a"), b = id("p0", "b");
        scene.member(a); scene.member(b);
        var owner = scene.owner();
        owner.requestManifest("p0", List.of("a", "b"));
        assertTrue(owner.beginInputAttempt(a, 100));
        ShipAPI first = owner.forInput(scene.engine, a).ship();
        assertNotNull(first);
        var firstPosition = new Vector2f(first.getLocation());
        owner.recordDeployed(a);
        assertFalse(owner.beginInputAttempt(a, 1100));

        scene.removeNativeShips();
        owner.resetAuthorityState();
        assertTrue(owner.pendingFor(a, "p0"), "stream reset retains admitted deployment pages");
        assertTrue(owner.beginInputAttempt(a, 101), "stream reset clears deployed/cooldown history");
        ShipAPI second = owner.forInput(scene.engine, b).ship();
        assertNotNull(second);
        assertNotEquals(firstPosition, second.getLocation(), "native entry reservations survive stream reset");

        owner.resetInputState();
        assertFalse(owner.pendingFor(a, "p0"));
        assertFalse(owner.beginInputAttempt(a, 102), "input reset alone does not erase stream retry history");
        scene.removeNativeShips();
        ShipAPI third = owner.forInput(scene.engine, a).ship();
        assertNotNull(third);
        assertEquals(firstPosition, third.getLocation(), "full input reset releases old placement reservations");
    }

    @Test void nativeEntryCloseReleasesTheSameReservationListUsedByExplicitDeployment() {
        var scene = new Scene();
        String a = id("p0", "a"), b = id("p0", "b");
        scene.member(a); scene.member(b);
        var owner = scene.owner();
        var first = new Vector2f(owner.forInput(scene.engine, a).ship().getLocation());
        var entry = new CoopCombatDeploymentEntry(scene.engine, () -> false, member -> false,
                ship -> false, false, owner.entryReservations());
        entry.close();
        scene.removeNativeShips();
        assertEquals(first, owner.forInput(scene.engine, b).ship().getLocation());
    }

    @Test void peerInvalidationDropsOnlyThatPlayersPendingManifest() {
        var scene = new Scene();
        for (String player : List.of("p0", "p1", "p2")) scene.member(id(player, "same"));
        var owner = scene.owner();
        for (String player : List.of("p0", "p1", "p2")) owner.requestManifest(player, List.of("same"));
        owner.retainPlayers(Set.of("p1", "p2"));
        var owners = new ArrayList<String>();
        owner.deployRequested(scene.engine, 100, Set.of("p0", "p1", "p2"), 2, deployment -> {
            owners.add(deployment.playerId()); owner.recordDeployed(deployment.entityId());
        });
        assertEquals(List.of("p1", "p2"), owners);
        assertEquals(List.of(id("p1", "same"), id("p2", "same")), scene.spawns);
        assertFalse(owner.pendingFor(id("p0", "same"), "p0"));
    }

    @Test void closedDeploymentOwnerCannotResolveSpawnRetryOrRegisterLateManifest() {
        var scene = new Scene();
        String key = id("p0", "a"); scene.member(key);
        var owner = scene.owner(); owner.requestManifest("p0", List.of("a"));
        int priorLookups = scene.lookups.get();
        owner.close(); owner.close();
        CombatEngineAPI unreadable = api(CombatEngineAPI.class, (method, args) -> {
            throw new AssertionError("closed deployment read " + method);
        });
        owner.requestManifest("p0", List.of("a")); owner.retainPlayers(Set.of("p0"));
        owner.resetInputState(); owner.resetAuthorityState(); owner.recordDeployed(key);
        owner.clearRequests(); owner.markObserved(Map.of(key, new Hull(scene.roster.get(key)).ship));
        assertFalse(owner.beginInputAttempt(key, 100));
        assertFalse(owner.pendingFor(key, "p0"));
        assertNull(owner.forInput(unreadable, key).ship());
        assertNull(owner.forManifest(unreadable, key));
        owner.deployRequested(unreadable, 100, Set.of("p0"), 2, ignored -> fail("late registration"));
        assertEquals(priorLookups, scene.lookups.get());
        assertTrue(scene.spawns.isEmpty());
    }

    private static CoopCombatInputCommand input(String key) {
        return new CoopCombatInputCommand("s", "b", "p0", "lease", 1, 100,
                key, 1, 0, 0, 0, -1, false, false, "");
    }

    @Test void peerInvalidationClearsSelectionWithoutRestoringOrRemovingItsController() {
        var scene = new Scene(); String key = id("p0", "a");
        var hull = new Hull(scene.member(key));
        var model = new CoopCombatAuthorityModel("s", "b", "host", Map.of(key, "p0"));
        var command = input(key); assertTrue(model.submitInput(command, "p0", 100).accepted());
        var owner = new CoopCombatPilotControllers(ignored -> null, 250);
        owner.accepted(command); owner.apply(scene.engine, Map.of(key, hull.ship), model, 100, false);
        ShipAIPlugin installed = hull.ai; assertNotSame(hull.nativeAI, installed);

        owner.retainPlayers(Set.of());
        assertSame(installed, hull.ai, "invalidation must not restore native AI early");
        owner.clearInputs(); owner.apply(scene.engine, Map.of(key, hull.ship), model, 110, false);
        assertSame(installed, hull.ai, "invalidation must not remove and recreate the controller");
        hull.ai.advance(.01f); assertTrue(hull.commands.isEmpty());
        owner.restore(); assertSame(hull.nativeAI, hull.ai);
    }

    @Test void restoringAdaptersRetainsPilotChoiceButDiscardAndRetirementCannotOverwriteNewAi() {
        var scene = new Scene(); String key = id("p0", "a");
        var hull = new Hull(scene.member(key));
        var model = new CoopCombatAuthorityModel("s", "b", "host", Map.of(key, "p0"));
        var command = input(key); assertTrue(model.submitInput(command, "p0", 100).accepted());
        var owner = new CoopCombatPilotControllers(ignored -> null, 250);
        owner.accepted(command); owner.apply(scene.engine, Map.of(key, hull.ship), model, 100, false);
        owner.restore(); assertSame(hull.nativeAI, hull.ai);
        owner.apply(scene.engine, Map.of(key, hull.ship), model, 110, false);
        hull.ai.advance(.01f); assertTrue(hull.commands.contains(ShipCommand.ACCELERATE));

        ShipAIPlugin replacementOwner = api(ShipAIPlugin.class, (method, args) -> null);
        hull.ai = replacementOwner;
        owner.discard(); owner.close(); owner.close();
        owner.restore(); owner.clearInputs(); owner.clearPlayers(); owner.retainPlayers(Set.of());
        owner.accepted(command); owner.apply(null, Map.of(key, hull.ship), null, 120, false);
        owner.diagnostics((entity, text) -> fail("closed diagnostic callback"));
        assertSame(replacementOwner, hull.ai);
    }

    @Test void realBridgeInputResetPreservesCapturedSelectionOnlyForTheRequestedBoundary() throws Exception {
        try (var rig = new CoopCombatInputFlow306Test.Rig(1)) {
            var collector = (CoopCombatPilotInputCollector) coop.testing.CoopBattleStreamTestFields.get(
                    rig.bridge, "combatInputCollector");
            collector.setSelectedGroup(3);
            resetInput(rig.bridge, true);
            assertEquals(3, collector.selectedGroup());
            resetInput(rig.bridge, false);
            assertEquals(0, collector.selectedGroup());
        }
    }

    @Test void closingAnOldBridgeCannotRestoreOverTheCurrentRuntimeAi() throws Exception {
        try (var old = new CoopCombatInputFlow306Test.Rig(1)) {
            var hull = old.add(old.id("p0", "a"));
            old.queue(old.input("p0", "a", 1, 1), 100); old.frame(100);
            assertNotSame(hull.nativeAI, hull.ai);
            try (var current = new CoopCombatInputFlow306Test.Rig(1)) {
                ShipAIPlugin replacement = api(ShipAIPlugin.class, (method, args) -> null);
                hull.ai = replacement;
                old.bridge.close(); old.bridge.close();
                assertSame(current.bridge, CoopBattleBridge.active());
                assertSame(replacement, hull.ai);
            }
        }
    }

    private static void resetInput(CoopBattleBridge bridge, boolean preserve) throws Exception {
        var reset = CoopBattleBridge.class.getDeclaredMethod("resetCombatInputState", boolean.class);
        reset.setAccessible(true);
        try { reset.invoke(bridge, preserve); }
        catch (InvocationTargetException error) { throw new AssertionError(error.getCause()); }
    }
}
