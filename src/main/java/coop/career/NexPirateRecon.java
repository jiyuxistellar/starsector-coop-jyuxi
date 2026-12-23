package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCells;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCellsIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import coop.compat.CoopNexCommandLedger;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Owner-funded contracts for exact native pirate-base and Luddic Path cell targets. */
final class NexPirateRecon {
    static final String PREFIX = "nex-recon.";
    private static final String AGENT = "exerelin.campaign.intel.agents.AgentIntel";
    private static final String ACTION = "exerelin.campaign.intel.agents.FindPirateBase";
    private static final String INFILTRATE = "exerelin.campaign.intel.agents.InfiltrateCell";

    private enum Kind { PIRATE, CELL }
    private static final String MANAGER = "exerelin.campaign.CovertOpsManager";
    private static final String TARGETS = "coop.career.nexPirateReconTargets.v1";
    private static final String RUNS = "coop.career.nexPirateReconRuns.v1";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BooleanSupplier available;
    private final Map<String, String> orders, reviewPhases;
    private final Map<String, IntelInfoPlugin> targets;
    private final Map<String, IntelInfoPlugin> runs;
    private final Map<String, Map<String, CellOffer>> cellOffers = new LinkedHashMap<>();

    private record CellOffer(IntelInfoPlugin target, String nonce) {}

    /** A saveable native-intel script checks that exactly the hired target remains active. */
    private static final class ReconScript implements EveryFrameScript {
        private final IntelInfoPlugin action;
        private final MarketAPI market;
        private final PirateBaseIntel target;
        private final LuddicPathCellsIntel cell;
        private final FactionAPI sponsor;

        ReconScript(IntelInfoPlugin action, MarketAPI market, PirateBaseIntel target) {
            this.action = action;
            this.market = market;
            this.target = target;
            this.cell = null;
            this.sponsor = null;
        }

        ReconScript(IntelInfoPlugin action, MarketAPI market, LuddicPathCellsIntel cell, FactionAPI sponsor) {
            this.action = action;
            this.market = market;
            this.target = null;
            this.cell = cell;
            this.sponsor = sponsor;
        }

        @Override
        public boolean isDone() { return action.isEnded(); }

        @Override
        public boolean runWhilePaused() { return false; }

        @Override
        public void advance(float amount) {
            try {
                if (invoke(action, "getResult") != null) return;
                boolean valid = cell != null
                        ? cellAllowed() && isLiveMarket(market) && market.getFaction() == sponsor && activeCell(market) == cell
                        : hidden(target) && invoke(type(ACTION), "getRelevantPirateBase", market) == target;
                if (!valid) {
                    invoke(action, "abort");
                    return;
                }
                ((EveryFrameScript) action).advance(amount);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Native recon branch failed", ex);
                try {
                    if (invoke(action, "getResult") == null) invoke(action, "abort");
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                    // The original order remains available for campaign readback.
                }
            }
        }
    }

    private record Quote(Kind kind, MarketAPI market, FactionAPI sponsor, IntelInfoPlugin target, String source, int cost) {
        String version() {
            var identity = kind == Kind.PIRATE ? List.of(market.getId(), sponsor.getId(),
                    ((PirateBaseIntel) target).getMarket().getId(), source, cost)
                    : List.of(market.getId(), sponsor.getId(), Kind.CELL.name(), source, cost);
            return CareerBoard.hash(CoopNexCommandLedger.json(identity));
        }
    }

    private record Order(Kind kind, String id, String player, String market, String version, int cost, String state, int refund) {
        Order as(String next, int returned) { return new Order(kind, id, player, market, version, cost, next, returned); }

        String write() {
            return CoopNexCommandLedger.json(Map.of("kind", kind.name(), "id", id, "player", player, "market", market,
                    "revision", version, "cost", cost, "state", state, "refund", refund));
        }

        static Order read(String value) {
            var m = CoopJson.parseObject(value);
            var kind = Kind.valueOf((String) m.getOrDefault("kind", Kind.PIRATE.name()));
            return new Order(kind, (String) m.get("id"), (String) m.get("player"), (String) m.get("market"),
                    (String) m.get("revision"), ((Number) m.get("cost")).intValue(),
                    (String) m.get("state"), ((Number) m.get("refund")).intValue());
        }
    }

    NexPirateRecon(SectorAPI sector, String host, CareerTransfers transfers) {
        this(sector, host, transfers, NexPirateRecon::isEnabled);
    }

    @SuppressWarnings("unchecked")
    NexPirateRecon(SectorAPI sector, String host, CareerTransfers transfers, BooleanSupplier available) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.available = available;
        var save = sector.getPersistentData();
        orders = CareerBoard.table(save, "nexPirateRecon");
        reviewPhases = CareerBoard.table(save, "nexPirateReconReview");
        targets = (Map<String, IntelInfoPlugin>) save.computeIfAbsent(TARGETS, key -> new LinkedHashMap<>());
        runs = (Map<String, IntelInfoPlugin>) save.computeIfAbsent(RUNS, key -> new LinkedHashMap<>());
    }

    List<CareerBoard.Card> cards(String actor) {
        if (host.equals(actor) || !available.getAsBoolean()) return List.of();
        List<CareerBoard.Card> cards = new ArrayList<>();
        var activeOrders = rows();
        var previousCellOffers = cellOffers.remove(actor);
        var currentCellOffers = new LinkedHashMap<String, CellOffer>();
        try {
            for (var order : activeOrders) {
                if (!actor.equals(order.player())) continue;
                var action = runs.get(order.id());
                var target = targets.get(order.id());
                var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(order.market());
                String marketName = market == null ? order.market() : label(market.getName());
                boolean abort = "RUNNING".equals(order.state()) && action != null && yes(action, "canAbort")
                        && !action.isEnding() && !action.isEnded() && target != null && validTarget(order.kind(), market, target);
                String result = "SUCCESS".equals(order.state()) ? resultDescription(target) : "";
                String refund = order.refund() > 0 ? " · 退还 " + order.refund() + " 信用点" : "";
                String title = (order.kind() == Kind.CELL ? "遏制左径 · " : "特工侦察 · ") + marketName;
                cards.add(CareerBoard.Card.of(PREFIX + "order." + order.id(), 10, title,
                        "合同特工 " + order.id().substring(0, 8) + " · 费用 " + order.cost() + " 信用点" + refund + result,
                        actor, order.market(), labelState(order.state()), order.write(),
                        abort ? List.of(new CareerBoard.Choice("ABORT", "终止本人侦察合同"))
                                : "REVIEW".equals(order.state()) ? List.of(new CareerBoard.Choice("RECHECK","复核本人侦察和费用")) : List.of()));
            }
            if (activeOrders.stream().anyMatch(order -> actor.equals(order.player()) && active(order))
                    || sector.getEconomy() == null) return cards;
            for (var market : sector.getEconomy().getMarketsCopy()) {
                var pirate = quote(actor, market, Kind.PIRATE);
                if (open(pirate, activeOrders)) cards.add(offer(actor, pirate, ""));
                var cell = quote(actor, market, Kind.CELL);
                if (!open(cell, activeOrders)) continue;
                var old = previousCellOffers == null ? null : previousCellOffers.get(market.getId());
                var current = old != null && old.target() == cell.target() ? old : new CellOffer(cell.target(), UUID.randomUUID().toString());
                currentCellOffers.put(market.getId(), current);
                cards.add(offer(actor, cell, current.nonce()));
            }
            return cards;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            CoopLog.debug(getClass(), "Nex recon catalogue unavailable: " + ex.getClass().getSimpleName());
            return cards;
        } finally {
            if (!currentCellOffers.isEmpty()) cellOffers.put(actor, currentCellOffers);
        }
    }

    private boolean open(Quote quote, List<Order> activeOrders) {
        return quote != null && activeOrders.stream().noneMatch(order -> targets.get(order.id()) == quote.target() && active(order));
    }

    private static CareerBoard.Card offer(String player, Quote quote, String nonce) {
        var market = quote.market();
        boolean cell = quote.kind() == Kind.CELL;
        return CareerBoard.Card.of(PREFIX + (cell ? "cell." : "market.") + market.getId(), 10,
                (cell ? "遏制左径 · " : "特工侦察 · ") + label(market.getName()),
                (cell ? "渗透该市场的活跃左径分支 · " : "调查海盗活动 · ") + quote.cost() + " 信用点",
                player, market.getId(), "可签约", quote.version() + nonce, List.of(new CareerBoard.Choice(
                        cell ? "START_CELL" : "START", cell ? "雇用合同特工渗透当地左径分支" : "雇用合同特工调查当地海盗活动")));
    }

    private static String resultDescription(IntelInfoPlugin target) {
        if (target instanceof PirateBaseIntel base && base.getMarket() != null)
            return " · 已发现 " + label(base.getMarket().getName());
        return target instanceof LuddicPathCellsIntel ? " · 已遏制当地左径分支" : "";
    }

    String execute(String actor, CareerBoard.Card card, String option) {
        if (!available.getAsBoolean() || host.equals(actor) || !actor.equals(card.owner())) return "此人无法操作";
        try {
            boolean cell = "START_CELL".equals(option) && card.id().startsWith(PREFIX + "cell.");
            if (cell || "START".equals(option) && card.id().startsWith(PREFIX + "market.")) {
                var orders = rows();
                if (orders.stream().anyMatch(order -> actor.equals(order.player()) && active(order)))
                    return "已有本人侦察合同在执行";
                var kind = cell ? Kind.CELL : Kind.PIRATE;
                Quote quote = quote(actor, sector.getEconomy().getMarket(card.target()), kind);
                if (!open(quote, orders)) return "目标、费用或所属势力已变化";
                var current = cell ? cellOffers.getOrDefault(actor, Map.of()).get(card.target()) : null;
                if (cell && (current == null || current.target() != quote.target())) return "左径分支已变化，请刷新";
                var live = offer(actor, quote, cell ? current.nonce() : "");
                if (!live.id().equals(card.id()) || !live.revision().equals(card.revision())) return "合同报价已变化，请刷新";
                var order = new Order(kind, UUID.randomUUID().toString(), actor, quote.market().getId(), quote.version(),
                        quote.cost(), "PAYING", 0);
                targets.put(order.id(), quote.target());
                save(order);
                return "等待本人信用点扣除回执";
            }
            if ("RECHECK".equals(option) && card.id().startsWith(PREFIX + "order.")) return recheck(actor,card);
            if ("ABORT".equals(option) && card.id().startsWith(PREFIX + "order.")) {
                String id = card.id().substring((PREFIX + "order.").length());
                var order = orders.get(id);
                var action = runs.get(id);
                var target = targets.get(id);
                if (order == null || action == null || target == null) return "该侦察已结束";
                Order existing = Order.read(order);
                var market = sector.getEconomy().getMarket(existing.market());
                if (!actor.equals(existing.player()) || !"RUNNING".equals(existing.state()) || !yes(action, "canAbort")
                        || !validTarget(existing.kind(), market, target))
                    return "该侦察已结束";
                int refund = ((Number) invoke(action, "getAbortRefund")).intValue();
                if (refund < 0 || refund > existing.cost()) return "原生退款金额无法核对";
                save(existing.as("ABORTING", refund));
                abort(existing.as("ABORTING", refund), action);
                return "已终止本人侦察合同";
            }
            return "操作已过期";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return "原生侦察状态无法核对";
        }
    }

    private String recheck(String actor, CareerBoard.Card card) throws ReflectiveOperationException {
        var raw=orders.get(card.id().substring((PREFIX+"order.").length()));
        if (raw==null || !cards(actor).contains(card)) return "侦察回执已变化";
        var order=Order.read(raw);
        if (!actor.equals(order.player()) || !"REVIEW".equals(order.state())) return "侦察回执已变化";
        var payment=transfer(order,false,order.cost());
        var action=runs.get(order.id());
        var phase=reviewPhases.get(order.id());
        if (order.refund()>0 && ("REFUNDING".equals(phase) || transfers.isQueued(transfer(order,true,order.refund()).id()))) {
            transfers.recheck(transfer(order,true,order.refund()));
            phase="REFUNDING";
        } else if ("ABORTING".equals(phase) && action!=null) {
            phase=invoke(action,"getResult")!=null?"RUNNING":"ABORTING";
        } else if (action!=null && (action.isEnded() || invoke(action,"getResult")!=null || scriptRegistered(action))) {
            phase="RUNNING";
        } else if (action!=null || "STARTING".equals(phase)) {
            if (action!=null) {
                if (!"STARTING".equals(phase)) return "缺少原特工活动的执行凭据";
                runs.remove(order.id());
            }
            save(order.as("REFUNDING",order.cost()));
            return "确认原侦察尚未登记，按原款项结算退款";
        } else if ("REVIEW".equals(transfers.status(payment.id())) || "PAYING".equals(phase)) {
            phase="PAYING";
        } else if ("REFUNDING".equals(phase)) {
            phase="REFUNDING";
        } else return "原特工行动及目标凭据暂不完整";
        transfers.recheck(payment);
        save(order.as(phase,order.refund()));
        return "已提交本人侦察合同复核";
    }

    private boolean scriptRegistered(IntelInfoPlugin action) {
        return sector.getScripts().stream().anyMatch(script -> script instanceof ReconScript recon && recon.action==action);
    }

    void advance() {
        if (!available.getAsBoolean() || sector.getEconomy() == null) return;
        cellOffers.keySet().removeIf(actor -> CoopGuestMirrorHandle.current(actor) == null);
        for (var order : rows()) {
            try {
                switch (order.state()) {
                    case "PAYING" -> pay(order);
                    case "STARTING" -> save(order.as("REVIEW", 0));
                    case "RUNNING" -> observe(order);
                    case "ABORTING" -> abort(order, runs.get(order.id()));
                    case "REFUNDING" -> refund(order);
                    default -> { }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                CoopLog.warn(getClass(), "Native recon contract requires review: " + order.id(), ex);
                Order latest = Order.read(orders.get(order.id()));
                if ("PAYING".equals(latest.state())) save(latest.as("REFUNDING", latest.cost()));
                else save(latest.as("REVIEW", latest.refund()));
            }
        }
    }

    private void pay(Order order) throws ReflectiveOperationException {
        Quote quote = quote(order.player(), sector.getEconomy().getMarket(order.market()), order.kind());
        if (quote == null || targets.get(order.id()) != quote.target() || !quote.version().equals(order.version())) {
            save(order.as("REFUNDING", order.cost()));
            return;
        }
        var debit = transfer(order, false, order.cost());
        transfers.queue(debit);
        String status = transfers.status(debit.id());
        if ("PENDING".equals(status)) return;
        if (!"APPLIED".equals(status)) {
            save(order.as("REFUSED".equals(status) ? "CANCELLED" : "REVIEW", 0));
            return;
        }
        save(order.as("STARTING", 0));
        var person = Global.getFactory().createPerson();
        person.setId("coop.agent." + order.id());
        person.setFaction(quote.sponsor().getId());
        person.setRankId(Ranks.AGENT);
        person.setPostId(Ranks.POST_AGENT);
        var action = prepare(quote.kind(), quote.market(), quote.sponsor(), person);
        runs.put(order.id(), action);
        invoke(action, "init");
        if (((Number) invoke(action, "getCost")).intValue() != order.cost())
            throw new IllegalStateException("native action fee changed");
        sector.addScript(quote.kind() == Kind.CELL
                ? new ReconScript(action, quote.market(), (LuddicPathCellsIntel) quote.target(), quote.sponsor())
                : new ReconScript(action, quote.market(), (PirateBaseIntel) quote.target()));
        save(order.as("RUNNING", 0));
    }

    private void observe(Order order) throws ReflectiveOperationException {
        var action = runs.get(order.id());
        var target = targets.get(order.id());
        if (action == null || target == null) {
            save(order.as("REVIEW", 0));
            return;
        }
        Object result = invoke(action, "getResult");
        if (result != null) {
            if (!action.isEnded()) invoke(action, "endImmediately");
            boolean success = yes(result, "isSuccessful");
            String state = success && effectConfirmed(order, target) ? "SUCCESS" : "REVIEW";
            if (!success && order.kind() == Kind.CELL) state = "FAILED";
            save(order.as(state, 0));
            if (!"REVIEW".equals(state)) runs.remove(order.id());
        } else if (action.isEnding() || action.isEnded()) {
            int refund = ((Number) invoke(action, "getAbortRefund")).intValue();
            if (refund < 0 || refund > order.cost()) save(order.as("REVIEW", 0));
            else save(order.as("REFUNDING", refund));
            runs.remove(order.id());
        }
    }

    private boolean effectConfirmed(Order order, IntelInfoPlugin target) {
        if (target instanceof PirateBaseIntel base) return order.kind() == Kind.PIRATE && base.isPlayerVisible();
        if (order.kind() != Kind.CELL || !(target instanceof LuddicPathCellsIntel cell)) return false;
        var market = sector.getEconomy().getMarket(order.market());
        return cell == currentCell(market) && cell.isSleeper() && Float.isFinite(cell.getSleeperTimeout()) && cell.getSleeperTimeout() > 0f;
    }

    private void abort(Order order, IntelInfoPlugin action) throws ReflectiveOperationException {
        if (action == null || invoke(action, "getResult") != null) {
            save(order.as("REVIEW", order.refund()));
            return;
        }
        if (!action.isEnded()) invoke(action, "abort");
        if (!action.isEnded()) throw new IllegalStateException("native abort not confirmed");
        save(order.as("REFUNDING", order.refund()));
        runs.remove(order.id());
    }

    private void refund(Order order) {
        var debit = transfer(order, false, order.cost());
        if (!transfers.isQueued(debit.id()) || "REFUSED".equals(transfers.status(debit.id()))) {
            save(order.as("CANCELLED", 0));
            return;
        }
        String paid = transfers.status(debit.id());
        if ("PENDING".equals(paid)) return;
        if (!"APPLIED".equals(paid)) {
            save(order.as("REVIEW", order.refund()));
            return;
        }
        if (order.refund() == 0) {
            save(order.as("CANCELLED", 0));
            return;
        }
        var credit = transfer(order, true, order.refund());
        transfers.queue(credit);
        String done = transfers.status(credit.id());
        if (!"PENDING".equals(done))
            save(order.as("APPLIED".equals(done) ? "CANCELLED" : "REVIEW", order.refund()));
    }

    private Quote quote(String actor, MarketAPI market, Kind kind) throws ReflectiveOperationException {
        CampaignFleetAPI fleet = CoopGuestMirrorHandle.current(actor);
        if (fleet == null || fleet == sector.getPlayerFleet() || fleet.getBattle() != null || market == null
                || market.isHidden() || !market.isInEconomy() || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())) return null;
        if (fleet.getId() == null || fleet.getId().isBlank() || market.getId() == null || market.getId().length() > 130) return null;
        String commission = PersonalCommissions.forPlayer(sector, actor);
        FactionAPI sponsor = sector.getFaction(commission.isEmpty() ? Factions.PLAYER : commission);
        if (sponsor == null || market.getFaction() == null || sponsor.isHostileTo(market.getFaction())) return null;
        IntelInfoPlugin target;
        if (kind == Kind.CELL) {
            // Native infiltration adjusts the colony's faction relations when it differs from the sponsor.
            // This contract applies to the sponsoring faction's own colonies.
            if (Global.getSector() != sector || !cellAllowed() || market.getFaction() != sponsor
                    || sector.getFaction(Factions.LUDDIC_PATH) == null) return null;
            target = activeCell(market);
        } else {
            if (!(invoke(type(ACTION), "getRelevantPirateBase", market) instanceof PirateBaseIntel base)
                    || !hidden(base) || base.getMarket() == null || base.getMarket().getId() == null) return null;
            target = base;
        }
        if (target == null || invoke(type(MANAGER), "getManager") == null) return null;
        var action = prepare(kind, market, sponsor, null);
        int cost = ((Number) invoke(action, "getCost")).intValue();
        return cost <= 0 || cost > 100000000 ? null : new Quote(kind, market, sponsor, target, fleet.getId(), cost);
    }

    private static IntelInfoPlugin prepare(Kind kind, MarketAPI market, FactionAPI sponsor, PersonAPI person)
            throws ReflectiveOperationException {
        Class<?> agentClass = type(AGENT);
        Object agent = create(agentClass, MethodType.methodType(void.class, PersonAPI.class, FactionAPI.class, int.class),
                person, sponsor, 1);
        invoke(agent, "setMarket", market);
        IntelInfoPlugin action;
        if (kind == Kind.CELL) {
            var targetFaction = Global.getSector().getFaction(Factions.LUDDIC_PATH);
            action = (IntelInfoPlugin) create(type(INFILTRATE), MethodType.methodType(void.class, agentClass, MarketAPI.class,
                    FactionAPI.class, FactionAPI.class, boolean.class, Map.class), agent, market, sponsor, targetFaction, false,
                    new LinkedHashMap<>());
        } else {
            action = (IntelInfoPlugin) create(type(ACTION), MethodType.methodType(void.class, agentClass, MarketAPI.class,
                    FactionAPI.class, boolean.class, Map.class), agent, market, sponsor, false, new LinkedHashMap<>());
        }
        invoke(agent, "addAction", action);
        return action;
    }

    private static Object create(Class<?> owner, MethodType type, Object... args) throws ReflectiveOperationException {
        try {
            return MethodHandles.publicLookup().findConstructor(owner, type).invokeWithArguments(args);
        } catch (RuntimeException | Error ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new ReflectiveOperationException("Nex recon constructor does not match", ex);
        }
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, CoopNexerelinCompat.scriptClassLoader());
    }

    private static boolean isEnabled() {
        if (Global.getSettings() == null) return false;
        var status = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return status.enabled() && status.dependenciesPresent() && CoopNexVersions.supports(status.nexerelin().version());
    }

    private static boolean cellAllowed() {
        if (Global.getSettings() == null) return false;
        var status = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return status.enabled() && status.dependenciesPresent()
                && "0.12.2d".equals(CoopNexVersions.identity(status.nexerelin().version()));
    }

    private static boolean yes(Object object, String operation) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(invoke(object, operation));
    }

    private static boolean hidden(PirateBaseIntel base) {
        return base != null && !base.isPlayerVisible() && !base.isEnding() && !base.isEnded();
    }

    private static LuddicPathCellsIntel currentCell(MarketAPI market) {
        if (market == null) return null;
        var condition = market.getCondition(Conditions.PATHER_CELLS);
        if (condition == null || !(condition.getPlugin() instanceof LuddicPathCells cells)) return null;
        var cell = cells.getIntel();
        return cell != null && cell.getMarket() == market ? cell : null;
    }

    private static LuddicPathCellsIntel activeCell(MarketAPI market) {
        var cell = currentCell(market);
        return cell == null || cell.isSleeper() || cell.isEnding() || cell.isEnded()
                || !Float.isFinite(cell.getSleeperTimeout()) || cell.getSleeperTimeout() > 0f ? null : cell;
    }

    private static boolean isLiveMarket(MarketAPI market) {
        var sector = Global.getSector();
        return sector != null && sector.getEconomy() != null && market.isInEconomy()
                && sector.getEconomy().getMarket(market.getId()) == market;
    }

    private static boolean validTarget(Kind kind, MarketAPI market, IntelInfoPlugin target) {
        return kind == Kind.PIRATE ? target instanceof PirateBaseIntel base && hidden(base) : activeCell(market) == target;
    }

    private static boolean active(Order order) {
        return !List.of("SUCCESS", "FAILED", "CANCELLED").contains(order.state());
    }

    private List<Order> rows() { return orders.values().stream().map(Order::read).toList(); }

    private void save(Order order) {
        if ("REVIEW".equals(order.state())) {
            var raw=orders.get(order.id());
            if (raw!=null) {
                var previous=Order.read(raw);
                if (!"REVIEW".equals(previous.state())) reviewPhases.put(order.id(),previous.state());
            }
        } else if (!active(order)) reviewPhases.remove(order.id());
        orders.put(order.id(), order.write());
    }

    private static CareerTransfers.Effect transfer(Order order, boolean refund, int amount) {
        return new CareerTransfers.Effect("nex-recon." + order.id() + (refund ? ".refund" : ".credits"),
                order.player(), "CREDITS", "", "", refund ? amount : -amount);
    }

    private static String label(String value) {
        if (value == null) return "";
        String safe = value.replace('\0', ' ').replace('\r', ' ').replace('\n', ' ');
        return safe.substring(0, Math.min(150, safe.length()));
    }

    private static String labelState(String state) {
        return switch (state) {
            case "PAYING" -> "等待本人付款";
            case "STARTING", "RUNNING" -> "原生侦察进行中";
            case "SUCCESS" -> "侦察已完成";
            case "FAILED" -> "原生渗透未成功";
            case "ABORTING", "REFUNDING" -> "等待原生终止及退款";
            case "CANCELLED" -> "侦察已终止";
            default -> "侦察待核对";
        };
    }
}
