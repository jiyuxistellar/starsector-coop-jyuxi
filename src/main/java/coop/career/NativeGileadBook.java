package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

import java.util.Map;

/** Character-local part of the original Gilead book branch. */
final class NativeGileadBook {
    static final String KIND = "GILEAD_BOOK";
    static final String OFFER_CHOICE = "VISIT_GILEAD_WITH_COTTON_BOOK";
    static final String OFFER = "OFFER";
    static final String CONTINUE = "CONTINUE";
    private static final String RECEIVED = "$gotBookOfLuddFromCotton";
    private static final String LEFT = "$leftCottonBookInGilead";
    private static final String ATTITUDE = "$luddicAttitudePather";

    private NativeGileadBook() { }

    static boolean canOffer(SectorAPI sector) {
        var memory = sector == null ? null : sector.getPlayerMemoryWithoutUpdate();
        return canOffer(memory);
    }

    private static boolean canOffer(MemoryAPI memory) {
        return memory != null && memory.getBoolean(RECEIVED) && !memory.getBoolean(LEFT);
    }

    static boolean valid(String action, String payload, int quantity) {
        return (OFFER.equals(action) || CONTINUE.equals(action)) && payload.isEmpty() && quantity == 1;
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var memory = sector.getPlayerMemoryWithoutUpdate();
        if (memory == null) return "WAIT";
        String raw = receipts.get(effect.id());
        Map<String, Object> proof;
        if (raw == null) {
            boolean offer = OFFER.equals(effect.item());
            if (!canOffer(memory)) return finish(effect.id(), hash, offer ? "REFUSED" : "APPLIED", receipts);
            int before = memory.getInt(ATTITUDE);
            if (offer && before == Integer.MAX_VALUE) return finish(effect.id(), hash, "REVIEW", receipts);
            proof = Map.of("hash", hash, "state", "APPLYING", "before", before, "after", offer ? before + 1 : before);
            receipts.put(effect.id(), CoopNexCommandLedger.json(proof));
        } else {
            proof = CoopJson.parseObject(raw);
            if (!hash.equals(proof.get("hash"))) return "REVIEW";
            String state = (String) proof.get("state");
            if (!"APPLYING".equals(state)) return state;
        }

        int before = ((Number) proof.get("before")).intValue();
        int after = ((Number) proof.get("after")).intValue();
        if (!memory.getBoolean(RECEIVED)) return finish(effect.id(), hash, "REVIEW", receipts);
        int current = memory.getInt(ATTITUDE);
        if (!memory.getBoolean(LEFT) && current == before && after != before) memory.set(ATTITUDE, after);
        if (memory.getInt(ATTITUDE) != after) return finish(effect.id(), hash, "REVIEW", receipts);
        if (!memory.getBoolean(LEFT)) memory.set(LEFT, true);
        return finish(effect.id(), hash, memory.getBoolean(LEFT) ? "APPLIED" : "REVIEW", receipts);
    }

    private static String finish(String id, String hash, String state, Map<String, String> receipts) {
        receipts.put(id, CoopNexCommandLedger.json(Map.of("hash", hash, "state", state)));
        return state;
    }
}
