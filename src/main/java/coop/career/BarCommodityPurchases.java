package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import coop.campaign.CoopBarSync;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** A room reserves a native spot quote before debiting or delivering anything to the buyer. */
final class BarCommodityPurchases {
    private static final String PREFIX = "cheap.bar.";
    private static final String SEEDS = "cheapBarSeeds";

    private enum Phase {
        PAYMENT, ACCEPTING, DELIVERY, REFUND, ACCEPT_REMOTE;

        String label() {
            return switch (this) {
                case PAYMENT -> "核对本人货款";
                case ACCEPTING -> "核对原酒馆交易";
                case DELIVERY -> "本人货物待入舱";
                case REFUND -> "本人退款待到账";
                case ACCEPT_REMOTE -> "核对异地取货委托";
            };
        }
    }

    private record Purchase(String id, long seed, String actor, String market,
                            CheapCommodityTrade.Quote quote, String standing, Phase phase) {
        static Purchase read(String raw) {
            var row = (List<?>) CoopJson.parse(raw);
            return new Purchase((String) row.get(0), ((Number) row.get(1)).longValue(),
                    (String) row.get(2), (String) row.get(3), CheapCommodityTrade.Quote.read((String) row.get(4)),
                    (String) row.get(5), Phase.valueOf((String) row.get(6)));
        }

        String wire() { return json(List.of(id, seed, actor, market, quote.wire(), standing, phase.name())); }
        Purchase at(Phase next) { return new Purchase(id, seed, actor, market, quote, standing, next); }

        CareerTransfers.Effect debit() {
            return new CareerTransfers.Effect(PREFIX + id + ".price", actor, "CREDITS", "", "", -quote.cost());
        }

        CareerTransfers.Effect delivery() {
            return new CareerTransfers.Effect(PREFIX + id + ".cargo", actor, "COMMODITY", quote.goods(), "", quote.count());
        }

        CareerTransfers.Effect refund() {
            return new CareerTransfers.Effect(PREFIX + id + ".refund", actor, "CREDITS", "", "", quote.cost());
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, BaseHubMission> originals;
    private final Map<String, String> purchases;
    private final Map<String, String> registeredSeeds;
    private final java.util.Set<String> acceptanceFailures = new java.util.HashSet<>();

    @SuppressWarnings("unchecked")
    BarCommodityPurchases(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        var save = sector.getPersistentData();
        originals = (Map<String, BaseHubMission>) save.computeIfAbsent("coop.cheapBarMissions.v1",
                unused -> new java.util.LinkedHashMap<String, BaseHubMission>());
        purchases = CareerBoard.table(save, "cheapBarPurchases");
        registeredSeeds = CareerBoard.table(save, SEEDS);
    }

    static boolean registered(SectorAPI sector, HubMissionBarEventWrapper event) {
        if (sector == null || event == null || !"cheapCom".equals(event.getSpecId())) return false;
        Long seed = CoopBarSync.readEventSeed(event);
        return seed != null && CareerBoard.table(sector.getPersistentData(), SEEDS).containsKey(Long.toString(seed));
    }

    boolean available(CareerBarMarketOffers.Report report) {
        return report != null && report.commodities() && !registeredSeeds.containsKey(Long.toString(report.seed()));
    }

    String reserve(String actor, CareerBarMarketOffers.Report report, CareerBarMarketOffers.Stock stock) {
        if (!available(report)) return "这份货物已由另一位玩家登记";
        var mission = stock.mission();
        var remote = CheapCommodityTrade.remoteQuote(mission);
        var quote = remote == null ? CheapCommodityTrade.localQuote(mission) : remote.goods();
        String wire = quote == null ? null : remote == null ? quote.wire() : remote.wire();
        if (!report.quote().equals(wire) || mission.getPerson() == null
                || mission.getPerson().getMarket() == null || !report.market().equals(mission.getPerson().getMarket().getId()))
            return "原酒馆报价已变化";
        String id = UUID.randomUUID().toString();
        String standing = CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        if (remote != null && !host.equals(actor) && standing == null) return "无法核对原报价的联系人声望";
        var row = new Purchase(id, report.seed(), actor, report.market(), quote, standing == null ? "" : standing,
                remote == null ? Phase.PAYMENT : Phase.ACCEPT_REMOTE);
        CareerBarMarketOffers.hold(sector, id, stock);
        originals.put(id, mission);
        save(row);
        registeredSeeds.put(Long.toString(report.seed()), id);
        if (remote != null) return acceptRemote(row);
        transfers.queue(row.debit());
        return "已保留原酒馆报价，正在核对本人货款";
    }

    static boolean isDelivery(CareerTransfers.Effect effect) {
        return "COMMODITY".equals(effect.kind()) && effect.quantity() > 0 && effect.payload().isEmpty()
                && effect.id().matches("cheap\\.bar\\.[a-f0-9-]{36}\\.cargo");
    }

    void advance() {
        for (String raw : List.copyOf(purchases.values())) {
            var purchase = Purchase.read(raw);
            switch (purchase.phase) {
                case PAYMENT -> afterPayment(purchase);
                case ACCEPTING -> accept(purchase);
                case ACCEPT_REMOTE -> acceptRemote(purchase);
                case DELIVERY -> finishDelivery(purchase);
                case REFUND -> {
                    String status = transfers.status(purchase.refund().id());
                    if ("PENDING".equals(status)) transfers.queue(purchase.refund());
                    else if ("APPLIED".equals(status)) cancel(purchase);
                }
            }
        }
    }

    private void afterPayment(Purchase row) {
        String status = transfers.status(row.debit().id());
        if ("PENDING".equals(status)) {
            transfers.queue(row.debit());
        } else if ("REFUSED".equals(status)) {
            cancel(row);
        } else if ("APPLIED".equals(status)) {
            var nativeOffer = originals.get(row.id);
            var wrapper = CareerBarMarketOffers.reserved(sector, row.id);
            var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(row.market);
            if (nativeOffer == null || wrapper == null || market == null || !market.isInEconomy()
                    || !CareerBarMarketOffers.stillOpen(wrapper, nativeOffer, market)
                    || !row.quote.equals(CheapCommodityTrade.localQuote(nativeOffer))) {
                save(row.at(Phase.REFUND));
                transfers.queue(row.refund());
                return;
            }
            var accepted = row.at(Phase.ACCEPTING);
            save(accepted);
            accept(accepted);
        }
    }

    private void accept(Purchase row) {
        var mission = originals.get(row.id);
        var wrapper = CareerBarMarketOffers.reserved(sector, row.id);
        if (mission == null || wrapper == null) return;
        if (mission.getCurrentStage() == null) mission.accept(null, null);
        if (mission.getCurrentStage() == null) return;
        CareerBarMarketOffers.finish(wrapper);
        var delivery = row.at(Phase.DELIVERY);
        save(delivery);
        transfers.queue(delivery.delivery());
        release(row);
    }

    private String acceptRemote(Purchase row) {
        var wrapper = CareerBarMarketOffers.reserved(sector, row.id);
        var manager = sector.getIntelManager();
        if (!(originals.get(row.id) instanceof CheapCommodityMission mission) || wrapper == null || manager == null)
            return "异地取货委托待核对";
        try {
            var issuer = mission.getPerson();
            var origin = issuer == null ? null : issuer.getMarket();
            var destination = CheapCommodityTrade.remoteMarket(mission);
            var seller = CheapCommodityTrade.remoteContact(mission);
            if (mission.getCurrentStage() == null && (origin == null || !origin.isInEconomy()
                    || !CareerBarMarketOffers.stillOpen(wrapper, mission, origin)
                    || !CheapCommodityTrade.atOriginalSeller(mission, seller, destination))) {
                cancel(row);
                return "原报价已过期或指定商人已离港";
            }
            String nativeId = NativeCareerMissions.registerRemoteCommodity(sector, mission, row.actor);
            if (nativeId == null) return "取货归属待核对";
            if (!host.equals(row.actor)) CheapCommodityTrade.bindStanding(sector, mission, nativeId, row.standing);
            if (!manager.hasIntel(mission)) mission.accept(null, null);
            if (!manager.hasIntel(mission)) return "异地取货委托待核对";
            if (!sector.getScripts().contains(mission)) sector.addScript(mission);
            if (CheapCommodityTrade.atOriginalSeller(mission, seller, destination)) {
                var directory = destination.getCommDirectory();
                if (directory != null && directory.getEntryForPerson(seller) == null) directory.addPerson(seller);
            }
            CareerBarMarketOffers.finish(wrapper);
            release(row);
            purchases.remove(row.id);
            acceptanceFailures.remove(row.id);
            return "已接取异地报价，请到指定港口向原商人取货";
        } catch (RuntimeException | LinkageError failure) {
            if (acceptanceFailures.add(row.id)) CoopLog.warn(getClass(), "Could not confirm the original remote commodity mission", failure);
            return "异地取货委托待核对";
        }
    }

    private void finishDelivery(Purchase row) {
        var status = transfers.status(row.delivery().id());
        if ("PENDING".equals(status)) {
            transfers.queue(row.delivery());
            return;
        }
        if (!"APPLIED".equals(status)) return;
        if (!row.standing.isEmpty())
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(), row.id, row.actor, row.standing, true);
        release(row);
        purchases.remove(row.id);
    }

    List<CareerBoard.Card> cards(String actor) {
        var result = new ArrayList<CareerBoard.Card>();
        for (String raw : purchases.values()) {
            var row = Purchase.read(raw);
            if (!actor.equals(row.actor)) continue;
            if (row.phase == Phase.ACCEPT_REMOTE) {
                result.add(CareerBoard.Card.of(CareerContactHulls.PREFIX + PREFIX + row.id, 6, "酒馆异地低价货物",
                        row.quote.terms(), actor, row.market, row.phase.label(), row.wire(), List.of()));
                continue;
            }
            var effect = row.phase == Phase.PAYMENT ? row.debit() : row.phase == Phase.REFUND ? row.refund() : row.delivery();
            List<CareerBoard.Choice> options = "REVIEW".equals(transfers.status(effect.id()))
                    ? List.of(new CareerBoard.Choice("RECHECK", "复核本人交易回执")) : List.of();
            result.add(CareerBoard.Card.of(CareerContactHulls.PREFIX + PREFIX + row.id, 6, "酒馆低价货物",
                    row.quote.terms(), actor, row.market, row.phase.label(), row.wire(), options));
        }
        return result;
    }

    boolean handles(CareerBoard.Card card) {
        return card.id().startsWith(CareerContactHulls.PREFIX + PREFIX);
    }

    String recheck(String actor, CareerBoard.Card card, String choice) {
        if (!"RECHECK".equals(choice) || !cards(actor).contains(card)) return "这份交易回执已变化";
        String id = card.id().substring((CareerContactHulls.PREFIX + PREFIX).length());
        var row = Purchase.read(purchases.get(id));
        if (row.phase == Phase.ACCEPT_REMOTE) return "异地取货委托待核对";
        var effect = row.phase == Phase.PAYMENT ? row.debit() : row.phase == Phase.REFUND ? row.refund() : row.delivery();
        return transfers.recheck(effect) ? "已申请复核本人交易回执" : "本人交易回执已更新";
    }

    private void cancel(Purchase row) {
        var mission = originals.get(row.id);
        if (mission != null && mission.getCurrentStage() == null) mission.abort();
        release(row);
        registeredSeeds.remove(Long.toString(row.seed), row.id);
        purchases.remove(row.id);
    }

    private void release(Purchase row) {
        CareerBarMarketOffers.release(sector, row.id);
        originals.remove(row.id);
    }

    private void save(Purchase row) { purchases.put(row.id, row.wire()); }
}
