package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BTAllySurvivalTest {
 @SuppressWarnings("unchecked") static <T>T api(Class<T> c,Map<String,Object> values){return (T)Proxy.newProxyInstance(c.getClassLoader(),new Class[]{c},(p,m,a)->{
  if(m.getName().equals("equals"))return p==a[0];if(m.getName().equals("hashCode"))return System.identityHashCode(p);
  Object v=values.get(m.getName());if(v!=null)return v;
  if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==float.class)return 0f;return null;
 });}
 static ShipAPI ship(boolean alive,boolean ally){return api(ShipAPI.class,Map.of("isAlive",alive,"isHulk",!alive,"isAlly",ally));}
 static CombatEngineAPI engine(ShipAPI...ships){return api(CombatEngineAPI.class,Map.of("getShips",List.of(ships)));}
 @Test void initiatorWipedButAcceptedSupportStillFights(){var dead=ship(false,false);var live=ship(true,true);assertTrue(CoopCombatAllySurvival.waitingForPartner(engine(dead,live),"A",Set.of("A","B"),s->s==live?"B":"A"));}
 @Test void hostWipedAndTwoGuestsSurvive(){var b=ship(true,true);var c=ship(true,true);assertTrue(CoopCombatAllySurvival.waitingForPartner(engine(ship(false,false),b,c),"H",Set.of("H","B","C"),s->s==b?"B":s==c?"C":"H"));}
 @Test void localShipStillAliveKeepsNativeReminder(){var local=ship(true,false);var other=ship(true,true);assertFalse(CoopCombatAllySurvival.waitingForPartner(engine(local,other),"A",Set.of("A","B"),s->s==other?"B":"A"));}
 @Test void wipedAlliesAndDeclinedOrNpcAlliesCannotHoldBattle(){var other=ship(true,true);assertFalse(CoopCombatAllySurvival.waitingForPartner(engine(ship(false,false),ship(false,true)),"A",Set.of("A","B"),s->"B"));assertFalse(CoopCombatAllySurvival.waitingForPartner(engine(other),"A",Set.of("A","B"),s->"C"));assertFalse(CoopCombatAllySurvival.waitingForPartner(engine(other),"A",Set.of("A","B"),s->""));}
 @Test void endedBattleRetainsNativeResult(){var b=ship(true,true);var e=api(CombatEngineAPI.class,Map.of("getShips",List.of(b),"isCombatOver",true));assertFalse(CoopCombatAllySurvival.waitingForPartner(e,"A",Set.of("A","B"),s->"B"));}
 @Test void simulatedNativeReminderAccumulatorCanBeResetWithoutTouchingRetreatLatch()throws Exception{
  String cp=System.getProperty("java.class.path")+java.io.File.pathSeparator+"build/classes/java/test"+java.io.File.pathSeparator+"build/classes/java/main";
  try(var jars=java.nio.file.Files.list(java.nio.file.Path.of("offline-deps/starsector-core"))){for(var p:jars.filter(p->p.toString().endsWith(".jar")).toList())cp+=java.io.File.pathSeparator+p;}
  var process=new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-noverify","-Djava.library.path="+System.getProperty("java.library.path"),"-cp",cp,getClass().getName()).redirectErrorStream(true).start();
  try{assertTrue(process.waitFor(20,java.util.concurrent.TimeUnit.SECONDS));String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,process.exitValue(),output);}
  finally{if(process.isAlive())process.destroyForcibly();}
 }
 public static void main(String[] args)throws Exception{
  var f=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);var unsafe=(sun.misc.Unsafe)f.get(null);
  Class<?> state=Class.forName("com.fs.starfarer.combat.CombatState");
  Class<?> type=state.getMethod("getWarroom").getReturnType();
  Object ui=unsafe.allocateInstance(state),room=unsafe.allocateInstance(type);
  var field=state.getDeclaredField("warroom");field.setAccessible(true);field.set(ui,room);
  var timer=type.getDeclaredField(coop.Rc8Fixture.name("if.String$do","öÕOo00"));timer.setAccessible(true);
  var latch=type.getDeclaredField("øÖOo00");latch.setAccessible(true);
  int popups=0;
  // Native frame order: a stale deployed non-ally resets the latch; no living
  // non-ally permits the automatic five-second reminder. Repeat for 20 seconds.
  for(int i=0;i<1200;i++){latch.setBoolean(room,false);timer.setFloat(room,timer.getFloat(room)+1f/60);
   if(timer.getFloat(room)>5)popups++;CoopCombatAllySurvival.resetNativeReminder(ui);}
  if(popups!=0||timer.getFloat(room)!=0||latch.getBoolean(room))throw new AssertionError("automatic reminder reset failed");
 }
 @Test void unknownEngineUiFailsWithoutChangingFleetState(){assertThrows(IllegalStateException.class,()->CoopCombatAllySurvival.resetNativeReminder(new Object()));}
}
