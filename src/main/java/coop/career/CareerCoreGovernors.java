package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.econ.AICoreAdmin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** Native alpha administrators are fleet property until installed, and can become unrecoverable with time. */
final class CareerCoreGovernors {
    static final String PREFIX="colony.core.admin.";
    private static final String TAG=CoopCoreGovernorCondition.INSTALLATION;
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Map<String,String> orders, world, received;
    private final Map<String,MarketAPI> markets;
    private final Map<String,Integer> pages=new HashMap<>();
    @SuppressWarnings("unchecked")
    CareerCoreGovernors(SectorAPI sector,String host,CareerTransfers transfers,BiPredicate<String,String> dock) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.dock=dock;
        var data=sector.getPersistentData();orders=CareerBoard.table(data,"coreAdminEscrow");
        world=CareerBoard.table(data,"coreAdminWorld");received=CareerBoard.table(data,"coreAdminReceived."+CareerBoard.hash(host));
        markets=(Map<String,MarketAPI>)data.computeIfAbsent("coop.career.coreAdminMarketPins.v1",k->new LinkedHashMap<>());
    }
    private boolean owned(MarketAPI market) {
        return market!=null && market.isPlayerOwned() && market.isInEconomy() && !market.isPlanetConditionMarketOnly()
                && market.getPrimaryEntity()!=null && market.getMemoryWithoutUpdate()!=null && sector.getEconomy().getMarket(market.getId())==market;
    }
    private boolean here(String actor,MarketAPI m) {
        var fleet=actor.equals(host)?sector.getPlayerFleet():CoopGuestMirrorHandle.current(actor);
        return owned(m) && fleet!=null && fleet.isAlive() && fleet.getBattle()==null && dock.test(actor,m.getId())
                && NativeCareerMissions.near(fleet,m.getPrimaryEntity());
    }
    private static boolean vacant(MarketAPI m) {
        var p=m.getAdmin();return p==null || p.isDefault() || p.isPlayer();
    }
    private static boolean installed(MarketAPI m,String id) {
        var p=m.getAdmin();
        return p!=null && p.isAICore() && Commodities.ALPHA_CORE.equals(p.getAICoreId()) && id.equals(p.getMemoryWithoutUpdate().getString(TAG));
    }
    private static boolean removable(MarketAPI m) {
        var condition=AICoreAdmin.get(m);
        return condition instanceof CoopCoreGovernorCondition protectedCore ? protectedCore.canReturnCore()
                : condition==null || condition.canRemove();
    }
    private static String id(MarketAPI m) { return PREFIX+CareerBoard.hash(m.getId()); }

    static boolean coreAsset(CareerTransfers.Effect effect) {
        if (!"COMMODITY".equals(effect.kind()) || !Commodities.ALPHA_CORE.equals(effect.item()) || !effect.payload().isEmpty())
            return false;
        String suffix = effect.quantity() == -1 ? "install" : effect.quantity() == 1 ? "return" : "";
        return !suffix.isEmpty() && effect.id().matches("[a-f0-9-]{36}\\.core\\." + suffix);
    }
    List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> rows=new ArrayList<>();
        for (var entry : orders.entrySet()) {
            var row=CoopJson.parseObject(entry.getValue());
            if (!actor.equals(row.get("actor")) || !"REVIEW".equals(row.get("state"))) continue;
            rows.add(CareerBoard.Card.of(PREFIX+CareerBoard.hash(entry.getKey()),7,"殖民地核心总督回执",entry.getKey(),actor,
                    entry.getKey(),"待核对",entry.getValue(),List.of(new CareerBoard.Choice("recheck","复核原核心和任免记录"))));
        }
        if (sector.getEconomy()==null) return rows;
        for (var m:sector.getEconomy().getMarketsCopy()) {
            if (!here(actor,m)) continue;
            var raw=orders.get(m.getId());List<CareerBoard.Choice> opts=new ArrayList<>();
            String info=m.getName(),state="可任命",revision="";
            if (raw!=null) {
                var order=CoopJson.parseObject(raw);
                String stage=(String)order.get("state"), tx=(String)order.get("id");
                if (!actor.equals(order.get("actor")) || "REVIEW".equals(stage)) continue;
                revision=tx+stage;
                state=switch(stage) {case "INSTALLED"->"核心总督在任";case "REFUND"->"退回核心";case "REVIEW"->"原生结果待核对";default->"核对个人资产";};
                if ("INSTALLED".equals(stage) && installed(m,tx)) {
                    if(removable(m)) opts.add(new CareerBoard.Choice("remove","撤任并将核心退回本人货舱"));
                    else {opts.add(new CareerBoard.Choice("force","确认强制撤职，核心失踪并产生失控 AI"));
                        info+=" · 核心已隐藏，可继续留任";}
                }
            } else if (vacant(m) && Misc.getAICoreAdminPlugin(Commodities.ALPHA_CORE)!=null) {
                info+=" · 从本人舰队交出 1 个阿尔法核心";opts.add(new CareerBoard.Choice("install","任命阿尔法核心总督"));
            } else continue;
            rows.add(CareerBoard.Card.of(id(m),7,"殖民地核心总督",info,actor,m.getId(),state,revision,opts));
        }
        return rows;
    }
    String execute(String actor,CareerBoard.Card c,String choice) {
        if ("recheck".equals(choice)) return recheck(actor,c);
        var m=sector.getEconomy().getMarket(c.target());
        if (!actor.equals(c.owner()) || !here(actor,m) || !id(m).equals(c.id()) || !cards(actor).contains(c))
            return "停靠或殖民地已变化";
        String raw=orders.get(m.getId());
        if (raw==null && "install".equals(choice) && vacant(m) && Misc.getAICoreAdminPlugin(Commodities.ALPHA_CORE)!=null) {
            String tx=UUID.randomUUID().toString();markets.put(m.getId(),m);
            orders.put(m.getId(),json(Map.of("id",tx,"actor",actor,"state","PAY")));return "已登记本人核心，等待货舱扣除回执";
        }
        if (raw!=null) {
            var r=CoopJson.parseObject(raw);String tx=(String)r.get("id");
            if (!"INSTALLED".equals(r.get("state")) || !actor.equals(r.get("actor")) || !installed(m,tx) || markets.get(m.getId())!=m)
                return "任命记录已变化";
            boolean force="force".equals(choice);
            if ((!force && !"remove".equals(choice)) || force==removable(m)) return "核心的可回收状态已变化";
            r.put("state","REMOVE");r.put("rogue",force?1:0);orders.put(m.getId(),json(r));
            advanceOne(m.getId(),r);return force?"已登记强制撤任":"已申请撤任并返还核心";
        }
        return "总督状态已变化";
    }
    private String recheck(String actor,CareerBoard.Card card) {
        if (!cards(actor).contains(card) || !card.id().equals(PREFIX+CareerBoard.hash(card.target()))) return "核心回执已变化";
        String key=card.target();
        var r=CoopJson.parseObject(orders.get(key));
        if (!actor.equals(r.get("actor")) || !"REVIEW".equals(r.get("state"))) return "核心回执已变化";
        String id=(String)r.get("id");
        var debit=new CareerTransfers.Effect(id+".core.install",actor,"COMMODITY",Commodities.ALPHA_CORE,"",-1);
        var refund=new CareerTransfers.Effect(id+".core.return",actor,"COMMODITY",Commodities.ALPHA_CORE,"",1);
        var market=markets.get(key);
        String phase=(String)r.get("resume");
        if (transfers.isQueued(refund.id())) phase="REFUND";
        if (phase==null && r.containsKey("rogue")) phase="REMOVE";
        if (phase==null && "REVIEW".equals(transfers.status(debit.id()))) phase="PAY";
        if (phase==null && owned(market) && installed(market,id)) phase="APPLY";
        if (phase==null) return "缺少原市场的任免记录，保留本人核心回执";
        transfers.recheck(debit);
        transfers.recheck(refund);
        save(key,r,phase);
        return "已提交原市场和本人核心回执复核";
    }
    private void cleanup(String market) {orders.remove(market);markets.remove(market);}
    private void save(String market,Map<String,Object> r,String state) {
        if ("REVIEW".equals(state) && !"REVIEW".equals(r.get("state"))) r.put("resume",r.get("state"));
        r.put("state",state);orders.put(market,json(r));
    }
    void advance() {
        for (var id:List.copyOf(orders.keySet())) {
            var r=CoopJson.parseObject(orders.get(id));
            try {advanceOne(id,r);} catch (RuntimeException ex) {
                save(id,r,"REVIEW");coop.util.CoopLog.warn(getClass(),"Review AI governor at "+id,ex);
            }
        }
    }
    private void advanceOne(String key,Map<String,Object> r) {
        String tx=(String)r.get("id"),actor=(String)r.get("actor"),state=(String)r.get("state");
        var m=markets.get(key);boolean valid=owned(m);
        String debit=tx+".core.install",refund=tx+".core.return";
        if ("PAY".equals(state)) {
            boolean install=valid && here(actor,m) && vacant(m);
            if (!transfers.isQueued(debit) && !install) {cleanup(key);return;}
            transfers.queue(new CareerTransfers.Effect(debit,actor,"COMMODITY",Commodities.ALPHA_CORE,"",-1));
            String paid=transfers.status(debit);
            if ("REFUSED".equals(paid)) {cleanup(key);return;}
            if ("REVIEW".equals(paid)) {save(key,r,"REVIEW");return;}
            if (!"APPLIED".equals(paid)) return;
            save(key,r,install?"APPLY":"REFUND");state=(String)r.get("state");
        }
        if ("APPLY".equals(state)) {
            if (valid && !installed(m,tx) && here(actor,m) && vacant(m)) install(m,tx);
            if (valid && installed(m,tx) && CoopCoreGovernorCondition.protect(m)) {
                publish(key,tx,"active",m.hasCondition(Conditions.ROGUE_AI_CORE));save(key,r,"INSTALLED");return;
            }
            if (valid && installed(m,tx)) {save(key,r,"REVIEW");return;}
            save(key,r,"REFUND");state="REFUND";
        }
        if ("INSTALLED".equals(state) && (!valid || !installed(m,tx))) {
            publish(key,tx,"removed",valid && m.hasCondition(Conditions.ROGUE_AI_CORE));cleanup(key);return;
        }
        if ("INSTALLED".equals(state)) {
            CoopCoreGovernorCondition.protect(m);
            return;
        }
        if ("REMOVE".equals(state)) {
            boolean force=((Number)r.get("rogue")).intValue()==1;
            if (!valid) {save(key,r,"REVIEW");return;}
            boolean ours=installed(m,tx);
            if (ours) {
                if (force==removable(m)) {save(key,r,"INSTALLED");return;}
                m.getMemoryWithoutUpdate().set(TAG,tx);
                m.setAdmin(null);m.getAdmin();
            }
            if (installed(m,tx) || !tx.equals(m.getMemoryWithoutUpdate().getString(TAG))) {save(key,r,"REVIEW");return;}
            if (force && !m.hasCondition(Conditions.ROGUE_AI_CORE)) m.addCondition(Conditions.ROGUE_AI_CORE);
            publish(key,tx,"removed",m.hasCondition(Conditions.ROGUE_AI_CORE));
            if (force) {cleanup(key);return;}
            save(key,r,"REFUND");state="REFUND";
        }
        if ("REFUND".equals(state)) {
            transfers.queue(new CareerTransfers.Effect(refund,actor,"COMMODITY",Commodities.ALPHA_CORE,"",1));
            if ("APPLIED".equals(transfers.status(refund))) cleanup(key);
            else if (Set.of("REVIEW","REFUSED").contains(transfers.status(refund))) save(key,r,"REVIEW");
        }
    }
    private static void install(MarketAPI m,String tx) {
        var plugin=Misc.getAICoreAdminPlugin(Commodities.ALPHA_CORE);
        if (plugin==null) return;
        PersonAPI p=plugin.createPerson(Commodities.ALPHA_CORE,Factions.PLAYER,0L);
        if (p==null || !Commodities.ALPHA_CORE.equals(p.getAICoreId()) || !CoopCoreGovernorCondition.protect(m)) return;
        p.getMemoryWithoutUpdate().set(TAG,tx);m.setAdmin(p);
    }
    private void publish(String market,String tx,String state,boolean rogue) {
        long version=0;String previous="";
        if (world.containsKey(market)) {
            var prior=CoopJson.parseObject(world.get(market));version=((Number)prior.get("version")).longValue();
            if (tx.equals(prior.get("tx")) && state.equals(prior.get("state")) && ((Number)prior.get("rogue")).intValue()==(rogue?1:0)) return;
            previous=prior.get("tx").toString();
        }
        world.put(market,json(Map.of("version",version+1,"tx",tx,"previous",previous,"state",state,"rogue",rogue?1:0)));
    }
    Map<String,Object> snapshot(String peer) {
        if (world.isEmpty()) return Map.of();
        var keys=new ArrayList<>(world.keySet());int start=Math.floorMod(pages.getOrDefault(peer,0),keys.size());
        List<List<String>> rows=new ArrayList<>();var index=CoopWorldIdentityRegistry.currentOrNull(sector);
        for (int n=0;n<Math.min(24,keys.size());n++) {
            String id=keys.get((start+n)%keys.size());String wire;
            try {wire=index==null?id:index.toWireMarket(id);} catch (IllegalArgumentException ex) {continue;}
            if(wire!=null) rows.add(List.of(wire,world.get(id)));
        }
        pages.put(peer,(start+24)%keys.size());return rows.isEmpty()?Map.of():Map.of("governors",rows);
    }
    void apply(Map<String,Object> body) {
        if (!(body.get("governors") instanceof List<?> rows) || rows.size()>24 || sector.getEconomy()==null) return;
        var index=CoopWorldIdentityRegistry.currentOrNull(sector);
        for (var item:rows) {
            if (!(item instanceof List<?> row) || row.size()!=2 || !(row.get(0) instanceof String wire) || wire.length()>240
                    || !(row.get(1) instanceof String raw) || raw.length()>600) continue;
            var r=CoopJson.parseObject(raw);String tx=(String)r.get("tx");if(!UUID.fromString(tx).toString().equals(tx))continue;
            long version=((Number)r.get("version")).longValue();String id;
            try {id=index==null?wire:index.toLocalMarket(wire);} catch (IllegalArgumentException ex) {continue;}
            var m=sector.getEconomy().getMarket(id);
            if (!owned(m)) continue;
            if (version<=Long.parseLong(received.getOrDefault(id,"0"))) {
                if (installed(m,tx)) CoopCoreGovernorCondition.protect(m);
                continue;
            }
            boolean active="active".equals(r.get("state")),removed="removed".equals(r.get("state"));
            if (!active && !removed)continue;
            var p=m.getAdmin();String prior=p==null?null:p.getMemoryWithoutUpdate().getString(TAG);
            if (prior!=null && (removed || active && !prior.equals(tx))) {
                m.setAdmin(null);m.getAdmin();
            }
            if (active && !installed(m,tx)) {
                if (!vacant(m)) continue;
                install(m,tx);if (!installed(m,tx))continue;
            }
            if (active && !CoopCoreGovernorCondition.protect(m)) continue;
            if (((Number)r.get("rogue")).intValue()==1 && !m.hasCondition(Conditions.ROGUE_AI_CORE))m.addCondition(Conditions.ROGUE_AI_CORE);
            received.put(id,Long.toString(version));
        }
    }
}
