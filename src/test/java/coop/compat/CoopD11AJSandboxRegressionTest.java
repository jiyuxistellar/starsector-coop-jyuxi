package coop.compat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.rewards.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.compat.CoopD11ADRegressionTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AJSandboxRegressionTest {
 static class Restricted extends ClassLoader{
  Restricted(){super(CoopD11AJSandboxRegressionTest.class.getClassLoader());}
  protected Class<?> loadClass(String n,boolean resolve)throws ClassNotFoundException{
   if(n.startsWith("java.lang.reflect."))throw new SecurityException("File access and reflection are not allowed to scripts. ("+n+")");
   if(n.equals("coop.compat.CoopGuestShipRecoveryScope")||n.equals("coop.compat.CoopFullShipRecovery")||n.startsWith("coop.compat.CoopLateRewardCapture")||n.startsWith("coop.compat.CoopNativeRewardHooks")||n.equals("coop.compat.CoopEncounterSideView")||n.startsWith("coop.compat.CoopEncounterSideView$")||n.equals("coop.compat.CoopBattleSideSnapshotView")||n.equals("coop.compat.CoopRewardDialog")||n.equals("coop.compat.CoopRewardVisualPanel")){
    synchronized(getClassLoadingLock(n)){var loaded=findLoadedClass(n);if(loaded==null)try(var in=getParent().getResourceAsStream(n.replace('.','/')+".class")){var b=in.readAllBytes();loaded=defineClass(n,b,0,b.length);}catch(java.io.IOException e){throw new ClassNotFoundException(n,e);}if(resolve)resolveClass(loaded);return loaded;}
   }return super.loadClass(n,resolve);
  }
 }
 @Test void rewardReturnDoesNotResolveForbiddenFieldClass()throws Exception{var old=Global.getSector();try{Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?new HashMap<String,Object>():null));var real=api(InteractionDialogAPI.class,(m,a)->null);var nativeMenu=new CoopD11AFRewardHooksTest.NativeMenu(real,null);var state=new CoopSessionState();state.startHost("H");state.hostAcceptGuest(new CoopPlayerInfo("g","G"));state.hostAcceptHandshake();var rewards=new CoopSharedRewardService(new CoopNetService(){public CoopConnectionRole role(){return CoopConnectionRole.HOST;}},state);var calls=new java.util.concurrent.atomic.AtomicInteger();assertDoesNotThrow(()->{var type=Class.forName("coop.compat.CoopNativeRewardHooks",true,new Restricted());var run=type.getDeclaredMethod("run",InteractionDialogPlugin.class,InteractionDialogAPI.class,CoopSharedRewardService.class,Set.class,Object.class,Runnable.class);run.setAccessible(true);run.invoke(null,nativeMenu,real,rewards,Set.of(state.localPlayerId(),"g"),null,(Runnable)calls::incrementAndGet);});assertEquals(1,calls.get());}finally{Global.setSector(old);}}
 @Test void sideSnapshotFallbackDoesNotResolveForbiddenProxyClass()throws Exception{var side=List.of(api(CampaignFleetAPI.class,(m,a)->null));var raw=api(BattleAPI.class,(m,a)->m.equals("getPlayerSideSnapshot")?side:null);assertDoesNotThrow(()->{var type=Class.forName("coop.compat.CoopEncounterSideView",true,new Restricted());var method=type.getDeclaredMethod("view",BattleAPI.class);method.setAccessible(true);assertEquals(side,((BattleAPI)method.invoke(null,raw)).getPlayerSide());});}
}
