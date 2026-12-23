package coop.career;

import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.campaign.CoopLegacyLockerArchive;
import coop.campaign.CoopLegacyLockerArchive.Lot;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

/** Authorize a transfer of actual shared stock when an old archive cannot prove individual ownership. */
final class LegacyLockerAllocations {
    static final String ASK = "REQUEST_SHARED_STOCK";
    private static final String APPROVE = "APPROVE_SHARED_STOCK";
    private static final String DECLINE = "DECLINE_SHARED_STOCK";
    private static final String PREFIX = LegacyLockerClaims.PREFIX + "overlap.";
    private static final String RECHECK = "RECHECK_SHARED_STOCK";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,Lot> present;
    private final Map<String,String> latest;
    private final Map<String,String> unsettled;
    private final Map<String,String> baselines, reviewPhases;
    private final Map<String,CargoAPI> sources;

    private enum State { ASKED, DEBIT, SENDING, RETURN, COMPLETE, DECLINED, REVIEW }

    private record Allocation(String operation,String actor,Lot lot,float quantity,float before,State state) {
        Allocation at(State next,float before) { return new Allocation(operation,actor,lot,quantity,before,next); }
        String wire() {
            return json(List.of(operation,actor,lot.wire(),Float.toHexString(quantity),Float.toHexString(before),state.name()));
        }
        static Allocation read(String raw) {
            if (raw == null) return null;
            var parts=(List<?>)CoopJson.parse(raw);
            return new Allocation((String)parts.get(0),(String)parts.get(1),Lot.read((String)parts.get(2)),
                    Float.parseFloat((String)parts.get(3)),Float.parseFloat((String)parts.get(4)),State.valueOf((String)parts.get(5)));
        }
        CareerTransfers.Effect effect() {
            return new CareerTransfers.Effect(operation+".oldLocker",actor,LegacyLockerClaims.EFFECT,"",lot.count(quantity).wire(),1);
        }
    }

    @SuppressWarnings("unchecked")
    LegacyLockerAllocations(SectorAPI sector,String host,String campaign,CareerTransfers transfers,
                            BiPredicate<String,Lot> present,Map<String,String> baselines) {
        this.sector=sector;
        this.host=host;
        this.transfers=transfers;
        this.present=present;
        this.baselines=baselines;
        var save=sector.getPersistentData();
        var scope=CareerBoard.hash(campaign);
        latest=CareerBoard.table(save,"sealedLockerOverlap."+scope);
        unsettled=CareerBoard.table(save,"sealedLockerOverlapPending."+scope);
        reviewPhases=CareerBoard.table(save,"sealedLockerOverlapReview."+scope);
        sources=(Map<String,CargoAPI>)save.computeIfAbsent("coop.career.sealedLockerOverlapCargo."+scope,unused->new LinkedHashMap<>());
    }

    private static String id(String actor,Lot lot) { return PREFIX+CareerBoard.hash(actor+"|"+lot.archive()+"|"+lot.identity()); }
    private Allocation get(String key) { return Allocation.read(latest.get(key)); }

    boolean pending(String actor,Lot lot) {
        var previous=get(id(actor,lot));
        return previous!=null && switch (previous.state()) {
            case ASKED, DEBIT, SENDING, RETURN, REVIEW -> true;
            default -> false;
        };
    }

    String guestStatus(String actor,Lot lot) {
        var previous=get(id(actor,lot));
        return previous==null ? "重复或归属待核对" : status(previous.state());
    }

    private static String status(State state) {
        return switch(state) {
            case ASKED -> "待房主确认分配";
            case DEBIT, SENDING -> "已从共享仓登记，待本人领取";
            case RETURN -> "正在退回共享仓";
            case COMPLETE -> "已分配部分重叠库存";
            case DECLINED -> "本次分配未通过";
            case REVIEW -> "共享仓回执需要核对";
        };
    }

    private CargoAPI cargo(Lot lot) {
        var economy=sector.getEconomy();
        var market=economy==null?null:economy.getMarket(lot.market());
        if (market==null || !market.isInEconomy() || !market.isPlayerOwned() || market.isHidden()) return null;
        var storage=market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
        return storage!=null && storage.getPlugin() instanceof StoragePlugin ? storage.getCargo() : null;
    }

    private float price(String actor,Lot lot) {
        var cargo=cargo(lot);
        if (cargo==null || "SHIP".equals(lot.kind())) return 0f;
        float stock=CoopLegacyLockerArchive.stock(cargo,lot,actor);
        return Float.isFinite(stock) && stock>0f ? Math.min(stock,lot.count()) : 0f;
    }

    CareerBoard.Choice option(String actor,Lot lot) {
        String key=id(actor,lot);
        var previous=get(key);
        if (host.equals(actor) || !present.test(actor,lot) || pending(actor,lot)) return null;
        float quantity=price(actor,lot);
        if (quantity<=0f) return null;
        if (previous!=null && (previous.state()==State.COMPLETE && lot.count()>previous.lot().count()-previous.quantity()
                || previous.state()==State.DECLINED && lot.equals(previous.lot()) && quantity==previous.quantity())) return null;
        return new CareerBoard.Choice(ASK,"申请从现有共享仓分配 "+quantity);
    }

    String request(String actor,Lot lot) {
        if (option(actor,lot)==null) return "该重叠库存已变化";
        store(id(actor,lot),new Allocation(UUID.randomUUID().toString(),actor,lot,price(actor,lot),0f,State.ASKED));
        return "已登记共享仓分配申请，待房主确认";
    }

    private boolean available(Allocation row) {
        return present.test(row.actor(),row.lot()) && price(row.actor(),row.lot())>=row.quantity();
    }

    List<CareerBoard.Card> hostCards() {
        var cards=new ArrayList<CareerBoard.Card>();
        var other=new ArrayList<CareerBoard.Card>();
        for (String key:unsettled.keySet()) {
            var row=get(key);
            if (row==null) continue;
            var choices=new ArrayList<CareerBoard.Choice>();
            if (row.state()==State.ASKED) {
                if (available(row)) choices.add(new CareerBoard.Choice(APPROVE,"扣除共享仓库存并交给申请人"));
                choices.add(new CareerBoard.Choice(DECLINE,"拒绝分配"));
            } else if (row.state()==State.REVIEW) choices.add(new CareerBoard.Choice(RECHECK,"核对原仓扣货和申请人回执"));
            if (choices.isEmpty() && other.size()>=32) continue;
            var card=CareerBoard.Card.of(key,8,"旧仓重叠库存分配",row.actor()+" · "+LegacyLockerClaims.display(row.lot())+" × "+row.quantity(),
                    host,row.lot().market(),status(row.state()),row.operation(),choices);
            if (choices.isEmpty()) other.add(card); else cards.add(card);
            if (cards.size()>=32) break;
        }
        cards.addAll(other.subList(0,Math.min(32-cards.size(),other.size())));
        return cards;
    }

    boolean handles(CareerBoard.Card card) { return card.id().startsWith(PREFIX); }

    String resolve(String actor,CareerBoard.Card card,String decision) {
        if (!host.equals(actor) || !hostCards().contains(card) || card.choices().stream().noneMatch(option->option.id().equals(decision)))
            return "共享仓库存、申请人或授权已变化";
        var row=get(card.id());
        if (RECHECK.equals(decision)) return recheck(card.id(),row);
        if (DECLINE.equals(decision)) {
            store(card.id(),row.at(State.DECLINED,0f));
            return "已拒绝分配";
        }
        var source=cargo(row.lot());
        if (source==null || !available(row) || !transfers.canQueue(row.effect())) return "原仓库、库存数量或交付记录已变化";
        float before=CoopLegacyLockerArchive.stock(source,row.lot(),row.actor());
        baselines.merge(row.lot().identity(),Float.toString(before),
                (old,seen)->Float.toString(Math.max(Float.parseFloat(old),Float.parseFloat(seen))));
        sources.put(row.operation(),source);
        store(card.id(),row.at(State.DEBIT,before));
        advance(card.id());
        return "已授权从原共享仓扣库存并向申请人交付";
    }

    private String recheck(String key,Allocation row) {
        var effect=row.effect();
        var saved=reviewPhases.get(row.operation());
        if (State.RETURN.name().equals(saved)) {
            if (sources.get(row.operation())==null || sources.get(row.operation())!=cargo(row.lot()))
                return "退货需要原共享仓对象";
            store(key,row.at(State.RETURN,row.before()));
        } else if (transfers.isQueued(effect.id())) {
            if (saved==null && "REFUSED".equals(transfers.status(effect.id())))
                return "旧记录未标明该批库存是否已退回，保留原审批和仓库回执";
            transfers.recheck(effect);
            store(key,row.at(State.SENDING,row.before()));
        } else if (State.DEBIT.name().equals(saved) || saved==null && row.before()>0f) {
            if (sources.get(row.operation())==null || sources.get(row.operation())!=cargo(row.lot()))
                return "扣货需要原共享仓对象";
            store(key,row.at(State.DEBIT,row.before()));
        } else return "原仓和拨货凭据暂不完整";
        advance(key);
        return "已按原仓和原拨货申请复核";
    }

    void advance() {
        for (String key:List.copyOf(unsettled.keySet())) advance(key);
    }

    private void advance(String key) {
        var row=get(key);
        if (row==null) return;
        var source=sources.get(row.operation());
        switch(row.state()) {
            case DEBIT -> {
                if (source==null || source!=cargo(row.lot()) || !transfers.canQueue(row.effect())) {
                    store(key,row.at(State.REVIEW,row.before()));
                    return;
                }
                if (!CoopLegacyLockerArchive.adjustShared(source,row.lot().count(row.quantity()),row.before(),false)) {
                    store(key,row.at(State.REVIEW,row.before()));
                    return;
                }
                transfers.queue(row.effect());
                store(key,row.at(State.SENDING,row.before()));
            }
            case SENDING -> {
                String result=transfers.status(row.effect().id());
                if ("APPLIED".equals(result)) store(key,row.at(State.COMPLETE,0f));
                if ("REVIEW".equals(result) || "REFUSED".equals(result) && (source==null || source!=cargo(row.lot()))) {
                    store(key,row.at(State.REVIEW,row.before()));
                } else if ("REFUSED".equals(result)) {
                    float before=CoopLegacyLockerArchive.stock(source,row.lot(),row.actor());
                    store(key,row.at(State.RETURN,before));
                    advance(key);
                }
            }
            case RETURN -> {
                boolean restored=source!=null && source==cargo(row.lot())
                        && CoopLegacyLockerArchive.adjustShared(source,row.lot().count(row.quantity()),row.before(),true);
                store(key,row.at(restored?State.DECLINED:State.REVIEW,row.before()));
            }
            default -> { }
        }
    }

    private void store(String key,Allocation row) {
        if (row.state()==State.REVIEW) {
            var previous=get(key);
            if (previous!=null && previous.state()!=State.REVIEW) reviewPhases.put(row.operation(),previous.state().name());
        }
        latest.put(key,row.wire());
        if (row.state()==State.COMPLETE || row.state()==State.DECLINED) {
            reviewPhases.remove(row.operation());
            unsettled.remove(key);
            sources.remove(row.operation());
        } else {
            unsettled.putIfAbsent(key,row.operation());
        }
    }
}
