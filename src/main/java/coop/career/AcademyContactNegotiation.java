package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import java.lang.invoke.VarHandle;

/** Original quotes, story-point outcomes and payment receipts at Academy contacts. */
final class AcademyContactNegotiation {
    static final String PIRATE_PURCHASE_BLUFF = "gaBA_bluffPirate";
    static final String PATHER_BLUFF = "gaBA_bluffPather";
    static final String PIRATE_RANSOM_BLUFF = "gaRR_bluffPirate";
    static final String CHURCH_NEGOTIATION = "gaRR_negotiateChurch";
    private static final VarHandle PURCHASE_OPENING = NativeIndependentStory.field(GABuyArtifact.class, "costHigh", int.class);
    private static final VarHandle RANSOM_OPENING = NativeIndependentStory.field(GARansomResearcher.class, "costHigh", int.class);

    private AcademyContactNegotiation() {}

    static int openingPrice(BaseHubMission mission) {
        var quote = mission instanceof GABuyArtifact ? PURCHASE_OPENING : RANSOM_OPENING;
        return quote == null ? 0 : (int) quote.get(mission);
    }

    static boolean storyOption(String option) {
        return PIRATE_PURCHASE_BLUFF.equals(option) || PATHER_BLUFF.equals(option)
                || PIRATE_RANSOM_BLUFF.equals(option) || CHURCH_NEGOTIATION.equals(option);
    }

    static String storyFor(Object variation) {
        if (variation instanceof GABuyArtifact.Variation purchase)
            return purchase == GABuyArtifact.Variation.PIRATE ? PIRATE_PURCHASE_BLUFF : PATHER_BLUFF;
        return variation == GARansomResearcher.Variation.PIRATE ? PIRATE_RANSOM_BLUFF : CHURCH_NEGOTIATION;
    }

    static boolean atSeller(SectorAPI sector, String marketId) {
        var dock = CoopAcademyVipDelivery.localDock(sector);
        return dock != null && marketId.equals(dock.market());
    }

    static String receiptKey(BaseHubMission mission) {
        return "$coop_" + AcademyAdvances.family(mission) + "_purchaseReceipt";
    }

    static boolean started(SectorAPI sector, BaseHubMission mission, String receipt) {
        var memory = sector.getMemoryWithoutUpdate();
        String prefix = "$" + AcademyAdvances.family(mission);
        return memory.get(prefix + "_ref") == mission && receipt.equals(memory.get(receiptKey(mission)))
                && memory.getBoolean(prefix + "_needToReturn");
    }

    static void protectFromPathers(SectorEntityToken seller) {
        if (seller == null || seller.getContainingLocation() == null) return;
        for (var fleet : Misc.findNearbyFleets(seller, 10_000f,
                candidate -> candidate.getFaction() != null && Factions.LUDDIC_PATH.equals(candidate.getFaction().getId())))
            Misc.setFlagWithReason(fleet.getMemoryWithoutUpdate(), MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "gaBA", true, 7f);
    }
}
