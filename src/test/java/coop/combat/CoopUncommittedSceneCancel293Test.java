package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.*;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

/** Exact original native engine/callback guards. API doubles, without real game clients. */
class CoopUncommittedSceneCancel293Test {
    final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() {
        settings.setup();
        var old=Global.getSettings();var type=com.fs.starfarer.api.SettingsAPI.class;
        Global.setSettings(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type},(p,m,a)->m.getName().equals("getCurrentState")
                        ?com.fs.starfarer.api.GameState.CAMPAIGN:m.invoke(old,a))));
    }
    @AfterEach void restore() { settings.reset(); }
    @TestFactory Collection<DynamicTest> preCommitCancellationEndsOnlyTheOriginalNativeEngine() {
        var cases = new ArrayList<DynamicTest>();
        for (boolean host : List.of(false, true)) for (boolean committed : List.of(false, true))
            cases.add(DynamicTest.dynamicTest((host ? "host" : "guest") + (committed ? " committed protected" : " uncommitted cancelled"),
                    () -> cancel(host, committed)));
        return cases;
    }
    @Test void f38SessionExpiredInDeploymentClosesOnlyItsOwnUncommittedEngine() throws Exception {
        cancel(true,false,true);cancel(false,false,true);
    }
    void cancel(boolean host, boolean committed) throws Exception {cancel(host,committed,false);}
    void cancel(boolean host, boolean committed,boolean expired) throws Exception {
        try (var room = new Rig()) {
            End local = host ? room.h : room.a;
            try (var view = new CoopInvitationLifecycle293Test.View(local, room)) {
                view.show();
                var pause = (CoopSharedPauseCoordinator) get(view.bridge, "pauseCoordinator");
                pause.setEitherInCombat(true);
                String id = CoopBattleIdentity.createId(room.h.session.sessionId(), room.h.id(), 100);
                var model = new CoopBattleTransition(room.h.session.sessionId(), "st1." + id, id, room.h.id(), room.a.id(), 1);
                model.apply(CoopBattleTransition.Action.OFFER, room.h.id(), "", 1);
                model.apply(CoopBattleTransition.Action.ACCEPT, room.a.id(), "", 1);
                model.apply(CoopBattleTransition.Action.START, room.h.id(), "", 1);
                if (committed) {
                    model.apply(CoopBattleTransition.Action.SCENE_READY, room.a.id(), "", 1);
                    model.apply(CoopBattleTransition.Action.COMMIT, room.h.id(), "", 1);
                }
                set(view.bridge, "sharedBattleTransition", model);
                ((List<String>) get(view.bridge, "sharedTransitionNpcFleetIds")).add("npc");
                set(view.bridge, "localBattleActive", true); set(view.bridge, "localBattleSharesTransition", true);
                set(view.bridge, "sawCombatFrame", true); set(view.bridge, "localBattleId", id);
                var battle = ((FleetEncounterContextPlugin) view.menu.getContext()).getBattle();
                var fleet = view.sector.getPlayerFleet();
                var context = new BattleCreationContext(fleet, FleetGoal.ATTACK,
                        view.dialog.getInteractionTarget() instanceof CampaignFleetAPI enemy ? enemy : null, FleetGoal.ATTACK);
                var ended = new AtomicInteger(); var wrongEnded = new AtomicInteger();
                var engine = api(CombatEngineAPI.class, (m, a) -> switch (m) {
                    case "isInCampaign" -> true;
                    case "getContext" -> context;
                    case "endCombat" -> { assertEquals(2, a.length); assertNull(a[1], "cancellation is not a native victory/loss"); ended.incrementAndGet(); yield null; }
                    default -> null;
                });
                var foreign = api(CombatEngineAPI.class, (m, a) -> {
                    if (m.equals("endCombat")) wrongEnded.incrementAndGet();
                    return m.equals("isInCampaign") ? true : m.equals("getContext") ? context : null;
                });
                set(view.bridge, "deploymentEntryEngine", engine); set(view.bridge, "deploymentEntryNativeBattle", battle);
                set(view.bridge, "deploymentEntrySession", model.sessionId()); set(view.bridge, "deploymentEntryBattle", id);
                var nativeReturns = new AtomicInteger(); var concluded = new AtomicInteger();
                var delegate = api(InteractionDialogPlugin.class, (m, a) -> switch (m) {
                    case "getContext" -> view.menu.getContext();
                    case "backFromEngagement" -> { nativeReturns.incrementAndGet(); yield null; }
                    default -> null;
                });
                var wrapper = new CoopFleetInteractionDialogWrapper(delegate, new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    public boolean onEngage(InteractionDialogAPI dialog, String text, Object option, String type) { return false; }
                    public boolean onBackFromEngagement(InteractionDialogAPI dialog, EngagementResultAPI result) { return view.bridge.onSharedGuestSettlement(dialog, result); }
                });
                view.dialog.setPlugin(wrapper); wrapper.attachExisting(view.dialog);
                view.bridge.setBattleFleetSink(new CoopBattleBridge.BattleFleetListener() {
                    public void onLocalBattleBegun(List<String> ids) { }
                    public void onBattleConcluded(List<String> ids, boolean localBattle) { concluded.incrementAndGet(); }
                });
                if(expired){
                    set(view.bridge,"deploymentEntryOwner",local.id());
                    local.session.reset();
                    assertEquals(false,call(view.bridge,"maintainCancelledDelegatedScene",new Class<?>[]{CombatEngineAPI.class},foreign));
                    assertEquals(true,call(view.bridge,"maintainCancelledDelegatedScene",new Class<?>[]{CombatEngineAPI.class},engine));
                } else call(view.bridge, "abortSharedTransition", new Class<?>[]{String.class}, "origin preparation timed out");
                if (committed) {
                    assertEquals(CoopBattleTransition.Phase.ACTIVE, model.phase());
                    assertNull(get(view.bridge, "cancelledDelegatedScene")); assertEquals(0, ended.get());
                    assertTrue((boolean) get(view.bridge, "localBattleActive")); assertTrue(pause.effectivePaused());
                    return;
                }
                assertEquals(CoopBattleTransition.Phase.ABORTED, model.phase()); assertEquals(1, ended.get());
                assertEquals(false, call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, foreign));
                assertEquals(0, wrongEnded.get());
                call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, engine);
                assertEquals(1, ended.get(), "repeated frames cannot end the native engine twice");
                var result = api(EngagementResultAPI.class, (m, a) -> m.equals("didPlayerWin") ? true : null);
                wrapper.backFromEngagement(result); wrapper.backFromEngagement(result);
                assertEquals(0, nativeReturns.get()); assertEquals(0, concluded.get());
                assertNull(get(view.bridge, "pendingResult")); assertEquals("", get(view.bridge, "pendingOutcome"));
                assertFalse((boolean) get(view.bridge, "localBattleActive")); assertFalse(view.showing.get());
                if (host) assertFalse(pause.effectivePaused(), "host world hold clears after neutral return");
                assertFalse(room.saved.containsKey("coop.sharedRewardPools.v1"));
                assertTrue(local.net.wire.stream().noneMatch(w -> Set.of(CoopMessages.Type.BATTLE_RESULT,
                        CoopMessages.Type.ALLY_BATTLE_RESULT).contains(w.m().type())));
                assertEquals(1, ended.get()); assertEquals(0, wrongEnded.get());
            }
        }
    }

    @Test void committedSupportReturnsOnceWithoutSpoilsAfterTheOriginalAuthorityExpires() throws Exception {
        try (var room = new Rig(); var view = new CoopInvitationLifecycle293Test.View(room.b, room)) {
            String id = room.invite();
            room.active(id);
            view.show();
            var binding = room.b.binding;
            set(view.bridge, "delegated", room.b.co);
            var model = new CoopBattleTransition(room.h.session.sessionId(), "st1." + id, id, room.a.id(), room.b.id(), 1);
            model.apply(CoopBattleTransition.Action.OFFER, room.a.id(), "", 1);
            model.apply(CoopBattleTransition.Action.ACCEPT, room.b.id(), "", 1);
            model.apply(CoopBattleTransition.Action.START, room.a.id(), "", 1);
            model.apply(CoopBattleTransition.Action.SCENE_READY, room.b.id(), "", 1);
            model.apply(CoopBattleTransition.Action.COMMIT, room.a.id(), "", 1);
            set(view.bridge, "sharedBattleTransition", model);
            set(view.bridge, "localBattleActive", true);
            set(view.bridge, "localBattleSharesTransition", true);
            String personal = CoopBattleIdentity.createId(room.h.session.sessionId(), room.b.id(), 211);
            assertNotEquals(id, personal);
            set(view.bridge, "localBattleId", personal);
            var original = ((FleetEncounterContextPlugin) view.menu.getContext()).getBattle();
            var calls = new AtomicInteger();
            var engine = api(CombatEngineAPI.class, (m, a) -> {
                if (m.equals("endCombat")) {
                    assertNull(a[1]);
                    if (calls.incrementAndGet() == 1) throw new IllegalStateException("first frame not ready");
                }
                return m.equals("isInCampaign") ? true : null;
            });
            set(view.bridge, "deploymentEntryEngine", engine);
            set(view.bridge, "deploymentEntryNativeBattle", original);
            set(view.bridge, "deploymentEntrySession", model.sessionId());
            set(view.bridge, "deploymentEntryBattle", id);
            var signature = new Class<?>[]{CoopDelegatedBattleCoordinator.Binding.class, CoopDelegatedExit.class};
            assertEquals(false, call(view.bridge, "leaveDelegatedScene", signature, binding, CoopDelegatedExit.WITHDRAWAL));
            assertEquals(true, call(view.bridge, "leaveDelegatedScene", signature, binding, CoopDelegatedExit.AUTHORITY_EXPIRED));
            assertEquals(1, calls.get());
            room.now.addAndGet(1001);
            call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, engine);
            call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, engine);
            assertEquals(2, calls.get());
            assertEquals(CoopBattleTransition.Phase.ACTIVE, model.phase());
            var result = api(EngagementResultAPI.class, (m,a) -> m.equals("didPlayerWin") ? true : null);
            assertTrue(view.bridge.onSharedGuestSettlement(view.dialog, result));
            assertTrue(view.bridge.onSharedGuestSettlement(view.dialog, result));
            assertFalse(view.showing.get());
            assertNull(get(view.bridge,"sharedBattleTransition"));
            assertNull(get(view.bridge,"pendingResult")); assertFalse((boolean)get(view.bridge,"localBattleActive"));
            assertTrue(room.b.net.wire.stream().noneMatch(w -> Set.of(CoopMessages.Type.BATTLE_RESULT,
                    CoopMessages.Type.ALLY_BATTLE_RESULT, CoopMessages.Type.BATTLE_END).contains(w.m().type())));
            room.deliver(room.b,room.h);
            assertEquals(0, room.h.settled);
        }
    }

    @TestFactory Collection<DynamicTest> dispatchedNativeEntryWaitsForItsLateEngineAndBattleWitness() {
        var cases = new ArrayList<DynamicTest>();
        for (boolean host : List.of(false, true)) cases.add(DynamicTest.dynamicTest(host ? "host" : "guest", () -> {
            try (var room = new Rig(); var view = new CoopInvitationLifecycle293Test.View(host ? room.h : room.a, room)) {
                End local = host ? room.h : room.a;
                String id = CoopBattleIdentity.createId(room.h.session.sessionId(), room.h.id(), 100);
                var model = new CoopBattleTransition(room.h.session.sessionId(), "st1." + id, id, room.h.id(), room.a.id(), 1);
                model.apply(CoopBattleTransition.Action.OFFER, room.h.id(), "", 1);
                model.apply(CoopBattleTransition.Action.ACCEPT, room.a.id(), "", 1);
                model.apply(CoopBattleTransition.Action.START, room.h.id(), "", 1);
                set(view.bridge, "sharedBattleTransition", model);
                ((List<String>) get(view.bridge, "sharedTransitionNpcFleetIds")).add("npc");
                var nativeBattle = new AtomicReference<BattleAPI>();
                var fleet = (CampaignFleetAPI) java.lang.reflect.Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),
                        new Class<?>[]{CampaignFleetAPI.class}, (p, m, a) -> m.getName().equals("getBattle")
                                ? (view.left?null:nativeBattle.get()) : m.invoke(view.sector.getPlayerFleet(), a));
                var context = api(FleetEncounterContextPlugin.class, (m, a) -> m.equals("getBattle") ? nativeBattle.get() : null);
                var calls = new AtomicInteger();
                var nativeMenu = api(InteractionDialogPlugin.class, (m, a) -> switch (m) {
                    case "getContext" -> context;
                    case "optionSelected" -> { calls.incrementAndGet(); yield null; }
                    default -> null;
                });
                var wrapper = new CoopFleetInteractionDialogWrapper(nativeMenu, new CoopFleetInteractionDialogWrapper.EngageOptionListener() {
                    public boolean onEngage(InteractionDialogAPI dialog, String text, Object option, String type) { return false; }
                    public boolean onBackFromEngagement(InteractionDialogAPI dialog, EngagementResultAPI result) { return view.bridge.onSharedGuestSettlement(dialog, result); }
                });
                view.dialog.setPlugin(wrapper); wrapper.attachExisting(view.dialog);
                Global.setSector((SectorAPI) java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                        (p, m, a) -> m.getName().equals("getPlayerFleet") ? fleet : m.invoke(view.sector, a)));
                wrapper.optionSelected("Continue", OptionId.CONTINUE_INTO_BATTLE);
                assertTrue(wrapper.hasRequestedNativeBattleEntry()); assertEquals(1, calls.get());
                call(view.bridge, "abortSharedTransition", new Class<?>[]{String.class}, "origin stopped after native entry request");
                assertTrue(view.showing.get(), "an actual native request waits for neutral scene return");
                assertEquals("NATIVE_RETURN",view.bridge.saveHold("",""),"dispatched original admission still awaiting its late engine");
                var ends = new AtomicInteger(); var paused = new AtomicBoolean();
                var creation = new BattleCreationContext(fleet, FleetGoal.ATTACK, (CampaignFleetAPI) view.dialog.getInteractionTarget(), FleetGoal.ATTACK);
                var engine = api(CombatEngineAPI.class, (m, a) -> switch (m) {
                    case "isInCampaign" -> true;
                    case "getContext" -> creation;
                    case "setPaused" -> { paused.set((boolean) a[0]); yield null; }
                    case "endCombat" -> { assertNull(a[1]); ends.incrementAndGet(); yield null; }
                    default -> null;
                });
                assertEquals(true, call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, engine));
                assertEquals(0, ends.get()); assertTrue(paused.get());
                nativeBattle.set(api(BattleAPI.class, (m, a) -> switch(m){
                    case "isInvolved"->!view.left;
                    case "leave"->{view.left=true;yield null;}
                    case "finish"->{view.done=true;yield null;}
                    case "isDone"->view.done;
                    default->null;
                }));
                call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, engine);
                call(view.bridge, "maintainCancelledDelegatedScene", new Class<?>[]{CombatEngineAPI.class}, engine);
                assertEquals(1, ends.get()); assertFalse(paused.get());
                wrapper.backFromEngagement(api(EngagementResultAPI.class, (m, a) -> null));
                assertFalse(view.showing.get()); assertEquals(1, calls.get()); assertNull(get(view.bridge, "pendingResult"));
                assertFalse(view.bridge.needsOriginalSceneForSave(),"the exact return clears the hold");
            }
        }));
        return cases;
    }

    @Test void startPermissionWithoutDispatchCannotHoldAnUntouchedCampaignCut() throws Exception {
        try (var room = new Rig(); var view = new CoopInvitationLifecycle293Test.View(room.h, room)) {
            var sid=room.h.session.sessionId();
            var id=CoopBattleIdentity.createId(sid, room.h.id(), 100);
            var model=new CoopBattleTransition(sid,"st1."+id,id,room.h.id(),room.a.id(),1);
            assertTrue(model.apply(CoopBattleTransition.Action.OFFER,room.h.id(),"",1));
            assertTrue(model.apply(CoopBattleTransition.Action.ACCEPT,room.a.id(),"",1));
            assertTrue(model.apply(CoopBattleTransition.Action.START,room.h.id(),"",1));
            set(view.bridge,"sharedBattleTransition",model);
            call(view.bridge,"abortSharedTransition",new Class<?>[]{String.class},"never dispatched");
            assertEquals(CoopBattleTransition.Phase.ABORTED,model.phase());
            assertFalse(view.bridge.needsOriginalSceneForSave());
        }
    }

    @Test void cancelledTransitionFromAClearedSessionCannotCaptureANewNativeScene() throws Exception {
        try (var room = new Rig(); var view = new CoopInvitationLifecycle293Test.View(room.h, room)) {
            view.show();
            String id = CoopBattleIdentity.createId(room.h.session.sessionId(), room.h.id(), 100);
            var model = new CoopBattleTransition(room.h.session.sessionId(), "st1." + id, id, room.h.id(), room.a.id(), 1);
            model.apply(CoopBattleTransition.Action.OFFER, room.h.id(), "", 1);
            model.apply(CoopBattleTransition.Action.ABORT, room.h.id(), "old timeout", 1);
            set(view.bridge, "sharedBattleTransition", model);
            set(view.bridge, "pendingPreEngageDialog", view.dialog);
            room.h.session.reset();
            call(view.bridge, "captureCancelledUncommittedSharedScene", new Class<?>[0]);
            assertNull(get(view.bridge, "cancelledDelegatedScene")); assertTrue(view.showing.get()); assertEquals(0, view.menu.calls);
        }
    }
}
