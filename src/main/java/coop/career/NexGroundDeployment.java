package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.compat.CoopNexCommandLedger;
import coop.compat.CoopNexPublicAccess;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Host-side payment, native deployment and survivor accounting for a guest's marines. */
final class NexGroundDeployment {
    static final String CARD_PREFIX = "nex-deploy.";
    private static final String NATIVE_BATTLE = "exerelin.campaign.intel.groundbattle.GroundBattleIntel";
    private static final String NATIVE_UNIT = "exerelin.campaign.intel.groundbattle.GroundUnit";
    private static final String MARINE_UNIT = "marine";
    private static final String HEAVY_UNIT = "heavy";
    private static final List<Integer> HEAVY_SIZES = List.of(1, 5, 10, 25, 50, 100, 200);
    private static final String BATTLE_REFS = "coop.career.nexGroundBattleRefs.v1";
    private static final String MOVE_ORDER = "coop.ground.moveOrder.v1";
    private static final String MOVE = "MOVE.";
    private static final String HOLD = "CANCEL_MOVE";
    static final String PREPARED_RETREAT = "coop.ground.preparedRetreat.v1";
    private static final String RESOLVED_RETREAT = "coop.ground.resolvedRetreat.v1";
    private static final String OWNER_TAG = "coop.ground.nativeSource.v1";
    private static final List<Integer> MARINE_COUNTS = List.of(25, 50, 100, 200);
    private static final int[] COUNT_STEPS = {-50, -10, -5, -1, 1, 5, 10, 50};
    private static final int PARTNER_PAGE_SIZE = 12;
    private static final String FORM_CARD = CARD_PREFIX + "transfer.";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, String> records;
    private final Map<String, IntelInfoPlugin> battleRefs;
    private final BooleanSupplier enabled;
    private final NexGroundFireSupport fireSupport;
    private final NexGroundLoot loot;
    private final Map<DraftKey, Integer> deploymentSizes = new java.util.HashMap<>();
    private final Map<String, FormationDraft> formationDrafts = new java.util.HashMap<>();
    private NexGuestInvasions sponsoredInvasions;
    private Object turnListener;
    private boolean listenerUnavailable;

    private record DraftKey(String actor, String battle, String industry, boolean heavy) {}
    private record FormationDraft(String origin, String recipient, int count, int page) {}

    private record Quote(String battle, String industry, int marines, int size, int equipment, int supplies, int turn, String faction,
                         boolean attacker, String source, Object nativeBattle, Object side, Object target,
                         CampaignFleetAPI fleet, FactionAPI factionObject) {
        String revision() {
            String legacy = CareerBoard.hash(CoopNexCommandLedger.json(
                    List.of(battle, industry, marines, supplies, turn, faction, attacker ? 1 : 0, source)));
            return equipment == 0 ? legacy : CareerBoard.hash(legacy + "|" + size + "|" + equipment);
        }
    }

    private record Order(String id, String actor, String battle, String industry, String quote,
                         int marines, int supplies, String state, String unit, int withdrawalTurn,
                         int refundedMarines, int size, int equipment, int returnedEquipment, boolean formed) {
        Map<String, Object> wire() {
            return Map.ofEntries(Map.entry("id", id), Map.entry("actor", actor), Map.entry("battle", battle),
                    Map.entry("industry", industry), Map.entry("quote", quote), Map.entry("marines", marines),
                    Map.entry("supplies", supplies), Map.entry("state", state), Map.entry("unit", unit),
                    Map.entry("withdrawalTurn", withdrawalTurn), Map.entry("refundedMarines", refundedMarines),
                    Map.entry("size",size), Map.entry("equipment",equipment), Map.entry("returnedEquipment",returnedEquipment),
                    Map.entry("formed", formed ? 1 : 0));
        }

        static Order parse(String value) {
            var row = CoopJson.parseObject(value);
            return new Order((String) row.get("id"), (String) row.get("actor"), (String) row.get("battle"),
                    (String) row.get("industry"), (String) row.get("quote"), integer(row, "marines"),
                    integer(row, "supplies"), (String) row.get("state"), (String) row.get("unit"),
                    integer(row, "withdrawalTurn"), integer(row, "refundedMarines"), ((Number)row.getOrDefault("size",row.get("marines"))).intValue(),
                    ((Number)row.getOrDefault("equipment",0)).intValue(), ((Number)row.getOrDefault("returnedEquipment",0)).intValue(),
                    ((Number) row.getOrDefault("formed", 0)).intValue() == 1);
        }

        private static int integer(Map<String, Object> row, String key) {
            return Math.toIntExact(((Number) row.get(key)).longValue());
        }

        Order change(String status) { return change(status, unit, withdrawalTurn, refundedMarines); }

        Order change(String status, String member, int turn, int survivors) {
            return new Order(id, actor, battle, industry, quote, marines, supplies, status, member, turn, survivors, size, equipment, returnedEquipment, formed);
        }

        Order retire(int survivors, int survivingEquipment) {
            return new Order(id, actor, battle, industry, quote, marines, supplies, "RETIRING", unit, withdrawalTurn,
                    survivors, size, equipment, survivingEquipment, formed);
        }

        NexGroundFormation.Stock limit() { return new NexGroundFormation.Stock(marines, equipment); }

        Order formation(String key, String member, NexGroundFormation.Stock limit, int cost, int size) {
            return new Order(key, actor, battle, industry, quote, limit.marines(), cost, "DEPLOYED", member, 0,
                    0, size, limit.weapons(), 0, true);
        }
    }

    NexGroundDeployment(SectorAPI sector, String host, CareerTransfers transfers) {
        this(sector, host, transfers, NexGroundDeployment::nexEnabled);
    }

    @SuppressWarnings("unchecked")
    NexGroundDeployment(SectorAPI sector, String host, CareerTransfers transfers, BooleanSupplier enabled) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.enabled = enabled;
        var save = sector.getPersistentData();
        records = CareerBoard.table(save, "nexGroundDeployment");
        fireSupport = new NexGroundFireSupport(sector, transfers, this::firePosition);
        loot = new NexGroundLoot(save, transfers);
        battleRefs = (Map<String, IntelInfoPlugin>) save.computeIfAbsent(BATTLE_REFS,
                ignored -> new LinkedHashMap<String, IntelInfoPlugin>());
    }

    void attachSponsoredInvasions(NexGuestInvasions orders) {
        sponsoredInvasions = orders;
        if (enabled.getAsBoolean()) ensureTurnListener();
    }

    List<Card> cards(String actor, Map<String, IntelInfoPlugin> active) {
        if (host.equals(actor) || !enabled.getAsBoolean() || !ensureTurnListener()) return List.of();
        try {
            var rows = new ArrayList<Card>(fireSupport.cards(actor));
            rows.addAll(loot.cards(actor));
            var present = orders();
            for (int index = present.size() - 1; index >= 0; index--) {
                var order = present.get(index);
                if (actor.equals(order.actor())) rows.addAll(status(order));
            }
            var draft = formationDrafts.get(actor);
            if (draft != null) {
                var card = formationCard(actor, draft);
                if (card != null) rows.add(card);
                else formationDrafts.remove(actor);
            }
            boolean mayDeploy = present.stream().noneMatch(order -> order.actor().equals(actor) && ordering(order));
            for (var entry : active.entrySet()) {
                IntelInfoPlugin intel = entry.getValue();
                if (!isBattle(intel) || !open(intel)) continue;
                var siege = siegeCard(actor, entry.getKey(), intel, present);
                if (siege != null) rows.add(siege);
                if (mayDeploy) addIndustryCards(rows, actor, entry.getKey(), intel);
            }
            return rows;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Nex ground card is unavailable: " + ex.getClass().getSimpleName());
            return List.of();
        }
    }

    private Card siegeCard(String actor, String id, IntelInfoPlugin intel, List<Order> present) throws ReflectiveOperationException {
        var market = (MarketAPI) invoke(intel, "getMarket");
        var controls = fireSupport.siegeControls(actor, NexGroundFireSupport.BATTLE_KEY + id, orbitalPosition(actor, id, intel, present));
        if (controls.isEmpty()) return null;
        return Card.of(CARD_PREFIX + NexGroundFireSupport.BATTLE_KEY + id, 10, "围攻轰炸 · " + label(market.getName()),
                "回合 " + turn(intel) + " · 由本人舰队消耗燃料", actor, market.getId(), "轨道支援", id, controls);
    }

    private void addIndustryCards(List<Card> rows, String actor, String battleId, IntelInfoPlugin intel)
            throws ReflectiveOperationException {
        for (Object industry : list(invoke(intel, "getIndustries"))) {
            var card = industryCard(actor, battleId, intel, industry);
            if (card != null) rows.add(card);
        }
    }

    private Card industryCard(String actor, String battleId, IntelInfoPlugin intel, Object industry)
            throws ReflectiveOperationException {
        String target = industryId(industry);
        var actions = new ArrayList<Choice>();
        var revisions = new ArrayList<String>();
        for (int count : MARINE_COUNTS) {
            Quote quote = quote(actor, battleId, intel, target, count, false);
            if (quote == null) continue;
            actions.add(new Choice("MUSTER." + count, "部署 " + count + " 名陆战队，耗费 " + quote.supplies() + " 补给"));
            revisions.add(quote.revision());
        }
        for (int size : HEAVY_SIZES) {
            var quote = quote(actor, battleId, intel, target, size, true);
            if (quote == null) continue;
            actions.add(new Choice("HEAVY." + size, "部署重装部队 · " + quote.marines() + " 陆战队、" + quote.equipment()
                    + " 重型武器、" + quote.supplies() + " 补给"));
            revisions.add(quote.revision());
        }
        for (boolean heavy : List.of(false, true)) {
            int count = selectedSize(actor, battleId, target, intel, heavy);
            if (count == 0) continue;
            String group = heavy ? "重装" : "陆战队";
            var selected = quote(actor, battleId, intel, target, count, heavy);
            revisions.add(group + "=" + count);
            if (selected != null && !(heavy ? HEAVY_SIZES : MARINE_COUNTS).contains(count)) {
                actions.add(new Choice((heavy ? "HEAVY." : "MUSTER.") + count,
                        "部署 " + count + " " + group + " · " + selected.marines() + " 人 · "
                                + selected.equipment() + " 重型武器 · " + selected.supplies() + " 补给"));
                revisions.add(selected.revision());
            }
            for (int step : COUNT_STEPS) {
                if (quote(actor, battleId, intel, target, count + step, heavy) != null) {
                    actions.add(new Choice("COUNT." + (heavy ? "H." : "M.") + (count + step),
                            group + " " + count + " → " + (count + step)));
                }
            }
        }
        if (actions.isEmpty()) return null;
        var market = (MarketAPI) invoke(intel, "getMarket");
        return Card.of(CARD_PREFIX + battleId + "." + target, 10,
                label(market.getName()) + "：" + label(invoke(industry, "getName")),
                "回合 " + turn(intel) + " · " + occupyingFaction(industry, intel)
                        + " · 当前人数 " + selectedSize(actor, battleId, target, intel, false)
                        + " · 当前重装编制 " + selectedSize(actor, battleId, target, intel, true),
                actor, target, "可部署", String.join(",", revisions), actions);
    }

    private int selectedSize(String actor, String battle, String site, IntelInfoPlugin intel, boolean heavy)
            throws ReflectiveOperationException {
        var sizing = invoke(intel, "getUnitSize");
        String type = heavy ? HEAVY_UNIT : MARINE_UNIT;
        int min = ((Number) invoke(sizing, "getMinSizeForType", type)).intValue();
        int max = ((Number) invoke(sizing, "getMaxSizeForType", type)).intValue();
        int wanted = deploymentSizes.getOrDefault(new DraftKey(actor, battle, site, heavy), heavy ? 10 : 25);
        if (quote(actor, battle, intel, site, Math.min(max, Math.max(min, wanted)), heavy) != null) return Math.min(max, Math.max(min, wanted));
        return quote(actor, battle, intel, site, min, heavy) == null ? 0 : min;
    }

    private List<Card> status(Order order) throws ReflectiveOperationException {
        var battle = battleRefs.get(order.battle());
        Object unit = unit(battle, order.unit());
        int marines = unit == null ? order.refundedMarines() : marines(unit);
        int arms = unit == null ? order.returnedEquipment() : equipment(unit);
        Object location = unit == null ? null : invoke(unit, "getLocation");
        String site = location == null ? order.industry() : Objects.toString(industryId(location), order.industry());
        String place = location == null ? site : label(invoke(location, "getName"));
        int turn = battle == null ? 0 : turn(battle);
        boolean enrolled = !order.unit().isEmpty();
        var detail = new ArrayList<String>();
        if (turn > 0) detail.add("回合 " + turn);
        detail.add(enrolled ? "陆战队 " + marines + "/" + order.marines() : "计划派遣 " + order.marines() + " 名陆战队");
        if (order.equipment() > 0) detail.add("重型武器 " + arms + "/" + order.equipment());
        if (unit != null || "RETURNED".equals(order.state()) || "LOST".equals(order.state())
                || "RETIRING".equals(order.state()) || "DELIVERING".equals(order.state()))
            detail.add("累计阵亡 " + Math.max(0, order.marines() - marines));
        if (unit != null) {
            detail.add("士气 " + Math.round(((Number) invoke(unit, "getMorale")).floatValue() * 100) + "%");
            detail.add(location == null ? "未在地面" : occupyingFaction(location, battle));
        }
        boolean held = "DEPLOYED".equals(order.state()) && ownsUnit(order,unit) && open(battle)
                && inRange(order.actor(), battle) && hasMovement(unit, battle);
        var actions = new ArrayList<Choice>();
        if (held) actions.add(new Choice("WITHDRAW", "撤回幸存陆战队"));
        addMovementChoices(order, battle, unit, actions);
        try {
            if ("DEPLOYED".equals(order.state())) actions.addAll(fireSupport.choices(order.actor(), order.id()));
            addFormationChoices(order, battle, unit, actions);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Nex orbital support unavailable: " + ex.getClass().getSimpleName());
        }
        return unitPages(order.id(), "地面部队 · " + place, String.join(" · ", detail), order.actor(),
                site, stateLabel(order.state()), order.state() + "|" + marines + "|" + arms + "|" + turn + "|" + site, actions);
    }

    private void addMovementChoices(Order order, IntelInfoPlugin battle, Object unit, List<Choice> actions)
            throws ReflectiveOperationException {
        if (!formationReady(order, battle, unit)) return;
        var destination = invoke(unit, "getDestination");
        if (destination != null) {
            if (approvedMove(battle, unit, destination)) actions.add(new Choice(HOLD, "取消本回合调动"));
            return;
        }
        if (!hasMovement(unit, battle)) return;
        var present = invoke(unit, "getLocation");
        for (Object site : list(invoke(battle, "getIndustries"))) {
            String id = industryId(site);
            if (site != present && id != null) actions.add(new Choice(MOVE + CareerBoard.hash(id), "移动至 " + label(invoke(site, "getName"))));
        }
    }

    private String move(String actor, Card card, String action) throws ReflectiveOperationException {
        var order = find(unitOrderId(card));
        if (order == null || !actor.equals(order.actor()) || !status(order).contains(card)) return "部队、回合或调动目标已变化";
        var battle = battleRefs.get(order.battle());
        var unit = unit(battle, order.unit());
        if (!formationReady(order, battle, unit)) return "不能调动该部队";
        var data = nativeData(unit);
        var destination = invoke(unit, "getDestination");
        if (HOLD.equals(action)) {
            if (destination == null || !approvedMove(battle, unit, destination)) return "没有待取消的本人调动";
            invoke(unit, "cancelMove");
            data.remove(MOVE_ORDER);
            return "已撤销本回合调动";
        }
        if (destination != null || !hasMovement(unit, battle)) return "原回合移动点或调动条件已变化";
        var present = invoke(unit, "getLocation");
        Object target = null;
        for (Object site : list(invoke(battle, "getIndustries"))) {
            String id = industryId(site);
            if (site == present || id == null || !action.equals(MOVE + CareerBoard.hash(id))) continue;
            if (target != null) return "原产业存在冲突";
            target = site;
        }
        if (target == null) return "原产业已变化";
        rebindOwnedUnit(order, unit);
        data.put(MOVE_ORDER, turn(battle) + ":" + industryId(target));
        invoke(unit, "setDestination", target);
        if (invoke(unit, "getDestination") == target) return "已登记本人部队的原生调动";
        data.remove(MOVE_ORDER);
        return "原生调动未确认";
    }

    private static boolean approvedMove(Object battle, Object unit, Object destination) throws ReflectiveOperationException {
        return (turn(battle) + ":" + industryId(destination)).equals(nativeData(unit).get(MOVE_ORDER));
    }

    static List<Card> unitPages(String id, String title, String detail, String actor, String site, String state,
                                String revision, List<Choice> actions) {
        var pages = new ArrayList<Card>();
        for (int start = 0; start < Math.max(1, actions.size()); start += 32) {
            int page = start / 32;
            String suffix = page == 0 ? "" : ".page." + page;
            pages.add(Card.of(CARD_PREFIX + "order." + id + suffix, 10, title + (page == 0 ? "" : " · 第 " + (page + 1) + " 页"),
                    detail, actor, site, state, revision, actions.subList(start, Math.min(start + 32, actions.size()))));
        }
        return pages;
    }

    private static String unitOrderId(Card card) {
        String id = card.id().substring((CARD_PREFIX + "order.").length());
        int page = id.indexOf(".page.");
        return page < 0 ? id : id.substring(0, page);
    }

    private void addFormationChoices(Order order, IntelInfoPlugin battle, Object unit, List<Choice> actions)
            throws ReflectiveOperationException {
        if (!formationReady(order, battle, unit)) return;
        var others = formations(order);
        if (formationLayout(unit, null, NexGroundFormation.SPLIT, order.actor(), others.size()) != null)
            actions.add(new Choice(NexGroundFormation.SPLIT, "将本人部队拆成两支"));
        if (!transferPartners(order, battle, unit).isEmpty())
            actions.add(new Choice("TRANSFER_OPEN", "按人数调拨给另一支本人部队"));
        for (var other : others) {
            if (other.id().equals(order.id())) continue;
            Object second = unit(battle, other.unit());
            if (!formationReady(other, battle, second)) continue;
            for (String action : List.of(NexGroundFormation.MERGE, NexGroundFormation.REBALANCE)) {
                if (formationLayout(unit, second, action, order.actor(), others.size()) == null) continue;
                String label = action.equals(NexGroundFormation.MERGE) ? "合并同地部队" : "重新调配同地部队";
                actions.add(new Choice(action + "." + other.id(), label + " · " + label(invoke(second, "getName"))));
            }
        }
    }

    private List<Order> formations(Order order) {
        return orders().stream().filter(candidate -> order.actor().equals(candidate.actor())
                && order.battle().equals(candidate.battle()) && isOpen(candidate)).toList();
    }

    private boolean formationReady(Order order, IntelInfoPlugin battle, Object unit) throws ReflectiveOperationException {
        if (!"DEPLOYED".equals(order.state()) || !ownsUnit(order, unit) || !open(battle)
                || !inRange(order.actor(), battle) || !paidDeployment(order)) return false;
        var side = eligibleSide(battle, actorFaction(order.actor(), battle));
        return side != null && side.equals(invoke(unit, "isAttacker"));
    }

    private NexGroundFormation.Layout formationLayout(Object first, Object second, String action, String actor,
                                                        int formations) throws ReflectiveOperationException {
        return (NexGroundFormation.Layout) invoke(formationAdapter(), "formation", first, second, action, actor, formations);
    }

    private static Class<?> formationAdapter() throws ClassNotFoundException {
        return Class.forName("coop.career.NexOwnedGroundUnit", false, NexGroundDeployment.class.getClassLoader());
    }

    private String form(String actor, String orderId, String action) throws ReflectiveOperationException {
        return form(actor, orderId, action, 0);
    }

    private String form(String actor, String orderId, String action, int exactCount) throws ReflectiveOperationException {
        var order = find(orderId);
        if (order == null || !actor.equals(order.actor())) return "部队归属已变化";
        boolean split = NexGroundFormation.SPLIT.equals(action);
        String kind = split ? action : action.substring(0, action.indexOf('.'));
        var other = split ? null : find(action.substring(kind.length() + 1));
        if (exactCount > 0) kind = NexGroundFormation.TRANSFER + exactCount;
        var battle = battleRefs.get(order.battle());
        Object first = unit(battle, order.unit());
        Object second = other == null ? null : unit(battle, other.unit());
        if (!formationReady(order, battle, first)
                || !split && (other == null || other.id().equals(orderId) || !actor.equals(other.actor())
                    || !order.battle().equals(other.battle()) || !formationReady(other, battle, second))) return "原部队不能调配";
        int count = formations(order).size();
        var layout = formationLayout(first, second, kind, actor, count);
        if (layout == null) return "部队人数、位置或回合已变化";
        var firstNow = livingStock(order, first);
        var secondNow = other == null ? null : livingStock(other, second);
        if (firstNow == null || other != null && secondNow == null) return "部队的人员或装备需要核账";

        String childId = split ? UUID.randomUUID().toString() : "";
        Object result = invoke(formationAdapter(), "applyFormation", first, second, kind, actor, count, childId, layout);
        if (result == null) return "原生部队状态已变化";
        if (split) {
            stamp(result, actor, ((CampaignFleetAPI) invoke(first, "getFleet")).getId());
            save(order.formation(order.id(), order.unit(), order.limit().minus(layout.second()), order.supplies(), unitSize(first)));
            save(order.formation(childId, nativeId(result), layout.second(), 0, unitSize(result)));
            return "两支部队仍由本人指挥，物资与人员已重新核对";
        }
        if (NexGroundFormation.MERGE.equals(kind)) {
            save(order.formation(order.id(), order.unit(), order.limit().plus(other.limit()), order.supplies()+other.supplies(), unitSize(first)));
            save(other.change("FORMED", "", 0, 0));
            return "已合并本人部队";
        }
        save(order.formation(order.id(), order.unit(), NexGroundFormation.revisedLimit(order.limit(), firstNow, layout.first()),
                order.supplies(), unitSize(first)));
        save(other.formation(other.id(), other.unit(), NexGroundFormation.revisedLimit(other.limit(), secondNow, layout.second()),
                other.supplies(), unitSize(second)));
        return "已调配本人部队的现存人员和装备";
    }

    private List<Order> transferPartners(Order first, IntelInfoPlugin battle, Object unit) throws ReflectiveOperationException {
        var partners = new ArrayList<Order>();
        for (var second : formations(first)) {
            if (first.id().equals(second.id())) continue;
            var other = unit(battle, second.unit());
            if (formationReady(second, battle, other)
                    && formationLayout(unit, other, NexGroundFormation.TRANSFER + 1, first.actor(), 0) != null) partners.add(second);
        }
        return partners;
    }

    private Card formationCard(String actor, FormationDraft draft) throws ReflectiveOperationException {
        var first = find(draft.origin());
        if (first == null || !actor.equals(first.actor())) return null;
        var battle = battleRefs.get(first.battle());
        var from = unit(battle, first.unit());
        if (!formationReady(first, battle, from)) return null;
        var partners = transferPartners(first, battle, from);
        if (partners.isEmpty()) return null;
        var options = new ArrayList<Choice>();
        int page = Math.max(0, Math.min(draft.page(), (partners.size() - 1) / PARTNER_PAGE_SIZE));
        String detail = label(invoke(from, "getName")) + " · 当前编制 " + unitSize(from);
        String revision = first.unit() + "|" + marines(from) + "|" + equipment(from) + "|" + turn(battle) + "|" + page;
        var second = partners.stream().filter(p -> p.id().equals(draft.recipient())).findFirst().orElse(null);
        if (second == null) {
            for (var partner : partners.subList(page * PARTNER_PAGE_SIZE, Math.min(partners.size(), (page + 1) * PARTNER_PAGE_SIZE))) {
                options.add(new Choice("TO." + partner.id(), "选择 " + label(invoke(unit(battle, partner.unit()), "getName"))));
            }
            if (page > 0) options.add(new Choice("PREV", "上一页"));
            if ((page + 1) * PARTNER_PAGE_SIZE < partners.size()) options.add(new Choice("NEXT", "下一页"));
        } else {
            var to = unit(battle, second.unit());
            int count = usableTransferCount(actor, from, to, draft.count());
            detail += " → " + label(invoke(to, "getName")) + " · 当前编制 " + unitSize(to) + " · 调拨 " + count + " 个编制";
            revision += "|" + second.unit() + "|" + marines(to) + "|" + equipment(to) + "|" + count;
            for (int step : COUNT_STEPS) if (count + step > 0
                    && usableTransferCount(actor, from, to, count + step) == count + step)
                options.add(new Choice("SIZE." + (count + step), "调整到 " + (count + step) + " 个编制"));
            options.add(new Choice("MOVE", "确认调拨 " + count + " 个编制"));
            options.add(new Choice("BACK", "重新选择接收部队"));
        }
        options.add(new Choice("CLOSE", "关闭调拨"));
        return Card.of(FORM_CARD + first.id(), 10, "同地部队精确调拨", detail, actor, first.id(), "待确认", revision, options);
    }

    private int usableTransferCount(String actor, Object from, Object to, int count) throws ReflectiveOperationException {
        return formationLayout(from, to, NexGroundFormation.TRANSFER + count, actor, 0) == null ? 1 : count;
    }

    private String editFormation(String actor, Card card, String action) throws ReflectiveOperationException {
        var draft = formationDrafts.get(actor);
        var current = draft == null ? null : formationCard(actor, draft);
        if (current == null || !current.id().equals(card.id()) || !current.revision().equals(card.revision())
                || current.choices().stream().noneMatch(c -> c.id().equals(action))) return "部队或人数已变化";
        if ("MOVE".equals(action)) {
            var first = find(draft.origin());
            var battle = battleRefs.get(first.battle());
            var second = find(draft.recipient());
            int count = usableTransferCount(actor, unit(battle, first.unit()), unit(battle, second.unit()), draft.count());
            var result = form(actor, draft.origin(), "TRANSFER." + draft.recipient(), count);
            formationDrafts.remove(actor);
            return result;
        }
        if ("CLOSE".equals(action)) formationDrafts.remove(actor);
        else if ("BACK".equals(action)) formationDrafts.put(actor, new FormationDraft(draft.origin(), "", 1, draft.page()));
        else if ("NEXT".equals(action) || "PREV".equals(action)) formationDrafts.put(actor,
                new FormationDraft(draft.origin(), "", 1, draft.page() + ("NEXT".equals(action) ? 1 : -1)));
        else if (action.startsWith("TO.")) formationDrafts.put(actor, new FormationDraft(draft.origin(), action.substring(3), 1, draft.page()));
        else if (action.startsWith("SIZE.")) formationDrafts.put(actor, new FormationDraft(draft.origin(), draft.recipient(),
                Integer.parseInt(action.substring(5)), draft.page()));
        return "已更新本人调拨选择";
    }

    private static NexGroundFormation.Stock livingStock(Order order, Object unit) throws ReflectiveOperationException {
        var actual = new NexGroundFormation.Stock(marines(unit), equipment(unit));
        return actual.valid() && order.limit().minus(actual).valid() ? actual : null;
    }

    private static int unitSize(Object unit) throws ReflectiveOperationException {
        return ((Number) invoke(unit, "getSize")).intValue();
    }

    private static String occupyingFaction(Object location, Object battle) throws ReflectiveOperationException {
        if (Boolean.TRUE.equals(invoke(location, "isContested"))) return "争夺中";
        boolean attacker = Boolean.TRUE.equals(CoopNexPublicAccess.field(location, "heldByAttacker"));
        var faction = (FactionAPI) invoke(invoke(battle, "getSide", attacker), "getFaction");
        return "控制方 " + label(Objects.toString(faction.getDisplayName(), faction.getId()));
    }

    String execute(String actor, Card card, String action, Map<String, IntelInfoPlugin> active) {
        if (!enabled.getAsBoolean() || !ensureTurnListener() || host.equals(actor) || !actor.equals(card.owner())) return "此人无法操作";
        try {
            if (card.id().startsWith(FORM_CARD)) return editFormation(actor, card, action);
            if (card.id().startsWith(NexGroundFireSupport.RECEIPT)) return fireSupport.recheck(actor, card, action);
            if ("TRANSFER_OPEN".equals(action) && card.id().startsWith(CARD_PREFIX + "order.")) {
                String origin = unitOrderId(card);
                var draft = new FormationDraft(origin, "", 1, 0);
                if (formationCard(actor, draft) == null) return "本人部队没有可调拨对象";
                formationDrafts.put(actor, draft);
                return "请选择接收部队与人数";
            }
            if (NexGroundFireSupport.owns(action) && card.id().startsWith(CARD_PREFIX + NexGroundFireSupport.BATTLE_KEY)) {
                String id = card.id().substring((CARD_PREFIX + NexGroundFireSupport.BATTLE_KEY).length());
                var intel = active.get(id);
                var current = isBattle(intel) && open(intel) ? siegeCard(actor, id, intel, orders()) : null;
                if (current == null || !current.revision().equals(card.revision())) return "轨道支援条件已变化";
                battleRefs.put(id, intel);
                return fireSupport.request(actor, NexGroundFireSupport.BATTLE_KEY + id, action);
            }
            if (NexGroundFireSupport.owns(action) && card.id().startsWith(CARD_PREFIX + "order."))
                return fireSupport.request(actor, unitOrderId(card), action);
            if (card.id().startsWith(CARD_PREFIX + "order.") && (action.startsWith(MOVE) || HOLD.equals(action)))
                return move(actor, card, action);
            if (card.id().startsWith(CARD_PREFIX + "order.") && (NexGroundFormation.SPLIT.equals(action)
                    || action.startsWith(NexGroundFormation.MERGE + ".") || action.startsWith(NexGroundFormation.REBALANCE + "."))) {
                String id = unitOrderId(card);
                var current = find(id);
                if (current == null || status(current).stream().noneMatch(entry -> entry.id().equals(card.id())
                        && entry.revision().equals(card.revision()) && entry.choices().stream().anyMatch(option -> action.equals(option.id()))))
                    return "部队或人数已变化";
                return form(actor, id, action);
            }
            if (action.equals("WITHDRAW")) {
                var order = find(unitOrderId(card));
                if (order == null || !actor.equals(order.actor()) || !"DEPLOYED".equals(order.state())) return "部队状态已变化";
                var intel = battleRefs.get(order.battle());
                Object unit = unit(intel, order.unit());
                if (!ownsUnit(order,unit) || !open(intel) || !inRange(actor, intel) || !hasMovement(unit, intel))
                    return "找不到可撤回的本人部队";
                invoke(unit, "orderWithdrawal");
                if (!Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) throw new IllegalStateException("native withdrawal not confirmed");
                save(order.change("WITHDRAWING", order.unit(), turn(intel), 0));
                return "已下令撤回，回合确认后返还幸存者";
            }
            boolean adjustCount = action.startsWith("COUNT.");
            boolean heavy = action.startsWith("HEAVY.") || action.startsWith("COUNT.H.");
            if (!heavy && !adjustCount && !action.startsWith("MUSTER.")) return "没有该部署选项";
            if (orders().stream().anyMatch(order -> actor.equals(order.actor()) && ordering(order))) return "已有部署等待处理";
            String rest = card.id().substring(CARD_PREFIX.length());
            if (!rest.endsWith("." + card.target())) return "目标已变化";
            String id = rest.substring(0, rest.length() - 1 - card.target().length());
            int count = Integer.parseInt(action.substring(action.lastIndexOf('.') + 1));
            var battle = active.get(id);
            if (battle == null) return "部署条件已变化";
            if (adjustCount) {
                int selected = selectedSize(actor, id, card.target(), battle, heavy);
                if (java.util.Arrays.stream(COUNT_STEPS).noneMatch(step -> selected + step == count)
                        || quote(actor, id, battle, card.target(), count, heavy) == null) return "人数或原生部署限额已变化";
                deploymentSizes.put(new DraftKey(actor, id, card.target(), heavy), count);
                return "已更新本人的部署人数";
            }
            if (!(heavy ? HEAVY_SIZES : MARINE_COUNTS).contains(count)
                    && count != selectedSize(actor, id, card.target(), battle, heavy)) return "陆战队数量无效";
            Quote quote = quote(actor, id, battle, card.target(), count, heavy);
            if (quote == null) return "部署地点或权限已变化";
            var order = new Order(UUID.randomUUID().toString(), actor, id, quote.industry(), quote.revision(),
                    quote.marines(), quote.supplies(), "PAYING", "", 0, 0, count, quote.equipment(), 0, false);
            battleRefs.put(id, battle);
            save(order);
            return "等待本人陆战队和补给扣除回执";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return "未能复核原生地面战操作";
        }
    }

    void advance() {
        if (!enabled.getAsBoolean() || !ensureTurnListener()) return;
        loot.advance();
        fireSupport.advance();
        var ongoing = new java.util.HashSet<String>();
        for (Order order : orders()) {
            if (!isOpen(order)) continue;
            ongoing.add(order.battle());
            try {
                advance(order, battleRefs.get(order.battle()));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Nex ground deployment requires review: " + order.id(), ex);
                Order latest = find(order.id());
                if (latest != null) save(latest.change("PAYING".equals(latest.state()) ? "CANCELLING" : "REVIEW"));
            }
        }
        fireSupport.retainOrbitalBattles(ongoing);
        battleRefs.keySet().retainAll(ongoing);
    }

    private NexGroundFireSupport.Position firePosition(String actor, String id) throws ReflectiveOperationException {
        if (id.startsWith(NexGroundFireSupport.BATTLE_KEY)) {
            String battleId = id.substring(NexGroundFireSupport.BATTLE_KEY.length());
            return orbitalPosition(actor, battleId, battleRefs.get(battleId), orders());
        }
        var order = find(id);
        if (order == null || !actor.equals(order.actor()) || !"DEPLOYED".equals(order.state())) return null;
        var intel = battleRefs.get(order.battle());
        if (!open(intel) || !inRange(actor, intel)) return null;
        var unit = unit(intel, order.unit());
        if (!ownsUnit(order,unit) || invoke(unit, "getLocation") == null) return null;
        FactionAPI faction = actorFaction(actor, intel);
        Boolean side = eligibleSide(intel, faction);
        if (side == null || !side.equals(invoke(unit, "isAttacker"))) return null;
        return new NexGroundFireSupport.Position(intel, unit, CoopGuestMirrorHandle.current(actor), side, order.battle());
    }

    private NexGroundFireSupport.Position orbitalPosition(String actor, String id, IntelInfoPlugin intel, List<Order> present)
            throws ReflectiveOperationException {
        var fleet = recoveryFleet(sector, actor);
        if (fleet == null || !open(intel) || !inRange(actor, intel) || Boolean.TRUE.equals(invoke(intel, "hasStationFleet"))
                || !Boolean.TRUE.equals(eligibleSide(intel, actorFaction(actor, intel)))) return null;
        var market = (MarketAPI) invoke(intel, "getMarket");
        if (market == null) return null;
        boolean attacking = Boolean.TRUE.equals(invoke(intel, "isPlayerAttacker"))
                || NexDirectConquest.TYPE.equals(intel.getClass().getName())
                || sponsoredInvasions != null && sponsoredInvasions.teamAttacks(intel, market);
        if (!attacking) {
            for (var order : present) {
                if (!id.equals(order.battle()) || !"DEPLOYED".equals(order.state())) continue;
                var unit = unit(intel, order.unit());
                if (ownsUnit(order, unit) && Boolean.TRUE.equals(invoke(unit, "isAttacker"))) { attacking = true; break; }
            }
        }
        return attacking ? new NexGroundFireSupport.Position(intel, null, fleet, true, id) : null;
    }

    private void advance(Order order, IntelInfoPlugin battle) throws ReflectiveOperationException {
        switch (order.state()) {
            case "PAYING" -> fundDeployment(order, battle);
            case "CANCELLING" -> refundDeployment(order);
            case "ATTACHING" -> confirmAttachedUnit(order, battle);
            case "DEPLOYED", "WITHDRAWING" -> reconcileSurvivors(order, battle);
            case "RETIRING" -> finishRetirement(order, battle);
            case "DELIVERING" -> deliver(order);
            default -> { }
        }
    }

    private void fundDeployment(Order order, IntelInfoPlugin battle) throws ReflectiveOperationException {
        Quote live = quote(order.actor(), order.battle(), battle, order.industry(), order.size(), order.equipment() > 0);
        if (live == null || !order.quote().equals(live.revision())) {
            save(order.change("CANCELLING"));
            return;
        }
        var marines = effect(order, "marines", Commodities.MARINES, -order.marines());
        var supplies = effect(order, "supplies", Commodities.SUPPLIES, -order.supplies());
        transfers.queue(marines);
        transfers.queue(supplies);
        String personnel = transfers.status(marines.id());
        String materiel = transfers.status(supplies.id());
        String arms = "APPLIED";
        if (order.equipment() > 0) {
            var gear = effect(order,"equipment",Commodities.HAND_WEAPONS,-order.equipment());
            transfers.queue(gear);
            arms = transfers.status(gear.id());
        }
        if ("PENDING".equals(personnel) || "PENDING".equals(materiel) || "PENDING".equals(arms)) return;
        if (!"APPLIED".equals(personnel) || !"APPLIED".equals(materiel) || !"APPLIED".equals(arms)) {
            save(order.change("CANCELLING"));
            return;
        }
        deploy(order, live);
    }

    private void refundDeployment(Order order) {
        String refundMarines = reverse(order, "marines", Commodities.MARINES, order.marines());
        String refundSupplies = reverse(order, "supplies", Commodities.SUPPLIES, order.supplies());
        String arms = order.equipment() == 0 ? "APPLIED" : reverse(order,"equipment",Commodities.HAND_WEAPONS,order.equipment());
        if ("PENDING".equals(refundMarines) || "PENDING".equals(refundSupplies) || "PENDING".equals(arms)) return;
        save(order.change("APPLIED".equals(refundMarines) && "APPLIED".equals(refundSupplies) && "APPLIED".equals(arms) ? "CANCELLED" : "REVIEW"));
    }

    private void confirmAttachedUnit(Order order, IntelInfoPlugin battle) throws ReflectiveOperationException {
        if (battle==null) return;
        var unit = unit(battle, order.unit());
        if (ownsUnit(order,unit) && order.industry().equals(industryId(invoke(unit,"getLocation"))))
            save(order.change("DEPLOYED"));
        else save(order.change("REVIEW"));
    }

    static String casualty(String order,String actor,String unit,int marines,int arms,float fraction,boolean near) {
        if(order==null || actor==null || unit==null || unit.isBlank() || marines<0 || arms<0 || !Float.isFinite(fraction) || fraction<0 || fraction>1)return null;
        return CoopNexCommandLedger.json(Map.of("order",order,"actor",actor,"unit",unit,
                "marines",near?Math.round(marines*fraction):0,"arms",near?Math.round(arms*fraction):0));
    }

    static int[] recovery(String raw,String order,String actor,String unit,int maxMarines,int maxArms) {
        if(raw==null)return null;
        try {
            var r=coop.net.CoopJson.parseObject(raw);
            if(!order.equals(r.get("order")) || !actor.equals(r.get("actor")) || !unit.equals(r.get("unit")))return null;
            int soldiers=Math.toIntExact((Long)r.get("marines")),arms=Math.toIntExact((Long)r.get("arms"));
            if(soldiers<0 || soldiers>maxMarines || arms<0 || arms>maxArms)return null;
            return new int[]{soldiers,arms};
        }catch(RuntimeException invalid){return null;}
    }

    private void reconcileSurvivors(Order order, IntelInfoPlugin battle) throws ReflectiveOperationException {
        var unit = unit(battle, order.unit());
        if (unit == null) {
            if(battle==null)return;
            var marks=CareerBoard.table(sector.getPersistentData(),"groundDestroyedUnits");
            String raw=marks.get(order.id());
            if(raw==null){save(order.change("LOST"));return;}
            int[] parts=recovery(raw,order.id(),order.actor(),order.unit(),order.marines(),order.equipment());
            if(parts==null){save(order.change("REVIEW"));return;}
            var retiring=order.retire(parts[0],parts[1]);
            save(retiring);finishRetirement(retiring,battle);marks.remove(order.id());
            return;
        }
        if (!ownsUnit(order,unit)) {
            save(order.change("REVIEW"));
            return;
        }
        boolean ended = invoke(battle, "getOutcome") != null;
        if(!ended) rebindOwnedUnit(order,unit);
        Object resolved = nativeData(unit).get(RESOLVED_RETREAT);
        boolean withdrew = "WITHDRAWING".equals(order.state()) && resolved instanceof Integer resolvedTurn
                && turn(battle) > resolvedTurn && resolvedTurn >= order.withdrawalTurn();
        if (!ended && !withdrew) return;
        int survivors = marines(unit);
        int survivingArms = order.equipment() == 0 ? 0 : equipment(unit);
        if (survivingArms < 0 || survivingArms > order.equipment() || survivors < 0 || survivors > order.marines() || Boolean.TRUE.equals(invoke(unit, "isPlayer"))) {
            save(order.change("REVIEW"));
            return;
        }
        var retiring = order.retire(survivors, survivingArms);
        save(retiring);
        invoke(unit, "removeUnit", false);
        finishRetirement(retiring, battle);
    }



    private void deploy(Order order, Quote quote) throws ReflectiveOperationException {
        save(order.change("ATTACHING"));
        CampaignFleetAPI fleet = quote.fleet();
        Class<?> factory=Class.forName("coop.career.NexOwnedGroundUnit");
        Object unit=invoke(factory,"create",quote.nativeBattle(),quote.equipment()==0?MARINE_UNIT:HEAVY_UNIT,
                quote.factionObject(),quote.attacker(),quote.size(),fleet,order.id(),order.actor());
        String nativeId = nativeId(unit);
        if (nativeId.isBlank() || invoke(unit, "getFleet") != fleet || marines(unit) != order.marines()
                || (order.equipment() > 0 && equipment(unit) != order.equipment())
                || Boolean.TRUE.equals(invoke(unit, "isPlayer"))) throw new IllegalStateException("native unit disagrees with paid manifest");
        stamp(unit, order.actor(), quote.source());
        var attaching = order.change("ATTACHING", nativeId, 0, 0);
        save(attaching);
        try {
            invoke(unit, "deploy", quote.target(), null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            // D records the native movement debit before notifying the last deployment listeners.
            var spent = (MutableStat)invoke(quote.side(),"getMovementPointsSpent");
            var debit = spent==null ? null : spent.getFlatStatMod(nativeId+"_deploy");
            if (invoke(unit,"getLocation")!=quote.target() || debit==null || Float.compare(debit.getValue(),order.supplies())!=0)
                throw failure;
            CoopLog.warn(getClass(),"Original ground deployment was placed and paid before the native callback failed",failure);
        }
        if (invoke(unit, "getLocation") == quote.target()) save(attaching.change("DEPLOYED"));
        else if (unit(quote.nativeBattle(), nativeId) == null && marines(unit) == 0) save(attaching.change("LOST"));
        else throw new IllegalStateException("native deployment unconfirmed");
    }

    private void finishRetirement(Order order, Object battle) throws ReflectiveOperationException {
        if (battle == null || unit(battle, order.unit()) != null) return;
        if (order.refundedMarines() == 0 && order.returnedEquipment() == 0) save(order.change("LOST"));
        else deliver(order.change("DELIVERING"));
    }

    private void deliver(Order order) {
        save(order);
        String soldiers = creditSurvivors(order,"return",Commodities.MARINES,order.refundedMarines());
        String gear = creditSurvivors(order,"returnEquipment",Commodities.HAND_WEAPONS,order.returnedEquipment());
        if ("APPLIED".equals(soldiers) && "APPLIED".equals(gear)) save(order.change("RETURNED"));
        else if (!"PENDING".equals(gear) && !"PENDING".equals(soldiers)) save(order.change("REVIEW"));
    }

    private String creditSurvivors(Order order, String receipt, String commodity, int quantity) {
        if (quantity == 0) return "APPLIED";
        var transfer = effect(order,receipt,commodity,quantity);
        transfers.queue(transfer);
        return transfers.status(transfer.id());
    }

    private String reverse(Order order, String name, String item, int paid) {
        var debit = effect(order, name, item, -paid);
        if (!transfers.isQueued(debit.id())) return "APPLIED";
        String status = transfers.status(debit.id());
        if ("REFUSED".equals(status)) return "APPLIED";
        if (!"APPLIED".equals(status)) return status;
        var refund = effect(order, name + ".refund", item, paid);
        transfers.queue(refund);
        return transfers.status(refund.id());
    }

    private Quote quote(String actor, String key, IntelInfoPlugin intel, String destination, int count, boolean heavy)
            throws ReflectiveOperationException {
        if (intel == null || !isBattle(intel) || !open(intel)) return null;
        CampaignFleetAPI fleet = CoopGuestMirrorHandle.current(actor);
        if (fleet == null || fleet == sector.getPlayerFleet() || fleet.isStationMode() || fleet.getBattle() != null
                || !Boolean.TRUE.equals(invoke(intel, "isFleetInRange", fleet))) return null;
        String source = fleet.getId();
        if (source == null || source.isBlank() || source.length() > 200) return null;
        var faction = actorFaction(actor, intel);
        Boolean attacking = eligibleSide(intel, faction);
        if (attacking == null) return null;
        String factionId = faction.getId();
        Object side = invoke(intel, "getSide", attacking);
        if (attacking && Boolean.TRUE.equals(invoke(intel, "hasStationFleet"))) return null;

        String unitType = heavy ? HEAVY_UNIT : MARINE_UNIT;
        Object sized = invoke(intel, "getUnitSize");
        int minimum = ((Number) invoke(sized, "getMinSizeForType", unitType)).intValue();
        int maximum = ((Number) invoke(sized, "getMaxSizeForType", unitType)).intValue();
        if (count < minimum || count > maximum) return null;
        int supplies = ((Number) invoke(type(NATIVE_UNIT), "getDeployCost", count, unitType, attacking, intel)).intValue();
        int available = ((Number) invoke(side, "getMovementPointsRemaining")).intValue();
        if (supplies < 1 || supplies > available) return null;
        Object target = null;
        for (Object candidate : list(invoke(intel, "getIndustries"))) {
            if (!destination.equals(industryId(candidate))) continue;
            if (target != null) return null;
            target = candidate;
        }
        if (target == null) return null;
        int marines = count, arms = 0;
        if (heavy) {
            Object def = invoke(type("exerelin.campaign.intel.groundbattle.GroundUnitDef"),"getUnitDef",HEAVY_UNIT);
            if (def == null) return null;
            int crewMult = commodityMultiplier(def, "personnel", Commodities.MARINES);
            int armsMult = commodityMultiplier(def, "equipment", Commodities.HAND_WEAPONS);
            if (crewMult <= 0 || armsMult <= 0) return null;
            marines = Math.multiplyExact(crewMult,count);
            arms = Math.multiplyExact(armsMult,count);
        }
        return new Quote(key, destination, marines, count, arms, supplies, turn(intel), factionId, attacking, source, intel,
                side, target, fleet, faction);
    }

    private FactionAPI actorFaction(String actor, Object intel) throws ReflectiveOperationException {
        if (invoke(intel, "getCustomData") instanceof Map<?,?> data && actor.equals(data.get("coop.nex.tutorialDefender.v1"))) {
            return (FactionAPI)invoke(invoke(intel, "getSide", false), "getFaction");
        }
        String commission = PersonalCommissions.forPlayer(sector, actor);
        return sector.getFaction(commission.isEmpty() ? Factions.PLAYER : commission);
    }

    private static Boolean eligibleSide(Object intel, FactionAPI faction) throws ReflectiveOperationException {
        if (faction == null) return null;
        var attackFaction = (FactionAPI) invoke(invoke(intel, "getSide", true), "getFaction");
        var defenseFaction = (FactionAPI) invoke(invoke(intel, "getSide", false), "getFaction");
        if (faction.getId().equals(attackFaction.getId())) return true;
        if (faction.getId().equals(defenseFaction.getId())) return false;
        return (Boolean) invoke(intel, "getSideToSupport", faction, false);
    }

    private boolean inRange(String actor, Object battle) throws ReflectiveOperationException {
        CampaignFleetAPI fleet = recoveryFleet(sector,actor);
        return fleet != null && Boolean.TRUE.equals(invoke(battle, "isFleetInRange", fleet));
    }

    static CampaignFleetAPI recoveryFleet(SectorAPI sector,String actor) {
        var fleet=CoopGuestMirrorHandle.current(actor);
        return fleet!=null && fleet!=sector.getPlayerFleet() && fleet.isAlive() && !fleet.isDespawning()
                && !fleet.isStationMode() && !fleet.isInHyperspaceTransition() && fleet.getBattle()==null?fleet:null;
    }

    static boolean sameUnitSource(Map<String,Object> data,String actor,CampaignFleetAPI original) {
        if(original==null || original.getId()==null)return false;
        return Objects.equals(data.get(OWNER_TAG),CoopNexCommandLedger.json(List.of(actor,original.getId())));
    }

    private static boolean ownsUnit(Order order,Object unit) throws ReflectiveOperationException {
        return unit!=null && !Boolean.TRUE.equals(invoke(unit,"isPlayer"))
                && sameUnitSource(nativeData(unit),order.actor(),(CampaignFleetAPI)invoke(unit,"getFleet"));
    }

    private void rebindOwnedUnit(Order order,Object unit) throws ReflectiveOperationException {
        var fleet=recoveryFleet(sector,order.actor());
        if(fleet!=null && fleet.getId()!=null && invoke(unit,"getFleet")!=fleet) {
            invoke(unit,"setFleet",fleet);
            stamp(unit,order.actor(),fleet.getId());
        }
    }

    private static boolean hasMovement(Object unit, Object battle) throws ReflectiveOperationException {
        Object side = invoke(battle, "getSide", invoke(unit, "isAttacker"));
        return !Boolean.TRUE.equals(invoke(unit, "isWithdrawing")) && invoke(unit, "getLocation") != null
                && !Boolean.TRUE.equals(invoke(unit, "isReorganizing"))
                && ((Number) invoke(side, "getMovementPointsRemaining")).intValue() >= ((Number) invoke(unit, "getDeployCost")).intValue();
    }

    private static int commodityMultiplier(Object def, String field, String expected) throws ReflectiveOperationException {
        Object cost = def.getClass().getField(field).get(def);
        if (cost == null || !expected.equals(cost.getClass().getField("commodityId").get(cost))) return 0;
        return cost.getClass().getField("mult").getInt(cost);
    }

    private static int equipment(Object unit) throws ReflectiveOperationException {
        if (!(invoke(unit,"getEquipmentMap") instanceof Map<?,?> map)) return -1;
        Object value = map.get(Commodities.HAND_WEAPONS);
        return value instanceof Integer n ? n : 0;
    }

    private static int marines(Object unit) throws ReflectiveOperationException {
        return ((Number) invoke(unit, "getMarines")).intValue();
    }

    private static void stamp(Object unit, String actor, String fleet) throws ReflectiveOperationException {
        nativeData(unit).put(OWNER_TAG, CoopNexCommandLedger.json(List.of(actor, fleet)));
    }

    private static Map<String, Object> nativeData(Object unit) throws ReflectiveOperationException {
        return CoopNexCommandLedger.map(CoopNexPublicAccess.field(unit, "data"));
    }

    private static Object unit(Object battle, String wanted) throws ReflectiveOperationException {
        if (battle == null || wanted.isEmpty()) return null;
        for (Object item : list(invoke(battle, "getAllUnits"))) if (wanted.equals(nativeId(item))) return item;
        return null;
    }

    private static String nativeId(Object unit) throws ReflectiveOperationException {
        return unit == null ? "" : (String) CoopNexPublicAccess.field(unit, "id");
    }

    static String industryId(Object site) throws ReflectiveOperationException {
        return site != null && invoke(site, "getIndustry") instanceof Industry industry ? industry.getId() : null;
    }

    private boolean ensureTurnListener() {
        if (turnListener != null) return true;
        var manager = sector.getListenerManager();
        if (manager == null || listenerUnavailable) return false;
        try {
            Object hook = createTurnListener();
            manager.addListener(hook, true);
            turnListener = hook;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            listenerUnavailable = true;
            CoopLog.warn(getClass(), "Nex ground turn listener unavailable", ex);
            return false;
        }
    }

    private Object createTurnListener() throws ReflectiveOperationException {
        // Only the optional adapter links against Nex. The vanilla host can load and use this class.
        Class<?> adapter = Class.forName("coop.career.NexGroundTurnListener", false, getClass().getClassLoader());
        var create = MethodHandles.lookup().findStatic(adapter, "create",
                MethodType.methodType(Object.class, NexGroundDeployment.class));
        try {
            return (Object) create.invokeExact(this);
        } catch (RuntimeException | Error ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new ReflectiveOperationException("Unable to create the native Nex ground turn listener", ex);
        }
    }

    void release() {
        if (turnListener == null) return;
        var manager = sector.getListenerManager();
        if (manager != null) manager.removeListener(turnListener);
        turnListener = null;
    }

    void observeTurn(Object battle, int turn, boolean before) {
        if (!enabled.getAsBoolean() || !battleRefs.containsValue(battle)) return;
        for (Order order : orders()) {
            if (battleRefs.get(order.battle()) != battle
                    || (!"DEPLOYED".equals(order.state()) && !"WITHDRAWING".equals(order.state()))) continue;
            try {
                observeUnitTurn(order, battle, turn, before);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Could not confirm owned Nex ground order " + order.id(), ex);
            }
        }
    }

    private void observeUnitTurn(Order order, Object battle, int turn, boolean before) throws ReflectiveOperationException {
        Object unit = unit(battle, order.unit());
        if (!ownsUnit(order,unit)) return;
        var nativeData = nativeData(unit);
        if (!before) {
            if (Integer.valueOf(turn).equals(nativeData.remove(PREPARED_RETREAT)) && invoke(unit, "getLocation") == null)
                nativeData.put(RESOLVED_RETREAT, turn);
            return;
        }
        rebindOwnedUnit(order,unit);
        if ("WITHDRAWING".equals(order.state())) {
            if (inRange(order.actor(), battle)) {
                if (!Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) invoke(unit, "orderWithdrawal");
                if (Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) nativeData.put(PREPARED_RETREAT, turn);
            } else if (Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) {
                invoke(unit, "cancelMove");
            }
            return;
        }
        if (Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) invoke(unit, "cancelMove");
        Object destination = invoke(unit, "getDestination");
        if (destination == null) return;
        String approval = turn + ":" + industryId(destination);
        if (!approval.equals(nativeData.get(MOVE_ORDER))) invoke(unit, "cancelMove");
    }

    record LootSource(String id, String actor) { }

    Map<Object, LootSource> deployedLootSources(Object battle) throws ReflectiveOperationException {
        var result = new java.util.IdentityHashMap<Object, LootSource>();
        if (!enabled.getAsBoolean() || !battleRefs.containsValue(battle)) return result;
        for (Order order : orders()) {
            if (battleRefs.get(order.battle()) != battle || !"DEPLOYED".equals(order.state())) continue;
            Object unit = unit(battle, order.unit());
            if (!ownsUnit(order,unit)) continue;
            if (!paidDeployment(order)) continue;
            result.put(unit, new LootSource(order.id(), order.actor()));
        }
        return result;
    }

    private boolean paidDeployment(Order order) {
        // Created only while rearranging native units already joined to confirmed payments.
        if (order.formed()) return true;
        return order.marines() > 0 && order.supplies() > 0
                && "APPLIED".equals(transfers.status(effect(order, "marines", Commodities.MARINES, -order.marines()).id()))
                && "APPLIED".equals(transfers.status(effect(order, "supplies", Commodities.SUPPLIES, -order.supplies()).id()))
                && (order.equipment() == 0 || "APPLIED".equals(transfers.status(
                    effect(order, "equipment", Commodities.HAND_WEAPONS, -order.equipment()).id())));
    }

    void awardAttackingPlayers(Object battle) throws ReflectiveOperationException {
        for (var entry:deployedLootSources(battle).entrySet()) {
            if (Boolean.TRUE.equals(invoke(entry.getKey(),"isAttacker")) && !Boolean.TRUE.equals(invoke(entry.getKey(),"isWithdrawing")))
                NexActorMerits.queue(sector,entry.getValue().actor(),"nex_spaceland");
        }
    }

    List<NexGuestInvasions.LootSubject> sponsoredLootSources(MarketAPI target) {
        return sponsoredInvasions == null ? List.of() : sponsoredInvasions.lootSubjects(target);
    }

    void settleLoot(String id, MarketAPI market, List<NexGroundLoot.Contribution> units, List<NexGroundLoot.Spoil> cargo) {
        if (enabled.getAsBoolean()) loot.settle(id, market.getId(), units, cargo);
    }

    static List<?> list(Object value) {
        if (!(value instanceof Collection<?> collection))
            throw new IllegalStateException("Nex ground battle returned an unsupported list");
        return List.copyOf(collection);
    }

    private static boolean open(IntelInfoPlugin intel) throws ReflectiveOperationException {
        return intel != null && !intel.isEnded() && !intel.isEnding() && invoke(intel, "getOutcome") == null
                && !Boolean.TRUE.equals(invoke(intel, "isResolving"));
    }

    static int turn(Object intel) throws ReflectiveOperationException {
        return ((Number) invoke(intel, "getTurnNum")).intValue();
    }

    static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, CoopNexerelinCompat.scriptClassLoader());
    }

    private static boolean isBattle(Object intel) throws ClassNotFoundException {
        return type(NATIVE_BATTLE).isInstance(intel);
    }

    private List<Order> orders() { return records.values().stream().map(Order::parse).toList(); }

    private Order find(String id) {
        String saved = records.get(id);
        return saved == null ? null : Order.parse(saved);
    }

    private void save(Order order) { records.put(order.id(), CoopNexCommandLedger.json(order.wire())); }

    private static boolean isOpen(Order order) {
        return !List.of("CANCELLED", "REVIEW", "LOST", "RETURNED", "FORMED").contains(order.state());
    }

    private static boolean ordering(Order order) {
        return List.of("PAYING", "CANCELLING", "ATTACHING").contains(order.state());
    }

    private static CareerTransfers.Effect effect(Order order, String name, String kind, int amount) {
        return new CareerTransfers.Effect("nex-ground." + order.id() + "." + name, order.actor(), "COMMODITY", kind, "", amount);
    }

    private static boolean nexEnabled() {
        if (Global.getSettings() == null) return false;
        var status = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return status.enabled() && status.dependenciesPresent() && CoopNexVersions.supports(status.nexerelin().version());
    }

    static String label(Object value) {
        String clean = Objects.toString(value, "").replace('\0', ' ').replace('\n', ' ').replace('\r', ' ');
        return clean.substring(0, Math.min(clean.length(), 160));
    }

    private static String stateLabel(String state) {
        return switch (state) {
            case "PAYING" -> "等待扣除本人陆战队和补给";
            case "CANCELLING" -> "等待各项退还回执";
            case "ATTACHING" -> "部署结果待确认";
            case "DEPLOYED" -> "已部署";
            case "WITHDRAWING" -> "等待撤回";
            case "RETIRING", "DELIVERING" -> "正在退还幸存者";
            case "CANCELLED" -> "部署已取消";
            case "LOST" -> "部队已损失";
            case "RETURNED" -> "幸存者已返还";
            case "FORMED" -> "已并入本人另一支部队";
            default -> "状态待核对";
        };
    }
}
