package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.CoopModPlugin;
import coop.config.CoopOptionsStore;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

/** The same common-data boundary written by the browser reaches the real game-side switch. */
class CoopCombatWorkerConfigurationTest {
 @Test void persistedWorkerChoiceIsPublishedBeforeTheCodecReadsIt()throws Exception{
  var previous=Global.getSettings();String old=System.getProperty(CoopCombatWorkPool.OPTION);
  var common=new JSONObject().put(CoopCombatWorkPool.OPTION,"true");
  try{
   System.clearProperty(CoopCombatWorkPool.OPTION);
   Global.setSettings(api(SettingsAPI.class,(method,args)->switch(method){case "fileExistsInCommon"->true;case "readJSONFromCommon"->common;case "loadJSON"->new JSONObject();default->null;}));
   CoopOptionsStore.system().reload();
   var publish=CoopModPlugin.class.getDeclaredMethod("publishLauncherProperties");publish.setAccessible(true);publish.invoke(null);
   assertEquals("true",System.getProperty(CoopCombatWorkPool.OPTION));assertTrue(CoopCombatWorkPool.enabled());
   System.setProperty(CoopCombatWorkPool.OPTION,"false");CoopOptionsStore.system().reload();publish.invoke(null);
   assertFalse(CoopCombatWorkPool.enabled(),"explicit game JVM override retains priority over a saved checkbox");
  }finally{
   Global.setSettings(previous);CoopOptionsStore.system().reload();if(old==null)System.clearProperty(CoopCombatWorkPool.OPTION);else System.setProperty(CoopCombatWorkPool.OPTION,old);
  }
 }
}
