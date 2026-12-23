package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.intel.misc.HypershuntIntel;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import java.util.function.Function;
import static coop.compat.CoopNexCommandLedger.json;

/** One native hypershunt repair, one cargo hold and the stock five-day repair timer. */
final class HypershuntRepairs {
    static final String PREFIX = "hypershunt.repair.", KIT = "HYPERSHUNT_MATERIALS";
    static final int METALS = 20000, RARE = 5000, CREW = 1000;
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Function<String, CampaignFleetAPI> fleets;
    private final Map<String,String> work;

    HypershuntRepairs(SectorAPI sector, CareerTransfers transfers, Function<String,CampaignFleetAPI> fleets) {
        this.sector = sector;
        this.transfers = transfers;
        this.fleets = fleets;
        work = CareerBoard.table(sector.getPersistentData(), "hypershuntRepairs");
    }
    static String key(SectorAPI sector, SectorEntityToken site) {
        if (site == null || !site.isAlive() || !Entities.CORONAL_TAP.equals(site.getCustomEntityType())) return null;
        String key = CoopWorldIdentityRegistry.entityKey(site);
        return key != null && !key.isBlank() && key.length() <= 198 && CoopWorldIdentityRegistry.resolveEntity(sector,key) == site ? key : null;
    }
    static boolean open(SectorEntityToken site) {
        if (site == null || !site.isAlive() || site.getMemoryWithoutUpdate() == null) return false;
        var m = site.getMemoryWithoutUpdate();
        return Entities.CORONAL_TAP.equals(site.getCustomEntityType()) && m.getBoolean("$defenderFleetDefeated")
                && !m.getBoolean("$hasDefenders") && !m.getBoolean("$usable");
    }
    private static boolean near(CampaignFleetAPI fleet, SectorEntityToken site) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null && NativeCareerMissions.near(fleet, site);
    }
    List<CareerBoard.Card> cards(String actor) {
        var result = new ArrayList<CareerBoard.Card>();
        for (var entry : work.entrySet()) {
            var row = CoopJson.parseObject(entry.getValue());
            String id = (String) row.get("id");
            boolean refund = "REFUND".equals(row.get("phase"));
            var effect = kit(id, actor, entry.getKey(), refund ? 1 : -1);
            if (!actor.equals(row.get("actor")) || !Set.of("REVIEW", "REFUSED").contains(transfers.status(effect.id()))) continue;
            result.add(CareerBoard.Card.of(PREFIX + "receipt." + id, 5, "日冕分流器 · 原材料回执",
                    "保留原金属及稀有金属两项记录", actor, entry.getKey(), "等待核对", json(row),
                    List.of(new CareerBoard.Choice("RECHECK", "重新核对原材料操作"))));
        }
        var fleet = fleets.apply(actor);
        if (fleet == null || sector.getIntelManager() == null) return result;
        for (var intel : sector.getIntelManager().getIntel(HypershuntIntel.class)) {
            if (!(intel instanceof HypershuntIntel marker) || marker.isEnded() || marker.isHidden()) continue;
            var site = marker.getEntity();
            if (!open(site) || !near(fleet,site)) continue;
            String key = key(sector, site);
            if (key == null || work.containsKey(key)) continue;
            result.add(CareerBoard.Card.of(PREFIX+CareerBoard.hash(key),5,"修复日冕分流器",
                    "交付 20000 金属、5000 稀有金属，需有 1000 名船员在舰。",actor,key,"可修复",key,
                    List.of(new CareerBoard.Choice("REPAIR","由本人舰队交付材料"))));
        }
        return result;
    }
    String execute(String actor,CareerBoard.Card card,String choice) {
        if ("RECHECK".equals(choice) && actor.equals(card.owner()) && cards(actor).contains(card)) {
            var row = CoopJson.parseObject(work.get(card.target()));
            var effect = kit((String) row.get("id"), actor, card.target(), "REFUND".equals(row.get("phase")) ? 1 : -1);
            return transfers.recheck(effect) ? "已提交原材料回执核对" : "材料回执已变化";
        }
        if (!"REPAIR".equals(choice) || !actor.equals(card.owner()) || !cards(actor).contains(card)) return "设施、执行人或位置已变化";
        String id = UUID.randomUUID().toString();
        work.put(card.target(), json(Map.of("actor",actor,"id",id,"phase","PAY")));
        advance();
        return "已登记本人交付，正在核对材料";
    }
    void advance() {
        for (String key : List.copyOf(work.keySet())) {
            var row = CoopJson.parseObject(work.get(key));
            var site = CoopWorldIdentityRegistry.resolveEntity(sector,key);
            String actor = (String) row.get("actor"), id = (String) row.get("id");
            var debit = kit(id,actor,key,-1);
            if ("PAY".equals(row.get("phase"))) {
                if (!transfers.isQueued(debit.id()) && (!open(site) || !near(fleets.apply(actor),site))) {work.remove(key);continue;}
                transfers.queue(debit);
                String status = transfers.status(debit.id());
                if ("REFUSED".equals(status)) {work.remove(key);continue;}
                if (!"APPLIED".equals(status)) continue;
                row.put("phase",open(site) ? "BUILD" : "REFUND");
                work.put(key,json(row));
            }
            if ("BUILD".equals(row.get("phase"))) {
                if (site == null || !key.equals(key(sector,site))) {row.put("phase","REFUND");work.put(key,json(row));}
                else {
                    var m = site.getMemoryWithoutUpdate();
                    if (!m.getBoolean("$usable")) {
                        m.set("$beingRepaired",true,5f);
                        m.set("$usable",true);
                    }
                    if (m.getBoolean("$usable")) work.remove(key);
                    continue;
                }
            }
            if ("REFUND".equals(row.get("phase"))) {
                var refund = kit(id,actor,key,1);
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) work.remove(key);
            }
        }
    }
    private static CareerTransfers.Effect kit(String id,String actor,String key,int sign) {
        return new CareerTransfers.Effect("shunt."+id+(sign < 0 ? ".debit" : ".refund"),actor,KIT,"",key,sign);
    }
    static boolean valid(String id,String item,String key,int sign) {
        return item.isEmpty() && !key.isBlank() && key.length() <= 198 && Math.abs(sign) == 1
                && id.matches("shunt\\.[a-f0-9-]{36}\\."+(sign < 0 ? "debit" : "refund"));
    }
    static String move(Map<String,Object> book, CareerTransfers.Effect effect, CampaignFleetAPI fleet,
                       String raw, String legacy) {
        var cargo = fleet.getCargo();
        int metalsDelta = effect.quantity() * METALS, rareDelta = effect.quantity() * RARE;
        float metals, rare;
        var prior = raw != null ? CoopJson.parseObject(raw) : legacy == null ? Map.<String,Object>of() : CoopJson.parseObject(legacy);
        if (raw != null || "APPLYING".equals(prior.get("state"))) {
            metals = Float.parseFloat((String) prior.get("metals"));
            rare = Float.parseFloat((String) prior.get("rare"));
        } else {
            boolean charge = effect.quantity() < 0;
            if (charge && (!near(fleet,CoopWorldIdentityRegistry.resolveEntity(Global.getSector(),effect.payload()))
                    || cargo.getCrew() < CREW)) return "REFUSED";
            metals = cargo.getCommodityQuantity(Commodities.METALS);
            rare = cargo.getCommodityQuantity(Commodities.RARE_METALS);
        }
        if (!validDelta(metals,metalsDelta) || !validDelta(rare,rareDelta)) return "REFUSED";
        var quantities = Map.<String,Object>of("metals", Float.toHexString(metals), "rare", Float.toHexString(rare));
        if (raw == null) {
            CareerAssetCheckpoint.record(book,effect,"RETRY",quantities);
        }
        try {
            if (!adjust(cargo,Commodities.METALS,metals,metalsDelta) || !adjust(cargo,Commodities.RARE_METALS,rare,rareDelta))
                return "REVIEW";
        } catch (RuntimeException | LinkageError interrupted) {
            coop.util.CoopLog.warn(HypershuntRepairs.class,"Native hypershunt material purchase requires readback",interrupted);
            return "REVIEW";
        }
        return CareerAssetCheckpoint.record(book,effect,"APPLIED",quantities);
    }
    static boolean validDelta(float before,int delta) {
        return Float.isFinite(before) && before >= 0 && before+delta >= 0 && (before+delta)-before == delta;
    }
    private static boolean adjust(CargoAPI cargo,String item,float before,int delta) {
        float now = cargo.getCommodityQuantity(item), after = before+delta;
        if (now == after) return true;
        if (now != before) return false;
        if (delta < 0) cargo.removeCommodity(item,-delta); else cargo.addCommodity(item,delta);
        return cargo.getCommodityQuantity(item) == after;
    }
}
