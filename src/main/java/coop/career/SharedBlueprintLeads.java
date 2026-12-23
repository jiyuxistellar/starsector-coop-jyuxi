package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.ShipRecoveryListener;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static coop.compat.CoopNexCommandLedger.json;

/** A lead sale and the find at its original site have independent, durable receipts. */
final class SharedBlueprintLeads implements ShipRecoveryListener {
    static final String REQUEST = "BLUEPRINT_LEAD", ACK = "BLUEPRINT_LEAD_ACK", STATE = "BLUEPRINT_LEAD_STATE";
    static final String BUY = "BUY", VISIT = "VISIT", FIND = "FIND";
    private static final Set<String> ACTIONS = Set.of(BUY, VISIT, FIND);
    private static final Set<String> TYPES = Set.of(Items.FIGHTER_BP, Items.WEAPON_BP, Items.SHIP_BP);
    private static final String TABLE = "blueprintLeads";
    private static final int PAGE = 20;

    record Quote(String id, String site, String system, String market, String faction, String type, String item,
                 int price, float discount, float quality, PersonImportance importance, int scavengers,
                 boolean mercenary, boolean legacy) {
        Quote {
            if (!UUID.fromString(id).toString().equals(id) || price <= 0 || price > 100_000_000
                    || !Float.isFinite(discount) || discount < 0 || discount > 1
                    || !Float.isFinite(quality) || quality < 0 || quality > 1 || scavengers < 0 || scavengers > 4
                    || importance == null || !TYPES.contains(type)) throw new IllegalArgumentException("blueprint quote");
            CareerBoard.word(site, 200);
            CareerBoard.word(system, 200);
            CareerBoard.word(market, 160);
            CareerBoard.word(faction, 160);
            CareerBoard.word(item, 240);
        }

        Map<String, Object> wire() {
            return Map.ofEntries(Map.entry("id", id), Map.entry("site", site), Map.entry("system", system),
                    Map.entry("market", market), Map.entry("faction", faction), Map.entry("type", type),
                    Map.entry("item", item), Map.entry("price", price), Map.entry("discount", Float.toHexString(discount)),
                    Map.entry("quality", Float.toHexString(quality)), Map.entry("importance", importance.name()),
                    Map.entry("scavengers", scavengers),
                    Map.entry("mercenary", mercenary ? 1 : 0), Map.entry("legacy", legacy ? 1 : 0));
        }

        static Quote read(Map<String, Object> data) {
            return new Quote(string(data, "id"), string(data, "site"), string(data, "system"), string(data, "market"),
                    string(data, "faction"), string(data, "type"), string(data, "item"), integer(data, "price"),
                    Float.parseFloat(string(data, "discount")), Float.parseFloat(string(data, "quality")),
                    PersonImportance.valueOf(string(data, "importance")),
                    integer(data, "scavengers"), flag(data, "mercenary"), flag(data, "legacy"));
        }

        CareerTransfers.Effect refund(String buyer) {
            return new CareerTransfers.Effect("sitm.refund." + id, buyer, "CREDITS", "", "", price);
        }

        CareerTransfers.Effect reward(String finder) {
            return new CareerTransfers.Effect("sitm.find." + id, finder, "SPECIAL", type, item, 1);
        }
    }

    record Find(String site, String actor, String kind, boolean removed) {
        Find {
            CareerBoard.word(site, 200);
            CareerBoard.word(actor, 160);
            if (!Set.of("SALVAGE", "RUINS", "SHIP", "DEBRIS").contains(kind)) throw new IllegalArgumentException("blueprint site");
        }

        Map<String, Object> wire() {
            return Map.of("site", site, "finder", actor, "source", kind, "removed", removed ? 1 : 0);
        }

        static Find read(Map<String, Object> data) {
            return new Find(string(data, "site"), string(data, "finder"), string(data, "source"),
                    flag(data, "removed"));
        }
    }

    private final SectorAPI sector;
    private final String player;
    private final boolean host;
    private final CareerTransfers transfers;
    private final Consumer<Map<String, Object>> route;
    private final Map<String, String> orders;
    private final Map<String, String> finds;
    private final Map<String, String> visits;
    private final Map<String, String> pending;
    private final Map<String, BlueprintIntel> missions;

    SharedBlueprintLeads(SectorAPI sector, String player, boolean host, CareerTransfers transfers,
                         Consumer<Map<String, Object>> route) {
        this.sector = sector;
        this.player = player;
        this.host = host;
        this.transfers = transfers;
        this.route = route;
        var save = sector.getPersistentData();
        orders = CareerBoard.table(save, TABLE);
        finds = CareerBoard.table(save, TABLE + ".finds");
        visits = CareerBoard.table(save, TABLE + ".visits");
        pending = CareerBoard.table(save, TABLE + ".pending." + CareerBoard.hash(player));
        missions = missionTable(save);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BlueprintIntel> missionTable(Map<String, Object> save) {
        return (Map<String, BlueprintIntel>) save.computeIfAbsent("coop.career.blueprintNativeMissions.v1",
                ignored -> new LinkedHashMap<String, BlueprintIntel>());
    }

    void listen() {
        var manager = sector.getListenerManager();
        if (manager == null || manager.hasListener(this)) return;
        var previous = manager.getListeners(SharedBlueprintLeads.class);
        if (previous != null) for (SharedBlueprintLeads listener : List.copyOf(previous)) manager.removeListener(listener);
        manager.addListener(this, true);
    }

    void purchased(Quote quote, BlueprintIntel mission) {
        missions.putIfAbsent(quote.id(), mission);
        send(BUY, quote.id(), quote.wire());
    }

    void seek(InteractionDialogAPI dialog) {
        if (dialog == null) return;
        var site = dialog.getInteractionTarget();
        String key = NativeBlueprintLead.siteKey(sector, site);
        if (key == null || !NativeBlueprintLead.available(site)
                || !NativeBlueprintLead.near(sector.getPlayerFleet(), site)) return;
        send(VISIT, key, Map.of("site", key));
    }

    void salvaged(InteractionDialogAPI dialog) {
        if (dialog == null) return;
        var site = dialog.getInteractionTarget();
        String kind = site instanceof PlanetAPI ? "RUINS" : site != null
                && Entities.DEBRIS_FIELD_SHARED.equals(site.getCustomEntityType()) ? "DEBRIS" : "SALVAGE";
        found(site, kind);
    }

    @Override
    public void reportShipsRecovered(List<FleetMemberAPI> ships, InteractionDialogAPI dialog) {
        if (ships.isEmpty() || dialog == null) return;
        var site = dialog.getInteractionTarget();
        if (site != null && (Entities.WRECK.equals(site.getCustomEntityType()) || site.hasTag(Tags.WRECK))) found(site, "SHIP");
    }

    private void found(SectorEntityToken site, String kind) {
        String key = NativeBlueprintLead.siteKey(sector, site);
        if (key == null || !NativeBlueprintLead.near(sector.getPlayerFleet(), site)) return;
        boolean removed = "SHIP".equals(kind) || site.hasTag(Tags.FADING_OUT_AND_EXPIRING) || site.isExpired();
        send(FIND, key, new Find(key, player, kind, removed).wire());
    }

    private void send(String action, String id, Map<String, Object> fields) {
        var body = new LinkedHashMap<>(fields);
        body.put("action", action);
        body.put("request", requestKey(action, id));
        String raw = json(body);
        if (pending.putIfAbsent(requestKey(action, id), raw) == null) route.accept(body);
    }

    private static String requestKey(String action, String id) {
        return action + "." + CareerBoard.hash(id);
    }

    void flush() {
        listen();
        for (String id : pending.keySet().stream().limit(24).toList()) {
            String raw = pending.remove(id);
            if (raw == null) continue;
            pending.put(id, raw);
            route.accept(CoopJson.parseObject(raw));
        }
    }

    void acknowledge(Map<String, Object> reply) {
        if ("WAIT".equals(reply.get("decision")) || !(reply.get("request") instanceof String id)) return;
        String saved = pending.remove(id);
        if (saved != null && "DENIED".equals(reply.get("decision")) && id.startsWith(BUY + ".")) {
            finish(Quote.read(CoopJson.parseObject(saved)).id(), false);
        }
    }

    Map<String, Object> authority(String actor, CampaignFleetAPI fleet, Map<String, Object> body) {
        String action = string(body, "action");
        if (!ACTIONS.contains(action)) throw new IllegalArgumentException("blueprint operation");
        String id = action.equals(BUY) ? string(body, "id") : string(body, "site");
        String request = requestKey(action, id);
        if (!request.equals(body.get("request"))) throw new IllegalArgumentException("blueprint receipt");
        String status = switch (action) {
            case BUY -> purchase(actor, Quote.read(body));
            case VISIT -> visit(actor, fleet, id);
            case FIND -> discover(actor, fleet, Find.read(body));
            default -> throw new IllegalArgumentException("blueprint operation");
        };
        return Map.of("request", request, "decision", status);
    }

    private String purchase(String actor, Quote quote) {
        var prior = order(quote.id());
        if (prior != null) return actor.equals(prior.buyer) && quote.equals(prior.quote) ? "RECORDED" : "DENIED";
        var target = CoopWorldIdentityRegistry.resolveEntity(sector, quote.site());
        var port = sector.getEconomy().getMarket(quote.market());
        if (!NativeBlueprintLead.stockPrice(quote)) return "DENIED";
        boolean valid = port != null && sector.getFaction(quote.faction()) != null
                && quote.site().equals(NativeBlueprintLead.siteKey(sector, target))
                && quote.system().equals(CoopWorldIdentityRegistry.locationKey(target.getStarSystem()))
                && NativeBlueprintLead.available(target) && !finds.containsKey(quote.site());
        boolean duplicate = orders.values().stream().map(Order::read).anyMatch(order -> !order.refunded
                && order.quote.site().equals(quote.site()) && order.quote.type().equals(quote.type())
                && order.quote.item().equals(quote.item()));
        boolean refund = !valid || duplicate;
        var order = new Order(quote, actor, "", refund);
        orders.put(quote.id(), json(order.wire()));
        settle(order);
        return "RECORDED";
    }

    private String visit(String actor, CampaignFleetAPI fleet, String site) {
        CareerBoard.word(site, 200);
        var target = CoopWorldIdentityRegistry.resolveEntity(sector, site);
        if (!site.equals(NativeBlueprintLead.siteKey(sector, target)) || finds.containsKey(site)) return "DENIED";
        if (!NativeBlueprintLead.near(fleet, target)) return "WAIT";
        visits.put(visitKey(actor, site), site);
        return "RECORDED";
    }

    private String discover(String actor, CampaignFleetAPI fleet, Find report) {
        if (!actor.equals(report.actor())) return "DENIED";
        if (finds.containsKey(report.site())) return "RECORDED";
        var target = CoopWorldIdentityRegistry.resolveEntity(sector, report.site());
        boolean seen = visits.containsKey(visitKey(actor, report.site()));
        boolean atSite = report.site().equals(NativeBlueprintLead.siteKey(sector, target))
                && NativeBlueprintLead.near(fleet, target);
        if (!atSite && !seen) return "WAIT";
        if (target != null && ("RUINS".equals(report.kind()) != (target instanceof PlanetAPI)
                || "DEBRIS".equals(report.kind()) != Entities.DEBRIS_FIELD_SHARED.equals(target.getCustomEntityType())
                || "SHIP".equals(report.kind()) && !Entities.WRECK.equals(target.getCustomEntityType()) && !target.hasTag(Tags.WRECK)))
            return "DENIED";
        finds.put(report.site(), json(report.wire()));
        boolean shared = false;
        for (String raw : List.copyOf(orders.values())) {
            var row = Order.read(raw);
            if (!row.refunded && row.quote.site().equals(report.site())) {
                settle(row);
                shared = true;
            }
        }
        if (shared && !player.equals(actor)) project(report);
        return "RECORDED";
    }

    private static String visitKey(String actor, String site) {
        return CareerBoard.hash(json(List.of(actor, site)));
    }

    private record Order(Quote quote, String buyer, String finder, boolean refunded) {
        Map<String, Object> wire() {
            var wire = new LinkedHashMap<>(quote.wire());
            wire.put("buyer", buyer);
            wire.put("finder", finder);
            wire.put("refunded", refunded ? 1 : 0);
            return wire;
        }

        static Order read(String raw) {
            var map = CoopJson.parseObject(raw);
            return new Order(Quote.read(map), string(map, "buyer"), string(map, "finder"),
                    flag(map, "refunded"));
        }
    }

    private Order order(String id) {
        String raw = orders.get(id);
        return raw == null ? null : Order.read(raw);
    }

    private void settle(Order order) {
        if (order.refunded) {
            transfers.queue(order.quote.refund(order.buyer));
            finish(order.quote.id(), false);
            return;
        }
        String existing = finds.get(order.quote.site());
        if (existing != null) {
            Find find = Find.read(CoopJson.parseObject(existing));
            transfers.queue(order.quote.reward(find.actor));
            if (order.finder.isEmpty()) orders.put(order.quote.id(), json(new Order(order.quote, order.buyer, find.actor, false).wire()));
            finish(order.quote.id(), true, order.buyer);
            return;
        }
        var existingMission = missions.get(order.quote.id());
        if (existingMission != null) {
            if (existingMission.getCurrentStage() == BlueprintIntel.Stage.GET_ITEM
                    && originalSiteLost(order.quote, existingMission) && !visits.containsValue(order.quote.site())) {
                var refunded = new Order(order.quote, order.buyer, "", true);
                orders.put(order.quote.id(), json(refunded.wire()));
                transfers.queue(order.quote.refund(order.buyer));
                finish(order.quote.id(), false);
                return;
            }
            if (existingMission instanceof NativeBlueprintLead adapter && adapter.getCurrentStage() == null)
                adapter.accept(null, null);
            return;
        }
        var target = CoopWorldIdentityRegistry.resolveEntity(sector, order.quote.site());
        if (target != null) {
            var mission = NativeBlueprintLead.worldCopy(sector, order.quote, target);
            missions.put(order.quote.id(), mission);
            mission.accept(null, null);
        }
    }

    private boolean originalSiteLost(Quote quote, BlueprintIntel mission) {
        var original = NativeBlueprintLead.legacySite(mission);
        if (original == null || NativeBlueprintLead.available(original)) return false;
        var resolved = CoopWorldIdentityRegistry.resolveEntity(sector, quote.site());
        // An unloaded index cannot confirm a loss. An expired original can confirm its own removal.
        return resolved == original || resolved == null && original.isExpired();
    }

    private void finish(String id, boolean found) {
        finish(id, found, player);
    }

    private void finish(String id, boolean found, String buyer) {
        var mission = missions.get(id);
        if (mission == null) return;
        if (host && found && !player.equals(buyer)) {
            CoopDelayedMissionPursuit.run(sector, NativeBlueprintLead.ID, buyer,
                    com.fs.starfarer.api.impl.campaign.ids.Factions.LUDDIC_PATH, () -> NativeBlueprintLead.finish(mission, true));
        } else if (!host && !(mission instanceof NativeBlueprintLead)) {
            CoopDelayedMissionPursuit.run(sector, NativeBlueprintLead.ID, null,
                    com.fs.starfarer.api.impl.campaign.ids.Factions.LUDDIC_PATH, () -> NativeBlueprintLead.finish(mission, found));
        } else NativeBlueprintLead.finish(mission, found);
        if (mission.isEnded() || mission.isEnding()) missions.remove(id, mission);
    }

    void advance() {
        flush();
        importLegacy();
        if (host) for (String raw : List.copyOf(orders.values())) settle(Order.read(raw));
    }

    private void importLegacy() {
        var manager = sector.getIntelManager();
        if (manager == null) return;
        for (var entry : manager.getIntel(BlueprintIntel.class)) {
            if (!(entry instanceof BlueprintIntel mission) || entry instanceof NativeBlueprintLead adapter && adapter.shared()
                    || missions.containsValue(mission)
                    || mission.getCurrentStage() != BlueprintIntel.Stage.GET_ITEM || mission.isEnding() || mission.isEnded()) continue;
            var site = NativeBlueprintLead.legacySite(mission);
            if (site == null) continue;
            String key = NativeBlueprintLead.siteKey(sector, site);
            var person = mission.getPerson();
            if (key == null || person == null || person.getId() == null) continue;
            String id = CareerBoard.hash(json(List.of(player, "sitm", key, person.getId())));
            var quote = NativeBlueprintLead.capture(sector, mission, id, true);
            if (quote != null && NativeBlueprintLead.stockPrice(quote)
                    && NativeBlueprintLead.detachLegacy(sector, mission, quote, !host)) purchased(quote, mission);
        }
    }

    List<CareerBoard.Card> cards(String recipient) {
        var cards = new ArrayList<CareerBoard.Card>();
        for (String raw : orders.values()) {
            var row = Order.read(raw);
            if (row.refunded && !recipient.equals(row.buyer)) continue;
            var quote = row.quote;
            var target = CoopWorldIdentityRegistry.resolveEntity(sector, quote.site());
            String system = target == null || target.getStarSystem() == null ? quote.system() : target.getStarSystem().getName();
            String description = system + " · " + quote.item();
            String state = row.refunded ? "原地点不可用，退还线索费"
                    : row.finder.isEmpty() ? "等待探索原地点" : "已找到蓝图";
            if (recipient.equals(row.finder)) {
                state = "APPLIED".equals(transfers.status(quote.reward(row.finder).id())) ? "蓝图已进入本人货舱" : "等待本人领取蓝图";
            }
            cards.add(CareerBoard.Card.of("sitm." + quote.id(), 5, "蓝图线索", description,
                    row.buyer, quote.system(), state, quote.id(), List.of()));
        }
        return cards;
    }

    List<Map<String, Object>> snapshots(String recipient, CampaignFleetAPI fleet) {
        var results = new ArrayList<Map<String, Object>>();
        String location = CoopWorldIdentityRegistry.locationKey(fleet == null ? null : fleet.getContainingLocation());
        for (String raw : orders.values()) {
            var row = Order.read(raw);
            if (row.finder.isEmpty() && !row.refunded) continue;
            boolean inSystem = row.quote.system().equals(location);
            if (recipient.equals(row.buyer) || recipient.equals(row.finder) || inSystem && !row.refunded) results.add(row.wire());
        }
        var pages = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < results.size(); i += PAGE) {
            pages.add(Map.of("leads", results.subList(i, Math.min(i + PAGE, results.size())).stream().map(row -> {
                var fields = new LinkedHashMap<>(row);
                String evidence = finds.get(row.get("site"));
                if (evidence != null && !flag(row, "refunded")) fields.put("find", CoopJson.parseObject(evidence));
                return fields;
            }).toList()));
        }
        return pages;
    }

    void mirror(Map<String, Object> packet) {
        if (!(packet.get("leads") instanceof List<?> rows) || rows.size() > PAGE) return;
        for (Object row : rows) {
            var fields = coop.compat.CoopNexCommandLedger.map(row);
            var order = Order.read(json(fields));
            if (player.equals(order.buyer)) finish(order.quote.id(), !order.refunded);
            if (fields.get("find") instanceof Map<?, ?> raw) {
                Find find = Find.read(coop.compat.CoopNexCommandLedger.map(raw));
                if (find.site().equals(order.quote.site()) && !player.equals(find.actor())) project(find);
            }
        }
    }

    private void project(Find find) {
        var site = CoopWorldIdentityRegistry.resolveEntity(sector, find.site());
        if (!find.site().equals(NativeBlueprintLead.siteKey(sector, site)) || site.isExpired()) return;
        if (site instanceof PlanetAPI planet && "RUINS".equals(find.kind())) {
            var market = planet.getMarket();
            if (market.isPlanetConditionMarketOnly()) market.getMemoryWithoutUpdate().set("$ruinsExplored", true);
        } else if (find.removed() && !"DEBRIS".equals(find.kind()) && site.isAlive()
                && !site.hasTag(Tags.FADING_OUT_AND_EXPIRING)) {
            Misc.fadeAndExpire(site, 1f);
        }
    }

    private static int integer(Map<String, Object> row, String field) {
        return Math.toIntExact(((Number) row.get(field)).longValue());
    }

    private static boolean flag(Map<String, Object> row, String field) {
        return integer(row, field) == 1;
    }

    private static String string(Map<String, Object> row, String field) {
        return (String) row.get(field);
    }
}
