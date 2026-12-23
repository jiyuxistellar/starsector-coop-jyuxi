package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.campaign.CoopLegacyLockerArchive;
import coop.campaign.CoopLegacyLockerArchive.Lot;
import coop.campaign.CoopMemberIds;
import coop.seed.CoopSeedSync;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

/** Reconcile a guest's sealed cargo against shared stock and all earlier grants in the same campaign. */
final class LegacyLockerClaims {
    static final String PREFIX = "sealedLocker.";
    static final String EFFECT = "SEALED_LOCKER_WITHDRAWAL";
    private static final String COLLECT = "COLLECT_EXCESS";
    static final String PAGE = "SEALED_LOCKER_PAGE";
    private static final int LIMIT = 32;
    private final SectorAPI sector;
    private final String campaign;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String, String> docked;
    private final Map<String, Page> offered = new HashMap<>();
    private final Map<String, Integer> requested = new HashMap<>();
    private final Map<String, String> rows;
    private final Map<String, String> baselines;
    private final LegacyLockerAllocations allocations;

    LegacyLockerClaims(SectorAPI sector, String campaign, String host, CareerTransfers transfers,
                        BiPredicate<String, String> docked) {
        this.sector = sector;
        this.campaign = campaign;
        this.host = host;
        this.transfers = transfers;
        this.docked = docked;
        var save = sector.getPersistentData();
        rows = CareerBoard.table(save, "sealedLockerClaims." + CareerBoard.hash(campaign));
        baselines = CareerBoard.table(save, "sealedLockerBaselines." + CareerBoard.hash(campaign));
        allocations = new LegacyLockerAllocations(sector,host,campaign,transfers,this::offered,baselines);
    }

    private record Page(String market, int number, int pages, List<Lot> lots) { }
    private record Claims(Map<String,Float> held,Set<String> pending) { }

    static void write(SectorAPI sector, String owner, String campaign, int requested, Map<String, Object> envelope) {
        var current = CoopAcademyVipDelivery.localDock(sector);
        if (current == null) return;
        var lots = CoopLegacyLockerArchive.lots(sector, campaign, owner, current.market());
        if (lots.isEmpty()) return;
        int pages = (lots.size() - 1) / LIMIT + 1;
        int page = Math.min(Math.max(0, requested), pages - 1);
        int start = page * LIMIT;
        envelope.put("sealedLockerLots", lots.subList(start, Math.min(start + LIMIT, lots.size())).stream().map(Lot::wire).toList());
        envelope.put("sealedLockerMarket", current.market());
        envelope.put("sealedLockerPage", page);
        envelope.put("sealedLockerPages", pages);
    }

    void observe(String owner, Map<String, Object> envelope) {
        offered.remove(owner);
        if (!(envelope.get("sealedLockerLots") instanceof List<?> supplied) || supplied.isEmpty() || supplied.size() > LIMIT
                || !(envelope.get("sealedLockerMarket") instanceof String market) || !docked.test(owner, market)
                || !(envelope.get("sealedLockerPage") instanceof Number page) || page.longValue() < 0
                || !(envelope.get("sealedLockerPages") instanceof Number pages) || pages.longValue() > 8192
                || pages.longValue() <= page.longValue()) return;
        var parsed = new ArrayList<Lot>();
        var unique = new java.util.HashSet<String>();
        for (Object value : supplied) {
            if (!(value instanceof String raw) || raw.length() > 3000) return;
            try {
                var lot = Lot.read(raw);
                if (!market.equals(lot.market()) || !unique.add(key(lot))) return;
                parsed.add(lot);
            } catch (RuntimeException ex) { return; }
        }
        offered.put(owner, new Page(market, page.intValue(), pages.intValue(), List.copyOf(parsed)));
        if (Integer.valueOf(page.intValue()).equals(requested.get(owner))) requested.remove(owner);
    }

    Map<String, Object> requestedPage(String owner) {
        var page = offered.get(owner);
        Integer wanted = requested.get(owner);
        return page == null || wanted == null ? Map.of() : Map.of("page", wanted, "market", page.market());
    }

    List<CareerBoard.Card> cards(String owner) {
        if (host.equals(owner)) return allocations.hostCards();
        var result = new ArrayList<CareerBoard.Card>();
        var page = offered.get(owner);
        if (page == null || !docked.test(owner, page.market())) return result;
        var claims = claims();
        if (page.pages() > 1) {
            var choices = new ArrayList<CareerBoard.Choice>();
            if (page.number() > 0) choices.add(new CareerBoard.Choice("PREV", "上一页"));
            if (page.number() + 1 < page.pages()) choices.add(new CareerBoard.Choice("NEXT", "下一页"));
            result.add(CareerBoard.Card.of(PREFIX + "page", 8, "旧仓库存",
                    "第 " + (page.number() + 1) + "/" + page.pages() + " 页", owner, page.market(), "核对库存",
                    Integer.toString(page.number()), choices));
        }
        for (Lot lot : page.lots()) {
            MarketAPI market = sector.getEconomy().getMarket(lot.market());
            if (!docked.test(owner, lot.market()) || market == null || !market.isInEconomy() || !market.isPlayerOwned()) continue;
            var submarket = market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
            if (submarket == null || !(submarket.getPlugin() instanceof StoragePlugin) || submarket.getCargo() == null) continue;
            float count = available(submarket, lot, owner, claims.held());
            var choices = new ArrayList<CareerBoard.Choice>();
            if (!allocations.pending(owner,lot)) {
                if (count > 0f) choices.add(new CareerBoard.Choice(COLLECT, "领取可核对的旧库存 " + count));
                else if (count <= 0f && !claims.pending().contains(owner + "\n" + key(lot))) {
                    var ask = allocations.option(owner,lot);
                    if (ask != null) choices.add(ask);
                }
            }
            result.add(CareerBoard.Card.of(key(lot), 8, "旧仓库存 · " + display(lot),
                    market.getName() + " · 封存数量 " + lot.count(), owner, lot.market(),
                    count > 0f && !choices.isEmpty() ? "有可领取库存" : allocations.guestStatus(owner,lot), lot.wire() + "|" + count, choices));
        }
        return result;
    }

    static String display(Lot lot) {
        return switch (lot.kind()) {
            case "CREDITS" -> "信用点";
            case "SHIP" -> "封存舰船 " + lot.item();
            case "SPECIAL" -> coop.campaign.CoopMarketSync.specialId(lot.item());
            default -> lot.item();
        };
    }

    private float available(com.fs.starfarer.api.campaign.econ.SubmarketAPI market, Lot lot, String owner,
                            Map<String, Float> reservations) {
        float current = CoopLegacyLockerArchive.stock(market.getCargo(), lot, owner, host);
        if (!Float.isFinite(current) || current < 0f) return 0f;
        String stockKey = lot.stockIdentity(owner);
        float baseline = Math.max(Float.parseFloat(baselines.getOrDefault(stockKey, "0")), current);
        if ("SHIP".equals(lot.kind()) && sharedHullAlreadyActive(lot, owner)) return 0f;
        return excess(lot.count(), baseline, reservations.getOrDefault(stockKey, 0f));
    }

    private Claims claims() {
        var amounts = new HashMap<String, Float>();
        var pending = new HashSet<String>();
        for (var e : rows.entrySet()) {
            String status=transfers.status(e.getKey());
            String actor = transfers.queuedPlayer(e.getKey());
            if (actor == null || "REFUSED".equals(status)) continue;
            Lot claimed = Lot.read(e.getValue());
            amounts.merge(claimed.stockIdentity(actor), claimed.count(), Float::sum);
            if (!"APPLIED".equals(status)) pending.add(actor + "\n" + key(claimed));
        }
        return new Claims(amounts,pending);
    }

    private boolean offered(String owner,Lot lot) {
        var page=offered.get(owner);
        return page!=null && docked.test(owner,lot.market()) && page.lots().contains(lot);
    }

    void advance() { allocations.advance(); }

    static float excess(float counted, float shared, float alreadyReserved) {
        if (!Float.isFinite(counted) || !Float.isFinite(shared) || !Float.isFinite(alreadyReserved)
                || counted < 0f || shared < 0f || alreadyReserved < 0f) return 0f;
        return Math.max(0f, counted - shared - alreadyReserved);
    }

    private boolean sharedHullAlreadyActive(Lot lot, String owner) {
        String wire = CoopMemberIds.wireId(owner, lot.item());
        var hostFleet = sector.getPlayerFleet();
        if (hostFleet != null && hostFleet.getFleetData() != null && hostFleet.getFleetData().getMembersListCopy().stream()
                .anyMatch(ship -> CoopMemberIds.matchesLocal(wire, ship.getId(), host))) return true;
        return coop.fleet.CoopGuestMirrorHandle.allCurrent().entrySet().stream().anyMatch(e -> e.getValue().getFleetData() != null
                && e.getValue().getFleetData().getMembersListCopy().stream().anyMatch(ship ->
                    CoopMemberIds.matchesLocal(wire, ship.getId(), e.getKey())));
    }

    String execute(String owner, CareerBoard.Card card, String choice) {
        if (allocations.handles(card)) return allocations.resolve(owner,card,choice);
        if (host.equals(owner) || !cards(owner).contains(card) || card.choices().stream().noneMatch(item -> choice.equals(item.id())))
            return "旧仓领取条件已变化";
        var page = offered.get(owner);
        if ((PREFIX + "page").equals(card.id())) {
            requested.put(owner, page.number() + ("NEXT".equals(choice) ? 1 : -1));
            return "正在读取旧仓的另一页";
        }
        var lot = page.lots().stream().filter(item -> key(item).equals(card.id())).findFirst().orElse(null);
        if (lot == null || !docked.test(owner, lot.market())) return "请在原殖民地停靠后领取";
        if (LegacyLockerAllocations.ASK.equals(choice)) return allocations.request(owner,lot);
        if (!COLLECT.equals(choice)) return "旧仓领取条件已变化";
        var storage = sector.getEconomy().getMarket(lot.market()).getSubmarket(Submarkets.SUBMARKET_STORAGE);
        float amount = available(storage, lot, owner, claims().held());
        if (amount <= 0f) return "这组旧库存需要进一步核对";
        baselines.merge(lot.stockIdentity(owner), Float.toString(CoopLegacyLockerArchive.stock(storage.getCargo(), lot, owner, host)),
                (old, now) -> Float.toString(Math.max(Float.parseFloat(old), Float.parseFloat(now))));
        var moved = lot.count(amount);
        String id = UUID.randomUUID() + ".oldLocker";
        transfers.queue(new CareerTransfers.Effect(id, owner, EFFECT, "", moved.wire(), 1));
        rows.put(id, moved.wire());
        return "已登记旧仓逐项领取，等待本人库存回执";
    }

    private static String key(Lot lot) { return PREFIX + CareerBoard.hash(lot.archive() + "|" + lot.identity()); }

    static boolean valid(String id, String item, String payload, int count) {
        if (count != 1 || !item.isEmpty() || !id.matches("[a-f0-9-]{36}\\.oldLocker")) return false;
        try { return Lot.read(payload) != null; }
        catch (RuntimeException malformed) { return false; }
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var lot = Lot.read(effect.payload());
        var at = CoopAcademyVipDelivery.localDock(sector);
        if (at == null || !lot.market().equals(at.market())) return "WAIT";
        return CoopLegacyLockerArchive.recover(sector, CoopSeedSync.currentCampaignId(), effect.player(), lot,
                effect.id(), hash, receipts);
    }
}
