package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.HT_CMD;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamVisibilityManager;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The host verifies the living chart seller once. The buyer pays and receives visibility locally. */
public final class CoopScavengerCharts {
    static final String PREFIX = "scavengerCharts.";
    static final String REVEAL = "SCAVENGER_CHART_VISIBILITY";
    private static final String BOUGHT = "$boughtHTData";
    private static final String HELD = "$coop_scavengerChartBuyer";
    private static final String BUY = "BUY_CHARTS";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, String> records;
    private final Map<String, CampaignFleetAPI> sellers;

    @SuppressWarnings("unchecked")
    CoopScavengerCharts(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        var save = sector.getPersistentData();
        records = CareerBoard.table(save, "scavengerCharts");
        sellers = (Map<String, CampaignFleetAPI>) save.computeIfAbsent("coop.career.scavengerChartSellers.v1",
                ignored -> new LinkedHashMap<>());
    }

    private record Quote(CampaignFleetAPI seller, int cost, int points, int range, float x, float y) { }

    private record Deal(String owner, String target, int cost, int points, int range, float x, float y, String phase,
                        int researchTarget) {
        String wire() {
            return json(Map.of("owner", owner, "target", target, "cost", cost, "points", points, "range", range,
                    "x", Float.toString(x), "y", Float.toString(y), "phase", phase, "researchTarget", researchTarget));
        }
        static Deal read(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Deal((String) row.get("owner"), (String) row.get("target"), number(row, "cost"),
                    number(row, "points"), number(row, "range"), Float.parseFloat((String) row.get("x")),
                    Float.parseFloat((String) row.get("y")), (String) row.get("phase"), number(row, "researchTarget"));
        }
        private static int number(Map<String, Object> row, String key) { return ((Number) row.get(key)).intValue(); }
        Deal change(String phase) { return new Deal(owner, target, cost, points, range, x, y, phase, researchTarget); }
        Deal research(int target) { return new Deal(owner, this.target, cost, points, range, x, y, "RESEARCH", target); }
        CareerTransfers.Effect debit(String id) { return new CareerTransfers.Effect(id + ".chart.cost", owner, "CREDITS", "", "", -cost); }
        CareerTransfers.Effect chart(String id) {
            return new CareerTransfers.Effect(id + ".chart.reveal", owner, REVEAL, "",
                    json(Map.of("range", range, "x", Float.toString(x), "y", Float.toString(y))), 1);
        }
    }

    private static boolean ready(CampaignFleetAPI actor) {
        return actor != null && actor.isAlive() && !actor.isDespawning() && actor.getBattle() == null
                && !actor.isInHyperspaceTransition() && actor.getContainingLocation() != null
                && actor.getFaction() != null
                && !actor.getContainingLocation().hasTag(Tags.NO_TOPOGRAPHY_SCANS);
    }

    private static Quote quote(CampaignFleetAPI actor, CampaignFleetAPI seller) {
        if (actor == seller || !ready(seller) || seller.isStationMode() || !NativeCareerMissions.near(actor, seller)
                || seller.getFaction() == null || seller.getFaction().isHostileTo(actor.getFaction())
                || seller.getId() == null || seller.getId().isBlank() || seller.getId().length() > 160) return null;
        var memory = seller.getMemoryWithoutUpdate();
        if (memory == null || !memory.getBoolean(MemFlags.MEMORY_KEY_SCAVENGER)
                || memory.getBoolean(BOUGHT) || memory.contains(HELD)) return null;
        float fp = seller.getFleetPoints();
        var location = seller.getLocationInHyperspace();
        if (location == null || !Float.isFinite(location.x) || !Float.isFinite(location.y) || !Float.isFinite(fp) || fp <= 0)
            return null;
        int cost = HT_CMD.getDataCost(fp), points = HT_CMD.getDataPoints(fp), range = HT_CMD.getRevealRange(fp);
        return cost > 0 && points > 0 && range > 0 ? new Quote(seller, cost, points, range, location.x, location.y) : null;
    }

    List<CareerBoard.Card> cards(String player) {
        if (host.equals(player)) return List.of();
        var rows = new ArrayList<CareerBoard.Card>();
        for (var entry : records.entrySet()) {
            var deal = Deal.read(entry.getValue());
            if (!player.equals(deal.owner()) || !sellers.containsKey(entry.getKey())) continue;
            rows.add(CareerBoard.Card.of(PREFIX + entry.getKey(), 5, "拾荒者航图",
                    "本人交易，等待付款、研究或航图回执。", player, deal.target(), "等待回执", entry.getKey(), List.of()));
        }
        if (!rows.isEmpty()) return rows;
        var fleet = CoopGuestMirrorHandle.current(player);
        if (!ready(fleet)) return rows;
        var at = fleet.getContainingLocation();
        for (var seller : at.getFleets()) {
            var offer = quote(fleet, seller);
            if (offer == null) continue;
            rows.add(card(player, offer));
            if (rows.size() == 12) break;
        }
        return rows;
    }

    private static CareerBoard.Card card(String player, Quote quote) {
        String id = quote.seller().getId();
        return CareerBoard.Card.of(PREFIX + CareerBoard.hash(id), 5, "购买拾荒者航图",
                quote.seller().getName() + " · " + quote.cost() + " 信用点 · 揭示 " + quote.range() + " 光年内的滑流",
                player, id, "可购买", id + "|" + quote.points() + "|" + quote.range(),
                List.of(new CareerBoard.Choice(BUY, "由本人支付航图费用")));
    }

    String execute(String player, CareerBoard.Card card, String choice) {
        if (!BUY.equals(choice) || host.equals(player) || !card.owner().equals(player)
                || cards(player).stream().noneMatch(card::equals)) return "航图卖家或报价已变化";
        var actor = CoopGuestMirrorHandle.current(player);
        var entity = actor.getContainingLocation().getEntityById(card.target());
        var quote = entity instanceof CampaignFleetAPI seller ? quote(actor, seller) : null;
        if (quote == null || !card(player, quote).equals(card)) return "原卖家当前无法交易";
        String id = UUID.randomUUID().toString();
        var deal = new Deal(player, card.target(), quote.cost(), quote.points(), quote.range(), quote.x(), quote.y(), "PAY", 0);
        records.put(id, deal.wire());
        sellers.put(id, quote.seller());
        quote.seller().getMemoryWithoutUpdate().set(HELD, id);
        return "已向原拾荒者购买航图，等待本人的付款回执";
    }

    void advance(CareerTopography topography) {
        for (var entry : List.copyOf(sellers.entrySet())) {
            String id = entry.getKey();
            var deal = Deal.read(records.get(id));
            var seller = entry.getValue();
            var memory = seller.getMemoryWithoutUpdate();
            if ("PAY".equals(deal.phase())) {
                var debit = deal.debit(id);
                if (!transfers.isQueued(debit.id()) && (!seller.isAlive() || memory == null || !id.equals(memory.get(HELD)))) {
                    finish(id, deal, seller, "CANCELLED");
                    continue;
                }
                transfers.queue(debit);
                switch (transfers.status(debit.id())) {
                    case "REFUSED" -> { finish(id, deal, seller, "CANCELLED"); continue; }
                    case "APPLIED" -> { deal = deal.change("PAID"); records.put(id, deal.wire()); }
                    default -> { continue; }
                }
            }
            if ("PAID".equals(deal.phase())) {
                deal = deal.research(topography.chartResearchTarget(new Vector2f(deal.x(), deal.y()), deal.points()));
                records.put(id, deal.wire());
            }
            if ("RESEARCH".equals(deal.phase())) {
                topography.purchasedChart(new Vector2f(deal.x(), deal.y()), deal.researchTarget());
                deal = deal.change("CHART");
                records.put(id, deal.wire());
            }
            if ("CHART".equals(deal.phase())) {
                var chart = deal.chart(id);
                transfers.queue(chart);
                finish(id, deal, seller, "DONE");
            }
        }
    }

    private void finish(String id, Deal deal, CampaignFleetAPI seller, String state) {
        var memory = seller.getMemoryWithoutUpdate();
        if (memory != null && id.equals(memory.get(HELD))) {
            if ("DONE".equals(state)) memory.set(BOUGHT, true, 60f);
            memory.unset(HELD);
        }
        records.put(id, deal.change(state).wire());
        sellers.remove(id);
    }

    public static boolean saleHeld(CampaignFleetAPI fleet) {
        if (fleet == null || fleet.getMemoryWithoutUpdate() == null) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        return memory.contains(HELD) || memory.getBoolean(BOUGHT);
    }

    private record Chart(Vector2f location, int range) {
        static Chart read(String raw) {
            var row = CoopJson.parseObject(raw);
            int range = Math.toIntExact((Long) row.get("range"));
            float x = Float.parseFloat((String) row.get("x"));
            float y = Float.parseFloat((String) row.get("y"));
            if (range <= 0 || range > 1000 || !Float.isFinite(x) || !Float.isFinite(y)
                    || Math.abs(x) > 1e8 || Math.abs(y) > 1e8) throw new IllegalArgumentException("Chart bounds");
            return new Chart(new Vector2f(x, y), range);
        }
    }

    static boolean valid(String id, String item, String payload, int quantity) {
        if (quantity != 1 || !item.isEmpty() || !id.matches("[a-f0-9-]{36}\\.chart\\.reveal")) return false;
        try { return Chart.read(payload) != null; }
        catch (RuntimeException invalid) { return false; }
    }

    static String reveal(CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (fleet == null || sector == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var chart = Chart.read(effect.payload());
        SlipstreamVisibilityManager.updateSlipstreamVisibility(chart.location(), chart.range());
        return "APPLIED";
    }
}
