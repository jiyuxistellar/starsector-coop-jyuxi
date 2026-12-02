package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import coop.rewards.CoopRewardJson.ObjectValue;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BJRewardLabelsTest {
 @Test void localHullTranslationDoesNotChangeSavedCustomShipName(){
  var before=Global.getSettings();
  try{
   var hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullName")?"探索级":null);
   Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getHullSpec")?hull:null));
   var row=new ObjectValue().put("kind","SHIP").put("hull","apogee").put("name","ISS Aurora / Apogee").put("shipName","ISS Aurora");
   String saved=row.toString();assertEquals("“ISS Aurora” / 探索级",CoopSharedRewardService.displayItem(row));assertEquals(saved,row.toString());
  }finally{Global.setSettings(before);}
 }
 @Test void unavailableModTranslationRetainsOriginalLabelInsteadOfFailingRewardPage(){
  var before=Global.getSettings();try{
   Global.setSettings(api(SettingsAPI.class,(m,a)->{throw new IllegalArgumentException("mod absent");}));
   var row=new ObjectValue().put("kind","SHIP").put("hull","custom").put("name","自定义舰船");
   assertEquals("自定义舰船",CoopSharedRewardService.displayItem(row));
  }finally{Global.setSettings(before);}
 }
}
