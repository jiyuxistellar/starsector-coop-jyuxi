package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.*;

/** Authenticated host authorizes a fixed inventory delta. The affected client applies it to its actual fleet. */
final class CareerTransfers {
    record Effect(String id,String player,String kind,String item,String payload,int quantity){
        Effect{
            CareerBoard.word(id,210);CareerBoard.word(player,160);CareerBoard.bounded(payload,24000);CareerBoard.bounded(item,240);
            if (quantity == 0 || Math.abs((long) quantity) > 100000000) throw new IllegalArgumentException("asset delta");
            var research = AcademyResearchEffects.rule(kind);
            boolean validKind = research != null ? research.validator().allows(id, item, payload, quantity)
                    : allowsOtherEffect(id, kind, item, payload, quantity);
            if (!validKind)
                throw new IllegalArgumentException("asset delta");
        }
        Map<String,Object> wire(){return Map.of("id",id,"player",player,"asset",kind,"item",item,"payload",payload,"qty",quantity);}
        static Effect parse(Map<String,Object> m){
            return new Effect((String)m.get("id"),(String)m.get("player"),(String)m.get("asset"),(String)m.get("item"),
                    (String)m.get("payload"),Math.toIntExact(((Number)m.get("qty")).longValue()));
        }
    }
    private static boolean allowsOtherEffect(String id, String kind, String item, String payload, int quantity) {
        if (kind == null) return false;
        return switch (kind) {
            case "CREDITS", "COMMODITY", "WEAPON", "FIGHTER", "STORY" -> true;
            case "SHIP" -> quantity == 1 && !payload.isBlank();
            case "SPECIAL" -> quantity == 1 && !item.isBlank();
            case "XP" -> quantity > 0 && item.isEmpty() && payload.isEmpty();
            case CoopZigguratRecovery.KIND -> quantity == 1 && !payload.isBlank()
                    && !CoopZigguratRecovery.proof(payload, item).isEmpty();
            case CoopZigguratBlackmail.KIND -> CoopZigguratBlackmail.valid(item, payload, quantity);
            case NativeZigguratPatrolChoice.KIND -> NativeZigguratPatrolChoice.valid(item, payload, quantity);
            case NativeZigguratPatrolChoice.RESIGNATION_REPUTATION ->
                    NativeZigguratPatrolChoice.validResignation(id, item, payload, quantity);
            case NativeZigguratPatrolChoice.PATROL_REPUTATION ->
                    NativeZigguratPatrolChoice.validStanding(id, item, payload, quantity);
            case NativeGileadBook.KIND -> NativeGileadBook.valid(item, payload, quantity);
            case NativeHesperusReply.KIND -> NativeHesperusReply.valid(item, payload, quantity);
            case NativeSensorTask.REPUTATION -> NativeSensorTask.validReputation(item, payload, quantity);
            case NativeProcurementHandoff.DEBIT -> NativeProcurementHandoff.validDebit(item, payload, quantity);
            case NexGuestMobileBounties.REP -> NexGuestMobileBounties.validReputation(item, payload, quantity);
            case NativeIndustryOutputs.SPECIAL -> NativeIndustryOutputs.validSpecial(item, payload, quantity);
            case CoopGuestMilitaryBountyStanding.KIND -> CoopGuestMilitaryBountyStanding.valid(id, item, payload, quantity);
            default -> false;
        };
    }

    private final Map<String,String> effects, results, receipts;
    private final NativePlanetkillerOwnership planetkiller;
    CareerTransfers(Map<String,Object> save,String scope){
        effects=CareerBoard.table(save,"effects");results=CareerBoard.table(save,"effectResults");
        receipts=CareerBoard.table(save,"receipts."+CareerBoard.hash(scope));
        planetkiller = new NativePlanetkillerOwnership(save, scope);
    }
    void queue(Effect effect){
        queueInto(effects, effect);
    }

    static void queue(Map<String, Object> save, Effect effect) {
        queueInto(CareerBoard.table(save, "effects"), effect);
    }

    private static void queueInto(Map<String, String> effects, Effect effect) {
        String raw=CoopNexCommandLedger.json(effect.wire());
        String existing=effects.get(effect.id);
        if(existing!=null&&!existing.equals(raw))throw new IllegalStateException("asset effect changed");
        if(existing==null){
            if(effects.size()>=65536)throw new IllegalStateException("asset journal capacity");
            effects.put(effect.id,raw);
        }
    }
    List<Effect> pending(String player){
        List<Effect> list=new ArrayList<>();
        for(var e:effects.entrySet())if(!results.containsKey(e.getKey())){
            var effect=Effect.parse(CoopJson.parseObject(e.getValue()));
            if(effect.player.equals(player))list.add(effect);
            if(list.size()==8)break;
        }
        return list;
    }
    boolean isQueued(String id) {
        return effects.containsKey(id);
    }

    String status(String id){return results.getOrDefault(id,"PENDING");}

    void retryZiggurat(Effect effect) {
        if (CoopZigguratRecovery.KIND.equals(effect.kind()) && Set.of("REVIEW","REFUSED").contains(status(effect.id()))
                && CoopNexCommandLedger.json(effect.wire()).equals(effects.get(effect.id())))
            results.remove(effect.id());
    }
    void acknowledge(String player,String id,String status){
        if(!Set.of("APPLIED","REFUSED","REVIEW").contains(status))return;
        var raw=effects.get(id);if(raw==null||!Effect.parse(CoopJson.parseObject(raw)).player.equals(player))return;
        results.putIfAbsent(id,status);
    }
    String apply(String player,Effect effect,CampaignFleetAPI fleet){
        if(!player.equals(effect.player))return "REFUSED";
        String hash=CareerBoard.hash(CoopNexCommandLedger.json(effect.wire()));
        var research = AcademyResearchEffects.rule(effect.kind);
        if (research != null) return research.applicator().apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(CoopZigguratRecovery.KIND)) return CoopZigguratRecovery.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NexGuestMobileBounties.REP)) return NexGuestMobileBounties.applyReputation(effect, hash, fleet, receipts);
        if (effect.kind.equals(CoopGuestMilitaryBountyStanding.KIND)) return CoopGuestMilitaryBountyStanding.apply(effect, hash, fleet);
        if (effect.kind.equals(CoopZigguratBlackmail.KIND)) return CoopZigguratBlackmail.spend(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeZigguratPatrolChoice.KIND)) return NativeZigguratPatrolChoice.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeZigguratPatrolChoice.RESIGNATION_REPUTATION))
            return NativeZigguratPatrolChoice.applyResignation(effect, hash, fleet);
        if (effect.kind.equals(NativeZigguratPatrolChoice.PATROL_REPUTATION))
            return NativeZigguratPatrolChoice.applyStanding(effect, hash, fleet);
        if (effect.kind.equals("XP")) return applyExperience(effect, hash, fleet);
        if (effect.kind.equals(NativeSensorTask.REPUTATION)) return NativeSensorTask.applyReputation(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeHesperusReply.KIND)) return NativeHesperusReply.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeGileadBook.KIND)) return NativeGileadBook.apply(effect, hash, fleet, receipts);
        String previous=receipts.get(effect.id);
        if(previous!=null){
            var row=CoopJson.parseObject(previous);
            if(!hash.equals(row.get("hash")))return "REVIEW";
            String state=(String)row.get("state");
            if(!state.equals("APPLYING"))return state;
            if(fleet!=null&&Float.compare(balance(fleet,effect),Float.parseFloat((String)row.get("after")))==0){
                receipts.put(effect.id,CoopNexCommandLedger.json(Map.of("hash",hash,"state","APPLIED")));return "APPLIED";
            }
            return "REVIEW";
        }
        if(fleet==null||fleet.getCargo()==null||fleet.getFleetData()==null)return "WAIT";
        if (NativeProcurementHandoff.DEBIT.equals(effect.kind)
                && !NativeProcurementHandoff.localDebitAvailable(effect, fleet)) return "REFUSED";
        float before=balance(fleet,effect),after=before+effect.quantity;
        if (before == 1f && alreadyHasUniqueAsset(fleet, effect)) {
            receipts.put(effect.id, CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
            return "APPLIED";
        }
        if(!Float.isFinite(before)||!Float.isFinite(after)||after<0||after==before
                || isStockPlanetkiller(effect) && before != 0f
                ||effect.kind.equals("SHIP")&&before!=0)return "REFUSED";
        // The native wallet stores a float. Its whole-credit change must match the authorized amount.
        if ("CREDITS".equals(effect.kind) && Math.round((double) after) - Math.round((double) before) != effect.quantity)
            return "REFUSED";
        if (NativeProcurementHandoff.DEBIT.equals(effect.kind)
                && Math.round((double) after) - Math.round((double) before) != effect.quantity) return "REFUSED";
        receipts.put(effect.id,CoopNexCommandLedger.json(Map.of("hash",hash,"state","APPLYING","after",Float.toString(after))));
        var cargo=fleet.getCargo();
        switch(effect.kind){
            case "CREDITS" -> cargo.getCredits().add(effect.quantity);
            case "STORY" -> {
                var stats=com.fs.starfarer.api.Global.getSector().getPlayerStats();
                if(effect.quantity<0)stats.spendStoryPoints(-effect.quantity,false,null,false,0f,
                        effect.payload.isEmpty() ? "联机殖民地远征" : effect.payload);
                else stats.addStoryPoints(effect.quantity);
            }
            case "COMMODITY", NativeProcurementHandoff.DEBIT -> {
                if(effect.quantity<0)cargo.removeCommodity(effect.item,-effect.quantity);else cargo.addCommodity(effect.item,effect.quantity);
            }
            case "WEAPON" -> {if(effect.quantity<0)cargo.removeWeapons(effect.item,-effect.quantity);else cargo.addWeapons(effect.item,effect.quantity);}
            case "FIGHTER" -> {if(effect.quantity<0)cargo.removeFighters(effect.item,-effect.quantity);else cargo.addFighters(effect.item,effect.quantity);}
            case "SPECIAL" -> cargo.addSpecial(special(effect), effect.quantity);
            case NativeIndustryOutputs.SPECIAL -> cargo.addSpecial(NativeIndustryOutputs.special(effect), effect.quantity);
            case "SHIP" -> coop.rewards.CoopSharedRewardService.deliverCareerShip(fleet,effect.item,effect.payload);
            default -> throw new IllegalArgumentException("asset kind");
        }
        String result=Float.compare(balance(fleet,effect),after)==0?"APPLIED":"REVIEW";
        if (isStockPlanetkiller(effect) && "APPLIED".equals(result)) planetkiller.record(effect, fleet);
        receipts.put(effect.id,CoopNexCommandLedger.json(Map.of("hash",hash,"state",result)));
        return result;
    }

    boolean turnInRecoveredPlanetkiller(String player, CampaignFleetAPI fleet, int payment,
                                         java.util.function.BooleanSupplier nativeTurnIn,
                                         java.util.function.BooleanSupplier nativeCompletion) {
        return planetkiller.turnIn(player, fleet, payment, nativeTurnIn, nativeCompletion);
    }

    boolean deliveredRecoveredPlanetkiller(String player, String id) {
        var raw = effects.get(id);
        if (raw == null || !"APPLIED".equals(status(id))) return false;
        var effect = Effect.parse(CoopJson.parseObject(raw));
        return player.equals(effect.player()) && NativePlanetkillerOwnership.recoveredAward(effect);
    }

    String readyRecoveredPlanetkiller(String player, CampaignFleetAPI fleet) { return planetkiller.readyAward(player, fleet); }

    NativePatherPlanetkiller.Handoff preparePather(String player, CampaignFleetAPI fleet, SectorAPI sector,
            SectorEntityToken target, PersonAPI contact) {
        String award = planetkiller.readyAward(player, fleet);
        return award == null ? null : NativePatherPlanetkiller.contact(sector, award, target, contact);
    }

    boolean turnInPather(String player, CampaignFleetAPI fleet, NativePatherPlanetkiller.Handoff handoff,
            java.util.function.BooleanSupplier nativeTurnIn, java.util.function.BooleanSupplier nativeCompletion) {
        return planetkiller.turnIn(player, fleet, 0, handoff, nativeTurnIn, nativeCompletion);
    }

    NativePatherPlanetkiller.Handoff pendingPather(String player) { return planetkiller.pendingPather(player); }

    void finishPather(String player, NativePatherPlanetkiller.Handoff handoff) { planetkiller.finishPather(player, handoff); }

    private String applyExperience(Effect effect, String hash, CampaignFleetAPI fleet) {
        var sector = com.fs.starfarer.api.Global.getSector();
        var stats = sector == null ? null : sector.getPlayerStats();
        if (stats == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        String saved = receipts.get(effect.id);
        if (saved != null) {
            var row = CoopJson.parseObject(saved);
            if (!hash.equals(row.get("hash"))) return "REVIEW";
            String state = (String) row.get("state");
            if (!"APPLYING".equals(state)) return state;
            if (stats.getXP() != Long.parseLong((String) row.get("after"))) return "REVIEW";
        } else {
            long bonus = stats.getBonusXPUsed(effect.quantity);
            long expected = Math.addExact(stats.getXP(), Math.addExact(effect.quantity, bonus));
            receipts.put(effect.id, CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLYING",
                    "after", Long.toString(expected))));
            stats.addXP(effect.quantity, null, false, true, false);
            if (stats.getXP() != expected) return "REVIEW";
        }
        stats.levelUpIfNeeded();
        receipts.put(effect.id, CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }

    private static boolean alreadyHasUniqueAsset(CampaignFleetAPI fleet, Effect effect) {
        if (effect.kind.equals("SPECIAL")) return Items.JANUS.equals(effect.item) && effect.payload.isEmpty() || isStockPlanetkiller(effect);
        if (!effect.kind.equals("SHIP")) return false;
        var ship = CoopJson.parseObject(effect.payload);
        if (!"SHIP".equals(ship.get("kind")) || !effect.item.equals(ship.get("memberId"))) return false;
        return fleet.getFleetData().getMembersListCopy().stream().anyMatch(member ->
                effect.item.equals(member.getId()) && member.getHullSpec() != null
                        && member.getHullSpec().getHullId().equals(ship.get("hull")));
    }

    private static SpecialItemData special(Effect effect) {
        return new SpecialItemData(effect.item, effect.payload.isEmpty() ? null : effect.payload);
    }

    private static boolean isStockPlanetkiller(Effect effect) {
        return "SPECIAL".equals(effect.kind) && Items.PLANETKILLER.equals(effect.item) && effect.payload.isEmpty();
    }

    private static float balance(CampaignFleetAPI fleet,Effect e){
        CargoAPI cargo=fleet.getCargo();
        return switch(e.kind){
            case "CREDITS" -> cargo.getCredits().get();
            case "STORY" -> com.fs.starfarer.api.Global.getSector().getPlayerStats().getStoryPoints();
            case "COMMODITY", NativeProcurementHandoff.DEBIT -> cargo.getCommodityQuantity(e.item);
            case "WEAPON" -> cargo.getNumWeapons(e.item);
            case "FIGHTER" -> cargo.getNumFighters(e.item);
            case "SPECIAL" -> cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, special(e));
            case NativeIndustryOutputs.SPECIAL -> cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, NativeIndustryOutputs.special(e));
            case "SHIP" -> (float)fleet.getFleetData().getMembersListCopy().stream()
                    .filter(m->e.item.equals(m.getId())).count();
            default -> throw new IllegalArgumentException("asset kind");
        };
    }
}
