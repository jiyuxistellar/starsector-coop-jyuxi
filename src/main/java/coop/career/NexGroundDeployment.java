package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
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
    private static final String BATTLE_REFS = "coop.career.nexGroundBattleRefs.v1";
    private static final String MOVE_ORDER = "coop.ground.moveOrder.v1";
    private static final String PREPARED_RETREAT = "coop.ground.preparedRetreat.v1";
    private static final String RESOLVED_RETREAT = "coop.ground.resolvedRetreat.v1";
    private static final String OWNER_TAG = "coop.ground.nativeSource.v1";
    private static final int OPEN_LIMIT = 96;
    private static final int SAVE_LIMIT = 4096;
    private static final List<Integer> MARINE_COUNTS = List.of(25, 50, 100, 200);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, String> records;
    private final Map<String, IntelInfoPlugin> battleRefs;
    private final BooleanSupplier enabled;
    private final NexGroundFireSupport fireSupport;
    private final NexGroundLoot loot;
    private NexGuestInvasions sponsoredInvasions;
    private Object turnListener;
    private boolean listenerUnavailable;

    private record Quote(String battle, String industry, int marines, int supplies, int turn, String faction,
                         boolean attacker, String source, Object nativeBattle, Object side, Object target,
                         CampaignFleetAPI fleet, FactionAPI factionObject) {
        String revision() {
            return CareerBoard.hash(CoopNexCommandLedger.json(
                    List.of(battle, industry, marines, supplies, turn, faction, attacker ? 1 : 0, source)));
        }
    }

    private record Order(String id, String actor, String battle, String industry, String quote,
                         int marines, int supplies, String state, String unit, int withdrawalTurn,
                         int refundedMarines) {
        Map<String, Object> wire() {
            return Map.ofEntries(Map.entry("id", id), Map.entry("actor", actor), Map.entry("battle", battle),
                    Map.entry("industry", industry), Map.entry("quote", quote), Map.entry("marines", marines),
                    Map.entry("supplies", supplies), Map.entry("state", state), Map.entry("unit", unit),
                    Map.entry("withdrawalTurn", withdrawalTurn), Map.entry("refundedMarines", refundedMarines));
        }

        static Order parse(String value) {
            var row = CoopJson.parseObject(value);
            return new Order((String) row.get("id"), (String) row.get("actor"), (String) row.get("battle"),
                    (String) row.get("industry"), (String) row.get("quote"), integer(row, "marines"),
                    integer(row, "supplies"), (String) row.get("state"), (String) row.get("unit"),
                    integer(row, "withdrawalTurn"), integer(row, "refundedMarines"));
        }

        private static int integer(Map<String, Object> row, String key) {
            return Math.toIntExact(((Number) row.get(key)).longValue());
        }

        Order change(String status) { return change(status, unit, withdrawalTurn, refundedMarines); }

        Order change(String status, String member, int turn, int survivors) {
            return new Order(id, actor, battle, industry, quote, marines, supplies, status, member, turn, survivors);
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
            for (Order order : present) if (actor.equals(order.actor())) rows.add(status(order));
            if (records.size() >= SAVE_LIMIT || present.stream().filter(NexGroundDeployment::isOpen).count() >= OPEN_LIMIT
                    || present.stream().anyMatch(order -> order.actor().equals(actor) && ordering(order))) return rows;
            for (var entry : active.entrySet()) {
                IntelInfoPlugin intel = entry.getValue();
                if (!isBattle(intel) || !open(intel)) continue;
                addIndustryCards(rows, actor, entry.getKey(), intel);
            }
            return rows;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Nex ground card is unavailable: " + ex.getClass().getSimpleName());
            return List.of();
        }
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
            Quote quote = quote(actor, battleId, intel, target, count);
            if (quote == null) continue;
            actions.add(new Choice("MUSTER." + count, "部署 " + count + " 名陆战队，耗费 " + quote.supplies() + " 补给"));
            revisions.add(quote.revision());
        }
        if (actions.isEmpty()) return null;
        var market = (MarketAPI) invoke(intel, "getMarket");
        return Card.of(CARD_PREFIX + battleId + "." + target, 10,
                label(market.getName()) + "：" + label(invoke(industry, "getName")),
                "回合 " + turn(intel) + " · " + occupyingFaction(industry, intel),
                actor, target, "可部署", String.join(",", revisions), actions);
    }

    private Card status(Order order) throws ReflectiveOperationException {
        var battle = battleRefs.get(order.battle());
        Object unit = unit(battle, order.unit());
        int marines = unit == null ? order.refundedMarines() : marines(unit);
        Object location = unit == null ? null : invoke(unit, "getLocation");
        String site = location == null ? order.industry() : Objects.toString(industryId(location), order.industry());
        String place = location == null ? site : label(invoke(location, "getName"));
        int turn = battle == null ? 0 : turn(battle);
        boolean enrolled = !order.unit().isEmpty();
        var detail = new ArrayList<String>();
        if (turn > 0) detail.add("回合 " + turn);
        detail.add(enrolled ? "陆战队 " + marines + "/" + order.marines() : "计划派遣 " + order.marines() + " 名陆战队");
        if (unit != null || "RETURNED".equals(order.state()) || "LOST".equals(order.state())
                || "RETIRING".equals(order.state()) || "DELIVERING".equals(order.state()))
            detail.add("累计阵亡 " + Math.max(0, order.marines() - marines));
        if (unit != null) {
            detail.add("士气 " + Math.round(((Number) invoke(unit, "getMorale")).floatValue() * 100) + "%");
            detail.add(location == null ? "未在地面" : occupyingFaction(location, battle));
        }
        boolean held = "DEPLOYED".equals(order.state()) && unit != null && open(battle)
                && inRange(order.actor(), battle) && hasMovement(unit, battle);
        var actions = new ArrayList<Choice>();
        if (held) actions.add(new Choice("WITHDRAW", "撤回幸存陆战队"));
        try {
            if ("DEPLOYED".equals(order.state())) actions.addAll(fireSupport.choices(order.actor(), order.id()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Nex orbital support unavailable: " + ex.getClass().getSimpleName());
        }
        return Card.of(CARD_PREFIX + "order." + order.id(), 10, "地面部队 · " + place,
                String.join(" · ", detail), order.actor(), site, stateLabel(order.state()),
                order.state() + "|" + marines + "|" + turn + "|" + site, actions);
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
            if (NexGroundFireSupport.owns(action) && card.id().startsWith(CARD_PREFIX + "order."))
                return fireSupport.request(actor, card.id().substring((CARD_PREFIX + "order.").length()), action);
            if (action.equals("WITHDRAW")) {
                var order = find(card.id().substring((CARD_PREFIX + "order.").length()));
                if (order == null || !actor.equals(order.actor()) || !"DEPLOYED".equals(order.state())) return "部队状态已变化";
                var intel = battleRefs.get(order.battle());
                Object unit = unit(intel, order.unit());
                if (unit == null || !open(intel) || !inRange(actor, intel) || !hasMovement(unit, intel))
                    return "找不到可撤回的本人部队";
                invoke(unit, "orderWithdrawal");
                if (!Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) throw new IllegalStateException("native withdrawal not confirmed");
                save(order.change("WITHDRAWING", order.unit(), turn(intel), 0));
                return "已下令撤回，回合确认后返还幸存者";
            }
            if (!action.startsWith("MUSTER.") || records.size() >= SAVE_LIMIT) return "没有该部署选项";
            if (orders().stream().anyMatch(order -> actor.equals(order.actor()) && ordering(order))) return "已有部署等待处理";
            String rest = card.id().substring(CARD_PREFIX.length());
            if (!rest.endsWith("." + card.target())) return "目标已变化";
            String id = rest.substring(0, rest.length() - 1 - card.target().length());
            int count = Integer.parseInt(action.substring("MUSTER.".length()));
            if (!MARINE_COUNTS.contains(count)) return "陆战队数量无效";
            var battle = active.get(id);
            Quote quote = quote(actor, id, battle, card.target(), count);
            if (quote == null) return "部署地点或权限已变化";
            var order = new Order(UUID.randomUUID().toString(), actor, id, quote.industry(), quote.revision(),
                    count, quote.supplies(), "PAYING", "", 0, 0);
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
        if (records.isEmpty()) return;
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
        battleRefs.keySet().retainAll(ongoing);
    }

    private NexGroundFireSupport.Position firePosition(String actor, String id) throws ReflectiveOperationException {
        var order = find(id);
        if (order == null || !actor.equals(order.actor()) || !"DEPLOYED".equals(order.state())) return null;
        var intel = battleRefs.get(order.battle());
        if (!open(intel) || !inRange(actor, intel)) return null;
        var unit = unit(intel, order.unit());
        if (unit == null || invoke(unit, "getLocation") == null
                || !(invoke(unit, "getFleet") instanceof CampaignFleetAPI original)
                || !Objects.equals(nativeData(unit).get(OWNER_TAG), CoopNexCommandLedger.json(List.of(actor, original.getId())))) return null;
        FactionAPI faction = actorFaction(actor);
        Boolean side = eligibleSide(intel, faction);
        if (side == null || !side.equals(invoke(unit, "isAttacker"))) return null;
        return new NexGroundFireSupport.Position(intel, unit, CoopGuestMirrorHandle.current(actor));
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
        Quote live = quote(order.actor(), order.battle(), battle, order.industry(), order.marines());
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
        if ("PENDING".equals(personnel) || "PENDING".equals(materiel)) return;
        if (!"APPLIED".equals(personnel) || !"APPLIED".equals(materiel)) {
            save(order.change("CANCELLING"));
            return;
        }
        deploy(order, live);
    }

    private void refundDeployment(Order order) {
        String refundMarines = reverse(order, "marines", Commodities.MARINES, order.marines());
        String refundSupplies = reverse(order, "supplies", Commodities.SUPPLIES, order.supplies());
        if ("PENDING".equals(refundMarines) || "PENDING".equals(refundSupplies)) return;
        save(order.change("APPLIED".equals(refundMarines) && "APPLIED".equals(refundSupplies) ? "CANCELLED" : "REVIEW"));
    }

    private void confirmAttachedUnit(Order order, IntelInfoPlugin battle) throws ReflectiveOperationException {
        var unit = unit(battle, order.unit());
        if (unit != null && invoke(unit, "getLocation") != null) save(order.change("DEPLOYED"));
        else save(order.change("REVIEW"));
    }

    private void reconcileSurvivors(Order order, IntelInfoPlugin battle) throws ReflectiveOperationException {
        var unit = unit(battle, order.unit());
        if (unit == null) {
            if (battle != null) save(order.change("LOST"));
            return;
        }
        boolean ended = invoke(battle, "getOutcome") != null;
        Object resolved = nativeData(unit).get(RESOLVED_RETREAT);
        boolean withdrew = "WITHDRAWING".equals(order.state()) && resolved instanceof Integer resolvedTurn
                && turn(battle) > resolvedTurn && resolvedTurn >= order.withdrawalTurn();
        if (!ended && !withdrew) return;
        int survivors = marines(unit);
        if (survivors < 0 || survivors > order.marines() || Boolean.TRUE.equals(invoke(unit, "isPlayer"))) {
            save(order.change("REVIEW"));
            return;
        }
        var retiring = order.change("RETIRING", order.unit(), order.withdrawalTurn(), survivors);
        save(retiring);
        invoke(unit, "removeUnit", false);
        finishRetirement(retiring, battle);
    }



    private void deploy(Order order, Quote quote) throws ReflectiveOperationException {
        save(order.change("ATTACHING"));
        CampaignFleetAPI fleet = quote.fleet();
        Object unit = invoke(quote.side(), "createUnit", MARINE_UNIT, quote.factionObject(), quote.marines(), fleet);
        String nativeId = nativeId(unit);
        if (nativeId.isBlank() || invoke(unit, "getFleet") != fleet || marines(unit) != order.marines()
                || Boolean.TRUE.equals(invoke(unit, "isPlayer"))) throw new IllegalStateException("native unit disagrees with paid manifest");
        stamp(unit, order.actor(), quote.source());
        var attaching = order.change("ATTACHING", nativeId, 0, 0);
        save(attaching);
        invoke(unit, "deploy", quote.target(), null);
        if (invoke(unit, "getLocation") == quote.target()) save(attaching.change("DEPLOYED"));
        else if (unit(quote.nativeBattle(), nativeId) == null && marines(unit) == 0) save(attaching.change("LOST"));
        else throw new IllegalStateException("native deployment unconfirmed");
    }

    private void finishRetirement(Order order, Object battle) throws ReflectiveOperationException {
        if (battle == null || unit(battle, order.unit()) != null) return;
        if (order.refundedMarines() == 0) save(order.change("LOST"));
        else deliver(order.change("DELIVERING"));
    }

    private void deliver(Order order) {
        save(order);
        var available = effect(order, "return", Commodities.MARINES, order.refundedMarines());
        transfers.queue(available);
        String receipt = transfers.status(available.id());
        if ("APPLIED".equals(receipt)) save(order.change("RETURNED"));
        else if (!"PENDING".equals(receipt)) save(order.change("REVIEW"));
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

    private Quote quote(String actor, String key, IntelInfoPlugin intel, String destination, int count)
            throws ReflectiveOperationException {
        if (intel == null || !isBattle(intel) || !open(intel)) return null;
        CampaignFleetAPI fleet = CoopGuestMirrorHandle.current(actor);
        if (fleet == null || fleet == sector.getPlayerFleet() || fleet.isStationMode() || fleet.getBattle() != null
                || !Boolean.TRUE.equals(invoke(intel, "isFleetInRange", fleet))) return null;
        String source = fleet.getId();
        if (source == null || source.isBlank() || source.length() > 200) return null;
        var faction = actorFaction(actor);
        Boolean attacking = eligibleSide(intel, faction);
        if (attacking == null) return null;
        String factionId = faction.getId();
        Object side = invoke(intel, "getSide", attacking);
        if (attacking && Boolean.TRUE.equals(invoke(intel, "hasStationFleet"))) return null;

        Object sized = invoke(intel, "getUnitSize");
        int minimum = ((Number) invoke(sized, "getMinSizeForType", MARINE_UNIT)).intValue();
        int maximum = ((Number) invoke(sized, "getMaxSizeForType", MARINE_UNIT)).intValue();
        if (count < minimum || count > maximum) return null;
        int supplies = ((Number) invoke(type(NATIVE_UNIT), "getDeployCost", count, MARINE_UNIT, attacking, intel)).intValue();
        int available = ((Number) invoke(side, "getMovementPointsRemaining")).intValue();
        if (supplies < 1 || supplies > available) return null;
        Object target = null;
        for (Object candidate : list(invoke(intel, "getIndustries"))) {
            if (!destination.equals(industryId(candidate))) continue;
            if (target != null) return null;
            target = candidate;
        }
        if (target == null) return null;
        return new Quote(key, destination, count, supplies, turn(intel), factionId, attacking, source, intel,
                side, target, fleet, faction);
    }

    private FactionAPI actorFaction(String actor) {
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
        CampaignFleetAPI fleet = CoopGuestMirrorHandle.current(actor);
        return fleet != null && !fleet.isStationMode() && fleet.getBattle() == null
                && Boolean.TRUE.equals(invoke(battle, "isFleetInRange", fleet));
    }

    private static boolean hasMovement(Object unit, Object battle) throws ReflectiveOperationException {
        Object side = invoke(battle, "getSide", invoke(unit, "isAttacker"));
        return !Boolean.TRUE.equals(invoke(unit, "isWithdrawing")) && invoke(unit, "getLocation") != null
                && !Boolean.TRUE.equals(invoke(unit, "isReorganizing"))
                && ((Number) invoke(side, "getMovementPointsRemaining")).intValue() >= ((Number) invoke(unit, "getDeployCost")).intValue();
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
        if (unit == null) return;
        var nativeData = nativeData(unit);
        if (!(invoke(unit, "getFleet") instanceof CampaignFleetAPI original)
                || !Objects.equals(nativeData.get(OWNER_TAG), CoopNexCommandLedger.json(List.of(order.actor(), original.getId()))))
            return;
        if (!before) {
            if (Integer.valueOf(turn).equals(nativeData.remove(PREPARED_RETREAT)))
                nativeData.put(RESOLVED_RETREAT, turn);
            return;
        }
        if ("WITHDRAWING".equals(order.state())) {
            if (inRange(order.actor(), battle)) {
                if (!Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) invoke(unit, "orderWithdrawal");
                if (Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) nativeData.put(PREPARED_RETREAT, turn);
            } else if (Boolean.TRUE.equals(invoke(unit, "isWithdrawing"))) {
                invoke(unit, "cancelMove");
            }
            return;
        }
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
            if (unit == null || !(invoke(unit, "getFleet") instanceof CampaignFleetAPI fleet)
                    || !Objects.equals(nativeData(unit).get(OWNER_TAG),
                    CoopNexCommandLedger.json(List.of(order.actor(), fleet.getId())))) continue;
            if (!"APPLIED".equals(transfers.status(effect(order, "marines", Commodities.MARINES, -order.marines()).id()))
                    || !"APPLIED".equals(transfers.status(effect(order, "supplies", Commodities.SUPPLIES, -order.supplies()).id())))
                continue;
            result.put(unit, new LootSource(order.id(), order.actor()));
        }
        return result;
    }

    List<NexGuestInvasions.LootSubject> sponsoredLootSources(MarketAPI target) {
        return sponsoredInvasions == null ? List.of() : sponsoredInvasions.lootSubjects(target);
    }

    void settleLoot(String id, MarketAPI market, List<NexGroundLoot.Contribution> units, List<NexGroundLoot.Spoil> cargo) {
        if (enabled.getAsBoolean()) loot.settle(id, market.getId(), units, cargo);
    }

    static List<?> list(Object value) {
        if (!(value instanceof Collection<?> collection) || collection.size() > 512)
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
        return !List.of("CANCELLED", "REVIEW", "LOST", "RETURNED").contains(order.state());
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
            default -> "状态待核对";
        };
    }
}
