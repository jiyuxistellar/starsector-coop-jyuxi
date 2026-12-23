package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;

/** A host can give away the output of a paid native order while it is still held by the producer. */
final class LegacyPaidProduction {
    static final String PREFIX = "oldProduction.";
    private static final VarHandle OUTPUT = field("data", ProductionData.class);
    private static final VarHandle COST = field("cost", int.class);
    private static final VarHandle WEAPONS = field("weapons", java.util.Set.class);
    private static final int MAX_PENDING = 128;

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Supplier<Map<String, String>> participants;
    private final Map<String, String> records;
    private final Map<String, CustomProductionContract> missions;

    @SuppressWarnings("unchecked")
    LegacyPaidProduction(SectorAPI sector, String host, CareerTransfers transfers, Supplier<Map<String, String>> participants) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.participants = participants;
        var save = sector.getPersistentData();
        records = CareerBoard.table(save, "oldPaidProduction");
        missions = (Map<String, CustomProductionContract>) save.computeIfAbsent(
                "coop.career.oldPaidProductionPins.v1", ignored -> new LinkedHashMap<>());
    }

    private static VarHandle field(String name, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(CustomProductionContract.class, MethodHandles.lookup())
                    .findVarHandle(CustomProductionContract.class, name, type);
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    private static boolean supported(IntelInfoPlugin item) {
        if (!(item instanceof CustomProductionContract mission) || OUTPUT == null || COST == null || WEAPONS == null) return false;
        if (mission instanceof ContactProduction.Stock stock && stock.escrow() != null) return false;
        String type = mission.getClass().getName();
        return (CustomProductionContract.class.getName().equals(type)
                    || CoopProductionContract.class.getName().equals(type)) && "cpc".equals(mission.getMissionId())
                || (ContactProduction.NEX.equals(type) || "coop.career.CoopRemnantProductionContract".equals(type))
                    && "nex_cpcRem".equals(mission.getMissionId());
    }

    private Quote quote(IntelInfoPlugin item) {
        if (!supported(item)) return null;
        var mission = (CustomProductionContract) item;
        if (mission.getCurrentStage() != CustomProductionContract.Stage.WAITING || mission.isEnding()
                || mission.isEnded() || WEAPONS.get(mission) != null || !sector.getIntelManager().hasIntel(mission)) return null;
        var person = mission.getPerson();
        var market = person == null ? null : person.getMarket();
        var data = (ProductionData) OUTPUT.get(mission);
        int cost = (int) COST.get(mission);
        if (market == null || !market.isInEconomy() || Misc.getStorage(market) == null
                || data == null || data.data.isEmpty() || cost <= 0) return null;
        return new Quote(mission, market.getId(), market.getName(), cost, data);
    }

    private record Quote(CustomProductionContract mission, String market, String location, int paid, ProductionData output) { }

    List<CareerBoard.Card> cards(String player, Map<String, IntelInfoPlugin> active) {
        var rows = new ArrayList<CareerBoard.Card>();
        for (var entry : records.entrySet()) {
            var row = CoopJson.parseObject(entry.getValue());
            if (!host.equals(player) && !player.equals(row.get("owner"))) continue;
            rows.add(CareerBoard.Card.of(PREFIX + entry.getKey(), 6, "已付款的原生生产订单",
                    "交接对象 " + row.get("label") + "。原付款仍保留在旧单。",
                    (String) row.get("owner"), (String) row.get("market"), state((String) row.get("stage")),
                    (String) row.get("order"), List.of()));
        }
        if (!host.equals(player) || missions.size() >= MAX_PENDING) return rows;
        var recipients = participants.get();
        if (recipients.keySet().stream().noneMatch(id -> !host.equals(id))) return rows;
        active.forEach((identity, item) -> {
            if (records.containsKey(identity)) return;
            var quote = quote(item);
            if (quote == null) return;
            try {
                rows.add(offer(identity, quote, recipients));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                CoopLog.debug(getClass(), "Could not encode paid production manifest");
            }
        });
        return rows;
    }

    private CareerBoard.Card offer(String identity, Quote quote, Map<String, String> recipients) {
        var manifest = ContactProduction.paidStock(identity, host, quote.market(), quote.output());
        List<CareerBoard.Choice> choices = recipients.entrySet().stream()
                .filter(entry -> !host.equals(entry.getKey()))
                .map(entry -> new CareerBoard.Choice(choice(entry.getKey()), "把整份产品交给 " + entry.getValue()))
                .toList();
        return CareerBoard.Card.of(PREFIX + identity, 6, "转交已付款的旧生产订单",
                "旧单在 " + quote.location() + " 生产，已付 " + quote.paid()
                        + " 信用点。生产成功后把原舰船和装备交给指定玩家。",
                host, quote.market(), "等待生产", CareerBoard.hash(json(manifest.stream().map(CareerTransfers.Effect::wire).toList())),
                choices);
    }

    String execute(String player, CareerBoard.Card card, String option, Map<String, IntelInfoPlugin> active) {
        if (!host.equals(player) || missions.size() >= MAX_PENDING) return "原订单不可转交";
        String identity = card.id().substring(PREFIX.length());
        if (records.containsKey(identity)) return "原订单已登记转交";
        var quote = quote(active.get(identity));
        if (quote == null) return "原订单已结算或无法验证";
        var players = participants.get();
        String recipient = players.keySet().stream().filter(id -> !host.equals(id) && choice(id).equals(option))
                .findFirst().orElse(null);
        if (recipient == null || !offer(identity, quote, players).revision().equals(card.revision()))
            return "原清单或领取人已变化";
        String order = UUID.randomUUID().toString();
        var manifest = ContactProduction.paidStock(order, recipient, quote.market(), quote.output());
        var row = new LinkedHashMap<String, Object>();
        row.put("order", order);
        row.put("owner", recipient);
        row.put("label", players.get(recipient));
        row.put("market", quote.market());
        row.put("stage", "HELD");
        row.put("effects", manifest.stream().map(CareerTransfers.Effect::wire).toList());
        // Preserve the stock order and its failure/delivery clock. Only move its output into custody.
        String recorded = json(row);
        missions.put(identity, quote.mission());
        records.put(identity, recorded);
        OUTPUT.set(quote.mission(), new ProductionData());
        return "旧订单已转交，等待原生产完成";
    }

    void advance() {
        for (var entry : List.copyOf(missions.entrySet())) {
            String id = entry.getKey();
            var mission = entry.getValue();
            var row = CoopJson.parseObject(records.get(id));
            var stage = mission.getCurrentStage();
            if (stage == CustomProductionContract.Stage.WAITING) continue;
            if (stage == CustomProductionContract.Stage.FAILED) {
                finish(id, row, "FAILED");
                continue;
            }
            if (stage != CustomProductionContract.Stage.DELIVERED || mission.getResult() == null
                    || !mission.getResult().success) continue;
            var deliveryData = (ProductionData) OUTPUT.get(mission);
            if (deliveryData == null || !deliveryData.data.isEmpty()) {
                finish(id, row, "REVIEW");
                continue;
            }
            var manifest = ((List<?>) row.get("effects")).stream()
                    .map(coop.compat.CoopNexCommandLedger::map).map(CareerTransfers.Effect::parse).toList();
            manifest.forEach(transfers::queue);
            if (manifest.stream().anyMatch(line -> "PENDING".equals(transfers.status(line.id())))) continue;
            finish(id, row, manifest.stream().allMatch(line -> "APPLIED".equals(transfers.status(line.id()))) ? "DONE" : "REVIEW");
        }
    }

    private void finish(String identity, Map<String, Object> row, String state) {
        row.put("stage", state);
        if (!"REVIEW".equals(state)) row.remove("effects");
        records.put(identity, json(row));
        missions.remove(identity);
    }

    private static String state(String state) {
        return switch (state) {
            case "DONE" -> "本人已收齐";
            case "FAILED" -> "原生生产失败";
            case "REVIEW" -> "有未确认的领取记录";
            default -> "等待生产或领取回执";
        };
    }

    private static String choice(String recipient) {
        return "ASSIGN." + CareerBoard.hash(Objects.requireNonNull(recipient));
    }
}
