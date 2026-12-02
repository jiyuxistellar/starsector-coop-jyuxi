package coop.campaign;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
/** Permanent, test-start-only profile marker. Does not alter native global hull specifications. */
public final class CoopPerformanceSuppliesHullMod extends BaseHullMod {
 public static final String ID="coop_test_supplies_01";
 public static final float MONTHLY_SUPPLIES=.1f;
 static void maintain(MutableShipStatsAPI stats){
  if(stats==null)return;var upkeep=stats.getSuppliesPerMonth();if(upkeep==null)return;
  if(Math.abs(upkeep.getModifiedValue()-MONTHLY_SUPPLIES)<.000001f)return;
  upkeep.unmodify(ID);float nativeValue=upkeep.getModifiedValue();
  // Preserve all skill/logistics modifiers and all separate repair/deployment statistics.
  if(Float.isFinite(nativeValue)&&nativeValue>0)upkeep.modifyMult(ID,MONTHLY_SUPPLIES/nativeValue);
 }
 @Override public void applyEffectsBeforeShipCreation(ShipAPI.HullSize size,MutableShipStatsAPI stats,String id){maintain(stats);}
 @Override public void applyEffectsAfterShipCreation(ShipAPI ship,String id){if(ship!=null)maintain(ship.getMutableStats());}
 @Override public void advanceInCampaign(FleetMemberAPI member,float amount){if(member!=null)maintain(member.getStats());}
}
