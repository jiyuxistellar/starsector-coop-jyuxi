package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The original mercenary decoy keeps the native passenger and pays the carrier. */
final class CoopAcademyVipMercDecoy {
    static final String KIND = "ACADEMY_VIP_MERC_DECOY";
    private static final String OPTION = "gaVIP_mercSendFake";
    private static final String CHOICE = "VIP_MERC_DECOY:";
    private static final String MERC = "$gaVIP_merc";
    private static final String DEPARTURE = "$coopAcademyVipMercDecoyReceipt";
    private static final String JOURNAL = "vipMercDecoys";

    private CoopAcademyVipMercDecoy() {}

    record Offer(CampaignFleetAPI fleet, String carrier, long version, int payment) {
        String choice() { return CHOICE + CareerBoard.hash(json(List.of(fleet.getId(), carrier, version, payment))); }
    }

    private record Deal(String id, String player, String fleet, int payment, String state) {
        Deal with(String state) { return new Deal(id, player, fleet, payment, state); }
        String wire() { return json(Map.of("id", id, "player", player, "fleet", fleet, "payment", payment, "state", state)); }
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(id + ".fee", player, KIND, OPTION, "", -1); }
        CareerTransfers.Effect credits() {
            return new CareerTransfers.Effect(id + ".credits", player, "CREDITS", "", "", payment);
        }
        static Deal from(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Deal((String) row.get("id"), (String) row.get("player"), (String) row.get("fleet"),
                    ((Number) row.get("payment")).intValue(), (String) row.get("state"));
        }
    }

    private static Map<String, String> journal(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), JOURNAL);
    }

    static boolean isChoice(String choice) { return choice.startsWith(CHOICE); }

    static boolean valid(String item, String payload, int quantity) {
        return OPTION.equals(item) && payload.isEmpty() && quantity == -1;
    }

    static Offer offer(SectorAPI sector, GADeliverVIP mission, String id, String player,
                       CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (!CoopAcademyVipSurrender.carrierCanAct(sector, mission, id, player, actor, custody)
                || journal(sector).containsKey(id) || journal(sector).size() >= 4096) return null;
        CampaignFleetAPI merc = null;
        for (var marker : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (!(marker.entity instanceof CampaignFleetAPI fleet)
                    || !CoopAcademyVipSurrender.isReadyIntercept(fleet, actor, player, MERC)) continue;
            if (merc != null && merc != fleet) return null;
            merc = fleet;
        }
        if (merc == null) return null;
        var data = Global.getFactory().createMemory();
        mission.updateInteractionData(null, Map.of(MemKeys.LOCAL, data));
        int payment = mission.getCreditsReward() / 2;
        if (payment <= 0 || payment > 100_000_000 || !Misc.getWithDGS(payment).equals(data.get("$gaVIP_mercPayment")))
            return null;
        return new Offer(merc, player, custody.version(), payment);
    }

    static boolean begin(SectorAPI sector, GADeliverVIP mission, String id, String player, String choice,
                         CampaignFleetAPI actor, ResearchCustody custody, CareerTransfers transfers) {
        var offer = offer(sector, mission, id, player, actor, custody.get(id));
        if (offer == null || !offer.choice().equals(choice) || !custody.beginDelivery(id, player)) return false;
        var deal = new Deal("vipMercDecoy." + UUID.randomUUID(), player, offer.fleet().getId(), offer.payment(), "FEE");
        journal(sector).put(id, deal.wire());
        transfers.queue(deal.fee());
        return true;
    }

    static String note(SectorAPI sector, String id, String player) {
        var deal = Deal.from(journal(sector).get(id));
        if (deal == null || !player.equals(deal.player())) return "";
        return switch (deal.state()) {
            case "FEE" -> "佣兵诱饵等待剧情点回执";
            case "DEPARTING", "REVIEW" -> "佣兵诱饵结果待核对";
            case "COMMITTED" -> "佣兵已撤离，贵宾仍需继续运输";
            default -> "";
        };
    }

    static void advance(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody,
                        CareerTransfers transfers) {
        var saved = journal(sector);
        var deal = Deal.from(saved.get(id));
        if (deal == null || "REVIEW".equals(deal.state())) return;
        if ("COMMITTED".equals(deal.state())) { transfers.queue(deal.credits()); return; }
        if ("FEE".equals(deal.state())) {
            switch (transfers.status(deal.fee().id())) {
                case "PENDING" -> { transfers.queue(deal.fee()); return; }
                case "REFUSED" -> { custody.rejectDelivery(id, deal.player()); saved.remove(id); return; }
                case "APPLIED" -> { }
                default -> { saved.put(id, deal.with("REVIEW").wire()); return; }
            }
        }
        var merc = exactMercenary(mission, deal);
        if (merc == null) { saved.put(id, deal.with("REVIEW").wire()); return; }
        var memory = merc.getMemoryWithoutUpdate();
        if (!deal.id().equals(memory.get(DEPARTURE))) {
            var entry = custody.get(id);
            if (!CoopAcademyVipDelivery.carrying(sector, mission) || entry == null || !entry.deliveryPending()
                    || !deal.player().equals(entry.holder()) || !deal.player().equals(entry.executor())
                    || !merc.isAlive() || merc.getContainingLocation() == null
                    || memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) {
                saved.put(id, deal.with("REVIEW").wire());
                return;
            }
            var bridge = CoopBattleBridge.active();
            if (merc.getBattle() != null || bridge != null && bridge.blocksPostBattleOverlap(merc)) return;
            saved.put(id, deal.with("DEPARTING").wire());
            CoopAcademyVipSurrender.prepareDeparture(merc);
            memory.set(DEPARTURE, deal.id());
        }
        custody.rejectDelivery(id, deal.player());
        saved.put(id, deal.with("COMMITTED").wire());
        transfers.queue(deal.credits());
    }

    private static CampaignFleetAPI exactMercenary(GADeliverVIP mission, Deal deal) {
        CampaignFleetAPI exact = null;
        for (var marker : mission.getData(GADeliverVIP.Stage.DELIVER_VIP).important) {
            if (!(marker.entity instanceof CampaignFleetAPI fleet) || !deal.fleet().equals(fleet.getId())) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory == null || !memory.getBoolean(MERC) || !deal.player().equals(memory.get(CoopAcademyVipAmbush.OWNER))) continue;
            if (exact != null && exact != fleet) return null;
            exact = fleet;
        }
        return exact;
    }

    static String applyFee(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet,
                           Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var stats = sector.getPlayerStats();
        if (stats == null || !stats.isPlayerStats()) return "WAIT";
        String raw = receipts.get(effect.id());
        if (raw != null) {
            var previous = CoopJson.parseObject(raw);
            if (!hash.equals(previous.get("hash"))) return "REVIEW";
            if (!"APPLYING".equals(previous.get("state"))) return (String) previous.get("state");
            return expected(stats, previous) ? finish(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
        }
        if (stats.getStoryPoints() < 1) return finish(receipts, effect.id(), hash, "REFUSED");
        if (Global.getSettings() == null) return "WAIT";
        // RC8's option key has no configured bonus. Its native fallback is zero.
        if (Float.compare(Global.getSettings().getBonusXP(OPTION), 0f) != 0)
            return finish(receipts, effect.id(), hash, "REFUSED");
        var expected = Map.<String, Object>of("hash", hash, "state", "APPLYING",
                "points", stats.getStoryPoints() - 1, "bonus", stats.getBonusXp(), "deferred", stats.getDeferredBonusXp());
        receipts.put(effect.id(), json(expected));
        stats.spendStoryPoints(1, false, null, false, 0f, "在贵宾运输任务中以诱饵骗过佣兵");
        return expected(stats, expected) ? finish(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
    }

    private static boolean expected(MutableCharacterStatsAPI stats, Map<String, Object> proof) {
        return stats.getStoryPoints() == ((Number) proof.get("points")).intValue()
                && stats.getBonusXp() == ((Number) proof.get("bonus")).longValue()
                && stats.getDeferredBonusXp() == ((Number) proof.get("deferred")).longValue();
    }

    private static String finish(Map<String, String> receipts, String id, String hash, String state) {
        receipts.put(id, json(Map.of("hash", hash, "state", state)));
        return state;
    }
}
