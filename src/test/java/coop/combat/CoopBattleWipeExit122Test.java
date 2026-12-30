package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.CombatUIAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.mission.FleetSide;
import coop.net.CoopMessages;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopCombatPause280Test.transition;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.End;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.Wire;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Bridge and battle wire handshake with deterministic authority-engine state. */
class CoopBattleWipeExit122Test {
    private SettingsAPI previousSettings;

    @BeforeEach void settings() {
        previousSettings = Global.getSettings();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void restoreSettings() { Global.setSettings(previousSettings); }

    @Test void clearedExitCannotUnpauseItsOldEngine() {
        var scene = new Scene(List.of());
        var exit = new CoopCombatSpectatorExit();
        assertTrue(exit.defeat(scene.api, "retired-battle"));
        exit.clear();
        scene.paused = true;
        assertFalse(exit.maintain(scene.api));
        assertTrue(scene.paused);
        assertEquals(List.of(FleetSide.ENEMY), scene.ends);
    }

    private static final Method PUBLISH = method("publishAuthorityCombatTerminal", CombatEngineAPI.class, long.class);
    private static final Method BIND = method("rememberCommittedScene", CombatEngineAPI.class, String.class);
    private static final Method END = method("endLocalBattle", String.class);

    private static Method method(String name, Class<?>... params) {
        try {
            Method method = CoopBattleBridge.class.getDeclaredMethod(name, params);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @TestFactory Stream<DynamicTest> witnessedFriendlyWipeReturnsHostAndEveryReplicaAtTwoThroughFourSeats() {
        return IntStream.rangeClosed(2, 4).mapToObj(seats -> DynamicTest.dynamicTest(seats + " seats", () -> {
            try (var party = new CoopCombatPause280Test.Party(seats)) {
                var host = party.host();
                var authority = new Scene(party.players);
                bind(host, party.room.h, authority);
                set(host, "sharedEncounterInitiator", party.room.a.id());
                observeWipe(host, authority);
                var packets = returns(party.room.h);
                assertEquals(seats - 1, packets.size());
                for (var peer : party.players.subList(1, seats)) {
                    var bridge = party.bridges.get(peer);
                    // Real replicas track only their own READY, while the host tracks the whole room.
                    CoopCombatPause280Test.activate(bridge, peer.session, party.room.h.id(), Set.of(peer.id()), party.battle);
                    var replica = new Scene(List.of(peer));
                    bindReplica(bridge, peer, replica);
                    var packet = packets.stream().filter(row -> row.to().equals(peer.id())).findFirst().orElseThrow().m();
                    bridge.handle(packet);
                    bridge.handle(packet);
                    assertEquals(CoopBattleTransition.Phase.RETURNING, transition(bridge).phase());
                    assertEquals("LOSS", transition(bridge).outcome());
                    assertEquals(List.of(FleetSide.ENEMY), replica.ends);
                }
                party.now.set(3000);
                END.invoke(host, "LOSS");
                for (var peer : party.players.subList(1, seats)) {
                    var bridge = party.bridges.get(peer);
                    assertEquals(CoopBattleTransition.Phase.RETURNING, transition(host).phase());
                    END.invoke(bridge, "LOSS");
                    assertEquals(CoopBattleTransition.Phase.RETURN_READY, transition(bridge).phase());
                    var ready = packets(peer, CoopMessages.BattleTransitionAction.RETURN_READY);
                    assertEquals(1, ready.size());
                    host.handle(ready.get(0).m());
                }
                assertEquals(CoopBattleTransition.Phase.CLOSED, transition(host).phase());
                var commits = packets(party.room.h, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
                assertEquals(seats - 1, commits.size());
                for (var commit : commits) {
                    var peer = party.players.stream().filter(end -> end.id().equals(commit.to())).findFirst().orElseThrow();
                    var bridge = party.bridges.get(peer);
                    bridge.handle(commit.m());
                    assertEquals(CoopBattleTransition.Phase.CLOSED, transition(bridge).phase());
                    assertEquals("LOSS", transition(bridge).outcome());
                }
            }
        }));
    }

    @TestFactory Stream<DynamicTest> delegatedAuthorityReturnsOnlyItsBattleParticipants() {
        return IntStream.rangeClosed(2, 3).mapToObj(guests -> DynamicTest.dynamicTest((guests + 1) + " seats, guest authority", () -> {
            try (var party = new CoopCombatPause280Test.DelegatedParty(guests)) {
                var host = party.room.h;
                var authority = party.room.a;
                var bridge = party.bridges.get(authority);
                var scene = new Scene(party.players);
                bind(bridge, authority, scene);
                Map<End, Scene> activeReplicas = new HashMap<>();
                for (var peer : party.players.subList(1, guests)) {
                    var replica = new Scene(List.of(peer));
                    bindReplica(party.bridges.get(peer), peer, replica);
                    activeReplicas.put(peer, replica);
                }
                observeWipe(bridge, scene);
                var packets = returns(authority);
                assertEquals(1, packets.size());
                assertTrue(host.co.relayControl(packets.get(0).m()));
                party.deliver();
                for (var entry : activeReplicas.entrySet()) {
                    assertEquals(List.of(FleetSide.ENEMY), entry.getValue().ends);
                    assertEquals("LOSS", transition(party.bridges.get(entry.getKey())).outcome());
                }
                assertEquals(0, party.campaignPauseWrites.get());
            }
        }));
    }

    private static void observeWipe(CoopBattleBridge bridge, Scene scene) throws Exception {
        PUBLISH.invoke(bridge, scene.api, 20L);
        scene.friendly.forEach(Hull::kill);
        PUBLISH.invoke(bridge, scene.api, 40L);
        PUBLISH.invoke(bridge, scene.api, 539L);
        assertTrue(scene.ends.isEmpty(), "allow engine/deployment to finish before inferred LOSS");
        PUBLISH.invoke(bridge, scene.api, 1440L);
        PUBLISH.invoke(bridge, scene.api, 2540L);
        assertEquals(List.of(FleetSide.ENEMY), scene.ends);
        assertEquals(CoopBattleTransition.Phase.RETURNING, transition(bridge).phase());
        assertEquals("LOSS", transition(bridge).outcome());
    }

    private enum Guard { NEVER_SAW_FRIENDLY, MISSING_ALIVE, RETREATED_ALIVE, LIVE_RESERVE, NO_ENEMY, NO_HOSTILE_ROOT,
        PAUSED, RETREAT_MODAL, COMMAND_PANEL, DEPLOYMENT_PANEL, FOREIGN_ENGINE }

    @TestFactory Stream<DynamicTest> incompleteEvidenceLeavesTheBattleInProgress() {
        return Arrays.stream(Guard.values()).map(guard -> DynamicTest.dynamicTest(guard.name(), () -> {
            try (var party = new CoopCombatPause280Test.Party(2)) {
                var scene = new Scene(party.players);
                var bridge = party.host();
                bind(bridge, party.room.h, guard == Guard.FOREIGN_ENGINE ? new Scene(party.players) : scene);
                if (guard != Guard.NEVER_SAW_FRIENDLY) PUBLISH.invoke(bridge, scene.api, 20L);
                scene.friendly.forEach(Hull::kill);
                switch (guard) {
                    case MISSING_ALIVE -> scene.friendly.get(1).withdraw(false);
                    case RETREATED_ALIVE -> scene.friendly.get(1).withdraw(true);
                    case LIVE_RESERVE -> scene.reserve = List.of(new Hull(0, "reserve", "").member);
                    case NO_ENEMY -> scene.enemy.kill();
                    case NO_HOSTILE_ROOT -> scene.enemy.stationModule = true;
                    case PAUSED -> scene.paused = true;
                    case RETREAT_MODAL -> scene.dialog = true;
                    case COMMAND_PANEL -> scene.command = true;
                    case DEPLOYMENT_PANEL -> scene.deployment = true;
                    default -> { }
                }
                for (long now : List.of(40L, 1200L, 2500L)) PUBLISH.invoke(bridge, scene.api, now);
                assertTrue(scene.ends.isEmpty());
                assertTrue(returns(party.room.h).isEmpty());
                assertEquals(CoopBattleTransition.Phase.ACTIVE, transition(bridge).phase());
            }
        }));
    }

    @Test void confirmedLossCannotBecomeDisengagementOnTheEscapePodCallback() throws Exception {
        try (var party = new CoopCombatPause280Test.Party(3)) {
            var bridge=party.host();
            var scene=new Scene(party.players);
            bind(bridge,party.room.h,scene);
            PUBLISH.invoke(bridge,scene.api,20L);
            scene.friendly.forEach(Hull::kill);
            scene.over=true;scene.winner=1;
            PUBLISH.invoke(bridge,scene.api,40L);
            assertEquals("LOSS",transition(bridge).outcome());
            assertEquals(List.of(FleetSide.ENEMY),scene.ends);
            bridge.onPlayerEngagement("DISENGAGED");
            bridge.onBattleOccurred(false);
            var pending=CoopBattleBridge.class.getDeclaredField("pendingOutcome");
            pending.setAccessible(true);
            assertEquals("LOSS",pending.get(bridge));
            END.invoke(bridge,pending.get(bridge));
            assertEquals("LOSS",transition(bridge).outcome());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"LOSS","DISENGAGED"})
    void f21BothActualEscapeesAreNotDestroyedAndDoNotDecideTheCampaign(String result)throws Exception{
        try(var party=new CoopCombatPause280Test.Party(2)){
            var scene=new Scene(party.players);var bridge=party.host();
            bind(bridge,party.room.h,scene);
            PUBLISH.invoke(bridge,scene.api,10L);
            assertEquals(2,scene.friendly.size());
            scene.friendly.forEach(h->h.withdraw(true));
            scene.over=true;scene.winner=1;
            assertEquals(2,scene.api.getFleetManager(0).getRetreatedCopy().size());
            assertTrue(scene.api.getFleetManager(0).getDestroyedCopy().isEmpty());
            PUBLISH.invoke(bridge,scene.api,1000L);
            assertEquals(CoopBattleTransition.Phase.ACTIVE,transition(bridge).phase());
            assertTrue(scene.ends.isEmpty());
            bridge.onPlayerEngagement(result);bridge.onBattleOccurred(false);
            var pending=CoopBattleBridge.class.getDeclaredField("pendingOutcome");pending.setAccessible(true);
            assertEquals(result,pending.get(bridge));END.invoke(bridge,pending.get(bridge));
            assertEquals(result,transition(bridge).outcome());
            assertEquals(2,scene.api.getFleetManager(0).getRetreatedCopy().size());
            assertTrue(scene.api.getFleetManager(0).getDestroyedCopy().isEmpty());
        }
    }

    @Test void nativePlayerWinnerOnRetreatCannotPreemptCampaignDisengaged() throws Exception {
        try (var party = new CoopCombatPause280Test.DelegatedParty(2)) {
            var a = party.room.a;
            var bridge = party.bridges.get(a);
            var scene = new Scene(party.players);
            bind(bridge, a, scene);
            PUBLISH.invoke(bridge, scene.api, 20L);
            scene.friendly.forEach(h -> { h.retreated = true; h.visible = false; });
            scene.over = true;
            scene.winner = 0; // RC8 R6. Real playerOutBeforeEnd only arrives in campaign.
            PUBLISH.invoke(bridge, scene.api, 2000L);
            PUBLISH.invoke(bridge, scene.api, 2100L);
            assertTrue(returns(a).isEmpty(), "do not sign WIN for a withdrawal");
            assertEquals(CoopBattleTransition.Phase.ACTIVE,transition(bridge).phase());
            assertTrue(scene.ends.isEmpty(), "a real withdrawn fleet must not be killed again");
        }
    }

    @Test void nativeWinnerTakesPriorityOverTheWipeFallback() throws Exception {
        try (var party = new CoopCombatPause280Test.Party(2)) {
            var scene = new Scene(party.players);
            var bridge = party.host();
            bind(bridge, party.room.h, scene);
            PUBLISH.invoke(bridge, scene.api, 20L);
            scene.friendly.forEach(Hull::kill);
            PUBLISH.invoke(bridge, scene.api, 40L);
            scene.over = true;
            scene.winner = 0;
            PUBLISH.invoke(bridge, scene.api, 1440L);
            assertEquals("WIN", transition(bridge).outcome());
            assertEquals(List.of(FleetSide.PLAYER), scene.ends);
        }
    }

    @Test void acceptedUndeployedManifestBlocksDefeatUntilItIsCleared() throws Exception {
        try (var party = new CoopCombatPause280Test.Party(2)) {
            var scene = new Scene(party.players);
            var bridge = party.host();
            bind(bridge, party.room.h, scene);
            PUBLISH.invoke(bridge, scene.api, 20L);
            scene.friendly.forEach(Hull::kill);
            var pending = new Hull(0, "eligible-undeployed", party.room.a.id());
            String pendingKey = new CoopBattleEntityId(pending.player, pending.id).wireKey();
            bridge.setRemoteCombatMemberResolver(key -> pendingKey.equals(key) ? pending.member : null);
            var deployer = (CoopCombatParticipantDeployer) get(bridge, "participantDeployer");
            deployer.requestManifest(pending.player, List.of(pending.id));
            for (long now : List.of(40L, 1600L, 3000L)) PUBLISH.invoke(bridge, scene.api, now);
            assertTrue(scene.ends.isEmpty());
            assertTrue(returns(party.room.h).isEmpty());
            deployer.clearRequests();
            PUBLISH.invoke(bridge, scene.api, 3100L);
            PUBLISH.invoke(bridge, scene.api, 3600L);
            assertTrue(scene.ends.isEmpty(), "fresh evidence interval begins after pending deployment clears");
            PUBLISH.invoke(bridge, scene.api, 4200L);
            assertEquals(List.of(FleetSide.ENEMY), scene.ends);
        }
    }

    @Test void shuttleModulesAndNativeReserveDuplicateCannotKeepConfirmedWipeOpen() throws Exception {
        try (var party = new CoopCombatPause280Test.Party(2)) {
            var scene = new Scene(party.players);
            var bridge = party.host();
            var shuttle = new Hull(0, "shuttle", party.room.h.id());
            shuttle.shuttle = true;
            var module = new Hull(0, "module", party.room.a.id());
            module.stationModule = true;
            scene.auxiliary.add(shuttle);
            scene.auxiliary.add(module);
            scene.reserve = List.of(scene.friendly.get(1).member);
            bind(bridge, party.room.h, scene);
            observeWipe(bridge, scene);
            assertEquals(1, scene.reserve.size(), "native reserve registry was not mutated by combat exit");
        }
    }

    private static List<Wire> returns(End source) {
        return packets(source, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
    }

    private static List<Wire> packets(End source, CoopMessages.BattleTransitionAction action) {
        return source.net.wire.stream().filter(w -> w.m().type() == CoopMessages.Type.BATTLE_TRANSITION)
                .filter(w -> CoopMessages.parseBattleTransition(w.m()).action() == action)
                .toList();
    }

    private static void bind(CoopBattleBridge bridge, End player, Scene scene) throws Exception {
        set(bridge, "localBattleId", transition(bridge).battleId());
        bridge.setCombatEntityMapper(ship -> scene.friendly.stream()
                .filter(hull -> hull.ship == ship && !hull.player.equals(player.id())).findFirst()
                .map(hull -> new CoopBattleEntityId(hull.player, hull.id).wireKey()).orElse(null));
        BIND.invoke(bridge, scene.api, player.id());
    }

    private static void bindReplica(CoopBattleBridge bridge, End player, Scene scene) throws Exception {
        bind(bridge, player, scene);
        set(bridge, "authorityReplicaEngine", scene.api);
        set(bridge, "authorityEngineReplicaBattle", transition(bridge).battleId());
    }

    private static final class Scene {
        final List<Hull> friendly;
        final Hull enemy = new Hull(1, "enemy-station", "");
        final List<Hull> auxiliary = new ArrayList<>();
        final List<FleetSide> ends = new ArrayList<>();
        List<FleetMemberAPI> reserve = List.of();
        boolean dialog, command, deployment, paused, over;
        int winner = -1;
        final CombatEngineAPI api;

        Scene(List<End> players) {
            friendly = IntStream.range(0, players.size()).mapToObj(i -> new Hull(0, "player-ship-" + i, players.get(i).id())).toList();
            var friendlyManager = manager(friendly, true);
            var enemyManager = manager(List.of(enemy), false);
            var ui = api(CombatUIAPI.class, (m, a) -> switch (m) {
                case "isShowingDeploymentDialog" -> deployment;
                case "isShowingCommandUI" -> command;
                default -> null;
            });
            api = api(CombatEngineAPI.class, (m, a) -> switch (m) {
                case "isInCampaign" -> true;
                case "isPaused" -> paused;
                case "setPaused" -> { paused = (boolean) a[0]; yield null; }
                case "isUIShowingDialog" -> dialog;
                case "getCombatUI" -> ui;
                case "isCombatOver" -> over;
                case "getWinningSideId" -> winner;
                case "getFleetManager" -> ((int) a[0]) == 0 ? friendlyManager : enemyManager;
                case "getShips", "getAllShips" -> hulls().filter(hull -> hull.visible).map(hull -> hull.ship).toList();
                case "isEntityInPlay" -> hulls().anyMatch(hull -> hull.visible && hull.ship == a[0]);
                case "getPlayerShip" -> friendly.get(0).ship;
                case "getTotalElapsedTime", "getTotalElapsedTimeIncludingPaused" -> 50f;
                case "endCombat" -> { ends.add((FleetSide) a[1]); yield null; }
                default -> null;
            });
        }

        private Stream<Hull> hulls() { return Stream.concat(Stream.concat(friendly.stream(), Stream.of(enemy)), auxiliary.stream()); }

        private CombatFleetManagerAPI manager(List<Hull> hulls, boolean playerSide) {
            return api(CombatFleetManagerAPI.class, (m, a) -> switch (m) {
                case "getReservesCopy" -> playerSide ? reserve : List.of();
                case "getDeployedCopy" -> hulls.stream().filter(hull -> hull.visible && hull.alive).map(hull -> hull.member).toList();
                case "getDeployedCopyDFM" -> hulls.stream().filter(hull -> hull.visible && hull.alive).map(hull -> hull.deployed).toList();
                case "getAllEverDeployedCopy" -> hulls.stream().map(hull -> hull.deployed).toList();
                case "getDestroyedCopy" -> hulls.stream().filter(hull -> !hull.alive).map(hull -> hull.member).toList();
                case "getRetreatedCopy" -> hulls.stream().filter(hull -> hull.retreated).map(hull -> hull.member).toList();
                case "getStations", "getDisabledCopy" -> List.of();
                case "getShipFor" -> hulls.stream().filter(hull -> hull.member == a[0]).map(hull -> hull.ship).findFirst().orElse(null);
                default -> null;
            });
        }
    }

    private static final class Hull {
        final int side;
        final String id, player;
        boolean alive = true, visible = true, retreated, shuttle, stationModule;
        final FleetMemberAPI member;
        final ShipAPI ship;
        final DeployedFleetMemberAPI deployed;

        Hull(int side, String id, String player) {
            this.side = side;
            this.id = id;
            this.player = Objects.requireNonNull(player);
            member = api(FleetMemberAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "canBeDeployedForCombat", "canBeDeployedForCombatAI" -> true;
                default -> null;
            });
            ship = api(ShipAPI.class, (m, a) -> switch (m) {
                case "getOwner", "getOriginalOwner" -> side;
                case "getId", "getFleetMemberId" -> id;
                case "getFleetMember" -> member;
                case "isAlive" -> alive;
                case "isHulk" -> !alive;
                case "isShuttlePod" -> shuttle;
                case "isStationModule" -> stationModule;
                case "isRetreating" -> retreated;
                case "getHitpoints" -> alive ? 100f : 0f;
                case "getMaxHitpoints" -> 100f;
                default -> null;
            });
            deployed = api(DeployedFleetMemberAPI.class, (m, a) -> switch (m) {
                case "getMember" -> member;
                case "getShip" -> ship;
                default -> null;
            });
        }

        void kill() { alive = false; visible = false; }
        void withdraw(boolean isRetreated) { alive = true; visible = false; retreated = isRetreated; }
    }
}
