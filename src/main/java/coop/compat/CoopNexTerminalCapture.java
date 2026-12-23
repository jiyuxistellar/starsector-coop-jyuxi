package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import java.util.*;

/** Fixed getter surface. Keeps a known native object until its final state is journalled. */
public final class CoopNexTerminalCapture {
    public static final String REFS="coop.nex.terminalRefs.v1";
    private record Kind(String type,String domain,String label,String outcome) { }
    private static final List<Kind> KINDS=List.of(
        new Kind("exerelin.campaign.intel.colony.ColonyExpeditionIntel","COLONY_EXPEDITION","殖民远征","getColonyOutcome"),
        new Kind("exerelin.campaign.intel.invasion.RespawnInvasionIntel","RESPAWN_INVASION","势力复兴入侵","getOutcome"),
        new Kind("exerelin.campaign.intel.invasion.InvasionIntel","INVASION","入侵","getOutcome"),
        new Kind("exerelin.campaign.intel.raid.NexRaidIntel","RAID","袭击","getOutcome"),
        new Kind("exerelin.campaign.intel.fleets.OffensiveFleetIntel","OFFENSIVE","进攻行动","getOutcome"),
        new Kind("exerelin.campaign.intel.groundbattle.GroundBattleIntel","GROUND_BATTLE","地面战","getOutcome"),
        new Kind("exerelin.campaign.intel.agents.CovertActionIntel","COVERT_ACTION","特工行动","getResult"),
        new Kind("exerelin.campaign.intel.merc.MercContractIntel","MERC_CONTRACT","佣兵合同",null),
        new Kind("exerelin.campaign.intel.rebellion.RebellionIntel","REBELLION","叛乱",null),
        new Kind("exerelin.campaign.intel.fleets.VengeanceFleetIntel","VENGEANCE","复仇舰队",null));
    private static Kind classify(Class<?> c){for(Kind k:KINDS)for(Class<?> t=c;t!=null;t=t.getSuperclass())if(t.getName().equals(k.type()))return k;return null;}
    public static List<String> nativeTypes(){return KINDS.stream().map(Kind::type).toList();}
    @SuppressWarnings("unchecked")
    public void capture(SectorAPI sector,CoopNexEventJournal journal)throws Exception {
        if(sector==null||sector.getIntelManager()==null)return;
        Map<String,Object> data=sector.getPersistentData();Object old=data.get(REFS);
        if(old==null){old=new LinkedHashMap<String,Object>();data.put(REFS,old);}
        if(!(old instanceof Map<?,?> raw)||raw.size()>1024)throw new IllegalStateException("invalid terminal object references");
        Map<String,Object> refs=(Map<String,Object>)raw;
        var current=sector.getIntelManager().getIntel();
        if(current==null||current.size()>4096)throw new IllegalStateException("intel scan cap");
        Set<Object> seen=Collections.newSetFromMap(new IdentityHashMap<>());
        for(IntelInfoPlugin intel:current){
            if(intel==null)continue;
            var kind=classify(intel.getClass());
            if(kind==null || "REBELLION".equals(kind.domain())
                    && (!(intel instanceof BaseIntelPlugin published) || !published.isPlayerVisible() || published.isHidden()))continue;
            seen.add(intel);
            String id=CoopNexStableIds.id(sector,intel,"NEXEND",()->{throw new IllegalStateException("persistent sector required");});
            if(!refs.containsKey(id)&&refs.size()>=1024)throw new IllegalStateException("terminal reference cap");
            refs.put(id,intel);
        }
        for(var e:new ArrayList<>(refs.entrySet())){
            if(!(e.getValue() instanceof IntelInfoPlugin intel))throw new IllegalStateException("invalid terminal intel reference");
            Kind kind=classify(intel.getClass());if(kind==null)throw new IllegalStateException("unknown saved terminal type");
            // Removal/ending is not proof of completion. Unknown results never award anything.
            if(!intel.isEnded())continue;
            Object result="REBELLION".equals(kind.domain())?rebellionResult(intel)
                    :kind.outcome()==null?null:CoopNexNativeCommands.invoke(intel,kind.outcome());
            if(result!=null&&!(result instanceof Enum<?>))throw new IllegalStateException("invalid native outcome");
            journal.append(kind.domain(),e.getKey(),kind.label(),result==null?"已结束；未提供可审计的公开结果":((Enum<?>)result).name());
            refs.remove(e.getKey());
        }
        seen.addAll(refs.values());CoopNexStableIds.prune(sector,"NEXEND",seen);
    }

    public static Enum<?> rebellionResult(IntelInfoPlugin intel) {
        try {
            Class<?> type=Class.forName("exerelin.campaign.intel.rebellion.RebellionIntel");
            if (!type.isInstance(intel)) return null;
            var field=type.getDeclaredField("result");
            if (field.trySetAccessible() && field.get(intel) instanceof Enum<?> result) return result;
            return null;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }
}
