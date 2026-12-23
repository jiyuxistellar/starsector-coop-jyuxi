package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.PlayerFleetPersonnelTracker;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsBaseOfficial;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.PlayerFactionStore;
import exerelin.campaign.intel.rebellion.RebellionIntel;
import exerelin.campaign.intel.rebellion.RebellionIntel.RebellionResult;
import exerelin.utilities.NexUtilsFaction;
import exerelin.utilities.NexUtilsReputation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Keeps direct native deliveries in the shared rebellion, with separate contributor settlement. */
final class NexRebellionSupply {
    static final String PREFIX = NexMissionWork.PREFIX + "rebellion.";
    static final String DEBIT = "NEX_REBELLION_SUPPLY";
    static final String STANDING = "NEX_REBELLION_STANDING";
    private static final String GOV = "nex_supplyCounterInsurgency";
    private static final String REBELS = "nex_supplyInsurgency";
    private static final String BAG = "rebellionSupplies";
    private static final List<String> MATERIALS = List.of(Commodities.SUPPLIES, Commodities.HAND_WEAPONS, Commodities.MARINES);
    private static final Set<String> UNSETTLED = Set.of("PAY","REFUND","COMMIT");
    private static final java.lang.invoke.VarHandle MARKET = NexMissionSite.field(RebellionIntel.class,"market",MarketAPI.class);
    private static final java.lang.invoke.VarHandle RESULT = NexMissionSite.field(RebellionIntel.class,"result",RebellionResult.class);
    private static final java.lang.invoke.VarHandle REPRESENTATIVE = NexMissionSite.field(RebellionIntel.class,"rebelRep",PersonAPI.class);
    private static final List<java.lang.invoke.VarHandle> TRADE = List.of(
            NexMissionSite.field(RebellionIntel.class,"rebelTradePoints",float.class),
            NexMissionSite.field(RebellionIntel.class,"govtTradePoints",float.class),
            NexMissionSite.field(RebellionIntel.class,"rebelTradePointsWithCurrentGovt",float.class),
            NexMissionSite.field(RebellionIntel.class,"govtTradePointsWithCurrentGovt",float.class));

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Function<String,CampaignFleetAPI> fleet;
    private final Map<String,Map<String,Integer>> cargo = new HashMap<>();
    private final Map<String,String> orders, terms, outcomes, reviewPhases;
    private final Set<String> unsettled = new LinkedHashSet<>();
    private final Map<String,RebellionIntel> references;
    // The epoch distinguishes two periods under the same faction after an intervening transfer.
    private final Map<String,Integer> governments;

    NexRebellionSupply(SectorAPI sector, CareerTransfers transfers, BiPredicate<String,String> dock) {
        this(sector,transfers,dock,CoopGuestMirrorHandle::current);
    }

    @SuppressWarnings("unchecked")
    NexRebellionSupply(SectorAPI sector, CareerTransfers transfers, BiPredicate<String,String> dock,
                       Function<String,CampaignFleetAPI> fleet) {
        this.sector=sector;this.transfers=transfers;this.dock=dock;this.fleet=fleet;
        var save=sector.getPersistentData();
        orders=CareerBoard.table(save,"nexRebellionSupplyOrders");
        orders.forEach((id,raw)->{ if (UNSETTLED.contains(Order.read(raw).phase())) unsettled.add(id); });
        terms=CareerBoard.table(save,"nexRebellionSupplyTerms");
        reviewPhases=CareerBoard.table(save,"nexRebellionSupplyReview");
        outcomes=CareerBoard.table(save,"nexRebellionSupplyOutcomes");
        references=(Map<String,RebellionIntel>)save.computeIfAbsent("coop.nex.rebellionSupplyRefs.v1",unused->new LinkedHashMap<>());
        governments=(Map<String,Integer>)save.computeIfAbsent("coop.nex.rebellionSupplyEpochs.v1",unused->new LinkedHashMap<>());
    }

    private record Quote(String event,String market,String government,String beneficiary,String contact,int epoch,
                         boolean rebels,String material,int amount,int price) {
        String wire() {
            return json(List.of(event,market,government,beneficiary,contact,epoch,rebels?1:0,material,amount,price));
        }
        String choice() { return material+"."+amount; }
        static Quote read(String raw) {
            var a=(List<?>)CoopJson.parse(raw);
            return new Quote((String)a.get(0),(String)a.get(1),(String)a.get(2),(String)a.get(3),(String)a.get(4),
                    number(a.get(5)),number(a.get(6))==1,(String)a.get(7),number(a.get(8)),number(a.get(9)));
        }
    }

    private record Order(String player,String quote,String phase) {
        static Order read(String raw) {
            var a=(List<?>)CoopJson.parse(raw);
            return new Order((String)a.get(0),(String)a.get(1),(String)a.get(2));
        }
        String wire(String state) { return json(List.of(player,quote,state)); }
    }

    static void advertise(CampaignFleetAPI fleet,Map<String,Object> packet) {
        if (fleet==null || fleet.getCargo()==null) return;
        var contents=new LinkedHashMap<String,Integer>();
        for (String item:MATERIALS) contents.put(item,Math.min(500,(int)fleet.getCargo().getCommodityQuantity(item)));
        packet.put(BAG,contents);
    }

    void observe(String actor,Map<String,Object> packet) {
        cargo.remove(actor);
        if (!(packet.get(BAG) instanceof Map<?,?> contents) || !contents.keySet().equals(java.util.Set.copyOf(MATERIALS))) return;
        var sample=new LinkedHashMap<String,Integer>();
        for (String item:MATERIALS) {
            Object value=contents.get(item);
            if (!(value instanceof Number amount) || amount.longValue()<0 || amount.longValue()>500) return;
            sample.put(item,amount.intValue());
        }
        cargo.put(actor,Map.copyOf(sample));
    }

    static boolean stock(String option,SectorEntityToken site) {
        var market=site.getMarket();var person=site.getActivePerson();
        if (market==null || person==null) return false;
        if (GOV.equals(option)) return official(market,person);
        return REBELS.equals(option) && person.getMemoryWithoutUpdate().getBoolean("$nex_rebel_representative");
    }

    private static boolean official(MarketAPI market,PersonAPI person) {
        return person.getFaction()==market.getFaction() && Nex_IsBaseOfficial.isOfficial(person.getPostId(),"admin")
                && market.getCommDirectory()!=null && market.getCommDirectory().getEntryForPerson(person)!=null;
    }

    private static int number(Object value) { return ((Number)value).intValue(); }
    private static MarketAPI market(RebellionIntel event) {
        return (MarketAPI) MARKET.get(event);
    }

    private String eventId(RebellionIntel event) {
        for (var row:references.entrySet()) if (row.getValue()==event) return row.getKey();
        String key=UUID.randomUUID().toString();
        references.put(key,event);
        return key;
    }

    private PersonAPI contact(MarketAPI m,RebellionIntel event,boolean rebels) {
        if (m.getCommDirectory()==null) return null;
        if (!rebels) return m.getPeopleCopy().stream().filter(p->official(m,p)).findFirst().orElse(null);
        if (m.isPlayerOwned() || Factions.PLAYER.equals(m.getFactionId())) return null;
        var representative=(PersonAPI) REPRESENTATIVE.get(event);
        return representative!=null && m.getCommDirectory().getEntryForPerson(representative)!=null
                && representative.getMemoryWithoutUpdate().getBoolean("$nex_rebel_representative") ? representative : null;
    }

    private boolean eligible(String actor,RebellionIntel event,MarketAPI m) {
        var mirror=fleet.apply(actor);
        return mirror!=null && mirror.isAlive() && mirror.getBattle()==null && live(event,m)
                && dock.test(actor,m.getId()) && NativeCareerMissions.near(mirror,m.getPrimaryEntity());
    }

    private boolean live(RebellionIntel event,MarketAPI m) {
        return event!=null && event.getClass()==RebellionIntel.class && RESULT.get(event)==null && !event.isHidden()
                && !event.isEnded() && !event.isEnding() && sector.getIntelManager().hasIntel(event)
                && NexMissionSite.current(m,sector) && !m.isHidden() && event.getGovtFaction()==m.getFaction()
                && event.getRebelFaction()!=null;
    }

    List<CareerBoard.Card> cards(String actor) {
        var result=new ArrayList<CareerBoard.Card>();
        for (var row:orders.entrySet()) {
            var order=Order.read(row.getValue());
            if (!actor.equals(order.player())) continue;
            var quote=Quote.read(order.quote());
            boolean disputedPayment="APPLIED".equals(order.phase()) && quote.price()>0
                    && Set.of("REVIEW","REFUSED").contains(transfers.status(row.getKey()+".rebellion.credits"));
            String phase=switch (order.phase()) {
                case "PAY" -> "正在核对本人货舱";
                case "REFUND" -> "原叛乱已变化，物资退回中";
                case "APPLIED" -> disputedPayment?"原生交付完成，报酬待核对":outcome(outcomes.get(quote.event()));
                case "REFUNDED" -> "已退回或未扣物资";
                default -> "原生交付待核对";
            };
            result.add(CareerBoard.Card.of(PREFIX+"receipt."+row.getKey(),10,"叛乱物资回执",
                    quote.amount()+" × "+quote.material()+" · "+(quote.rebels()?"叛军":"政府"),
                    actor,quote.market(),phase,order.wire(order.phase()),("REVIEW".equals(order.phase()) || disputedPayment)
                            ? List.of(new CareerBoard.Choice("RECHECK","复核原物资和本人报酬")) : List.of()));
        }
        if (!cargo.containsKey(actor) || busy(actor)) return result;
        result.addAll(offers(actor).values().stream().map(Offer::card).toList());
        return result;
    }

    private boolean busy(String actor) {
        return unsettled.stream().map(orders::get).map(Order::read).anyMatch(o->actor.equals(o.player()));
    }

    private static String outcome(String state) {
        if (state==null) return "已交付";
        return switch(state) {
            case "REBEL_VICTORY" -> "原叛乱结果 · 叛军获胜";
            case "GOVERNMENT_VICTORY" -> "原叛乱结果 · 政府获胜";
            case "MUTUAL_ANNIHILATION" -> "原叛乱结果 · 双方覆灭";
            case "LIBERATED" -> "原叛乱结果 · 市场获解放";
            case "DECIVILIZED" -> "原叛乱结果 · 殖民地衰落";
            case "TIME_EXPIRED" -> "原叛乱结果 · 超时结束";
            default -> "原叛乱已结束";
        };
    }

    private record Offer(CareerBoard.Card card,List<Quote> choices) {}

    private Map<String,Offer> offers(String actor) {
        var result=new LinkedHashMap<String,Offer>();
        for (var item:sector.getIntelManager().getIntel(RebellionIntel.class)) {
            if (!(item instanceof RebellionIntel event)) continue;
            var m=market(event);
            if (!eligible(actor,event,m)) continue;
            for (boolean rebels:List.of(false,true)) {
                var person=contact(m,event,rebels);
                if (person==null) continue;
                String eventId=eventId(event);
                if (eventId.isBlank()) continue;
                var quotes=quotes(cargo.getOrDefault(actor,Map.of()),event,eventId,m,person,rebels);
                if (quotes.isEmpty()) continue;
                var choices=quotes.stream().map(q->new CareerBoard.Choice(q.choice(),
                        Global.getSettings().getCommoditySpec(q.material()).getName()+" × "+q.amount()+" · "+q.price()+" 信用点")).toList();
                String key=PREFIX+eventId+(rebels?".rebels":".government");
                String detail=m.getName()+" · "+(rebels?"叛军联络人":"当地政府");
                var card=CareerBoard.Card.of(key,10,"交付叛乱物资",detail,actor,m.getId(),"由本人交付",
                        CareerBoard.hash(json(quotes.stream().map(Quote::wire).toList())),choices);
                result.put(key,new Offer(card,quotes));
            }
        }
        return result;
    }

    private List<Quote> quotes(Map<String,Integer> holdings,RebellionIntel event,String eventId,MarketAPI m,PersonAPI person,boolean rebels) {
        var quotes=new ArrayList<Quote>();
        String receiver=rebels?event.getRebelFaction().getId():m.getFactionId();
        boolean compensated=!m.isPlayerOwned() && !m.getFaction().isPlayerFaction();
        for (String material:MATERIALS) for (int amount:quantities(holdings.getOrDefault(material,0))) {
            float price=compensated ? m.getDemandPrice(material,amount,true) : 0f;
            if (!Float.isFinite(price) || price<0 || price>100_000_000) continue;
            quotes.add(new Quote(eventId,m.getId(),m.getFactionId(),receiver,person.getId(),
                    governments.getOrDefault(eventId,0),rebels,material,amount,(int)price));
        }
        return quotes;
    }

    static List<Integer> quantities(int have) {
        var sizes=new ArrayList<Integer>();
        for (int q: List.of(20,100,500)) if (have>=q) sizes.add(q);
        if (have>=1 && have<500 && have!=20 && have!=100) sizes.add(have);
        return sizes;
    }

    String act(String actor,CareerBoard.Card card,String choice) {
        if (!actor.equals(card.owner())) return "原叛乱或个人交付状态已变化";
        if ("RECHECK".equals(choice) && card.id().startsWith(PREFIX+"receipt.")) return recheck(actor,card);
        if (busy(actor)) return "原叛乱或个人交付状态已变化";
        var current=offers(actor).get(card.id());
        if (current==null || !card.equals(current.card())) return "原叛乱联络人、港口或报价已变化";
        for (var quote:current.choices()) if (quote.choice().equals(choice)) {
            String id=UUID.randomUUID().toString();
            state(id,new Order(actor,quote.wire(),"PAY"),"PAY");
            return "已登记个人交付，正在核对货舱";
        }
        return "交付数量已变化";
    }

    private String recheck(String actor,CareerBoard.Card card) {
        String id=card.id().substring((PREFIX+"receipt.").length());
        if (!orders.containsKey(id) || !cards(actor).contains(card)) return "叛乱物资回执已变化";
        var order=Order.read(orders.get(id));
        if (!actor.equals(order.player())) return "叛乱物资回执已变化";
        var quote=Quote.read(order.quote());
        if ("APPLIED".equals(order.phase()) && quote.price()>0 && terms.containsKey(id)) {
            var payment=new CareerTransfers.Effect(id+".rebellion.credits",actor,"CREDITS","","",quote.price());
            return transfers.recheck(payment) ? "已提交本人报酬复核" : "报酬凭据已变化";
        }
        if (!"REVIEW".equals(order.phase())) return "叛乱物资回执已变化";
        var debit=new CareerTransfers.Effect(id+".rebellion.debit",actor,DEBIT,quote.material(),quote.wire(),-quote.amount());
        var refund=new CareerTransfers.Effect(id+".rebellion.refund",actor,"COMMODITY",quote.material(),"",quote.amount());
        String resume=reviewPhases.get(id);
        if (terms.containsKey(id)) resume="COMMIT";
        else if (transfers.isQueued(refund.id())) resume="REFUND";
        else if ("REVIEW".equals(transfers.status(debit.id())) && resume==null) resume="PAY";
        if (!Set.of("PAY","REFUND","COMMIT").contains(java.util.Objects.toString(resume,""))
                || "COMMIT".equals(resume) && !terms.containsKey(id)) return "缺少原叛乱交付结果，保留本人货舱回执";
        transfers.recheck(debit);
        transfers.recheck(refund);
        if ("COMMIT".equals(resume) && quote.price()>0)
            transfers.recheck(new CareerTransfers.Effect(id+".rebellion.credits",actor,"CREDITS","","",quote.price()));
        state(id,order,resume);
        return "已提交原叛乱交付复核";
    }

    void transferred(MarketAPI m,FactionAPI next,boolean capture) {
        for (var entry:references.entrySet()) {
            var event=entry.getValue();
            if (market(event)!=m || RESULT.get(event)!=null) continue;
            var rebels=event.getRebelFaction();
            // Nex settles liberation against the government before that final transfer.
            if (capture ? next.isAtWorst(rebels,RepLevel.WELCOMING) : next==rebels) continue;
            governments.merge(entry.getKey(),1,Integer::sum);
        }
    }

    void advance() {
        for (String id:List.copyOf(unsettled)) {
            var order=Order.read(orders.get(id));
            var quote=Quote.read(order.quote());
            try {
                settle(id,order,quote);
            } catch (RuntimeException ex) {
                state(id,order,"REVIEW");
                CoopLog.warn(getClass(),"Unconfirmed native rebellion delivery " + id,ex);
            }
        }
        for (var entry:List.copyOf(references.entrySet())) finishEvent(entry.getKey(),entry.getValue());
    }

    private void state(String id,Order order,String phase) {
        if ("REVIEW".equals(phase)) {
            var previous=Order.read(orders.get(id));
            if (!"REVIEW".equals(previous.phase())) reviewPhases.put(id,previous.phase());
        } else if (!UNSETTLED.contains(phase)) reviewPhases.remove(id);
        orders.put(id,order.wire(phase));
        if (UNSETTLED.contains(phase)) unsettled.add(id);
        else unsettled.remove(id);
    }

    private void settle(String id,Order order,Quote quote) {
        var event=references.get(quote.event());
        var m=event==null?null:market(event);
        String debit=id+".rebellion.debit";
        if ("COMMIT".equals(order.phase())) {
            if (terms.containsKey(id)) credit(id,order,quote);
            else state(id,order,"REVIEW");
            return;
        }
        if ("PAY".equals(order.phase()) && stillValid(order.player(),event,m,quote)) {
            transfers.queue(new CareerTransfers.Effect(debit,order.player(),DEBIT,quote.material(),quote.wire(),-quote.amount()));
            switch (transfers.status(debit)) {
                case "APPLIED" -> {
                    state(id,order,"COMMIT");
                    applyWorld(id,event,m,quote);
                    credit(id,order,quote);
                }
                case "REFUSED" -> state(id,order,"REFUNDED");
                case "REVIEW" -> state(id,order,"REVIEW");
                default -> { }
            }
            return;
        }
        state(id,order,"REFUND");
        if (!transfers.isQueued(debit) || "REFUSED".equals(transfers.status(debit))) {
            state(id,order,"REFUNDED");return;
        }
        if ("REVIEW".equals(transfers.status(debit))) {
            state(id,order,"REVIEW");return;
        }
        if (!"APPLIED".equals(transfers.status(debit))) return;
        var refund=new CareerTransfers.Effect(id+".rebellion.refund",order.player(),"COMMODITY",quote.material(),"",quote.amount());
        transfers.queue(refund);
        String status=transfers.status(refund.id());
        if ("APPLIED".equals(status)) state(id,order,"REFUNDED");
        else if (!"PENDING".equals(status)) state(id,order,"REVIEW");
    }

    private boolean stillValid(String actor,RebellionIntel event,MarketAPI m,Quote q) {
        if (!eligible(actor,event,m) || !q.market().equals(m.getId()) || !q.government().equals(m.getFactionId())
                || q.epoch()!=governments.getOrDefault(q.event(),0)) return false;
        var person=contact(m,event,q.rebels());
        String beneficiary=q.rebels()?event.getRebelFaction().getId():m.getFactionId();
        return person!=null && q.contact().equals(person.getId()) && beneficiary.equals(q.beneficiary());
    }

    private void applyWorld(String id,RebellionIntel event,MarketAPI m,Quote q) {
        var commodity=m.getCommodityData(q.material());
        if (commodity==null) throw new IllegalStateException("Native commodity data disappeared");
        commodity.addTradeModPlus("coop_rebellion_"+id,q.amount(),BaseSubmarketPlugin.TRADE_IMPACT_DAYS);
        sector.getEconomy().tripleStep();
        float base=q.amount()*materialValue(q.material());
        float trade=applyNativeTrade(event,base,q.rebels());
        terms.put(id,Float.toString(trade));
    }

    /** D changes physical strength and the original player's reputation counters in one method. */
    static float applyNativeTrade(RebellionIntel event,float points,boolean rebels) {
        var before=new float[TRADE.size()];
        for (int i=0;i<before.length;i++) before[i]=(float)TRADE.get(i).get(event);
        int side=rebels?0:1;
        try {
            event.modifyPointsFromTrade(points,rebels);
            return (float)TRADE.get(side).get(event)-before[side];
        } finally {
            for (int i=0;i<before.length;i++) TRADE.get(i).set(event,before[i]);
        }
    }

    private static float materialValue(String item) {
        return switch (item) {
            case Commodities.SUPPLIES -> RebellionIntel.VALUE_SUPPLIES;
            case Commodities.HAND_WEAPONS -> RebellionIntel.VALUE_WEAPONS;
            case Commodities.MARINES -> RebellionIntel.VALUE_MARINES;
            default -> throw new IllegalArgumentException("Unknown rebellion material");
        };
    }

    private void credit(String id,Order order,Quote quote) {
        if (quote.price()>0) transfers.queue(new CareerTransfers.Effect(id+".rebellion.credits",order.player(),"CREDITS","","",quote.price()));
        state(id,order,"APPLIED");
    }

    private void finishEvent(String id,RebellionIntel event) {
        var result=(RebellionResult)RESULT.get(event);
        if (result==null && !event.isEnded()) return;
        var participants=new LinkedHashMap<String,float[]>();
        for (var row:orders.entrySet()) {
            var order=Order.read(row.getValue());
            if (!"APPLIED".equals(order.phase())) continue;
            var q=Quote.read(order.quote());
            if (!q.event().equals(id) || !terms.containsKey(row.getKey())) continue;
            var points=participants.computeIfAbsent(order.player(),unused->new float[2]);
            float net=Float.parseFloat(terms.get(row.getKey()))*(q.rebels()?1f:-1f);
            points[0]+=net;
            if (q.epoch()==governments.getOrDefault(id,0)) points[1]-=net;
        }
        var market=market(event);
        if (result!=null && result!=RebellionResult.OTHER && market!=null) {
            for (var row:participants.entrySet()) {
                award(id,row.getKey(),event.getRebelFaction().getId(),market.getSize(),row.getValue()[0],0);
                award(id,row.getKey(),event.getGovtFaction().getId(),market.getSize(),row.getValue()[1],1);
            }
        }
        if (!participants.isEmpty()) outcomes.put(id,result==null?"ENDED":result.name());
        references.remove(id);
        governments.remove(id);
    }

    static float standingAmount(float points,int marketSize) {
        float delta=Math.min(RebellionIntel.MAX_REP,(float)Math.sqrt(Math.abs(points))*marketSize*.01f*RebellionIntel.REP_MULT);
        return points<0?-1.5f*delta:delta;
    }

    private void award(String event,String actor,String faction,int size,float net,int side) {
        float delta=standingAmount(net,size);
        if (delta==0f || Factions.PLAYER.equals(faction)) return;
        String id=CareerBoard.hash(json(List.of(event,actor,side)))+".rebellion.standing";
        transfers.queue(new CareerTransfers.Effect(id,actor,STANDING,faction,Float.toHexString(delta),1));
    }

    static boolean validDebit(String id,String item,String payload,int quantity) {
        if (quantity>=0 || quantity< -500 || !MATERIALS.contains(item) || !id.matches("[a-f0-9-]{36}\\.rebellion\\.debit")) return false;
        try {
            var q=Quote.read(payload);
            return q.event().matches("[a-f0-9-]{36}") && q.amount()==-quantity && item.equals(q.material())
                    && List.of(q.market(),q.government(),q.beneficiary(),q.contact()).stream().allMatch(s->!s.isBlank() && s.length()<=200)
                    && q.epoch()>=0 && q.price()>=0 && q.price()<=100_000_000;
        } catch (RuntimeException invalid) { return false; }
    }

    static boolean debitAllowed(CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        var s=Global.getSector();
        if (!NexInvasionReceipts.enabled(s) || fleet!=s.getPlayerFleet() || fleet.getBattle()!=null) return false;
        var q=Quote.read(effect.payload());
        var m=s.getEconomy().getMarket(q.market());
        var faction=s.getFaction(q.beneficiary());
        var local=CoopAcademyVipDelivery.localDock(s);
        if (local==null || !q.market().equals(local.market()) || m==null || !q.government().equals(m.getFactionId()) || faction==null)
            return false;
        if (q.rebels() && fleet.isTransponderOn() && m.getFaction().isHostileTo(Factions.PLAYER)) return false;
        return NexUtilsFaction.isPirateFaction(faction.getId()) || faction.isAtWorst(Factions.PLAYER,RepLevel.INHOSPITABLE);
    }

    static void updateMarineRecord(CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        if (Commodities.MARINES.equals(effect.item()) && effect.id().contains(".rebellion.")
                && (DEBIT.equals(effect.kind()) || effect.id().endsWith(".rebellion.refund"))) {
            var tracker=PlayerFleetPersonnelTracker.getInstance();
            if (tracker!=null && tracker.getMarineData()!=null)
                tracker.getMarineData().numMayHaveChanged(fleet.getCargo().getMarines(),true);
        }
    }

    static boolean validStanding(String id,String item,String payload,int quantity) {
        if (quantity!=1 || item.isBlank() || item.length()>100 || !id.matches("[a-f0-9-]{36}\\.rebellion\\.standing")) return false;
        try {
            float delta=Float.parseFloat(payload);
            return Float.isFinite(delta) && delta<=RebellionIntel.MAX_REP && delta>= -1.5f*RebellionIntel.MAX_REP && delta!=0;
        } catch (NumberFormatException invalid) { return false; }
    }

    static String applyStanding(CareerTransfers.Effect effect,String hash) {
        var s=Global.getSector();
        if (!NexInvasionReceipts.enabled(s)) return "WAIT";
        String aligned=PlayerFactionStore.getPlayerFactionId(),faction=effect.item();
        if (s.getFaction(faction)==null) return "WAIT";
        float delta=Float.parseFloat(effect.payload());
        if (!DiplomacyManager.haveRandomRelationships(aligned,faction))
            delta=NexUtilsReputation.getClampedRelationshipDelta(aligned,faction,delta);
        return CoopPersonalReputation.applyFaction(s,effect.player(),effect.id(),hash,faction,delta,null);
    }
}
