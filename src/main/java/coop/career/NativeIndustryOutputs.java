package coop.career;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;

/** One native production batch reserved for the recorded improvement while it is still separate cargo. */
final class NativeIndustryOutputs {
    private static final String RECEIPT = "industry.output.";
    private static final String CLAIM = "CLAIM_OUTPUT";
    private static final String TABLE = "industryOutputBatches";
    static final String SPECIAL = "NATIVE_INDUSTRY_SPECIAL";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> rows;

    private enum Phase { WAITING, READY, DELIVERING, DELIVERED, ENDED, REVIEW }

    private record Batch(String id, String owner, String market, String title, String gathering,
                         Phase phase, List<CareerTransfers.Effect> assets) {
        Batch with(Phase next) { return new Batch(id, owner, market, title, gathering, next, assets); }

        String encode() {
            return CoopNexCommandLedger.json(Map.of("id", id, "owner", owner, "market", market, "title", title,
                    "gathering", gathering, "phase", phase.name(), "assets", assets.stream().map(CareerTransfers.Effect::wire).toList()));
        }

        static Batch read(String raw) {
            var row = CoopJson.parseObject(raw);
            var assets = ((List<?>) row.get("assets")).stream().map(CoopNexCommandLedger::map).map(CareerTransfers.Effect::parse).toList();
            return new Batch((String) row.get("id"), (String) row.get("owner"), (String) row.get("market"),
                    (String) row.get("title"), (String) row.get("gathering"), Phase.valueOf((String) row.get("phase")), assets);
        }
    }

    NativeIndustryOutputs(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        rows = rows(sector);
    }

    private static Map<String, String> rows(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(), TABLE); }

    static boolean handles(String id) { return id.startsWith(RECEIPT); }

    private List<Batch> batches() { return rows.values().stream().map(Batch::read).toList(); }

    private void store(Batch batch) { rows.put(batch.id, batch.encode()); }

    void reserve(String id, String player, MarketAPI market, CoopTechMining source) {
        String prior = rows.get(source.investmentId());
        if (prior != null && Batch.read(prior).phase == Phase.WAITING && !id.equals(source.investmentId())) {
            throw new IllegalStateException("native tech-mining batch already reserved");
        }
        var old = rows.get(id);
        if (old != null) {
            var existing = Batch.read(old);
            if (!existing.owner.equals(player) || !existing.market.equals(market.getId()))
                throw new IllegalStateException("native tech-mining reservation changed");
        } else {
            store(new Batch(id, player, market.getId(), marketTitle(market), "", Phase.WAITING, List.of()));
        }
        source.bindInvestment(id);
    }

    private static String marketTitle(MarketAPI market) {
        String text = market.getName();
        if (text == null || text.isBlank()) text = market.getId();
        text = text.replace('\0', ' ').strip();
        return text.substring(0, Math.min(text.length(), 160));
    }

    static boolean capture(SectorAPI sector, CoopTechMining source, CargoAPI nativeCargo) {
        if (sector == null || sector.getPersistentData() == null || source.investmentId() == null || nativeCargo == null
                || sector.getEconomy() == null || sector.getPlayerFaction() == null) return false;
        var market = source.getMarket();
        if (!current(sector, market, source)) return false;
        var production = sector.getPlayerFaction().getProduction();
        var gathering = production == null ? null : production.getGatheringPoint();
        if (gathering == null || gathering.getId() == null || gathering.getId().length() > 200) return false;
        var table = rows(sector);
        var raw = table.get(source.investmentId());
        if (raw == null) return false;
        var batch = Batch.read(raw);
        if (batch.phase != Phase.WAITING || !batch.market.equals(market.getId())) return false;
        var assets = manifest(batch, nativeCargo);
        if (assets.isEmpty()) return false;
        var captured = new Batch(batch.id, batch.owner, batch.market, batch.title, gathering.getId(), Phase.READY, assets);
        table.put(batch.id, captured.encode());
        return true;
    }

    private static boolean current(SectorAPI sector, MarketAPI market, CoopTechMining source) {
        return market != null && market.isPlayerOwned() && market.isInEconomy()
                && sector.getEconomy().getMarket(market.getId()) == market
                && market.getIndustry(source.getId()) == source && source.isImproved();
    }

    private static List<CareerTransfers.Effect> manifest(Batch batch, CargoAPI cargo) {
        return manifest("industry-output:" + batch.id + ":", batch.owner, cargo, false);
    }

    static List<CareerTransfers.Effect> manifest(String effectPrefix, String owner, CargoAPI cargo, boolean allowCredits) {
        var storedShips = cargo.getMothballedShips();
        float credits = cargo.getCredits().get();
        if (storedShips != null && !storedShips.getMembersListCopy().isEmpty()
                || credits != 0f && (!allowCredits || credits < 0f || credits > 100_000_000 || credits != (int) credits)) return List.of();
        var assets = new ArrayList<CareerTransfers.Effect>();
        if (credits > 0) assets.add(new CareerTransfers.Effect(effectPrefix + "credits", owner, "CREDITS", "", "", (int) credits));
        for (var stack : cargo.getStacksCopy()) {
            if (stack.isNull()) continue;
            float exact = stack.getSize();
            int count = (int) exact;
            if (count < 1 || exact != count || count > 100_000_000) return List.of();
            String effectId = effectPrefix + assets.size();
            if (stack.getType() == CargoAPI.CargoItemType.SPECIAL) {
                var item = stack.getSpecialDataIfSpecial();
                if (item == null) return List.of();
                String payload = item.getData() == null ? "0" : "1" + item.getData();
                assets.add(new CareerTransfers.Effect(effectId, owner, SPECIAL, item.getId(), payload, count));
                continue;
            }
            String kind = switch (stack.getType()) {
                case RESOURCES -> "COMMODITY";
                case WEAPONS -> "WEAPON";
                case FIGHTER_CHIP -> "FIGHTER";
                default -> "";
            };
            if (kind.isEmpty() || !(stack.getData() instanceof String id) || id.isBlank()) return List.of();
            assets.add(new CareerTransfers.Effect(effectId, owner, kind, id, "", count));
        }
        return List.copyOf(assets);
    }

    static boolean validSpecial(String item, String payload, int quantity) {
        return !item.isBlank() && quantity > 0 && (payload.equals("0") || payload.startsWith("1"));
    }

    static SpecialItemData special(CareerTransfers.Effect effect) {
        return new SpecialItemData(effect.item(), effect.payload().equals("0") ? null : effect.payload().substring(1));
    }

    List<Card> cards(String player) {
        return batches().stream().filter(batch -> batch.owner.equals(player)).map(NativeIndustryOutputs::card).toList();
    }

    private static Card card(Batch batch) {
        String state = switch (batch.phase) {
            case WAITING -> "等待下一批原生实物";
            case READY -> "实物待领取";
            case DELIVERING -> "实物交付中";
            case DELIVERED -> "实物已领取";
            case ENDED -> "原生产业已停止";
            case REVIEW -> "实物领取待核对";
        };
        String detail = "出资行动 " + batch.id;
        if (!batch.assets.isEmpty()) {
            var preview = batch.assets.stream().limit(5).map(asset -> " · " + asset.item() + " × " + asset.quantity()).toList();
            detail += "，原版集散港 " + batch.gathering + String.join("", preview);
            if (batch.assets.size() > 5) detail += " · 共 " + batch.assets.size() + " 项";
        }
        return Card.of(RECEIPT + batch.id, 11, batch.title + " · 科技采掘原生产物", detail, batch.owner, batch.market,
                state, batch.phase.name(), switch (batch.phase) {
                    case READY -> List.of(new Choice(CLAIM, "领取本批原生实物"));
                    case REVIEW -> List.of(new Choice(CLAIM, "按原回执继续领取缺件"));
                    default -> List.of();
                });
    }

    String execute(String player, Card card, String choice) {
        if (!CLAIM.equals(choice) || !handles(card.id())) return "产物领取已变化";
        var raw = rows.get(card.id().substring(RECEIPT.length()));
        if (raw == null) return "产物领取已变化";
        var batch = Batch.read(raw);
        if (!batch.owner.equals(player) || batch.phase != Phase.READY && batch.phase != Phase.REVIEW
                || !card(batch).revision().equals(card.revision()))
            return "产物领取已变化";
        if (batch.phase == Phase.REVIEW) batch.assets.forEach(transfers::recheck);
        store(batch.with(Phase.DELIVERING));
        return "已登记本批原生实物领取";
    }

    void advance() {
        var economy = sector.getEconomy();
        for (var batch : batches()) {
            switch (batch.phase) {
                case WAITING -> {
                    if (economy == null) continue;
                    var market = economy.getMarket(batch.market);
                    var industry = market == null ? null : market.getIndustry(Industries.TECHMINING);
                    if (!(industry instanceof CoopTechMining source) || !batch.id.equals(source.investmentId())
                            || !current(sector, market, source)) store(batch.with(Phase.ENDED));
                }
                case DELIVERING -> {
                    boolean complete = true;
                    boolean review = false;
                    for (var asset : batch.assets) {
                        transfers.queue(asset);
                        String status = transfers.status(asset.id());
                        complete &= "APPLIED".equals(status);
                        review |= "REVIEW".equals(status) || "REFUSED".equals(status);
                    }
                    if (complete || review) store(batch.with(complete ? Phase.DELIVERED : Phase.REVIEW));
                }
                default -> { }
            }
        }
    }
}
