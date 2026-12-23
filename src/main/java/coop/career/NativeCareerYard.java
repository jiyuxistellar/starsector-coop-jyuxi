package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionProductionAPI;
import com.fs.starfarer.api.campaign.FactionProductionAPI.ProductionItemType;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import coop.fleet.CoopGuestMirrorHandle;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;

import java.util.*;
import java.util.function.Supplier;

final class NativeCareerYard implements CareerOrders.Yard {
    private static final int PAGE_SIZE = 8;
    private static final int MAX_UNITS = 100;
    private static final int MAX_PRICE = 100_000_000;

    private record Shop(String player, String market) {}
    private record Product(ProductionItemType type, String item) {
        boolean indivisible() {
            return type == ProductionItemType.SHIP;
        }
    }
    private record Draft(Product product, Map<String, Integer> allocation, String selected) {
        Draft {
            allocation = Collections.unmodifiableMap(new TreeMap<>(allocation));
        }

        int units() {
            return allocation.values().stream().mapToInt(Integer::intValue).sum();
        }

        Draft select(String player) {
            Map<String, Integer> next = product.indivisible() ? Map.of(player, 1) : allocation;
            return new Draft(product, next, player);
        }

        Draft adjust(int delta) {
            var next = new TreeMap<>(allocation);
            int count = next.getOrDefault(selected, 0) + delta;
            if (count == 0) next.remove(selected);
            else next.put(selected, count);
            return new Draft(product, next, selected);
        }
    }

    private CareerContactHulls contactHulls;
    void attach(CareerContactHulls contactHulls){this.contactHulls=contactHulls;}
    @Override public boolean ready(CareerOrders.Order order){return ContactProduction.BATCH.equals(order.type())?contactHulls!=null && contactHulls.production.delivered(order.id()):CareerContactHulls.handles(order) || ready(order.started());}

    @Override public boolean failed(CareerOrders.Order order){return ContactProduction.BATCH.equals(order.type()) && contactHulls!=null && contactHulls.production.failed(order.id());}

    private final SectorAPI sector;
    private final String host;
    private final CareerOrders orders;
    private final Supplier<Map<String, String>> participants;
    private final Map<Shop, Integer> pages = new HashMap<>();
    private final Map<Shop, Draft> drafts = new HashMap<>();

    NativeCareerYard(SectorAPI sector, String host, CareerOrders orders,
                     Supplier<Map<String, String>> participants) {
        this.sector = sector;
        this.host = host;
        this.orders = orders;
        this.participants = participants;
    }

    private boolean eligible(MarketAPI market) {
        if (market == null || !market.isPlayerOwned() || !market.isInEconomy()) return false;
        for (String id : List.of(Industries.HEAVYINDUSTRY, Industries.ORBITALWORKS)) {
            var industry = market.getIndustry(id);
            if (industry != null && industry.isFunctional()) return true;
        }
        return false;
    }

    private boolean near(String player, MarketAPI market) {
        return market != null && NativeCareerMissions.near(
                player.equals(host) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(player),
                market.getPrimaryEntity());
    }

    @Override
    public boolean ready(long time) {
        return sector.getClock().getElapsedDaysSince(time) >= CustomProductionContract.PROD_DAYS;
    }

    private static final class Fabricator extends CustomProductionContract {
        CareerOrders.Manifest build(MarketAPI at, FactionProductionAPI plan, long seed, Product product, int units) {
            market = at;
            genRandom = new Random(seed);
            convertProdToCargo(plan);
            var cargo = data.data.get("Order manifest");
            if (product.indivisible()) {
                var produced = cargo.getMothballedShips().getMembersListCopy();
                if (produced.size() != 1) throw new IllegalStateException("native ship count");
                var member = produced.get(0);
                return new CareerOrders.Manifest(member.getId(),
                        coop.rewards.CoopSharedRewardService.encodeCareerShip(member));
            }

            int actual = product.type == ProductionItemType.WEAPON
                    ? cargo.getNumWeapons(product.item) : cargo.getNumFighters(product.item);
            if (actual != units) throw new IllegalStateException("native production quantity");
            return new CareerOrders.Manifest("", "");
        }
    }

    @Override
    public CareerOrders.Manifest produce(CareerOrders.Order order) {
        if(ContactProduction.BATCH.equals(order.type()))return contactHulls.production.purchase(order);
        if(CareerContactHulls.handles(order))return contactHulls.purchase(order);
        var market = sector.getEconomy().getMarket(order.market());
        var product = new Product(ProductionItemType.valueOf(order.type()), order.item());
        if (!eligible(market) || !known(product)) throw new IllegalStateException("shipyard no longer eligible");
        var plan = productionPlan(product, order.units());
        if (plan == null || plan.getTotalCurrentCost() != order.price()) {
            throw new IllegalStateException("production quote changed");
        }
        return new Fabricator().build(market, plan, UUID.fromString(order.id()).getMostSignificantBits(),
                product, order.units());
    }

    private boolean known(Product product) {
        var faction = sector.getPlayerFaction();
        return switch (product.type) {
            case SHIP -> faction.knowsShip(product.item);
            case WEAPON -> faction.knowsWeapon(product.item);
            case FIGHTER -> faction.knowsFighter(product.item);
        };
    }

    private FactionProductionAPI productionPlan(Product product, int units) {
        var plan = sector.getPlayerFaction().getProduction().clone();
        plan.clear();
        return plan.addItem(product.type, product.item, units) ? plan : null;
    }

    private int price(Product product, int units) {
        if (units <= 0) return 0;
        var plan = productionPlan(product, units);
        return plan == null ? 0 : plan.getTotalCurrentCost();
    }

    private static String name(Product product) {
        var settings = Global.getSettings();
        return switch (product.type) {
            case SHIP -> settings.getHullSpec(product.item).getHullName();
            case WEAPON -> settings.getWeaponSpec(product.item).getWeaponName();
            case FIGHTER -> settings.getFighterWingSpec(product.item).getWingName();
        };
    }

    private List<Product> catalogue() {
        var faction = sector.getPlayerFaction();
        List<Product> result = new ArrayList<>();
        faction.getKnownShips().forEach(id -> result.add(new Product(ProductionItemType.SHIP, id)));
        faction.getKnownWeapons().forEach(id -> result.add(new Product(ProductionItemType.WEAPON, id)));
        faction.getKnownFighters().forEach(id -> result.add(new Product(ProductionItemType.FIGHTER, id)));
        result.sort(Comparator.comparing(Product::type).thenComparing(Product::item));
        return result;
    }

    private static String label(Map<String, String> room, String player, String viewer) {
        return viewer.equals(player) ? "你" : room.getOrDefault(player, player);
    }

    private static String allocationText(Map<String, Integer> allocation, Map<String, String> room, String viewer) {
        var text = new StringJoiner("，");
        allocation.forEach((player, count) -> text.add(label(room, player, viewer) + " ×" + count));
        return text.length() == 0 ? "尚未分配" : text.toString();
    }

    List<Card> cards(String player) {
        List<Card> result = new ArrayList<>();
        var room = participants.get();
        var economy = sector.getEconomy();
        if (economy != null) {
            for (var market : economy.getMarketsCopy()) {
                if (eligible(market) && near(player, market)) {
                    result.add(yardCard(player, market, room));
                }
            }
        }
        for (var order : orders.orders()) {
            result.add(orderCard(player, order, room));
        }
        return result;
    }

    private Card yardCard(String player, MarketAPI market, Map<String, String> room) {
        var shop = new Shop(player, market.getId());
        var draft = drafts.get(shop);
        if (draft == null) return catalogueCard(player, market, pages.getOrDefault(shop, -1));
        var choices = new ArrayList<Choice>();
        int units = draft.units();
        int quote = price(draft.product, units);
        for (String peer : room.keySet()) {
            if (!peer.equals(draft.selected)) {
                choices.add(new Choice("REC/" + CareerBoard.hash(peer), "选择 " + label(room, peer, player)));
            }
        }
        addQuantityChoices(choices, room, player, draft, units);
        if (units > 0 && quote > 0 && quote <= MAX_PRICE && room.keySet().containsAll(draft.allocation.keySet())) {
            choices.add(new Choice("CREATE", "确认接收方案并开放认购"));
        }
        choices.add(new Choice("BACK", "返回产物目录"));
        String detail = name(draft.product) + " ×" + units + " · 总价 " + quote + " · 接收 "
                + allocationText(draft.allocation, room, player) + " · 开工前全额可退";
        String revision = draft.product.type + "|" + draft.product.item + "|" + draft.selected + "|" + draft.allocation;
        return Card.of("yard." + market.getId(), 6, market.getName() + " · 联合生产", detail, player, market.getId(),
                "确认接收方案", revision, choices);
    }

    private Card catalogueCard(String player, MarketAPI market, int requestedPage) {
        var choices = new ArrayList<Choice>();
        if (requestedPage < 0) choices.add(new Choice("SHOW", "选择产物"));
        else addCataloguePage(choices, requestedPage);
        String detail = "确认接收人与件数后开放认购。开工前撤单按原出资全额退还。";
        String revision = Integer.toString(requestedPage);
        return Card.of("yard." + market.getId(), 6, market.getName() + " · 联合生产", detail, player, market.getId(),
                "可订购", revision, choices);
    }

    private void addCataloguePage(List<Choice> choices, int requestedPage) {
        var catalogue = catalogue();
        int index = Math.min(requestedPage, Math.max(0, (catalogue.size() - 1) / PAGE_SIZE));
        if (index > 0) choices.add(new Choice("PREV", "上一页"));
        for (var product : catalogue.subList(index * PAGE_SIZE,
                Math.min((index + 1) * PAGE_SIZE, catalogue.size()))) {
            int quote = price(product, 1);
            if (quote > 0 && quote <= MAX_PRICE) {
                choices.add(new Choice("PICK/" + product.type + "/" + product.item,
                        name(product) + " · 单件 " + quote + " 信用点"));
            }
        }
        if ((index + 1) * PAGE_SIZE < catalogue.size()) choices.add(new Choice("NEXT", "下一页"));
        choices.add(new Choice("HIDE", "收起目录"));
    }

    private static void addQuantityChoices(List<Choice> choices, Map<String, String> room, String player, Draft draft, int units) {
        if (draft.product.indivisible() || !room.containsKey(draft.selected)) return;
        for (int delta : List.of(-10, -5, -1, 1, 5, 10)) {
            if (validQuantity(draft, units, delta)) {
                choices.add(new Choice("QTY/" + delta,
                        label(room, draft.selected, player) + " " + (delta > 0 ? "+" : "") + delta + " 件"));
            }
        }
    }

    private static boolean validQuantity(Draft draft, int units, int delta) {
        return draft.allocation.getOrDefault(draft.selected, 0) + delta >= 0 && units + delta <= MAX_UNITS;
    }

    private Card orderCard(String player, CareerOrders.Order order, Map<String, String> room) {
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(order.market());
        int remain = order.price() - orders.reserved(order);
        List<Choice> choices = new ArrayList<>();
        if (order.canFund()) {
            Set<Integer> amounts = new TreeSet<>();
            for (int percentage : List.of(10, 25, 40, 50, 60, 100)) {
                amounts.add((int) Math.min(remain, (long) order.price() * percentage / 100));
            }
            for (int amount : amounts) {
                if (amount > 0) choices.add(new Choice("PAY/" + amount, "认购 " + amount + " 信用点"));
            }
            if (player.equals(order.creator())) choices.add(new Choice("CANCEL", "撤单并按出资退款"));
        } else if (order.canClaim(player) && near(player, market)) {
            choices.add(new Choice("COLLECT", "领取本人产物 ×" + order.allocations().get(player)));
        }
        var payment = orders.payment(order, player);
        String receipts = switch (orders.receipt(order, player)) {
            case "PENDING" -> " · 本人交付等待入账";
            case "APPLIED" -> " · 本人已领取";
            case "REFUSED", "REVIEW" -> " · 本人交付须核对";
            default -> "";
        };
        String detail = "总价 " + order.price() + " · 待认购 " + remain
                + " · 我的认购 " + payment.pledged() + " / 已扣 " + payment.locked()
                + " / 可退 " + payment.refundable() + " / 实退 " + payment.refunded()
                + " · 接收 " + allocationText(order.allocations(), room, player)
                + " · 交付地 " + (market == null ? order.market() : market.getName())
                + " · 开单人可在开工前撤单，全额按原出资退款" + receipts;
        return Card.of("order." + order.id(), 6, order.name() + " ×" + order.units(), detail,
                order.creator(), order.market(), order.state(),
                order.pledges().size() + "|" + order.claims(), choices);
    }

    String execute(String player, Card card, String choice) {
        if (card.id().startsWith("order.")) return updateOrder(player, card, choice);
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(card.target());
        if (!eligible(market) || !near(player, market)) return "生产地点已变化";
        var shop = new Shop(player, market.getId());
        var draft = drafts.get(shop);
        if (choice.startsWith("PICK/")) return pickProduct(player, shop, choice);
        if (draft == null) {
            turnPage(shop, choice);
            return "生产方案已更新";
        }
        if (choice.equals("CREATE")) return openOrder(player, market, shop, draft);
        if (choice.equals("BACK")) drafts.remove(shop);
        if (choice.startsWith("REC/")) selectRecipient(shop, draft, choice.substring(4));
        if (choice.startsWith("QTY/")) adjustQuantity(shop, draft, choice);
        return "生产方案已更新";
    }

    private String updateOrder(String player, Card card, String choice) {
        var order = orders.get(card.id().substring(6));
        if (order == null) return "订单已更新";
        if (choice.startsWith("PAY/")) {
            return orders.pledge(order, player, Integer.parseInt(choice.substring(4)))
                    ? "已登记认购" : "认购额度已变化";
        }
        if (choice.equals("CANCEL")) orders.cancel(order, player);
        else if (choice.equals("COLLECT")) {
            var economy=sector.getEconomy();
            if(economy==null || !near(player,economy.getMarket(order.market())))return "请先返回订单的领取市场";
            orders.collect(order,player);
        }
        return "订单已更新";
    }

    private String pickProduct(String player, Shop shop, String choice) {
        String[] fields = choice.split("/", 3);
        var product = new Product(ProductionItemType.valueOf(fields[1]), fields[2]);
        if (!known(product)) return "蓝图已变化";
        drafts.put(shop, new Draft(product, Map.of(player, 1), player));
        return "生产方案已更新";
    }

    private void turnPage(Shop shop, String choice) {
        int index = pages.getOrDefault(shop, -1);
        pages.put(shop, switch (choice) {
            case "SHOW" -> 0;
            case "NEXT" -> index + 1;
            case "PREV" -> Math.max(0, index - 1);
            default -> -1;
        });
    }

    private void selectRecipient(Shop shop, Draft draft, String recipient) {
        for (String peer : participants.get().keySet()) {
            if (recipient.equals(CareerBoard.hash(peer))) {
                drafts.put(shop, draft.select(peer));
                break;
            }
        }
    }

    private void adjustQuantity(Shop shop, Draft draft, String choice) {
        int delta = Integer.parseInt(choice.substring(4));
        if (!draft.product.indivisible() && validQuantity(draft, draft.units(), delta)
                && participants.get().containsKey(draft.selected)) {
            drafts.put(shop, draft.adjust(delta));
        }
    }

    private String openOrder(String player, MarketAPI market, Shop shop, Draft draft) {
        int units = draft.units();
        int quote = price(draft.product, units);
        if (!known(draft.product) || quote <= 0 || quote > MAX_PRICE
                || !participants.get().keySet().containsAll(draft.allocation.keySet()) || sector.getClock() == null) {
            return "接收方案或报价已变化";
        }
        orders.open(market.getId(), draft.product.type.name(), draft.product.item, name(draft.product),
                units, quote, player, draft.allocation, sector.getClock().getTimestamp());
        drafts.remove(shop);
        return "订单已开放认购";
    }
}
