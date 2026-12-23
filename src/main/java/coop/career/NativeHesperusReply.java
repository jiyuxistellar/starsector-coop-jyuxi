package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import coop.net.CoopJson;

import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Personal attitude changes from the original Hesperus initiate conversation. */
enum NativeHesperusReply {
    AGNOSTIC("$luddicAttitudeAgnostic", "潜入并告诉新兵，我来寻求答案"),
    FAITHFUL("$luddicAttitudeFaithful", "潜入并告诉新兵，我是朝圣者"),
    ATHEISTIC("$luddicAttitudeAtheistic", "潜入并告诉新兵，我只是来看圣地"),
    CYNICAL("$luddicAttitudeCynical", "潜入并揶揄新兵（须已有愤世态度）", 1),
    PATHER("$luddicAttitudePather", "潜入并谈论科顿（须已有左径态度）", 1),
    PATHER_APPROVE("$luddicAttitudePather", "潜入并认同科顿（须已有左径态度）", 2),
    PATHER_REJECT("$luddicAttitudePather", "潜入并拒绝追随科顿（须已有左径态度）", 0);

    static final String KIND = "LPP_HESPERUS_REPLY";
    static final String BRIBE = "HESPERUS_BAR_BRIBE";
    private static final String PAID_PREFIX = "HESPERUS_AFTER_BRIBE:";
    private static final String PREFIX = "HESPERUS_SNEAK:";

    private final String flag;
    final String label;
    private final int change;
    private final int required;

    NativeHesperusReply(String flag, String label) {
        this(flag, label, 1, 0);
    }

    NativeHesperusReply(String flag, String label, int change) {
        this(flag, label, change, 1);
    }

    NativeHesperusReply(String flag, String label, int change, int required) {
        this.flag = flag;
        this.label = label;
        this.change = change;
        this.required = required;
    }

    String choice() {
        return PREFIX + name();
    }

    static NativeHesperusReply forChoice(String option) {
        for (var reply : values()) if (reply.choice().equals(option)) return reply;
        return null;
    }

    String paidChoice() { return PAID_PREFIX + name(); }

    static NativeHesperusReply forPaidChoice(String option) {
        for (var reply : values()) if (reply.paidChoice().equals(option)) return reply;
        return null;
    }

    static boolean valid(String option, String payload, int quantity) {
        return quantity == 1 && payload.isEmpty() && (BRIBE.equals(option) || forChoice(option) != null);
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet()) return "WAIT";
        var memory = sector.getPlayerMemoryWithoutUpdate();
        if (memory == null) return "WAIT";
        var reply = forChoice(effect.item());
        String flag = BRIBE.equals(effect.item()) ? "$luddicAttitudeCynical" : reply == null ? null : reply.flag;
        if (flag == null) return "REFUSED";

        String raw = receipts.get(effect.id());
        if (raw != null) {
            var saved = CoopJson.parseObject(raw);
            if (!hash.equals(saved.get("hash"))) return "REVIEW";
            if (!"APPLYING".equals(saved.get("state"))) return (String) saved.get("state");
            int after = ((Number) saved.get("after")).intValue();
            return memory.getInt(flag) == after ? finish(receipts, effect.id(), hash) : "REVIEW";
        }

        if (BRIBE.equals(effect.item())) {
            var dock = CoopAcademyVipDelivery.localDock(sector);
            if (dock == null || !NativePilgrimVisits.Shrine.HESPERUS.site.equals(dock.market())) {
                receipts.put(effect.id(), json(Map.of("hash", hash, "state", "REFUSED")));
                return "REFUSED";
            }
        } else if (fleet.getBattle() != null || !fleet.isAlive() || fleet.isDespawning()) {
            return "WAIT";
        }

        int before = memory.getInt(flag);
        int adjustment = reply == null ? 1 : reply.change;
        if ((reply != null && reply.required > 0 && before < reply.required) || before > Integer.MAX_VALUE - adjustment) {
            receipts.put(effect.id(), json(Map.of("hash", hash, "state", "REFUSED")));
            return "REFUSED";
        }
        int after = before + adjustment;
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING", "after", after)));
        memory.set(flag, after);
        return memory.getInt(flag) == after ? finish(receipts, effect.id(), hash) : "REVIEW";
    }

    private static String finish(Map<String, String> receipts, String id, String hash) {
        receipts.put(id, json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}
