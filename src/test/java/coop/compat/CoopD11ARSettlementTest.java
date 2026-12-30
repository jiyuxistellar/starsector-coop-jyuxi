package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.rewards.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import java.util.*;
import static coop.compat.CoopD11ADRegressionTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11ARSettlementTest {
 final FactoryAPI oldFactory=Global.getFactory();
 @BeforeEach void factory(){Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));}
 @AfterEach void restoreFactory(){Global.setFactory(oldFactory);}
 static class Menu implements InteractionDialogPlugin {
  // RC8 FleetInteractionDialogPluginImpl.init retains the wrapper passed by
  // the encounter, whereas CoopNativeRewardHooks deliberately owns it weakly.
  InteractionDialogAPI callback;
  final FleetEncounterContext context=new FleetEncounterContext();int recoveryCalls;boolean fail;
  public void optionSelected(String text,Object option){if(option==FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT){recoveryCalls++;assertEquals(1,context.getBattle().getPlayerSide().size());assertEquals(1,context.getBattle().getNonPlayerSide().size());if(fail)throw new IllegalStateException("injected callback failure");}}
  public Object getContext(){return context;}public void init(InteractionDialogAPI d){callback=d;}public void advance(float a){}public void optionMousedOver(String t,Object o){}public void backFromEngagement(EngagementResultAPI r){}public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap(){return Map.of();}
 }
 static BattleAPI cleaned(){var player=api(CampaignFleetAPI.class,(m,a)->null);var enemy=api(CampaignFleetAPI.class,(m,a)->null);return api(BattleAPI.class,(m,a)->switch(m){case "getPlayerSideSnapshot"->List.of(player);case "getNonPlayerSideSnapshot"->List.of(enemy);default->null;});}
 @Test void explicitRecoverySelectionIsGuardedAndRawBattleRestored(){var menu=new Menu();var battle=cleaned();menu.context.setBattle(battle);CoopEncounterSideView.run(menu,FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT,()->menu.optionSelected("",FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT));assertEquals(1,menu.recoveryCalls);assertSame(battle,menu.context.getBattle());assertNull(battle.getPlayerSide());}
 @Test void autoRecoveryBeforeNativeActionAlsoGetsSnapshotSides(){var old=Global.getSector();try{Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?new HashMap<>():null));var session=new CoopSessionState();session.startHost("H");var rewards=new CoopSharedRewardService(new CoopNetService(){public CoopConnectionRole role(){return CoopConnectionRole.HOST;}},session);var dialog=api(InteractionDialogAPI.class,(m,a)->null);var menu=new Menu();var raw=cleaned();menu.context.setBattle(raw);menu.init(CoopNativeRewardHooks.bind(menu,dialog));
  if(Boolean.getBoolean("coop.fixtureGc"))System.gc();
  assertNotNull(menu.callback);
  assertTrue(CoopNativeRewardHooks.isNativeCallback(menu,menu.callback));
  assertNotSame(dialog,menu.callback);
  int[] actions={0};CoopNativeRewardHooks.run(menu,dialog,rewards,Set.of(session.localPlayerId(),"guest"),FleetInteractionDialogPluginImpl.OptionId.RECOVERY_CONTINUE,()->actions[0]++);assertEquals(1,menu.recoveryCalls);assertEquals(1,actions[0]);assertSame(raw,menu.context.getBattle());}finally{Global.setSector(old);}}
 @Test void exceptionalRecoveryRestoresRawBattle(){var menu=new Menu();menu.fail=true;var raw=cleaned();menu.context.setBattle(raw);assertThrows(IllegalStateException.class,()->CoopEncounterSideView.run(menu,FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT,()->menu.optionSelected("",FleetInteractionDialogPluginImpl.OptionId.RECOVERY_SELECT)));assertSame(raw,menu.context.getBattle());}
 @Test void missingNativeEvidenceIsNotReplacedWithInventedRewardSides(){var raw=api(BattleAPI.class,(m,a)->null);assertSame(raw,CoopEncounterSideView.view(raw));}
}
