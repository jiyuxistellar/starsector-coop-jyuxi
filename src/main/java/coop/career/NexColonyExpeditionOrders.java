package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsFactionRuler;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;
import exerelin.campaign.ColonyManager;
import exerelin.campaign.intel.colony.ColonyAvertInteractionDialogPlugin;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel.ColonyOutcome;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** A player can avert an announced NPC colony expedition using their own wallet or standing. */
final class NexColonyExpeditionOrders {
    static final String PREFIX=NexMissionWork.PREFIX+"colonyExpedition.";
    static final String FAVOR="NEX_COLONY_EXPEDITION_FAVOR";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> orders;
    private final Map<String,ColonyExpeditionIntel> references;
    private final Set<String> detachedRefunds=new java.util.LinkedHashSet<>();

    private record Quote(String route,String planet,String market,String sponsor,int price) {
        String wire() { return json(List.of(route,planet,market,sponsor,price)); }
    }

    private record Order(String id,String player,String quote,String route,String sponsor,int price,String option,String phase) {
        Order at(String state) { return new Order(id,player,quote,route,sponsor,price,option,state); }
        String wire() { return json(List.of(id,player,quote,route,sponsor,price,option,phase)); }
        static Order read(String text) {
            if (text==null) return null;
            var list=(List<?>)CoopJson.parse(text);
            return new Order((String)list.get(0),(String)list.get(1),(String)list.get(2),(String)list.get(3),
                    (String)list.get(4),((Number)list.get(5)).intValue(),(String)list.get(6),(String)list.get(7));
        }
        CareerTransfers.Effect payment(boolean refund) {
            String suffix=refund?".refund":".pay";
            int sign=refund?1:-1;
            return "FAVOR".equals(option)
                    ? new CareerTransfers.Effect("colonyExpedition."+id+suffix,player,FAVOR,sponsor,"",sign)
                    : new CareerTransfers.Effect("colonyExpedition."+id+suffix,player,"CREDITS","","",sign*price);
        }
    }

    @SuppressWarnings("unchecked")
    NexColonyExpeditionOrders(SectorAPI sector,CareerTransfers transfers) {
        this.sector=sector;this.transfers=transfers;
        var saved=sector.getPersistentData();
        orders=CareerBoard.table(saved,"nexColonyExpeditionOrders");
        references=(Map<String,ColonyExpeditionIntel>)saved.computeIfAbsent("coop.nex.colonyExpeditionRefs.v1",key->new LinkedHashMap<>());
        orders.forEach((key,raw)->{if ("REFUND".equals(Order.read(raw).phase()) && !references.containsKey(key)) detachedRefunds.add(key);});
    }

    private Quote quote(ColonyExpeditionIntel intel) {
        if (intel==null || intel.getClass()!=ColonyExpeditionIntel.class || intel.isHidden() || intel.isPlayerSpawned()
                || intel.isEnding() || intel.isEnded() || intel.isFailed() || intel.getOutcome()!=null || intel.getColonyOutcome()!=null
                || intel.getCurrentStage()!=0 || intel.getOrganizeStage()==null
                || intel.getOrganizeStage().getStatus()!=RaidStageStatus.ONGOING || !sector.getIntelManager().hasIntel(intel)
                || intel.getFaction()==null || Nex_IsFactionRuler.isRuler(intel.getFaction()) || ColonyManager.getManager()==null)
            return null;
        var planet=intel.getTargetPlanet();
        if (planet==null) return null;
        var port=intel.getTarget();
        if (port==null || !planet.isAlive() || !port.isPlanetConditionMarketOnly()
                || port.isInEconomy() || planet.getMarket()!=port || planet.getContainingLocation()==null
                || planet.getContainingLocation().getEntityById(planet.getId())!=planet) return null;
        int price=new NativePrice(intel).price();
        if (price<1 || price>100_000_000) return null;
        return new Quote(intel.getRouteSourceId(),planet.getId(),port.getId(),intel.getFaction().getId(),price);
    }

    List<CareerBoard.Card> cards(String actor) {
        var result=new ArrayList<CareerBoard.Card>();
        for (var value:sector.getIntelManager().getIntel(ColonyExpeditionIntel.class)) {
            if (!(value instanceof ColonyExpeditionIntel intel)) continue;
            var quote=quote(intel);
            if (quote==null) continue;
            String key=CareerBoard.hash(quote.route());
            var order=Order.read(orders.get(key));
            if (order!=null && !order.player().equals(actor)) continue;
            if (order==null || "PAY".equals(order.phase())) result.add(offer(actor,intel,quote,order==null));
        }
        for (var entry:orders.entrySet()) {
            var order=Order.read(entry.getValue());
            if (!order.player().equals(actor) || "PAY".equals(order.phase())) continue;
            String label=switch(order.phase()) {
                case "DONE" -> "已阻止原远征";
                case "REFUND" -> "原远征已失效，等待费用退回";
                default -> "原生决定或费用待核对";
            };
            result.add(CareerBoard.Card.of(PREFIX+entry.getKey(),10,"殖民远征回执",order.sponsor(),actor,"",label,order.wire(),"REVIEW".equals(order.phase())
                    ? List.of(new CareerBoard.Choice("RECHECK","核对原航线和本人费用")) : List.of()));
        }
        return result;
    }

    private static CareerBoard.Card offer(String actor,ColonyExpeditionIntel intel,Quote quote,boolean available) {
        var choices=available ? List.of(new CareerBoard.Choice("CREDITS","支付 "+quote.price()+" 信用点阻止远征"),
                new CareerBoard.Choice("FAVOR","动用本人关系阻止远征，消耗 "+Math.round(favorCost()*100f)+" 点声望"))
                : List.<CareerBoard.Choice>of();
        return CareerBoard.Card.of(PREFIX+CareerBoard.hash(quote.route()),10,"殖民远征 · "+intel.getTarget().getName(),
                intel.getFaction().getDisplayName(),actor,quote.planet(),available?"远征集结中":"等候本人费用回执",quote.wire(),choices);
    }

    String act(String actor,CareerBoard.Card card,String action) {
        if ("RECHECK".equals(action) && card.id().startsWith(PREFIX)) return recheck(actor,card);
        if (!actor.equals(card.owner()) || !Set.of("CREDITS","FAVOR").contains(action)
                || card.choices().stream().noneMatch(ch->action.equals(ch.id())) || !card.id().startsWith(PREFIX))
            return "远征或原生报价已变化";
        String key=card.id().substring(PREFIX.length());
        for (var value:sector.getIntelManager().getIntel(ColonyExpeditionIntel.class)) {
            if (!(value instanceof ColonyExpeditionIntel intel)) continue;
            var terms=quote(intel);
            if (terms==null || !card.equals(offer(actor,intel,terms,true))) continue;
            var order=new Order(UUID.randomUUID().toString(),actor,terms.wire(),terms.route(),terms.sponsor(),terms.price(),action,"PAY");
            if (orders.putIfAbsent(key,order.wire())!=null) break;
            references.put(key,intel);
            return "已登记个人决定，等待本人费用回执";
        }
        return "原远征已由其他玩家处理";
    }

    private String recheck(String actor,CareerBoard.Card card) {
        String key=card.id().substring(PREFIX.length());
        var row=Order.read(orders.get(key));
        if (row==null || !actor.equals(row.player()) || !"REVIEW".equals(row.phase()) || !cards(actor).contains(card))
            return "远征回执已变化";
        var paid=row.payment(false);
        var credit=row.payment(true);
        var original=references.get(key);
        String phase;
        if (transfers.isQueued(credit.id())) phase="REFUND";
        else if (original==null || !row.route().equals(original.getRouteSourceId())) return "缺少原远征航线凭据";
        else if (ColonyOutcome.AVERTED.equals(original.getColonyOutcome())) phase="AVERTING";
        else {
            var current=quote(original);
            phase=current!=null && row.quote().equals(current.wire())?"PAY":"REFUND";
        }
        transfers.recheck(paid);
        transfers.recheck(credit);
        orders.put(key,row.at(phase).wire());
        if (original==null) detachedRefunds.add(key);
        return "已按原远征和本人费用复核";
    }

    void advance() {
        for (String key:List.copyOf(detachedRefunds)) {
            var row=Order.read(orders.get(key));
            if (row==null || !"REFUND".equals(row.phase())) detachedRefunds.remove(key);
            else refund(key,row,row.payment(false));
        }
        for (var entry:List.copyOf(references.entrySet())) {
            String key=entry.getKey();var intel=entry.getValue();var order=Order.read(orders.get(key));
            if (order==null || "DONE".equals(order.phase())) { references.remove(key);continue; }
            var payment=order.payment(false);
            var quote=quote(intel);
            if ("PAY".equals(order.phase()) && (quote==null || !order.quote().equals(quote.wire()))) {
                order=order.at("REFUND");orders.put(key,order.wire());
            }
            if ("PAY".equals(order.phase())) {
                transfers.queue(payment);
                String status=transfers.status(payment.id());
                if ("REFUSED".equals(status)) { references.remove(key);orders.remove(key);continue; }
                if ("REVIEW".equals(status)) { orders.put(key,order.at("REVIEW").wire());continue; }
                if (!"APPLIED".equals(status)) continue;
                // The stock setter does not trigger callbacks. Persist this transition before ending the event.
                intel.setColonyOutcome(ColonyOutcome.AVERTED);
                order=order.at("AVERTING");orders.put(key,order.wire());
            }
            if ("AVERTING".equals(order.phase())) {
                if ("PENDING".equals(transfers.status(payment.id()))) continue;
                if (!order.route().equals(intel.getRouteSourceId()) || intel.getColonyOutcome()!=ColonyOutcome.AVERTED
                        || !"APPLIED".equals(transfers.status(payment.id()))) {
                    orders.put(key,order.at("REVIEW").wire());continue;
                }
                if (!intel.isEnding() && !intel.isEnded()) {
                    intel.getOrganizeStage().abort();
                    intel.forceFail(false);
                    intel.sendUpdateIfPlayerHasIntel(ColonyExpeditionIntel.OUTCOME_UPDATE,false);
                }
                orders.put(key,order.at("DONE").wire());references.remove(key);
                continue;
            }
            if ("REFUND".equals(order.phase())) refund(key,order,payment);
        }
    }

    private void refund(String key,Order order,CareerTransfers.Effect payment) {
        if (!transfers.isQueued(payment.id()) || "REFUSED".equals(transfers.status(payment.id()))) {
            orders.remove(key);references.remove(key);return;
        }
        if ("APPLIED".equals(transfers.status(payment.id()))) {
            var undo=order.payment(true);
            transfers.queue(undo);
            if ("APPLIED".equals(transfers.status(undo.id()))) { orders.remove(key);references.remove(key); }
            else if (!"PENDING".equals(transfers.status(undo.id()))) orders.put(key,order.at("REVIEW").wire());
        } else if ("REVIEW".equals(transfers.status(payment.id()))) orders.put(key,order.at("REVIEW").wire());
    }

    private static float favorCost() { return ColonyAvertInteractionDialogPlugin.REP_COST; }

    static boolean validFavor(String id,String faction,String payload,int amount) {
        return !faction.isBlank() && faction.length()<=100 && payload.isEmpty()
                && (amount==-1 && id.matches("colonyExpedition\\.[a-f0-9-]{36}\\.pay")
                || amount==1 && id.matches("colonyExpedition\\.[a-f0-9-]{36}\\.refund"));
    }

    static String applyFavor(CareerTransfers.Effect effect,String proof) {
        var sector=Global.getSector();
        if (sector==null) return "WAIT";
        return effect.quantity()==-1
                ? CoopPersonalReputation.spendFactionFavor(sector,effect.player(),effect.id(),proof,effect.item(),favorCost(),
                ColonyAvertInteractionDialogPlugin.MIN_REP)
                : CoopPersonalReputation.applyFaction(sector,effect.player(),effect.id(),proof,effect.item(),favorCost(),null);
    }

    private static final class NativePrice extends ColonyAvertInteractionDialogPlugin {
        NativePrice(ColonyExpeditionIntel intel) { super(intel,null); }
        int price() { return computeBribeAmount(); }
    }
}
