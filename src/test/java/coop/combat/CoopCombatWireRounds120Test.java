package coop.combat;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;

import java.awt.Color;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.stream.Collectors;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopSameFactionConsecutive120Test.driveGuestPicker;
import static org.junit.jupiter.api.Assertions.*;

/** Two complete Bridge rounds in one authenticated room; Starsector combat callbacks are API fixtures. */
class CoopCombatWireRounds120Test {
    private static final String FACTION = "persean";
    private static final String LOCATION = "Corvus";
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();

    @BeforeEach void setup() {
        settings.setup();
        Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
            case "getCurrentState" -> GameState.CAMPAIGN;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
    }
    @AfterEach void restore() { settings.reset(); }

    @TestFactory Collection<DynamicTest> twoPatrolsFromOneFactionStartAndReturnOnSeparateBattleScopes() {
        var tests = new ArrayList<DynamicTest>();
        for (int n : List.of(2, 3, 4)) {
            tests.add(DynamicTest.dynamicTest(n + " seats, Persean patrols A and B", () -> testRoom(n)));
        }
        return tests;
    }

    private static void testRoom(int count) throws Exception {
        try (var room = new Rig(); var host = new CoopFreshPursuitInvitation297Test.Host(room, count)) {
            var bridges = new LinkedHashMap<End, CoopBattleBridge>();
            bridges.put(room.h, host.bridge);
            var screens = new LinkedHashMap<End, CoopInvitationConsent294Test.Screen>();
            for (var end : host.all.subList(1, count)) {
                var screen = new CoopInvitationConsent294Test.Screen(end, room, false);
                screens.put(end, screen);
                bridges.put(end, screen.bridge);
            }
            var faction = api(FactionAPI.class, (name, args) -> name.equals("getId") ? FACTION : null);
            try {
                var first = runRound(host, bridges, screens, faction, "persean-patrol-a", null);
                room.now.addAndGet(12_000L);
                var second = runRound(host, bridges, screens, faction, "persean-patrol-b", first);
                assertNotEquals(first.id(), second.id());
                assertNotEquals(first.pool(), second.pool());
            } finally {
                screens.values().forEach(CoopInvitationConsent294Test.Screen::close);
            }
        }
    }

    private record Round(String id, CoopMessages.Message pool, CoopCombatAuthorityFrame frame,
                         List<CoopMessages.Message> returnReady) {}

    private static Round runRound(CoopFreshPursuitInvitation297Test.Host host,
                                  Map<End, CoopBattleBridge> bridges,
                                  Map<End, CoopInvitationConsent294Test.Screen> screens,
                                  FactionAPI faction, String target, Round previous) throws Exception {
        var room = host.room;
        var riders = host.all.subList(1, host.all.size());
        var current = host.stage(target);
        current.page.show(OptionId.ENGAGE, OptionId.LEAVE);
        current.wrapper.optionSelected("接敌", OptionId.ENGAGE);
        var transition = host.model();
        assertEquals(CoopBattleTransition.Phase.OFFERED, transition.phase());
        String battle = transition.battleId();
        var worlds = new LinkedHashMap<End, CoopSameFactionConsecutive120Test.GuestWorld>();
        for (var guest : riders) {
            var offer = host.offered(guest);
            var data = CoopMessages.parseBattleTransition(offer);
            assertEquals(target, data.npcFleetIds());
            assertFalse(data.reason().startsWith("pursuit:"));
            var screen = screens.get(guest);
            var world = new CoopSameFactionConsecutive120Test.GuestWorld(screen, target, faction);
            worlds.put(guest, world);
            Global.setSector(world.sector);
            screen.bridge.handle(offer);
            call(screen.bridge, "driveJoinConsent", new Class<?>[]{SectorAPI.class}, world.sector);
            call(screen.bridge, "driveJoinConsent", new Class<?>[]{SectorAPI.class}, world.sector);
            assertEquals(previous == null ? 1 : 2, screen.prompts.size(), "one fresh Join menu per round");
            screen.prompts.get(screen.prompts.size() - 1).optionSelected("加入", CoopBattleJoinDialog.JOIN);
            driveGuestPicker(room, screen, world);
            var wrapper = assertInstanceOf(CoopFleetInteractionDialogWrapper.class, screen.current().getPlugin());
            assertTrue(wrapper.hasDeferredEngage());
            forwardTransition(guest, host);
            if (previous != null) previous.returnReady().forEach(host.bridge::handle);
        }
        assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());
        assertEquals(Set.copyOf(riders.stream().map(End::id).toList()), transition.participantPlayerIds());
        deliver(host, bridges, CoopMessages.Type.BATTLE_TRANSITION, CoopMessages.BattleTransitionAction.START);
        current.wrapper.advance(.016f);
        assertEquals(List.of(OptionId.ENGAGE), current.menu.selected, "native host callback released exactly once");
        for (var guest : riders) {
            Global.setSector(worlds.get(guest).sector);
            var wrapper = assertInstanceOf(CoopFleetInteractionDialogWrapper.class, screens.get(guest).current().getPlugin());
            var menu = assertInstanceOf(CoopFreshPursuitInvitation297Test.NativeMenu.class, wrapper.nativeDelegate());
            wrapper.advance(.016f);
            wrapper.advance(.016f);
            assertEquals(List.of(OptionId.ENGAGE), menu.selected, "native guest callback released exactly once");
        }

        // Bind deterministic local combat scenes after the native entry callback.
        var scenes = new LinkedHashMap<End, CoopCombatDeploymentEntry281Test.Scene>();
        var bodies = new LinkedHashMap<End, CoopCombatDeploymentEntry281Test.Body>();
        var remoteShipKeys = new IdentityHashMap<ShipAPI, String>();
        for (var end : host.all) {
            var scene = new CoopCombatDeploymentEntry281Test.Scene();
            scenes.put(end, scene);
            scene.uiOpen = false;
            var ownShip = scene.body(scene.member("flagship"), 4800);
            bodies.put(end, ownShip);
            if (end != room.h) {
                var source = scenes.get(room.h);
                var mirror = source.body(CoopD11DTDeploymentPoolTest.member("mirror-" + end.id(), 40), 4800);
                source.add(mirror);
                remoteShipKeys.put(mirror.ship, member(end));
            }
        }
        host.bridge.setCombatEntityMapper(remoteShipKeys::get);
        for (var end : host.all) {
            var bridge = bridges.get(end);
            seedNativeScene(bridge, battle, target);
            var scene = scenes.get(end);
            scene.local(room.saved);
            var engine = scopedEngine(scene, target);
            bridge.prepareCombatScene(engine);
            assertEquals(1, scene.listeners.size(), "matching native scene for " + end.id());
            var body = bodies.get(end);
            scene.selected.add(body.member);
            scene.uiOpen = true;
            scene.report(body);
            CoopCombatDeploymentEntry281Test.bottom(body);
            scene.add(body);
            scene.uiOpen = false;
            if (end != room.h) {
                model(bridge).apply(CoopBattleTransition.Action.SCENE_READY, end.id(), "", room.now.get());
                host.use();
                host.bridge.handle(control(host, end, battle, target, CoopMessages.BattleTransitionAction.SCENE_READY));
            }
        }
        assertEquals(CoopBattleTransition.Phase.ACTIVE, transition.phase());
        deliver(host, bridges, CoopMessages.Type.BATTLE_TRANSITION, CoopMessages.BattleTransitionAction.COMMIT);
        for (var guest : riders) assertEquals(CoopBattleTransition.Phase.ACTIVE, model(bridges.get(guest)).phase());
        var pool = exchangeDeployment(host, bridges, scenes, previous);
        var frame = exchangeAuthorityFrame(host, bridges, previous, battle);

        // Return through the production Bridge on each seat, then deliver the actual return barrier.
        var journal = (CoopCombatParticipantJournal) get(host.bridge, "participantJournal");
        var afterCombat = previous == null ? 75f : 40f;
        for (var guest : riders) {
            var ship = api(ShipAPI.class, (name, args) -> switch (name) {
                case "getHitpoints" -> afterCombat;
                case "getMaxHitpoints" -> 100f;
                case "getCurrentCR" -> .4f;
                default -> null;
            });
            journal.observe(List.of(ship), unused -> member(guest));
        }
        host.use();
        call(host.bridge, "endLocalBattle", new Class<?>[]{String.class}, "WIN");
        var results = room.h.net.wire.stream().map(Wire::m)
                .filter(m -> m.type() == CoopMessages.Type.ALLY_BATTLE_RESULT)
                .map(CoopMessages::parseAllyBattleResult)
                .filter(row -> row.ledgerId().startsWith("shared:" + battle + ":")).toList();
        assertEquals(riders.size(), results.size());
        for (var result : results) {
            assertEquals(room.h.id(), result.pilotPlayerId());
            assertEquals("shared:" + battle + ":" + result.outcome().ownerPlayerId(), result.ledgerId());
            assertEquals(List.of(new CoopAllyBattleOutcome.Survivor("flagship", afterCombat / 100f, .4f)),
                    result.outcome().survivors());
        }
        deliver(host, bridges, CoopMessages.Type.BATTLE_TRANSITION, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        var ready = new ArrayList<CoopMessages.Message>();
        for (var guest : riders) {
            scenes.get(guest).local(room.saved);
            call(bridges.get(guest), "endLocalBattle", new Class<?>[]{String.class}, "WIN");
            ready.addAll(forwardTransition(guest, host));
        }
        deliver(host, bridges, CoopMessages.Type.BATTLE_TRANSITION, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        for (var end : host.all) {
            assertEquals(CoopBattleTransition.Phase.CLOSED, model(bridges.get(end)).phase());
            assertTrue(scenes.get(end).listeners.isEmpty(), "native deployment listeners retire at return");
            assertNull(get(bridges.get(end), "latestRemoteAuthorityFrame"));
        }
        for (var screen : screens.values()) {
            screen.open.set(null);
            screen.show();
            call(screen.bridge, "driveEngageDialog", new Class<?>[]{SectorAPI.class}, screen.sector);
        }
        host.current.set(null);
        host.currentBattle.set(null);
        host.use();
        host.bridge.ensureGuestEncounterWrapped(host.sector);
        return new Round(battle, pool, frame, ready);
    }

    private static CoopMessages.Message exchangeDeployment(CoopFreshPursuitInvitation297Test.Host host,
                                                              Map<End, CoopBattleBridge> bridges,
                                                              Map<End, CoopCombatDeploymentEntry281Test.Scene> scenes,
                                                              Round previous) throws Exception {
        // Deployment input to the Bridge uses the same actor-local roster as the native listener.
        for (var entry : scenes.entrySet()) {
            entry.getValue().local(host.room.saved);
            var bridge = bridges.get(entry.getKey());
            call(bridge, "tickDeploymentPool", new Class<?>[]{CombatEngineAPI.class, long.class},
                    get(bridge, "deploymentEntryEngine"), host.room.now.get());
        }
        var state = host.room.h.net.wire.stream()
                .filter(wire -> wire.m().type() == CoopMessages.Type.DEPLOYMENT_POOL)
                .findFirst().orElseThrow().m();
        for (var end : host.all.subList(1, host.all.size())) {
            var bridge = bridges.get(end);
            var runtime = (CoopSharedDeploymentRuntime) get(bridge, "deploymentRuntime");
            if (previous != null) {
                bridge.handle(previous.pool());
                assertEquals(600f, runtime.pool.remaining());
            }
        }
        deliver(host, bridges, CoopMessages.Type.DEPLOYMENT_POOL, null);
        for (var end : host.all) {
            var runtime = (CoopSharedDeploymentRuntime) get(bridges.get(end), "deploymentRuntime");
            assertEquals(600f - host.all.size() * 40f, runtime.pool.remaining());
            assertEquals(host.all.stream().map(CoopCombatWireRounds120Test::member).collect(Collectors.toSet()),
                    runtime.pool.snapshot().keySet());
        }
        return state;
    }

    private static CoopCombatAuthorityFrame exchangeAuthorityFrame(CoopFreshPursuitInvitation297Test.Host host,
                                                                   Map<End, CoopBattleBridge> bridges,
                                                                   Round previous, String battle) throws Exception {
        var room = host.room;
        var entity = new CoopCombatAuthorityFrame.EntityState(member(room.h), room.h.id(),
                CoopSharedCombatFrame.EntityKind.SHIP, CoopSharedCombatFrame.Side.FRIENDLY,
                "wolf", "Patrol defender", 12f, 48f, 5f, 2f, 90f, 0f, .9f, .3f, 0f, true);
        var source = new CoopCombatAuthorityFrame(room.h.session.sessionId(), battle, room.h.id(), 1, 100,
                List.of(entity), List.of(), List.of());
        for (var guest : host.all.subList(1, host.all.size())) {
            var bridge = bridges.get(guest);
            if (previous != null) {
                offerFrame(bridge, room.h.id(), previous.frame(), room.now.get());
                assertNull(get(bridge, "latestRemoteAuthorityFrame"));
            }
            offerFrame(bridge, room.h.id(), source, room.now.get());
            assertEquals(source, get(bridge, "latestRemoteAuthorityFrame"));
            var command = CoopD11BSFourPlayerBattleMatrixTest.input(room, battle, guest, "flagship");
            var wire = CoopMessages.datagram("s", "p", CoopMessages.Type.COMBAT_INPUT, 1, 1, command.encodeBody());
            var decoded = CoopMessages.parseDatagram(wire);
            host.bridge.enqueueCombatInput(guest.id(), CoopCombatInputCommand.decodeBody(decoded.sections()
                    .get(0).body()), room.now.get());
        }
        assertEquals(host.all.size() - 1, ((Deque<?>) get(host.bridge, "queuedCombatInputs")).size());
        return source;
    }

    private static void offerFrame(CoopBattleBridge bridge, String authority, CoopCombatAuthorityFrame frame, long now) {
        for (var packet : CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame, "s", "h", now)) {
            for (var section : CoopMessages.parseDatagram(packet).sections()) {
                bridge.enqueueAuthorityFrameChunk(authority, section.body(), section.chunk(), section.epoch(), now);
            }
        }
    }

    private static String member(End owner) { return new CoopBattleEntityId(owner.id(), "flagship").wireKey(); }

    private static CoopBattleTransition model(CoopBattleBridge bridge) throws Exception {
        return (CoopBattleTransition) get(bridge, "sharedBattleTransition");
    }

    private static void seedNativeScene(CoopBattleBridge bridge, String battle, String target) throws Exception {
        set(bridge, "localBattleId", battle);
        set(bridge, "localBattleActive", true);
        set(bridge, "sawCombatFrame", true);
        set(bridge, "localBattleLocationName", LOCATION);
        set(bridge, "localBattleSharesTransition", true);
        var fleetIds = (List<String>) get(bridge, "localBattleNpcFleetIds");
        fleetIds.clear();
        fleetIds.add(target);
    }

    private static CombatEngineAPI scopedEngine(CoopCombatDeploymentEntry281Test.Scene scene, String target) {
        return (CombatEngineAPI) Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),
                new Class<?>[]{CombatEngineAPI.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getContext")) {
                        return new BattleCreationContext(null, FleetGoal.ATTACK,
                                CoopCombatAuthorityExit281Test.enemy(target), FleetGoal.ESCAPE);
                    }
                    if (method.getName().equals("equals")) return proxy == args[0];
                    if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                    try {
                        return method.invoke(scene.engine, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static CoopMessages.Message control(CoopFreshPursuitInvitation297Test.Host host, End sender,
                                               String battle, String target, CoopMessages.BattleTransitionAction action) {
        return CoopMessages.battleTransition(host.room.h.session.sessionId(), 10, host.room.now.get(),
                "st1." + battle, battle, action, "", FACTION, LOCATION, target).withSenderId(sender.id());
    }

    private static List<CoopMessages.Message> forwardTransition(End source,
                                                                CoopFreshPursuitInvitation297Test.Host host) {
        host.use();
        var messages = source.net.wire.stream().map(Wire::m)
                .filter(m -> m.type() == CoopMessages.Type.BATTLE_TRANSITION).toList();
        source.net.wire.clear();
        messages.forEach(host.bridge::handle);
        return messages;
    }

    private static void deliver(CoopFreshPursuitInvitation297Test.Host host, Map<End, CoopBattleBridge> bridges,
                                CoopMessages.Type type, CoopMessages.BattleTransitionAction action) {
        for (var wire : List.copyOf(host.room.h.net.wire)) {
            if (wire.m().type() != type || action != null && CoopMessages.parseBattleTransition(wire.m()).action() != action)
                continue;
            var recipient = host.all.subList(1, host.all.size()).stream()
                    .filter(end -> host.recipient(wire).equals(end.id())).findFirst().orElseThrow();
            bridges.get(recipient).handle(wire.m());
            host.room.h.net.wire.remove(wire);
        }
    }

    private static Object call(CoopBattleBridge bridge, String method, Class<?>[] types, Object... args)
            throws Exception {
        var call = CoopBattleBridge.class.getDeclaredMethod(method, types);
        call.setAccessible(true);
        try {
            return call.invoke(bridge, args);
        } catch (InvocationTargetException e) {
            throw new AssertionError(method, e.getCause());
        }
    }
}
