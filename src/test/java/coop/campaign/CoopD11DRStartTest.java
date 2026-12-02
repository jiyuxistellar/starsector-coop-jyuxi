package coop.campaign;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.*;
import org.json.JSONObject;
import org.json.JSONArray;
import java.nio.file.*;
import java.util.*;
import static coop.campaign.CoopD11ASBountyTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DRStartTest {
 @Test void onlyPerformanceVariantsCarryTheMaintenanceMarker()throws Exception{
  var fleet=new JSONArray(Files.readString(Path.of("src/test/resources/coop/d11dr/fleet.json")));assertEquals(15,fleet.length());
  for(int i=0;i<fleet.length();i++){var row=fleet.getJSONObject(i);var j=new JSONObject(Files.readString(Path.of("data/variants",row.getString("variant")+".variant")));assertTrue(j.getJSONArray("permaMods").toString().contains(CoopPerformanceSuppliesHullMod.ID));assertFalse(j.getString("hullId").endsWith("_default_D"));}
  assertEquals("onslaught",fleet.getJSONObject(12).getString("hull"));assertEquals(2,java.util.stream.IntStream.range(8,13).filter(i->{try{return fleet.getJSONObject(i).getString("hull").equals("eagle");}catch(Exception e){throw new RuntimeException(e);}}).count());
  assertFalse(Files.exists(Path.of("data/hulls/ship_data.csv")),"must not globally replace ship upkeep");
 }
 @TestFactory Collection<DynamicTest> monthlyMaintenanceIsPointOneWithNativeLogisticsAndSkillModifiers(){var tests=new ArrayList<DynamicTest>();for(float base:List.of(8f,10f,20f,25f,40f,75f)){tests.add(DynamicTest.dynamicTest("base="+base,()->{
  var upkeep=new MutableStat(base);upkeep.modifyPercent("logistics",10);upkeep.modifyMult("skill",.8f);var repair=new MutableStat(30);var deploy=new MutableStat(25);
  var stats=api(MutableShipStatsAPI.class,(m,a)->switch(m){case "getSuppliesPerMonth"->upkeep;case "getSuppliesToRecover"->deploy;case "getRepairRatePercentPerDay"->repair;default->null;});
  for(int tick=0;tick<100;tick++)CoopPerformanceSuppliesHullMod.maintain(stats);assertEquals(.1f,upkeep.getModifiedValue(),.000001);assertEquals(30,repair.getModifiedValue());assertEquals(25,deploy.getModifiedValue());
  upkeep.modifyMult("changedSkill",.6f);CoopPerformanceSuppliesHullMod.maintain(stats);assertEquals(.1f,upkeep.getModifiedValue(),.000001);assertNotNull(upkeep.getMultStatMod("skill"));
 }));}return tests;}
 @Test void resourceScopesAndOriginalCharacterStartArePreserved()throws Exception{
  var commands=CoopD11DQStartFlowTest.rule("coopBattlePerformancePicked");assertEquals(15,commands.lines().filter(s->s.startsWith("NGCAddShip ")).count());assertTrue(commands.contains("crew 7190"));assertTrue(commands.contains("supplies 5870"));assertTrue(commands.contains("fuel 6910"));assertTrue(CoopD11DQStartFlowTest.rule("coopZigguratPicked").contains("NGCAddShip ziggurat_Experimental"));
 }
}
