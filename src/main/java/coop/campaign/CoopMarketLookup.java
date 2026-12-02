package coop.campaign;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
/** Abandoned stations have real storage markets without participating in the economy. */
public final class CoopMarketLookup {
 private CoopMarketLookup(){}
 public static MarketAPI find(SectorAPI sector,String id){
  if(sector==null||id==null||id.isBlank())return null;
  if(sector.getEconomy()!=null){var market=sector.getEconomy().getMarket(id);if(market!=null)return market;}
  var ui=sector.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
  var target=dialog==null?null:dialog.getInteractionTarget();
  if(target!=null&&target.getMarket()!=null&&id.equals(target.getMarket().getId()))return target.getMarket();
  var locations=sector.getAllLocations();if(locations!=null)for(var location:locations){if(location==null||location.getAllEntities()==null)continue;
   for(var entity:location.getAllEntities())if(entity!=null&&entity.getMarket()!=null&&id.equals(entity.getMarket().getId()))return entity.getMarket();}
  return null;
 }
}
