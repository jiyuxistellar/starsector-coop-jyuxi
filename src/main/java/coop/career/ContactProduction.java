package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FactionProductionAPI.ProductionItemType;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.rewards.CoopSharedRewardService;
import java.lang.invoke.*;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Selected native blueprints cross the wire as quantities. Stock, price and ship rolls come from the authority. */
public final class ContactProduction {
    static final String BATCH="CONTACT_BATCH", BLUEPRINTS="CONTACT_BLUEPRINTS", STORAGE="CONTACT_STORAGE";
    static final String NEX="exerelin.campaign.intel.missions.remnant.RemnantCustomProductionContract";
    private static final VarHandle STORAGE_ACCESS=storageAccess();
    private ContactProduction() {}

    private static VarHandle storageAccess() {
        try {return MethodHandles.privateLookupIn(StoragePlugin.class,MethodHandles.lookup()).findVarHandle(StoragePlugin.class,"playerPaidToUnlock",boolean.class);}
        catch(ReflectiveOperationException unsupported) {return null;}
    }

    interface Stock {
        Selection selected();
        boolean acceptsPersonal();
        int capacity();
        float multiplier();
        boolean knows(Product product);
        void build(FactionProductionAPI plan, boolean personal);
        ProductionData output();
        void escrow(String order);
        String escrow();
    }
    record Product(ProductionItemType type,String id,int count) {
        Product {
            Objects.requireNonNull(type);
            if(id==null || id.isBlank() || id.length()>200 || count<1 || count>100000)throw new IllegalArgumentException("production line");
        }
        boolean knownBy(FactionAPI faction) {
            return switch(type){case SHIP->faction.knowsShip(id);case WEAPON->faction.knowsWeapon(id);case FIGHTER->faction.knowsFighter(id);};
        }
        List<?> wire(){return List.of(type.name(),id,count);}
    }
    record Selection(boolean personal,int price,List<Product> products) {
        Selection {
            products=List.copyOf(products);
            if(price<=0 || price>100000000 || products.isEmpty() || products.size()>100 ||
                    products.stream().map(p->List.of(p.type,p.id)).distinct().count()!=products.size())throw new IllegalArgumentException("production manifest");
        }
        static Selection capture(boolean personal,FactionProductionAPI plan) {
            if(plan.getCurrent().isEmpty() || plan.getTotalCurrentCost()<=0)return null;
            return new Selection(personal,plan.getTotalCurrentCost(),plan.getCurrent().stream()
                    .map(p->new Product(p.getType(),p.getSpecId(),p.getQuantity())).sorted(Comparator.comparing(Product::type).thenComparing(Product::id)).toList());
        }
        String wire(){return json(Map.of("personal",personal?1:0,"cost",price,"items",products.stream().map(Product::wire).toList()));}
        static Selection parse(String raw) {
            if(raw==null || raw.length()>23000)return null;
            try {
                var row=CoopJson.parseObject(raw);var items=new ArrayList<Product>();
                if(!(row.get("items") instanceof List<?> rows) || rows.isEmpty() || rows.size()>100)return null;
                for(var item:rows){var v=(List<?>)item;if(v.size()!=3)return null;
                    items.add(new Product(ProductionItemType.valueOf((String)v.get(0)),(String)v.get(1),Math.toIntExact((Long)v.get(2))));}
                if(!(row.get("personal") instanceof Long mode) || mode<0 || mode>1)return null;
                return new Selection(mode==1,Math.toIntExact((Long)row.get("cost")),items);
            }catch(RuntimeException invalid){return null;}
        }
    }

    static FactionProductionAPI verify(SectorAPI sector,Stock stock,Selection quote) {
        if(quote==null || quote.personal && !stock.acceptsPersonal() || STORAGE_ACCESS==null || quote.price>stock.capacity() || stock.multiplier()<=0 || !Float.isFinite(stock.multiplier()))return null;
        var plan=sector.getPlayerFaction().getProduction().clone();
        plan.clear();plan.setCostMult(stock.multiplier());
        for(var p:quote.products) {
            if(!quote.personal && !stock.knows(p) || !plan.addItem(p.type,p.id,p.count) || plan.getCount(p.type,p.id)!=p.count)return null;
        }
        return quote.price==plan.getTotalCurrentCost()?plan:null;
    }

    /** The stock delivery still runs its normal stage, contact cleanup and arms-dealer patrol roll. */
    static void deliver(MarketAPI market,Runnable nativeDelivery) {
        var storage=market==null?null:Misc.getStorage(market);
        if(!(storage instanceof StoragePlugin stock) || STORAGE_ACCESS==null){nativeDelivery.run();return;}
        boolean prior=(boolean)STORAGE_ACCESS.get(stock);
        try{nativeDelivery.run();}finally{stock.setPlayerPaidToUnlock(prior);}
    }

    static List<CareerTransfers.Effect> contents(String order,String recipient,String market,ProductionData output,Selection expected) {
        return contents(order, recipient, market, output, Objects.requireNonNull(expected).products());
    }

    static List<CareerTransfers.Effect> paidStock(String order, String recipient, String market, ProductionData output) {
        return contents(order, recipient, market, output, List.of());
    }

    private static List<CareerTransfers.Effect> contents(String order, String recipient, String market,
            ProductionData output, List<Product> expected) {
        if(output==null || output.data==null)throw new IllegalArgumentException("missing native manifest");
        var effects=new ArrayList<CareerTransfers.Effect>();
        var counts=new HashMap<List<String>,Integer>();var ships=new HashSet<String>();
        var wanted=new HashMap<List<String>,Integer>();
        for(var p:expected)wanted.put(List.of(p.type.name(),p.id),p.count);
        // A stable line number and the original member ID survive resends and partial deliveries.
        for(var cargo:output.data.values()){
            for(var stack:cargo.getStacksCopy()){
                boolean fighter=stack.isFighterWingStack();
                if(!fighter && !stack.isWeaponStack())throw new IllegalArgumentException("unexpected production cargo");
                String type=fighter?"FIGHTER":"WEAPON",id=fighter?stack.getFighterWingSpecIfWing().getId():stack.getWeaponSpecIfWeapon().getWeaponId();
                int count=(int)stack.getSize();if(count<=0 || count!=stack.getSize())throw new IllegalArgumentException("cargo quantity");
                counts.merge(List.of(type,id),count,Math::addExact);
                effects.add(new CareerTransfers.Effect(order+".line."+effects.size(),recipient,type,id,"",count));
            }
            if(cargo.getMothballedShips()==null)continue;
            for(var member:cargo.getMothballedShips().getMembersListCopy()) {
                if(member.getId()==null || !ships.add(member.getId()))throw new IllegalArgumentException("duplicate native member");
                var hull=member.getHullSpec();
                String selected=hull.getHullId();
                String parent=hull.getDParentHullId();
                if(!wanted.containsKey(List.of("SHIP",selected)) && (hull.isDHull() || hull.isDHullOldMethod())
                        && parent!=null && wanted.containsKey(List.of("SHIP",parent)))selected=parent;
                counts.merge(List.of("SHIP",selected),1,Math::addExact);
                effects.add(new CareerTransfers.Effect(order+".line."+effects.size(),recipient,"SHIP",member.getId(),CoopSharedRewardService.encodeCareerShip(member),1));
            }
        }
        if(effects.isEmpty() || !wanted.isEmpty() && !wanted.equals(counts))
            throw new IllegalArgumentException("native output differs from selected blueprints or is empty");
        effects.add(new CareerTransfers.Effect(order+".storage",recipient,STORAGE,market,"",1));
        return effects;
    }
    static boolean valid(String kind,String id,String item,String payload,int quantity){
        if(quantity!=1)return false;
        if(STORAGE.equals(kind))return id.matches("[a-f0-9-]{36}\\.storage") && !item.isBlank() && payload.isEmpty();
        var selection=Selection.parse(payload);
        return id.matches("[a-f0-9-]{36}\\.blueprints") && item.isEmpty() && selection!=null && selection.personal;
    }
    static String apply(CareerTransfers.Effect e) {
        var sector=Global.getSector();if(sector==null)return "WAIT";
        if(BLUEPRINTS.equals(e.kind())) {
            var spec=Selection.parse(e.payload());
            return spec!=null && spec.products.stream().allMatch(p->p.knownBy(sector.getPlayerFaction()))?"APPLIED":"REFUSED";
        }
        var m=sector.getEconomy().getMarket(e.item());if(m==null || !(Misc.getStorage(m) instanceof StoragePlugin s))return "WAIT";
        s.setPlayerPaidToUnlock(true);return STORAGE_ACCESS!=null && (boolean)STORAGE_ACCESS.get(s)?"APPLIED":"REVIEW";
    }
}
