package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TTCRMercenariesBribedFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TriTachyonCommerceRaiding;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction.FGRaidType;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI.GenericRaidParams;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryAttack;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryReversedAttack;
import com.fs.starfarer.api.util.Misc;

import java.util.List;
import java.util.Random;

/** Builds the stock retargeted raid from the command fleet's position in the authoritative sector. */
final class TactistarRedirect {
    private TactistarRedirect() { }

    static void apply(TTMercenaryAttack attack, CampaignFleetAPI command, StarSystemAPI target, String receipt) {
        if (attack != TTMercenaryAttack.get() || TTMercenaryReversedAttack.get() != null || !attack.getFleets().contains(command)) return;
        var markets = Misc.getMarketsInLocation(target, Factions.TRITACHYON);
        if (markets.isEmpty() || Global.getFactory() == null || command.getContainingLocation() == null) return;
        var random = new Random(receipt.hashCode());
        var params = new GenericRaidParams(random, false);
        var origin = command.getContainingLocation().createToken(command.getLocation());
        var source = Global.getFactory().createMarket("fake", "an independent world", 5);
        source.setFactionId(Factions.INDEPENDENT);
        source.setPrimaryEntity(origin);
        origin.setMarket(source);
        params.source = source;
        params.factionId = Factions.INDEPENDENT;
        params.prepDays = 0;
        params.payloadDays = 27f + 7f * random.nextFloat();
        params.raidParams.where = target;
        params.raidParams.type = FGRaidType.SEQUENTIAL;
        params.raidParams.allowNonHostileTargets = true;
        for (var market : markets) {
            params.raidParams.allowedTargets.add(market);
            for (var industry : market.getIndustries())
                if (!industry.getSpec().hasTag(Industries.TAG_UNRAIDABLE)) params.raidParams.disrupt.add(industry.getId());
        }
        params.raidParams.raidsPerColony = params.raidParams.disrupt.isEmpty() ? 2 : Math.min(params.raidParams.disrupt.size(), 4);

        var redirect = new TTMercenaryReversedAttack(params);
        List<CampaignFleetAPI> fleets = List.copyOf(attack.getFleets());
        redirect.setSpawnedFleets(true);
        redirect.setDoIncrementalSpawn(false);
        redirect.getFleets().addAll(fleets);
        redirect.setTotalFPSpawned(attack.getTotalFPSpawned());
        redirect.setApproximateNumberOfFleets(attack.getApproximateNumberOfFleets());
        redirect.getRoute().setExtra(attack.getRoute().getExtra());
        redirect.removeAction(GenericRaidFGI.RETURN_ACTION);
        attack.finish(false);
        attack.getFleets().clear();
        attack.endImmediately();
        for (var fleet : fleets) {
            var memory = fleet.getMemoryWithoutUpdate();
            fleet.clearAssignments();
            memory.unset(Misc.FLEET_RETURNING_TO_DESPAWN);
            memory.set(TTMercenaryReversedAttack.TTMAR_FLEET, true);
            if (fleet == command) memory.set(TTMercenaryReversedAttack.TTMAR_COMMAND, true);
            memory.unset(TTMercenaryAttack.TTMA_COMMAND);
            memory.unset(TTMercenaryAttack.TTMA_FLEET);
            Misc.makeNonHostileToFaction(fleet, Factions.DIKTAT, false, -1);
            Misc.makeNonHostileToFaction(fleet, Factions.TRITACHYON, false, -1);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "TTMA", false, -1);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "TTMAR", true, -1);
        }
        redirect.setImportant(true);
        Global.getSector().getIntelManager().addIntel(redirect, false);
        TriTachyonCommerceRaiding.addFactorCreateIfNecessary(new TTCRMercenariesBribedFactor(), null);
    }
}
