package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiPredicate;

/** A personal payment for a native industry improvement on the authority's colony. */
final class NativeIndustryInvestments {
    private static final String QUOTE = "industry.quote.";
    private static final String RECEIPT = "industry.receipt.";
    private static final String MARKER = "$coopIndustryImprovement_";
    private static final String MARKET_PINS = "coop.career.industryMarketPins.v1";
    private static final String INDUSTRY_PINS = "coop.career.industryNativePins.v1";
    private static final int MAX_POINTS = 1000;

    private enum Phase { PAYMENT, APPLYING, READY, RECEIVED, REFUND, REFUSED, REVIEW }

    private record Investment(String id, String player, String market, String industry, int points,
                              Phase phase, Map<String, Integer> before, Map<String, Integer> after,
                              boolean exact, boolean physicalOutput, String marketName, String industryName) {
        Investment with(Phase next, Map<String, Integer> before, Map<String, Integer> after) {
            return new Investment(id, player, market, industry, points, next, before, after, exact, physicalOutput, marketName, industryName);
        }

        String effect(String action) {
            return "industry-improvement:" + id + ":" + action;
        }

        String encode() {
            return CoopNexCommandLedger.json(Map.ofEntries(Map.entry("id", id), Map.entry("player", player),
                    Map.entry("market", market), Map.entry("industry", industry), Map.entry("points", points),
                    Map.entry("phase", phase.name()), Map.entry("before", before), Map.entry("after", after),
                    Map.entry("exact", exact ? 1 : 0), Map.entry("physicalOutput", physicalOutput ? 1 : 0),
                    Map.entry("marketName", marketName), Map.entry("industryName", industryName)));
        }

        static Investment decode(String raw) {
            var fields = CoopJson.parseObject(raw);
            return new Investment((String) fields.get("id"), (String) fields.get("player"),
                    (String) fields.get("market"), (String) fields.get("industry"),
                    ((Number) fields.get("points")).intValue(), Phase.valueOf((String) fields.get("phase")),
                    readSupply(fields.get("before")), readSupply(fields.get("after")),
                    fields.get("exact") instanceof Number marker && marker.intValue() == 1,
                    fields.get("physicalOutput") instanceof Number physical && physical.intValue() == 1,
                    (String) fields.getOrDefault("marketName", ""), (String) fields.getOrDefault("industryName", ""));
        }

        private static Map<String, Integer> readSupply(Object encoded) {
            var supply = new TreeMap<String, Integer>();
            CoopNexCommandLedger.map(encoded).forEach((key, amount) -> supply.put(key, ((Number) amount).intValue()));
            return Collections.unmodifiableMap(supply);
        }
    }

    private record Quote(MarketAPI market, Industry industry, int points, String version) {
        boolean same(MarketAPI market, Industry industry, int points) {
            return this.market == market && this.industry == industry && this.points == points;
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final NativeIndustryOutputs outputs;
    private final Map<String, String> entries;
    private final Map<String, MarketAPI> marketPins;
    private final Map<String, Industry> industryPins;
    private final Map<String, Map<String, Quote>> quotes = new LinkedHashMap<>();
    private final BiPredicate<String, MarketAPI> nearby;

    NativeIndustryInvestments(SectorAPI sector, String host, CareerTransfers transfers) {
        this(sector, transfers, (player, market) -> NativeCareerMissions.near(
                player.equals(host) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(player),
                market.getPrimaryEntity()));
    }

    NativeIndustryInvestments(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, MarketAPI> nearby) {
        this.sector = sector;
        this.transfers = transfers;
        outputs = new NativeIndustryOutputs(sector, transfers);
        this.nearby = nearby;
        var data = sector.getPersistentData();
        entries = CareerBoard.table(data, "industryInvestments");
        marketPins = references(data, MARKET_PINS);
        industryPins = references(data, INDUSTRY_PINS);
    }

    @SuppressWarnings("unchecked")
    private static <T> Map<String, T> references(Map<String, Object> data, String key) {
        return (Map<String, T>) data.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
    }

    void clearOffers() {
        quotes.clear();
    }

    static boolean handles(String id) {
        return id.startsWith(QUOTE) || id.startsWith(RECEIPT) || NativeIndustryOutputs.handles(id);
    }

    private static boolean owned(MarketAPI market) {
        return market != null && market.isPlayerOwned() && market.isInEconomy() && !market.isPlanetConditionMarketOnly()
                && market.getMemoryWithoutUpdate() != null;
    }

    private static int quote(Industry industry) {
        if (industry == null || !industry.isFunctional() || industry.isBuilding()
                || industry.isHidden() || industry.isImproved() || !industry.canImprove()
                || Float.compare(industry.getImproveBonusXP(), 0f) != 0) return 0;
        int points = industry.getImproveStoryPoints();
        return points > 0 && points <= MAX_POINTS ? points : 0;
    }

    private static String offerId(MarketAPI market, Industry industry) {
        return QUOTE + CareerBoard.hash(market.getId() + "|" + industry.getId());
    }

    private List<Investment> investments() {
        return entries.values().stream().map(Investment::decode).toList();
    }

    private static boolean active(Phase phase) {
        return phase == Phase.PAYMENT || phase == Phase.APPLYING;
    }

    List<Card> cards(String player) {
        var economy = sector.getEconomy();
        var prior = quotes.remove(player);
        if (economy == null) return outputs.cards(player);
        Map<String, Quote> offered = new LinkedHashMap<>();
        var rows = new ArrayList<Card>();
        var investments = investments();
        var busy = investments.stream().filter(entry -> active(entry.phase)).map(Investment::market).toList();
        for (var market : economy.getMarketsCopy()) {
            if (!owned(market) || economy.getMarket(market.getId()) != market
                    || busy.contains(market.getId()) || !nearby.test(player, market)) continue;
            for (var industry : market.getIndustries()) {
                int points = quote(industry);
                if (points == 0 || market.getIndustry(industry.getId()) != industry) continue;
                String id = offerId(market, industry);
                var previous = prior == null ? null : prior.get(id);
                var next = previous != null && previous.same(market, industry, points) ? previous
                        : new Quote(market, industry, points, UUID.randomUUID().toString());
                offered.put(id, next);
                rows.add(offer(player, next));
            }
        }
        if (!offered.isEmpty()) quotes.put(player, offered);
        for (var entry : investments) {
            if (!entry.player.equals(player)) continue;
            rows.add(receipt(entry));
            if (entry.phase == Phase.READY || entry.phase == Phase.RECEIVED) rows.addAll(supplyPages(entry));
        }
        rows.addAll(outputs.cards(player));
        return rows;
    }

    private static Card offer(String player, Quote quote) {
        var market = quote.market;
        var industry = quote.industry;
        String detail = CoopTechMining.supports(industry)
                ? "以个人故事点完成原版改良。下一批非空原生采掘实物归你领取，之后复归殖民地集散港。"
                : "从你的故事点支付。改良后的产能由殖民地市场使用。";
        return Card.of(offerId(market, industry), 11, label(market.getName(), market.getId()) + " · "
                + label(industry.getCurrentName(), industry.getId()),
                detail, player, market.getId(), "可投资", quote.version,
                List.of(new Choice("IMPROVE", "投入 " + quote.points + " 故事点")));
    }

    private Card receipt(Investment entry) {
        var legacyMarket = entry.exact ? null : market(entry.market);
        var legacyIndustry = legacyMarket == null ? null : legacyMarket.getIndustry(entry.industry);
        String name = label(legacyMarket == null ? entry.marketName : legacyMarket.getName(), entry.market)
                + " · " + label(legacyIndustry == null ? entry.industryName : legacyIndustry.getCurrentName(), entry.industry);
        String state = switch (entry.phase) {
            case PAYMENT -> "等待个人故事点支付";
            case APPLYING -> "房主正在应用原生改良";
            case READY -> "产能回执待确认";
            case RECEIVED -> "产能回执已确认";
            case REFUND -> switch (transfers.status(entry.effect("refund"))) {
                case "APPLIED" -> "故事点已退回";
                case "PENDING" -> "故事点待退回";
                default -> "退回待核对";
            };
            case REFUSED -> "故事点扣除未完成";
            case REVIEW -> "等待核对投资状态";
        };
        String detail = "" + entry.points + " 故事点 · 原生行动 " + entry.id;
        return Card.of(RECEIPT + entry.id, 11, name, detail, entry.player, entry.market, state,
                entry.phase.name(), switch (entry.phase) {
                    case READY -> List.of(new Choice("RECEIVE", "确认产能回执"));
                    case REVIEW -> List.of(new Choice("RECHECK", "核对原市场、改良和故事点"));
                    case REFUND -> "APPLIED".equals(transfers.status(entry.effect("refund"))) ? List.of()
                            : List.of(new Choice("RECHECK", "核对原退款"));
                    default -> List.of();
                });
    }

    private static List<Card> supplyPages(Investment entry) {
        var ids = new java.util.TreeSet<>(entry.before.keySet());
        ids.addAll(entry.after.keySet());
        var lines = ids.stream().map(id -> label(id, id) + " " + entry.before.getOrDefault(id, 0) + " → " + entry.after.getOrDefault(id, 0)).toList();
        var cards = new ArrayList<Card>();
        for (int start = 0; start < lines.size(); start += 8) {
            int page = start / 8 + 1;
            cards.add(Card.of(RECEIPT + entry.id + ".supply." + page, 11, "市场供给变化 · 第 " + page + " 页",
                    String.join(" · ", lines.subList(start, Math.min(start + 8, lines.size()))),
                    entry.player, entry.market, "原生供给回执", entry.phase.name(), List.of()));
        }
        return cards;
    }

    String execute(String player, Card card, String choice) {
        if (!player.equals(card.owner())) return "这份产业行动属于其他玩家";
        if (NativeIndustryOutputs.handles(card.id())) return outputs.execute(player, card, choice);
        if (card.id().startsWith(RECEIPT) && "RECHECK".equals(choice)) {
            String raw = entries.get(card.id().substring(RECEIPT.length()));
            if (raw == null) return "产业回执已变化";
            var entry = Investment.decode(raw);
            if (!entry.player.equals(player) || !receipt(entry).equals(card)
                    || entry.phase != Phase.REVIEW && entry.phase != Phase.REFUND) return "产业回执已变化";
            return review(entry);
        }
        if (card.id().startsWith(RECEIPT) && choice.equals("RECEIVE")) {
            String raw = entries.get(card.id().substring(RECEIPT.length()));
            if (raw == null) return "产业回执已变化";
            var entry = Investment.decode(raw);
            if (!entry.player.equals(player) || entry.phase != Phase.READY) return "产业回执已变化";
            store(entry.with(Phase.RECEIVED, entry.before, entry.after));
            return "已保存个人产能回执";
        }
        if (!card.id().startsWith(QUOTE) || !choice.equals("IMPROVE")) return "产业行动已变化";
        var offer = quotes.getOrDefault(player, Map.of()).get(card.id());
        var market = market(card.target());
        if (offer == null || market != offer.market || !owned(market) || !nearby.test(player, market) || investments().stream()
                .anyMatch(entry -> entry.market.equals(market.getId()) && active(entry.phase))) return "产业状态已变化";
        var industry = market.getIndustry(offer.industry.getId());
        int points = quote(industry);
        if (!offer.same(market, industry, points) || points == 0
                || !offer(player, offer).revision().equals(card.revision())) return "产业报价已变化";
        String id = UUID.randomUUID().toString();
        marketPins.put(id, market);
        industryPins.put(id, industry);
        store(new Investment(id, player, market.getId(), industry.getId(), points, Phase.PAYMENT, Map.of(), Map.of(),
                true, CoopTechMining.supports(industry), label(market.getName(), market.getId()),
                label(industry.getCurrentName(), industry.getId())));
        quotes.remove(player);
        return "个人投资已登记，等待故事点支付";
    }

    private CareerTransfers.Effect debit(Investment entry) {
        return new CareerTransfers.Effect(entry.effect("pay"), entry.player, "STORY", "", "联机殖民地产业改良", -entry.points);
    }

    private CareerTransfers.Effect refund(Investment entry) {
        return new CareerTransfers.Effect(entry.effect("refund"), entry.player, "STORY", "", "", entry.points);
    }

    private String review(Investment entry) {
        if (entry.phase == Phase.REFUND) {
            transfers.recheck(refund(entry));
            return "已请求核对原故事点退款";
        }
        var fee = debit(entry);
        if (!transfers.isQueued(fee.id()) || "REFUSED".equals(transfers.status(fee.id()))) {
            store(entry.with(Phase.REFUSED, entry.before, entry.after));
            return "原账未扣款，已结束本单";
        }
        if (!"APPLIED".equals(transfers.status(fee.id()))) {
            transfers.recheck(fee);
            store(entry.with(Phase.PAYMENT, entry.before, entry.after));
            return "已复核原故事点回执";
        }
        var market = market(entry.market);
        var original = target(entry, market);
        if (original == null) return "原市场或产业身份仍待核对";
        String marker = MARKER + CareerBoard.hash(entry.industry);
        if (Objects.equals(entry.id, market.getMemoryWithoutUpdate().get(marker))) {
            store(entry.with(Phase.APPLYING, entry.before, entry.after));
        } else if (!original.isImproved() && !market.getMemoryWithoutUpdate().contains(marker)) {
            store(entry.with(Phase.REFUND, entry.before, entry.after));
        } else return "原产业改良结果仍有争议";
        return "已接回原产业行动";
    }

    void advance() {
        for (var entry : investments()) {
            switch (entry.phase) {
                case PAYMENT -> {
                    var fee = debit(entry);
                    if (!transfers.isQueued(fee.id())) {
                        if (entry.exact && quote(target(entry, market(entry.market))) != entry.points) {
                            store(entry.with(Phase.REFUSED, Map.of(), Map.of()));
                            continue;
                        }
                        transfers.queue(fee);
                    }
                    switch (transfers.status(fee.id())) {
                        case "APPLIED" -> tryApply(entry);
                        case "REFUSED" -> store(entry.with(Phase.REFUSED, Map.of(), Map.of()));
                        case "REVIEW" -> store(entry.with(Phase.REVIEW, Map.of(), Map.of()));
                        default -> { }
                    }
                }
                case APPLYING -> tryApply(entry);
                case REFUND -> {
                    var refund = refund(entry);
                    if (!transfers.isQueued(refund.id())) transfers.queue(refund);
                }
                default -> { }
            }
        }
        outputs.advance();
    }

    private void tryApply(Investment entry) {
        try {
            apply(entry);
        } catch (RuntimeException | LinkageError failure) {
            var written = Investment.decode(entries.get(entry.id));
            store(written.with(Phase.REVIEW, written.before, written.after));
            CoopLog.warn(NativeIndustryInvestments.class, "Native industry investment requires review " + entry.id, failure);
        }
    }

    private void apply(Investment entry) {
        var market = market(entry.market);
        var industry = target(entry, market);
        if (industry == null) {
            var phase = entry.phase == Phase.PAYMENT ? Phase.REFUND : Phase.REVIEW;
            store(entry.with(phase, entry.before, entry.after));
            return;
        }
        String marker = MARKER + CareerBoard.hash(entry.industry);
        var memory = market.getMemoryWithoutUpdate();
        boolean ownMark = Objects.equals(entry.id, memory.get(marker));
        if (entry.phase == Phase.APPLYING && ownMark && industry.isImproved()) {
            finishImprovement(entry, market, industry);
            return;
        }
        if (entry.phase == Phase.APPLYING && !ownMark) {
            store(entry.with(Phase.REVIEW, entry.before, entry.after));
            return;
        }
        if (quote(industry) != entry.points) {
            store(entry.with(Phase.REFUND, Map.of(), Map.of()));
            return;
        }
        var applying = entry.with(Phase.APPLYING, supply(industry), Map.of());
        store(applying);
        memory.set(marker, entry.id);
        if (entry.physicalOutput && !(industry instanceof CoopTechMining)) {
            var installed = CoopTechMining.adopt(market, industry);
            if (installed == null) {
                store(applying.with(Phase.REFUND, applying.before, Map.of()));
                return;
            }
            industry = installed;
            industryPins.put(entry.id, installed);
        }
        industry.setImproved(true);
        if (industry.isImproved()) {
            finishImprovement(applying, market, industry);
        } else {
            store(applying.with(Phase.REFUND, applying.before, Map.of()));
        }
    }

    private void finishImprovement(Investment entry, MarketAPI market, Industry industry) {
        market.reapplyIndustries();
        if (entry.physicalOutput && industry instanceof CoopTechMining source) {
            outputs.reserve(entry.id, entry.player, market, source);
        }
        store(entry.with(Phase.READY, entry.before, supply(industry)));
    }

    private Industry target(Investment entry, MarketAPI market) {
        if (!owned(market)) return null;
        var industry = market.getIndustry(entry.industry);
        if (entry.exact && (marketPins.get(entry.id) != market || industryPins.get(entry.id) != industry)) return null;
        return industry;
    }

    private MarketAPI market(String id) {
        var economy = sector.getEconomy();
        return economy == null ? null : economy.getMarket(id);
    }

    private static Map<String, Integer> supply(Industry industry) {
        var values = new TreeMap<String, Integer>();
        for (var commodity : industry.getAllSupply()) {
            int level = commodity.getQuantity().getModifiedInt();
            String id = commodity.getCommodityId();
            if (level > 0 && !id.isBlank()) values.put(id, level);
        }
        return Collections.unmodifiableMap(values);
    }

    private void store(Investment entry) {
        entries.put(entry.id, entry.encode());
        if (!active(entry.phase) && entry.phase != Phase.REVIEW) {
            marketPins.remove(entry.id);
            industryPins.remove(entry.id);
        }
    }

    private static String label(String value, String fallback) {
        String text = value == null || value.isBlank() ? fallback : value;
        text = text.replace('\0', ' ').replace('\n', ' ').replace('\r', ' ');
        return text.substring(0, Math.min(160, text.length()));
    }
}
