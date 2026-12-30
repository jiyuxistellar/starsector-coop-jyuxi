package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static coop.combat.CoopBattleTransition.Action.*;
import static org.junit.jupiter.api.Assertions.*;

/** F38, F28, N20, F31. Abort between the actual wrapper's CONTINUE and native engine init.
 * RC8 campaign models. Neither a second observation of the same dialog nor an option is a return. */
class CoopCancellationAdmission52Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    final AtomicReference<GameState> state=new AtomicReference<>(GameState.CAMPAIGN);
    CombatEngineAPI oldEngine;
    @BeforeEach void setup(){
        settings.setup(); oldEngine=Global.getCombatEngine(); Global.setCombatEngine(null);
        var old=Global.getSettings();
        Global.setSettings(SettingsAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                new Class<?>[]{SettingsAPI.class},(p,m,a)->m.getName().equals("getCurrentState")?state.get():m.invoke(old,a))));
    }
    @AfterEach void reset(){Global.setCombatEngine(oldEngine);settings.reset();}

    @ParameterizedTest @CsvSource({"H,vanished","A,vanished","B,vanished"})
    void admittedDialogVanishesBeforeEngineInit(String seat,String step)throws Exception{
        noEarlyReturnWhileNativeInitIsOutstanding(seat,step);
    }
    @ParameterizedTest @CsvSource({"H,tick","H,option","H,wrong","H,lateWrong","H,normal",
            "A,tick","A,option","A,wrong","A,lateWrong","B,tick","B,option","B,wrong","B,lateWrong"})
    void noEarlyReturnWhileNativeInitIsOutstanding(String seat,String step)throws Exception{
        try(var r=new Rig(3)){
            var local=switch(seat){case "H"->r.h;case "A"->r.a;default->r.b;};
            try(var view=new CoopInvitationLifecycle293Test.View(local,r)){
                view.show();
                var id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),100);
                var round=new CoopBattleTransition(r.h.session.sessionId(),"st1."+id,id,r.h.id(),Set.of(r.a.id(),r.b.id()),1);
                assertTrue(round.apply(OFFER,r.h.id(),"",1));
                assertTrue(round.apply(ACCEPT,r.a.id(),"",2));
                assertTrue(round.apply(ACCEPT,r.b.id(),"",3));
                assertTrue(round.apply(START,r.h.id(),"",4));
                set(view.bridge,"sharedBattleTransition",round);
                ((List<String>)get(view.bridge,"sharedTransitionNpcFleetIds")).add("npc");
                var dispatch=new AtomicInteger();var finish=new AtomicInteger();var ended=new AtomicInteger();
                var involved=new AtomicBoolean(true);
                var battle=api(BattleAPI.class,(m,a)->switch(m){
                    case "isInvolved","isPlayerInvolved"->involved.get();
                    case "leave"->{involved.set(false);yield null;}
                    case "isDone"->finish.get()==1;
                    case "finish"->{assertEquals(BattleAPI.BattleSide.NO_JOIN,a[0]);finish.incrementAndGet();yield null;}
                    default->null;
                });
                var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")&&involved.get()?battle:null);
                var context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);
                var nativeMenu=api(InteractionDialogPlugin.class,(m,a)->switch(m){
                    case "getContext"->context;
                    case "optionSelected"->{dispatch.incrementAndGet();yield null;}
                    case "backFromEngagement"->throw new AssertionError("no native reward callback");
                    default->null;
                });
                var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
                    public boolean onEngage(InteractionDialogAPI d,String text,Object data,String type){return false;}
                    public boolean onBackFromEngagement(InteractionDialogAPI d,EngagementResultAPI result){
                        return view.bridge.onSharedGuestSettlement(d,result);
                    }
                });
                view.dialog.setPlugin(wrapper); wrapper.attachExisting(view.dialog);
                var sector=SectorAPI.class.cast(java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                        new Class<?>[]{SectorAPI.class},(p,m,a)->m.getName().equals("getPlayerFleet")?fleet:m.invoke(view.sector,a)));
                Global.setSector(sector);
                if(step.equals("vanished"))call(view.bridge,"approveNativeEntry",new Class<?>[]{InteractionDialogAPI.class},view.dialog);
                wrapper.optionSelected("Continue",OptionId.CONTINUE_INTO_BATTLE);
                assertTrue(wrapper.hasRequestedNativeBattleEntry());assertEquals(1,dispatch.get());
                if(step.equals("vanished"))view.showing.set(false); // RC8 handed off, engine init still pending
                r.now.set(20);
                call(view.bridge,"abortSharedTransition",new Class<?>[]{String.class},"entry withdrawn");
                if(step.equals("vanished")){
                    System.out.println("vanished during handoff seat="+seat+" saveHold="+view.bridge.saveHold("",""));
                    view.showing.set(true);
                }
                assertEquals("NATIVE_RETURN",view.bridge.saveHold("",""));
                var wrong=api(BattleAPI.class,(m,a)->null);
                var wrongResult=api(EngagementResultAPI.class,(m,a)->m.equals("getBattle")?wrong:null);
                if(step.equals("tick"))view.bridge.tickCampaign(sector,true,80);
                if(step.equals("option"))assertTrue(view.bridge.blockSharedGuestSettlementOption(view.dialog,OptionId.LEAVE));
                if(step.equals("wrong"))wrapper.backFromEngagement(wrongResult);
                System.out.println("ABORT before-init seat="+seat+" step="+step+" finish="+finish+" hold="+view.bridge.saveHold("",""));
                assertEquals(0,finish.get(),"a live original BattleAPI is not a return callback");
                assertTrue(view.showing.get());
                assertEquals("NATIVE_RETURN",view.bridge.saveHold("",""));
                state.set(GameState.COMBAT);
                var creation=new BattleCreationContext(fleet,FleetGoal.ATTACK,(CampaignFleetAPI)view.dialog.getInteractionTarget(),FleetGoal.ATTACK);
                var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                    case "isInCampaign"->true;
                    case "getContext"->creation;
                    case "endCombat"->{assertNull(a[1]);ended.incrementAndGet();yield null;}
                    default->null;
                });
                Global.setCombatEngine(engine);
                view.bridge.prepareCombatScene(engine);
                view.bridge.prepareCombatScene(engine);
                assertEquals(1,ended.get());
                if(step.equals("lateWrong"))wrapper.backFromEngagement(wrongResult);
                assertEquals(0,finish.get());assertTrue(view.showing.get());
                assertEquals("NATIVE_RETURN",view.bridge.saveHold("",""));
                Global.setCombatEngine(null);state.set(GameState.CAMPAIGN);
                var result=api(EngagementResultAPI.class,(m,a)->m.equals("getBattle")?battle:null);
                wrapper.backFromEngagement(result);wrapper.backFromEngagement(result);
                assertEquals(1,finish.get());assertFalse(view.showing.get());
                assertFalse(view.bridge.needsOriginalSceneForSave());
                assertNull(get(view.bridge,"pendingResult"));assertEquals(1,dispatch.get());
                assertFalse(round.acceptedActions().containsKey(COMMIT));
            }
        }
    }
}
