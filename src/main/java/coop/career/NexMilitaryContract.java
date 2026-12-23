package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry;
import com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.colony.CoopRaidOutcomeSync;
import exerelin.campaign.intel.missions.Nex_DisruptIndustry;
import exerelin.campaign.intel.missions.Nex_TacticallyBombardColony;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;

final class NexMilitaryContract {
    private static final VarHandle BOMBARD = NexMissionSite.field(TacticallyBombardColony.class,"market",MarketAPI.class);
    private static final VarHandle DISRUPT = NexMissionSite.field(BaseDisruptIndustry.class,"market",MarketAPI.class);
    private static final VarHandle INDUSTRY = NexMissionSite.field(BaseDisruptIndustry.class,"industry",Industry.class);
    private static final VarHandle DAYS = NexMissionSite.field(BaseDisruptIndustry.class,"disruptDays",int.class);

    static boolean supported(BaseHubMission m) {
        return m.getClass() == Nex_DisruptIndustry.class || m.getClass() == Nex_TacticallyBombardColony.class;
    }
    static boolean initial(BaseHubMission m) {
        return m instanceof Nex_DisruptIndustry && m.getCurrentStage()==BaseDisruptIndustry.Stage.DISRUPT
                || m instanceof Nex_TacticallyBombardColony && m.getCurrentStage()==TacticallyBombardColony.Stage.BOMBARD;
    }
    static MarketAPI target(BaseHubMission m) {
        if (m instanceof Nex_DisruptIndustry) return (MarketAPI) DISRUPT.get(m);
        if (m instanceof Nex_TacticallyBombardColony) return (MarketAPI) BOMBARD.get(m);
        return null;
    }
    static boolean matches(SectorAPI sector, BaseHubMission m, Map<String,Object> terms, MarketAPI market) {
        return initial(m) && NativePassengerContracts.beforeDeadline(m)
                && market != null && target(m)==market && sector.getEconomy().getMarket(market.getId())==market
                && market.isInEconomy() && !market.isPlanetConditionMarketOnly() && market.getFactionId().equals(terms.get("targetFaction"))
                && m.getPerson()!=null && m.getPerson().getFaction()!=null
                && (!(m instanceof Nex_TacticallyBombardColony) || m.getPerson().getFaction().isHostileTo(market.getFaction()));
    }
    static Industry industry(BaseHubMission m) { return m instanceof Nex_DisruptIndustry ? (Industry) INDUSTRY.get(m) : null; }
    static String barQuote(BaseHubMission m) {
        var target=target(m);
        var person=m.getPerson();
        if(!supported(m) || m.isMissionCreationAborted() || !m.isBarEvent() || target==null || target.getId()==null
                || target.getFactionId()==null || person==null || person.getFaction()==null || person.getFaction().getId()==null)return null;
        var industry=industry(m);
        if(m instanceof Nex_DisruptIndustry && (industry==null || industry.getId()==null || target.getIndustry(industry.getId())!=industry))return null;
        return CareerBoard.hash(coop.compat.CoopNexCommandLedger.json(List.of(m.getMissionId(),target.getId(),target.getFactionId(),
                person.getFaction().getId(),industry==null?"":industry.getId(),industry==null?0:(int)DAYS.get(m),m.getCreditsReward(),m.getXPReward())));
    }
    static boolean raid(BaseHubMission m, MarketAPI market, CoopRaidOutcomeSync.Outcome outcome) {
        if (m instanceof Nex_TacticallyBombardColony) return outcome.kind()==CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL;
        if (outcome.kind()!=CoopRaidOutcomeSync.Kind.RAID_DISRUPT) return false;
        var target=industry(m);
        if (target==null || market.getIndustry(target.getId())!=target) return false;
        int days=(int)DAYS.get(m);
        return days>0 && target.getDisruptedDays()>=days && outcome.industries().stream()
                .anyMatch(i->target.getId().equals(i.industryId()) && i.disruptedDays()>=days);
    }
    static String description(BaseHubMission m) {
        var market=target(m);
        if (market==null) return "";
        var industry=industry(m);
        return industry==null ? " · 在 "+market.getName()+" 实施战术轰炸"
                : " · 在 "+market.getName()+" 瘫痪 "+industry.getCurrentName()+"（突袭 "+DAYS.get(m)+" 天或由本人特工破坏）";
    }
}
