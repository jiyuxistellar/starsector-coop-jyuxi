package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import coop.compat.CoopNexCommandLedger;
import coop.compat.CoopNexStableIds;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexPublicAccess.invoke;

/** Private record of the host's existing Nex fleet requests, retaining native identity until settlement. */
final class NexInvasionReceipts {
    private static final String TYPE = "exerelin.campaign.intel.invasion.InvasionIntel";
    private static final String DOMAIN = "NEXPAYINV";
    private static final String LIVE = "coop.nex.paidInvasionReferences.v1";
    private static final int MAX_LIVE = 64;
    private static final int MAX_HISTORY = 128;
    private final SectorAPI sector;
    private final String host;

    NexInvasionReceipts(SectorAPI sector, String host) {
        this.sector = sector;
        this.host = host;
    }

    List<CareerBoard.Card> cards(String player) {
        if (!host.equals(player) || !enabled(sector)) return List.of();
        var manager = sector.getIntelManager();
        if (manager == null) return List.of();
        var intels = manager.getIntel();
        if (intels == null || intels.size() > 4096) return List.of();
        var data = sector.getPersistentData();
        var references = references(data);
        var orders = CareerBoard.table(data, "nex.paidInvasions.orders");
        var history = CareerBoard.table(data, "nex.paidInvasions.history");
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<CareerBoard.Card> cards = new ArrayList<>();
        for (var intel : intels) {
            if (!isStockInvasion(intel)) continue;
            seen.add(intel);
            if (references.size() >= MAX_LIVE || intel.isEnded()) continue;
            try {
                var terms = terms(intel);
                if (terms == null) continue;
                var id = CoopNexStableIds.id(sector, intel, DOMAIN, () -> "");
                if (id.isEmpty() || history.containsKey(id)) continue;
                orders.putIfAbsent(id, json(terms));
                references.putIfAbsent(id, intel);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // Failure to read an optional native route leaves other campaign paths available.
            }
        }
        for (var entry : new ArrayList<>(references.entrySet())) {
            var id = entry.getKey();
            if (!(entry.getValue() instanceof RaidIntel intel) || !orders.containsKey(id)) continue;
            var original = CoopJson.parseObject(orders.get(id));
            try {
                var status = status(intel);
                if (intel.isEnded()) {
                    history.putIfAbsent(id, json(Map.of("order", original, "status", status)));
                    orders.remove(id);
                    references.remove(id);
                } else if (host.equals(original.get("owner"))) {
                    cards.add(card(id, original, status));
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // Keep the exact saved object to retry; absence from the list never proves an outcome.
            }
        }
        seen.addAll(references.values());
        CoopNexStableIds.prune(sector, DOMAIN, seen);
        while (history.size() > MAX_HISTORY) history.remove(history.keySet().iterator().next());
        var ids = new ArrayList<>(history.keySet());
        for (int i = ids.size() - 1; i >= 0 && cards.size() < MAX_LIVE; i--) {
            var id = ids.get(i);
            var item = CoopJson.parseObject(history.get(id));
            var order = CoopNexCommandLedger.map(item.get("order"));
            if (host.equals(order.get("owner"))) {
                cards.add(card(id, order, CoopNexCommandLedger.map(item.get("status"))));
            }
        }
        return List.copyOf(cards);
    }

    static boolean isStockInvasion(IntelInfoPlugin intel) {
        return intel != null && TYPE.equals(intel.getClass().getName());
    }

    static boolean observing(Map<String, Object> data) {
        return data != null && data.get(LIVE) instanceof Map<?, ?> live && !live.isEmpty();
    }

    static String findActive(Map<String, Object> data, RaidIntel origin, MarketAPI market, String owner) {
        if (market == null || !observing(data)) return null;
        var orders = CareerBoard.table(data, "nex.paidInvasions.orders");
        for (var entry : references(data).entrySet()) {
            if (entry.getValue() != origin || !orders.containsKey(entry.getKey())) continue;
            var original = CoopJson.parseObject(orders.get(entry.getKey()));
            if (owner.equals(original.get("owner")) && market.getId().equals(original.get("target"))
                    && market.getFactionId().equals(original.get("defender"))
                    && origin.getRouteSourceId().equals(original.get("route"))) return entry.getKey();
        }
        return null;
    }

    static boolean enabled(SectorAPI sector) {
        if (Global.getSector() != sector || Global.getSettings() == null) return false;
        var runtime = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return runtime.enabled() && runtime.dependenciesPresent()
                && "0.12.2d".equals(CoopNexVersions.identity(runtime.nexerelin().version()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> references(Map<String, Object> data) {
        return (Map<String, Object>) data.computeIfAbsent(LIVE, ignored -> new LinkedHashMap<String, Object>());
    }

    private Map<String, Object> terms(IntelInfoPlugin intel) throws ReflectiveOperationException {
        if (!(intel instanceof RaidIntel raid) || !Boolean.TRUE.equals(invoke(intel, "isPlayerSpawned"))
                || !(invoke(intel, "getPlayerFee") instanceof Integer fee) || fee <= 0
                || !(invoke(intel, "getMarketFrom") instanceof MarketAPI source)
                || !(invoke(intel, "getTarget") instanceof MarketAPI target)
                || !(invoke(intel, "getFaction") instanceof FactionAPI faction)
                || !(invoke(intel, "getTargetFaction") instanceof FactionAPI defender)) return null;
        var sourceId = source.getId();
        var targetId = target.getId();
        var routeId = raid.getRouteSourceId();
        if (!id(sourceId) || !id(targetId) || !id(routeId) || !id(faction.getId()) || !id(defender.getId())) return null;
        return Map.of("owner", host, "source", sourceId, "target", targetId, "route", routeId,
                "faction", faction.getId(), "defender", defender.getId(), "fee", fee,
                "name", label(target.getName(), targetId));
    }

    private Map<String, Object> status(RaidIntel intel) throws ReflectiveOperationException {
        var target = (MarketAPI) invoke(intel, "getTarget");
        var outcome = enumName(invoke(intel, "getOutcome"));
        var ground = invoke(intel, "getGroundBattle");
        var groundOutcome = ground != null && invoke(ground, "getMarket") == target
                ? enumName(invoke(ground, "getOutcome")) : "";
        var economy = sector.getEconomy();
        String controller = economy != null && economy.getMarket(target.getId()) == target ? target.getFactionId() : null;
        var state = intel.isEnded() ? "ENDED" : intel.isEnding() ? "ENDING" : "ACTIVE";
        return Map.of("outcome", outcome, "ground", groundOutcome, "controller", id(controller) ? controller : "",
                "state", state, "stage", intel.getCurrentStage());
    }

    private CareerBoard.Card card(String id, Map<String, Object> order, Map<String, Object> status) {
        String detail = "原生出征派系 " + order.get("faction") + " · 出发市场 " + order.get("source")
                + " · 原目标派系 " + order.get("defender") + " · 原生舰队路线 " + order.get("route")
                + " · 委托费用 " + order.get("fee") + " 信用点 · 阶段 " + status.get("stage");
        detail += detail(status, "outcome", " · 原生入侵结果 ");
        detail += detail(status, "ground", " · 关联地面战结果 ");
        detail += detail(status, "controller", " · 记录时市场所属 ");
        var orbital = CoopInvasionOrbitalLink.confirmed(sector.getPersistentData(), id);
        if (orbital != null) {
            detail += " · 轨道防御已击败 · 发起玩家 " + orbital.initiator() + " · 战斗权威 " + orbital.authority();
        }
        return CareerBoard.Card.of("nex.paid-invasion." + id, 10, "原生入侵委托 · " + order.get("name"), detail,
                (String) order.get("owner"), (String) order.get("target"), (String) status.get("state"), id, List.of());
    }

    private static String detail(Map<String, Object> status, String key, String prefix) {
        var value = (String) status.get(key);
        return value == null || value.isBlank() ? "" : prefix + value;
    }

    private static boolean id(String value) {
        return value != null && !value.isBlank() && value.length() <= 160 && value.indexOf('\0') < 0;
    }

    private static String label(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        return value.replace('\0', ' ').replace('\n', ' ').substring(0, Math.min(160, value.length()));
    }

    private static String enumName(Object value) {
        return value instanceof Enum<?> outcome ? outcome.name() : "";
    }
}
