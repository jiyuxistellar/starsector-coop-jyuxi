package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;
import coop.util.CoopLog;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Guest-funded Nex fleet requests other than invasions, with one journal per paying player. */
final class NexPersonalDispatches {
    static final String PREFIX = "nex.dispatch.";
    static final String STANDING = "DISPATCH_PERSONAL_STANDING";
    enum Kind {
        BASESTRIKE("铲除基地"), DEFENSE("防御"), COLONY("殖民"), BLOCKADE("封锁"), RELIEF("救援"), RAID("突袭");
        final String label;
        Kind(String label) { this.label = label; }
    }
    static RepLevel standingLimit(Kind kind) {
        return switch (kind) {
            case BASESTRIKE, RAID -> RepLevel.HOSTILE;
            case BLOCKADE -> RepLevel.INHOSPITABLE;
            default -> null;
        };
    }
    record Terms(Kind kind, MarketAPI origin, MarketAPI target, String sponsor, String defender, int fp, int fee,
                 boolean scopedRaid) {}
    record Result(String outcome,int refund) {}
    interface Native {
        boolean port(MarketAPI market);
        int maxFleetPoints();
        List<Terms> quote(Kind kind, MarketAPI origin, FactionAPI sponsor, int fp);
        IntelInfoPlugin create(Terms quote,String payer);
        boolean launch(IntelInfoPlugin event, Terms quote);
        Result result(IntelInfoPlugin event,int fee);
        default Result cancellationResult(IntelInfoPlugin event,int fee,int quotedRefund) { return result(event,fee); }
        default int cancellationRefund(IntelInfoPlugin event,int fee) { return -1; }
        default void cancel(IntelInfoPlugin event) { throw new UnsupportedOperationException(); }
    }
    private record Draft(Kind kind, int fp, int page) {}
    private static final Draft DEFAULT = new Draft(Kind.DEFENSE, 150, 0);
    private static final int MIN_FP = 100;
    private static final int[] FP_STEPS = {-500, -100, -10, -1, 1, 10, 100, 500};
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final NexFleetRequestPorts ports;
    private final Map<String,String> journal;
    private final Map<String,Draft> drafts = new HashMap<>();
    private final Map<String,Map<String,Terms>> offered = new HashMap<>();
    private final Map<String,List<Object>> refs;
    private Native engine;

    @SuppressWarnings("unchecked")
    NexPersonalDispatches(SectorAPI sector,String host,CareerTransfers transfers) {
        this.sector=sector;this.host=host;this.transfers=transfers;
        ports = new NexFleetRequestPorts(sector);
        journal=CareerBoard.table(sector.getPersistentData(),"dispatchOrders");
        refs=(Map<String,List<Object>>)sector.getPersistentData().computeIfAbsent("coop.nex.dispatch.refs.v1", k->new LinkedHashMap<>());
    }
    private Native engine() {
        if (!NexInvasionReceipts.enabled(sector)) return null;
        if (engine == null) {
            try { engine = new NexDispatchNative(); }
            catch (RuntimeException | LinkageError ex) { CoopLog.warn(getClass(),"Nex D fleet dispatch unavailable",ex); }
        }
        return engine;
    }
    List<CareerBoard.Card> cards(String actor) {
        var api=engine();
        if(api==null || actor.equals(host)) return List.of();
        var cards=new ArrayList<CareerBoard.Card>();
        boolean busy=false;
        var recent = new ArrayList<>(journal.values());
        Collections.reverse(recent);
        for(String raw:recent) {
            var row=CoopJson.parseObject(raw);
            if (!actor.equals(row.get("actor"))) continue;
            String phase=(String)row.get("phase");
            boolean open = !Set.of("ENDED","REFUNDED","CANCELLED","CLOSED_WITHOUT_OUTCOME").contains(phase);
            busy |= open;
            int refund = -1;
            var source = refs.get((String)row.get("id"));
            if ("PAY".equals(phase)) refund = number(row,"fee");
            if ("ACTIVE".equals(phase) && source != null && source.size() == 3 && source.get(2) instanceof IntelInfoPlugin event)
                refund = api.cancellationRefund(event,number(row,"fee"));
            var actions = new ArrayList<CareerBoard.Choice>();
            if (refund >= 0) actions.add(new CareerBoard.Choice("CANCEL", "本人撤单，预计退还 " + refund + " 信用点"));
            if ("REVIEW".equals(phase) || "CLOSED_WITHOUT_OUTCOME".equals(phase) && source != null) {
                actions.add(new CareerBoard.Choice("RECHECK", "查原舰队与本人原付款"));
                if (source != null && source.size() == 2) actions.add(new CareerBoard.Choice("CANCEL_UNSTARTED", "撤销尚未发舰的委托"));
            }
            cards.add(CareerBoard.Card.of(PREFIX+"order."+row.get("id"),10,"派舰回执 · "+Kind.valueOf((String)row.get("kind")).label,
                    row.get("from")+" → "+row.get("target")+" · "+row.get("fp")+" 舰队点 · "+row.get("fee")+" 信用点"
                    +" · "+row.getOrDefault("outcome","")+" · 已核退款 "+row.getOrDefault("refund",0),
                    actor,(String)row.get("target"),phase,raw+"|"+refund,actions));
        }
        var candidates = busy ? List.<MarketAPI>of() : ports.candidates(actor, api::port);
        var port = ports.current(actor, candidates);
        if (port == null) { offered.remove(actor); return cards; }
        if (candidates.size() > 1)
            for (var candidate : candidates) cards.add(ports.card(PREFIX, actor, candidate, port));
        var draft=draft(actor, api);
        var sponsor = draft.kind() == Kind.RELIEF ? port.getFaction() : ports.sponsor(actor, port);
        if (draft.kind() != Kind.RELIEF) cards.addAll(ports.sponsorCards(PREFIX, actor, port));
        var all=api.quote(draft.kind(), port, sponsor, draft.fp());
        int pages=Math.max(1,(all.size()+11)/12), page=Math.min(draft.page(),pages-1);
        var controls=new ArrayList<CareerBoard.Choice>();
        for(var kind:Kind.values()) if(kind!=draft.kind()) controls.add(new CareerBoard.Choice(kind.name(),kind.label));
        if (draft.kind() != Kind.RELIEF) {
            for (int size : List.of(100, 150, 200, 400, 800, 1200)) if (size != draft.fp() && size <= api.maxFleetPoints())
                controls.add(new CareerBoard.Choice("FP." + size, size + " 舰队点"));
            for (int step : FP_STEPS) {
                long size = (long) draft.fp() + step;
                if (size >= MIN_FP && size <= api.maxFleetPoints())
                    controls.add(new CareerBoard.Choice("STEP." + step, "舰队点数 " + (step > 0 ? "+" : "") + step));
            }
        }
        if(page>0)controls.add(new CareerBoard.Choice("PREV","上一页"));
        if(page+1<pages)controls.add(new CareerBoard.Choice("NEXT","下一页"));
        cards.add(CareerBoard.Card.of(PREFIX+"select",10,"派遣舰队 · "+draft.kind().label,port.getName()+" · "
                +(draft.kind()==Kind.RELIEF?"救援规模按物资计算":draft.fp()+" 舰队点")+" · 目的地 "+(page+1)+"/"+pages,
                actor,port.getId(),"AVAILABLE",sponsor.getId(),controls));
        var current=new HashMap<String,Terms>();
        for(var t:all.subList(page*12,Math.min(all.size(),page*12+12))) {
            String key=PREFIX+"target."+CareerBoard.hash(t.kind()+"|"+t.origin().getId()+"|"+t.target().getId());
            current.put(key,t);
            var limit = standingLimit(t.kind());
            cards.add(CareerBoard.Card.of(key,10,t.kind().label+" · "+t.target().getName(),
                    t.fp()+" 舰队点 · "+t.fee()+" 信用点 · 出发 "+port.getName() + (limit == null ? "" :
                            " · 出发后本人对目标势力的关系最高为" + (limit == RepLevel.HOSTILE ? "敌对" : "冷淡"))
                            +(t.scopedRaid()?" · 本单仅攻击此市场":""),
                    actor,t.target().getId(), "AVAILABLE",t.sponsor()+"|"+t.defender(),
                    List.of(new CareerBoard.Choice(limit == null ? "REQUEST" : "AUTHORIZE",
                            limit == null ? "确认委托并由本人付款" : "本人接受关系变化并出资派遣"))));
        }
        offered.put(actor,current);
        return cards;
    }

    private Draft draft(String actor, Native api) {
        var selected = drafts.getOrDefault(actor, DEFAULT);
        int fp = Math.max(MIN_FP, Math.min(selected.fp(), api.maxFleetPoints()));
        return new Draft(selected.kind(), fp, selected.page());
    }

    String execute(String actor,CareerBoard.Card card,String action) {
        if(host.equals(actor)||!actor.equals(card.owner())) return "无权操作此委托";
        var before=offered.getOrDefault(actor,Map.of()).get(card.id());
        var current=cards(actor).stream().filter(c->c.id().equals(card.id()) && c.revision().equals(card.revision())).findFirst().orElse(null);
        if(current==null || current.choices().stream().noneMatch(c->c.id().equals(action)))return "报价或委任已变化";
        if (card.id().startsWith(PREFIX + "order.") && Set.of("RECHECK", "CANCEL_UNSTARTED").contains(action)) {
            String id = card.id().substring((PREFIX + "order.").length());
            return review(engine(), CoopJson.parseObject(journal.get(id)), "CANCEL_UNSTARTED".equals(action));
        }
        if (card.id().startsWith(PREFIX+"order.") && "CANCEL".equals(action)) {
            String id = card.id().substring((PREFIX+"order.").length());
            var row = CoopJson.parseObject(journal.get(id));
            if (!actor.equals(row.get("actor"))) return "仅出资人可撤单";
            String old = (String)row.get("phase");
            if (!"PAY".equals(old) && !"ACTIVE".equals(old)) return "该委托已不再接受撤单";
            phase(row, "PAY".equals(old) ? "CANCEL_PAY" : "CANCEL_ACTIVE");
            advance(engine(),row);
            return "已登记本人撤单，结算以原生舰队阶段为准";
        }
        var api = engine();
        var draft=draft(actor, api);
        if (card.id().startsWith(PREFIX + "port.") && "USE_PORT".equals(action)) {
            if (!ports.select(PREFIX, actor, card, ports.candidates(actor, engine()::port))) return "出发港已变化";
            drafts.put(actor, new Draft(draft.kind(), draft.fp(), 0));
            offered.remove(actor);
            return "已更新本人的出发港";
        }
        if (card.id().startsWith(PREFIX + "sponsor.") && "USE_SPONSOR".equals(action)) {
            var port = ports.current(actor, ports.candidates(actor, api::port));
            if (!ports.selectSponsor(PREFIX, actor, port, card)) return "派舰势力已变化";
            drafts.put(actor, new Draft(draft.kind(), draft.fp(), 0));
            offered.remove(actor);
            return "已更新本人的派舰势力";
        }
        if(card.id().equals(PREFIX+"select")) {
            if(action.equals("PREV")||action.equals("NEXT")) {
                var port = ports.current(actor, ports.candidates(actor,api::port));
                int pages=api.quote(draft.kind(), port, ports.sponsor(actor, port), draft.fp()).size();
                int page=Math.min(draft.page(),Math.max(0,(pages-1)/12));
                draft=new Draft(draft.kind(),draft.fp(),page+(action.equals("NEXT")?1:-1));
            } else if(action.startsWith("FP."))draft=new Draft(draft.kind(),Integer.parseInt(action.substring(3)),0);
            else if(action.startsWith("STEP."))draft=new Draft(draft.kind(),draft.fp()+Integer.parseInt(action.substring(5)),0);
            else draft=new Draft(Kind.valueOf(action),draft.fp(),0);
            drafts.put(actor,draft);offered.remove(actor);return "已更新本人的派舰选择";
        }
        var t=offered.getOrDefault(actor,Map.of()).get(card.id());
        if(t==null||!t.equals(before))return "目的地或费用已变化";
        var limit = standingLimit(t.kind());
        if (!(limit == null ? "REQUEST" : "AUTHORIZE").equals(action)) return "派遣的关系后果尚未确认";
        String id=UUID.randomUUID().toString();
        var row=new LinkedHashMap<String,Object>();
        row.put("id",id);row.put("actor",actor);row.put("kind",t.kind().name());row.put("from",t.origin().getId());
        row.put("target",t.target().getId());row.put("sponsor",t.sponsor());row.put("defender",t.defender());
        row.put("fp",t.fp());row.put("fee",t.fee());
        row.put("scopedRaid",t.scopedRaid()?1:0);
        if (limit != null) row.put("standingCap", limit.name());
        Object destination=t.kind()==Kind.COLONY ? t.target().getPrimaryEntity() : t.target();
        refs.put(id,new ArrayList<>(List.of(t.origin(),destination)));phase(row,"PAY");offered.remove(actor);
        return "已登记个人派舰委托";
    }
    static MarketAPI marketAtSavedPlanet(Object original) {
        if (original instanceof MarketAPI old) original=old.getPrimaryEntity();
        if (!(original instanceof PlanetAPI planet) || !planet.isAlive()) return null;
        var location=planet.getContainingLocation();
        return location!=null && location.getEntityById(planet.getId())==planet ? planet.getMarket() : null;
    }
    private void phase(Map<String,Object> row,String phase) {
        row.put("phase",phase);
        String id=(String)row.get("id");journal.put(id,json(row));
        if(Set.of("ENDED","REFUNDED","CANCELLED").contains(phase))refs.remove(id);
    }
    private int number(Map<String,Object> row,String key){return ((Number)row.get(key)).intValue();}

    private String review(Native api, Map<String,Object> row, boolean withdraw) {
        String id = (String) row.get("id"), actor = (String) row.get("actor");
        int fee = number(row, "fee");
        var original = refs.get(id);
        var debit = new CareerTransfers.Effect("dispatch.fee." + id, actor, "CREDITS", "", "", -fee);
        if (numberOrZero(row, "refund") > 0) {
            var credit = new CareerTransfers.Effect("dispatch.refund." + id, actor, "CREDITS", "", "", number(row, "refund"));
            transfers.recheck(credit);
            phase(row, "REFUND");
        } else if (original != null && original.size() == 2) {
            transfers.recheck(debit);
            phase(row, withdraw ? "CANCEL_PAY" : "PAY");
        } else if (original != null && original.size() == 3 && row.containsKey("cancelQuote")) {
            phase(row,"CANCEL_ACTIVE");
        } else if (original != null && original.size() == 3 && original.get(2) instanceof IntelInfoPlugin event
                && event.isEnded() && (api.result(event,fee)==null || api.result(event,fee).refund()<0)) {
            row.put("outcome","原舰队已结束，仍需原结局核对退款");
            phase(row,"CLOSED_WITHOUT_OUTCOME");
            return "原舰队已结束。本人可以重新下单，原款项继续留在原回执";
        } else if (original != null && original.size() == 3 && original.get(2) instanceof IntelInfoPlugin event
                && (api.result(event, fee) != null || sector.getIntelManager()!=null && sector.getIntelManager().getIntel().contains(event))) {
            phase(row, "ACTIVE");
        } else if (!transfers.isQueued(debit.id()) || "REFUSED".equals(transfers.status(debit.id()))) {
            phase(row, "CANCELLED");
        } else {
            transfers.recheck(debit);
            return "仍需原舰队回执，已保留本单及原账";
        }
        advance(api, row);
        return "已按原委托重新核对，不重复付款";
    }

    private static int numberOrZero(Map<String,Object> row, String key) {
        return row.get(key) instanceof Number amount ? amount.intValue() : 0;
    }
    void advance() {
        if(refs.isEmpty())return;
        var api=engine();if(api==null)return;
        for(String id:List.copyOf(refs.keySet())) {
            var raw=journal.get(id);
            if (raw==null) continue;
            var row=CoopJson.parseObject(raw);
            try {advance(api,row);} catch(RuntimeException|LinkageError ex) {
                phase(row,"REVIEW"); CoopLog.warn(getClass(),"Personal dispatch requires readback",ex);
            }
        }
    }
    private void advance(Native api,Map<String,Object> row) {
        String id=(String)row.get("id"),actor=(String)row.get("actor"),phase=(String)row.get("phase");
        var terms=refs.get(id);int fee=number(row,"fee");
        var debit=new CareerTransfers.Effect("dispatch.fee."+id,actor,"CREDITS","","",-fee);
        switch(phase) {
            case "PAY" -> {
                var port=(MarketAPI)terms.get(0);
                var kind=Kind.valueOf((String)row.get("kind"));
                var target=kind==Kind.COLONY ? marketAtSavedPlanet(terms.get(1)) : (MarketAPI)terms.get(1);
                var sponsorId = (String) row.get("sponsor");
                var sponsor = sponsorId.equals(port.getFactionId()) ? port.getFaction() : sector.getFaction(sponsorId);
                var current=target!=null && row.get("target").equals(target.getId())
                        && ports.eligible(actor,port) && api.port(port) && ports.canSponsor(actor, sponsorId)
                        ? api.quote(kind,port,sponsor,number(row,"fp")).stream()
                        .filter(q->q.target()==target && q.fp()==number(row,"fp") && q.fee()==fee && q.sponsor().equals(row.get("sponsor"))
                                && q.defender().equals(row.get("defender"))
                                && (kind==Kind.RAID || q.scopedRaid()==scopedOrder(row))).findFirst().orElse(null) : null;
                if(current==null && !transfers.isQueued(debit.id())){phase(row,"CANCELLED");return;}
                transfers.queue(debit);
                String paid=transfers.status(debit.id());
                if("PENDING".equals(paid))return;
                if(!"APPLIED".equals(paid)){phase(row,"REFUSED".equals(paid)?"CANCELLED":"REVIEW");return;}
                if(current==null){row.put("refund",fee);phase(row,"REFUND");return;}
                phase(row,"STARTING");
                var event=api.create(current,actor);
                terms.add(event);
                if(!api.launch(event,current)){row.put("refund",fee);phase(row,"REFUND");return;}
                phase(row,"ACTIVE");
                dispatchStanding(id, actor, row);
            }
            case "CANCEL_PAY" -> {
                if (!transfers.isQueued(debit.id()) || "REFUSED".equals(transfers.status(debit.id()))) {
                    phase(row,"CANCELLED"); return;
                }
                if ("APPLIED".equals(transfers.status(debit.id()))) { row.put("refund",fee); phase(row,"REFUND"); }
                else if ("REVIEW".equals(transfers.status(debit.id()))) phase(row,"REVIEW");
            }
            case "CANCEL_ACTIVE" -> {
                var event = (IntelInfoPlugin)terms.get(2);
                dispatchStanding(id,actor,row);
                if (!row.containsKey("cancelQuote")) {
                    var nativeResult=api.result(event,fee);
                    if (nativeResult!=null) { finish(row,nativeResult); return; }
                    int refund=api.cancellationRefund(event,fee);
                    if (refund<0) return;
                    row.put("cancelQuote",refund);
                    phase(row,"CANCEL_ACTIVE");
                }
                int quote=number(row,"cancelQuote");
                var result=api.cancellationResult(event,fee,quote);
                if (result==null && api.cancellationRefund(event,fee)>=0) {
                    api.cancel(event);
                    result=api.cancellationResult(event,fee,quote);
                }
                if (result!=null) finish(row,result);
            }
            case "STARTING" -> phase(row,"REVIEW");
            case "ACTIVE" -> {
                dispatchStanding(id, actor, row);
                var result=api.result((IntelInfoPlugin)terms.get(2),fee);
                if (result!=null) finish(row,result);
            }
            case "REFUND" -> {
                if (!"APPLIED".equals(transfers.status(debit.id())) || !transfers.canQueue(debit)) {
                    phase(row,"REVIEW");
                    return;
                }
                var credit=new CareerTransfers.Effect("dispatch.refund."+id,actor,"CREDITS","","",number(row,"refund"));
                transfers.queue(credit);String status=transfers.status(credit.id());
                if(!"PENDING".equals(status))phase(row,"APPLIED".equals(status)?"REFUNDED":"REVIEW");
            }
            default -> { }
        }
    }
    private void finish(Map<String,Object> row,Result result) {
        row.put("outcome",result.outcome());
        if (result.refund()<0) {
            phase(row,"REVIEW");
            return;
        }
        row.put("refund",result.refund());
        phase(row,result.refund()>0?"REFUND":"ENDED");
    }
    static boolean scopedOrder(Map<String,Object> row) {
        return row.get("scopedRaid") instanceof Number value && value.intValue()==1;
    }

    private void dispatchStanding(String id, String actor, Map<String, Object> row) {
        if (!(row.get("standingCap") instanceof String cap)) return;
        transfers.queue(new CareerTransfers.Effect("dispatch.standing." + id, actor, STANDING,
                (String) row.get("defender"), cap, 1));
    }

    static boolean validStanding(String id, String faction, String cap, int quantity) {
        return id.matches("dispatch\\.standing\\.[a-f0-9-]{36}") && quantity == 1
                && !faction.isBlank() && faction.length() <= 160 && !"player".equals(faction)
                && ("HOSTILE".equals(cap) || "INHOSPITABLE".equals(cap));
    }

    static String applyStanding(CareerTransfers.Effect effect, String hash) {
        var sector = Global.getSector();
        if (sector == null || sector.getPlayerFaction() == null || sector.getFaction(effect.item()) == null) return "WAIT";
        float before = sector.getPlayerFaction().getRelationship(effect.item());
        var limit = RepLevel.valueOf(effect.payload());
        float delta = Math.min(0, AgentStandingReceipt.Terms.ceiling(limit) - before);
        return CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash, effect.item(), delta, null);
    }

    void clearOffers(){offered.clear();}
}
