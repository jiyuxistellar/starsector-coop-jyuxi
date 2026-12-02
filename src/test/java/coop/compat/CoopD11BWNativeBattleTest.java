package coop.compat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Actual 0.98a native Battle methods, API campaign fixtures; no Windows/OpenGL acceptance. */
class CoopD11BWNativeBattleTest {
 @BeforeAll static void init()throws Exception{CoopD11AMLateRewardTest.initialize();}
 static class World implements AutoCloseable {
  final SectorAPI oldSector=Global.getSector();final SettingsAPI oldSettings=Global.getSettings();final FactoryAPI oldFactory=Global.getFactory();
  final BattleAPI[] handles=new BattleAPI[2];final CampaignFleetAPI player,enemy;final BattleAPI raw;
  final FleetEncounterContext context;final CoopD11BDRecoveryTest.Menu menu;int setterCalls;
  World() throws Exception {
   Global.setSettings(coop.testing.ApiProxies.whiteSettings());
   Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));
   Class<?> nativeBattle=Class.forName("com.fs.starfarer.campaign.fleet.Battle");
   var location=api(LocationAPI.class,(m,a)->null);var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);
   CampaignFleetAPI[] fleets=new CampaignFleetAPI[2];
   for(int i=0;i<2;i++){final int slot=i;fleets[i]=api(CampaignFleetAPI.class,(m,a)->switch(m){
    case "getBattle"->handles[slot];
    // Exactly the checked cast in native CampaignFleet.setBattle, not a permissive API mock.
    case "setBattle"->{setterCalls++;handles[slot]=(BattleAPI)nativeBattle.cast(a[0]);yield null;}
    case "isPlayerFleet"->slot==0;case "getAbilities"->Map.of();case "getContainingLocation"->location;
    case "getFleetData"->data;default->null;});}
   player=fleets[0];enemy=fleets[1];
   Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:null));
   raw=(BattleAPI)nativeBattle.getConstructor(CampaignFleetAPI.class,CampaignFleetAPI.class).newInstance(player,enemy);
   raw.takeSnapshots();context=new FleetEncounterContext();context.setBattle(raw);
   menu=new CoopD11BDRecoveryTest.Menu(context,player,enemy);setterCalls=0;
  }
  public void close(){Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
  void forgetSnapshots(){raw.getSnapshotSideOne().clear();raw.getSnapshotSideTwo().clear();}
 }
 @TestFactory Stream<DynamicTest> nativeHandlesRemainConcreteForAcceptDeclineAndReturn(){
  return Stream.of(OptionId.ENGAGE,OptionId.INIT,OptionId.CONTINUE_INTO_BATTLE,OptionId.CUT_COMM,OptionId.REINIT_CONTINUE)
   .flatMap(option->Stream.of(false,true).map(cleaned->DynamicTest.dynamicTest(option+" snapshotsCleared="+cleaned,()->{
    try(var w=new World()){
     CoopEncounterSideView.remember(w.raw);if(cleaned)w.forgetSnapshots();
     assertDoesNotThrow(()->CoopEncounterSideView.run(w.menu,option,()->{
      assertSame(w.raw,w.handles[0]);assertSame(w.raw,w.handles[1]);
      assertNotNull(w.enemy.getBattle().getSideFor(w.enemy));assertNotNull(w.player.getBattle().getSideFor(w.player));
     }));
     assertEquals(0,w.setterCalls,"view must never be written to a native fleet");assertSame(w.raw,w.context.getBattle());
     if(cleaned){assertTrue(w.raw.getSnapshotSideOne().isEmpty());assertTrue(w.raw.getSnapshotSideTwo().isEmpty());}
    }
   })));
 }
 @Test void historicalReadsDoNotRejoinRemovedFleetsAndRestoreOnThrow()throws Exception{try(var w=new World()){
  CoopEncounterSideView.remember(w.raw);w.raw.getSideTwo().clear();w.forgetSnapshots();assertNull(w.raw.getSideFor(w.enemy));
  assertThrows(IllegalStateException.class,()->CoopEncounterSideView.run(w.menu,OptionId.REINIT_CONTINUE,()->{
   assertTrue(w.enemy.getBattle().getSideFor(w.enemy).isEmpty());assertTrue(w.raw.getSideTwo().isEmpty());
   throw new IllegalStateException("native callback");
  }));assertTrue(w.raw.getSideTwo().isEmpty());assertNull(w.raw.getSideFor(w.enemy));assertSame(w.raw,w.context.getBattle());assertEquals(0,w.setterCalls);
 }}
 @Test void nativeSnapshotReplacementInsideCallbackSurvivesScope()throws Exception{try(var w=new World()){
  CoopEncounterSideView.remember(w.raw);w.forgetSnapshots();
  CoopEncounterSideView.run(w.menu,OptionId.REINIT_CONTINUE,()->{w.raw.getSideTwo().clear();w.raw.takeSnapshots();});
  assertEquals(List.of(w.player),w.raw.getSnapshotSideOne());assertTrue(w.raw.getSnapshotSideTwo().isEmpty());
 }}
 @Test void nestedScopesDoNotLoseOuterSnapshotHistory()throws Exception{try(var w=new World()){
  CoopEncounterSideView.remember(w.raw);w.raw.getSideTwo().clear();w.forgetSnapshots();
  CoopEncounterSideView.run(w.menu,OptionId.CUT_COMM,()->{
   assertNotNull(w.raw.getSideFor(w.enemy));
   CoopEncounterSideView.run(w.menu,OptionId.INIT,()->assertNotNull(w.raw.getSideFor(w.enemy)));
   assertNotNull(w.raw.getSideFor(w.enemy));
  });assertNull(w.raw.getSideFor(w.enemy));assertSame(w.raw,w.context.getBattle());
 }}
 @Test void nativeHistoryScopeAlsoRunsWithScriptReflectionDenied()throws Exception{try(var w=new World()){
  var type=Class.forName("coop.compat.CoopEncounterSideView",true,new CoopD11AJScriptSandboxTest.Restricted());
  var remember=type.getDeclaredMethod("remember",BattleAPI.class);remember.setAccessible(true);remember.invoke(null,w.raw);
  w.raw.getSideTwo().clear();w.forgetSnapshots();
  var run=type.getDeclaredMethod("run",InteractionDialogPlugin.class,Object.class,Runnable.class);run.setAccessible(true);
  assertDoesNotThrow(()->run.invoke(null,w.menu,OptionId.REINIT_CONTINUE,(Runnable)()->assertNotNull(w.raw.getSideFor(w.enemy))));
  assertNull(w.raw.getSideFor(w.enemy));assertEquals(0,w.setterCalls);
 }}

}
