package coop.career;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleEntityId;
import coop.util.CoopLog;

import java.util.*;

/** Reassign a share of a native regional award after its original listener credits the local wallet. */
final class CoopRegionalBountySettlement {
    private static final Map<BattleAPI, Pending> PENDING=new WeakHashMap<>();
    private static Receipt current;

    private record Losses(CoopEncounterRounds.Casualties proof, CampaignFleetAPI fleet,
                          List<CoopRegionalBounties.Quote> offers, Map<String, CoopRegionalBounties.Loss> original,
                          Map<String, CoopBattleEntityId> sources) { }
    private record Pending(SectorAPI sector, LinkedHashMap<List<String>,Losses> reports) { }

    private static final class Receipt {
        final BattleAPI battle;
        final Pending pending;
        final Map<String,CoopRegionalBounties.NativeAward> previous;
        final CargoAPI wallet;
        final float before;
        final Map<CampaignFleetAPI,Set<String>> nativeLosses=new IdentityHashMap<>();
        Receipt(BattleAPI battle, Pending pending,CargoAPI wallet,Map<String,CoopRegionalBounties.NativeAward> previous) {
            this.battle=battle;this.pending=pending;this.wallet=wallet;this.previous=previous;
            before=wallet.getCredits().get();
        }
    }

    private CoopRegionalBountySettlement() { }

    static void reserve(SectorAPI sector,BattleAPI battle,CoopEncounterRounds.Casualties proof, CampaignFleetAPI fleet,
                        List<CoopRegionalBounties.Quote> offers, Map<String, CoopRegionalBounties.Loss> original,
                        Map<String, CoopBattleEntityId> sources) {
        if (battle==null || offers.isEmpty() || sources.values().stream().allMatch(id -> proof.authority().equals(id.playerId()))) return;
        PENDING.entrySet().removeIf(entry -> entry.getValue().sector!=sector || entry.getKey()!=battle && entry.getKey().isDone());
        if (PENDING.size() >= 32 && !PENDING.containsKey(battle)) return;
        var pending=PENDING.computeIfAbsent(battle,unused -> new Pending(sector,new LinkedHashMap<>()));
        if (pending.sector==sector && pending.reports.size()<512)
            pending.reports.putIfAbsent(List.of(proof.round(),proof.target()),new Losses(proof,fleet,offers,original,Map.copyOf(sources)));
    }

    static void observe(BattleAPI battle) {
        var receipt=current;
        if (receipt==null || receipt.battle!=battle || !receipt.nativeLosses.isEmpty()) return;
        try {
            var side=battle.getNonPlayerSideSnapshot();
            if (side==null) return;
            for (var target:receipt.pending.reports.values()) {
                if (receipt.nativeLosses.containsKey(target.fleet) || side.stream().noneMatch(f -> target.fleet==f)) continue;
                var ids=new HashSet<String>();
                for (var member:Misc.getSnapshotMembersLost(target.fleet)) if(member!=null && member.getId()!=null) ids.add(member.getId());
                if (!ids.isEmpty()) receipt.nativeLosses.put(target.fleet,Set.copyOf(ids));
            }
        } catch (RuntimeException | LinkageError unavailable) {
            receipt.nativeLosses.clear();
            CoopLog.warn(CoopRegionalBountySettlement.class,"Native regional award losses could not be reconciled",unavailable);
        }
    }

    static void run(SectorAPI sector,BattleAPI battle,Runnable action) {
        var reports=PENDING.get(battle);
        if (current!=null || reports==null || reports.sector!=sector) {action.run();return;}
        Receipt receipt=null;
        try {
            var fleet=sector.getPlayerFleet();
            if (fleet!=null && fleet.getCargo()!=null && fleet.getCargo().getCredits()!=null)
                receipt=new Receipt(battle,reports,fleet.getCargo(),CoopRegionalBounties.nativeAwards(sector,issuers(reports)));
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopRegionalBountySettlement.class,"Native regional wallet was unavailable",unavailable);
        }
        current=receipt;
        try { action.run(); }
        finally {
            current=null;
            if (receipt!=null && !receipt.nativeLosses.isEmpty()) {
                PENDING.remove(battle);
                try { settle(receipt); }
                catch(RuntimeException | LinkageError unavailable) {
                    CoopLog.warn(CoopRegionalBountySettlement.class,"Native regional award could not be split",unavailable);
                }
            }
        }
    }

    private static Set<String> issuers(Pending pending) {
        var ids=new HashSet<String>();
        for (var entry:pending.reports.values()) for (var quote:entry.offers) ids.add(quote.id());
        return ids;
    }

    private static void settle(Receipt receipt) {
        var budget=new HashMap<String,Integer>();
        var fraction=new HashMap<String,Float>();
        var awards=CoopRegionalBounties.nativeAwards(receipt.pending.sector,issuers(receipt.pending));
        for (var entry:awards.entrySet()) {
            var existing=receipt.previous.get(entry.getKey());
            var award=entry.getValue();
            if (existing!=null && existing.receipt()==award.receipt() || award.payment()<1
                    || !Float.isFinite(award.fraction()) || award.fraction()<=0f || award.fraction()>1f) continue;
            budget.put(entry.getKey(),award.payment());fraction.put(entry.getKey(),award.fraction());
        }
        var credits=receipt.wallet.getCredits();
        float nativeAfter=credits.get();
        long total=budget.values().stream().mapToLong(Integer::longValue).sum();
        if (total<=0 || !Float.isFinite(nativeAfter) || !Float.isFinite(receipt.before) || nativeAfter-receipt.before<total) return;
        var save=receipt.pending.sector.getPersistentData();
        for (var loss:receipt.pending.reports.values()) {
            var ids=receipt.nativeLosses.get(loss.fleet);
            var proof=CoopEncounterRounds.casualties(save,loss.proof.round(),loss.proof.target());
            if (proof==null || ids==null || !proof.authority().equals(loss.proof.authority())) continue;
            var verified=new LinkedHashMap<>(loss.sources);
            verified.keySet().retainAll(ids);
            var payable=loss.offers.stream().filter(offer -> budget.containsKey(offer.id())).toList();
            CoopRegionalBounties.record(save,proof,payable,loss.original,verified,proof.authority(),fraction,shares -> {
                if (shares.entrySet().stream().anyMatch(e -> e.getValue()>budget.getOrDefault(e.getKey(),0))) return false;
                int due=shares.values().stream().reduce(0,Math::addExact);
                float before=credits.get(), after=before-due;
                if (!Float.isFinite(before) || after<0f || before-after!=due) return false;
                credits.subtract(due);
                if (Float.compare(credits.get(),after)!=0) return false;
                shares.forEach((issuer,amount) -> awards.get(issuer).keep().accept(budget.merge(issuer,-amount,Integer::sum)));
                return true;
            });
        }
    }
}
