package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_ReinforceDefenses;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.econ.ReinforcedDefenses;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** Deploy the D-version defense package using the paying fleet's own cargo and wallet. */
final class NexDefenseReinforcement {
    static final String PREFIX=NexMissionWork.PREFIX+"reinforcement.";
    static final String KIND="NEX_REINFORCEMENT_PAYMENT";
    private static final String CONDITION="nex_reinforced_defenses";
    private static final String MONEY="credits";
    private static final NativePrice PRICES=new NativePrice();
    private static final java.lang.invoke.VarHandle REMAINING=NexMissionSite.field(ReinforcedDefenses.class,"timeRemaining",float.class);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> docked;
    private final Map<String,String> orders, deployments;
    private final Map<String,MarketAPI> originalMarkets;
    private static final String APPLIED="$coop_reinforcement_order";

    private record Charter(String market,String faction,int size){
        String encode(){return json(List.of(market,faction,size));}
        static Charter decode(String raw){
            var row=(List<?>)CoopJson.parse(raw);
            if (row.size()!=3 || !(row.get(0) instanceof String market) || market.isBlank() || market.length()>180
                    || !(row.get(1) instanceof String faction) || faction.isBlank() || faction.length()>180
                    || !(row.get(2) instanceof Number size) || size.longValue()<1 || size.longValue()>12)
                throw new IllegalArgumentException("Invalid reinforcement quote");
            return new Charter(market,faction,size.intValue());
        }
    }
    private record Order(String id,String actor,Charter quote,Map<String,Integer> costs,String state) {
        Order at(String next){return new Order(id,actor,quote,costs,next);}
        String wire(){return json(List.of(id,actor,quote.encode(),costs,state));}
        static Order parse(String raw){
            var row=(List<?>)CoopJson.parse(raw);
            var costs=new TreeMap<String,Integer>();
            coop.compat.CoopNexCommandLedger.map(row.get(3)).forEach((key,value) -> costs.put(key,((Number)value).intValue()));
            return new Order((String)row.get(0),(String)row.get(1),Charter.decode((String)row.get(2)),costs,(String)row.get(4));
        }
        CareerTransfers.Effect debit(String item,int amount) {
            return new CareerTransfers.Effect(id+".reinforce."+item,actor,KIND,item,quote.encode(),-amount);
        }
    }
    @SuppressWarnings("unchecked")
    NexDefenseReinforcement(SectorAPI sector,String host,CareerTransfers transfers,BiPredicate<String,String> docked){
        this.sector=sector;this.host=host;this.transfers=transfers;this.docked=docked;
        orders=CareerBoard.table(sector.getPersistentData(),"nexColonyReinforcement");
        deployments=CareerBoard.table(sector.getPersistentData(),"nexColonyReinforcementDeployment");
        originalMarkets=(Map<String,MarketAPI>)sector.getPersistentData().computeIfAbsent(
                "coop.career.nexColonyReinforcementMarkets.v1",key -> new java.util.LinkedHashMap<>());
    }
    private static Charter quote(MarketAPI market) {
        return new Charter(market.getId(),market.getFactionId(),market.getSize());
    }
    private static boolean matches(Charter terms,MarketAPI market) {
        return terms.equals(quote(market));
    }
    private boolean original(Order order,MarketAPI market) {
        return NexMissionSite.current(market,sector) && originalMarkets.getOrDefault(order.id(),market)==market
                && matches(order.quote(),market);
    }
    private boolean at(String actor,MarketAPI market){
        var fleet=host.equals(actor)?sector.getPlayerFleet():CoopGuestMirrorHandle.current(actor);
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle()==null && !fleet.isInHyperspaceTransition()
                && docked.test(actor,market.getId()) && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }
    List<CareerBoard.Card> cards(String actor){
        if (sector.getEconomy()==null) return List.of();
        var result=new ArrayList<CareerBoard.Card>();
        for (var entry:orders.entrySet()) {
            var order=Order.parse(entry.getValue());
            if (!actor.equals(order.actor())) continue;
            var choices=switch (order.state()) {
                case "REVIEW" -> List.of(new CareerBoard.Choice("RECHECK","核对原市场、部署与本人费用"));
                case "PAY" -> List.of(new CareerBoard.Choice("CANCEL","撤销尚未部署的防御增援"));
                default -> List.<CareerBoard.Choice>of();
            };
            String status=switch (order.state()) {
                case "REVIEW" -> "待核对";
                case "REFUND" -> "核对本人退款";
                case "DEPLOYING" -> "核对原市场的防御部署";
                default -> "核对本人的防御物资";
            };
            result.add(CareerBoard.Card.of(PREFIX+"receipt."+order.id(),8,"市场防御增援回执",entry.getKey(),actor,entry.getKey(),
                    status,order.wire(),choices));
        }
        for (var market:sector.getEconomy().getMarketsCopy()) {
            if (!market.isInEconomy() || market.isHidden() || market.getSize()<1 || market.getSize()>12 || !at(actor,market)) continue;
            if (orders.containsKey(market.getId())) continue;
            var costs=costs(market);
            String detail=market.getName()+" · "+costs.getOrDefault(MONEY,0)+" 信用点";
            for (String item:Nex_ReinforceDefenses.COMMODITIES) {
                var commodity=sector.getEconomy().getCommoditySpec(item);
                detail+=" · "+(commodity==null?item:commodity.getName())+" × "+costs.getOrDefault(item,0);
            }
            result.add(CareerBoard.Card.of(PREFIX+CareerBoard.hash(market.getId()),8,"增援地面防御",detail,actor,market.getId(),
                    "可部署",quote(market).encode(),List.of(new CareerBoard.Choice("DEPLOY","以本人舰队的物资部署增援"))));
        }
        return result;
    }
    static Map<String,Integer> costs(MarketAPI market){return PRICES.schedule(market);}
    private static final class NativePrice extends Nex_ReinforceDefenses {
        Map<String,Integer> schedule(MarketAPI market){
            var debit=new TreeMap<String,Integer>();
            for (String item:COMMODITIES) {
                int amount=getNeededCommodityAmount(market,item);
                if (amount>0) debit.put(item,amount);
            }
            int amount=getNeededCredits(market);
            if (amount>0) debit.put(MONEY,amount);
            return debit;
        }
    }
    String choose(String actor,CareerBoard.Card card,String option){
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(choice -> option.equals(choice.id())))
            return "增援的停靠地点或需求已变化";
        if ("RECHECK".equals(option)) return recheck(actor,card.target());
        if ("CANCEL".equals(option)) {
            var order=Order.parse(orders.get(card.target()));
            orders.put(card.target(),order.at("REFUND").wire());
            return "已登记撤销，等待本人原付款结算";
        }
        var market=sector.getEconomy().getMarket(card.target());
        var order=new Order(UUID.randomUUID().toString(),actor,quote(market),costs(market),"PAY");
        if (orders.putIfAbsent(market.getId(),order.wire())!=null) return "该市场正在处理另一份增援";
        originalMarkets.put(order.id(),market);
        return "已登记增援，等待本人货舱和款项回执";
    }
    private void clear(Order order) {
        orders.remove(order.quote().market());
        deployments.remove(order.id());
        originalMarkets.remove(order.id());
    }
    private String recheck(String actor,String marketId) {
        var order=Order.parse(orders.get(marketId));
        if (!actor.equals(order.actor()) || !"REVIEW".equals(order.state())) return "增援回执已变化";
        var market=sector.getEconomy().getMarket(marketId);
        if (original(order,market) && order.id().equals(market.getMemoryWithoutUpdate().getString(APPLIED))) {
            clear(order);return "原防御增援已核实";
        }
        var effects=order.costs().entrySet().stream().map(e->order.debit(e.getKey(),e.getValue())).toList();
        boolean returning=effects.stream().anyMatch(effect->transfers.isQueued(reversal(effect).id()));
        boolean disputed=effects.stream().anyMatch(effect->"REVIEW".equals(transfers.status(effect.id())));
        if (deployments.containsKey(order.id())) orders.put(marketId,order.at("DEPLOYING").wire());
        else if (returning || disputed) orders.put(marketId,order.at(returning?"REFUND":"PAY").wire());
        else return "原防御部署的生效凭据暂不完整";
        for (var effect:effects) {
            transfers.recheck(effect);
            transfers.recheck(reversal(effect));
        }
        return "已提交原防御增援回执复核";
    }

    private static CareerTransfers.Effect reversal(CareerTransfers.Effect effect) {
        return new CareerTransfers.Effect(effect.id()+".refund",effect.player(),MONEY.equals(effect.item())?"CREDITS":"COMMODITY",
                MONEY.equals(effect.item())?"":effect.item(),"",-effect.quantity());
    }

    void advance(){
        if (sector.getEconomy()==null) return;
        for (var marketId:List.copyOf(orders.keySet())) {
            var order=Order.parse(orders.get(marketId));
            if (order.state().equals("REVIEW")) continue;
            var market=sector.getEconomy().getMarket(marketId);
            boolean original=original(order,market);
            if ("DEPLOYING".equals(order.state())) {
                finishDeployment(marketId,order,original?market:null);
                continue;
            }
            var debits=order.costs().entrySet().stream().map(entry -> order.debit(entry.getKey(),entry.getValue())).toList();
            if (order.state().equals("PAY") && original) debits.forEach(transfers::queue);
            boolean refund=order.state().equals("REFUND") || !original || debits.stream().anyMatch(e -> "REFUSED".equals(transfers.status(e.id())));
            if (refund && !order.state().equals("REFUND")) orders.put(marketId,order.at("REFUND").wire());
            if (debits.stream().anyMatch(e -> transfers.isQueued(e.id()) && "PENDING".equals(transfers.status(e.id())))) continue;
            if (debits.stream().anyMatch(e -> "REVIEW".equals(transfers.status(e.id())))) {
                orders.put(marketId,order.at("REVIEW").wire());
                continue;
            }
            if (refund) {
                var refunds=debits.stream().filter(e -> "APPLIED".equals(transfers.status(e.id())))
                        .map(NexDefenseReinforcement::reversal).toList();
                refunds.forEach(transfers::queue);
                if (refunds.stream().allMatch(e -> "APPLIED".equals(transfers.status(e.id())))) clear(order);
                else if (refunds.stream().anyMatch(e->List.of("REVIEW","REFUSED").contains(transfers.status(e.id()))))
                    orders.put(marketId,order.at("REVIEW").wire());
                continue;
            }
            var prior=market.getCondition(CONDITION);
            if (prior!=null && !(prior.getPlugin() instanceof ReinforcedDefenses)) {
                orders.put(marketId,order.at("REFUND").wire());
                continue;
            }
            try {
                float before=prior==null?0f:remaining((ReinforcedDefenses)prior.getPlugin());
                long at=sector.getClock()==null?0:sector.getClock().getTimestamp();
                deployments.put(order.id(),json(List.of(Float.toHexString(before),at)));
                orders.put(marketId,order.at("DEPLOYING").wire());
                finishDeployment(marketId,order,market);
            } catch (RuntimeException ex) {
                orders.put(marketId,order.at("REVIEW").wire());
                coop.util.CoopLog.warn(getClass(),"Native defense deployment needs readback "+order.id(),ex);
            }
        }
    }

    private void finishDeployment(String marketId,Order order,MarketAPI market) {
        try {
            var plan=(List<?>)CoopJson.parse(deployments.get(order.id()));
            if (market==null || plan==null) throw new IllegalStateException("Original reinforcement site missing");
            float before=Float.parseFloat((String)plan.get(0));
            long at=((Number)plan.get(1)).longValue();
            float elapsed=sector.getClock()==null?0:sector.getClock().getElapsedDaysSince(at);
            float planned=before+ReinforcedDefenses.BASE_TIME-elapsed;
            if (!Float.isFinite(planned) || !Float.isFinite(elapsed) || elapsed<0 || planned<=0)
                throw new IllegalStateException("Invalid reinforcement duration");
            var prior=market.getCondition(CONDITION);
            boolean installed=prior==null && before==0;
            if (installed) {
                market.addCondition(CONDITION);
                prior=market.getCondition(CONDITION);
            }
            if (prior==null || !(prior.getPlugin() instanceof ReinforcedDefenses defense))
                throw new IllegalStateException("Native defense condition missing");
            float actual=remaining(defense);
            if (installed && elapsed>0 && Math.abs(actual-ReinforcedDefenses.BASE_TIME)<.002f) defense.extend(-elapsed);
            else if (actual<planned-.002f && Math.abs(actual-(before-elapsed))<.002f) defense.extend(ReinforcedDefenses.BASE_TIME);
            if (!(Math.abs(remaining(defense)-planned)<.002f)) throw new IllegalStateException("Native defense duration disagrees");
            market.getMemoryWithoutUpdate().set(APPLIED,order.id());
            clear(order);
        } catch (RuntimeException ex) {
            orders.put(marketId,order.at("REVIEW").wire());
            coop.util.CoopLog.warn(getClass(),"Native defense deployment needs readback "+order.id(),ex);
        }
    }

    private static float remaining(ReinforcedDefenses defense) { return (float) REMAINING.get(defense); }

    static boolean valid(String id,String item,String payload,int quantity){
        if (!(MONEY.equals(item) || Nex_ReinforceDefenses.COMMODITIES.contains(item)) || quantity>=0 || quantity< -2000000
                || !id.matches("[a-f0-9-]{36}\\.reinforce\\."+item)) return false;
        try { Charter.decode(payload);return true; }
        catch (RuntimeException invalid) { return false; }
    }
    static String apply(CareerTransfers book,CareerTransfers.Effect e,CampaignFleetAPI fleet){
        var sector=Global.getSector();
        if (sector==null || fleet==null || sector.getPlayerFleet()!=fleet || sector.getEconomy()==null || fleet.getBattle()!=null) return "WAIT";
        boolean cash=MONEY.equals(e.item());
        var delta=new CareerTransfers.Effect(e.id()+".local",e.player(),cash?"CREDITS":"COMMODITY",cash?"":e.item(),"",e.quantity());
        if (!book.hasLocalReceipt(delta.id())) {
            var charter=Charter.decode(e.payload());
            var local=CoopAcademyVipDelivery.localDock(sector);
            var market=sector.getEconomy().getMarket(charter.market());
            if (local==null || !charter.market().equals(local.market()) || !NexMissionSite.current(market,sector)
                    || !matches(charter,market) || !NativeCareerMissions.near(fleet,market.getPrimaryEntity())) return "REFUSED";
            if (-e.quantity()!=costs(market).getOrDefault(e.item(),0)) return "REFUSED";
        }
        return book.apply(e.player(),delta,fleet);
    }
}
