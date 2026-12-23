package coop.combat;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite real-handler and native API boundaries, not graphical multiplayer acceptance. */
class CoopBattleFlow308Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void restore(){settings.reset();}

    @Test void entryGatesConsumeAtomicallyAndSessionClearCanBeReused() {
        var state=new CoopBattleEntryState<Object,Object>();
        Object dialog=new Object(),option=new Object(),other=new Object(),nativeBattle=new Object();
        state.requireInitialStart("initiator");
        assertTrue(state.initialStartRequired());assertEquals("initiator",state.initialStartOwner());
        state.holdPursuit(dialog,option,nativeBattle);
        assertNull(state.takePursuit(other));assertTrue(state.holdsPursuit(dialog));
        var held=state.takePursuit(dialog);
        assertSame(dialog,held.dialog());assertSame(option,held.option());assertSame(nativeBattle,held.nativeBattle());
        assertFalse(state.holdsPursuit(dialog));assertNull(state.takePursuit(dialog));
        var first = new CoopBattleTransition("room", "first", "battle", "host", "guest", 1);
        var next = new CoopBattleTransition("room", "next", "next-battle", "host", "guest", 1);
        state.stageOffer(first.battleId(), "fleet", dialog, 1);
        state.renewOffer(next, 2);
        assertEquals(1, state.offer().renewedAt());
        state.renewOffer(first, 3);
        assertEquals(3, state.offer().renewedAt());
        assertSame(dialog, state.offer().dialog());
        state.approveNativeDialog(dialog, first, 7);
        assertTrue(state.approvedNativeDialog(dialog, first, 7));
        assertFalse(state.approvedNativeDialog(other, first, 7));
        assertFalse(state.approvedNativeDialog(dialog, next, 7));
        assertFalse(state.approvedNativeDialog(dialog, first, 8));
        state.clear();
        assertFalse(state.initialStartRequired());assertEquals("",state.initialStartOwner());
        assertFalse(state.approvedNativeDialog(dialog, first, 7));
        assertTrue(state.offer().battle().isEmpty());
        state.requireInitialStart("next initiator");state.holdPursuit(dialog,option,nativeBattle);
        assertTrue(state.initialStartRequired());assertTrue(state.holdsPursuit(dialog));
    }

    @Test void permanentCloseCannotRecreateAnEntryGate() {
        var state=new CoopBattleEntryState<Object,Object>();Object dialog=new Object();
        state.requireInitialStart("old");state.holdPursuit(dialog,new Object(),null);
        var old = new CoopBattleTransition("room", "old", "battle", "host", "guest", 1);
        var late = new CoopBattleTransition("room", "late", "next-battle", "host", "guest", 2);
        state.approveNativeDialog(dialog, old, 7);
        state.close();state.close();state.clear();
        state.requireInitialStart("late");state.holdPursuit(dialog,new Object(),null);
        state.approveNativeDialog(dialog, late, 7);
        state.stageOffer(late.battleId(), "fleet", dialog, 2);
        assertFalse(state.initialStartRequired());assertEquals("",state.initialStartOwner());
        assertFalse(state.holdsPursuit(dialog));assertNull(state.takePursuit(dialog));
        assertFalse(state.approvedNativeDialog(dialog, old, 7));
        assertFalse(state.approvedNativeDialog(dialog, late, 7));
        assertTrue(state.offer().battle().isEmpty());
    }

    @TestFactory Stream<DynamicTest> oldOrUnknownAbortReasonsStillCancelTheWholePreparation() {
        var tests=new ArrayList<DynamicTest>();
        for(int seat=0;seat<3;seat++)for(String reason:List.of("decline","native scene failed")) {
            int ownerSeat=seat;
            tests.add(DynamicTest.dynamicTest("initiator="+seat+" reason="+reason,()->{
                try(var r=new Rig()) {
                    var guests=List.of(r.a,r.b,r.c);var owner=guests.get(ownerSeat);
                    var support=guests.get((ownerSeat+1)%3);
                    var ui=new CoopD11CSStationInitialTest.UI(r.h,r,"station");
                    var transition=CoopD11DCInitiatorStartTest.arm(r,ui,owner);
                    ui.bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),101,1,
                            transition.transitionId(),transition.battleId(),CoopMessages.BattleTransitionAction.ABORT,
                            reason,"enemy","Corvus","station-market:jangala").withSenderId(support.id()));
                    assertEquals(CoopBattleTransition.Phase.ABORTED,transition.phase());
                    assertTrue(transition.abortReason().contains(reason));
                    assertTrue(ui.nativeCalls.isEmpty());
                    assertFalse(((CoopBattleEntryState<?,?>)get(ui.bridge,"battleEntryState")).initialStartRequired());
                    assertTrue(r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION)
                            .noneMatch(w->CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.START));
                    assertEquals(0,r.h.settled);
                    ui.bridge.close();
                }
            }));
        }
        return tests.stream();
    }

    @TestFactory Stream<DynamicTest> returnBeginDuplicatesOnlyReplayTheExistingCampaignAck() {
        return Stream.of(0,1,2).map(seat->DynamicTest.dynamicTest("guest="+seat,()->{
            try(var r=new Rig()) {
                Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getCurrentState")?GameState.CAMPAIGN:null));
                var guest=List.of(r.a,r.b,r.c).get(seat);var bridge=CoopD11BQPursuitTest.fresh(guest,r);
                String battle=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),70+seat);
                var transition=new CoopBattleTransition(r.h.session.sessionId(),"st1."+battle,battle,r.h.id(),guest.id(),1);
                transition.apply(CoopBattleTransition.Action.OFFER,r.h.id(),"",1);
                transition.apply(CoopBattleTransition.Action.ACCEPT,guest.id(),"",1);
                transition.apply(CoopBattleTransition.Action.START,r.h.id(),"",1);
                transition.apply(CoopBattleTransition.Action.SCENE_READY,guest.id(),"",1);
                transition.apply(CoopBattleTransition.Action.COMMIT,r.h.id(),"",1);
                set(bridge,"sharedBattleTransition",transition);
                var saved=new LinkedHashMap<>(r.saved);
                var begin=CoopMessages.battleTransition(r.h.session.sessionId(),111,1,transition.transitionId(),battle,
                        CoopMessages.BattleTransitionAction.RETURN_BEGIN,"WIN","enemy","Corvus","npc").withSenderId(r.h.id());
                bridge.handle(begin);bridge.handle(begin);
                assertEquals(CoopBattleTransition.Phase.RETURN_READY,transition.phase());
                assertEquals("WIN",transition.outcome());assertEquals(2,guest.net.wire.size());
                bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),112,1,transition.transitionId(),battle,
                        CoopMessages.BattleTransitionAction.COMMIT,"late scene commit","enemy","Corvus","npc").withSenderId(r.h.id()));
                assertEquals(CoopBattleTransition.Phase.RETURN_READY,transition.phase());
                bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),113,1,transition.transitionId(),battle,
                        CoopMessages.BattleTransitionAction.RETURN_COMMIT,"returned","enemy","Corvus","npc").withSenderId(r.h.id()));
                bridge.handle(begin);
                assertEquals(CoopBattleTransition.Phase.CLOSED,transition.phase());
                assertEquals(3,guest.net.wire.size());
                assertTrue(guest.net.wire.stream().allMatch(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION
                        &&CoopMessages.parseBattleTransition(w.m()).action()==CoopMessages.BattleTransitionAction.RETURN_READY));
                assertFalse((Boolean)get(bridge,"localBattleActive"));assertNull(get(bridge,"pendingResult"));
                assertEquals(saved,r.saved,"terminal retries cannot create reward/asset records");
                bridge.close();
            }
        }));
    }

    static final class RosterReads extends IdentityHashMap<BattleAPI,Set<String>> {
        int reads;
        @Override public Set<String> getOrDefault(Object key,Set<String> fallback) {
            reads++;return super.getOrDefault(key,fallback);
        }
    }

    static final class PollingNet extends Net {
        Runnable poll=()->{};
        PollingNet(String id){super(CoopConnectionRole.HOST,id);}
        @Override public boolean isConnected(){poll.run();return true;}
    }

    @TestFactory Stream<DynamicTest> knownPursuitReusesItsRosterAndAnEmptyRosterRefreshesAfterPolling() {
        return Stream.of(false,true).map(reconnect->DynamicTest.dynamicTest("reconnect during interception="+reconnect,()->{
            try(var r=new Rig()) {
                r.h.session.recordSeedLock(123,"seed","fp");
                var net=new PollingNet(r.h.id());net.connected.addAll(List.of(r.a.id(),r.b.id(),r.c.id()));r.h.net=net;
                var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
                String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
                var battle=api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null);
                var player=api(CampaignFleetAPI.class,(m,a)->m.equals("isHostileTo")?true:null);
                var target=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"npc";case "getBattle"->battle;case "isHostileTo"->true;default->null;});
                Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));
                var menu=new CoopD11BFContinuationTest.Menu(new CoopFreshPursuitInvitation297Test.ReturnedContext(battle));
                var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?menu:m.equals("getInteractionTarget")?target:null);
                ((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(battle);
                var rosters=new RosterReads();rosters.put(battle,Set.of(r.h.id(),r.a.id()));set(bridge,"rewardParticipants",rosters);
                ((Map<BattleAPI,String>)get(bridge,"encounterInitiators")).put(battle,r.a.id());
                set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),true));
                if(reconnect) {
                    r.h.session.peerRegistry().markReconnecting(r.a.id());
                    net.poll=()->r.h.session.peerRegistry().markHandshakeValidated(r.a.id(),r.h.session.sessionId());
                }
                assertTrue(bridge.onHostFleetEngageSelected(dialog,"追击",OptionId.PURSUE,"native"));
                var next=(CoopBattleTransition)get(bridge,"sharedBattleTransition");
                assertEquals(Set.of(r.a.id()),next.participantPlayerIds());
                assertEquals(reconnect?2:1,rosters.reads);
                assertEquals(r.a.id(),get(bridge,"pendingEncounterInitiator"));
                assertEquals(1,net.wire.size());assertEquals(r.a.id(),net.wire.get(0).to());
                assertEquals("pursuit:"+prior,CoopMessages.parseBattleTransition(net.wire.get(0).m()).reason());
                bridge.close();
            }
        }));
    }
}
