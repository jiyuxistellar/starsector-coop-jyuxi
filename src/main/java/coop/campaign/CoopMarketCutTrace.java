package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.combat.MutableStat;
import static coop.net.CoopCareerCutTrace.event;
import static coop.util.CoopCutTrace.tag;

/** Read only. Neither market value nor a shipping ceiling is an executed export price or quantity. */
final class CoopMarketCutTrace {
    private CoopMarketCutTrace(){}
    static void sample(String stage,String actor,String market,int iteration){
        if(!Boolean.getBoolean("coop.cutAudit"))return;
        try {
            var sector=Global.getSector();
            if(sector==null || sector.getEconomy()==null)return;
            if(market!=null)read(stage,actor,sector.getEconomy().getMarket(market),iteration);
            else for(var m:sector.getEconomy().getMarketsCopy())
                if(m!=null && m.isInEconomy() && m.isPlayerOwned())read(stage,actor,m,iteration);
        }catch(RuntimeException|LinkageError unavailable){
            event("MARKET_MISSING",()->"stage="+stage+" market="+tag(market));
        }
    }
    private static void read(String stage,String actor,MarketAPI m,int iteration){
        if(m==null)return;
        String ref="stage="+stage+" seat="+tag(actor)+" market="+tag(m.getId())+" iteration="+iteration
                +" stamp="+Global.getSector().getClock().getTimestamp();
        event("ESTIMATE",()->ref+" gross="+m.getGrossIncome()+" industry="+m.getIndustryIncome()
                +" upkeep="+m.getIndustryUpkeep()+" net="+m.getNetIncome()+" stability="+m.getStabilityValue()
                +" access="+m.getAccessibilityMod().computeEffective(0f)+" hazard="+m.getHazardValue());
        event("GOVERNOR",()->{
            var admin=m.getAdmin();
            if(admin==null)return ref+" admin=-";
            var skills=new java.util.TreeMap<String,Float>();
            for(var skill:admin.getStats().getSkillsCopy())if(skill.getLevel()>0)
                skills.put(tag(skill.getSkill().getId()),skill.getLevel());
            return ref+" admin="+tag(admin.getId())+" skills="+skills;
        });
        event("MODS",()->ref+" income="+mods(m.getIncomeMult())+" upkeep="+mods(m.getUpkeepMult()));
        for(var c:m.getCommoditiesCopy())if(c!=null && c.getMaxSupply()>0)event("EXPORT",()->{
            var d=c.getCommodityMarketData();
            var share=d==null?null:d.getMarketShareData(m);
            return ref+" commodity="+tag(c.getId())+" supply="+c.getMaxSupply()+" available="+c.getAvailable()
                    +" income="+c.getExportIncome()+" share="+(share==null?"na":share.getExportMarketShare())
                    +" value="+(d==null?"na":d.getMarketValue())+" price=na units=na";
        });
    }
    private static String mods(MutableStat stat){
        var values=new java.util.TreeMap<String,Float>();
        stat.getFlatMods().forEach((k,v)->values.put("flat."+tag(k),v.value));
        stat.getMultMods().forEach((k,v)->values.put("mult."+tag(k),v.value));
        stat.getPercentMods().forEach((k,v)->values.put("pct."+tag(k),v.value));
        return stat.getModifiedValue()+"/"+values;
    }
}
