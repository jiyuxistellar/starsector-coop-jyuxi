package coop.combat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopMarketIds;

/** Station fleet engine IDs differ between machines; market IDs are shared world identities. */
public final class CoopStationFleetIdentity {
    /** A station encounter may keep the market token as its dialog target. */
    static SectorEntityToken encounterTarget(InteractionDialogAPI dialog) {
        if(dialog==null)return null;
        var target=dialog.getInteractionTarget();
        if(target instanceof CampaignFleetAPI)return target;
        var plugin=dialog.getPlugin();
        if(target!=null && target.getMarket()!=null && plugin!=null
                && (plugin.getContext() instanceof FleetEncounterContextPlugin
                    || coop.time.CoopMarketTradePolicy.nativeMarketPlugin(plugin))) {
            var station=Misc.getStationFleet(target.getMarket());
            if(station!=null)return station;
        }
        return target;
    }
    static final String PREFIX="station-market:";
    public static String id(CampaignFleetAPI fleet){
        try{if(fleet==null||!fleet.isStationMode())return "";var market=Misc.getStationMarket(fleet);return market==null?"":PREFIX+CoopMarketIds.address(market);}
        catch(RuntimeException|LinkageError ex){return "";}
    }
    static CampaignFleetAPI resolve(SectorAPI sector,String id){
        if(sector==null||id==null||!id.startsWith(PREFIX))return null;
        try{var market=CoopMarketIds.market(sector,id.substring(PREFIX.length()));return market==null?null:Misc.getStationFleet(market);}
        catch(RuntimeException|LinkageError ex){return null;}
    }
}
