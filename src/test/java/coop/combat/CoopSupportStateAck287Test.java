package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopMessages;
import java.util.*;
import java.util.function.Function;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatDeploymentEntry281Test.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopSupportMainIdentity282Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Bridge and host-relay paths must deliver STATE ACK before the next support click. */
class CoopSupportStateAck287Test {
    static SettingsAPI previous;
    @BeforeAll static void settings() {
        previous = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }
    @AfterAll static void restore() { Global.setSettings(previous); }
    interface Route { void accept(CoopMessages.Message message) throws Exception; }

    static FleetMemberAPI own(Scene scene, String id, float cost) {
        var member = CoopD11DTDeploymentPoolTest.member(id, cost);
        scene.roster.add(member);
        return member;
    }
    static boolean action(CoopMessages.Message message, String action) {
        try {
            return message.type() == CoopMessages.Type.DEPLOYMENT_POOL
                    && action.equals(new JSONObject(message.payloadJson()).optString("action"));
        } catch (org.json.JSONException ex) {
            throw new AssertionError("invalid test control JSON", ex);
        }
    }
    static CoopMessages.Message last(End end, String action) {
        return end.net.wire.stream().map(Wire::m).filter(m -> action(m, action))
                .reduce((a, b) -> b).orElseThrow();
    }
    static String nonce(CoopMessages.Message message) {
        try {
            return new JSONObject(message.payloadJson()).getString("nonce");
        } catch (org.json.JSONException ex) {
            throw new AssertionError("invalid test request JSON", ex);
        }
    }
    static CoopMessages.Message authorityState(End authority, End owner) {
        String target = authority.net.role() == coop.net.CoopConnectionRole.HOST ? owner.id() : "";
        return authority.net.wire.stream().filter(w -> w.to().equals(target))
                .map(Wire::m).filter(m -> action(m, "STATE"))
                .reduce((a, b) -> b).orElseThrow();
    }
    static void commitPending(Scene scene) {
        scene.ships.addAll(scene.pending);
        scene.pending.clear();
    }
    static void ordinaryMain(ShipAPI ship) {
        assertTrue(ship.getLocation().y < -6000);
        assertEquals(90, ship.getFacing());
        assertEquals(0, ship.getVelocity().length());
        // The old Scene fixture initializes angular velocity to4; remote explicit
        // deployment does not zero it. This stage does not change that behavior.
    }

    static void scenario(Rig room, End authority, End owner,
                         CoopBattleBridge bridge, CoopBattleBridge replica,
                         List<End> initialPlayers, String battle,
                         Route toAuthority, Route toReplica) throws Exception {
        Set<String> players = new LinkedHashSet<>();
        for (var player : initialPlayers) players.add(player.id());

        var source = new Scene();
        var main = own(source, "owner-main", 80);
        own(source, "owner-first-support", 40.5f);
        var second = own(source, "owner-second-support", 20.25f);
        source.local(room.saved);
        source.selected.add(main);
        scope(replica);
        replica.prepareCombatScene(source.engine);
        var localMain = source.body(main, 4800);
        source.deployed.put(main, localMain.ship);
        source.pending.add(localMain.ship);
        source.report(localMain);
        bottom(localMain);
        source.selected.clear();
        source.selected.add(second);
        var sourceRuntime = runtime(replica);
        sourceRuntime.tick(source.engine, battle, false, authority.id(), players,
                ship -> null, id -> null, 1);
        var plan = last(owner, "PLAN");

        var target = new Scene();
        target.local(room.saved);
        var mirrorMain = CoopD11DTDeploymentPoolTest.member("engine-main", 80);
        var mirrorFirst = CoopD11DTDeploymentPoolTest.member("engine-first-support", 40.5f);
        var mirrorSecond = CoopD11DTDeploymentPoolTest.member("engine-second-support", 20.25f);
        Map<String, FleetMemberAPI> resolved = Map.of(
                key(owner, "owner-main"), mirrorMain,
                key(owner, "owner-first-support"), mirrorFirst,
                key(owner, "owner-second-support"), mirrorSecond);
        Function<ShipAPI, String> mapper = ship -> ship.getFleetMember() == mirrorMain
                ? key(owner, "owner-main") : ship.getFleetMember() == mirrorFirst
                ? key(owner, "owner-first-support") : ship.getFleetMember() == mirrorSecond
                ? key(owner, "owner-second-support") : null;
        scope(bridge);
        bridge.setCombatEntityMapper(mapper::apply);
        bridge.setRemoteCombatMemberResolver(resolved::get);
        bridge.prepareCombatScene(target.engine);
        var authorityRuntime = runtime(bridge);
        authorityRuntime.tick(target.engine, battle, true, authority.id(), players,
                mapper, resolved::get, 1);

        // Only the real deployment queue is advanced, not a whole unhandshaken sync engine.
        bridge.enqueueCombatInput(owner.id(), manifest(owner, battle, "owner-main"), 10);
        drive(bridge, target, battle);
        assertEquals(1, target.spawns);
        var authorityMain = target.manager.getShipFor(mirrorMain);
        assertNotNull(authorityMain);
        ordinaryMain(authorityMain);
        commitPending(target);
        authorityRuntime.tick(target.engine, battle, true, authority.id(), players,
                mapper, resolved::get, 200);
        assertEquals(520, authorityRuntime.pool.remaining());
        toAuthority.accept(plan);

        source.local(room.saved);
        sourceRuntime.request(201);
        var first = last(owner, "REQUEST");
        assertEquals(Set.of("owner-first-support", "owner-second-support"),
                new HashSet<>(members(first)));
        target.local(room.saved);
        toAuthority.accept(first);
        assertEquals(2, target.spawns);
        var firstSupport = target.manager.getShipFor(mirrorFirst);
        assertNotNull(firstSupport);
        assertTrue(firstSupport.getLocation().y > 3000);
        assertSame(authorityMain, target.manager.getShipFor(mirrorMain));
        ordinaryMain(authorityMain);
        assertEquals(479.5f, authorityRuntime.pool.remaining());

        var firstState = authorityState(authority, owner);
        var firstBody = new JSONObject(firstState.payloadJson());
        assertEquals(nonce(first), firstBody.getJSONObject("acks").getString(owner.id()));
        assertEquals(20.25, firstBody.getJSONObject("plans").getDouble(owner.id()), .0001);
        var roster = firstBody.getJSONArray("players");
        var wirePlayers = new LinkedHashSet<String>();
        for (int i = 0; i < roster.length(); i++) wirePlayers.add(roster.getString(i));
        assertEquals(players, wirePlayers);

        // This must traverse Bridge / host relay. Old Bridge catches the payload error, so
        // observe the unchanged ledger / blocked second click instead of assertThrows(handle).
        toReplica.accept(firstState);
        assertEquals(authorityRuntime.pool.snapshot(), sourceRuntime.pool.snapshot(),
                "actual first-support STATE must reach guest Runtime and ACK its pending nonce");
        commitPending(target);

        source.local(room.saved);
        sourceRuntime.request(202);
        var secondRequest = last(owner, "REQUEST");
        assertNotEquals(nonce(first), nonce(secondRequest), "ACK must permit a new support nonce");
        assertEquals(List.of("owner-second-support"), members(secondRequest));
        target.local(room.saved);
        toAuthority.accept(secondRequest);
        assertEquals(3, target.spawns);
        var secondSupport = target.manager.getShipFor(mirrorSecond);
        assertNotNull(secondSupport);
        assertNotSame(firstSupport, secondSupport);
        assertTrue(secondSupport.getLocation().y > 3000);
        ordinaryMain(authorityMain);
        assertEquals(459.25f, authorityRuntime.pool.remaining());
        toReplica.accept(authorityState(authority, owner));
        assertEquals(authorityRuntime.pool.snapshot(), sourceRuntime.pool.snapshot());
        commitPending(target);

        toAuthority.accept(first);
        assertEquals(3, target.spawns, "reliable old nonce stays idempotent");
        assertEquals(459.25f, authorityRuntime.pool.remaining());
        toReplica.accept(authorityState(authority, owner));
        target.bodies.get(firstSupport).hulk = true;
        target.local(room.saved);
        authorityRuntime.tick(target.engine, battle, true, authority.id(), players,
                mapper, resolved::get, 1200);
        var death = authorityState(authority, owner);
        toReplica.accept(death);
        assertTrue(sourceRuntime.pool.snapshot().get(key(owner, "owner-first-support")).destroyed());
        assertEquals(499.75f, sourceRuntime.pool.remaining());
        toReplica.accept(death);
        assertEquals(499.75f, sourceRuntime.pool.remaining());
        bottom(localMain);
        ordinaryMain(authorityMain);
    }

    @TestFactory Collection<DynamicTest> actualHostBridgeAcksRepeatedSupportForEveryGuest() {
        var tests = new ArrayList<DynamicTest>();
        for (int n = 2; n <= 4; n++) for (int index = 1; index < n; index++) {
            int count = n, guest = index;
            tests.add(DynamicTest.dynamicTest(count + " participants, guest " + guest, () -> {
                try (var p = new CoopCombatPause280Test.Party(count)) {
                    var owner = p.players.get(guest);
                    scenario(p.room, p.room.h, owner, p.host(), p.bridges.get(owner),
                            p.players, p.battle, p.host()::handle, p.bridges.get(owner)::handle);
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> actualDelegatedHostRelayAcksRepeatedSupportForEveryReplica() {
        var tests = new ArrayList<DynamicTest>();
        for (int n = 2; n <= 3; n++) for (int index = 1; index < n; index++) {
            int count = n, guest = index;
            tests.add(DynamicTest.dynamicTest(count + " battle participants, replica " + guest, () -> {
                try (var p = new CoopCombatPause280Test.DelegatedParty(count)) {
                    var authority = p.room.a;
                    var owner = p.players.get(guest);
                    Route relay = message -> {
                        assertTrue(p.room.h.co.relayControl(message));
                        p.deliver();
                    };
                    scenario(p.room, authority, owner, p.bridges.get(authority),
                            p.bridges.get(owner), p.players, p.battle, relay, relay);
                }
            }));
        }
        return tests;
    }
}
