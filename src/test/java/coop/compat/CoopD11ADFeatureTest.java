package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopD11ADRegressionTest.api;
class CoopD11ADFeatureTest {
 @Test void sideViewOnlyFallsBackWhenLiveSideIsNullAndForwardsMutations(){var live=new AtomicReference<List<CampaignFleetAPI>>(new ArrayList<>());var calls=new AtomicInteger();var fleet=api(CampaignFleetAPI.class,(m,a)->null);var raw=api(BattleAPI.class,(m,a)->switch(m){case "getPlayerSide"->live.get();case "getPlayerSideSnapshot"->List.of(fleet);case "finish"->{calls.incrementAndGet();yield null;}default->null;});var view=CoopEncounterSideView.view(raw);assertSame(live.get(),view.getPlayerSide());assertTrue(view.getPlayerSide().isEmpty());live.set(null);assertEquals(List.of(fleet),view.getPlayerSide());view.finish(BattleAPI.BattleSide.ONE);assertEquals(1,calls.get());assertNull(raw.getPlayerSide());}
 @Test void missingSnapshotsNeverCreateArtificialSides(){var raw=api(BattleAPI.class,(m,a)->null);assertSame(raw,CoopEncounterSideView.view(raw));}
 @Test void guestReturnHookDoesNotInvokeNativeRewards(){var ref=new AtomicReference<InteractionDialogPlugin>();var nativeMenu=new CoopD11ADRegressionTest.Resetting(ref);var returns=new AtomicInteger();var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){public boolean onEngage(InteractionDialogAPI d,String s,Object o,String c){return false;}public boolean onBackFromEngagement(InteractionDialogAPI d,EngagementResultAPI r){returns.incrementAndGet();return true;}});wrapper.backFromEngagement(null);assertEquals(1,returns.get());assertNull(ref.get());}
 @Test void unrelatedRulePluginIsNotReplacedByWrapper(){var ref=new AtomicReference<InteractionDialogPlugin>();var unrelated=api(InteractionDialogPlugin.class,(m,a)->null);var nativeMenu=new CoopD11ADRegressionTest.Resetting(ref){public void backFromEngagement(EngagementResultAPI r){ref.set(unrelated);}};var wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,(d,s,o,c)->false);var dialog=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("getPlugin"))return ref.get();if(m.equals("setPlugin"))ref.set((InteractionDialogPlugin)a[0]);return null;});ref.set(wrapper);wrapper.attachExisting(dialog);wrapper.backFromEngagement(null);assertSame(unrelated,ref.get());}
 @Test void nativeSettlementPredicateDoesNotCaptureEngageOrPursuit(){var id=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.class;assertTrue(CoopEncounterSideView.settlement(Enum.valueOf(id,"CONTINUE_FROM_VICTORY_TRIGGERS")));assertFalse(CoopEncounterSideView.settlement(Enum.valueOf(id,"PURSUE")));assertFalse(CoopEncounterSideView.settlement(Enum.valueOf(id,"ENGAGE")));}
 @Test void nativeRuleMemoryCannotRetainTemporaryBattleFacade(){
  var oldF=com.fs.starfarer.api.Global.getFactory();var oldS=com.fs.starfarer.api.Global.getSector();var oldSettings=com.fs.starfarer.api.Global.getSettings();
  try{
   var stored=new AtomicReference<Object>();
   var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->{if(m.equals("get"))return stored.get();if(m.equals("set"))stored.set(a[1]);return null;});
   var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?memory:m.equals("getFleetData")?api(FleetDataAPI.class,(n,b)->n.equals("getMembersListCopy")?List.of():null):null);
   com.fs.starfarer.api.Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:null));com.fs.starfarer.api.Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,a)->null));com.fs.starfarer.api.Global.setFactory(api(com.fs.starfarer.api.FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));
   var context=new com.fs.starfarer.api.impl.campaign.FleetEncounterContext();var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?List.of(fleet):null);context.setBattle(raw);
   var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);
   assertThrows(IllegalStateException.class,()->CoopEncounterSideView.run(plugin,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.CONTINUE,()->{assertNotSame(raw,context.getBattle());memory.set("$battle",context.getBattle(),0f);throw new IllegalStateException("rule failure");}));
   assertSame(raw,stored.get());assertSame(raw,context.getBattle());
  }finally{com.fs.starfarer.api.Global.setFactory(oldF);com.fs.starfarer.api.Global.setSector(oldS);com.fs.starfarer.api.Global.setSettings(oldSettings);}
 }
}
