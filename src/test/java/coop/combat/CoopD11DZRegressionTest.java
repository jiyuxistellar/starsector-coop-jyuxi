package coop.combat;
import org.junit.jupiter.api.Test;
import com.fs.starfarer.api.combat.*;
import java.net.URLClassLoader;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11DZRegressionTest {
 @Test void recoveryPackAndInstallWorkWhenGameForbidsIoStreams() throws Exception {
  var location=CoopCombatBaselineTransfer.class.getProtectionDomain().getCodeSource().getLocation();
  try(var loader=new URLClassLoader(new java.net.URL[]{location},getClass().getClassLoader()) {
   protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException {
    if(name.startsWith("java.io.")&&!name.equals("java.io.Serializable"))throw new SecurityException("game sandbox stream restriction");
    if(name.startsWith("coop.combat.CoopCombatBaselineTransfer")){var c=findLoadedClass(name);if(c==null)c=findClass(name);if(resolve)resolveClass(c);return c;}
    return super.loadClass(name,resolve);
   }
  }) {
   var type=loader.loadClass(CoopCombatBaselineTransfer.class.getName());var pack=type.getDeclaredMethod("pack",List.class);pack.setAccessible(true);
   var original=List.of(new byte[40000],new byte[]{1,2,3,4});var encoded=pack.invoke(null,original);var p=encoded.getClass();
   var parts=p.getDeclaredMethod("parts");var bytes=p.getDeclaredMethod("bytes");var hash=p.getDeclaredMethod("sha256");for(var m:List.of(parts,bytes,hash))m.setAccessible(true);
   var rows=(List<?>)parts.invoke(encoded);var constructor=type.getDeclaredConstructor(int.class,int.class,String.class);constructor.setAccessible(true);var receiver=constructor.newInstance(rows.size(),bytes.invoke(encoded),hash.invoke(encoded));
   var part=type.getDeclaredMethod("part",int.class,String.class);part.setAccessible(true);for(int i=rows.size()-1;i>=0;i--)part.invoke(receiver,i,rows.get(i));
   var finish=type.getDeclaredMethod("finish");finish.setAccessible(true);var result=(List<?>)finish.invoke(receiver);assertArrayEquals(original.get(0),(byte[])result.get(0));assertArrayEquals(original.get(1),(byte[])result.get(1));
  }
 }
 @Test void nativeAutopilotHasItsRequiredControllerIdentityAndManualControlReturns(){
  var assigned=new AtomicReference<ShipAIPlugin>();var calls=new AtomicInteger();var commands=new AtomicInteger();
  var nativeAI=new AtomicReference<ShipAIPlugin>();
  nativeAI.set(api(ShipAIPlugin.class,(m,a)->{if(m.equals("advance")){assertSame(nativeAI.get(),assigned.get(),"BasicShipAI rejects nested wrappers");calls.incrementAndGet();}return null;}));
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getShipAI"->assigned.get();case "setShipAI"->{assigned.set((ShipAIPlugin)a[0]);yield null;}case "giveCommand"->{commands.incrementAndGet();yield null;}default->null;});
  var pilot=new CoopCombatPilotShipAI(ship,nativeAI.get());assigned.set(pilot);
  var input=new CoopCombatInputCommand("s","b","guest",1,1,"entity",1,0,0,0,-1,false,false,"");pilot.setInput(input.withAutopilot(true));
  for(int i=0;i<60;i++){pilot.advance(.016f);assertSame(pilot,assigned.get());}assertEquals(60,calls.get());assertEquals(0,commands.get());
  pilot.setInput(input.withAutopilot(false));pilot.advance(.016f);assertTrue(commands.get()>0);assertSame(pilot,assigned.get());pilot.restore();assertSame(nativeAI.get(),assigned.get());
 }
 @Test void autopilotFailureStillRestoresAdapter(){
  var assigned=new AtomicReference<ShipAIPlugin>();var nativeAI=api(ShipAIPlugin.class,(m,a)->{if(m.equals("advance"))throw new IllegalStateException("bad mod AI");return null;});
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getShipAI"->assigned.get();case "setShipAI"->{assigned.set((ShipAIPlugin)a[0]);yield null;}default->null;});
  var pilot=new CoopCombatPilotShipAI(ship,nativeAI);assigned.set(pilot);pilot.setInput(new CoopCombatInputCommand("s","b","guest",1,1,"entity",0,0,0,0,-1,false,false,"").withAutopilot(true));assertDoesNotThrow(()->pilot.advance(.016f));assertSame(pilot,assigned.get());
 }
 @Test void activeSharedDeploymentBudgetIsNotResetByStartupPreparation()throws Exception{
  try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
   var scene=new CoopD11DTRuntimeTest.Scene(List.of(r.h,r.a));scene.local(r.h);
   var rt=new CoopSharedDeploymentRuntime(r.h.net,r.h.session);rt.tick(scene.engine,"battle",true,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,100);
   rt.handle(scene.request(r,r.a,"deploy"),101);rt.tick(scene.engine,"battle",true,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,201);
   // Another player's 40-DP reservation is deducted on the next tick. Early startup
   // callbacks must never restore 600 over a live runtime's native limit.
   var field=CoopBattleBridge.class.getDeclaredField("deploymentRuntime");field.setAccessible(true);
   var uf=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");uf.setAccessible(true);var bridge=(CoopBattleBridge)((sun.misc.Unsafe)uf.get(null)).allocateInstance(CoopBattleBridge.class);field.set(bridge,rt);scene.limit.set(520);
   for(int i=0;i<60;i++){bridge.prepareDeploymentUi(scene.engine);assertEquals(520,scene.limit.get());}
  }
 }

}
