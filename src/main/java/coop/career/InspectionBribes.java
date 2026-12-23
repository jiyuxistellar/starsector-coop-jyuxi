package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIOrdersInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel.AntiInspectionOrders.BRIBE;
import static coop.compat.CoopNexCommandLedger.json;

/** A single claim funds the native inspection order from the authenticated player's own assets. */
final class InspectionBribes {
    static final String CARD_PREFIX = "inspection-bribe.";
    private static final String STORY_LOG = "为霸主 AI 核心检查安排贿赂";

    private enum Phase {
        PAY("等待本人费用回执"), APPLYING("正在下达原生命令"), INVESTED("正在下达原生命令"),
        REFUNDING("退回本人已付费用"),
        REFUNDED("未成交，可重新提议"), APPLIED("已下达贿赂命令"), REVIEW("费用或原生结果待核对");

        final String label;
        Phase(String label) { this.label = label; }
    }

    private record Quote(String route, InspectionOrders.NativeOrder order, int credits) {}

    private record Claim(String id, String payer, String route, String market, String context,
                         AntiInspectionOrders previous, int credits, Phase phase) {
        Claim with(Phase next) {
            return new Claim(id, payer, route, market, context, previous, credits, next);
        }

        String serialize() {
            return json(Map.of("id", id, "payer", payer, "route", route, "market", market,
                    "context", context, "previous", previous.name(), "credits", credits, "phase", phase.name()));
        }

        static Claim read(String raw) {
            if (raw == null) return null;
            var data = CoopJson.parseObject(raw);
            return new Claim((String) data.get("id"), (String) data.get("payer"), (String) data.get("route"),
                    (String) data.get("market"), (String) data.get("context"),
                    AntiInspectionOrders.valueOf((String) data.get("previous")),
                    ((Number) data.get("credits")).intValue(), Phase.valueOf((String) data.get("phase")));
        }

        boolean matches(Quote quote) {
            return quote != null && route.equals(quote.route()) && context.equals(quote.order().context())
                    && previous == quote.order().current() && credits == quote.credits();
        }

        String effectId(String action) { return CARD_PREFIX + id + "." + action; }
    }

    private final SectorAPI sector;
    private final InspectionOrders orders;
    private final CareerTransfers transfers;
    private final Map<String, String> claims, reviewPhases;

    InspectionBribes(SectorAPI sector, InspectionOrders orders, CareerTransfers transfers) {
        this.sector = sector;
        this.orders = orders;
        this.transfers = transfers;
        claims = CareerBoard.table(sector.getPersistentData(), "inspectionBribes");
        reviewPhases = CareerBoard.table(sector.getPersistentData(), "inspectionBribesReview");
    }

    List<Card> cards(String viewer,Map<String, ?> live) {
        var rows = new ArrayList<Card>();
        for (var entry : live.entrySet()) {
            var intel = nativeInspection(entry.getValue());
            if (intel == null) continue;
            String event = entry.getKey();
            var quote = quote(intel);
            var claim = Claim.read(claims.get(event));
            if (quote == null && claim == null) continue;
            if (claim != null && !matchesEvent(claim, intel) && claim.phase()!=Phase.REVIEW) continue;
            boolean available = quote != null && mayClaim(claim);
            List<Choice> choices = available ? List.of(new Choice("BRIBE", "支付 " + quote.credits() + " 信用点和 1 故事点"))
                    : claim!=null && claim.phase()==Phase.REVIEW && viewer.equals(claim.payer()) ? reviewChoices() : List.of();
            String owner = claim == null ? "" : claim.payer();
            String market = quote != null ? quote.order().market() : claim.market();
            String state = claim == null ? "可下达贿赂命令" : claim.phase().label;
            String revision = json(List.of(quote == null ? "" : quote.route() + "/" + quote.order().revision(),
                    claim == null ? "" : claim.id()));
            rows.add(Card.of(CARD_PREFIX + event, 8, "贿赂霸主 AI 核心检查", "原生检查仍会抵达。费用由提出者本人支付。",
                    owner, market, state, revision, choices));
        }
        for (var entry:claims.entrySet()) {
            var claim=Claim.read(entry.getValue());
            if (nativeInspection(live.get(entry.getKey()))!=null || !viewer.equals(claim.payer()) || claim.phase()!=Phase.REVIEW) continue;
            rows.add(Card.of(CARD_PREFIX+entry.getKey(),8,"霸主检查贿赂回执","核对原检查和本人的两种费用",viewer,
                    claim.market(),claim.phase().label,claim.serialize(),reviewChoices()));
        }
        return rows;
    }

    private static List<Choice> reviewChoices() {
        return List.of(new Choice("RECHECK","复核原贿赂、信用点和故事点"));
    }

    String recheck(String event,String payer,Object original) {
        var row=Claim.read(claims.get(event));
        if (row==null || !payer.equals(row.payer()) || row.phase()!=Phase.REVIEW) return "贿赂回执已变化";
        var intel=nativeInspection(original);
        var money=credits(row);
        var point=story(row);
        var moneyBack=reversal(row,money,"refund-credits");
        var pointBack=reversal(row,point,"refund-story");
        String prior=reviewPhases.get(row.id());
        Phase resume;
        if (transfers.isQueued(moneyBack.id()) || transfers.isQueued(pointBack.id()) || "REFUNDING".equals(prior))
            resume=Phase.REFUNDING;
        else if ("INVESTED".equals(prior) && matchesEvent(row,intel)) resume=Phase.INVESTED;
        else if (row.matches(quote(intel))) resume="APPLYING".equals(prior)?Phase.APPLYING:Phase.PAY;
        else if ("PAY".equals(prior)) resume=Phase.REFUNDING;
        else return "等待原检查命令的执行凭据";
        transfers.recheck(money);
        transfers.recheck(point);
        transfers.recheck(moneyBack);
        transfers.recheck(pointBack);
        save(event,row.with(resume));
        return "已提交原检查及本人两笔费用复核";
    }

    String request(String event, String payer, Object nativeIntel) {
        var quote = quote(nativeInspection(nativeIntel));
        var claim = Claim.read(claims.get(event));
        if (quote == null || !mayClaim(claim))
            return "当前检查无法受理新的贿赂";
        save(event, new Claim(UUID.randomUUID().toString(), payer, quote.route(), quote.order().market(),
                quote.order().context(), quote.order().current(), quote.credits(), Phase.PAY));
        return "贿赂申请已记录，等待本人费用回执";
    }

    void advance(Map<String, ?> live) {
        for (String event : List.copyOf(claims.keySet())) {
            var claim = Claim.read(claims.get(event));
            var intel = nativeInspection(live.get(event));
            switch (claim.phase()) {
                case PAY -> pay(event, claim, intel);
                case APPLYING, INVESTED -> finish(event, claim, intel);
                case REFUNDING -> refund(event, claim);
                case REFUNDED, APPLIED, REVIEW -> { }
            }
        }
    }

    private void pay(String event, Claim claim, HegemonyInspectionIntel intel) {
        var credits = credits(claim);
        var story = story(claim);
        String moneyResult = transfers.status(credits.id());
        String storyResult = transfers.status(story.id());
        if (!claim.matches(quote(intel)) || paymentFailed(moneyResult) || paymentFailed(storyResult)) {
            refund(event, claim);
            return;
        }
        transfers.queue(credits);
        transfers.queue(story);
        if (!"APPLIED".equals(moneyResult) || !"APPLIED".equals(storyResult)) return;
        claim = claim.with(Phase.APPLYING);
        save(event, claim);
        finish(event, claim, intel);
    }

    private void finish(String event, Claim claim, HegemonyInspectionIntel intel) {
        if (!"APPLIED".equals(transfers.status(credits(claim).id()))
                || !"APPLIED".equals(transfers.status(story(claim).id())) || !matchesEvent(claim, intel)) {
            save(event, claim.with(Phase.REVIEW));
            return;
        }
        int invested = intel.getInvestedCredits();
        if (intel.getOrders() == BRIBE && invested == claim.credits()) {
            save(event, claim.with(claim.phase() == Phase.INVESTED ? Phase.APPLIED : Phase.REVIEW));
            return;
        }
        if (intel.getOrders() != claim.previous()
                || (invested != claim.credits() && (invested != 0 || claim.phase() == Phase.INVESTED))) {
            save(event, claim.with(Phase.REVIEW));
            return;
        }
        var context = InspectionOrders.inspectContext(sector, intel);
        if (!claim.matches(quote(intel, context))) {
            if (invested == claim.credits()) intel.setInvestedCredits(0);
            refund(event, claim);
            return;
        }
        // The intermediate state with invested credits and the unchanged old order can only come
        // from this claim. The stock confirmation writes the order before its invested credits.
        if (invested == 0) intel.setInvestedCredits(claim.credits());
        save(event, claim.with(Phase.INVESTED));
        intel.setOrders(BRIBE);
        save(event, claim.with(intel.getOrders() == BRIBE && intel.getInvestedCredits() == claim.credits()
                ? Phase.APPLIED : Phase.REVIEW));
    }

    private void refund(String event, Claim claim) {
        save(event,claim.with(Phase.REFUNDING));
        String credits = refundStatus(claim, credits(claim), "refund-credits");
        String story = refundStatus(claim, story(claim), "refund-story");
        Phase phase = "PENDING".equals(credits) || "PENDING".equals(story) ? Phase.REFUNDING
                : "APPLIED".equals(credits) && "APPLIED".equals(story) ? Phase.REFUNDED : Phase.REVIEW;
        save(event, claim.with(phase));
    }

    private String refundStatus(Claim claim, CareerTransfers.Effect debit, String id) {
        if (!transfers.isQueued(debit.id())) return "APPLIED";
        String status = transfers.status(debit.id());
        if ("REFUSED".equals(status)) return "APPLIED";
        if (!"APPLIED".equals(status)) return status;
        var undo = reversal(claim,debit,id);
        transfers.queue(undo);
        return transfers.status(undo.id());
    }

    private static CareerTransfers.Effect reversal(Claim claim,CareerTransfers.Effect debit,String id) {
        return new CareerTransfers.Effect(claim.effectId(id),debit.player(),debit.kind(),"","",-debit.quantity());
    }

    private Quote quote(HegemonyInspectionIntel intel) {
        return quote(intel, orders.inspect(intel));
    }

    private Quote quote(HegemonyInspectionIntel intel, InspectionOrders.NativeOrder order) {
        if (order == null || intel.getRouteSourceId() == null || intel.getRouteSourceId().isBlank()
                || Global.getSector() != sector || sector.getPlayerMemoryWithoutUpdate() == null) return null;
        int credits = new NativeQuote(intel).credits();
        return credits > 0 ? new Quote(intel.getRouteSourceId(), order, credits) : null;
    }

    private boolean matchesEvent(Claim claim, HegemonyInspectionIntel intel) {
        if (intel == null || !claim.route().equals(intel.getRouteSourceId()) || intel.getTarget() == null
                || !claim.market().equals(intel.getTarget().getId())) return false;
        var economy = sector.getEconomy();
        return economy != null && economy.getMarket(claim.market()) == intel.getTarget();
    }

    private static HegemonyInspectionIntel nativeInspection(Object raw) {
        return raw != null && raw.getClass() == HegemonyInspectionIntel.class ? (HegemonyInspectionIntel) raw : null;
    }

    private static boolean mayClaim(Claim claim) { return claim == null || claim.phase() == Phase.REFUNDED; }
    private static boolean paymentFailed(String status) { return "REFUSED".equals(status) || "REVIEW".equals(status); }

    private static CareerTransfers.Effect credits(Claim claim) {
        return new CareerTransfers.Effect(claim.effectId("credits"), claim.payer(), "CREDITS", "", "", -claim.credits());
    }

    private static CareerTransfers.Effect story(Claim claim) {
        return new CareerTransfers.Effect(claim.effectId("story"), claim.payer(), "STORY", "", STORY_LOG, -1);
    }

    private void save(String event, Claim claim) {
        var previous=Claim.read(claims.get(event));
        if (claim.phase()==Phase.REVIEW && previous!=null && previous.phase()!=Phase.REVIEW)
            reviewPhases.put(claim.id(),previous.phase().name());
        if (claim.phase()==Phase.REFUNDED || claim.phase()==Phase.APPLIED) reviewPhases.remove(claim.id());
        claims.put(event, claim.serialize());
    }

    private static final class NativeQuote extends HIOrdersInteractionDialogPluginImpl {
        NativeQuote(HegemonyInspectionIntel intel) { super(intel, null); }
        int credits() { return computeBribeAmount(); }
    }
}
