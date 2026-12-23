package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import coop.combat.CoopBattleEntityId;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;
import java.util.function.Predicate;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.career.CoopCommissionBattleRewards.*;

/** Host values only. A disconnected combat authority cannot supply or replace these prices. */
public final class CoopDelegatedRewardBasis {
    private CoopDelegatedRewardBasis() {}
    static final String TERMS="delegatedKillTerms", ELIGIBLE="delegatedKillVictory";
    private static String hash(String data) {return CoopChecksum.sha256Text(data);}
    private static String pack(Map<String,Object> row) {
        String body=json(row);
        return hash(body)+body;
    }
    private static Map<String,Object> read(String value) {
        if (value==null || value.length()<=64 || !value.startsWith(hash(value.substring(64))))
            throw new IllegalStateException("未取得原场次的击杀凭据");
        return CoopJson.parseObject(value.substring(64));
    }
    private static String binding(Map<String,Object> save,String battle,String target,String actor,String host,String permit) {
        var round=CoopEncounterRounds.get(save,battle);
        if (round==null || !round.targets().contains(target) || !round.authority().equals(actor)
                || host.isBlank() || actor.equals(host) || permit.isBlank())
            throw new IllegalArgumentException("原战斗授权不一致");
        return hash(json(List.of(battle,round.parent(),round.encounter(),round.initiator(),target,
                actor,host,permit,round.players().stream().sorted().toList())));
    }
    private static void store(Map<String,Object> save,String name,String battle,String text) {
        var table=CareerBoard.table(save,name);
        String old=table.putIfAbsent(battle,text);
        if (old!=null && !old.equals(text)) throw new IllegalStateException("同一战斗的原始击杀依据冲突，保留旧件");
    }
    private static String number(float value) {
        if (!Float.isFinite(value) || value<0) throw new IllegalArgumentException("无效赏金数值");
        return Float.toHexString(value);
    }
    private static float amount(Object raw) {
        float v=Float.parseFloat((String)raw);
        if (!number(v).equals(raw)) throw new IllegalArgumentException("赏金数值损坏");
        return v;
    }
    public static void freeze(Map<String,Object> save,String battle,String target,String actor,String host,String permit,
                              DelegatedRewards rewards,float rate) {
        String identity=binding(save,battle,target,actor,host,permit);
        var members=new TreeMap<String,String>();
        rewards.commission.members().forEach((k,v)->members.put(k,v.name()));
        var losses=new TreeMap<String,List<String>>();
        rewards.victims.forEach((k,v)->losses.put(k,List.of(number(v.size()),number(v.points()))));
        var quotes=new ArrayList<List<?>>();
        for (var q:rewards.regional) quotes.add(List.of(q.id(),q.faction(),q.kind(),number(q.rate()),q.contactTerms()));
        store(save,TERMS,battle,pack(Map.of("binding",identity,"faction",rewards.commission.faction(),
                "rate",number(rate),"members",members,"losses",losses,"quotes",quotes,"commerce",rewards.commerce.name())));
    }
    private static String victory(Map<String,Object> save,String battle,String target,String actor) {
        var loss=CoopEncounterRounds.casualties(save,battle,target);
        var frozen=CoopRoundCommissionEligibility.atVictory(save,battle,target);
        if (loss==null || frozen==null || !actor.equals(loss.authority()) || !actor.equals(frozen.authority())
                || loss.campaignTimestamp()!=frozen.timestamp()) throw new IllegalStateException("原战斗损失或合同未核实");
        var contracts=new TreeMap<String,List<?>>();
        frozen.contracts().forEach((k,v)->contracts.put(k,List.of(v.id(),v.faction(),v.started())));
        return hash(json(List.of(battle,target,actor,loss.campaignTimestamp(),loss.memberIds().stream().sorted().toList(),contracts)));
    }
    /** Hostility is observed with the casualty confirmation, never recomputed on reconnect. */
    public static void witness(SectorAPI sector,String battle,String target,String actor,String host,String permit) {
        var save=sector.getPersistentData();
        var row=read(CareerBoard.table(save,TERMS).get(battle));
        var enemy=sector.getFaction((String)row.get("faction"));
        if (enemy==null || enemy.isPlayerFaction()) throw new IllegalStateException("原目标势力无法核实");
        witness(save,battle,target,actor,host,permit,id->Objects.requireNonNull(sector.getFaction(id)).isHostileTo(enemy));
    }
    static void witness(Map<String,Object> save,String battle,String target,String actor,String host,String permit,
                        Predicate<String> hostile) {
        var basis=CareerBoard.table(save,TERMS).get(battle);
        if (!binding(save,battle,target,actor,host,permit).equals(read(basis).get("binding")))
            throw new IllegalStateException("击杀报价与原场次不符");
        String victory=victory(save,battle,target,actor);
        var old=CareerBoard.table(save,ELIGIBLE).get(battle);
        if (old!=null) {
            var confirmed=read(old);
            if (!victory.equals(confirmed.get("loss")) || !hash(basis).equals(confirmed.get("terms")))
                throw new IllegalStateException("原始胜利凭据冲突");
            return;
        }
        var factions=CoopRoundCommissionEligibility.atVictory(save,battle,target).contracts().values().stream()
                .map(CoopRoundCommissionEligibility.Contract::faction).distinct().sorted().filter(hostile).toList();
        store(save,ELIGIBLE,battle,pack(Map.of("loss",victory,"terms",hash(basis),"hostile",factions)));
    }
    private record Original(DelegatedRewards values,Set<String> hostile,float rate) {}
    private static List<String> texts(Object list) {return ((List<?>)list).stream().map(String.class::cast).toList();}
    private static Original original(Map<String,Object> save,String battle,String target,String actor,String host,String permit) {
        var basis=CareerBoard.table(save,TERMS).get(battle);
        var row=read(basis);
        var verified=read(CareerBoard.table(save,ELIGIBLE).get(battle));
        if (!binding(save,battle,target,actor,host,permit).equals(row.get("binding"))
                || !hash(basis).equals(verified.get("terms")) || !victory(save,battle,target,actor).equals(verified.get("loss")))
            throw new IllegalStateException("击杀合同或损失已改变");
        var members=new TreeMap<String,HullSize>();
        ((Map<?,?>)row.get("members")).forEach((k,v)->members.put((String)k,HullSize.valueOf((String)v)));
        var losses=new TreeMap<String,CoopRegionalBounties.Loss>();
        ((Map<?,?>)row.get("losses")).forEach((k,v)->{
            var pair=(List<?>)v;
            losses.put((String)k,new CoopRegionalBounties.Loss(amount(pair.get(0)),amount(pair.get(1))));
        });
        var quotes=new ArrayList<CoopRegionalBounties.Quote>();
        for (var raw:(List<?>)row.get("quotes")) {
            var q=(List<?>)raw;
            quotes.add(new CoopRegionalBounties.Quote((String)q.get(0),(String)q.get(1),(String)q.get(2),
                    amount(q.get(3)),texts(q.get(4))));
        }
        var terms=new DelegatedRewards(new DelegatedTarget((String)row.get("faction"),members),losses,quotes,
                CoopCommerceRetaliation.Kind.valueOf((String)row.get("commerce")));
        return new Original(terms,Set.copyOf(texts(verified.get("hostile"))),amount(row.get("rate")));
    }
    public static boolean ready(Map<String,Object> save,String battle,String target,String actor,String host,String permit) {
        try {original(save,battle,target,actor,host,permit);return true;}
        catch(RuntimeException | LinkageError unavailable) {return false;}
    }
    public static void record(SectorAPI sector,String battle,String target,String actor,String host,String permit,
                              Map<String,CoopBattleEntityId> proof) {
        var save=sector.getPersistentData();
        var original=original(save,battle,target,actor,host,permit);
        var confirmed=CoopEncounterRounds.casualties(save,battle,target);
        var frozen=original.values();
        recordEligible(save,confirmed,frozen.commission.members(),proof,host,original.hostile()::contains,
                size->original.rate()*com.fs.starfarer.api.util.Misc.getSizeNum(size));
        CoopRegionalBounties.record(save,confirmed,CoopRegionalBounties.stillActive(sector,frozen.regional),
                frozen.victims,proof,"");
        CoopCommerceRetaliation.record(sector,confirmed,frozen.commerce,host,frozen.victims,proof);
    }
}
