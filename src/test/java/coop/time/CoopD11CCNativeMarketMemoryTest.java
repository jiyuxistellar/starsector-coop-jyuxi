package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import coop.net.*;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.stream.*;
import static coop.testing.TestSessions.*;
import static org.junit.jupiter.api.Assertions.*;

/** Runs supplied native Memory.advance and rule Expression.isTrueFor. UI/engine shell only
 * are fixtures; no game renderer and no claim of Windows multiplayer acceptance. */
class CoopD11CCNativeMarketMemoryTest {
 interface Call {Object run(String name,Object[] args)throws Throwable;}
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call) {
  return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
   Object value=call.run(m.getName(),a);return value!=null?value:coop.testing.ProxyDefaults.defaultValue(m.getReturnType());
  });
 }
 Class<?> engineType;Object engine;
 static ClassLoader nativeLoader;
 static java.lang.reflect.Constructor<? extends com.fs.starfarer.api.campaign.rules.ExpressionAPI> expression;
 static java.lang.reflect.Method isTrueFor;
 SectorAPI oldSector,sector;SettingsAPI oldApiSettings;
 MemoryAPI memory;boolean docked=true;CoreUITabId tab=CoreUITabId.CARGO;
 RuleBasedInteractionDialogPluginImpl plugin;InteractionDialogAPI dialog;
 @org.junit.jupiter.api.io.TempDir static java.nio.file.Path fixture;
 @BeforeAll static void nativeRuntime()throws Exception{
  var root=java.nio.file.Path.of(System.getProperty("coop.test.gameCore","offline-deps/starsector-core")).toAbsolutePath();
  var engine=fixture.resolve("com/fs/starfarer/campaign/CampaignEngine.java");java.nio.file.Files.createDirectories(engine.getParent());
  java.nio.file.Files.writeString(engine,"package com.fs.starfarer.campaign; public class CampaignEngine {private static final CampaignEngine INSTANCE=new CampaignEngine(); private boolean paused; private final CampaignClock clock=new CampaignClock(); public static CampaignEngine getInstance(){return INSTANCE;} public boolean isPaused(){return paused;} public void setPaused(boolean b){paused=b;} public CampaignClock getClock(){return clock;} }");
  var settings=fixture.resolve("com/fs/starfarer/settings/StarfarerSettings.java");java.nio.file.Files.createDirectories(settings.getParent());
  java.nio.file.Files.writeString(settings,"package com.fs.starfarer.settings; public class StarfarerSettings {public static org.json.JSONObject OÖ0000() throws org.json.JSONException {return new org.json.JSONObject().put(\"ruleCommandPackages\",new org.json.JSONArray().put(\"com.fs.starfarer.api.impl.campaign.rulecmd\"));} }");
  String cp=java.util.stream.Stream.of(root.resolve("starfarer.api.jar"),root.resolve("starfarer_obf.jar"),root.resolve("json.jar"),root.resolve("lwjgl_util.jar")).map(Object::toString).collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
  CoopNativeFixtureCompiler297.compile(fixture,cp,engine,settings);
  nativeLoader=new java.net.URLClassLoader(new java.net.URL[]{fixture.toUri().toURL(),root.resolve("starfarer_obf.jar").toUri().toURL()},CoopD11CCNativeMarketMemoryTest.class.getClassLoader()){
   @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
    synchronized(getClassLoadingLock(name)){
     boolean own=name.startsWith("com.fs.starfarer.campaign.rules.")||name.equals("com.fs.starfarer.campaign.CampaignEngine")||name.equals("com.fs.starfarer.campaign.CampaignClock")||name.equals("com.fs.starfarer.settings.StarfarerSettings");
     Class<?> c=findLoadedClass(name);if(c==null)c=own?findClass(name):super.loadClass(name,false);if(resolve)resolveClass(c);return c;
    }
   }
  };
  Class<?> nativeExpression;
  try {
   nativeExpression=Class.forName("com.fs.starfarer.campaign.rules.A",false,nativeLoader);
  } catch (ClassNotFoundException chineseBuild) {
   nativeExpression=Class.forName("com.fs.starfarer.campaign.rules.oOOO",false,nativeLoader);
  }
  expression=nativeExpression.asSubclass(com.fs.starfarer.api.campaign.rules.ExpressionAPI.class).getConstructor(String.class);
  isTrueFor=nativeExpression.getMethod("isTrueFor",String.class,InteractionDialogAPI.class,Map.class);
 }
 @AfterAll static void closeRuntime()throws Exception{if(nativeLoader!=null)((java.net.URLClassLoader)nativeLoader).close();}
 @BeforeEach void setup()throws Exception{
  oldSector=Global.getSector();oldApiSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());
  engineType=Class.forName("com.fs.starfarer.campaign.CampaignEngine",true,nativeLoader);
  engine=engineType.getMethod("getInstance").invoke(null);pause(false);
  memory=nativeMemory();memory.set("$hasMarket",true);memory.set("$menuState","main",0f);memory.set("$tradeMode","OPEN",0f);
  plugin=new RuleBasedInteractionDialogPluginImpl(){@Override public Map<String,MemoryAPI> getMemoryMap(){return Map.of("local",memory);}};
  var market=api(MarketAPI.class,(m,a)->m.equals("getId")?"jangala":null);
  var target=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:null);
  var options=api(OptionPanelAPI.class,(m,a)->m.equals("hasOption")?true:null);
  dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin;case "getInteractionTarget"->target;case "getOptionPanel"->options;default->null;});
  var ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->docked?dialog:null;case "isShowingDialog"->docked;case "getCurrentCoreTab"->tab;default->null;});
  sector=api(SectorAPI.class,(m,a)->switch(m){case "getCampaignUI"->ui;case "isPaused"->paused();case "setPaused"->{pause((Boolean)a[0]);yield null;}default->null;});Global.setSector(sector);
 }
 MemoryAPI nativeMemory()throws Exception{return (MemoryAPI)Class.forName("com.fs.starfarer.campaign.rules.Memory",true,nativeLoader).getConstructor().newInstance();}
 boolean paused()throws Exception{return (Boolean)engineType.getMethod("isPaused").invoke(engine);}
 void pause(boolean p)throws Exception{engineType.getMethod("setPaused",boolean.class).invoke(engine,p);}
 boolean nativeCondition(String source)throws Exception {
  return (Boolean)isTrueFor.invoke(expression.newInstance(source),"marketAddOptionLeave",null,new HashMap<>(Map.of("local",memory)));
 }
 @AfterEach void cleanup()throws Exception{
  Global.setSector(oldSector);Global.setSettings(oldApiSettings);coop.ui.CoopSessionIntelFeed.uninstall();
 }
 @Test void realVanillaRuleLosesLeaveAndTradeConditionsAfterOneUnpausedAdvance()throws Exception{
  String data=new String(getClass().getResourceAsStream("/D11CC/native-market-rules.json").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
  assertTrue(data.contains("$menuState = main 0"));assertTrue(data.contains("$tradeMode = OPEN 0"));
  assertTrue(nativeCondition("$menuState == main"));assertTrue(nativeCondition("$tradeMode == OPEN"));
  pause(false);memory.advance(.016f);
  assertFalse(memory.contains("$menuState"));assertFalse(memory.contains("$tradeMode"));
  assertFalse(nativeCondition("$menuState == main"));assertFalse(nativeCondition("$tradeMode == OPEN"));
 }
 @TestFactory Stream<DynamicTest> nativeMenuSurvivesForEveryRoleAndTradeTab(){
  // JUnit setup/cleanup wrap the dynamic factory; reset the real native memory for each child.
  var tests=new ArrayList<DynamicTest>();for(int who=0;who<4;who++)for(var t:List.of(CoreUITabId.CARGO,CoreUITabId.FLEET,CoreUITabId.REFIT)){
   int role=who;tests.add(DynamicTest.dynamicTest("role="+role+" tab="+t,()->{
    docked=true;tab=t;memory=nativeMemory();memory.set("$hasMarket",true);memory.set("$menuState","main",0f);memory.set("$tradeMode","OPEN",0f);
    var protection=new CoopMarketDialogMemory();protection.tick(sector);pause(false);
    for(int frame=0;frame<600;frame++){memory.advance(.016f);protection.tick(sector);}
    assertTrue(nativeCondition("$menuState == main"));assertTrue(nativeCondition("$tradeMode == OPEN"));
    tab=null;assertTrue(nativeCondition("$hasMarket"));assertTrue(nativeCondition("$menuState == main"));
    docked=false;protection.tick(sector);assertEquals(0f,memory.getExpire("$menuState"));memory.advance(.016f);assertFalse(memory.contains("$menuState"));
   }));
  }return tests.stream();
 }
 @Test void hostWorldResumePinsNativeMenuBeforeUnpausing()throws Exception{
  var protection=new CoopMarketDialogMemory();var input=new CoopHostMarketUiClock(()->true,()->false,()->protection.tick(sector));
  pause(true);input.applyWorldPause(sector,false);assertFalse(paused());memory.advance(.016f);assertTrue(nativeCondition("$menuState == main"));
  input.processCampaignInputPreCore(List.of());assertTrue(paused());memory.set("$menuState","main",0f);
  input.processCampaignInputPreFleetControl(List.of());assertFalse(paused());memory.advance(.016f);assertTrue(nativeCondition("$menuState == main"));
  protection.release();
 }
 @Test void positiveTimersAndOtherMemoryScopesContinueNormally()throws Exception{
  var other=nativeMemory();other.set("$external",true,0f);memory.set("$missionTimer",true,.001f);memory.set("$worldTransient",true,0f);
  var p=new CoopMarketDialogMemory();p.tick(sector);pause(false);memory.advance(1f);other.advance(1f);
  assertTrue(memory.contains("$menuState"));assertFalse(memory.contains("$missionTimer"));assertFalse(memory.contains("$worldTransient"));assertFalse(other.contains("$external"));p.release();
 }
 @Test void explicitUnsetAndPermanentReplacementAreNeverResurrected()throws Exception{
  var p=new CoopMarketDialogMemory();p.tick(sector);memory.unset("$tradeMode");memory.set("$menuState","story");p.tick(sector);p.release();
  assertFalse(memory.contains("$tradeMode"));assertEquals("story",memory.get("$menuState"));assertEquals(-1f,memory.getExpire("$menuState"));
 }
 @Test void changingBranchIsPreservedWithoutForcingMainMenu()throws Exception{
  var p=new CoopMarketDialogMemory();p.tick(sector);memory.set("$menuState","military",0f);p.tick(sector);pause(false);memory.advance(.016f);
  assertTrue(nativeCondition("$menuState == military"));assertFalse(nativeCondition("$menuState == main"));p.release();
 }
 @Test void bothSaveSuccessAndFailureRestoreNativeExpiryDuringSerialization()throws Exception{
  for(int i=0;i<2;i++){
   var p=new CoopMarketDialogMemory();memory.set("$menuState","main",0f);p.tick(sector);assertEquals(-1f,memory.getExpire("$menuState"));
   p.beforeSave();assertEquals(0f,memory.getExpire("$menuState"));p.tick(sector);assertEquals(0f,memory.getExpire("$menuState"));
   p.afterSave(sector);assertEquals(-1f,memory.getExpire("$menuState"));p.release();assertEquals(0f,memory.getExpire("$menuState"));
  }
 }
 @Test void realPumpPinsBeforeHostWorldSnapshotAndUnpinsForSave()throws Exception{
  var session=activeHostSession();session.releaseLobby();var pump=new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST),session,()->1000L);
  pause(true);CoopD11BYTradingTest.invoke(pump,"syncHostSharedPause");assertFalse(paused());memory.advance(.016f);assertTrue(nativeCondition("$menuState == main"));
  pump.beforeMarketRestockSave();assertEquals(0f,memory.getExpire("$menuState"));pump.afterMarketRestockSave();assertEquals(-1f,memory.getExpire("$menuState"));
  pump.releaseMarketUiState();assertEquals(0f,memory.getExpire("$menuState"));
 }
 @Test void stationRewardOverlayKeepsNativeMarketRuleTimersAliveUntilItCloses()throws Exception{
  var original=plugin;
  class Overlay extends RuleBasedInteractionDialogPluginImpl implements CoopMarketDialogOverlay{
   public InteractionDialogPlugin marketDialogDelegate(){return original;}
   public Map<String,MemoryAPI> getMemoryMap(){return original.getMemoryMap();}
  }
  var p=new CoopMarketDialogMemory();p.tick(sector);plugin=new Overlay();
  assertTrue(CoopMarketTradePolicy.declinesBattleInvitation(sector.getCampaignUI()));
  pause(false);for(int n=0;n<600;n++){p.tick(sector);memory.advance(.016f);}
  assertTrue(nativeCondition("$menuState == main"));assertTrue(nativeCondition("$tradeMode == OPEN"));
  plugin=original;p.tick(sector);assertTrue(nativeCondition("$menuState == main"));
  docked=false;p.tick(sector);memory.advance(.016f);assertFalse(memory.contains("$menuState"));
 }

 @Test void explicitMilitaryBackRepairsAnExpiredNativeMainConditionWithoutBombardment()throws Exception{
  pause(false);memory.advance(.016f);assertFalse(nativeCondition("$menuState == main"));
  var choices=new java.util.LinkedHashSet<Object>(List.of("mktGoBack","mktBombard"));
  var current=new java.util.concurrent.atomic.AtomicReference<InteractionDialogPlugin>();
  var target=dialog.getInteractionTarget();
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->choices.contains(a[0]);case "clearOptions"->{choices.clear();yield null;}case "addOption"->{choices.add(a[1]);yield null;}case "removeOption"->{choices.remove(a[0]);yield null;}default->null;});
  dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->current.get();case "setPlugin"->{current.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;case "getOptionPanel"->panel;default->null;});
  var original=new RuleBasedInteractionDialogPluginImpl(){
   public void optionSelected(String t,Object id){} // lost native condition leaves old military choices
   public Map<String,MemoryAPI> getMemoryMap(){return Map.of("local",memory);}
   public boolean fireAll(String trigger){try{if(nativeCondition("$menuState == main")){choices.add("marketLeave");choices.add("marketOpenCoreUI");}return true;}catch(Exception ex){throw new RuntimeException(ex);}}
  };
  var bridge=new coop.combat.CoopBattleBridge(new coop.net.CoopNetService(),new coop.session.CoopSessionState(),()->100L,new CoopSharedPauseCoordinator());
  var station=new coop.compat.CoopStationMarketDialog(original,bridge,dialog);current.set(station);station.markBattleReturn();station.optionSelected("返回","mktGoBack");
  assertTrue(nativeCondition("$menuState == main"));assertTrue(choices.contains("marketLeave"));assertTrue(choices.contains("marketOpenCoreUI"));assertFalse(choices.contains("mktGoBack"));
 }

}
