package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BVEncounterLifecycleTest {
 @BeforeAll static void init()throws Exception{CoopD11AMLateRewardTest.initialize();}
 @Test void partialCleanupDoesNotOverwritePreviouslyKnownEnemySide(){try(var w=new CoopD11BDRecoveryTest.World()){
  boolean[] live={true};var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):m.equals("getNonPlayerSideSnapshot")&&live[0]?List.of(w.enemy):null);
  CoopEncounterSideView.remember(raw);live[0]=false;var view=CoopEncounterSideView.view(raw);assertEquals(List.of(w.enemy),view.getNonPlayerSide());assertEquals(List.of(w.enemy),view.getNonPlayerSideSnapshot());
 }}
 @Test void nativeFleetKeepsItsOriginalHandleWhileDialogUsesScopedViewAndRestoresAfterException(){try(var w=new CoopD11BDRecoveryTest.World()){
  BattleAPI[] handle={null};var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getBattle"->handle[0];case "setBattle"->{handle[0]=(BattleAPI)a[0];yield null;}default->null;});
  boolean[] live={true};var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):m.equals("getNonPlayerSideSnapshot")&&live[0]?List.of(fleet):null);handle[0]=raw;CoopEncounterSideView.remember(raw);live[0]=false;w.context.setBattle(raw);
  assertThrows(IllegalStateException.class,()->CoopEncounterSideView.run(w.menu,OptionId.REINIT_CONTINUE,()->{assertSame(raw,fleet.getBattle());assertNotSame(raw,w.context.getBattle());assertEquals(List.of(fleet),w.context.getBattle().getSideFor(fleet));throw new IllegalStateException("after-read");}));assertSame(raw,handle[0]);assertSame(raw,w.context.getBattle());
 }}
 @Test void aNativeDetachInsideCallbackIsNotUndoneByScopedRestoration(){try(var w=new CoopD11BDRecoveryTest.World()){
  BattleAPI[] handle={null};var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getBattle"->handle[0];case "setBattle"->{handle[0]=(BattleAPI)a[0];yield null;}default->null;});var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(fleet):null);handle[0]=raw;w.context.setBattle(raw);
  CoopEncounterSideView.run(w.menu,OptionId.REINIT_CONTINUE,()->handle[0]=null);assertNull(handle[0]);
 }}
 @Test void completedEncounterCannotEnterAnotherDeferredEngage(){try(var w=new CoopD11BDRecoveryTest.World()){
  var raw=api(BattleAPI.class,(m,a)->m.equals("isDone")?true:null);w.context.setBattle(raw);assertFalse(CoopPursuitContextGuard.allow(w.menu,null,OptionId.ENGAGE));
 }}
 @Test void backFromEngagementScopesNativeRefreshEvenWhenNoRewardHookExists(){try(var w=new CoopD11BDRecoveryTest.World()){
  boolean[] live={true};var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):m.equals("getNonPlayerSideSnapshot")&&live[0]?List.of(w.enemy):null);CoopEncounterSideView.remember(raw);live[0]=false;w.context.setBattle(raw);int[] calls={0};
  var nativeMenu=new CoopD11BDRecoveryTest.Menu(w.context,w.player,w.enemy){@Override public void backFromEngagement(com.fs.starfarer.api.combat.EngagementResultAPI result){calls[0]++;assertEquals(List.of(w.enemy),w.context.getBattle().getNonPlayerSide());}};
  var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,(d,t,o,c)->false);assertDoesNotThrow(()->wrapper.backFromEngagement(null));assertEquals(1,calls[0]);assertSame(raw,w.context.getBattle());
 }}
 @Test void missingEnemyHistoryCannotReachNativeSettlement(){try(var w=new CoopD11BDRecoveryTest.World()){
  var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):null);w.context.setBattle(raw);assertFalse(CoopPursuitContextGuard.allow(w.menu,null,OptionId.REINIT_CONTINUE));
 }}
 @Test void loggedCutCommRecursionUsesRememberedEnemySideForNativeInit(){try(var w=new CoopD11BDRecoveryTest.World()){
  boolean[] live={true};var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):m.equals("getNonPlayerSideSnapshot")&&live[0]?List.of(w.enemy):null);CoopEncounterSideView.remember(raw);live[0]=false;w.context.setBattle(raw);int[] calls={0};
  var menu=new CoopD11BDRecoveryTest.Menu(w.context,w.player,w.enemy){@Override public void optionSelected(String text,Object data){assertEquals(OptionId.CUT_COMM,data);calls[0]++;assertEquals(1,w.context.getBattle().getNonPlayerSide().size());}};
  var wrapper=new CoopFleetInteractionDialogWrapper(menu,(d,t,o,c)->false);assertDoesNotThrow(()->wrapper.optionSelected("结束通信",OptionId.CUT_COMM));assertEquals(1,calls[0]);assertSame(raw,w.context.getBattle());
 }}
}
