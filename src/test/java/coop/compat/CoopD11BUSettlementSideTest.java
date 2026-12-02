package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BUSettlementSideTest {
 @BeforeAll static void initialize()throws Exception{CoopD11AMLateRewardTest.initialize();}
 @Test void copiedSideAfterCleanupDoesNotDelegateToNativeNullSnapshot(){try(var w=new CoopD11BDRecoveryTest.World()){
  boolean[] live={true};var player=List.of(w.player);var enemy=List.of(w.enemy);
  var raw=api(BattleAPI.class,(m,a)->switch(m){case "getPlayerSideSnapshot"->live[0]?player:null;case "getNonPlayerSideSnapshot"->live[0]?enemy:null;case "isPlayerSide"->throw new NullPointerException("Battle.getSnapshotFor(side) is null");default->null;});
  CoopEncounterSideView.remember(raw);live[0]=false;w.context.setBattle(raw);
  CoopEncounterSideView.run(w.menu,OptionId.REINIT_CONTINUE,()->{var view=w.context.getBattle();assertTrue(view.isPlayerSide(view.getSideFor(w.player)));assertFalse(view.isPlayerSide(view.getSideFor(w.enemy)));assertEquals(player,view.getSnapshotFor(view.getPlayerSide()));assertEquals(enemy,view.getSnapshotFor(view.getNonPlayerSide()));});assertSame(raw,w.context.getBattle());
 }}
 @Test void unknownSideAndNullNeverInventAPlayerVictory(){try(var w=new CoopD11BDRecoveryTest.World()){
  var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):m.equals("getNonPlayerSideSnapshot")?List.of(w.enemy):null);var view=CoopEncounterSideView.view(raw);assertFalse(view.isPlayerSide((List<CampaignFleetAPI>)null));assertFalse(view.isPlayerSide(List.of(w.enemy)));assertNull(view.getSnapshotFor(List.of(api(CampaignFleetAPI.class,(m,a)->null))));
 }}
 @Test void nativeSnapshotStillTakesPrecedenceOverFallback(){try(var w=new CoopD11BDRecoveryTest.World()){
  var side=List.of(w.player);var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")||m.equals("getSnapshotFor")?side:null);var view=CoopEncounterSideView.view(raw);assertSame(side,view.getSnapshotFor(List.of(w.player)));
 }}
 @Test void realNativeEncounterEndQueryDoesNotThrowForEnemyWinnerAfterCleanup(){try(var w=new CoopD11BDRecoveryTest.World()){
  var raw=api(BattleAPI.class,(m,a)->switch(m){case "getPlayerSideSnapshot"->List.of(w.player);case "getNonPlayerSideSnapshot"->List.of(w.enemy);case "isPlayerSide"->throw new NullPointerException("native snapshot cleared");default->null;});
  var context=new com.fs.starfarer.api.impl.campaign.FleetEncounterContext(){
   @Override public DataForEncounterSide getDataFor(CampaignFleetAPI fleet){return fleet==w.player?w.side:w.loser;}
   @Override public CampaignFleetAPI getWinner(){return w.enemy;}
  };
  context.setBattle(raw);assertThrows(NullPointerException.class,context::didPlayerWinEncounterOutright);
  context.setBattle(CoopEncounterSideView.view(raw));assertFalse(assertDoesNotThrow(context::didPlayerWinEncounterOutright));
 }}
 @Test void latePresentationDoesNotLeakTemporaryBattleIntoRememberedFleetMemory(){try(var w=new CoopD11BDRecoveryTest.World()){
  var values=new HashMap<String,Object>();var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->switch(m){case "get"->values.get(a[0]);case "set"->{values.put((String)a[0],a[1]);yield null;}default->null;});
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?memory:null);boolean[] live={true};
  var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")&&live[0]?List.of(player):null);CoopEncounterSideView.remember(raw);live[0]=false;
  var context=new com.fs.starfarer.api.impl.campaign.FleetEncounterContext();context.setBattle(raw);
  var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);
  CoopEncounterSideView.run(plugin,OptionId.REINIT_CONTINUE,()->values.put("$battle",context.getBattle()));assertSame(raw,values.get("$battle"));assertSame(raw,context.getBattle());
 }}
}
