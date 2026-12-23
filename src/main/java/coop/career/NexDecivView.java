package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;

/** Stable planet identity and only the native economic fields needed by an on-site visitor. */
final class NexDecivView {
    static final String P="$nex_decivEvent_", EPOCH="$coopDecivOffer", VERSION="$coopDecivRevision";
    static final Set<String> TYPES=Set.of("barter","bomb","refugees","raid","foundColony");
    private NexDecivView() {}
    static boolean eligibleSite(SectorEntityToken t) {
        var market=t==null?null:t.getMarket();
        return market!=null && t.isAlive() && market.getPrimaryEntity()==t && market.isPlanetConditionMarketOnly()
                && market.hasCondition(Conditions.DECIVILIZED);
    }
    static SectorEntityToken localSite(SectorAPI s) {
        var ui=s.getCampaignUI();
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        var site=dialog==null?null:dialog.getInteractionTarget();
        return eligibleSite(site)?site:null;
    }
    static String key(SectorEntityToken t) {
        if (t==null || t.getId()==null || t.getId().isBlank())return "";
        try {String key=CoopWorldIdentityRegistry.entityKey(t);return key==null?"":key;}
        catch(IllegalArgumentException ambiguous){return "";}
    }
    static boolean stockChoice(SectorEntityToken t,String option) {
        if (!"nex_decivEvent_accept".equals(option) || !eligibleSite(t) || key(t).isEmpty())return false;
        var mem=t.getMarket().getMemoryWithoutUpdate();
        String type=mem.getString(P+"type");
        return type!=null && TYPES.contains(type) && mem.getBoolean(P+"hasEvent");
    }
    static void write(SectorAPI sector,Map<String,Object> body) {
        body.put("decivVersion",1);
        var key=key(localSite(sector));if(!key.isEmpty() && key.length()<=240)body.put("decivSite",key);
    }
    static boolean commodity(String id) {
        return id!=null && id.length()<=120 && !id.isBlank() && Global.getSettings().getAllCommoditySpecs().stream().anyMatch(spec->id.equals(spec.getId()));
    }
    record Terms(String type,String give,int amount,String take,int cost) {
        Terms {
            if (type == null || !TYPES.contains(type)) throw new IllegalArgumentException("Invalid native terms");
            boolean giveValid=type.equals("foundColony") ? give.isEmpty() && amount==0 : commodity(give) && amount>0 && amount<=100000;
            boolean takeValid=Set.of("refugees","raid","foundColony").contains(type) ? take.isEmpty() && cost==0 : commodity(take) && cost>0 && cost<=100000;
            if(!giveValid || !takeValid)
                throw new IllegalArgumentException("Invalid native terms");
        }
        static Terms read(MemoryAPI mem) {
            String type=mem.getString(P+"type");
            if(!mem.getBoolean(P+"hasEvent") || type==null || !TYPES.contains(type))return null;
            boolean free=Set.of("refugees","raid","foundColony").contains(type);
            boolean colony=type.equals("foundColony");
            try{return new Terms(type,colony?"":mem.getString(P+"giveItem"),colony?0:Math.toIntExact(mem.getLong(P+"giveCount")),
                    free?"":mem.getString(P+"takeItem"),free?0:Math.toIntExact(mem.getLong(P+"takeCount")));}
            catch(IllegalArgumentException|ArithmeticException|NullPointerException ex){return null;}
        }
        Map<String,Object> wire(){return Map.of("type",type,"give",give,"amount",amount,"take",take,"cost",cost);}
        static Terms parse(Map<String,Object> r){return new Terms((String)r.get("type"),(String)r.get("give"),
                Math.toIntExact(((Number)r.get("amount")).longValue()),(String)r.get("take"),Math.toIntExact(((Number)r.get("cost")).longValue()));}
        void apply(MemoryAPI m,float ttl) {
            m.set(P+"type",type,ttl);
            if (!give.isEmpty()) {m.set(P+"giveItem",give,ttl);m.set(P+"giveCount",amount,ttl);}
            else {m.unset(P+"giveItem");m.unset(P+"giveCount");}
            if(cost>0){m.set(P+"takeItem",take,ttl);m.set(P+"takeCount",cost,ttl);}
            else {m.unset(P+"takeItem");m.unset(P+"takeCount");}
        }
    }
    static void apply(SectorAPI sector,Map<String,Object> r) {
        var site=localSite(sector);
        if(site==null || !key(site).equals(r.get("site")) || !(r.get("version") instanceof Number rev))return;
        var mem=site.getMarket().getMemoryWithoutUpdate();
        if(rev.longValue()<1 || rev.longValue()<mem.getLong(VERSION))return;
        float ttl=Float.parseFloat((String)r.get("days"));
        if(!Float.isFinite(ttl) || ttl<=0 || ttl>365.01f)return;
        if(!"true".equals(r.get("available")) && !"false".equals(r.get("available")))return;
        boolean active="true".equals(r.get("available"));
        if(active) Terms.parse(r).apply(mem,ttl);
        mem.set(P+"hasEvent",active,ttl);
        mem.set(VERSION,rev.longValue(),ttl);
    }
}
