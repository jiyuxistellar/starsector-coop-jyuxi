package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.colony.CoopRaidOutcomeSync;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** The market that was actually hit, the accepted industry object and the sender must all match. */
final class NativeRaidAssignments {
    private static final VarHandle DISRUPT = field(BaseDisruptIndustry.class,"market",MarketAPI.class);
    private static final VarHandle INDUSTRY = field(BaseDisruptIndustry.class,"industry",Industry.class);
    private static final VarHandle DAYS = field(BaseDisruptIndustry.class,"disruptDays",int.class);
    private static final VarHandle BOMBARD = field(TacticallyBombardColony.class,"market",MarketAPI.class);
    private final SectorAPI sector;
    private final Map<String,String> journal;
    private final CareerTransfers transfers;
    NativeRaidAssignments(SectorAPI sector,CareerTransfers transfers) {
        this.sector=sector;
        this.transfers=transfers;
        journal=CareerBoard.table(sector.getPersistentData(),"nativeRaidAssignments");
    }
    private static VarHandle field(Class<?> type,String name,Class<?> fieldType) {
        try { return MethodHandles.privateLookupIn(type,MethodHandles.lookup()).findVarHandle(type,name,fieldType); }
        catch(ReflectiveOperationException err) { throw new ExceptionInInitializerError(err); }
    }
    static boolean supported(Object mission) {
        return mission != null && Set.of(DisruptHeavyIndustry.class,DisruptSpaceport.class,TacticallyBombardColony.class).contains(mission.getClass());
    }
    private static boolean disruption(BaseHubMission m) { return m instanceof BaseDisruptIndustry; }
    private static MarketAPI target(BaseHubMission m) { return (MarketAPI)(disruption(m)?DISRUPT:BOMBARD).get(m); }
    private static boolean initial(BaseHubMission m) {
        return !m.isEnding() && !m.isEnded() && m.getResult()==null && (m.getCurrentStage() == BaseDisruptIndustry.Stage.DISRUPT
                || m.getCurrentStage() == TacticallyBombardColony.Stage.BOMBARD);
    }
    boolean locked(String id) { return journal.containsKey(id); }
    boolean assign(String id,BaseHubMission m,String actor) {
        if (!supported(m) || locked(id) || !initial(m) || !NativePassengerContracts.beforeDeadline(m)
                || sector.getListenerManager()==null) return false;
        var market=target(m);
        if(market==null || !market.isInEconomy() || sector.getEconomy().getMarket(market.getId())!=market || m.getPerson()==null) return false;
        String rep=CoopGuestMilitaryBountyStanding.nativeTerms(m);
        if(rep==null || m.getCreditsReward()<0 || m.getXPReward()<0) return false;
        journal.put(id,json(Map.of("actor",actor,"state","ACTIVE","market",market.getId(),"faction",market.getFactionId(),
                "credits",m.getCreditsReward(),"xp",m.getXPReward(),"rep",rep)));
        isolate(m);
        return true;
    }
    private void isolate(BaseHubMission m) {
        m.setCreditReward(0);m.setXPReward(0);m.setRepPersonChangesNone();m.setRepFactionChangesNone();m.setDoNotAutoAddPotentialContactsOnSuccess();
        var listeners=sector.getListenerManager();
        if(listeners!=null && listeners.hasListener(m)) listeners.removeListener(m);
    }
    static boolean matches(BaseHubMission m,MarketAPI market,CoopRaidOutcomeSync.Outcome outcome) {
        if (!supported(m) || !initial(m) || !NativePassengerContracts.beforeDeadline(m) || target(m)!=market
                || outcome.decivilized() || !market.getId().equals(outcome.marketId())) return false;
        if (!disruption(m)) return outcome.kind()==CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL;
        if (outcome.kind()!=CoopRaidOutcomeSync.Kind.RAID_DISRUPT) return false;
        var industry=(Industry)INDUSTRY.get(m);int days=(int)DAYS.get(m);
        return industry!=null && market.getIndustry(industry.getId())==industry && days>0 && industry.getDisruptedDays()>=days
                && outcome.industries().stream().anyMatch(row -> industry.getId().equals(row.industryId()) && row.disruptedDays()>=days);
    }
    void raid(String actor,MarketAPI market,CoopRaidOutcomeSync.Outcome outcome,Map<String,IntelInfoPlugin> missions,Map<String,String> owners) {
        if (market==null || !market.isInEconomy() || !actor.equals(outcome.actingPlayerId())) return;
        for (String id : List.copyOf(journal.keySet())) {
            if (!actor.equals(owners.get(id)) || !(missions.get(id) instanceof BaseHubMission m)) continue;
            var r=CoopJson.parseObject(journal.get(id));
            if (!"ACTIVE".equals(r.get("state")) || !actor.equals(r.get("actor")) || !market.getFactionId().equals(r.get("faction"))
                    || !matches(m,market,outcome) || m.getPerson()==null || m.getPerson().getFaction()==null
                    || !(m instanceof DisruptSpaceport) && !m.getPerson().getFaction().isHostileTo(market.getFaction())) continue;
            r.put("witness",outcome.outcomeId());
            r.put("state","WITNESSED");journal.put(id,json(r));
            if (m instanceof BaseDisruptIndustry disrupt) disrupt.reportRaidToDisruptFinished(null,market,null,(Industry)INDUSTRY.get(m));
            else CoopDelayedMissionPursuit.run(sector,"tabo",actor,market.getFactionId(),
                    () -> ((TacticallyBombardColony)m).reportTacticalBombardmentFinished(null,market,null));
            complete(m);
            reconcile(missions,owners);
        }
    }
    private static void complete(BaseHubMission m) {
        m.setCurrentStage(disruption(m)?BaseDisruptIndustry.Stage.COMPLETED:TacticallyBombardColony.Stage.COMPLETED,null,null);
    }
    void reconcile(Map<String,IntelInfoPlugin> missions,Map<String,String> owners) {
        for (String id : List.copyOf(journal.keySet())) {
            var r=CoopJson.parseObject(journal.get(id));
            if ("DONE".equals(r.get("state")) || !(missions.get(id) instanceof BaseHubMission m) || !supported(m)) continue;
            String actor=(String)r.get("actor");
            if (!actor.equals(owners.get(id))) continue;
            boolean witness="WITNESSED".equals(r.get("state"));
            if (m.getResult()==null && initial(m)) {
                isolate(m);
                if (witness) complete(m); // old receipt already records the native action; never reroll its patrol
            }
            if(m.getResult()==null) continue;
            boolean ok=m.getResult().success;
            if (ok && !witness) continue;
            if (ok) for (String name:List.of("credits","xp")) {
                int qty=((Number)r.get(name)).intValue();
                if (qty>0) transfers.queue(new CareerTransfers.Effect("raidcontract."+id+"."+name,actor,name.toUpperCase(Locale.ROOT),"","",qty));
            }
            if(ok || "FAILED".equals(String.valueOf(m.getCurrentStage())))
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash("raidcontract."+id),actor,(String)r.get("rep"),ok);
            r.put("state","DONE");journal.put(id,json(r));
        }
    }
}
