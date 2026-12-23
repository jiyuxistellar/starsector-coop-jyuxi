package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import com.fs.starfarer.api.impl.campaign.missions.hub.*;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

final class CareerContactProduction {
    private final SectorAPI sector;
    private final CareerOrders orders;
    private final CareerTransfers transfers;
    private final Map<String,BaseHubMission> held;
    private final Map<String,String> receipts;

    @SuppressWarnings("unchecked")
    CareerContactProduction(SectorAPI sector,CareerOrders orders,CareerTransfers transfers){
        this.sector=sector;this.orders=orders;this.transfers=transfers;
        held=(Map<String,BaseHubMission>)sector.getPersistentData().computeIfAbsent("coop.contactProduction.pins.v1",k->new LinkedHashMap<>());
        receipts=CareerBoard.table(sector.getPersistentData(),"contactProductionReceipts");
    }
    boolean reserved(Object mission){return held.containsValue(mission);}
    String reserve(String actor,String recipient,BaseHubMission mission,ContactProduction.Selection quote,String market) {
        return reserve(actor,recipient,mission,quote,market,null);
    }
    String reserve(String actor,String recipient,BaseHubMission mission,ContactProduction.Selection quote,String market,
                   CareerBarMarketOffers.Stock bar) {
        var hub=mission.getHub() instanceof BaseMissionHub h ? h : null;
        if(!(mission instanceof ContactProduction.Stock stock) || reserved(mission) || stock.escrow()!=null ||
                (bar==null ? hub==null || !hub.getOfferedMissions().contains(mission) : bar.mission()!=mission))
            return "原生生产订单已变化";
        var rep=CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        var plan=ContactProduction.verify(sector,stock,quote);
        if(plan==null || rep==null)return "原生目录、产能或报价已变化，请重新选择";
        if(!quote.equals(stock.selected()) || stock.output()==null)stock.build(plan,quote.personal());
        // Match every item and serialise the original ships before taking the offer off the contact page.
        if(!quote.equals(stock.selected()))return "原单产品与报价不符";
        String provisional=UUID.randomUUID().toString();
        var goods=ContactProduction.contents(provisional,recipient,market,stock.output(),quote);
        var order=orders.open(market,ContactProduction.BATCH,mission.getMissionId(),bar==null?"联系人定制生产":"酒馆定制生产",
                1,quote.price(),actor,Map.of(recipient,1),sector.getClock().getTimestamp());
        if (bar!=null) CareerBarMarketOffers.hold(sector,order.id(),bar);
        var lines=goods.stream().map(e->new CareerTransfers.Effect(order.id()+e.id().substring(provisional.length()),recipient,e.kind(),e.item(),e.payload(),e.quantity()).wire()).toList();
        receipts.put(order.id(),json(Map.of("state","HELD","quote",quote.wire(),"rep",rep,"lines",lines)));
        stock.escrow(order.id());
        held.put(order.id(),mission);
        if (bar==null) hub.getOfferedMissions().remove(mission);
        return "原生生产清单已保留，房间成员可在生涯事项中出资";
    }
    private Map<String,Object> receipt(String key){
        try{
            var r=CoopJson.parseObject(receipts.get(key));
            if(!Set.of("HELD","ACCEPTING","ACCEPTED").contains(r.get("state")) || !(r.get("lines") instanceof List<?> lines) || lines.isEmpty()
                    || ContactProduction.Selection.parse((String)r.get("quote"))==null || !(r.get("rep") instanceof String))return null;
            return r;
        }catch(RuntimeException invalid){return null;}
    }
    CareerOrders.Manifest purchase(CareerOrders.Order order) {
        var mission=held.get(order.id());var r=receipt(order.id());
        if(!(mission instanceof ContactProduction.Stock stock) || !order.id().equals(stock.escrow()) || r==null)
            throw new CareerOrders.UncertainPurchase(null);
        var bar=CareerBarMarketOffers.reserved(sector,order.id());
        var hub=mission.getHub() instanceof BaseMissionHub h ? h : null;
        if (bar==null && hub==null) throw new CareerOrders.UncertainPurchase(null);
        if("HELD".equals(r.get("state"))){
            var market=mission.getPerson()==null?null:mission.getPerson().getMarket();
            if(mission.isMissionCreationAborted() || market==null || !order.market().equals(market.getId()) || !market.isInEconomy()
                || (bar==null ? competes(hub,mission) : !CareerBarMarketOffers.stillOpen(bar,mission,market)))
                throw new IllegalStateException("offered production lost");
            var spec=ContactProduction.Selection.parse((String)r.get("quote"));
            if(spec.personal()){
                var e=new CareerTransfers.Effect(order.id()+".blueprints",order.creator(),ContactProduction.BLUEPRINTS,"",spec.wire(),1);
                transfers.queue(e);var status=transfers.status(e.id());
                if("PENDING".equals(status))throw new CareerOrders.PendingPurchase();
                if(!"APPLIED".equals(status))throw new IllegalStateException("personal blueprints unavailable");
            }
            r.put("state","ACCEPTING");receipts.put(order.id(),json(r));
        }
        // BaseHubMission.accept changes the stage before charging, registering Intel or starting scripts.
        // A saved intent with a null stage can therefore re-enter the exact pinned native offer.
        if("ACCEPTING".equals(r.get("state")) && mission.getCurrentStage()==null){
            try {
                if (bar!=null) mission.accept(null,null);
                else {
                    if (competes(hub,mission)) throw new CareerOrders.UncertainPurchase(null);
                    if (!hub.getOfferedMissions().contains(mission)) hub.getOfferedMissions().add(mission);
                    hub.accept(null,null,mission.getMissionId());
                }
            }
            catch(RuntimeException|LinkageError error){throw new CareerOrders.UncertainPurchase(error);}
        }
        if(mission.getCurrentStage()==null || bar==null && hub.getOfferedMissions().contains(mission))
            throw new CareerOrders.UncertainPurchase(null);
        try{
            if (bar!=null) CareerBarMarketOffers.finish(bar);
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),order.id(),order.creator(),(String)r.get("rep"),true);
            r.put("state","ACCEPTED");receipts.put(order.id(),json(r));
            return new CareerOrders.Manifest("",json(Map.of("lines",r.get("lines"))));
        }catch(RuntimeException|LinkageError error){throw new CareerOrders.UncertainPurchase(error);}
    }
    private static boolean competes(BaseMissionHub hub, BaseHubMission mission) {
        return hub.getOfferedMissions().stream().anyMatch(other->other!=mission && mission.getMissionId().equals(other.getMissionId()));
    }
    boolean delivered(String id){
        var m=held.get(id);return m!=null && m.getCurrentStage()==CustomProductionContract.Stage.DELIVERED && m.getResult()!=null && m.getResult().success;
    }
    boolean failed(String id){
        var m=held.get(id);return m!=null && m.getCurrentStage()==CustomProductionContract.Stage.FAILED && m.getResult()!=null && !m.getResult().success;
    }
    void advance(){
        for(String id:List.copyOf(held.keySet())){
            var order=orders.get(id);if(order==null)continue;
            var bar=CareerBarMarketOffers.reserved(sector,id);
            var m=held.get(id);
            if (bar!=null && order.canFund()) {
                var market=m.getPerson()==null?null:m.getPerson().getMarket();
                if (market==null || !market.isInEconomy() || !CareerBarMarketOffers.stillOpen(bar,m,market)) {
                    var row=receipt(id);
                    if (row!=null && "HELD".equals(row.get("state"))) orders.cancel(order,order.creator());
                }
            }
            if(order.state().equals("已退款")){
                var row=receipt(id);
                if(row==null || !"HELD".equals(row.get("state")) || m.getCurrentStage()!=null)continue;
                // Native abort releases this exact person's mission ref and any stock triggers.
                m.abort();
            }else if(!Set.of("已交付","原生生产失败").contains(order.state()))continue;
            CareerBarMarketOffers.release(sector,id);
            held.remove(id);receipts.remove(id);
        }
    }
}
