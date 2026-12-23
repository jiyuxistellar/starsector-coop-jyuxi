package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.events.TriTachyonHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TriTachyonCommerceRaiding;
import com.fs.starfarer.api.impl.campaign.intel.events.ttcr.TTCRMercenariesBribedFactor;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryAttack;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryReversedAttack;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexCommandLedger;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The payer meets the original command fleet. The same ships then follow the new native raid route. */
final class CareerMercenaryContract {
    static final String PREFIX = "tactistar.";
    private static final String SIGNED = "$coopTactistarContract";
    private static final int PRICE = 1_000_000;
    private static final CareerBoard.Choice BUY = new CareerBoard.Choice("PAY", "由本人出资 100 万，雇佣舰队反攻速子科技");
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, String> orders;

    private record Offer(String event, TTMercenaryAttack attack, CampaignFleetAPI commander, StarSystemAPI target) {
        String system() { return target.getId(); }
    }
    private enum State { PAYMENT, APPLYING, REFUND, REFUNDED, REFUSED, REDIRECTED, REVIEW }
    private record Order(String id, String actor, String event, String fleet, String system, State state) {
        String encode() {
            return CoopNexCommandLedger.json(Map.of("id", id, "actor", actor, "event", event, "fleet", fleet,
                    "system", system, "state", state.name()));
        }
        static Order read(String raw) {
            var r = CoopJson.parseObject(raw);
            return new Order((String)r.get("id"), (String)r.get("actor"), (String)r.get("event"), (String)r.get("fleet"),
                    (String)r.get("system"), State.valueOf((String)r.get("state")));
        }
        Order at(State next) { return new Order(id, actor, event, fleet, system, next); }
        boolean matches(Offer offer) {
            return offer != null && event.equals(offer.event()) && fleet.equals(offer.commander().getId()) && system.equals(offer.system());
        }
    }

    CareerMercenaryContract(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        orders = CareerBoard.table(sector.getPersistentData(), "tactistar");
    }

    private Offer offer(String actor) {
        if (Global.getSector() != sector || sector.getMemoryWithoutUpdate() == null) return null;
        var visitor = host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor);
        if (!ready(visitor)) return null;
        var attack = TTMercenaryAttack.get();
        if (attack == null || attack.isSpawning() || attack.isFailed() || attack.isSucceeded() || attack.isAborted()
                || attack.isEnding() || attack.isEnded() || attack.getRoute() == null || TTMercenaryReversedAttack.get() != null) return null;
        var bridge = CoopBattleBridge.active();
        if (attack.getFleets().stream().anyMatch(fleet -> fleet.getBattle() != null
                || bridge != null && bridge.holdsCampaignTargetId(fleet.getId()))) return null;
        var commands = attack.getFleets().stream().filter(fleet -> fleet.getMemoryWithoutUpdate() != null
                && fleet.getMemoryWithoutUpdate().getBoolean(TTMercenaryAttack.TTMA_COMMAND)).toList();
        if (commands.size() != 1) return null;
        var command = commands.get(0);
        if (!inContact(visitor, command)) return null;
        String event = NativeCareerMissions.savedIdentity(sector, attack);
        var target = TriTachyonHostileActivityFactor.getPrimaryTriTachyonSystem();
        return event == null || target == null || target.getId() == null || Misc.getMarketsInLocation(target, Factions.TRITACHYON).isEmpty()
                ? null : new Offer(event, attack, command, target);
    }

    private static boolean ready(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null;
    }

    static boolean inContact(CampaignFleetAPI actor, CampaignFleetAPI command) {
        if (!ready(actor) || !ready(command) || actor == command || command.getId() == null || !NativeCareerMissions.near(actor, command)) return false;
        var visibility = command.getVisibilityLevelTo(actor);
        return visibility != null && visibility != VisibilityLevel.NONE;
    }

    private List<Order> history() {
        return orders.values().stream().map(Order::read).toList();
    }

    private boolean reserved(String event) {
        return history().stream().anyMatch(o -> o.event().equals(event) && o.state() != State.REFUSED && o.state() != State.REFUNDED);
    }

    List<CareerBoard.Card> cards(String actor) {
        var cards = new ArrayList<CareerBoard.Card>();
        var offer = offer(actor);
        if (offer != null && !reserved(offer.event())) cards.add(offerCard(offer, actor));
        for (var order : history()) if (actor.equals(order.actor())) {
            String state = switch (order.state()) {
                case PAYMENT -> "等待本人付款"; case APPLYING -> "正在改派"; case REDIRECTED -> "原舰队已改派";
                case REFUSED -> "付款未成功"; case REFUND -> "等待退款"; case REFUNDED -> "已退款"; case REVIEW -> "原生结果待核对";
            };
            cards.add(CareerBoard.Card.of(PREFIX + order.id(), 8, "速子雇佣兵合同", "合同金额 100 万信用点",
                    actor, order.fleet(), state, order.id(), order.state() == State.REVIEW
                            ? List.of(new CareerBoard.Choice("RECHECK", "复查原指挥舰、危机结果和百万付款")) : List.of()));
        }
        return cards;
    }

    String execute(String actor, CareerBoard.Card card, String choice) {
        if ("RECHECK".equals(choice) && actor.equals(card.owner()) && cards(actor).contains(card)) {
            var order = Order.read(orders.get(card.id().substring(PREFIX.length())));
            if (confirmed(order)) {
                finish(order);
                return "已确认原舰队的改派";
            }
            var refund = transfer(order, true);
            var debit = transfer(order, false);
            if (transfers.isQueued(refund.id())) {
                transfers.recheck(refund);
                store(order.at(State.REFUND));
            } else if (!transfers.isQueued(debit.id()) || "REFUSED".equals(transfers.status(debit.id()))) {
                store(order.at(State.REFUSED));
            } else if (transfers.recheck(debit)) {
                store(order.at(State.PAYMENT));
            } else {
                var current = offer(actor);
                if (!order.matches(current) || current.commander().getMemoryWithoutUpdate().contains(SIGNED))
                    return "仍需原指挥舰及改派结果";
                store(order.at(State.REFUND));
            }
            return "已核对原付款或提交原退款";
        }
        var offer = offer(actor);
        if (offer == null || !BUY.id().equals(choice) || !offerCard(offer, actor).equals(card) || reserved(offer.event()))
            return "原生指挥舰或谈判已变化";
        var order = new Order(UUID.randomUUID().toString(), actor, offer.event(), offer.commander().getId(), offer.system(), State.PAYMENT);
        store(order);
        return "已登记由本人出资的雇佣合同";
    }

    private static CareerBoard.Card offerCard(Offer offer, String actor) {
        return CareerBoard.Card.of(PREFIX + offer.event(), 8, "速子雇佣兵改换目标",
                "支付后由原指挥舰及其所属舰队转攻速子市场。", actor, offer.commander().getId(), "可以出资",
                offer.system() + "|" + offer.commander().getId(), List.of(BUY));
    }

    private void store(Order order) { orders.put(order.id(), order.encode()); }
    private CareerTransfers.Effect transfer(Order order, boolean refund) {
        return new CareerTransfers.Effect(order.id() + (refund ? ".tactistar.refund" : ".tactistar.cost"),
                order.actor(), "CREDITS", "", "", refund ? PRICE : -PRICE);
    }

    private static int bribeFactors() {
        var activity = TriTachyonCommerceRaiding.get();
        return activity == null ? 0 : (int) activity.getFactors().stream().filter(TTCRMercenariesBribedFactor.class::isInstance).count();
    }

    private boolean confirmed(Order order) {
        var reverse = TTMercenaryReversedAttack.get();
        if (reverse == null || reverse.getParams() == null || reverse.getParams().raidParams == null
                || reverse.getParams().raidParams.where == null || !order.system().equals(reverse.getParams().raidParams.where.getId())
                || !sector.getIntelManager().getIntel(TTMercenaryReversedAttack.class).contains(reverse)) return false;
        return reverse.getFleets().stream().anyMatch(f -> order.fleet().equals(f.getId())
                && order.id().equals(f.getMemoryWithoutUpdate().getString(SIGNED))
                && f.getMemoryWithoutUpdate().getBoolean(TTMercenaryReversedAttack.TTMAR_COMMAND)
                && f.getMemoryWithoutUpdate().contains(SIGNED + "Factors")
                && bribeFactors() == f.getMemoryWithoutUpdate().getInt(SIGNED + "Factors") + 1);
    }

    private boolean finish(Order order) {
        if (confirmed(order)) {
            TriTachyonHostileActivityFactor.setPlayerBribedMercAttack();
            store(order.at(State.REDIRECTED));
            return true;
        }
        store(order.at(State.REVIEW));
        return false;
    }

    void advance() {
        if (orders.isEmpty()) return;
        for (var order : history()) {
            if (order.state() == State.APPLYING) { finish(order); continue; }
            if (order.state() == State.REFUND) {
                var refund = transfer(order, true);
                transfers.queue(refund);
                switch (transfers.status(refund.id())) {
                    case "APPLIED" -> store(order.at(State.REFUNDED));
                    case "REFUSED", "REVIEW" -> store(order.at(State.REVIEW));
                }
                continue;
            }
            if (order.state() != State.PAYMENT) continue;
            var debit = transfer(order, false);
            var current = offer(order.actor());
            if (!transfers.isQueued(debit.id())) {
                if (!order.matches(current)) { store(order.at(State.REFUSED)); continue; }
                transfers.queue(debit);
            }
            switch (transfers.status(debit.id())) {
                case "REFUSED" -> store(order.at(State.REFUSED));
                case "REVIEW" -> store(order.at(State.REVIEW));
                case "APPLIED" -> {
                    if (!order.matches(current)) { store(order.at(State.REFUND)); continue; }
                    store(order.at(State.APPLYING));
                    current.commander().getMemoryWithoutUpdate().set(SIGNED, order.id());
                    current.commander().getMemoryWithoutUpdate().set(SIGNED + "Factors", bribeFactors());
                    CoopCommerceRetaliation.runForPayer(sector, order.actor(), host.equals(order.actor()),
                            () -> TactistarRedirect.apply(current.attack(), current.commander(), current.target(), order.id()));
                    finish(order);
                }
            }
        }
    }
}
