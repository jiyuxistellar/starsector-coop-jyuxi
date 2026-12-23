package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import coop.time.CoopSharedPauseCoordinator;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopParallelBattleInvitationTest {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() { settings.setup(); }
    @AfterEach void restore() { settings.reset(); }

    private CoopBattleBridge host(Rig r) throws Exception {
        r.h.session.recordSeedLock(123, "seed", "fp");
        var bridge = new CoopBattleBridge(r.h.net, r.h.session, r.now::get, new CoopSharedPauseCoordinator());
        set(bridge, "delegated", r.h.co);
        return bridge;
    }

    @Test void hostJoiningSpectatorInvitesOnlyThatFreePlayer() throws Exception {
        try (var r = new Rig()) {
            var bridge = host(r);
            String first = r.invite("first");
            r.active(first);
            var location = api(LocationAPI.class, (m, a) -> m.equals("getName") ? "Corvus" : null);
            var battle = api(BattleAPI.class, (m, a) -> m.equals("isInvolved") ? true : null);
            var player = api(CampaignFleetAPI.class, (m, a) -> m.equals("getContainingLocation") ? location : null);
            var target = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getBattle" -> battle;
                case "getId" -> "second";
                case "getName" -> "Ganymede";
                case "isHostileTo" -> true;
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (m, a) -> switch (m) {
                case "getPlayerFleet" -> player;
                case "getPersistentData" -> r.saved;
                default -> null;
            }));
            var dialog = api(InteractionDialogAPI.class, (m, a) -> m.equals("getInteractionTarget") ? target : null);
            set(bridge, "pendingEncounterInitiator", r.c.id());
            set(bridge, "acceptedHostEntryDialog", dialog);
            set(bridge, "acceptedHostEntryOwner", r.c.id());
            set(bridge, "acceptedHostEntryTarget", "second");
            r.h.net.wire.clear();
            assertTrue(bridge.onHostFleetEngageSelected(dialog, "Engage", OptionId.ENGAGE, "native"));
            var second = (CoopBattleTransition) get(bridge, "sharedBattleTransition");
            assertNotEquals(first, second.battleId());
            assertEquals(Set.of(r.c.id()), second.participantPlayerIds());
            assertEquals(Set.of(r.c.id()), r.h.net.wire.stream()
                    .filter(row -> row.m().type() == CoopMessages.Type.BATTLE_TRANSITION)
                    .map(Wire::to).collect(Collectors.toSet()));
            assertEquals(first, r.a.binding.battleId());
            assertEquals(first, r.b.binding.battleId());
            assertEquals(Set.of(r.a.id(), r.b.id()), r.a.binding.players());
        }
    }

    @Test void independentNativeHostSceneStaysSoloWhenAllGuestsAlreadyReserved() throws Exception {
        try (var r = new Rig()) {
            var bridge = host(r);
            assertTrue(r.h.co.offer("first", r.a.id(), 1, "Scuttle", "Smok"));
            r.h.net.wire.clear();
            set(bridge, "localBattleId", "host-second");
            set(bridge, "localBattleActive", true);
            @SuppressWarnings("unchecked") var targets = (List<String>) get(bridge, "localBattleNpcFleetIds");
            targets.add("second");
            var lateOffer = CoopBattleBridge.class.getDeclaredMethod("offerSharedTransitionForLocalBattle");
            lateOffer.setAccessible(true);
            lateOffer.invoke(bridge);
            assertNull(get(bridge, "sharedBattleTransition"));
            assertEquals("host-second", get(bridge, "hostSoloDeclinedBattleId"));
            assertTrue(r.h.net.wire.isEmpty());
        }
    }

    @Test void hostAndOneGuestKeepTheirNativeBattleAndPursuitWhileTheOtherGuestReturnsFromADefeat() throws Exception {
        try (var room = new Rig(3); var host = new CoopFreshPursuitInvitation297Test.Host(room,3)) {
            set(host.bridge,"delegated",room.h.co);
            room.h.originalPersonal="npc";room.h.missionActor=room.b.id();
            room.b.protectedTarget = "npc";
            room.b.requestedPatrolSeq = 10;
            assertTrue(room.h.co.offerPersonalEncounter("npc",room.b.id(),10,"West patrol","Galatia"));
            assertTrue(room.h.net.wire.stream().allMatch(wire -> wire.to().equals(room.b.id())));
            room.deliver(room.h,room.b);
            var west = room.b.co.binding();
            assertEquals(Set.of(room.b.id()),west.players());
            room.action(west.battleId(),room.b,CoopMessages.BattleTransitionAction.START);
            room.action(west.battleId(),room.b,CoopMessages.BattleTransitionAction.COMMIT);
            host.bridge.handle(CoopMessages.battleBegin(room.h.session.sessionId(),1,room.now.get(),west.battleId(),
                    room.b.id(),"Galatia","West patrol","npc",CoopMessages.BattleKind.PLAYER).withSenderId(room.b.id()));
            assertTrue(host.bridge.isRemotePlayerInCombat(room.b.id()));

            var stage = host.stage("east-host-target");
            stage.page.show(OptionId.ENGAGE,OptionId.LEAVE);
            stage.wrapper.optionSelected("接敌",OptionId.ENGAGE);
            assertEquals(Set.of(room.a.id()),host.model().participantPlayerIds());
            assertEquals(Set.of(room.a.id()),host.offers().stream().map(Wire::to).collect(Collectors.toSet()));
            String east = host.model().battleId();
            assertNotEquals(east,west.battleId());
            assertTrue(host.model().apply(CoopBattleTransition.Action.ACCEPT,room.a.id(),"join",room.now.get()));
            assertTrue(host.model().apply(CoopBattleTransition.Action.START,room.h.id(),"start",room.now.get()));
            stage.wrapper.advance(.016f);
            assertEquals(List.of(OptionId.ENGAGE),stage.menu.selected);
            var eastSource = new CoopCombatEntityStream.Sender(room.h.session.sessionId(),east,room.h.id());
            set(host.bridge,"entityStreamSender",eastSource);
            var home = CoopCombatPause280Test.activate(host.bridge,room.h.session,room.h.id(),Set.of(room.a.id()),east);
            try (var ally = CoopD11BQPursuitTest.fresh(room.a,room);
                 var independent = CoopD11BQPursuitTest.fresh(room.b,room)) {
                CoopCombatPause280Test.activate(ally,room.a.session,room.h.id(),Set.of(room.a.id()),east);
                CoopCombatPause280Test.hello(ally,eastSource.epoch,true);
                set(independent,"delegated",room.b.co);
                CoopCombatPause280Test.activate(independent,room.b.session,room.b.id(),Set.of(),west.battleId());
                var hEngine = new CoopCombatPause280Test.Engine();
                var aEngine = new CoopCombatPause280Test.Engine();
                var bEngine = new CoopCombatPause280Test.Engine();
                var remember = CoopBattleBridge.class.getDeclaredMethod("rememberCommittedScene",CombatEngineAPI.class,String.class);
                remember.setAccessible(true);
                remember.invoke(independent,bEngine.api,room.b.id());
                CoopCombatPause280Test.drive(host.bridge,hEngine);
                deliverPrimaryPause(room,ally,aEngine);
                assertFalse(aEngine.paused);
                assertFalse(bEngine.paused);
                CoopCombatPause280Test.press(host.bridge,hEngine);
                deliverPrimaryPause(room,ally,aEngine);
                assertTrue(hEngine.paused);
                assertTrue(aEngine.paused);
                assertFalse(bEngine.paused);
                CoopCombatPause280Test.press(independent,bEngine);
                assertTrue(bEngine.paused);
                CoopCombatPause280Test.press(host.bridge,hEngine);
                deliverPrimaryPause(room,ally,aEngine);
                assertFalse(aEngine.paused);
                assertTrue(bEngine.paused);
                CoopCombatPause280Test.press(independent,bEngine);
                assertFalse(bEngine.paused);

                var campaign = new CoopSharedPauseCoordinator();
                campaign.setEitherInCombat(host.bridge.isAnyCoopBattleActive());
                assertTrue(campaign.effectivePaused());
                room.action(west.battleId(),room.b,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"LOSS");
                room.action(west.battleId(),room.b,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
                assertEquals(0,room.h.settled);
            room.originalResult(west,"LOSS");
                assertEquals(1,room.h.settled);
                assertEquals(Set.of(room.b.id()),room.h.rewardPlayers);
                assertEquals(CoopBattleTransition.Phase.ACTIVE,home.phase());
                assertTrue(room.b.co.requestPursuit());
                room.deliver(room.b,room.h);
                assertTrue(room.h.net.wire.stream().filter(wire -> wire.m().type() == CoopMessages.Type.DELEGATED_BATTLE)
                        .anyMatch(wire -> "PURSUIT_CANCEL".equals(CoopMessages.payload(wire.m()).requiredString("action"))));
                room.b.co.localClosed();
                host.bridge.handle(CoopMessages.battleEnd(room.h.session.sessionId(),2,room.now.get(),west.battleId(),
                        room.b.id(),"LOSS").withSenderId(room.b.id()));
                assertFalse(host.bridge.isRemotePlayerInCombat(room.b.id()));
                campaign.setEitherInCombat(host.bridge.isAnyCoopBattleActive());
                assertTrue(campaign.effectivePaused());

                closePrimary(room,host,stage,home);
                var ledger = new CoopSharedRewardService(room.h.net,room.h.session);
                var eastPermit = ledger.authorizeSharedBattle(stage.targetId,room.h.id(),host.bridge.rewardPlayers(stage.dialog),east);
                var westPermit = ledger.authorizeSharedBattle("npc",room.b.id(),room.h.rewardPlayers,west.battleId());
                assertEquals(Set.of(room.h.id(),room.a.id()),permitPlayers(room.saved,eastPermit));
                assertEquals(Set.of(room.b.id()),permitPlayers(room.saved,westPermit));
                campaign.setEitherInCombat(host.bridge.isAnyCoopBattleActive());
                assertFalse(campaign.effectivePaused());
                stage.page.show(OptionId.PURSUE,OptionId.LET_THEM_GO);
                stage.wrapper.optionSelected("追击",OptionId.PURSUE);
                assertEquals(Set.of(room.a.id()),host.model().participantPlayerIds());
                assertEquals(Set.of(room.a.id()),host.offers().stream().map(Wire::to).collect(Collectors.toSet()));
                assertNotEquals(east,host.model().battleId());
                assertNotEquals(west.battleId(),host.model().battleId());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void closePrimary(Rig room,CoopFreshPursuitInvitation297Test.Host host,
                                     CoopFreshPursuitInvitation297Test.Stage stage,CoopBattleTransition model) throws Exception {
        assertTrue(model.apply(CoopBattleTransition.Action.RETURN_BEGIN,room.h.id(),"WIN",room.now.get()));
        assertTrue(model.apply(CoopBattleTransition.Action.RETURN_READY,room.a.id(),"campaign",room.now.get()));
        assertTrue(model.apply(CoopBattleTransition.Action.RETURN_COMMIT,room.h.id(),"returned",room.now.get()));
        set(host.bridge,"localBattleId",model.battleId());
        set(host.bridge,"localBattleActive",false);
        set(host.bridge,"sharedEncounterInitiator",room.h.id());
        ((List<String>)get(host.bridge,"sharedTransitionNpcFleetIds")).add(stage.targetId);
        ((Deque<BattleAPI>)get(host.bridge,"sharedCampaignBattles")).add(stage.battle);
        stage.context.set(new CoopFreshPursuitInvitation297Test.ReturnedContext(stage.battle));
        stage.wrapper.backFromEngagement(api(EngagementResultAPI.class,(m,a)->null));
        assertEquals(Set.of(room.h.id(),room.a.id()),host.bridge.rewardPlayers(stage.dialog));
        set(host.bridge,"pendingEncounterInitiator","");
        room.h.net.wire.clear();
    }

    private static void deliverPrimaryPause(Rig room,CoopBattleBridge ally,CoopCombatPause280Test.Engine engine) throws Exception {
        var state = new ArrayList<Wire>();
        for (var wire : room.h.net.wire) if (wire.m().type() == CoopMessages.Type.COMBAT_PAUSE) state.add(wire);
        assertFalse(state.isEmpty());
        room.h.net.wire.removeAll(state);
        for (var wire : state) {
            assertEquals(room.a.id(),wire.to());
            ally.handle(wire.m());
        }
        CoopCombatPause280Test.drive(ally,engine);
    }

    private static Set<String> permitPlayers(Map<String,Object> saved,String permit) throws Exception {
        var permits = assertInstanceOf(Map.class,saved.get("coop.rewardBattlePermits.v1"));
        var listed = new org.json.JSONObject((String)permits.get(permit)).getJSONArray("players");
        var players = new LinkedHashSet<String>();
        for (int i=0;i<listed.length();i++) players.add(listed.getString(i));
        return players;
    }
}
