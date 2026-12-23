package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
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
        CareerTransfers.Effect refund() { return NativeStoryPointReceipt.refund(fee()); }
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

    static boolean valid(String id, String item, String payload, int quantity) {
        if (!OPTION.equals(item) || !payload.isEmpty()) return false;
        String fee = "vipMercDecoy\\.[a-f0-9-]{36}\\.fee";
        return quantity == -1 && id.matches(fee) || quantity == 1 && id.matches(fee + "\\.refund");
    }

    static Offer offer(SectorAPI sector, GADeliverVIP mission, String id, String player,
                       CampaignFleetAPI actor, ResearchCustody.Entry custody) {
        if (!CoopAcademyVipSurrender.carrierCanAct(sector, mission, id, player, actor, custody)
                || journal(sector).containsKey(id)) return null;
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
            case "DEPARTING", "DEPARTURE_REVIEW", "REVIEW" -> "佣兵诱饵结果待核对";
            case "REFUND" -> "佣兵诱饵未执行，等待本人剧情点退款";
            case "COMMITTED" -> "佣兵已撤离，贵宾仍需继续运输";
            default -> "";
        };
    }

    static void advance(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody,
                        CareerTransfers transfers) {
        var saved = journal(sector);
        var deal = Deal.from(saved.get(id));
        if (deal == null || List.of("REVIEW", "DEPARTURE_REVIEW").contains(deal.state())) return;
        if ("COMMITTED".equals(deal.state())) { transfers.queue(deal.credits()); return; }
        if ("REFUND".equals(deal.state())) {
            transfers.queue(deal.refund());
            if ("APPLIED".equals(transfers.status(deal.refund().id()))) {
                custody.rejectDelivery(id, deal.player());
                saved.remove(id);
            }
            return;
        }
        if ("FEE".equals(deal.state())) {
            switch (transfers.status(deal.fee().id())) {
                case "PENDING" -> { transfers.queue(deal.fee()); return; }
                case "REFUSED" -> { custody.rejectDelivery(id, deal.player()); saved.remove(id); return; }
                case "APPLIED" -> { }
                default -> { saved.put(id, deal.with("REVIEW").wire()); return; }
            }
        }
        var merc = exactMercenary(mission, deal);
        if (merc == null) { stopBeforeSettlement(saved, id, deal, transfers); return; }
        var memory = merc.getMemoryWithoutUpdate();
        if (!deal.id().equals(memory.get(DEPARTURE)) && deal.id().equals(memory.get(DEPARTURE + "Intent"))
                && memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) memory.set(DEPARTURE, deal.id());
        if (!deal.id().equals(memory.get(DEPARTURE))) {
            var entry = custody.get(id);
            if (!CoopAcademyVipDelivery.carrying(sector, mission) || entry == null || !entry.deliveryPending()
                    || !deal.player().equals(entry.holder()) || !deal.player().equals(entry.executor())
                    || !merc.isAlive() || merc.getContainingLocation() == null
                    || memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) {
                stopBeforeSettlement(saved, id, deal, transfers);
                return;
            }
            var bridge = CoopBattleBridge.active();
            if (merc.getBattle() != null || bridge != null && bridge.blocksPostBattleOverlap(merc)) return;
            saved.put(id, deal.with("DEPARTING").wire());
            memory.set(DEPARTURE + "Intent", deal.id());
            CoopAcademyVipSurrender.prepareDeparture(merc);
            if (!memory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN)) return;
            memory.set(DEPARTURE, deal.id());
        }
        custody.rejectDelivery(id, deal.player());
        saved.put(id, deal.with("COMMITTED").wire());
        transfers.queue(deal.credits());
    }

    private static void stopBeforeSettlement(Map<String, String> saved, String id, Deal deal, CareerTransfers transfers) {
        if ("FEE".equals(deal.state())) {
            saved.put(id, deal.with("REFUND").wire());
            transfers.queue(deal.refund());
        } else saved.put(id, deal.with("DEPARTURE_REVIEW").wire());
    }

    static boolean pending(SectorAPI sector, String id) {
        var row = Deal.from(journal(sector).get(id));
        return row != null && !"COMMITTED".equals(row.state());
    }

    static boolean reviewable(SectorAPI sector, String id, String actor) {
        var row = Deal.from(journal(sector).get(id));
        return row != null && row.player().equals(actor)
                && List.of("REVIEW", "DEPARTING", "DEPARTURE_REVIEW", "REFUND").contains(row.state());
    }

    static void recheck(SectorAPI sector, GADeliverVIP mission, String id, ResearchCustody custody, CareerTransfers transfers) {
        var saved = journal(sector);
        var row = Deal.from(saved.get(id));
        if (row == null) return;
        if ("REFUND".equals(row.state())) {
            transfers.recheck(row.refund());
            advance(sector, mission, id, custody, transfers);
            return;
        }
        if (transfers.recheck(row.fee()) || "APPLIED".equals(transfers.status(row.fee().id()))) {
            String state = List.of("DEPARTING", "DEPARTURE_REVIEW").contains(row.state()) ? "DEPARTING" : "FEE";
            saved.put(id, row.with(state).wire());
            advance(sector, mission, id, custody, transfers);
        }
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
        return NativeStoryPointReceipt.apply(effect, hash, fleet, receipts, actor -> true, "在贵宾运输任务中以诱饵骗过佣兵");
    }
}
