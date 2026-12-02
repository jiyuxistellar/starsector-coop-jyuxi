package coop.campaign;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.*;
import com.fs.starfarer.api.util.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.awt.Color;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static coop.campaign.CoopD11ASBountyTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DQStartFlowTest {
 static final List<String> IDS=List.of("coop_perf_ziggurat_ready","coop_perf_falcon_ready","coop_perf_colossus3_ready","coop_perf_prometheus_ready","coop_perf_eagle_ready","coop_perf_dominator_assault_ready","coop_perf_atlas_ready","coop_perf_dominator_support_ready","coop_perf_executor_ready","coop_perf_eagle_ready","coop_perf_eagle_ready","coop_perf_dominator_xiv_ready","coop_perf_onslaught_ready","coop_perf_legion_ready","coop_perf_astral_ready");
 static String rule(String id)throws Exception{var method=CoopRulesFileTest.class.getDeclaredMethod("rows");method.setAccessible(true);var rows=(List<List<String>>)method.invoke(null);return rows.stream().filter(r->r.get(0).equals(id)).findFirst().orElseThrow().get(3);}
 @Test void originalCharacterPointGrantAndDoneFlowAreByteForBytePreserved()throws Exception{
  assertEquals(Files.readString(Path.of("src/test/resources/coop/d11dq/ngc-difficulty-0252.txt")),rule("ngcDifficulty"));
  assertTrue(rule("coopBattlePerformancePicked").endsWith("FireAll NGCDifficultyOptions\nCoopPerformanceResources"));
  assertFalse(rule("coopBattlePerformancePicked").contains("NGCAddCharacterPoints"));
 }
 @TestFactory Collection<DynamicTest> everySelectedLoadoutIsArmedAndUsesAnUndamagedHull(){var tests=new ArrayList<DynamicTest>();for(String id:IDS)tests.add(DynamicTest.dynamicTest(id,()->{
  var j=new JSONObject(Files.readString(Path.of("src/test/resources/coop/d11dr",id+".variant")));assertEquals(id,j.getString("variantId"));assertFalse(j.getString("hullId").endsWith("_default_D"));int weapons=0;var groups=j.getJSONArray("weaponGroups");for(int i=0;i<groups.length();i++)weapons+=groups.getJSONObject(i).getJSONObject("weapons").length();assertTrue(weapons>0);
  String[] dmods=Files.readString(Path.of("src/test/resources/coop/d11dq/dmod-ids.txt")).split("\\R");for(String field:List.of("hullMods","permaMods","sMods")){var mods=j.optJSONArray(field);if(mods!=null)for(int i=0;i<mods.length();i++)assertFalse(Arrays.asList(dmods).contains(mods.getString(i)));}
 }));return tests;}
 @Test void noSnapshotVariantsRemainToBeLoaded()throws Exception{try(var files=Files.list(Path.of("data/variants"))){assertTrue(files.noneMatch(p->p.getFileName().toString().startsWith("coop_perf_snapshot_")));}}
 @Test void nativeStartCommandsReachCharacterPointGrantAndDoneWithoutExtraSkillWrites()throws Exception{
  var before=Global.getSettings();var roster=new ArrayList<String>();var points=new AtomicInteger();var done=new AtomicBoolean();var calls=new ArrayList<String>();var credit=new MutableValue(0);var commodities=new HashMap<String,Float>();
  var stats=api(MutableCharacterStatsAPI.class,(m,a)->{if(m.equals("addPoints")){points.addAndGet((int)a[0]);calls.add("points");}else if(m.equals("setSkillLevel"))throw new AssertionError("start must not edit character skills");return null;});
  var person=api(PersonAPI.class,(m,a)->m.equals("getStats")?stats:null);
  var cargo=api(CargoAPI.class,(m,a)->{if(m.equals("getCredits"))return credit;if(m.equals("addItems"))commodities.merge((String)a[1],(float)a[2],Float::sum);return null;});
  var coords=new org.lwjgl.util.vector.Vector2f();var custom=new HashMap<String,Object>();var scripts=new ArrayList<com.fs.starfarer.api.Script>();
  var data=api(CharacterCreationData.class,(m,a)->{switch(m){case "getCustomData"->{return custom;}case "addScript"->scripts.add((com.fs.starfarer.api.Script)a[0]);case "addStartingFleetMember"->roster.add((String)a[0]);case "getStartingCoordinates"->{return coords;}case "getPerson"->{return person;}case "getStartingCargo"->{return cargo;}case "setDone"->{done.set((boolean)a[0]);calls.add("done");}}return null;});
  var memory=api(MemoryAPI.class,(m,a)->m.equals("get")&&a[0].equals("$characterData")?data:null);var memories=Map.of("local",memory);
  var text=api(TextPanelAPI.class,(m,a)->null);var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getTextPanel")?text:null);
  Global.setSettings(api(SettingsAPI.class,(m,a)->{if(m.equals("getColor"))return Color.WHITE;if(m.equals("getVariant")){String id=(String)a[0];assertTrue(IDS.contains(id));var spec=api(ShipHullSpecAPI.class,(n,b)->switch(n){case "getHullNameWithDashClass","getDesignation"->id;default->null;});return api(ShipVariantAPI.class,(n,b)->n.equals("getHullSpec")?spec:null);}if(m.equals("getCommoditySpec"))return api(com.fs.starfarer.api.campaign.econ.CommoditySpecAPI.class,(n,b)->n.equals("getName")?(String)a[0]:null);return null;}));
  try{
   for(String line:rule("coopBattlePerformancePicked").split("\\R")){
    if(line.startsWith("FireAll ")){assertEquals(0,points.get());for(String nested:rule("ngcDifficulty").split("\\R"))if(!nested.startsWith("$"))runNative(nested,dialog,memories);}else runNative(line,dialog,memories);
   }
   assertEquals(IDS,roster);assertEquals(2,scripts.size());assertTrue(scripts.get(0).getClass().getName().contains("NGCAddStandardStartingScript$2"));assertTrue(scripts.get(1).getClass().getName().contains("CoopPerformanceStartResources"));
   assertEquals(1,points.get());assertTrue(done.get());assertEquals(List.of("points","done"),calls);assertEquals(10000000f,credit.get());assertEquals(Map.of("crew",7190f,"supplies",5870f,"fuel",6910f),commodities);
  }finally{Global.setSettings(before);}
 }
 @Test void originalEightShipLogisticsStillHasTheSameNativeCapacityEffects(){
  var previous=Global.getSettings();Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getInt")?2:null));
  try{float cargoTotal=3270,fuelTotal=4460;
  for(var entry:List.of(new Object[]{2000f,400f,ShipAPI.HullSize.CAPITAL_SHIP,true,false},new Object[]{200f,3000f,ShipAPI.HullSize.CAPITAL_SHIP,true,true},new Object[]{300f,60f,ShipAPI.HullSize.CRUISER,true,false})){
   float cargo=(float)entry[0],fuel=(float)entry[1];var cargoMod=new StatBonus();var fuelMod=new StatBonus();var upkeep=new MutableStat(1);
   var hull=api(ShipHullSpecAPI.class,(m,a)->m.equals("getCargo")?cargo:m.equals("getFuel")?fuel:null);
   var variant=api(ShipVariantAPI.class,(m,a)->m.equals("getHullSpec")?hull:m.equals("getSMods")?Set.of():null);
   var stats=api(MutableShipStatsAPI.class,(m,a)->switch(m){case "getVariant"->variant;case "getCargoMod"->cargoMod;case "getFuelMod"->fuelMod;case "getSuppliesPerMonth"->upkeep;default->null;});
   new com.fs.starfarer.api.impl.hullmods.ExpandedCargoHolds(){@Override public boolean isSMod(MutableShipStatsAPI ignored){return false;}}.applyEffectsBeforeShipCreation((ShipAPI.HullSize)entry[2],stats,"cargo");
   if((boolean)entry[4])new com.fs.starfarer.api.impl.hullmods.AuxiliaryFuelTanks(){@Override public boolean isSMod(MutableShipStatsAPI ignored){return false;}}.applyEffectsBeforeShipCreation((ShipAPI.HullSize)entry[2],stats,"fuel");
   cargoTotal+=cargoMod.computeEffective(cargo)-cargo;fuelTotal+=fuelMod.computeEffective(fuel)-fuel;
  }
  assertEquals(4170,cargoTotal,.1);assertEquals(5360,fuelTotal,.1);assertTrue(cargoTotal>=4147);assertTrue(fuelTotal>=5025);
  }finally{Global.setSettings(previous);}
 }
 @TestFactory Collection<DynamicTest> logisticsDoesNotCutNativeWeaponsOrFlux(){var tests=new ArrayList<DynamicTest>();
  var map=Map.of("coop_perf_colossus3_ready","colossus3_Pirate","coop_perf_prometheus_ready","prometheus_Super","coop_perf_atlas_ready","atlas_Standard");
  map.forEach((id,original)->tests.add(DynamicTest.dynamicTest(id,()->{
   var actual=new JSONObject(Files.readString(Path.of("data/variants",id+".variant")));var nativeProfile=new JSONObject(Files.readString(Path.of("src/test/resources/coop/d11dq",original+".variant")));
   assertEquals(nativeProfile.getJSONArray("weaponGroups").toString(),actual.getJSONArray("weaponGroups").toString());assertEquals(nativeProfile.getInt("fluxVents"),actual.getInt("fluxVents"));assertEquals(nativeProfile.getInt("fluxCapacitors"),actual.getInt("fluxCapacitors"));
   assertTrue(actual.getJSONArray("permaMods").toString().contains("expanded_cargo_holds"));if(id.contains("prometheus"))assertTrue(actual.getJSONArray("permaMods").toString().contains("auxiliary_fuel_tanks"));
  })));return tests;
 }
 static void runNative(String line,InteractionDialogAPI dialog,Map<String,MemoryAPI> memories)throws Exception{
  var fields=line.split(" +");var plugin=(BaseCommandPlugin)Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd."+fields[0]).getConstructor().newInstance();
  var args=new ArrayList<Misc.Token>();for(int i=1;i<fields.length;i++)args.add(new Misc.Token(fields[i],Misc.TokenType.LITERAL));assertTrue(plugin.execute("test",dialog,args,memories),line);
 }
}
