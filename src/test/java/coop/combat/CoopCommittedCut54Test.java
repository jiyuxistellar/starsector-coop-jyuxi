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

/** F31 exercise the committed replica after actual lease expiry. No native return is injected. */
class CoopCommittedCut54Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    CombatEngineAPI old;
    @BeforeEach void setup(){old=Global.getCombatEngine();settings.setup();}
    @AfterEach void reset(){Global.setCombatEngine(old);settings.reset();}

    @ParameterizedTest @ValueSource(strings={"deployment","command","combined","before","after","reentrant","linkage","missing","dialog","interruptedUi"})
    void expiredReplicaKeepsTheOriginalCutOnEndFailure(String mode)throws Exception{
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
            var unavailable=new AtomicBoolean();var releases=new AtomicInteger();var calls=new AtomicInteger();var ui=api(CombatUIAPI.class,(m,v)->switch(m){
                case "isShowingDeploymentDialog"->mode.equals("deployment")||mode.equals("combined");
                case "isShowingCommandUI"->mode.equals("command")||mode.equals("combined");
                case "addMessage"->{hints.add(Arrays.deepToString(v));yield null;}
                default->null;
            });
            var paused=new AtomicBoolean();
            var ended=new AtomicInteger();
            var data=new HashMap<String,Object>();
            var creation=new BattleCreationContext(own,FleetGoal.ATTACK,npc,FleetGoal.ESCAPE);
            var engine=api(CombatEngineAPI.class,(m,v)->switch(m){
                case "isInCampaign"->true;case "getContext"->creation;
                case "getCombatUI"->unavailable.get()?null:ui;case "getCustomData"->data;
                case "isUIShowingDialog"->mode.endsWith("dialog");
                case "getShips","getMissiles","getProjectiles","getBeams"->List.of();
                case "setPaused"->{paused.set((boolean)v[0]);if(!paused.get())releases.incrementAndGet();yield null;}
                case "isPaused"->paused.get();
                case "endCombat"->{assertNull(v[1]);
                    int n=calls.incrementAndGet();
                    if(n==1){
                        if(mode.equals("before"))throw new IllegalStateException("before native effect");
                        if(mode.equals("linkage"))throw new NoSuchMethodError("binding not ready");
                        if(mode.equals("reentrant")){
                            local.onCombatFrame(Global.getCombatEngine(),f.room.now.get());
                            assertTrue(paused.get(),"reentrant frame released during end");
                        }
                    }
                    ended.incrementAndGet();
                    if(n==1 && mode.equals("after"))throw new IllegalStateException("after native effect");
                    yield null;}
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

            unavailable.set(mode.equals("missing"));
            releases.set(0);paused.set(true);
            local.onCombatFrame(engine,f.room.now.addAndGet(1100));
            assertEquals(1,calls.get());
            boolean overlay=Set.of("deployment","command","combined").contains(mode);
            boolean failed=Set.of("before","after","linkage").contains(mode);
            if(overlay||failed||unavailable.get()) {
                assertTrue(paused.get());assertEquals(0,releases.get());
            }
            if(mode.equals("interruptedUi")){
                unavailable.set(true);
                local.onCombatFrame(engine,f.room.now.addAndGet(100));
                assertTrue(paused.get());
                unavailable.set(false);
            }
            for(int n=0;n<3;n++)local.onCombatFrame(engine,f.room.now.addAndGet(1100));
            assertEquals(1,ended.get());
            assertEquals(mode.equals("before")||mode.equals("linkage")?2:1,calls.get());
            assertEquals(overlay||unavailable.get(),paused.get());
            var cut=get(local,"cancelledDelegatedScene");
            assertNotNull(cut);assertEquals(true,get(cut,"authorityExpired"));assertEquals(true,get(cut,"linkEnded"));
            assertEquals(false,get(cut,"returned"));
            assertFalse(local.submitFleetCommand(CoopFleetCommand.Action.FULL_RETREAT,"","",f.room.now.get()));
            assertTrue(a.net.wire.isEmpty());assertEquals(before,inventory.read());
            assertEquals("ACTIVE",local.saveHold("",""));
            System.out.println("F31 controlled="+mode+" endAttempts="+calls+" endEffects="+ended+
                    " paused="+paused+" campaignReceipt=false inventoryUnchanged=true save=ACTIVE");
        }
    }
}
