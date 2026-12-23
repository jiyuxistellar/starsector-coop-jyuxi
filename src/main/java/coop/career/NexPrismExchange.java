package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_BlueprintSwap;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_BlueprintSwap.PurchaseInfo;
import coop.net.CoopJson;
import java.util.*;
import java.util.function.Function;
import static coop.compat.CoopNexCommandLedger.json;

/** Each native stock entry can be sold once during its stock period. Swap points stay with the buyer. */
final class NexPrismExchange {
    static final String PREFIX=NexMissionWork.PREFIX+"prism.", EFFECT="NEX_PRISM_EXCHANGE";
    record Counter(MarketAPI market) {}
    private final SectorAPI sector;
    private final Function<String,MarketAPI> visit;
    private final CareerTransfers transfers;
    private final Map<String,String> journal;
    private final Map<String,PurchaseInfo> held;
    @SuppressWarnings("unchecked")
    NexPrismExchange(SectorAPI sector,Function<String,MarketAPI> visit,CareerTransfers transfers) {
        this.sector=sector;this.visit=visit;this.transfers=transfers;
        journal=CareerBoard.table(sector.getPersistentData(),"prismOrders");
        held=(Map<String,PurchaseInfo>)sector.getPersistentData().computeIfAbsent("coop.career.prismStockReservations.v1",unused->new HashMap<>());
    }
    static boolean desk(String option,SectorEntityToken site) {
        return ("nex_blueprintSwapBuy".equals(option) || "nex_blueprintSwapConfirmPurchase".equals(option))
                && site!=null && Nex_BlueprintSwap.hasPrism(site.getMarket()) && NexColonyAdministration.official(site.getActivePerson(),site.getMarket());
    }
    boolean reserved(Object value) {
        if(!(value instanceof Counter c) || c.market()==null)return false;
        for(String id:held.keySet())if(c.market().getId().equals(CoopJson.parseObject(journal.get(id)).get("market")))return true;
        return false;
    }
    private static String terms(PurchaseInfo offer) {
        if(offer==null || offer.getItemId()==null || offer.id==null || offer.id.isBlank() || offer.id.length()>160
                || !Float.isFinite(offer.cost) || offer.cost<=0 || offer.cost>100000000 || offer.name==null || offer.name.length()>300)return null;
        return json(List.of(offer.getItemId(),offer.id,Float.toString(offer.cost)));
    }
    private static List<PurchaseInfo> stock(MarketAPI market){return Nex_BlueprintSwap.getBlueprintStock(market.getMemoryWithoutUpdate());}
    private Map<String,PurchaseInfo> offers(MarketAPI market) {
        if(!Nex_BlueprintSwap.hasPrism(market))return Map.of();
        var offers=new LinkedHashMap<String,PurchaseInfo>();var duplicate=new HashSet<String>();
        for(var entry:stock(market)) {
            String terms=terms(entry);if(terms==null || held.containsValue(entry))continue;
            String key=PREFIX+CareerBoard.hash(market.getId()+terms);
            if(offers.putIfAbsent(key,entry)!=null)duplicate.add(key);
        }
        duplicate.forEach(offers::remove);return offers;
    }
    List<CareerBoard.Card> cards(String actor) {
        var market=visit.apply(actor);
        if(market==null)return List.of();
        var cards=new ArrayList<CareerBoard.Card>();
        offers(market).forEach((key,e)->cards.add(CareerBoard.Card.of(key,6,"棱镜蓝图 · "+e.name,market.getName()+" · "+e.cost+" 蓝图点",
                actor,market.getId(),"在售",terms(e),List.of(new CareerBoard.Choice("BUY","使用本人蓝图点购买")))));
        return cards;
    }
    String purchase(String actor,CareerBoard.Card card,String choice) {
        if(!"BUY".equals(choice) || !actor.equals(card.owner()) || !cards(actor).contains(card) || held.size()>=64)return "蓝图报价或停靠地点已变化";
        var m=visit.apply(actor);var entry=offers(m).get(card.id());if(entry==null)return "该蓝图已被其他玩家预订";
        String id=UUID.randomUUID().toString();held.put(id,entry);
        journal.put(id,json(Map.of("actor",actor,"market",m.getId(),"terms",terms(entry),"phase","PAY")));
        return "已预订这份蓝图，等待本人点数扣款";
    }
    private void phase(String id,Map<String,Object> r,String state){r.put("phase",state);journal.put(id,json(r));}
    private void finish(String id){held.remove(id);journal.remove(id);}
    void advance() {
        for(String id:List.copyOf(held.keySet())) {
            var r=CoopJson.parseObject(journal.get(id));var entry=held.get(id);
            String actor=(String)r.get("actor"),desc=(String)r.get("terms"),step=(String)r.get("phase");
            var m=sector.getEconomy().getMarket((String)r.get("market"));
            var memory=m==null?null:m.getMemoryWithoutUpdate();
            boolean usable=m!=null && m.isInEconomy() && Nex_BlueprintSwap.hasPrism(m) && memory.contains(Nex_BlueprintSwap.STOCK_ARRAY_KEY);
            boolean present=usable && stock(m).contains(entry) && desc.equals(terms(entry));
            var pay=effect(id,actor,"pay",desc);
            if(step.equals("PAY")) {
                if(!present || visit.apply(actor)!=m){phase(id,r,"REFUND");step="REFUND";}
                else {
                    transfers.queue(pay);String result=transfers.status(pay.id());
                    if(result.equals("REFUSED")){finish(id);continue;}
                    if(!result.equals("APPLIED"))continue;
                    phase(id,r,"COMMIT");step="COMMIT";
                }
            }
            if(step.equals("COMMIT")) {
                // A save captures the native stock and this journal on the same campaign thread.
                if(present) {
                    var inventory=new ArrayList<>(stock(m));inventory.remove(entry);
                    Nex_BlueprintSwap.setBlueprintStock(memory,inventory,false);
                }
                phase(id,r,"DELIVER");step="DELIVER";
            }
            if(step.equals("DELIVER")) {
                var book=effect(id,actor,"book",desc);
                transfers.queue(book);if(transfers.status(book.id()).equals("APPLIED"))finish(id);
            } else if(step.equals("REFUND")) {
                if(!transfers.isQueued(pay.id()) || transfers.status(pay.id()).equals("REFUSED")){finish(id);continue;}
                if(!transfers.status(pay.id()).equals("APPLIED"))continue;
                var back=effect(id,actor,"refund",desc);transfers.queue(back);
                if(transfers.status(back.id()).equals("APPLIED"))finish(id);
            }
        }
    }
    static CareerTransfers.Effect effect(String id,String actor,String operation,String terms) {
        return new CareerTransfers.Effect(id+".prism."+operation,actor,EFFECT,operation,terms,1);
    }
    static boolean valid(String id,String op,String payload,int qty) {
        if(qty!=1 || !Set.of("pay","refund","book").contains(op) || !id.matches("[a-f0-9-]{36}\\.prism\\."+op))return false;
        try {
            var parts=parts(payload);float cost=Float.parseFloat((String)parts.get(2));
            return parts.size()==3 && parts.get(0) instanceof String item && Nex_BlueprintSwap.ALLOWED_IDS.contains(item)
                    && parts.get(1) instanceof String design && !design.isBlank() && design.length()<=160 && Float.isFinite(cost) && cost>0 && cost<=100000000;
        } catch(RuntimeException ex){return false;}
    }
    private static List<?> parts(String raw) {return (List<?>)CoopJson.parseObject("{\"parts\":"+raw+"}").get("parts");}
    static String apply(CareerTransfers.Effect e,String hash,CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        if(!NexInvasionReceipts.enabled(sector) || fleet==null || sector.getPlayerFleet()!=fleet || fleet.getCargo()==null)return "WAIT";
        var receipts=CareerBoard.table(sector.getPersistentData(),"prismPersonalEffects");
        var terms=parts(e.payload());boolean book=e.item().equals("book");
        var blueprint=new SpecialItemData((String)terms.get(0),(String)terms.get(1));
        var cargo=fleet.getCargo();
        float current=book?cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL,blueprint):Nex_BlueprintSwap.getPoints();
        float delta=book?1f:Float.parseFloat((String)terms.get(2))*(e.item().equals("pay")?-1:1);
        String raw=receipts.get(e.id());Map<String,Object> r;
        if(raw==null) {
            if(!Float.isFinite(current) || current<0)return "WAIT";
            boolean fits=current+delta>=0 && Float.isFinite(current+delta) && current+delta!=current;
            r=new LinkedHashMap<>(Map.of("hash",hash,"before",Float.toString(current),"after",Float.toString(current+delta),"phase",fits?"APPLY":"REFUSED"));
            receipts.put(e.id(),json(r));
        } else r=CoopJson.parseObject(raw);
        if(!hash.equals(r.get("hash")))return "REVIEW";
        if(!"APPLY".equals(r.get("phase")))return (String)r.get("phase");
        float before=Float.parseFloat((String)r.get("before")),after=Float.parseFloat((String)r.get("after"));
        if(current==before){
            if(book)cargo.addSpecial(blueprint,1);else Nex_BlueprintSwap.addPoints(delta);
            current=book?cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL,blueprint):Nex_BlueprintSwap.getPoints();
        }
        if(current!=after)return "REVIEW";
        r.put("phase","APPLIED");receipts.put(e.id(),json(r));return "APPLIED";
    }
}
