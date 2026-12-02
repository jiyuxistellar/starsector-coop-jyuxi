package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;

/** Exact asset proof and the fleet-only part of the stock successful Kanta bluff. */
final class NativeKantaDeparture {
    private static final String REASON = "gaVIP";
    private static final int SUPPLIES = 50;
    private static final int FUEL = 100;
    private static final float CONTACT_REP = 0.30f;

    private NativeKantaDeparture() { }

    record Award(CargoAPI cargo, PersonAPI contact, float supplies, float fuel, float credits, float reputation) {
        boolean verified(CampaignFleetAPI target) {
            return target.getCommander() == contact && target.getActivePerson() == contact
                    && supplies == cargo.getCommodityQuantity(Commodities.SUPPLIES)
                    && fuel == cargo.getCommodityQuantity(Commodities.FUEL) && credits == cargo.getCredits().get()
                    && Math.abs(contact.getRelToPlayer().getRel() - reputation) < 0.0001f && departing(target);
        }
    }

    static Award expected(SectorAPI sector, CampaignFleetAPI target) {
        var player = sector.getPlayerFleet();
        var cargo = player == null ? null : player.getCargo();
        var contact = target.getCommander();
        if (cargo == null || cargo.getCredits() == null || contact == null || contact.getRelToPlayer() == null) return null;
        float supplies = cargo.getCommodityQuantity(Commodities.SUPPLIES);
        float fuel = cargo.getCommodityQuantity(Commodities.FUEL);
        float credits = cargo.getCredits().get();
        float reputation = contact.getRelToPlayer().getRel();
        float suppliesAfter = supplies + SUPPLIES;
        float fuelAfter = fuel + FUEL;
        if (!Float.isFinite(credits) || !Float.isFinite(reputation) || departing(target)
                || !Float.isFinite(supplies) || !Float.isFinite(fuel)
                || !Float.isFinite(suppliesAfter) || !Float.isFinite(fuelAfter)
                || Math.round((double) suppliesAfter) - Math.round((double) supplies) != SUPPLIES
                || Math.round((double) fuelAfter) - Math.round((double) fuel) != FUEL) return null;
        return new Award(cargo, contact, suppliesAfter, fuelAfter, credits,
                Math.min(RepLevel.COOPERATIVE.getMax(), reputation + CONTACT_REP));
    }

    static boolean departing(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        var assignment = fleet.getCurrentAssignment();
        return memory != null && memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)
                && Misc.flagHasReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, REASON)
                && assignment != null && assignment.getAssignment() != FleetAssignment.INTERCEPT;
    }

    static void sendHome(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, REASON, false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, REASON, false, -1f);
        Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, REASON, true, -1f);
        var ai = fleet.getAI();
        if (ai != null) ai.setActionTextOverride(null);
        if (ai instanceof ModularFleetAIAPI modular) modular.getTacticalModule().forceTargetReEval();
        Misc.giveStandardReturnToSourceAssignments(fleet, true);
    }
}
