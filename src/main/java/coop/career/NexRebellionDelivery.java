package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import exerelin.campaign.intel.missions.SupplyRebellion;
import exerelin.campaign.intel.rebellion.RebellionIntel;

import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keeps the original rebellion and post-delivery balances available if native completion is interrupted. */
final class NexRebellionDelivery {
    private static final String PREFIX = "$coop_nexRebellionDelivery_v1_";
    private static final VarHandle BALANCE = NexMissionSite.field(RebellionIntel.class, "rebelTradePointsForStrength", float.class);
    private static final VarHandle TRADE = NexMissionSite.field(RebellionIntel.class, "rebelTradePoints", float.class);
    private static final VarHandle TRADE_GOVERNMENT = NexMissionSite.field(RebellionIntel.class, "rebelTradePointsWithCurrentGovt", float.class);

    private NexRebellionDelivery() {}

    static boolean prepare(SectorAPI sector, SupplyRebellion mission, String transaction, Map<String,Integer> costs) {
        if (!(NexMissionSite.REBEL_MARKET.get(mission) instanceof MarketAPI market)
                || !(NexMissionSite.DELIVERY.get(mission) instanceof PersonAPI contact)
                || contact.getFaction() == null || market.getFaction() == null) return false;
        var receipt = new LinkedHashMap<String,Object>();
        receipt.put("mission", mission);
        receipt.put("market", market);
        receipt.put("contact", contact);
        receipt.put("government", market.getFaction());
        receipt.put("faction", contact.getFaction());
        receipt.put("costs", new LinkedHashMap<>(costs));
        var rebellion = RebellionIntel.getOngoingEvent(market);
        if (rebellion != null) {
            var before = read(rebellion);
            receipt.put("rebellion", rebellion);
            receipt.put("before", before);
            receipt.put("after", afterDelivery(before, market, costs));
        }
        sector.getMemoryWithoutUpdate().set(PREFIX + transaction, receipt);
        return true;
    }

    @SuppressWarnings("unchecked")
    static boolean resume(SectorAPI sector, SupplyRebellion mission, String transaction) {
        if (mission.getCurrentStage() != SupplyRebellion.Stage.TALK_TO_PERSON
                || !(sector.getMemoryWithoutUpdate().get(PREFIX + transaction) instanceof Map<?,?> saved)
                || saved.get("mission") != mission) return false;
        if (Boolean.TRUE.equals(saved.get("applied"))) return true;
        if (!(saved.get("market") instanceof MarketAPI market) || !(saved.get("contact") instanceof PersonAPI contact)
                || NexMissionSite.REBEL_MARKET.get(mission) != market || NexMissionSite.DELIVERY.get(mission) != contact
                || !NexMissionSite.current(market, sector) || saved.get("government") != market.getFaction()
                || saved.get("faction") != contact.getFaction() || contact.getMarket() != market
                || !market.getPeopleCopy().contains(contact)
                || !saved.get("costs").equals(NexMissionSite.materials(mission))) return false;

        var receipt = (Map<String,Object>) saved;
        var rebellion = (RebellionIntel) receipt.get("rebellion");
        var current = RebellionIntel.getOngoingEvent(market);
        boolean taxes = taxes(contact.getFaction().getId());
        if (Boolean.TRUE.equals(receipt.get("attempted"))) {
            // A persisted attempt with no exact postcondition remains available for review.
            return !taxes && current != null && current == rebellion && read(current).equals(receipt.get("after"));
        }
        if (current != rebellion || rebellion != null && !read(rebellion).equals(receipt.get("before"))) return false;

        receipt.put("attempted", true);
        try {
            mission.applyRebellionEffects();
            receipt.put("applied", true);
            return true;
        } catch (RuntimeException original) {
            if (!taxes) {
                // This read is still in the same campaign callback. No other campaign event has advanced.
                current = RebellionIntel.getOngoingEvent(market);
                boolean applied = current != null && (rebellion == null
                        ? current.getRebelFaction() == contact.getFaction()
                        : current == rebellion && read(current).equals(receipt.get("after")));
                if (applied) {
                    receipt.put("applied", true);
                } else if (current == rebellion && (current == null || read(current).equals(receipt.get("before")))) {
                    receipt.remove("attempted");
                }
            }
            throw original;
        }
    }

    private static List<Float> read(RebellionIntel rebellion) {
        return List.of((float) BALANCE.get(rebellion), rebellion.getRebelStrength(),
                (float) TRADE.get(rebellion), (float) TRADE_GOVERNMENT.get(rebellion));
    }

    private static List<Float> afterDelivery(List<Float> before, MarketAPI market, Map<String,Integer> costs) {
        // SupplyRebellion applies a 1.5 multiplier, then RebellionIntel doubles aid to the rebels.
        float marines = costs.get(Commodities.MARINES) * RebellionIntel.VALUE_MARINES;
        float weapons = costs.get(Commodities.HAND_WEAPONS) * RebellionIntel.VALUE_WEAPONS;
        float supplies = costs.get(Commodities.SUPPLIES) * RebellionIntel.VALUE_SUPPLIES;
        float points = (marines + weapons + supplies) * 1.5f * 2f;
        float balance = before.get(0) + points;
        float strength = RebellionIntel.ALLOW_NEGATIVE_REBEL_TRADE ? points : Math.max(0f, Math.min(balance, points));
        float trade = !market.isPlayerOwned() && !market.getFaction().isPlayerFaction() ? points : 0f;
        return List.of(balance, Math.max(0f, before.get(1) + strength),
                Math.max(0f, before.get(2) + trade), Math.max(0f, before.get(3) + trade));
    }

    private static boolean taxes(String faction) {
        return (Factions.HEGEMONY.equals(faction) || "ironshell".equals(faction))
                && Global.getSettings().getModManager().isModEnabled("timid_xiv");
    }

    static void clear(SectorAPI sector, String transaction) {
        sector.getMemoryWithoutUpdate().unset(PREFIX + transaction);
    }
}
