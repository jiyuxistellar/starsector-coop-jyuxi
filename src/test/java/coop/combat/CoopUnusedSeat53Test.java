package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static coop.net.CoopMessages.BattleTransitionAction.*;
import static org.junit.jupiter.api.Assertions.*;

/** The paired offer may be actively cancelled before entry. Never infer native panel
 * dismissal or the end of a deployed round from this separate upstream control. */
class CoopUnusedSeat53Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI old;
    @BeforeEach void setup(){old=Global.getCombatEngine();settings.setup();}
    @AfterEach void reset(){Global.setCombatEngine(old);settings.reset();}
    static CoopMessages.Message last(End seat,CoopMessages.BattleTransitionAction action){
        return seat.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION
                && CoopMessages.parseBattleTransition(m).action()==action).reduce((x,y)->y).orElseThrow();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void d2GuestDeclinesOrLeavesBeforeStart(boolean accepted)throws Exception{
        try(var r=new Rig(2);var host=new CoopInvitationLifecycle293Test.View(r.h,r);
            var guest=new CoopInvitationLifecycle293Test.View(r.a,r)){
            r.h.session.recordSeedLock(123,"seed","fp");
            CoopInvitationLifecycle293Test.hostOffer(host,r.h);
            guest.show();
            var offer=last(r.h,OFFER);
            guest.bridge.handle(offer);
            var oldId=CoopMessages.parseBattleTransition(offer).transitionId();
            if(accepted){
                assertTrue(guest.bridge.acceptBattleInvitation(oldId));
                guest.wrapper.optionSelected("Leave",OptionId.LEAVE);
            }else assertTrue(guest.bridge.declineBattleInvitation(oldId));
            var abort=last(r.a,ABORT);
            assertEquals(oldId,CoopMessages.parseBattleTransition(abort).transitionId());
            host.show();
            if(accepted)host.bridge.handle(last(r.a,ACCEPT));
            host.bridge.handle(abort);host.bridge.handle(abort);
            for(var bridge:List.of(host.bridge,guest.bridge)){
                assertEquals(CoopBattleTransition.Phase.ABORTED,((CoopBattleTransition)get(bridge,"sharedBattleTransition")).phase());
                assertFalse((boolean)get(bridge,"localBattleActive"));
                assertNull(get(bridge,"pendingResult"));
                assertFalse(bridge.needsOriginalSceneForSave());
            }
            for(var seat:List.of(r.h,r.a))assertTrue(seat.net.wire.stream().map(Wire::m).noneMatch(m->
                    Set.of(CoopMessages.Type.BATTLE_BEGIN,CoopMessages.Type.ALLY_BATTLE_RESULT,CoopMessages.Type.REWARD_POOL).contains(m.type())));
            assertFalse(guest.bridge.acceptBattleInvitation(oldId));
            var next=new CoopCombatAuthorityExit281Test.Engine();
            next.target="next";
            r.now.addAndGet(4000);
            host.bridge.onCombatFrame(next.api,r.now.get());
            var renewed=last(r.h,OFFER);
            var newId=CoopMessages.parseBattleTransition(renewed).transitionId();
            assertNotEquals(oldId,newId);
            guest.show();
            guest.bridge.handle(renewed);
            assertFalse(guest.bridge.acceptBattleInvitation(oldId));
            assertTrue(guest.bridge.acceptBattleInvitation(newId));
            var acceptedNext=last(r.a,ACCEPT);
            assertEquals(newId,CoopMessages.parseBattleTransition(acceptedNext).transitionId());
            host.show();
            host.bridge.handle(abort);
            host.bridge.handle(acceptedNext);
            var current=(CoopBattleTransition)get(host.bridge,"sharedBattleTransition");
            assertEquals(newId,current.transitionId());
            assertTrue(current.acceptedParticipantPlayerIds().contains(r.a.id()));
            assertEquals(0,next.ends);
            System.out.println("F31 invitation accepted="+accepted+" aborts delivered twice, no initial combat and no reward/loss request, next invite accepted");
        }
    }

    @ParameterizedTest @ValueSource(strings={"F31-deployment","F32-command","F32-dialog","F32-clear"})
    void expiryWithoutNativeReturnDoesNotUnlockOrEngageAgain(String mode)throws Exception{
        try(var f=new CoopCombatDisconnectedReturnTest.FourPlayer(2)){
            var a=f.room.a;var me=a.id();var local=f.clients.get(me);
            var inventory=new CoopExpiredHostPayout52Test.Inventory("A1");
            var before=inventory.read();
            var settingsBefore=Global.getSettings();
            Global.setSettings(SettingsAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                    new Class<?>[]{SettingsAPI.class},(p,m,v)->m.getName().equals("getCurrentState")?GameState.COMBAT:m.invoke(settingsBefore,v))));
            var npc=CoopCombatAuthorityExit281Test.enemy("npc");
            var active=new AtomicReference<BattleAPI>();
            var map=api(LocationAPI.class,(m,v)->m.equals("getName")?"Corvus":null);
            var own=api(CampaignFleetAPI.class,(m,v)->switch(m){
                case "getContainingLocation"->map;case "getBattle"->active.get();case "getFleetData"->inventory.data;case "getCargo"->inventory.cargo;default->null;
            });
            var battle=api(BattleAPI.class,(m,v)->switch(m){
                case "getPlayerCombined"->own;case "getNonPlayerCombined"->npc;
                case "isInvolved"->v[0]==own;case "getPlayerSide"->List.of(own);
                case "finish","leave"->throw new AssertionError("no native return");
                default->null;
            });
            active.set(battle);
            var context=api(FleetEncounterContextPlugin.class,(m,v)->m.equals("getBattle")?battle:null);
            var plugin=api(InteractionDialogPlugin.class,(m,v)->m.equals("getContext")?context:null);
            var dialog=api(InteractionDialogAPI.class,(m,v)->switch(m){
                case "getPlugin"->plugin;case "dismiss"->throw new AssertionError("no native return");default->null;
            });
            var menu=api(CampaignUIAPI.class,(m,v)->m.equals("getCurrentInteractionDialog")?dialog:null);
            Global.setSector(api(SectorAPI.class,(m,v)->switch(m){
                case "getPlayerFleet"->own;case "getCampaignUI"->menu;
                case "getPersistentData"->inventory.saved;case "getPlayerStats"->inventory.stats;default->null;
            }));
            var hints=new ArrayList<String>();
            var ui=api(CombatUIAPI.class,(m,v)->switch(m){
                case "isShowingDeploymentDialog"->mode.endsWith("deployment");
                case "isShowingCommandUI"->mode.endsWith("command");
                case "addMessage"->{hints.add(Arrays.deepToString(v));yield null;}
                default->null;
            });
            var paused=new AtomicBoolean();
            var ended=new AtomicInteger();
            var data=new HashMap<String,Object>();
            var creation=new BattleCreationContext(own,FleetGoal.ATTACK,npc,FleetGoal.ESCAPE);
            var engine=api(CombatEngineAPI.class,(m,v)->switch(m){
                case "isInCampaign"->true;case "getContext"->creation;
                case "getCombatUI"->ui;case "getCustomData"->data;
                case "isUIShowingDialog"->mode.endsWith("dialog");
                case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
                case "setPaused"->{paused.set((boolean)v[0]);yield null;}
                case "isPaused"->paused.get();
                case "endCombat"->{assertNull(v[1]);ended.incrementAndGet();yield null;}
                case "isCombatOver"->ended.get()>0;
                default->null;
            });
            Global.setCombatEngine(engine);
            invoke(local,"ensureAuthorityEngineReplica",new Class<?>[]{CombatEngineAPI.class,String.class},engine,f.battle);
            invoke(local,"rememberCommittedScene",new Class<?>[]{CombatEngineAPI.class,String.class},engine,me);
            local.prepareCombatScene(engine);
            assertSame(engine,get(local,"deploymentEntryEngine"));
            assertSame(battle,get(local,"deploymentEntryNativeBattle"));
            a.net.online=false;f.disconnect(a,true);a.net.wire.clear();
            f.room.now.set(59999);local.onCombatFrame(engine,f.room.now.get());
            assertEquals(0,ended.get());
            assertTrue(a.session.onChannelDisconnected());
            for(int n=0;n<120;n++)local.onCombatFrame(engine,f.room.now.addAndGet(1100));
            var cut=get(local,"cancelledDelegatedScene");
            assertNotNull(cut);
            assertEquals(1,ended.get());
            assertEquals(false,get(cut,"returned"));
            assertEquals(mode.endsWith("deployment")||mode.endsWith("command"),paused.get());
            assertFalse(local.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",f.room.now.get()));
            assertTrue(a.net.wire.isEmpty());
            assertEquals(before,inventory.read());
            // The expired session no longer matches NATIVE_RETURN. The live
            // local engine remains an independent ACTIVE save barrier.
            assertNull(a.session.sessionId());
            assertTrue((boolean)get(local,"localBattleActive"));
            assertTrue(local.needsOriginalSceneForSave());
            assertEquals("ACTIVE",local.saveHold("",""));
            assertFalse(hints.isEmpty());
            var lastHint=hints.get(hints.size()-1);
            assertEquals(mode.endsWith("deployment")||mode.endsWith("command"),lastHint.contains("Esc"));
            assertEquals(!mode.endsWith("dialog"),lastHint.contains("Tab"));
            System.out.println(mode+" elapsed=132s no callbacks, no keyboard input, endCombat="+ended+
                    " paused="+paused+" same inventory="+inventory.read()+" hold="+local.saveHold("","")+" hint="+hints.get(hints.size()-1));
        }
    }
}
