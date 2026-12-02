package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteLocationCalculator;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import coop.compat.CoopNexerelinCompat;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexPublicAccess.staticField;
import static coop.compat.CoopNexPublicAccess.invoke;

/** A guest-funded Nex invasion joins an already hostile, named sponsor faction. */
final class NexGuestInvasions {
    static final String PREFIX = "nex.guest-invasion.";
    private static final String MANAGER = "exerelin.campaign.fleets.InvasionFleetManager";
    private static final String INVASION = "exerelin.campaign.intel.invasion.InvasionIntel";
    private static final String REQUEST = "com.fs.starfarer.api.impl.campaign.rulecmd.Nex_FleetRequest";
    private static final String CONFIG = "exerelin.utilities.NexConfig";
    private static final String MARKETS = "exerelin.utilities.NexUtilsMarket";
    private static final String NATIVE_RUNS = "coop.nex.guestInvasions.native.v1";
    private static final String TARGET_LINKS = "coop.nex.guestInvasions.target.v1";
    private static final int FP = 400;
    private static final int MARINES = 200;
    private static final int MAX_ORDERS = 512;
    private static final Set<String> CANCELLED = Set.of("MARKET_NO_LONGER_EXISTS", "NOT_ENOUGH_REACHED",
            "NO_LONGER_HOSTILE", "RETREAT_BEFORE_ACTION", "OTHER");

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, String> orders;
    private final Map<String, MarketAPI> sourceLinks;
    private final Map<String, MarketAPI> targetLinks;
    private final Map<String, RaidIntel> runs;
    private final Map<String, String> occupations;
    private final NexGuestTravelRecall travelRecall;
    private final Map<String, Map<String, Offer>> offers = new LinkedHashMap<>();
    private Object captureListener;
    private boolean listenerUnavailable;

    record CaptureSubject(String id, RaidIntel intel) {}
    record OrbitalSubject(String id, RaidIntel intel, MarketAPI market) {}
    record LootSubject(String id, String actor, RaidIntel intel) {}

    private record Quote(CampaignFleetAPI player, MarketAPI source, MarketAPI target, FactionAPI sponsor,
                         FactionAPI defender, int fee) {
        boolean same(Quote other) {
            return other != null && other.player == player && other.source == source && other.target == target
                    && other.sponsor == sponsor && other.defender == defender && other.fee == fee;
        }
    }

    private record Offer(Quote quote, String revision) {}

    private record Order(String id, String actor, String source, String target, String sponsor, String defender,
                         int fee, String state, String outcome, int refund, String route, String controller) {
        static Order read(String value) {
            var row = CoopJson.parseObject(value);
            return new Order((String) row.get("id"), (String) row.get("actor"), (String) row.get("source"),
                    (String) row.get("target"), (String) row.get("sponsor"), (String) row.get("defender"),
                    ((Number) row.get("fee")).intValue(), (String) row.get("state"), (String) row.get("outcome"),
                    ((Number) row.get("refund")).intValue(), (String) row.getOrDefault("route", ""),
                    (String) row.getOrDefault("controller", ""));
        }

        Order next(String state, String outcome, int refund) {
            return new Order(id, actor, source, target, sponsor, defender, fee, state, outcome, refund, route, controller);
        }

        Order readback(String route, String controller) {
            return new Order(id, actor, source, target, sponsor, defender, fee, state, outcome, refund, route, controller);
        }

        String write() {
            return json(Map.ofEntries(Map.entry("id", id), Map.entry("actor", actor), Map.entry("source", source),
                    Map.entry("target", target), Map.entry("sponsor", sponsor), Map.entry("defender", defender),
                    Map.entry("fee", fee), Map.entry("state", state), Map.entry("outcome", outcome),
                    Map.entry("refund", refund), Map.entry("route", route), Map.entry("controller", controller)));
        }
    }

    NexGuestInvasions(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        var data = sector.getPersistentData();
        orders = CareerBoard.table(data, "nex.guestInvasions");
        sourceLinks = references(data, "coop.nex.guestInvasions.source.v1");
        targetLinks = references(data, TARGET_LINKS);
        runs = references(data, NATIVE_RUNS);
        occupations = CareerBoard.table(data, "nex.guestInvasions.occupations");
        travelRecall = new NexGuestTravelRecall(sector);
    }

    @SuppressWarnings("unchecked")
    private static <T> Map<String, T> references(Map<String, Object> data, String key) {
        return (Map<String, T>) data.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
    }

    static String findActive(Map<String, Object> data, RaidIntel intel, MarketAPI target, String owner)
            throws ReflectiveOperationException {
        if (target == null || !(data.get(NATIVE_RUNS) instanceof Map<?, ?> nativeRuns)
                || !(data.get(TARGET_LINKS) instanceof Map<?, ?> markets)) return null;
        var saved = CareerBoard.table(data, "nex.guestInvasions");
        var faction = invoke(intel, "getFaction");
        if (!(faction instanceof FactionAPI sponsor)) return null;
        for (var entry : nativeRuns.entrySet()) {
            if (entry.getValue() != intel || markets.get(entry.getKey()) != target) continue;
            var raw = saved.get(entry.getKey());
            if (raw == null) continue;
            var order = Order.read(raw);
            if (order.actor().equals(owner) && order.state().equals("ACTIVE") && order.fee() > 0
                    && order.route().equals(intel.getRouteSourceId()) && order.sponsor().equals(sponsor.getId())
                    && order.defender().equals(target.getFactionId()) && order.target().equals(target.getId())) {
                return order.id();
            }
        }
        return null;
    }

    static List<OrbitalSubject> orbitalSubjects(Map<String, Object> data, String owner) {
        if (!(data.get(NATIVE_RUNS) instanceof Map<?, ?> nativeRuns)
                || !(data.get(TARGET_LINKS) instanceof Map<?, ?> markets)) return List.of();
        var saved = CareerBoard.table(data, "nex.guestInvasions");
        var subjects = new ArrayList<OrbitalSubject>();
        for (var entry : nativeRuns.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof RaidIntel intel)
                    || !(markets.get(id) instanceof MarketAPI market) || !saved.containsKey(id)) continue;
            var order = Order.read(saved.get(id));
            if (owner.equals(order.actor()) && "ACTIVE".equals(order.state()) && order.fee() > 0) {
                subjects.add(new OrbitalSubject(id, intel, market));
            }
        }
        return subjects;
    }

    void clearOffers() {
        offers.clear();
        travelRecall.clear();
    }

    void release() {
        if (captureListener != null && sector.getListenerManager() != null) {
            sector.getListenerManager().removeListener(captureListener);
        }
        captureListener = null;
        clearOffers();
    }

    private void ensureCaptureListener() {
        if (captureListener != null || listenerUnavailable || sector.getListenerManager() == null) return;
        try {
            var adapter = Class.forName("coop.career.NexGuestInvasionCapture", false, getClass().getClassLoader());
            var create = MethodHandles.lookup().findStatic(adapter, "create",
                    MethodType.methodType(Object.class, NexGuestInvasions.class));
            var listener = (Object) create.invokeExact(this);
            sector.getListenerManager().addListener(listener, true);
            captureListener = listener;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError fatal) throw fatal;
            if (ex instanceof ThreadDeath fatal) throw fatal;
            listenerUnavailable = true;
            CoopLog.warn(getClass(), "Nex guest occupation observer unavailable", ex);
        }
    }

    List<CaptureSubject> captureSubjects(MarketAPI market) {
        if (!enabled() || !current(market)) return List.of();
        List<CaptureSubject> subjects = new ArrayList<>();
        for (var entry : runs.entrySet()) {
            if (targetLinks.get(entry.getKey()) != market || occupations.containsKey(entry.getKey())) continue;
            var raw = orders.get(entry.getKey());
            if (raw == null) continue;
            var order = Order.read(raw);
            if (("ACTIVE".equals(order.state()) || "ENDED".equals(order.state()))
                    && order.route().equals(entry.getValue().getRouteSourceId())) {
                subjects.add(new CaptureSubject(order.id(), entry.getValue()));
            }
        }
        return subjects;
    }

    List<LootSubject> lootSubjects(MarketAPI market) {
        var result = new ArrayList<LootSubject>();
        for (var subject : captureSubjects(market)) {
            var order = Order.read(orders.get(subject.id()));
            if (order.fee() > 0 && order.defender().equals(market.getFactionId())
                    && "APPLIED".equals(transfers.status(effect(order, false, -order.fee()).id()))) {
                result.add(new LootSubject(subject.id(), order.actor(), subject.intel()));
            }
        }
        return result;
    }

    void recordCapture(CaptureSubject subject, MarketAPI market, String oldOwner, String newOwner, int turn) {
        if (!current(market) || targetLinks.get(subject.id()) != market || runs.get(subject.id()) != subject.intel()
                || !newOwner.equals(market.getFactionId())) return;
        var raw = orders.get(subject.id());
        if (raw == null) return;
        var order = Order.read(raw);
        if (!order.defender().equals(oldOwner) || !order.sponsor().equals(newOwner)) return;
        occupations.putIfAbsent(subject.id(), json(Map.of("market", order.target(), "oldOwner", oldOwner,
                "faction", newOwner, "groundTurn", turn)));
    }

    List<CareerBoard.Card> cards(String actor) {
        if (host.equals(actor) || !enabled()) return List.of();
        var rows = new ArrayList<CareerBoard.Card>();
        var prior = offers.remove(actor);
        var current = new LinkedHashMap<String, Offer>();
        boolean busy = false;
        try {
            var newest = new ArrayList<>(orders.values());
            Collections.reverse(newest);
            for (var raw : newest) {
                var order = Order.read(raw);
                if (!actor.equals(order.actor())) continue;
                busy |= open(order.state());
                if (rows.size() < 32) rows.add(receipt(order));
            }
            if (!busy && orders.size() < MAX_ORDERS && sector.getEconomy() != null) {
                var local = port(actor);
                if (local != null) {
                    for (var target : sector.getEconomy().getMarketsCopy()) {
                        if (current.size() == 24) break;
                        var quote = quote(actor, local, target);
                        if (quote == null) continue;
                        var key = PREFIX + "request." + CareerBoard.hash(target.getId());
                        var existing = prior == null ? null : prior.get(key);
                        var offer = existing != null && existing.quote().same(quote) ? existing
                                : new Offer(quote, UUID.randomUUID().toString());
                        current.put(key, offer);
                        rows.add(new CareerBoard.Card(key, 10, "委托入侵 · " + label(target.getName()),
                                quote.sponsor().getId() + " · 出发市场 " + local.getId() + " · " + FP + " 舰队点数和 "
                                        + MARINES + " 陆战队员 · " + quote.fee() + " 信用点",
                                actor, target.getId(), "AVAILABLE", offer.revision(),
                                List.of(new CareerBoard.Choice("REQUEST", "确认委托"))));
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            CoopLog.debug(getClass(), "Optional guest invasion offers unavailable: " + unavailable.getClass().getSimpleName());
        }
        if (!current.isEmpty()) offers.put(actor, current);
        return List.copyOf(rows);
    }

    String execute(String actor, CareerBoard.Card card, String choice) {
        if (host.equals(actor) || !actor.equals(card.owner()) || !enabled()) return "本人委任不可用";
        try {
            if ("ABORT".equals(choice)) return abort(actor, card);
            if (NexGuestTravelRecall.CHOICE.equals(choice)) return recallTravel(actor, card);
            var offer = offers.getOrDefault(actor, Map.of()).get(card.id());
            if (!"REQUEST".equals(choice) || offer == null || !offer.revision().equals(card.revision())
                    || orders.size() >= MAX_ORDERS || orders.values().stream().map(Order::read)
                    .anyMatch(order -> actor.equals(order.actor()) && open(order.state()))) return "委托已变化，请刷新";
            var old = offer.quote();
            var current = quote(actor, old.source(), old.target());
            if (!old.same(current)) return "委任、出发港、目标或费用已变化";
            String id = UUID.randomUUID().toString();
            sourceLinks.put(id, current.source());
            targetLinks.put(id, current.target());
            save(new Order(id, actor, current.source().getId(), current.target().getId(), current.sponsor().getId(),
                    current.defender().getId(), current.fee(), "PAYING", "", 0, "", ""));
            offers.remove(actor);
            return "已登记委托，等待本人费用回执";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return "原生入侵委托待核对";
        }
    }

    private String abort(String actor, CareerBoard.Card card) throws ReflectiveOperationException {
        if (!card.id().startsWith(PREFIX + "order.")) return "委托已变化，请刷新";
        var raw = orders.get(card.id().substring((PREFIX + "order.").length()));
        if (raw == null) return "委托已变化，请刷新";
        var order = Order.read(raw);
        var intel = runs.get(order.id());
        if (!actor.equals(order.actor()) || !canAbort(order, intel) || !receipt(order).revision().equals(card.revision()))
            return "委托已变化，请刷新";
        invoke(intel, "abortStrategicAction");
        return "已提交原生终止，退款以委托回执为准";
    }

    private String recallTravel(String actor, CareerBoard.Card card) throws ReflectiveOperationException {
        if (!card.id().startsWith(PREFIX + "order.")) return "召回路线已变化，请刷新";
        var raw = orders.get(card.id().substring((PREFIX + "order.").length()));
        if (raw == null) return "召回路线已变化，请刷新";
        var order = Order.read(raw);
        if (!actor.equals(order.actor())) return "召回路线已变化，请刷新";
        var latest = receipt(order);
        if (!latest.revision().equals(card.revision()) || latest.choices().stream()
                .noneMatch(choice -> NexGuestTravelRecall.CHOICE.equals(choice.id()))) return "召回路线已变化，请刷新";
        return travelRecall.recall(order.id());
    }

    void advance() {
        if (!enabled()) {
            release();
            return;
        }
        if (!runs.isEmpty()) ensureCaptureListener();
        offers.keySet().removeIf(actor -> CoopGuestMirrorHandle.current(actor) == null);
        for (var raw : List.copyOf(orders.values())) {
            var order = Order.read(raw);
            try {
                switch (order.state()) {
                    case "PAYING" -> pay(order);
                    case "LAUNCHING" -> save(order.next("REVIEW", order.outcome(), 0));
                    case "ACTIVE" -> finish(order);
                    case "REFUNDING" -> refund(order);
                    case "ENDED" -> {
                        if (runs.containsKey(order.id()) && !groundPending(order)) releaseNative(order);
                    }
                    default -> { }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError issue) {
                CoopLog.warn(getClass(), "Guest invasion needs readback: " + order.id(), issue);
                var latest = Order.read(orders.get(order.id()));
                if ("LAUNCHING".equals(latest.state())) save(latest.next("REVIEW", latest.outcome(), 0));
            }
        }
    }

    private void pay(Order order) throws ReflectiveOperationException {
        var debit = effect(order, false, -order.fee());
        if (!transfers.isQueued(debit.id()) && currentQuote(order) == null) {
            terminal(order.next("CANCELLED", "PRECONDITION_CHANGED", 0));
            return;
        }
        transfers.queue(debit);
        switch (transfers.status(debit.id())) {
            case "REFUSED" -> terminal(order.next("REFUSED", "", 0));
            case "REVIEW" -> save(order.next("REVIEW", "", 0));
            case "APPLIED" -> {
                var quote = currentQuote(order);
                if (quote == null) {
                    save(order.next("REFUNDING", "PRECONDITION_CHANGED", order.fee()));
                    return;
                }
                launch(order, quote);
            }
            default -> { }
        }
    }

    private Quote currentQuote(Order order) throws ReflectiveOperationException {
        var quote = quote(order.actor(), sourceLinks.get(order.id()), targetLinks.get(order.id()));
        return quote != null && quote.fee() == order.fee() && order.sponsor().equals(quote.sponsor().getId())
                && order.defender().equals(quote.defender().getId()) ? quote : null;
    }

    private void launch(Order order, Quote quote) throws ReflectiveOperationException {
        var manager = invoke(type(MANAGER), "getManager");
        float stock = ((Number) invoke(manager, "getFleetRequestStock")).floatValue();
        var fleetType = type(REQUEST + "$FleetType");
        Object invasion = staticField(fleetType, "INVASION");
        float duration = ((Number) invoke(type(REQUEST), "getTimeToLaunch", (float) FP, invasion)).floatValue();
        if (!Float.isFinite(stock) || stock < FP || !Float.isFinite(duration) || duration <= 0) {
            save(order.next("REFUNDING", "PRECONDITION_CHANGED", order.fee()));
            return;
        }
        save(order.next("LAUNCHING", "", 0));
        var intel = create(quote, duration);
        runs.put(order.id(), intel);
        // The native event is faction-run. Its player fee and player-spawned fields stay at defaults,
        // so all guest accounting remains in the per-player transfer journal.
        invoke(intel, "init");
        if (intel.isEnded() || intel.getActionStage() == null) {
            save(order.next("REFUNDING", "ROUTE_UNAVAILABLE", order.fee()));
            return;
        }
        invoke(intel, "setMarinesTotal", MARINES);
        invoke(manager, "modifyFleetRequestStock", FP * -1);
        if (Float.compare(((Number) invoke(manager, "getFleetRequestStock")).floatValue(), stock - FP) != 0) {
            save(order.next("REVIEW", "", 0));
            return;
        }
        save(order.next("ACTIVE", "", 0).readback(intel.getRouteSourceId(), ""));
    }

    private static RaidIntel create(Quote quote, float duration) throws ReflectiveOperationException {
        var signature = MethodType.methodType(void.class, FactionAPI.class, MarketAPI.class, MarketAPI.class,
                float.class, float.class);
        try {
            return (RaidIntel) MethodHandles.publicLookup().findConstructor(type(INVASION), signature)
                    .invoke(quote.sponsor(), quote.source(), quote.target(), (float) FP, duration);
        } catch (Throwable error) {
            if (error instanceof ReflectiveOperationException ex) throw ex;
            if (error instanceof RuntimeException ex) throw ex;
            if (error instanceof Error ex) throw ex;
            throw new IllegalStateException("native invasion constructor", error);
        }
    }

    private void finish(Order order) throws ReflectiveOperationException {
        var intel = runs.get(order.id());
        if (intel == null) {
            save(order.next("REVIEW", "", 0));
            return;
        }
        if (!intel.isEnded()) return;
        var nativeResult = invoke(intel, "getOutcome");
        if (!(nativeResult instanceof Enum<?> value)) {
            save(order.next("REVIEW", "", 0));
            return;
        }
        var outcome = value.name();
        var market = targetLinks.get(order.id());
        var controller = current(market) && invoke(intel, "getTarget") == market ? market.getFactionId() : null;
        order = order.readback(order.route(), controller == null ? "" : label(controller));
        int refund = CANCELLED.contains(outcome) ? switch (intel.getCurrentStage()) {
            case 0, 1 -> order.fee();
            case 2 -> Math.round(order.fee() * 0.67f);
            case 3 -> Math.round(order.fee() * 0.33f);
            default -> 0;
        } : 0;
        if (refund > 0) save(order.next("REFUNDING", outcome, refund));
        else if (groundPending(order)) save(order.next("ENDED", outcome, 0));
        else terminal(order.next("ENDED", outcome, 0));
    }

    private boolean groundPending(Order order) throws ReflectiveOperationException {
        var intel = runs.get(order.id());
        var ground = intel == null ? null : invoke(intel, "getGroundBattle");
        return ground != null && invoke(ground, "getMarket") == targetLinks.get(order.id())
                && invoke(ground, "getOutcome") == null;
    }

    private void refund(Order order) {
        var credit = effect(order, true, order.refund());
        transfers.queue(credit);
        var status = transfers.status(credit.id());
        if ("APPLIED".equals(status)) terminal(order.next("REFUNDED", order.outcome(), order.refund()));
        else if (!"PENDING".equals(status)) save(order.next("REVIEW", order.outcome(), order.refund()));
    }

    private static CareerTransfers.Effect effect(Order order, boolean refund, int amount) {
        return new CareerTransfers.Effect(PREFIX + order.id() + (refund ? ".refund" : ".fee"), order.actor(),
                "CREDITS", "", "", amount);
    }

    private void terminal(Order order) {
        save(order);
        releaseNative(order);
    }

    private void releaseNative(Order order) {
        travelRecall.forget(order.id());
        sourceLinks.remove(order.id());
        targetLinks.remove(order.id());
        runs.remove(order.id());
    }

    private CareerBoard.Card receipt(Order order) throws ReflectiveOperationException {
        var intel = runs.get(order.id());
        String revision = order.state() + "|" + (intel == null ? "" : intel.getRouteSourceId() + "|" + intel.getCurrentStage());
        var recall = travelOffer(order, intel);
        if (!recall.isEmpty()) revision += "|" + recall;
        List<CareerBoard.Choice> actions = canAbort(order, intel) ? List.of(new CareerBoard.Choice("ABORT", "终止原生委托"))
                : recall.isEmpty() ? List.of() : List.of(new CareerBoard.Choice(NexGuestTravelRecall.CHOICE, "召回航行舰队"));
        var detail = order.sponsor() + " · 出发市场 " + order.source() + " · " + order.fee() + " 信用点";
        if (!order.route().isEmpty()) detail += " · 舰队路线 " + order.route();
        if (!order.outcome().isEmpty()) detail += " · " + order.outcome();
        if (!order.controller().isEmpty()) detail += " · 记录时市场所属 " + order.controller();
        if (order.refund() > 0) detail += " · 退款 " + order.refund() + " 信用点";
        var orbital = CoopInvasionOrbitalLink.confirmedDelegated(sector.getPersistentData(), order.id(), order.actor());
        if (orbital != null) {
            detail += " · 轨道防御已击败 · 发起玩家 " + orbital.initiator() + " · 战斗权威 " + orbital.authority();
        }
        var occupation = occupations.get(order.id());
        if (occupation != null) {
            var known = CoopJson.parseObject(occupation);
            detail += " · 原生地面战占领归属 " + known.get("faction") + " · 原属 " + known.get("oldOwner")
                    + " · 地面回合 " + known.get("groundTurn");
        }
        return CareerBoard.Card.of(PREFIX + "order." + order.id(), 10, "入侵委托 · " + order.target(), detail,
                order.actor(), order.target(), order.state(), revision, actions);
    }

    private String travelOffer(Order order, RaidIntel intel) throws ReflectiveOperationException {
        var home = sourceLinks.get(order.id());
        var target = targetLinks.get(order.id());
        if (!"ACTIVE".equals(order.state()) || !current(home) || !current(target)
                || !order.sponsor().equals(home.getFactionId()) || !order.defender().equals(target.getFactionId())) {
            travelRecall.forget(order.id());
            return "";
        }
        return travelRecall.offer(order.id(), intel, home, target, order.route());
    }

    private static boolean canAbort(Order order, RaidIntel intel) throws ReflectiveOperationException {
        return "ACTIVE".equals(order.state()) && intel != null && !intel.isEnding() && !intel.isEnded()
                && intel.getCurrentStage() >= 0 && intel.getCurrentStage() <= 1 && invoke(intel, "getOutcome") == null;
    }

    private static boolean open(String state) {
        return Set.of("PAYING", "LAUNCHING", "ACTIVE", "REFUNDING", "REVIEW").contains(state);
    }

    private void save(Order order) { orders.put(order.id(), order.write()); }

    private MarketAPI port(String actor) throws ReflectiveOperationException {
        var fleet = CoopGuestMirrorHandle.current(actor);
        var sponsor = sponsor(actor);
        if (fleet == null || fleet == sector.getPlayerFleet() || fleet.getBattle() != null || sponsor == null) return null;
        MarketAPI result = null;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (!validPort(market, fleet, sponsor)) continue;
            if (result != null) return null;
            result = market;
        }
        return result;
    }

    private Quote quote(String actor, MarketAPI origin, MarketAPI target) throws ReflectiveOperationException {
        var fleet = CoopGuestMirrorHandle.current(actor);
        var sponsor = sponsor(actor);
        if (fleet == null || fleet == sector.getPlayerFleet() || fleet.getBattle() != null || sponsor == null
                || !validPort(origin, fleet, sponsor) || !current(target) || target == origin
                || target.getFaction() == null || target.getFaction() == sponsor || !sponsor.isHostileTo(target.getFaction())
                || target.getPrimaryEntity() == null || !nonHyperspace(target)
                || !Boolean.TRUE.equals(invoke(type(MARKETS), "canBeInvaded", target, true))
                || RouteLocationCalculator.findJumpPointToUse(sponsor, target.getPrimaryEntity()) == null
                || !Boolean.TRUE.equals(staticField(type(CONFIG), "enableInvasions"))) return null;
        var manager = invoke(type(MANAGER), "getManager");
        if (manager == null) return null;
        float stock = ((Number) invoke(manager, "getFleetRequestStock")).floatValue();
        if (!Float.isFinite(stock) || stock < FP) return null;
        float fpCost = ((Number) staticField(type(CONFIG), "fleetRequestCostPerFP")).floatValue();
        float marineCost = Global.getSettings().getCommoditySpec(Commodities.MARINES).getBasePrice()
                * ((Number) staticField(type(REQUEST), "MARINE_COST_MULT")).floatValue();
        float raw = FP * fpCost + MARINES * marineCost;
        if (!Float.isFinite(raw) || raw < 1 || raw > 100_000_000) return null;
        return new Quote(fleet, origin, target, sponsor, target.getFaction(), Math.round(raw));
    }

    private FactionAPI sponsor(String actor) {
        var id = PersonalCommissions.forPlayer(sector, actor);
        if (id.isBlank() || sector.getFaction(id) == null || sector.getFaction(id).isPlayerFaction()) return null;
        return sector.getFaction(id);
    }

    private boolean validPort(MarketAPI market, CampaignFleetAPI fleet, FactionAPI sponsor) throws ReflectiveOperationException {
        return current(market) && market.getFaction() == sponsor && !market.hasCondition(Conditions.ABANDONED_STATION)
                && nonHyperspace(market) && NativeCareerMissions.near(fleet, market.getPrimaryEntity())
                && Boolean.TRUE.equals(invoke(type(MARKETS), "hasWorkingSpaceport", market));
    }

    private static boolean nonHyperspace(MarketAPI market) {
        return market.getContainingLocation() != null && !market.getContainingLocation().isHyperspace();
    }

    private boolean current(MarketAPI market) {
        return market != null && market.getId() != null && !market.getId().isBlank() && market.getId().length() <= 160
                && !market.isHidden() && market.isInEconomy() && sector.getEconomy() != null
                && sector.getEconomy().getMarket(market.getId()) == market;
    }

    private boolean enabled() {
        return NexInvasionReceipts.enabled(sector);
    }

    private static String label(String text) {
        return text == null ? "" : text.replace('\0', ' ').substring(0, Math.min(160, text.length()));
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, CoopNexerelinCompat.scriptClassLoader());
    }
}
