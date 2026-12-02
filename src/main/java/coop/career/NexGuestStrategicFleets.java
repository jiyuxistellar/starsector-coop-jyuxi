package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteSegment;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Host-side ownership and payment journal for guest-sponsored native special task groups. */
final class NexGuestStrategicFleets {
    static final String PREFIX = "nex.strategy.guest.";
    static final String BOOK = "strategicGuestFleets";
    private static final String PORTS = "coop.nex.strategicGuestPorts.v1";
    private static final String NATIVE = "coop.nex.strategicGuestIntel.v1";
    private static final String REQUEST = "REQUEST";
    private static final int MAX_ORDERS = 512;
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Function<String, CampaignFleetAPI> actors;
    private final Function<String, String> commissions;
    private final Map<String, String> journal;
    private final Map<String, MarketAPI> ports;
    private final Map<String, IntelInfoPlugin> runs;
    private final Map<String, Quote> offered = new LinkedHashMap<>();
    private final Map<String, OrderOffer> commands = new LinkedHashMap<>();
    private Native nativeFleet;

    interface Native {
        Terms terms(MarketAPI port);
        IntelInfoPlugin prepare(MarketAPI port, Terms terms);
        Launch launch(MarketAPI port, Terms terms, IntelInfoPlugin pinned);
        boolean launched(MarketAPI port, IntelInfoPlugin pinned);
        RouteView observe(MarketAPI port, IntelInfoPlugin pinned, CampaignFleetAPI actor);
        boolean assign(RouteView view, Action action);
    }

    record Terms(int fleetPoints, int fee) { }
    enum Launch { ACTIVE, REFUND, REVIEW }
    enum Action { PATROL, RECALL }
    enum Phase { FUNDING, STARTING, ACTIVE, REFUNDING, REFUNDED, DECLINED, ENDED, REVIEW }

    record RouteView(RouteData route, RouteSegment segment, Object task, CampaignFleetAPI fleet,
                     CampaignFleetAPI actor, SectorEntityToken currentTarget, SectorEntityToken patrol,
                     SectorEntityToken home, String phase, String position) {
        boolean same(RouteView other) {
            return route == other.route && segment == other.segment && task == other.task && fleet == other.fleet
                    && actor == other.actor && currentTarget == other.currentTarget && patrol == other.patrol && home == other.home
                    && phase.equals(other.phase);
        }

        SectorEntityToken destination(Action action) { return action == Action.PATROL ? patrol : home; }
    }

    private record Quote(CampaignFleetAPI actor, MarketAPI port, Terms terms) { }
    private record OrderOffer(RouteView view, String version) { }
    record Order(String id, String owner, String port, String faction, Terms terms, Phase phase) {
        Order with(Phase value) { return new Order(id, owner, port, faction, terms, value); }

        String write() {
            return json(Map.of("id", id, "owner", owner, "port", port, "faction", faction,
                    "fp", terms.fleetPoints(), "fee", terms.fee(), "phase", phase.name()));
        }

        static Order read(String raw) {
            var value = CoopJson.parseObject(raw);
            return new Order((String) value.get("id"), (String) value.get("owner"), (String) value.get("port"),
                    (String) value.get("faction"), new Terms(Math.toIntExact(((Number) value.get("fp")).longValue()),
                    Math.toIntExact(((Number) value.get("fee")).longValue())), Phase.valueOf((String) value.get("phase")));
        }

        boolean occupiesSlot() { return switch (phase) {
            case FUNDING, STARTING, ACTIVE, REVIEW -> true;
            default -> false;
        }; }
    }

    NexGuestStrategicFleets(SectorAPI sector, String host, CareerTransfers transfers) {
        this(sector, host, transfers, CoopGuestMirrorHandle::current,
                player -> PersonalCommissions.forPlayer(sector, player), null);
    }

    NexGuestStrategicFleets(SectorAPI sector, String host, CareerTransfers transfers,
                            Function<String, CampaignFleetAPI> actors, Function<String, String> commissions, Native nativeFleet) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.actors = actors;
        this.commissions = commissions;
        this.nativeFleet = nativeFleet;
        var data = sector.getPersistentData();
        journal = CareerBoard.table(data, BOOK);
        ports = references(data, PORTS);
        runs = references(data, NATIVE);
    }

    @SuppressWarnings("unchecked")
    private static <T> Map<String, T> references(Map<String, Object> data, String key) {
        return (Map<String, T>) data.computeIfAbsent(key, ignored -> new LinkedHashMap<String, T>());
    }

    private Native access() {
        if (nativeFleet == null && NexInvasionReceipts.enabled(sector)) nativeFleet = new NexGuestStrategicNative();
        return nativeFleet;
    }

    List<CareerBoard.Card> cards(String owner) {
        if (host.equals(owner)) return List.of();
        var engine = access();
        if (engine == null) return List.of();
        var actor = actors.apply(owner);
        offered.remove(owner);
        var rows = new ArrayList<CareerBoard.Card>();
        var entries = new ArrayList<>(journal.values());
        Collections.reverse(entries);
        boolean occupied = false;
        for (String raw : entries) {
            var order = Order.read(raw);
            if (!owner.equals(order.owner())) continue;
            if (order.occupiesSlot()) occupied = true;
            if (rows.size() < 8) rows.add(status(order, view(engine, order, actor)));
        }
        if (occupied || journal.size() >= MAX_ORDERS || actor == null || sector.getEconomy() == null) return rows;
        var candidate = sector.getEconomy().getMarketsCopy().stream()
                .filter(port -> eligible(owner, actor, port)).findFirst().orElse(null);
        if (candidate == null) return rows;
        var terms = engine.terms(candidate);
        if (terms == null) return rows;
        var quote = new Quote(actor, candidate, terms);
        offered.put(owner, quote);
        rows.add(offer(owner, quote));
        return rows;
    }

    private boolean eligible(String owner, CampaignFleetAPI actor, MarketAPI port) {
        return actor != null && valid(actor.getId()) && actor.isAlive() && actor.getBattle() == null && canonical(port)
                && commissions.apply(owner).equals(port.getFactionId())
                && NativeCareerMissions.near(actor, port.getPrimaryEntity());
    }

    private boolean canonical(MarketAPI port) {
        return port != null && sector.getEconomy() != null && port.isInEconomy() && !port.isHidden() && port.getFaction() != null
                && valid(port.getId()) && valid(port.getFactionId()) && port.getFaction() == sector.getFaction(port.getFactionId())
                && sector.getEconomy().getMarket(port.getId()) == port && port.getPrimaryEntity() != null;
    }

    private static boolean valid(String id) { return id != null && !id.isBlank() && id.length() <= 160; }

    private static CareerBoard.Card offer(String owner, Quote quote) {
        return CareerBoard.Card.of(PREFIX + "request", 11, "委任特遣舰队",
                label(quote.port().getName()) + " · " + quote.terms().fleetPoints() + " 舰队点 · " + quote.terms().fee() + " 信用点",
                owner, quote.port().getId(), "可委托", json(List.of(quote.actor().getId(), quote.port().getFactionId(),
                        quote.terms().fleetPoints(), quote.terms().fee())), List.of(new CareerBoard.Choice(REQUEST, "支付并申请")));
    }

    private RouteView view(Native engine, Order order, CampaignFleetAPI actor) {
        if (order.phase() != Phase.ACTIVE) return null;
        var port = ports.get(order.id());
        var pinned = runs.get(order.id());
        if (!canonical(port) || pinned == null || pinned.isEnding() || pinned.isEnded()
                || !order.faction().equals(port.getFactionId())) return null;
        return engine.observe(port, pinned, actor);
    }

    private CareerBoard.Card status(Order order, RouteView view) {
        String target = view == null || view.currentTarget() == null ? "" : Objects.toString(view.currentTarget().getId(), "");
        if (!target.isEmpty() && !valid(target)) target = "";
        var actions = new ArrayList<CareerBoard.Choice>();
        if (view != null && view.actor() != null && order.faction().equals(commissions.apply(order.owner()))) {
            if (view.patrol() != null && (view.currentTarget() != view.patrol() || !"PATROL".equals(view.phase())))
                actions.add(new CareerBoard.Choice(Action.PATROL.name(), "指派巡逻当前星系"));
            if (view.home() != null && (view.currentTarget() != view.home() || !"WAIT_ORBIT".equals(view.phase())))
                actions.add(new CareerBoard.Choice(Action.RECALL.name(), "召回至出发港"));
        }
        String identity = order.id();
        if (actions.isEmpty()) commands.remove(order.id());
        else {
            var current = commands.get(order.id());
            if (current == null || !current.view().same(view)) {
                current = new OrderOffer(view, UUID.randomUUID().toString());
                commands.put(order.id(), current);
            }
            identity = current.version();
        }
        String state = switch (order.phase()) {
            case FUNDING, STARTING -> "等待成立";
            case ACTIVE -> "执勤中";
            case REFUNDING -> "等待退款";
            case REFUNDED -> "已退款";
            case DECLINED -> "未支付";
            case ENDED -> "舰队已结束";
            case REVIEW -> "待核对";
        };
        String detail = order.port() + " · " + order.terms().fee() + " 信用点";
        if (view != null) {
            var destination = view.currentTarget();
            detail += " · " + view.phase() + " · " + label(view.position())
                    + (destination == null ? "" : " · 目标 " + label(destination.getName()));
        }
        String revision = CareerBoard.hash(json(List.of(identity, target, state, actions.stream().map(CareerBoard.Choice::id).toList())));
        return new CareerBoard.Card(PREFIX + order.id(), 11, "委任特遣舰队", detail, order.owner(), target, state, revision, actions);
    }

    String execute(String owner, CareerBoard.Card card, String choice) {
        var engine = access();
        if (engine == null || host.equals(owner) || !owner.equals(card.owner()) || !card.id().startsWith(PREFIX)) return "不是本人舰队";
        var actor = actors.apply(owner);
        if (REQUEST.equals(choice) && card.id().equals(PREFIX + "request")) {
            var quote = offered.remove(owner);
            if (quote == null || quote.actor() != actor || !eligible(owner, actor, quote.port())
                    || !quote.terms().equals(engine.terms(quote.port())) || !offer(owner, quote).revision().equals(card.revision())
                    || journal.size() >= MAX_ORDERS || journal.values().stream().map(Order::read)
                    .anyMatch(order -> owner.equals(order.owner()) && order.occupiesSlot())) return "委托条件已变化";
            String id = UUID.randomUUID().toString();
            var order = new Order(id, owner, quote.port().getId(), quote.port().getFactionId(), quote.terms(), Phase.FUNDING);
            ports.put(id, quote.port());
            write(order);
            transfers.queue(fee(order));
            return "已登记个人委托，等待扣款回执";
        }
        Action action;
        try { action = Action.valueOf(choice); }
        catch (IllegalArgumentException invalid) { return "无法识别的战略命令"; }
        String id = card.id().substring(PREFIX.length());
        var raw = journal.get(id);
        if (raw == null) return "找不到该舰队";
        var order = Order.read(raw);
        if (!owner.equals(order.owner()) || !order.faction().equals(commissions.apply(owner))) return "当前没有该舰队的命令权限";
        var view = view(engine, order, actor);
        var current = status(order, view);
        if (!current.revision().equals(card.revision()) || current.choices().stream().noneMatch(option -> choice.equals(option.id())))
            return "舰队路线或目标已变化，请刷新";
        commands.remove(id);
        return engine.assign(view, action) ? "已提交原生舰队命令" : "原生舰队命令待核对";
    }

    void advance() {
        if (journal.isEmpty()) return;
        var engine = access();
        if (engine == null) return;
        for (String raw : List.copyOf(journal.values())) {
            var order = Order.read(raw);
            try { advance(engine, order); }
            catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(getClass(), "Native guest task group requires verification " + order.id(), unavailable);
            }
        }
    }

    private void advance(Native engine, Order order) {
        switch (order.phase()) {
            case FUNDING -> {
                var payment = fee(order);
                if (!transfers.isQueued(payment.id())) transfers.queue(payment);
                switch (transfers.status(payment.id())) {
                    case "APPLIED" -> launch(engine, order);
                    case "REFUSED" -> terminal(order, Phase.DECLINED);
                    case "REVIEW" -> write(order.with(Phase.REVIEW));
                    default -> { }
                }
            }
            case STARTING -> {
                if (engine.launched(ports.get(order.id()), runs.get(order.id()))) write(order.with(Phase.ACTIVE));
                else write(order.with(Phase.REVIEW));
            }
            case ACTIVE -> {
                var pinned = runs.get(order.id());
                if (pinned != null && pinned.isEnded()) terminal(order, Phase.ENDED);
            }
            case REFUNDING -> {
                var refund = new CareerTransfers.Effect(PREFIX + order.id() + ".refund", order.owner(), "CREDITS", "", "", order.terms().fee());
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) terminal(order, Phase.REFUNDED);
                else if (!"PENDING".equals(transfers.status(refund.id()))) write(order.with(Phase.REVIEW));
            }
            default -> { }
        }
    }

    private void launch(Native engine, Order order) {
        var port = ports.get(order.id());
        if (!eligible(order.owner(), actors.apply(order.owner()), port) || !order.faction().equals(port.getFactionId())
                || !order.terms().equals(engine.terms(port))) {
            write(order.with(Phase.REFUNDING));
            return;
        }
        var pinned = engine.prepare(port, order.terms());
        if (pinned == null) {
            write(order.with(Phase.REFUNDING));
            return;
        }
        runs.put(order.id(), pinned);
        write(order.with(Phase.STARTING));
        switch (engine.launch(port, order.terms(), pinned)) {
            case ACTIVE -> write(order.with(Phase.ACTIVE));
            case REFUND -> {
                runs.remove(order.id());
                write(order.with(Phase.REFUNDING));
            }
            case REVIEW -> write(order.with(Phase.REVIEW));
        }
    }

    private void write(Order order) { journal.put(order.id(), order.write()); }

    Set<IntelInfoPlugin> visibleInOwnerOrders(String owner) {
        Set<IntelInfoPlugin> result = Collections.newSetFromMap(new IdentityHashMap<>());
        if (host.equals(owner) || access() == null) return result;
        for (var entry : runs.entrySet()) {
            var raw = journal.get(entry.getKey());
            if (raw != null && owner.equals(Order.read(raw).owner())) result.add(entry.getValue());
        }
        return result;
    }

    private void terminal(Order order, Phase phase) {
        write(order.with(phase));
        runs.remove(order.id());
        ports.remove(order.id());
        commands.remove(order.id());
    }

    private static CareerTransfers.Effect fee(Order order) {
        return new CareerTransfers.Effect(PREFIX + order.id() + ".fee", order.owner(), "CREDITS", "", "", -order.terms().fee());
    }

    void clearOffers() { offered.clear(); commands.clear(); }

    private static String label(String text) {
        String value = Objects.toString(text, "").replace("\0", "");
        return value.length() <= 200 ? value : value.substring(0, value.offsetByCodePoints(0, 100));
    }
}
