package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.net.CoopJson;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

/** Provenance for a newly delivered stock artifact, sealed before invoking its native handover. */
final class NativePlanetkillerOwnership {
    private static final String KEY = "coop.career.recoveredPlanetkiller.v1.";
    private static final String OWNER_KEY = "coop.career.recoveredPlanetkiller.v2.";
    private static final String WAREHOUSE_MARK = "coop.pk.warehouse.";
    private final Map<String, Object> save;
    private final String key;

    NativePlanetkillerOwnership(Map<String, Object> save, String scope) {
        this.save = save;
        key = KEY + CareerBoard.hash(scope);
    }

    static boolean recoveredAward(CareerTransfers.Effect effect) {
        return effect.id().startsWith(CareerEntitlements.CARD_PREFIX) && effect.kind().equals("SPECIAL")
                && Items.PLANETKILLER.equals(effect.item()) && effect.payload().isEmpty() && effect.quantity() == 1;
    }

    private static String ownerKey(String owner) { return OWNER_KEY+CareerBoard.hash(owner); }

    private static String origin(String owner,String award) {return CareerBoard.hash(owner+"|"+award);}

    static boolean validEvidence(Map<String,Object> identity,String owner,String award) {
        String state=(String)identity.getOrDefault("status","");
        return owner.equals(identity.get("owner")) && award.equals(identity.get("award"))
                && List.of("READY","AWAY","STORED","COMPLETE","REVIEW").contains(state)
                && (!List.of("READY","AWAY","STORED").contains(state) || origin(owner,award).equals(identity.get("origin")));
    }

    private static List<?> savedSeal(Map<String,Object> save,String owner) {
        if (save==null || owner==null || owner.isBlank()) return null;
        Object raw=save.get(ownerKey(owner));
        if (raw==null) raw=save.entrySet().stream().filter(entry->entry.getKey()!=null && entry.getKey().startsWith(KEY))
                .map(Map.Entry::getValue).filter(value->value instanceof List<?> row && !row.isEmpty() && owner.equals(row.get(0))).findFirst().orElse(null);
        if (!(raw instanceof List<?> row) || row.size()<4 || !owner.equals(row.get(0))) return null;
        if ("STORED".equals(row.get(3)) && (row.size()<5 || !(row.get(4) instanceof String))) return null;
        return row;
    }

    private List<?> seal(String owner) {
        Object stable=save.get(ownerKey(owner));
        if (stable instanceof List<?> list && owner.equals(list.get(0))) return list;
        Object old=save.get(key);
        return old instanceof List<?> list && owner.equals(list.get(0))?list:null;
    }

    boolean hasAnySeal(String owner) { return seal(owner)!=null; }

    boolean hasAwardSeal(String owner,String award) {
        var saved=seal(owner);
        return saved!=null && award.equals(saved.get(1));
    }

    private void store(String owner,List<?> row) {
        save.put(ownerKey(owner),row);
        CareerAssetCheckpoint.notePlanetkiller(save,owner);
    }

    boolean record(CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        if (!recoveredAward(effect) || fleet==null) return false;
        var saved=seal(effect.player());
        if (saved!=null) return effect.id().equals(saved.get(1));
        CargoStackAPI stack=originalStack(fleet.getCargo());
        if (stack==null) return false;
        store(effect.player(),List.of(effect.player(),effect.id(),stack,"READY"));
        return true;
    }

    static Map<String,Object> portable(Map<String,Object> save,String owner,CampaignFleetAPI fleet) {
        var row=savedSeal(save,owner);
        if (row==null) return Map.of();
        boolean legacy=!save.containsKey(ownerKey(owner));
        String award=(String)row.get(1);
        if ("READY".equals(row.get(3))) {
            var state=fleet!=null && originalStack(fleet.getCargo())==row.get(2)?"READY":"AWAY";
            var result=new java.util.LinkedHashMap<String,Object>(Map.of("owner",owner,"award",award,"status",state,
                    "origin",origin(owner,award)));
            if (legacy) result.put("legacy","yes");
            return result;
        }
        if ("STORED".equals(row.get(3))) {
            var stored=new java.util.LinkedHashMap<String,Object>(Map.of("owner",owner,"award",award,"status","STORED",
                    "origin",origin(owner,award),"market",row.get(4)));
            String mark=warehouseMark(row);
            if (!mark.isEmpty()) stored.put("warehouseMark",mark);
            return stored;
        }
        String status="SEALED".equals(row.get(3)) && "COMPLETE".equals(row.get(2))?"COMPLETE":"REVIEW";
        boolean settledPather=row.size()==6 && "PATHER_DONE".equals(row.get(4));
        var result=new java.util.LinkedHashMap<String,Object>(Map.of("owner",owner,"award",award,
                "status",status,"pather",settledPather?(String)row.get(5):row.size()==5?(String)row.get(4):""));
        if (settledPather) result.put("patherApplied","yes");
        else if (row.size()==6) result.put("selection",CoopJson.parseObject((String)row.get(5)));
        return result;
    }

    static boolean preserves(Object before,Object after) {
        if (!(before instanceof Map<?,?> old) || old.equals(after)) return true;
        if (!(after instanceof Map<?,?> current) || !Objects.equals(old.get("award"),current.get("award"))
                || !Objects.equals(old.get("owner"),current.get("owner"))) return false;
        String state=(String)old.get("status"),next=(String)current.get("status");
        if ("READY".equals(state) || "AWAY".equals(state) || "STORED".equals(state))
            return "COMPLETE".equals(next) || "REVIEW".equals(next) || next!=null
                    && List.of("READY","AWAY","STORED").contains(next)
                    && (old.get("origin")==null || Objects.equals(old.get("origin"),current.get("origin")));
        if ("REVIEW".equals(state)) return "REVIEW".equals(next) || "COMPLETE".equals(next);
        if (!"COMPLETE".equals(next)) return false;
        return (!old.containsKey("selection") || java.util.Objects.equals(old.get("selection"),current.get("selection")))
                && (!(old.get("pather") instanceof String pather) || pather.isEmpty() || pather.equals(current.get("pather")))
                && (!"yes".equals(old.get("patherApplied")) || "yes".equals(current.get("patherApplied")));
    }

    static Runnable prepareRestore(Map<String,Object> save,String owner,Object raw,SectorAPI sector) {
        if (raw==null) return ()->{ };
        var info=coop.compat.CoopNexCommandLedger.map(raw);
        String award=CareerBoard.word((String)info.get("award"),210);
        String status=(String)info.get("status");
        if (!owner.equals(info.get("owner")) || !award.startsWith(CareerEntitlements.CARD_PREFIX)
                || !List.of("READY","AWAY","STORED","COMPLETE","REVIEW").contains(status)
                || info.containsKey("origin") && !origin(owner,award).equals(info.get("origin")))
            throw new IllegalArgumentException("唯一原件的归档归属不一致");
        if ("AWAY".equals(status) || "STORED".equals(status)) {
            var local=savedSeal(save,owner);
            if (local!=null && award.equals(local.get(1)) && "READY".equals(local.get(3)) && "AWAY".equals(status))
                return ()->save.put(ownerKey(owner),local);
            if ("STORED".equals(status)) {
                String market=CareerBoard.word((String)info.get("market"),300);
                String mark=(String)info.getOrDefault("warehouseMark","");
                if (!mark.isEmpty()) validateWarehouseMark(mark);
                if (local!=null && award.equals(local.get(1)) && "STORED".equals(local.get(3)) && market.equals(local.get(4))
                        && mark.equals(warehouseMark(local))) return ()->save.put(ownerKey(owner),local);
                // Keep the locator even before the original cargo stack is available on this device.
                return ()->save.put(ownerKey(owner),List.of(owner,award,"","STORED",market,mark));
            }
            return ()->save.put(ownerKey(owner),List.of(owner,award,"AWAY","SEALED"));
        }
        String pather=(String)info.getOrDefault("pather","");
        boolean settledPather="yes".equals(info.get("patherApplied"));
        if (settledPather && pather.isEmpty()) throw new IllegalArgumentException("左径处置归档缺少原交付凭据");
        if (!pather.isEmpty() && (!"COMPLETE".equals(status)
                || !award.equals(NativePatherPlanetkiller.Handoff.read(CoopJson.parseObject(pather)).effect())))
            throw new IllegalArgumentException("左径交付归档与原件不一致");
        var selection=info.get("selection") instanceof Map<?,?> data
                ?NativePlanetkillerUse.Offer.read(coop.compat.CoopNexCommandLedger.map(data)):null;
        if (selection!=null && (!award.equals(selection.award()) || !"COMPLETE".equals(status)))
            throw new IllegalArgumentException("原版交付分支与原件不一致");
        return ()->{
            if ("READY".equals(status)) {
                var stack=originalStack(sector.getPlayerFleet().getCargo());
                if (stack==null) throw new IllegalStateException("未能重建行星杀手的唯一原货堆");
                save.put(ownerKey(owner),List.of(owner,award,stack,"READY"));
            } else if (selection!=null) {
                save.put(ownerKey(owner),List.of(owner,award,status,"SEALED","NATIVE",
                        coop.compat.CoopNexCommandLedger.json(selection.wire())));
            } else if (settledPather) {
                save.put(ownerKey(owner),List.of(owner,award,status,"SEALED","PATHER_DONE",pather));
            } else {
                save.put(ownerKey(owner),pather.isEmpty()?List.of(owner,award,status,"SEALED")
                        :List.of(owner,award,status,"SEALED",pather));
            }
        };
    }

    boolean turnIn(String player, CampaignFleetAPI fleet, int payment,
                   BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        return turnIn(player, fleet, payment, null, nativeTurnIn, nativeCompletion);
    }

    boolean turnIn(String player, CampaignFleetAPI fleet, int payment, NativePatherPlanetkiller.Handoff pather,
                   BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        return turnIn(player,fleet,payment,pather,null,nativeTurnIn,nativeCompletion);
    }

    boolean turnInSelected(String player, CampaignFleetAPI fleet, int payment, NativePlanetkillerUse.Offer selection,
                           BooleanSupplier nativeTurnIn, BooleanSupplier nativeCompletion) {
        return turnIn(player,fleet,payment,null,selection,nativeTurnIn,nativeCompletion);
    }

    private boolean turnIn(String player,CampaignFleetAPI fleet,int payment,NativePatherPlanetkiller.Handoff pather,
                           NativePlanetkillerUse.Offer selection,BooleanSupplier nativeTurnIn,BooleanSupplier nativeCompletion) {
        if (payment < 0) return false;
        var seal = ready(player, fleet);
        if (seal == null || pather != null && !pather.effect().equals(seal.get(1))
                || selection!=null && !selection.award().equals(seal.get(1))) return false;
        var cargo = fleet.getCargo();
        if (cargo.getCredits() == null || nativeCompletion.getAsBoolean()) return false;
        float before = cargo.getCredits().get();
        float expected = before + payment;
        if (!Float.isFinite(before) || !Float.isFinite(expected)
                || Math.round((double) expected) - Math.round((double) before) != payment) return false;

        CareerAssetCheckpoint.beginMutation();
        try {
            store(player, List.of(player, seal.get(1), seal.get(2), "STARTED"));
            boolean executed;
            boolean completed;
            try {
                executed = nativeTurnIn.getAsBoolean();
            } finally {
                completed = false;
                try {
                    completed = nativeCompletion.getAsBoolean()
                            && cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, new SpecialItemData(Items.PLANETKILLER, null)) == 0f
                            && cargo.getCredits().get() == expected;
                } finally {
                    // The stock rule can have applied one effect before another fails. Never run it twice.
                    if (completed && pather != null) {
                        store(player, List.of(player, seal.get(1), "COMPLETE", "SEALED", pather.saved()));
                    } else if (completed && selection!=null) {
                        store(player,List.of(player,seal.get(1),"COMPLETE","SEALED","NATIVE",
                                coop.compat.CoopNexCommandLedger.json(selection.wire())));
                    } else {
                        store(player, List.of(player, seal.get(1), completed ? "COMPLETE" : "REVIEW", "SEALED"));
                    }
                }
            }
            return executed && completed;
        } finally {
            CareerAssetCheckpoint.endMutation();
        }
    }

    String readyAward(String player, CampaignFleetAPI fleet) {
        var seal = ready(player, fleet);
        return seal == null ? null : (String) seal.get(1);
    }

    private List<?> ready(String player, CampaignFleetAPI fleet) {
        var seal=seal(player);
        if (seal==null || seal.size()!=4 || !"READY".equals(seal.get(3)) || fleet == null || !fleet.isAlive() || fleet.getBattle() != null) return null;
        var cargo = fleet.getCargo();
        return cargo != null && originalStack(cargo) == seal.get(2) ? seal : null;
    }

    NativePatherPlanetkiller.Handoff pendingPather(String player) {
        var seal=seal(player);
        if (seal==null || seal.size()!=5 || !"COMPLETE".equals(seal.get(2)) || !"SEALED".equals(seal.get(3))) return null;
        return NativePatherPlanetkiller.Handoff.read(CoopJson.parseObject((String) seal.get(4)));
    }

    void finishPather(String player, NativePatherPlanetkiller.Handoff handoff) {
        if (handoff.equals(pendingPather(player)))
            store(player,List.of(player,handoff.effect(),"COMPLETE","SEALED","PATHER_DONE",handoff.saved()));
    }

    private static CargoStackAPI originalStack(CargoAPI cargo) {
        return findOriginal(cargo,null);
    }

    private static CargoStackAPI findOriginal(CargoAPI cargo,String data) {
        if (quantity(cargo,data)!=1f) return null;
        var stacks = cargo.getStacksCopy();
        if (stacks == null) return null;
        CargoStackAPI stock = null;
        for (var stack : stacks) {
            var item = stack.isSpecialStack() ? stack.getSpecialDataIfSpecial() : null;
            if (item == null || !Items.PLANETKILLER.equals(item.getId()) || !Objects.equals(data,item.getData())) continue;
            if (stock != null || stack.getSize() != 1f || stack.getCargo() != cargo) return null;
            stock = stack;
        }
        return stock;
    }

    private record StorageVisit(String owner,String market,CargoAPI locker,CargoStackAPI beforeHold,CargoStackAPI beforeLocker) {}
    private static final Map<SectorAPI,StorageVisit> STORAGE_VISITS=new WeakHashMap<>();

    private static String warehouseMark(List<?> row) {return row.size()>=6?(String)row.get(5):"";}

    private static void validateWarehouseMark(String mark) {
        if (!mark.startsWith(WAREHOUSE_MARK) || mark.length()!=WAREHOUSE_MARK.length()+36
                || !UUID.fromString(mark.substring(WAREHOUSE_MARK.length())).toString().equals(mark.substring(WAREHOUSE_MARK.length())))
            throw new IllegalArgumentException("原件仓库凭据无效");
    }

    private static float quantity(CargoAPI cargo,String data) {
        return cargo==null?0f:cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL,new SpecialItemData(Items.PLANETKILLER,data));
    }

    private static CargoStackAPI storedOriginal(List<?> row,CargoAPI locker) {
        String mark=warehouseMark(row);
        if (!mark.isEmpty()) return findOriginal(locker,mark);
        var legacy=originalStack(locker);
        return legacy==row.get(2)?legacy:null;
    }

    static CareerBoard.Card storageCard(SectorAPI sector,String owner) {
        var row=savedSeal(sector.getPersistentData(),owner);
        if (row==null || !"STORED".equals(row.get(3))) return null;
        String marketId=(String)row.get(4);
        var market=sector.getEconomy()==null?null:sector.getEconomy().getMarket(marketId);
        var storage=market==null?null:market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
        boolean available=storage!=null && storedOriginal(row,storage.getCargo())!=null;
        String location=market==null?marketId:market.getName()+"（"+marketId+"）";
        String detail="原存放仓库 "+location+"。"+(available?"可从此仓库提取本人原件。":
                warehouseMark(row).isEmpty()?"旧档需核对留存的原货堆。":"等待核对该仓库内的原件凭据。");
        return CareerBoard.Card.of("planetkiller-original-locker",5,"行星杀手原仓",detail,owner,marketId,
                available?"可提取":"原件待核",CareerBoard.hash(detail),List.of());
    }

    static void openStorage(SectorAPI sector,String owner,MarketAPI market) {
        if (sector==null || owner==null) return;
        STORAGE_VISITS.remove(sector);
        var row=savedSeal(sector.getPersistentData(),owner);
        if (row==null || market==null || sector.getPlayerFleet()==null) return;
        var submarket=market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
        if (submarket==null) return;
        var hold=sector.getPlayerFleet().getCargo();
        var locker=submarket.getCargo();
        if (hold==null || locker==null) return;
        var inHold=originalStack(hold);
        if ("READY".equals(row.get(3)) && inHold==row.get(2) && quantity(locker,null)==0f)
            STORAGE_VISITS.put(sector,new StorageVisit(owner,market.getId(),locker,inHold,null));
        else if ("STORED".equals(row.get(3)) && row.get(4).equals(market.getId()) && quantity(hold,null)==0f) {
            var stored=storedOriginal(row,locker);
            String mark=warehouseMark(row);
            if (stored!=null && (mark.isEmpty() || quantity(hold,mark)==0f))
                STORAGE_VISITS.put(sector,new StorageVisit(owner,market.getId(),locker,null,stored));
        }
    }

    static CareerTradeReceipts.PlanetkillerStorageMove storageTransaction(SectorAPI sector,String owner,PlayerMarketTransaction transaction) {
        var visit=STORAGE_VISITS.remove(sector);
        if (visit==null || !visit.owner().equals(owner) || transaction.getMarket()==null
                || !visit.market().equals(transaction.getMarket().getId()) || transaction.getSubmarket()==null
                || !Submarkets.SUBMARKET_STORAGE.equals(transaction.getSubmarket().getSpecId())
                || transaction.getSubmarket().getCargo()!=visit.locker()) return null;
        var save=sector.getPersistentData();
        var row=savedSeal(save,owner);
        if (row==null || sector.getPlayerFleet()==null) return null;
        var hold=sector.getPlayerFleet().getCargo();
        var locker=visit.locker();
        var stored=originalStack(locker);
        CareerTradeReceipts.PlanetkillerStorageMove move=null;
        if ("READY".equals(row.get(3)) && visit.beforeHold()==row.get(2) && visit.beforeLocker()==null
                && quantity(transaction.getSold(),null)==1f && quantity(transaction.getBought(),null)==0f
                && quantity(hold,null)==0f && stored!=null) {
            String mark=WAREHOUSE_MARK+UUID.randomUUID();
            stored.getSpecialDataIfSpecial().setData(mark);
            if (findOriginal(locker,mark)!=stored) {
                stored.getSpecialDataIfSpecial().setData(null);
                mark="";
            } else move=new CareerTradeReceipts.PlanetkillerStorageMove(mark,true);
            save.put(ownerKey(owner),List.of(owner,row.get(1),stored,"STORED",visit.market(),mark));
            CareerAssetCheckpoint.notePlanetkiller(save,owner);
        } else if ("STORED".equals(row.get(3)) && visit.beforeHold()==null && visit.beforeLocker()!=null) {
            String mark=warehouseMark(row);
            String data=mark.isEmpty()?null:mark;
            var recovered=findOriginal(hold,data);
            if ((mark.isEmpty()?visit.beforeLocker()==row.get(2):quantity(hold,null)==0f)
                    && quantity(transaction.getBought(),data)==1f && quantity(transaction.getSold(),data)==0f
                    && quantity(locker,data)==0f && recovered!=null) {
                if (data!=null) recovered.getSpecialDataIfSpecial().setData(null);
                if (originalStack(hold)==recovered) {
                    save.put(ownerKey(owner),List.of(owner,row.get(1),recovered,"READY"));
                    CareerAssetCheckpoint.notePlanetkiller(save,owner);
                    if (data!=null) move=new CareerTradeReceipts.PlanetkillerStorageMove(mark,false);
                } else if (data!=null) recovered.getSpecialDataIfSpecial().setData(mark);
            }
        }
        openStorage(sector,owner,transaction.getMarket());
        return move;
    }
}
