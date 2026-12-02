package coop.newgame;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.characters.CharacterCreationData;
/** Register after FireAll NGCDifficultyOptions: native standard-start autofill must run first. */
public final class CoopPerformanceStartResources {
 private static final String KEY="coop.performanceResourcesScript";
 private CoopPerformanceStartResources(){}
 public static void register(CharacterCreationData data){
  if(data==null||Boolean.TRUE.equals(data.getCustomData().get(KEY)))return;
  data.getCustomData().put(KEY,true);
  data.addScript(()->{
   var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
   if(fleet==null||fleet.getFleetData()==null)return;
   var members=fleet.getFleetData().getMembersListCopy();
   if(members==null||members.isEmpty()||members.stream().anyMatch(m->m==null||m.getVariant()==null||m.getVariant().getHullVariantId()==null||!m.getVariant().getHullVariantId().startsWith("coop_perf_")))return;
   apply(fleet.getCargo());
  });
 }
 static void apply(CargoAPI cargo){
  if(cargo==null)return;
  set(cargo,"fuel",6910);set(cargo,"crew",7190);set(cargo,"supplies",5870);
  coop.util.CoopLog.info(CoopPerformanceStartResources.class,"Coop performance start final resources fuel="+cargo.getFuel()+" crew="+cargo.getCrew()+" supplies="+cargo.getSupplies());
 }
 private static void set(CargoAPI c,String id,float amount){float old=c.getCommodityQuantity(id);if(old>amount)c.removeCommodity(id,old-amount);else if(old<amount)c.addCommodity(id,amount-old);}
}
