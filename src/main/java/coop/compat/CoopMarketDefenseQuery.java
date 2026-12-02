package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;

/** Reuse the game's live station/patrol selection without initializing a FleetEncounterContext. */
final class CoopMarketDefenseQuery extends MarketCMD {
    static CampaignFleetAPI target(SectorEntityToken marketEntity) {
        if(marketEntity==null||marketEntity.getMarket()==null)return null;
        var query=new CoopMarketDefenseQuery();
        query.entity=marketEntity;query.market=marketEntity.getMarket();
        return query.getInteractionTargetForFIDPI();
    }
}
