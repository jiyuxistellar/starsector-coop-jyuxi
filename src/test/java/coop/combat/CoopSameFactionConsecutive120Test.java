package coop.combat;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import coop.net.CoopMessages.BattleTransitionAction;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.lwjgl.util.vector.Vector2f;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static coop.combat.CoopD11CFMultiReturnTest.model;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.message;
import static coop.combat.CoopFreshPursuitInvitation297Test.Host;
import static coop.combat.CoopFreshPursuitInvitation297Test.Stage;
import static org.junit.jupiter.api.Assertions.*;

/** Campaign dialogue and real bridge/network handlers, with a finite native scene fixture. */
class CoopSameFactionConsecutive120Test {
    @TestFactory Collection<DynamicTest> twoRoundsShareNeitherConsentNorSettlement() {
        var tests = new ArrayList<DynamicTest>();
        for (int size : List.of(2, 3, 4)) {
            for (boolean sameId : List.of(false, true)) {
                tests.add(DynamicTest.dynamicTest(size + "p same faction same fleet=" + sameId,
                        () -> twoRounds(size, sameId)));
            }
        }
        return tests;
    }

    private static void twoRounds(int size, boolean sameId) throws Exception {
        var settings = new CoopD11CSStationInitialTest();
        settings.setup();
        Global.setSettings(api(SettingsAPI.class, (name, args) -> switch (name) {
            case "getCurrentState" -> GameState.CAMPAIGN;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
        try (var room = new Rig(); var host = new Host(room, size)) {
            var screens = new ArrayList<CoopInvitationConsent294Test.Screen>();
            for (End guest : host.all.subList(1, size)) {
                screens.add(new CoopInvitationConsent294Test.Screen(guest, room, false));
            }
            try {
                var faction = api(FactionAPI.class, (name, args) -> name.equals("getId") ? "persean" : null);
                var first = targetOfFaction(host.stage("persean-patrol-a"), faction);
                var firstModel = invite(room, host, first, screens, 1, 1, faction);
                var oldReady = finishRound(room, host, first, firstModel, screens.get(0), host.all.get(1), "WIN");
                var oldPool = settle(room, host, first, host.all.get(1), 30);
                var oldRecord = pools(room).get(oldPool);

                host.current.set(null);
                host.currentBattle.set(null);
                host.use();
                host.bridge.ensureGuestEncounterWrapped(host.sector);

                var next = targetOfFaction(host.stage(sameId ? first.targetId : "persean-patrol-b"), faction);
                assertNotSame(first.battle, next.battle);
                assertSame(first.page.target.get().getFaction(), next.page.target.get().getFaction());
                assertEquals(sameId, first.targetId.equals(next.targetId));

                int seat = size - 1;
                var nextModel = invite(room, host, next, screens, seat, 2, faction);
                assertNotEquals(firstModel.battleId(), nextModel.battleId());
                assertNotEquals(firstModel.transitionId(), nextModel.transitionId());

                host.use();
                host.bridge.handle(oldReady);
                assertSame(nextModel, host.model());
                assertEquals(CoopBattleTransition.Phase.STARTING, nextModel.phase());
                assertEquals(Set.of(host.all.get(seat).id()), nextModel.participantPlayerIds());
                assertEquals(Map.of(oldPool, oldRecord), pools(room),
                        "delayed RETURN_READY cannot alter or create a reward pool");
                var authenticatedOldCommit = room.h.net.wire.stream().map(Wire::m)
                        .filter(w -> matches(w, firstModel, BattleTransitionAction.RETURN_COMMIT))
                        .findFirst().orElseThrow();
                screens.get(0).show();
                screens.get(0).bridge.handle(authenticatedOldCommit);
                assertEquals(seat == 1 ? CoopBattleTransition.Phase.STARTING : CoopBattleTransition.Phase.ABORTED,
                        model(screens.get(0).bridge).phase(), "old sealed return belongs only to the old fight");

                finishRound(room, host, next, nextModel, screens.get(seat - 1), host.all.get(seat), "WIN");
                var newPool = settle(room, host, next, host.all.get(seat), 45);
                assertNotEquals(oldPool, newPool);
                assertEquals(oldRecord, pools(room).get(oldPool));
                assertEquals(2, pools(room).size());
            } finally {
                screens.forEach(CoopInvitationConsent294Test.Screen::close);
            }
        } finally {
            settings.reset();
        }
    }

    private static Stage targetOfFaction(Stage stage, FactionAPI faction) {
        var target = (CampaignFleetAPI) Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                new Class<?>[]{CampaignFleetAPI.class}, (proxy, method, args) ->
                        method.getName().equals("getFaction") ? faction : method.invoke(stage.target, args));
        stage.page.target.set(target);
        return stage;
    }

    private static CoopBattleTransition invite(Rig room, Host host, Stage stage,
                                                List<CoopInvitationConsent294Test.Screen> screens,
                                                int participatingSeat, int round, FactionAPI faction) throws Exception {
        room.h.net.wire.clear();
        host.use();
        stage.page.show(OptionId.ENGAGE, OptionId.LEAVE);
        stage.wrapper.optionSelected("Engage", OptionId.ENGAGE);
        var transition = host.model();
        assertEquals(CoopBattleTransition.Phase.OFFERED, transition.phase());
        assertTrue(stage.menu.selected.isEmpty());
        GuestWorld participatingWorld = null;
        for (int seat = 1; seat < host.all.size(); seat++) {
            var guest = host.all.get(seat);
            guest.net.wire.clear();
            var screen = screens.get(seat - 1);
            screen.show();
            var offer = host.offered(guest);
            var world = new GuestWorld(screen, stage.targetId, faction);
            Global.setSector(world.sector);
            screen.bridge.handle(offer);
            invoke(screen.bridge, "driveJoinConsent", new Class<?>[]{SectorAPI.class}, world.sector);
            invoke(screen.bridge, "driveJoinConsent", new Class<?>[]{SectorAPI.class}, world.sector);
            assertEquals(round, screen.prompts.size(), "one fresh prompt per native encounter");
            assertEquals(0, CoopInvitationConsent294Test.actions(guest, BattleTransitionAction.ACCEPT));
            if (seat == participatingSeat) {
                screen.prompts.get(round - 1).optionSelected("Join", CoopBattleJoinDialog.JOIN);
                driveGuestPicker(room, screen, world);
                assertTrue(world.menu.selected.isEmpty(), "supporting native Engage waits for authority START");
                participatingWorld = world;
            } else {
                screen.prompts.get(round - 1).optionSelected("Decline", CoopBattleJoinDialog.DECLINE);
            }
            host.forward(guest);
            host.use();
            stage.wrapper.advance(.016f);
            if (seat < host.all.size() - 1) {
                assertTrue(stage.menu.selected.isEmpty(), "unfinished consent barrier holds native Engage");
            }
        }
        assertEquals(List.of(OptionId.ENGAGE), stage.menu.selected);
        assertEquals(CoopBattleTransition.Phase.STARTING, transition.phase());

        var guest = host.all.get(participatingSeat);
        var screen = screens.get(participatingSeat - 1);
        assertNotNull(participatingWorld);
        Global.setSector(participatingWorld.sector);
        var start = outbound(room, guest, transition, BattleTransitionAction.START);
        screen.bridge.handle(start);
        assertEquals(CoopBattleTransition.Phase.STARTING, model(screen.bridge).phase());
        screen.current().getPlugin().advance(.016f);
        screen.bridge.handle(start);
        screen.current().getPlugin().advance(.016f);
        assertEquals(List.of(OptionId.ENGAGE), participatingWorld.menu.selected);
        return transition;
    }

    private static CoopMessages.Message finishRound(Rig room, Host host, Stage stage, CoopBattleTransition transition,
                                                     CoopInvitationConsent294Test.Screen screen, End guest,
                                                     String result) throws Exception {
        host.use();
        witnessNativeScene(host.bridge, stage.targetId, transition.battleId());
        var hostDeployment = witnessDeployment(host.bridge, stage, transition.battleId());
        host.bridge.handle(message(room, transition, guest, BattleTransitionAction.SCENE_READY, "native scene ready"));
        assertEquals(CoopBattleTransition.Phase.ACTIVE, transition.phase());
        screen.show();
        var guestModel = model(screen.bridge);
        guestModel.apply(CoopBattleTransition.Action.SCENE_READY, guest.id(), "native scene ready", room.now.get());
        var guestEngine = witnessNativeScene(screen.bridge, stage.targetId,
                CoopBattleIdentity.createId(guest.session.sessionId(), guest.id(), room.now.incrementAndGet()));
        set(screen.bridge, "engageDialogBecameBattle", true);
        var guestDeployment = witnessDeployment(screen.bridge, stage, transition.battleId());
        screen.bridge.handle(outbound(room, guest, transition, BattleTransitionAction.COMMIT));
        assertEquals(CoopBattleTransition.Phase.ACTIVE, guestModel.phase());

        host.use();
        invoke(host.bridge, "endLocalBattle", new Class<?>[]{String.class}, result);
        assertCleanup(host.bridge, hostDeployment);
        assertEquals(CoopBattleTransition.Phase.RETURNING, transition.phase());
        screen.show();
        screen.bridge.handle(outbound(room, guest, transition, BattleTransitionAction.RETURN_BEGIN));
        assertEquals(1, guestEngine.ends);
        invoke(screen.bridge, "endLocalBattle", new Class<?>[]{String.class}, result);
        assertCleanup(screen.bridge, guestDeployment);
        var ready = guest.net.wire.stream().map(Wire::m)
                .filter(w -> matches(w, transition, BattleTransitionAction.RETURN_READY))
                .findFirst().orElseThrow();
        host.use();
        host.bridge.handle(ready);
        assertEquals(CoopBattleTransition.Phase.CLOSED, transition.phase());
        screen.show();
        screen.bridge.handle(outbound(room, guest, transition, BattleTransitionAction.RETURN_COMMIT));
        assertEquals(CoopBattleTransition.Phase.CLOSED, guestModel.phase());
        assertEquals(1, guestEngine.ends);
        screen.open.set(null);
        invoke(screen.bridge, "driveEngageDialog", new Class<?>[]{SectorAPI.class}, screen.sector);
        return ready;
    }

    private static CoopD11CFReturnExitTest.Engine witnessNativeScene(CoopBattleBridge bridge,
                                                                    String targetId, String localId) throws Exception {
        var engine = new CoopD11CFReturnExitTest.Engine();
        set(bridge, "authorityReplicaEngine", engine.api);
        set(bridge, "localBattleActive", true);
        set(bridge, "sawCombatFrame", true);
        set(bridge, "localBattleSharesTransition", true);
        set(bridge, "localBattleId", localId);
        set(bridge, "localBattleLocationName", get(bridge, "sharedTransitionLocationName"));
        ((List<String>) get(bridge, "localBattleNpcFleetIds")).add(targetId);
        return engine;
    }

    private static CoopCombatDeploymentEntry281Test.Scene witnessDeployment(CoopBattleBridge bridge, Stage stage,
                                                                            String battleId) throws Exception {
        var scene = new CoopCombatDeploymentEntry281Test.Scene();
        var entry = scene.listen(ship -> false, true);
        assertEquals(List.of(entry), scene.listeners);
        assertTrue(scene.data.containsValue(entry));
        set(bridge, "deploymentEntry", entry);
        set(bridge, "deploymentEntryEngine", scene.engine);
        set(bridge, "deploymentEntryNativeBattle", stage.battle);
        set(bridge, "deploymentEntryBattle", battleId);
        set(bridge, "recoveryRound", battleId);
        return scene;
    }

    private static void assertCleanup(CoopBattleBridge bridge, CoopCombatDeploymentEntry281Test.Scene scene) throws Exception {
        assertFalse((boolean) get(bridge, "localBattleActive"));
        assertTrue(scene.listeners.isEmpty(), "returned combat no longer has a deployment listener");
        assertTrue(scene.data.isEmpty(), "the retired deployment hook was removed from the native engine");
        assertNull(get(bridge, "deploymentEntry"));
        assertNull(get(bridge, "deploymentEntryEngine"));
        assertNull(get(bridge, "deploymentEntryNativeBattle"));
        assertEquals("", get(bridge, "deploymentEntryBattle"));
        assertEquals("", get(bridge, "recoveryRound"));
        assertTrue(((List<?>) get(bridge, "localBattleNpcFleetIds")).isEmpty());
    }

    private static String settle(Rig room, Host host, Stage stage, End winner, int amount) throws Exception {
        host.use();
        var expected = Set.of(room.h.id(), winner.id());
        assertEquals(expected, host.bridge.rewardPlayers(stage.dialog));
        var rewards = host.bridge.sharedRewards(stage.dialog);
        var old = new LinkedHashSet<>(pools(room).keySet());
        var credits = host.player.getCargo().getCredits();
        credits.add(amount);
        rewards.captureGeneratedCredits(amount, expected);
        var pool = pools(room).keySet().stream().filter(key -> !old.contains(key)).findFirst().orElseThrow();
        var claim = new JSONObject().put("action", "CLAIM").put("id", pool).put("items", new JSONArray(List.of("credits")));
        var reply = new CoopMessages.Message(CoopMessages.Type.REWARD_POOL, room.h.session.sessionId(), room.now.incrementAndGet(),
                room.now.get(), new JSONObject().put("body", claim.toString()).toString(), winner.id());
        rewards.submitChoice(pool, Set.of());
        rewards.handle(reply);
        var awarded = pools(room).get(pool);
        assertTrue(new JSONObject(awarded).getBoolean("resolved"));
        assertEquals(winner.id(), new JSONObject(awarded).getJSONArray("awards").getJSONObject(0).getString("winner"));
        assertEquals(0f, credits.get());
        rewards.handle(reply);
        assertEquals(awarded, pools(room).get(pool));
        return pool;
    }

    private static Map<String, String> pools(Rig room) {
        return (Map<String, String>) room.saved.getOrDefault("coop.sharedRewardPools.v1", Map.of());
    }

    static void driveGuestPicker(Rig room, CoopInvitationConsent294Test.Screen screen, GuestWorld world) throws Exception {
        assertNotNull(get(screen.bridge, "pendingEngage"));
        var types = new Class<?>[]{SectorAPI.class, long.class};
        invoke(screen.bridge, "drivePendingEngage", types, world.sector, room.now.get());
        invoke(screen.bridge, "drivePendingEngage", types, world.sector, room.now.get());
        assertNull(get(screen.bridge, "pendingEngage"), "the native prompt consumed the staged entry");
        assertSame(world.page.dialog, screen.current());
    }

    static final class GuestWorld {
        final CoopRemoteHostMenu288Test.Page page;
        final SectorAPI sector;
        CoopFreshPursuitInvitation297Test.NativeMenu menu;

        GuestWorld(CoopInvitationConsent294Test.Screen screen, String targetId, FactionAPI faction) {
            var fleets = new ArrayList<CampaignFleetAPI>();
            var location = api(LocationAPI.class, (name, args) -> switch (name) {
                case "getId" -> "corvus";
                case "getName" -> "Corvus";
                case "getFleets" -> fleets;
                default -> null;
            });
            var fleetData = api(FleetDataAPI.class, (name, args) -> switch (name) {
                case "getMembersListCopy", "getSnapshot" -> List.of();
                default -> null;
            });
            var playerAt = new Vector2f(100, 200);
            var targetAt = new Vector2f(500, 600);
            var player = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getFleetData" -> fleetData;
                case "getLocation" -> playerAt;
                case "getContainingLocation" -> location;
                case "isHostileTo", "isPlayerFleet" -> true;
                default -> null;
            });
            var memory = coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId", targetId)));
            var target = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> targetId;
                case "getFaction" -> faction;
                case "getLocation" -> targetAt;
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> memory;
                case "isHostileTo" -> true;
                default -> null;
            });
            fleets.add(target);
            page = new CoopRemoteHostMenu288Test.Page(screen.open);
            page.target.set(target);
            page.show(OptionId.ENGAGE, OptionId.LEAVE);
            var context = api(FleetEncounterContextPlugin.class, (name, args) -> null);
            screen.nativePicker = selected -> {
                assertSame(target, selected);
                menu = new CoopFreshPursuitInvitation297Test.NativeMenu(new AtomicReference<>(context));
                page.plugin.set(menu);
                return page.dialog;
            };
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getPlayerFleet" -> player;
                        case "getAllLocations" -> List.of(location);
                        case "getCurrentLocation" -> location;
                        default -> method.invoke(screen.sector, args);
                    });
        }
    }

    private static CoopMessages.Message outbound(Rig room, End guest, CoopBattleTransition transition,
                                                 BattleTransitionAction action) {
        return room.h.net.wire.stream().filter(w -> matches(w.m(), transition, action))
                .filter(w -> w.to().isBlank() || w.to().equals(guest.id()))
                .map(Wire::m).findFirst().orElseThrow();
    }

    private static boolean matches(CoopMessages.Message message, CoopBattleTransition transition, BattleTransitionAction action) {
        if (message.type() != CoopMessages.Type.BATTLE_TRANSITION) return false;
        var data = CoopMessages.parseBattleTransition(message);
        return data.action() == action && data.battleId().equals(transition.battleId());
    }
}
