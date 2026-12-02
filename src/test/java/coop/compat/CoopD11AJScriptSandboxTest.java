package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.rewards.CoopSharedRewardService;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopD11ADRegressionTest.api;
class CoopD11AJScriptSandboxTest {
 static class Restricted extends ClassLoader {
  Restricted(){super(CoopD11AJScriptSandboxTest.class.getClassLoader());}
  protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
   if(name.startsWith("java.lang.reflect."))throw new SecurityException("File access and reflection are not allowed to scripts. ("+name+")");
   synchronized(getClassLoadingLock(name)){
    Class<?> loaded=findLoadedClass(name);
    if(loaded==null&&Set.of("CoopGuestShipRecoveryScope","CoopLateRewardCapture","CoopLateRewardCapture$Watch","CoopFullShipRecovery","CoopNativeRewardHooks","CoopNativeRewardHooks$Scope","CoopRewardDialog","CoopRewardVisualPanel","CoopEncounterSideView","CoopEncounterSideView$History","CoopEncounterSideView$SnapshotPatch","CoopBattleSideSnapshotView").contains(name.substring(name.lastIndexOf('.')+1))){
     try(var in=getParent().getResourceAsStream(name.replace('.','/')+".class")){var bytes=in.readAllBytes();loaded=defineClass(name,bytes,0,bytes.length);}catch(java.io.IOException ex){throw new ClassNotFoundException(name,ex);}
    }
    if(loaded==null)loaded=super.loadClass(name,false);if(resolve)resolveClass(loaded);return loaded;
   }
  }
 }
 @Test void rewardReturnHookLoadsAndRunsWithGameReflectionClassesDenied()throws Exception{
  var old=Global.getSector();try{Map<String,Object> data=new LinkedHashMap<>();Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?data:null));var h=new CoopSessionState();h.startHost("H");h.hostAcceptGuest(new CoopPlayerInfo("g","G"));h.hostAcceptHandshake();var rewards=new CoopSharedRewardService(new CoopNetService(){public CoopConnectionRole role(){return CoopConnectionRole.HOST;}},h);
   var real=api(InteractionDialogAPI.class,(m,a)->null);var nativeMenu=new CoopD11AFRewardHooksTest.NativeMenu(real,null);Class<?> hook=Class.forName("coop.compat.CoopNativeRewardHooks",true,new Restricted());
   var bind=hook.getDeclaredMethod("bind",InteractionDialogPlugin.class,InteractionDialogAPI.class);bind.setAccessible(true);nativeMenu.init((InteractionDialogAPI)bind.invoke(null,nativeMenu,real));
   var run=hook.getDeclaredMethod("run",InteractionDialogPlugin.class,InteractionDialogAPI.class,CoopSharedRewardService.class,Set.class,Object.class,Runnable.class);run.setAccessible(true);var called=new java.util.concurrent.atomic.AtomicInteger();assertDoesNotThrow(()->run.invoke(null,nativeMenu,real,rewards,Set.of(h.localPlayerId(),"g"),null,(Runnable)called::incrementAndGet));assertEquals(1,called.get());
  }finally{Global.setSector(old);}
 }
 @Test void settlementSideSnapshotViewLoadsWithoutDynamicProxyOrInvocationHandler()throws Exception{
  var side=new ArrayList<CampaignFleetAPI>();var fleet=api(CampaignFleetAPI.class,(m,a)->null);side.add(fleet);var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?side:null);
  var type=Class.forName("coop.compat.CoopEncounterSideView",true,new Restricted());var view=type.getDeclaredMethod("view",BattleAPI.class);view.setAccessible(true);var wrapped=(BattleAPI)assertDoesNotThrow(()->view.invoke(null,raw));assertEquals(side,wrapped.getPlayerSide());assertEquals(side,wrapped.getSideFor(fleet));
 }
 @Test void typedDialogDelegatesNativeBattleAndBothRecoveryOverloadsWithoutReinit(){var calls=new ArrayList<String>();var real=api(InteractionDialogAPI.class,(m,a)->{calls.add(m);return null;});var wrapped=new CoopRewardDialog(real);wrapped.startBattle(null);wrapped.showFleetMemberRecoveryDialog("x",List.of(),null);wrapped.showFleetMemberRecoveryDialog("x",List.of(),List.of(),null);assertEquals(1,Collections.frequency(calls,"startBattle"));assertEquals(2,Collections.frequency(calls,"showFleetMemberRecoveryDialog"));}
}
