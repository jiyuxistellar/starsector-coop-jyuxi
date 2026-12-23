package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopRepDelta;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.intel.agents.*;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexFactionConfig;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Guest-owned agents. Native action scripts advance in the authority world, money stays with the employer. */
final class NexAgentRoster implements NexAgentOrders {
    private enum Kind {
        HIRE("聘用特工"),TRAVEL("转移阵地"),RAISE("提高关系"),LOWER("降低关系"),DESTABILIZE("扰乱秩序"),
        SABOTAGE("瘫痪设施"),STOCKS("破坏仓库"),REBELLION("煽动叛乱"),COUNTER("镇压叛乱"),CELL("渗透左径细胞"),BASE("侦查海盗基地"),
        RECRUIT("招募特工"),SHIP("采购舰船"),EQUIP("采购设备");
        final String label;
        Kind(String label) {this.label=label;}
    }
    private enum Phase {PAYING,QUEUED,STARTING,ACTIVE,SHIPPING,REFUND,COMPLETE,CANCELLED,REVIEW}
    /** The native summary manager bills the host. Personal agents are billed through their own ledger instead. */
    static final class Personal extends AgentIntel {
        String owner, key; int paidMonth, salaryAttempt, currentWage; boolean suspended;
        boolean patrolCells, repeatDiplomacy;
        long lastAutomationPoll;
        String lastManualOrder;
        Personal(PersonAPI person,FactionAPI faction,int level,String owner,String key,int month) {
            super(person,faction,level); this.owner=owner;this.key=key;paidMonth=month;
        }
        CovertActionIntel active() {return getCurrentAction();}
        void begin(CovertActionIntel action) {if (active()!=null) throw new IllegalStateException("Agent busy");addAction(action);action.reportMadeVisibleToPlayer();action.activate();}
        @Override public void gainXP(int earned) {xp+=earned; level=Math.max(level,getLevelForCurrentXP());}
    }
    static final class Order {
        String id,actor,agent,market,detail,sponsor,delivery,outcome=""; Kind kind; Phase phase=Phase.PAYING;
        String automation, defender;
        MarketAPI hiringPort, orderedMarket;
        Phase reviewFrom;
        int price,refund; boolean cancel; CovertActionIntel action; Personal hired;
    }
    private final SectorAPI sector; private final String host; private final CareerTransfers transfers;
    private final Map<String,Personal> agents; private final Map<String,Order> orders;
    private final Map<String, Map<String, Float>> guestStanding = new HashMap<>();
    private final Map<String,Integer> pages=new HashMap<>();
    private static final int PER_PAGE=15;
    private record Option(Kind kind,String market,String detail,String label) {
        String id(){return "ORDER."+CareerBoard.hash(kind+"|"+market+"|"+detail);}
    }
    private record Offer(Option option,int fee) {}
    private final Map<String,Offer> offers=new HashMap<>();
    private record Catalog(MarketAPI market,String sponsor,Kind kind,List<NexAgentProcurement.Product> products,NexEquipmentBasket basket){}
    private final Map<String,Catalog> catalogs=new HashMap<>();

    @SuppressWarnings("unchecked")
    NexAgentRoster(SectorAPI sector,String host,CareerTransfers transfers) {
        this.sector=sector;this.host=host;this.transfers=transfers;
        var d=sector.getPersistentData();
        agents=(Map<String,Personal>)d.computeIfAbsent("coop.nex.personalAgents.v1",k->new LinkedHashMap<>());
        orders=(Map<String,Order>)d.computeIfAbsent("coop.nex.personalAgentOrders.v1",k->new LinkedHashMap<>());
    }
    static Order verifiedOrder(SectorAPI sector,CovertActionIntel action){
        if(sector==null || !(action.getAgent() instanceof Personal agent) || agent.owner==null || agent.key==null
                || !(sector.getPersistentData().get("coop.nex.personalAgentOrders.v1") instanceof Map<?,?> rows))return null;
        for(var value:rows.values())if(value instanceof Order order && order.action==action && agent.owner.equals(order.actor)
                && agent.key.equals(order.agent) && order.id!=null && (order.phase==Phase.ACTIVE || order.phase==Phase.STARTING))return order;
        return null;
    }
    static String paidSabotage(SectorAPI sector,Personal agent,SabotageIndustry action) {
        if (!(sector.getPersistentData().get("coop.nex.personalAgentOrders.v1") instanceof Map<?,?> ledger)) return null;
        for (var value:ledger.values()) if (value instanceof Order o && o.kind==Kind.SABOTAGE && o.action==action
                && (o.phase==Phase.ACTIVE || o.phase==Phase.STARTING) && o.agent.equals(agent.key) && o.actor.equals(agent.owner))
            return o.id;
        return null;
    }
    private int month(){return sector.getClock().getCycle()*12+sector.getClock().getMonth();}
    private MarketAPI market(String id){return id==null ? null :sector.getEconomy().getMarket(id);}
    private static boolean usable(MarketAPI m){return m!=null && m.isInEconomy() && !m.isPlanetConditionMarketOnly() && !m.isHidden() && m.getPrimaryEntity()!=null;}
    private static boolean matchesOrderedMarket(Order order, MarketAPI market) {
        var pinned = order.orderedMarket != null ? order.orderedMarket : order.hiringPort;
        if (pinned == null && order.action != null) pinned = order.action.getMarket();
        return usable(market) && (pinned == null || market == pinned)
                && (order.kind == Kind.TRAVEL || order.defender == null || order.defender.equals(market.getFactionId()));
    }

    static CovertActionResult completePersonalAction(CovertActionIntel action, Supplier<CovertActionResult> execute) {
        return completePersonalAction(action, () -> true, execute);
    }

    static CovertActionResult completePersonalAction(CovertActionIntel action, BooleanSupplier validTarget,
                                                      Supplier<CovertActionResult> execute) {
        if (action.getResult() != null) return action.getResult();
        var sector = Global.getSector();
        var order = verifiedOrder(sector, action);
        if (order == null || sector.getEconomy() == null) return CovertActionResult.FAILURE;
        if (matchesOrderedMarket(order, sector.getEconomy().getMarket(order.market)) && validTarget.getAsBoolean())
            return execute.get();
        action.abort();
        refund(order, order.price, "原行动目标或所属势力已变化");
        return CovertActionResult.FAILURE;
    }
    private int limit(){return Math.max(0,CovertOpsManager.getManager().getMaxAgents().getModifiedInt());}
    private long employees(String actor){return agents.values().stream().filter(a->actor.equals(a.owner)&&!a.isDeadOrDismissed()).count();}
    private String sponsor(String actor){String id=PersonalCommissions.forPlayer(sector,actor);return id==null?"":id;}
    private MarketAPI hirePort(String actor){
        var fleet=CoopGuestMirrorHandle.current(actor);
        if (fleet==null || fleet.getBattle()!=null || !fleet.isAlive()) return null;
        String sponsor=sponsor(actor);
        MarketAPI found=null;
        for (var m:sector.getEconomy().getMarketsCopy()) if (usable(m) && !m.getFaction().isHostileTo(sponsor.isEmpty()?Factions.PLAYER:sponsor)
                && NativeCareerMissions.near(fleet,m.getPrimaryEntity())) {
            if (found!=null) return null;
            found=m;
        }
        return found;
    }
    private static boolean terminal(Phase phase){return phase==Phase.COMPLETE || phase==Phase.CANCELLED || phase==Phase.REVIEW;}
    private static boolean canCancel(Order order) {
        return !order.cancel && (order.phase==Phase.PAYING || order.phase==Phase.QUEUED
                || order.phase==Phase.ACTIVE && order.action!=null && order.action.canAbort() && order.action.getResult()==null);
    }
    private long reserved(String actor){return orders.values().stream().filter(o->o.actor.equals(actor) && !terminal(o.phase)
            && (o.kind==Kind.HIRE || o.kind==Kind.RECRUIT) && o.hired==null).count();}
    private boolean room(String actor){return employees(actor)+reserved(actor)<limit();}
    private int hireCost(){return Math.multiplyExact(4,AgentIntel.getSalary(1));}
    private Personal hire(String actor,String key,String faction,MarketAPI market,int level,AgentIntel.Specialization spec){
        var existing=agents.get(key);if(existing!=null)return existing;
        var person=sector.getFaction(Factions.INDEPENDENT).createRandomPerson();
        person.setRankId(Ranks.AGENT);person.setPostId(Ranks.POST_AGENT);
        var agent=new Personal(person,sector.getFaction(faction.isEmpty()?Factions.PLAYER:faction),level,actor,key,month());
        agent.setMarket(market);agent.addSpecialization(spec);
        agents.put(key,agent);
        return agent;
    }
    private List<Order> forAgent(Personal agent){return orders.values().stream().filter(o->agent.key.equals(o.agent)).toList();}
    private static String state(Personal agent) {
        if(agent.suspended) return "欠薪停派";
        var action=agent.active();
        if(action instanceof Injury) return "住院治疗";
        return action==null?"待命":action.getName();
    }

    public List<CareerBoard.Card> cards(String actor){
        if (host.equals(actor) || sector.getEconomy()==null) return List.of();
        var rows=new ArrayList<CareerBoard.Card>();
        var port=room(actor)?hirePort(actor):null;
        if(port!=null) rows.add(CareerBoard.Card.of(PREFIX+"hire."+actor,10,"聘用个人特工",port.getName()+" · 聘用费 "+hireCost()
                +"，月薪 "+AgentIntel.getSalary(1),actor,port.getId(),"OPEN",port.getId()+hireCost()+sponsor(actor),
                List.of(new CareerBoard.Choice("HIRE","支付本人信用点并聘用"))));
        for(Personal agent:agents.values()) if(actor.equals(agent.owner) && !agent.isDeadOrDismissed()) rows.add(agentCard(agent));
        var history=orders.values().stream().filter(o->actor.equals(o.actor)).toList();
        int past=0;
        for(int i=history.size()-1;i>=0;i--){
            var o=history.get(i); if(terminal(o.phase) && o.phase!=Phase.REVIEW && ++past>12) continue;
            rows.add(CareerBoard.Card.of(PREFIX+"job."+o.id,10,o.kind.label+" · "+o.market,
                    o.price+" 信用点 · "+o.outcome+(o.refund>0?" · 退款 "+o.refund:""),actor,o.market,phaseText(o.phase),
                    o.id+o.phase+o.cancel+o.outcome,canCancel(o)?List.of(new CareerBoard.Choice("CANCEL","取消本人订单"))
                            : o.phase==Phase.REVIEW?List.of(new CareerBoard.Choice("RECHECK","复核本人订单、签收和退款")):List.of()));
        }
        return rows;
    }
    private String phaseText(Phase phase){return switch(phase){
        case PAYING->"等待本人付款";case QUEUED->"已排队";case STARTING->"正在开始";case ACTIVE->"执行中";
        case SHIPPING->"运输或等待本人签收";case REFUND->"等待退款";case COMPLETE->"已结算";case CANCELLED->"已取消";case REVIEW->"待核对";};}
    private CareerBoard.Card agentCard(Personal agent){
        var controls=new ArrayList<CareerBoard.Choice>();
        var options=options(agent);int count=Math.max(1,(options.size()+PER_PAGE-1)/PER_PAGE);
        int page=Math.min(Math.max(0,pages.getOrDefault(agent.key,0)),count-1);
        if(agent.suspended) controls.add(new CareerBoard.Choice("SALARY","补缴本人特工月薪"));
        else if(forAgent(agent).stream().filter(j->!terminal(j.phase)).count()<8){
            var offer=offers.get(agent.key);
            if(offer!=null){controls.add(new CareerBoard.Choice("CONFIRM","确认"+offer.option.label+" · "+offer.fee+" 信用点"));
                controls.add(new CareerBoard.Choice("BACK","返回行动列表"));}
            else {
                if(catalogs.containsKey(agent.key))controls.add(new CareerBoard.Choice("CLOSE_CATALOG","返回特工行动"));
                else if(usable(agent.getMarket())){
                    if(allowed(agent,Kind.SHIP))controls.add(new CareerBoard.Choice("SHIP_CATALOG","挑选采购舰船"));
                    if(allowed(agent,Kind.EQUIP))controls.add(new CareerBoard.Choice("EQUIP_CATALOG","挑选采购武器或战机"));
                }
                for(var option:options.subList(page*PER_PAGE,Math.min(options.size(),(page+1)*PER_PAGE))) controls.add(new CareerBoard.Choice(option.id(),option.label));
                if(page>0)controls.add(new CareerBoard.Choice("PREV","上一页"));
                if(page+1<count)controls.add(new CareerBoard.Choice("NEXT","下一页"));
            }
        }
        if(agent.active()==null && forAgent(agent).stream().allMatch(j->terminal(j.phase)) && agent.paidMonth>=month())
            controls.add(new CareerBoard.Choice("DISMISS","解雇这位特工"));
        controls.add(new CareerBoard.Choice("HUNT", agent.patrolCells ? "关闭自动巡查左径细胞" : "开启自动巡查左径细胞"));
        controls.add(new CareerBoard.Choice("REPEAT_DIPLOMACY", agent.repeatDiplomacy ? "关闭自动重复外交行动" : "开启自动重复外交行动"));
        if (readyForAutomation(agent) && repeatCandidate(agent, false) != null)
            controls.add(new CareerBoard.Choice("REPEAT_LAST", "按原生报价再执行一次上次行动"));
        var location=agent.getMarket();
        return CareerBoard.Card.of(PREFIX+"staff."+agent.key,10,"个人特工 · "+agent.getAgent().getNameString(),
                "等级 "+agent.getLevel()+" · "+String.join("、",agent.getSpecializationNames())+" · "+(location==null?"途中":location.getName())
                        +" · "+state(agent)+" · 第 "+(page+1)+"/"+count+" 页",agent.owner,agent.key,state(agent),
                agent.key+page+agent.paidMonth+state(agent)+controls.toString(),controls);
    }
    private List<Option> options(Personal a){
        if(a.suspended || a.isDeadOrDismissed())return List.of();
        MarketAPI place=a.getMarket();
        for(var j:forAgent(a)) if(j.kind==Kind.TRAVEL && !terminal(j.phase) && !j.cancel && j.phase!=Phase.REFUND)
            place=market(j.market);
        if(!usable(place))return List.of();
        List<Option> options=new ArrayList<>();
        String sponsor=sponsor(a.owner);
        var catalog=catalogs.get(a.key);
        if(catalog!=null){
            if(catalog.market()!=place || !catalog.sponsor().equals(sponsor) || !allowed(a,catalog.kind())){
                catalogs.remove(a.key); offers.remove(a.key);
            }
            else {
                if(catalog.kind()==Kind.EQUIP){
                    var basket=catalog.basket();
                    if(!basket.lines().isEmpty())options.add(checkout(catalog));
                    for(var product:catalog.products()){
                        int qty=basket.quantity(product.key());
                        options.add(new Option(Kind.EQUIP,place.getId(),"+"+product.key(),"加入 "+product.label()+"（已选 "+qty+"）"));
                        if(qty>0)options.add(new Option(Kind.EQUIP,place.getId(),"-"+product.key(),"减去一个 "+product.label()));
                    }
                }else for(var product:catalog.products())options.add(new Option(catalog.kind(),place.getId(),product.key(),product.label()));
                return options;
            }
        }
        final MarketAPI m=place;
        String effectiveFaction = sponsor.isEmpty() ? Factions.PLAYER : sponsor;
        if(!effectiveFaction.equals(m.getFactionId())){
            if (diplomacyAvailable(a, m.getFaction())) {
                options.add(new Option(Kind.RAISE,m.getId(),"","提高与"+m.getFaction().getDisplayName()+"的关系"));
                options.add(new Option(Kind.LOWER,m.getId(),"","降低与"+m.getFaction().getDisplayName()+"的关系"));
            }
            options.add(new Option(Kind.DESTABILIZE,m.getId(),"","扰乱"+m.getName()+"的秩序"));
            if(CovertOpsManager.canInstigateRebellion(m) && exerelin.campaign.intel.rebellion.RebellionCreator.ENABLE_REBELLIONS && RebellionIntel.getOngoingEvent(m)==null)
                options.add(new Option(Kind.REBELLION,m.getId(),"","煽动叛乱"));
            for(var ind:m.getIndustries()) if(ind.canBeDisrupted())
                options.add(new Option(Kind.SABOTAGE,m.getId(),ind.getId(),"瘫痪"+ind.getCurrentName()));
            for(var c:m.getAllCommodities()) if(c.getAvailable()>0 && c.getCommodity()!=null)
                options.add(new Option(Kind.STOCKS,m.getId(),c.getId(),"破坏"+c.getCommodity().getName()+"库存"));
        }
        if(RebellionIntel.getOngoingEvent(m)!=null)
            options.add(new Option(Kind.COUNTER,m.getId(),"","镇压叛乱"));
        if (huntAvailable(a, Kind.CELL, m)) options.add(new Option(Kind.CELL, m.getId(), "", Kind.CELL.label));
        if (huntAvailable(a, Kind.BASE, m)) options.add(new Option(Kind.BASE, m.getId(), "", Kind.BASE.label));
        if(room(a.owner) && a.getLevel()>=RecruitAgent.MIN_LEVEL)
            for(var spec:AgentIntel.Specialization.values()) options.add(new Option(Kind.RECRUIT,m.getId(),spec.name(),"招募特工 · "+spec.getName()));
        for(var target:sector.getEconomy().getMarketsCopy().stream().filter(NexAgentRoster::usable)
                .sorted(Comparator.comparing(MarketAPI::getId)).toList()) if(target!=m)
            options.add(new Option(Kind.TRAVEL,target.getId(),"","转移到"+target.getName()));
        options.removeIf(o->!allowed(a,o.kind));
        return options;
    }
    private static Option checkout(Catalog catalog){
        var basket=catalog.basket();
        long count=basket.lines().values().stream().mapToLong(Integer::longValue).sum();
        return new Option(Kind.EQUIP,catalog.market().getId(),basket.encode(),"结算 "+basket.lines().size()+" 种、共 "+count+" 件装备");
    }
    private boolean allowed(Personal a,Kind kind){
        String id=switch(kind){case HIRE->"";case TRAVEL->"travel";case RAISE->"raiseRelations";case LOWER->"lowerRelations";
            case DESTABILIZE->"destabilizeMarket";case SABOTAGE->"sabotageIndustry";case STOCKS->"destroyCommodities";
            case REBELLION->"instigateRebellion";case COUNTER->"counterInsurgency";case CELL->"infiltrateCell";case BASE->"findPirateBase";
            case RECRUIT->"recruitAgent";case SHIP->"procureShip";case EQUIP->"procureEquipment";};
        var def=CovertOpsManager.getDef(id);
        return def!=null && (!NexConfig.useAgentSpecializations || def.canAgentExecute(a));
    }
    public String execute(String actor,CareerBoard.Card card,String choice){
        if(host.equals(actor) || !actor.equals(card.owner()))return "此人无法操作";
        if(card.id().equals(PREFIX+"hire."+actor) && choice.equals("HIRE")){
            var port=hirePort(actor);if(port==null||!port.getId().equals(card.target())||!room(actor))return "招募条件已变化";
            enqueue(actor,"",new Option(Kind.HIRE,port.getId(),"","聘用"),hireCost());return "正在从本人账户支付聘用费";
        }
        if(card.id().startsWith(PREFIX+"job.")){
            var j=orders.get(card.id().substring((PREFIX+"job.").length()));
            if (j!=null && j.actor.equals(actor) && "RECHECK".equals(choice) && j.phase==Phase.REVIEW && cards(actor).contains(card))
                return recheck(j);
            if(j==null||!j.actor.equals(actor)||!choice.equals("CANCEL")||!canCancel(j))return "订单已变化";
            var personal = agents.get(j.agent);
            if (personal != null && j.automation != null) stopAutomation(personal, j.automation);
            j.cancel=true;return "已提交本人撤单请求";
        }
        var a=agents.get(card.target());if(a==null||!actor.equals(a.owner)||!card.id().equals(PREFIX+"staff."+a.key))return "人员已变化";
        if ("HUNT".equals(choice)) {
            if (a.patrolCells) stopAutomation(a, "HUNT"); else { a.patrolCells = true; a.lastAutomationPoll = 0; }
            return a.patrolCells ? "已开启本人特工自动巡查" : "已关闭本人特工自动巡查";
        }
        if ("REPEAT_DIPLOMACY".equals(choice)) {
            if (a.repeatDiplomacy) stopAutomation(a, "DIPLOMACY"); else { a.repeatDiplomacy = true; a.lastAutomationPoll = 0; }
            return a.repeatDiplomacy ? "已开启本人特工自动外交" : "已关闭本人特工自动外交";
        }
        if ("REPEAT_LAST".equals(choice)) {
            var next = readyForAutomation(a) ? repeatCandidate(a, false) : null;
            if (next == null || !queueAffordable(a, next, null)) return "上一次的目标、资格或本人资金已变化";
            return "已提交本人重复行动";
        }
        if(choice.equals("SALARY")){
            if (a.suspended && a.currentWage>0) transfers.recheck(new CareerTransfers.Effect(wageId(a),a.owner,"CREDITS","","",-a.currentWage));
            a.suspended=false;
            return "已复核本人原账期的特工工资";
        }
        if(choice.equals("DISMISS") && a.active()==null && a.paidMonth>=month() && forAgent(a).stream().allMatch(o->terminal(o.phase))){
            agents.remove(a.key);offers.remove(a.key);catalogs.remove(a.key);pages.remove(a.key);return "已解雇本人特工";}
        if(choice.equals("CLOSE_CATALOG")){catalogs.remove(a.key);pages.remove(a.key);return "已返回特工行动";}
        if(choice.equals("SHIP_CATALOG") || choice.equals("EQUIP_CATALOG")){
            var market=a.getMarket();if(!usable(market) || a.suspended)return "特工正在途中或欠薪";
            Kind kind=choice.equals("SHIP_CATALOG")?Kind.SHIP:Kind.EQUIP;
            if(!allowed(a,kind))return "该特工无法接受此类订单";
            var sponsor=sponsor(actor);var items=NexAgentProcurement.catalog(a,market,faction(sponsor),kind==Kind.SHIP);
            if(items.isEmpty())return "该市场没有符合原生交易条件的商品";
            catalogs.put(a.key,new Catalog(market,sponsor,kind,items,new NexEquipmentBasket()));pages.remove(a.key);return "已打开个人采购目录";
        }
        if(choice.equals("BACK")){offers.remove(a.key);return "已返回行动列表";}
        if(choice.equals("PREV")||choice.equals("NEXT")){pages.merge(a.key,choice.equals("NEXT")?1:-1,Integer::sum);return "已翻页";}
        var options=options(a);
        if(choice.equals("CONFIRM")){
            var offer=offers.remove(a.key);
            if(offer==null || !options.contains(offer.option) || fee(a,offer.option)!=offer.fee
                    || forAgent(a).stream().filter(j->!terminal(j.phase)).count()>=8) return "行动条件或报价已变化";
            enqueue(actor,a.key,offer.option,offer.fee);
            if(offer.option.kind==Kind.EQUIP){catalogs.remove(a.key);pages.remove(a.key);}
            return "已提交本人特工订单";
        }
        var option=options.stream().filter(o->o.id().equals(choice)).findFirst().orElse(null);
        if(option==null)return "行动已变化";
        if(option.kind==Kind.EQUIP && (option.detail.startsWith("+") || option.detail.startsWith("-"))){
            var catalog=catalogs.get(a.key);
            return catalog!=null && catalog.basket().change(option.detail.substring(1),option.detail.startsWith("+")?1:-1)
                    ?"已更新本人采购清单":"已达到清单数量上限";
        }
        int cost=fee(a,option);if(cost<0)return "无法为此行动报价";
        offers.put(a.key,new Offer(option,cost));return "请核对行动与费用";
    }
    private Order enqueue(String actor,String agent,Option option,int price){
        var j=new Order();j.actor=actor;j.agent=agent;j.market=option.market;j.detail=option.detail;j.kind=option.kind;
        j.price=price;j.id=UUID.randomUUID().toString();j.sponsor=sponsor(actor);
        var target = market(option.market);
        j.defender = target == null ? null : target.getFactionId();
        j.orderedMarket=target;
        orders.put(j.id,j);
        return j;
    }
    private FactionAPI faction(String s){return sector.getFaction(s.isEmpty()?Factions.PLAYER:s);}
    private int fee(Personal a,Option opt){
        CovertActionIntel act=create(a,opt.kind,market(opt.market),opt.detail,sponsor(a.owner),null);
        if(act==null)return -1;
        int fee=act.getCost();return fee<0 || fee>100000000 ? -1 : fee;
    }
    private CovertActionIntel create(Personal a,Kind k,MarketAPI m,String detail,String sponsor,Order order){
        if(!usable(m)||!allowed(a,k))return null;
        var ours=faction(sponsor);var target=m.getFaction();var params=new LinkedHashMap<String,Object>();
        return switch(k){
            case TRAVEL->new Travel(a,m,ours,target,false,params);
            case RAISE->new NexAgentDiplomacy.RaiseRelationsAction(a,m,ours,target,ours,false,params);
            case LOWER->new NexAgentDiplomacy.LowerRelationsAction(a,m,ours,target,ours,false,params);
            case DESTABILIZE->new NexAgentDiplomacy.DestabilizeMarketAction(a,m,ours,target,false,params);
            case SABOTAGE->m.getIndustry(detail)!=null && m.getIndustry(detail).canBeDisrupted()?new NexAgentDiplomacy.SabotageIndustryAction(a,m,m.getIndustry(detail),ours,target,false,params):null;
            case STOCKS->m.getCommodityData(detail)!=null && m.getCommodityData(detail).getAvailable()>0 ?new NexAgentDiplomacy.DestroyCommodityStocksAction(a,m,detail,ours,target,false,params):null;
            case REBELLION->CovertOpsManager.canInstigateRebellion(m) && RebellionIntel.getOngoingEvent(m)==null ?new NexAgentDiplomacy.InstigateRebellionAction(a,m,ours,target,false,params):null;
            case COUNTER->RebellionIntel.getOngoingEvent(m)!=null?new NexAgentDiplomacy.CounterInsurgencyAction(a,m,ours,target,false,params):null;
            case CELL -> new NexAgentDiplomacy.InfiltrateCellAction(a, m, ours, target, params);
            case BASE -> new PersonalRecon(a, m, ours, params);
            case SHIP,EQUIP->NexAgentProcurement.make(a,m,ours,k==Kind.SHIP,detail);
            case RECRUIT->new PersonalRecruit(a,m,ours,target,params,detail,order);
            default->null;
        };
    }
    private static final class PersonalRecon extends FindPirateBase {
        private final PirateBaseIntel originalBase;
        PersonalRecon(Personal agent, MarketAPI market, FactionAPI faction, Map<String,Object> params) {
            super(agent,market,faction,false,params);
            originalBase=getRelevantPirateBase(market);
        }
        @Override public CovertActionResult execute() {
            return completePersonalAction(this, () -> originalBase != null && originalBase == getRelevantPirateBase(market)
                    && !originalBase.isEnded() && !originalBase.isEnding() && !originalBase.isPlayerVisible(), super::execute);
        }
    }
    static final class PersonalRecruit extends RecruitAgent {
        final Order order;
        PersonalRecruit(Personal a,MarketAPI m,FactionAPI ours,FactionAPI target,Map<String,Object> p,String spec,Order order){
            super(a,m,ours,target,false,p);this.order=order;setSpecialization(AgentIntel.Specialization.valueOf(spec));
        }
        @Override public CovertActionResult execute() { return completePersonalAction(this,super::execute); }
        @Override public void createAgent(){
            if(order==null||order.hired!=null)return;
            var person=com.fs.starfarer.api.Global.getSector().getFaction(Factions.INDEPENDENT).createRandomPerson();
            person.setRankId(Ranks.AGENT);person.setPostId(Ranks.POST_AGENT);
            var clock=com.fs.starfarer.api.Global.getSector().getClock();
            var recruit=new Personal(person,agentFaction,STARTING_LEVEL,order.actor,order.id,clock.getCycle()*12+clock.getMonth());
            recruit.addSpecialization(getSpecialization());recruit.setMarket(market);order.hired=recruit;
        }
    }
    public void advance(){
        for(var a:List.copyOf(agents.values())) if(!a.isDeadOrDismissed() && !a.suspended && a.paidMonth<month()){
            int due=a.paidMonth+1;int fee=a.currentWage==0 ? AgentIntel.getSalary(a.getLevel()) : a.currentWage;
            a.currentWage=fee;
            if(fee<=0){a.paidMonth=due;continue;}
            String id=wageId(a);
            String result=spend(id,a.owner,-fee);
            if("APPLIED".equals(result)){a.paidMonth=due;a.currentWage=0;}
            else if(!"PENDING".equals(result))a.suspended=true;
        }
        for(var j:List.copyOf(orders.values())) if(!terminal(j.phase)){
            try{advance(j);}catch(RuntimeException|LinkageError error){review(j);CoopLog.warn(getClass(),"Personal agent order "+j.id,error);}
        }
        for (var agent : List.copyOf(agents.values())) {
            try { advanceAutomation(agent); }
            catch (RuntimeException | LinkageError error) { CoopLog.warn(getClass(), "Personal agent automation " + agent.key, error); }
        }
        trimFinished();
    }

    private void stopAutomation(Personal agent, String mode) {
        if ("HUNT".equals(mode)) agent.patrolCells = false;
        if ("DIPLOMACY".equals(mode)) agent.repeatDiplomacy = false;
        for (var order : forAgent(agent)) if (mode.equals(order.automation)
                && (order.phase == Phase.PAYING || order.phase == Phase.QUEUED)) order.cancel = true;
    }

    private boolean readyForAutomation(Personal agent) {
        return !agent.suspended && !agent.isDeadOrDismissed() && agent.active() == null && agent.paidMonth >= month()
                && usable(agent.getMarket()) && forAgent(agent).stream().noneMatch(j -> !terminal(j.phase) || j.phase == Phase.REVIEW);
    }

    private void advanceAutomation(Personal agent) {
        if (!agent.patrolCells && !agent.repeatDiplomacy || !readyForAutomation(agent)
                || CoopGuestMirrorHandle.current(agent.owner) == null) return;
        var clock = sector.getClock();
        if (agent.lastAutomationPoll != 0 && clock.getElapsedDaysSince(agent.lastAutomationPoll) < 2f) return;
        agent.lastAutomationPoll = clock.getTimestamp();
        if (agent.repeatDiplomacy) {
            var next = repeatCandidate(agent, true);
            if (next != null && queueAffordable(agent, next, "DIPLOMACY")) return;
        }
        if (!agent.patrolCells) return;
        for (Kind kind : List.of(Kind.COUNTER, Kind.CELL, Kind.BASE)) {
            for (var target : huntTargets(agent, kind)) {
                if (queueAffordable(agent, new Option(kind, target.getId(), "", kind.label), "HUNT")) return;
            }
        }
    }

    private boolean queueAffordable(Personal agent, Option option, String mode) {
        var profile = coop.save.CoopGuestSnapshotStore.latest(agent.owner);
        if (profile == null) return false;
        int cost = fee(agent, option);
        if (cost < 0) return false;
        Option travel = option.market.equals(agent.getMarket().getId()) ? null : new Option(Kind.TRAVEL, option.market, "", Kind.TRAVEL.label);
        int travelCost = travel == null ? 0 : fee(agent, travel);
        if (travelCost < 0 || profile.getCredits() < (long) cost + travelCost) return false;
        if (travel != null) enqueue(agent.owner, agent.key, travel, travelCost).automation = mode;
        enqueue(agent.owner, agent.key, option, cost).automation = mode;
        return true;
    }

    private Order lastManualAction(Personal agent) {
        var last = agent.lastManualOrder == null ? null : orders.get(agent.lastManualOrder);
        if (isManualCompletion(agent, last)) return last;
        last = null;
        for (var order : forAgent(agent)) if (isManualCompletion(agent, order)) last = order;
        return last;
    }

    private static boolean isManualCompletion(Personal agent, Order order) {
        return order != null && order.phase == Phase.COMPLETE && order.action != null && order.automation == null
                && agent.key.equals(order.agent) && agent.owner.equals(order.actor);
    }

    private Option repeatCandidate(Personal agent, boolean diplomacyOnly) {
        var last = lastManualAction(agent);
        if (last == null) return null;
        var target = agent.getMarket();
        String sponsor = sponsor(agent.owner);
        if (!matchesOrderedMarket(last,target) || target != market(last.market) || !sponsor.equals(last.sponsor)
                || !last.action.canRepeat()) return null;
        boolean diplomatic = last.kind == Kind.RAISE || last.kind == Kind.LOWER;
        if (diplomacyOnly && !diplomatic) return null;
        if (diplomatic && !canRepeatDiplomacy(agent, last.kind, target)) return null;
        if ((last.kind == Kind.CELL || last.kind == Kind.BASE || last.kind == Kind.COUNTER) && !huntAvailable(agent, last.kind, target)) return null;
        var option = new Option(last.kind, last.market, last.detail, last.kind.label);
        return fee(agent, option) < 0 ? null : option;
    }

    private boolean canRepeatDiplomacy(Personal agent, Kind kind, MarketAPI target) {
        var theirs = target.getFaction();
        var ours = faction(sponsor(agent.owner));
        if (!diplomacyAvailable(agent, theirs) || ours == null || ours.getId().equals(theirs.getId())
                || pendingDiplomaticStanding(agent, theirs.getId())) return false;
        float current = diplomaticStanding(agent.owner, theirs, ours);
        if (!Float.isFinite(current)) return false;
        return kind == Kind.RAISE ? current + .005f < DiplomacyManager.getManager().getMaxRelationship(theirs.getId(), ours.getId())
                : current - .005f > NexFactionConfig.getMinRelationship(theirs.getId(), ours.getId());
    }

    private boolean diplomacyAvailable(Personal agent, FactionAPI target) {
        return target != null && RaiseRelations.getModifyRelationsCooldown(target) <= 0
                && RaiseRelations.canModifyRelations(target, agent)
                && agents.values().stream().noneMatch(other -> other != agent && RaiseRelations.isAgentModifyingRelations(other, target));
    }

    private boolean pendingDiplomaticStanding(Personal agent, String faction) {
        for (var order : forAgent(agent)) {
            if (order.kind != Kind.RAISE && order.kind != Kind.LOWER) continue;
            String receipt = AgentStandingReceipt.key(order.id, agent.owner, faction);
            if (transfers.isQueued(receipt) && !"APPLIED".equals(transfers.status(receipt))) return true;
        }
        return false;
    }

    @Override public void observeStanding(String actor, Object encoded) {
        if (host.equals(actor)) return;
        guestStanding.remove(actor);
        if (!(encoded instanceof String wire) || wire.isEmpty() || wire.length() > 24_000) return;
        try {
            var values = CoopRepDelta.decodeFactionStandings(wire);
            values.values().removeIf(value -> !Float.isFinite(value) || value < -1f || value > 1f);
            guestStanding.put(actor, Map.copyOf(values));
        } catch (IllegalArgumentException malformed) {
            CoopLog.debug(getClass(), "Ignoring invalid personal-agent standing report");
        }
    }

    float diplomaticStanding(String actor, FactionAPI target, FactionAPI sponsor) {
        if (!Factions.PLAYER.equals(sponsor.getId())) return target.getRelationship(sponsor.getId());
        return guestStanding.getOrDefault(actor, Map.of()).getOrDefault(target.getId(), Float.NaN);
    }

    private List<MarketAPI> huntTargets(Personal agent, Kind kind) {
        if (!allowed(agent, kind)) return List.of();
        Class<?> plugin = kind == Kind.CELL ? InfiltrateCell.class : kind == Kind.BASE ? FindPirateBase.class : CounterInsurgency.class;
        var busy = agent.getOtherAgentActionTargets(plugin);
        var found = new ArrayList<MarketAPI>();
        for (var candidate : sector.getEconomy().getMarketsCopy()) {
            if (busy.contains(candidate) || !huntAvailable(agent, kind, candidate)) continue;
            if (orders.values().stream().anyMatch(o -> kind == o.kind && candidate.getId().equals(o.market) && !terminal(o.phase))) continue;
            found.add(candidate);
        }
        found.sort(Comparator.<MarketAPI, Boolean>comparing(m -> !(m.isPlayerOwned() || m.getFaction().isPlayerFaction()))
                .thenComparingDouble(m -> Misc.getDistanceLY(m.getLocationInHyperspace(), agent.getMarket().getLocationInHyperspace()))
                .thenComparing(MarketAPI::getId));
        return found;
    }

    private boolean huntAvailable(Personal agent, Kind kind, MarketAPI market) {
        if (!usable(market) || !allowed(agent, kind)) return false;
        boolean own = market.isPlayerOwned() || market.getFaction().isPlayerFaction();
        if (!own && (!market.getFactionId().equals(sponsor(agent.owner))
                || kind != Kind.BASE && !Global.getSettings().getBoolean("nex_killCellsForCommissioner"))) return false;
        var nativeAction = create(agent, kind, market, "", sponsor(agent.owner), null);
        return nativeAction != null && nativeAction.dialogCanShowAction(new AgentOrdersDialog(agent, market, null, false));
    }

    private void trimFinished() {
        if (orders.size() < 192) return;
        var recent = new ArrayList<>(orders.values());
        Collections.reverse(recent);
        var counts = new HashMap<String, Integer>();
        var retained = new HashSet<String>();
        for (var agent : agents.values()) {
            var last = lastManualAction(agent);
            if (last != null) {
                agent.lastManualOrder = last.id;
                retained.add(last.id);
            }
        }
        for (var order : recent) if ((order.phase == Phase.COMPLETE || order.phase == Phase.CANCELLED)
                && counts.merge(order.actor, 1, Integer::sum) > 16 && !retained.contains(order.id)) orders.remove(order.id);
    }
    private String spend(String id,String actor,int quantity){
        if(quantity==0)return "APPLIED";
        var effect=new CareerTransfers.Effect(id,actor,"CREDITS","","",quantity);
        transfers.queue(effect);return transfers.status(id);
    }
    private static void refund(Order j,int amount,String reason){j.outcome=reason;j.refund=Math.min(j.price,Math.max(0,amount));j.phase=j.refund==0?Phase.CANCELLED:Phase.REFUND;}
    private static String wageId(Personal a) {return "agent.wage."+a.key+"."+(a.paidMonth+1)+"."+a.salaryAttempt;}

    private static void review(Order j) {
        if (j.phase!=Phase.REVIEW) j.reviewFrom=j.phase;
        j.phase=Phase.REVIEW;
    }

    private List<CareerTransfers.Effect> shipment(Order j,NexAgentProcurement.Shipment ship) {
        return j.delivery!=null ? List.of(CareerTransfers.Effect.parse(coop.net.CoopJson.parseObject(j.delivery))) : ship.goods(j.id,j.actor);
    }

    private String recheck(Order j) {
        if (j.refund>0 && (j.reviewFrom==Phase.REFUND || transfers.isQueued("agent.refund."+j.id))) {
            transfers.recheck(new CareerTransfers.Effect("agent.refund."+j.id,j.actor,"CREDITS","","",j.refund));
            j.phase=Phase.REFUND;
        } else if (j.action instanceof NexAgentProcurement.Shipment ship
                && (j.reviewFrom==Phase.SHIPPING || j.delivery!=null || j.outcome.startsWith("本人交付回执"))) {
            shipment(j,ship).forEach(transfers::recheck);
            j.phase=Phase.SHIPPING;
        } else if (j.action!=null) {
            var agent=agents.get(j.agent);
            if (j.action.getResult()==null && (agent==null || agent.active()!=j.action)) return "缺少原特工行动的执行结果";
            j.phase=Phase.ACTIVE;
        } else if (j.hired!=null) {
            agents.putIfAbsent(j.hired.key,j.hired);
            j.phase=Phase.COMPLETE;
        } else if (j.price>0) {
            var fee=new CareerTransfers.Effect("agent.fee."+j.id,j.actor,"CREDITS","","",-j.price);
            if (j.reviewFrom!=Phase.PAYING && !"REVIEW".equals(transfers.status(fee.id()))) return "缺少原特工或原扣款的执行凭据";
            transfers.recheck(fee);
            j.phase=Phase.PAYING;
        } else return "暂缺原行动结果";
        return "已按原订单编号复核";
    }

    private void advance(Order j){
        var a=agents.get(j.agent);
        if(j.phase==Phase.PAYING){
            if(j.cancel && !transfers.isQueued("agent.fee."+j.id)){j.phase=Phase.CANCELLED;return;}
            String duty=spend("agent.fee."+j.id,j.actor,-j.price);
            if("PENDING".equals(duty))return;
            if(!"APPLIED".equals(duty)){if ("REFUSED".equals(duty)) j.phase=Phase.CANCELLED;else review(j);return;}
            j.phase=Phase.QUEUED;
        }
        if(j.phase==Phase.REFUND){String paid=spend("agent.refund."+j.id,j.actor,j.refund);
            if("APPLIED".equals(paid))j.phase=Phase.CANCELLED;else if(!"PENDING".equals(paid)) review(j);return;}
        if(j.phase==Phase.QUEUED){
            if(j.cancel){refund(j,j.price,"排队期间撤单");return;}
            var m=market(j.market);if(!matchesOrderedMarket(j,m)||!j.sponsor.equals(sponsor(j.actor))){refund(j,j.price,"目标或委任已变化");return;}
            if(j.kind==Kind.HIRE){
                if (CoopGuestMirrorHandle.current(j.actor)==null) return;
                if(employees(j.actor)>=limit() || hirePort(j.actor)!=m){refund(j,j.price,"离开招募港口或已达雇员上限");return;}
                j.hired=hire(j.actor,j.id,j.sponsor,m,1,AgentIntel.Specialization.pickRandomSpecialization());j.phase=Phase.COMPLETE;j.outcome="已聘用";return;
            }
            if(a==null || a.isDeadOrDismissed()){refund(j,j.price,"特工已离职");return;}
            for(var earlier:orders.values()){if(earlier==j)break;if(earlier.agent.equals(a.key)&&!terminal(earlier.phase)&&earlier.phase!=Phase.REFUND&&earlier.phase!=Phase.SHIPPING)return;}
            if(a.active()!=null || a.suspended || a.paidMonth<month())return;
            if(j.kind!=Kind.TRAVEL && a.getMarket()!=m || j.kind==Kind.TRAVEL && (a.getMarket()==null||a.getMarket()==m)
                    || j.kind==Kind.RECRUIT && employees(j.actor)>=limit()){refund(j,j.price,"特工或市场条件已变化");return;}
            if(j.kind==Kind.RAISE || j.kind==Kind.LOWER){
                if ("DIPLOMACY".equals(j.automation) && !canRepeatDiplomacy(a, j.kind, m)) {
                    refund(j, j.price, "已到达原生外交上下限，或对方当前无法交涉");return;
                }
                if (!diplomacyAvailable(a, m.getFaction())) {
                    refund(j,j.price,"该势力外交尚在冷却或正在交涉");return;}
            }
            if (j.kind == Kind.CELL || j.kind == Kind.BASE || j.kind == Kind.COUNTER && "HUNT".equals(j.automation)) {
                if (!huntAvailable(a, j.kind, m)) { refund(j,j.price,"巡查目标已不需要当前行动");return; }
            }
            if(j.kind!=Kind.TRAVEL && j.kind!=Kind.RECRUIT && j.kind!=Kind.COUNTER && j.kind!=Kind.CELL && j.kind!=Kind.BASE
                    && j.kind!=Kind.SHIP && j.kind!=Kind.EQUIP && m.getFactionId().equals(faction(j.sponsor).getId())){
                refund(j,j.price,"目标市场已成为本人赞助势力领地");return;}
            var act=create(a,j.kind,m,j.detail,j.sponsor,j);
            if(act==null || act.getCost()!=j.price){refund(j,j.price,"原生条件或费用已变化");return;}
            j.action=act;j.phase=Phase.STARTING;
            a.begin(act);j.phase=Phase.ACTIVE;
        }
        if(j.phase==Phase.STARTING){
            if(a!=null && j.action!=null && (a.active()==j.action || j.action.getResult()!=null)) j.phase=Phase.ACTIVE;
            else {review(j);return;}
        }
        if(j.phase==Phase.SHIPPING){
            var ship=(NexAgentProcurement.Shipment)j.action;
            if(!ship.ready())return;
            // Existing saved single-item receipts keep their original id, including ships awaiting acknowledgement.
            var lines=shipment(j,ship);
            if (j.delivery==null && lines.size()==1) j.delivery=coop.compat.CoopNexCommandLedger.json(lines.get(0).wire());
            String status=NexEquipmentBasket.dispatch(transfers,lines);
            if(!"PENDING".equals(status)){if("APPLIED".equals(status))j.phase=Phase.COMPLETE;else review(j);j.outcome="本人交付回执 "+status;}
            return;
        }
        if(j.phase==Phase.ACTIVE){
            if(j.action.getResult()!=null){
                if(j.hired!=null)agents.putIfAbsent(j.hired.key,j.hired);
                j.outcome=j.action.getResult().isSuccessful()?"成功":"失败";
                if(j.action.getResult().isDetected())j.outcome+="，行动被发现";
                if(j.action instanceof NexAgentProcurement.Shipment && j.action.getResult().isSuccessful()){j.phase=Phase.SHIPPING;return;}
                if(j.kind==Kind.SHIP && !j.action.getResult().isSuccessful()){
                    refund(j,Math.round(j.price*ProcureShip.FAILURE_REFUND_MULT),j.outcome+"，采购保证金按原生比例退还");return;}
                if (a != null && j.automation == null) a.lastManualOrder = j.id;
                j.phase=Phase.COMPLETE;return;
            }
            if (j.kind!=Kind.TRAVEL && !matchesOrderedMarket(j,market(j.market))) {
                if (a!=null && a.active()==j.action) j.action.abort();
                refund(j,j.price,"原行动目标或所属势力已变化");return;
            }
            if(a==null||a.active()!=j.action){refund(j,j.price,"原生行动已中止");return;}
            if(j.cancel && j.action.canAbort()){
                int amount=j.action.getAbortRefund();j.action.abort();refund(j,amount,"已按原生进度撤单");
            }
        }
    }
}
