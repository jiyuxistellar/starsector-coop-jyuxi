package coop.combat;

import com.fs.starfarer.api.campaign.*;

/** Relocates only the consenting local player; NPCs, stations and market ownership stay untouched. */
final class CoopRemoteBattleStaging {
    private CoopRemoteBattleStaging() { }
    static CoopBattleReturnAnchor stage(SectorAPI sector,CampaignFleetAPI player,CampaignFleetAPI target,
                                        boolean acceptedInvitation) {
        if(!acceptedInvitation)throw new IllegalStateException("explicit invitation acceptance required");
        String blocked = CoopBattleBridge.engagementContextBlockReason(sector, player, target, true);
        if (!blocked.isEmpty()) throw new IllegalStateException(blocked);
        var destination=coop.campaign.CoopExplorationDefenders.location(sector,target);
        var to=coop.campaign.CoopExplorationDefenders.position(sector,target);
        if(to==null||!Float.isFinite(to.x)||!Float.isFinite(to.y))
            throw new IllegalStateException("remote encounter position unavailable");
        var anchor=CoopBattleReturnAnchor.capture(sector);
        try {
            if(player.getContainingLocation()!=destination){
                player.getContainingLocation().removeEntity(player);
                destination.addEntity(player);
            }
            sector.setCurrentLocation(destination);
            // Campaign entry staging only; tactical ship spawn coordinates are resolved separately.
            player.getLocation().set(to.x+200f,to.y);
            return anchor;
        } catch(RuntimeException|LinkageError ex){anchor.restore();throw ex;}
    }
}
