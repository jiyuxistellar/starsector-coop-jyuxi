package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BFSettlementTest {
 @Test void realNativeContributionReproducesLoggedFailureAndLetThemGoUsesSnapshot(){try(var w=new CoopD11BDRecoveryTest.World()){
  var side=List.of(w.player,w.enemy);
  var raw=api(BattleAPI.class,(m,a)->switch(m){case "isPlayerInvolved"->true;case "getPlayerSideSnapshot"->side;default->null;});
  w.context.setBattle(raw);
  assertThrows(NullPointerException.class,w.context::computePlayerContribFraction);
  CoopEncounterSideView.run(w.menu,OptionId.LET_THEM_GO,()->assertDoesNotThrow(w.context::computePlayerContribFraction));
  assertSame(raw,w.context.getBattle());
 }}
 @Test void snapshotIsRememberedBeforeNativeCleanupAndNeverInvented(){try(var w=new CoopD11BDRecoveryTest.World()){
  boolean[] live={true};var side=List.of(w.player,w.enemy);
  var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSide")&&live[0]?side:null);
  CoopEncounterSideView.remember(raw);live[0]=false;
  assertEquals(side,CoopEncounterSideView.view(raw).getPlayerSide());
  assertEquals(side,CoopEncounterSideView.view(raw).getPlayerSideSnapshot());
  assertSame(w.battle,CoopEncounterSideView.view(w.battle));
 }}
 @Test void pursueAlternativesAndFinalLootAreCovered(){for(var id:List.of(OptionId.LET_THEM_GO,OptionId.AUTORESOLVE_PURSUE,OptionId.HARRY_PURSUE,OptionId.CONTINUE_LOOT,OptionId.LOOT_THEN_LEAVE))assertTrue(CoopEncounterSideView.settlement(id));assertFalse(CoopEncounterSideView.settlement(OptionId.ENGAGE));}
 @Test void exceptionRestoresOriginalContext(){try(var w=new CoopD11BDRecoveryTest.World()){
  var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):null);w.context.setBattle(raw);
  assertThrows(IllegalStateException.class,()->CoopEncounterSideView.run(w.menu,OptionId.LET_THEM_GO,()->{throw new IllegalStateException();}));assertSame(raw,w.context.getBattle());
 }}
 @Test void rewardIdentityIsResolvedBeforeTemporaryBattleView(){try(var w=new CoopD11BDRecoveryTest.World()){
  var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(w.player):m.equals("getNonPlayerSideSnapshot")?List.of(w.enemy):null);w.context.setBattle(raw);int[] checks={0};
  var listener=new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
   public boolean onEngage(InteractionDialogAPI d,String t,Object o,String c){return false;}
   public coop.rewards.CoopSharedRewardService sharedRewards(InteractionDialogAPI d){assertSame(raw,w.context.getBattle());checks[0]++;return null;}
   public Set<String> rewardPlayers(InteractionDialogAPI d){assertSame(raw,w.context.getBattle());checks[0]++;return Set.of();}
  };
  var wrapper=new CoopFleetInteractionDialogWrapper(w.menu,listener);wrapper.optionSelected("离开",OptionId.LET_THEM_GO);assertEquals(2,checks[0]);assertSame(raw,w.context.getBattle());
 }}
}
