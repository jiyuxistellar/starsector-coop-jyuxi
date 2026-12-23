package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.RepLevel;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Persists the original roll and target. Re-reading a receipt never rolls another reputation change. */
final class AgentStandingReceipt {
    static final String KIND="AGENT_PERSONAL_STANDING";
    private AgentStandingReceipt(){}
    static String key(String order,String actor,String faction){
        return "agent.standing."+CareerBoard.hash(json(List.of(order,actor,faction)));
    }
    record Terms(String order,String faction,float roll,boolean absolute,RepLevel best,RepLevel worst,RepLevel limit) {
        Terms{
            CareerBoard.word(order,160);CareerBoard.word(faction,100);
            if(!Float.isFinite(roll)||Math.abs(roll)>2f||"player".equals(faction))throw new IllegalArgumentException("agent standing");
        }
        String wire(){return json(List.of(order,faction,Float.toHexString(roll),absolute?1:0,label(best),label(worst),label(limit)));}
        private static String label(RepLevel level){return level==null?"":level.name();}
        private static RepLevel level(Object s){return "".equals(s)?null:RepLevel.valueOf((String)s);}
        static Terms read(String payload){
            var row=(List<?>)CoopJson.parseObject("{\"v\":"+payload+"}").get("v");
            if(row.size()!=7 || !(row.get(3) instanceof Long mode) || mode<0 || mode>1)throw new IllegalArgumentException("agent standing terms");
            return new Terms((String)row.get(0),(String)row.get(1),Float.parseFloat((String)row.get(2)),mode==1,level(row.get(4)),level(row.get(5)),level(row.get(6)));
        }
        float target(float standing) {
            if(absolute)return Math.max(-1f,Math.min(1f,roll));
            float to=Math.max(-1f,Math.min(1f,standing+roll));
            if(limit!=null && roll<0)to=Math.min(standing,Math.max(floor(limit),to));
            if(limit!=null && roll>0)to=Math.max(standing,Math.min(ceiling(limit),to));
            if(best!=null)to=Math.min(to,ceiling(best));
            if(worst!=null)to=Math.max(to,floor(worst));
            return to;
        }
        static float ceiling(RepLevel level){return level.isNegative()?-level.getMin()-.01f:level.getMax();}
        static float floor(RepLevel level){return level.isPositive()?level.getMin()+.01f:-level.getMax();}
    }
    static boolean valid(String id,String item,String payload,int quantity){
        if(quantity!=1 || !item.isEmpty() || !id.matches("agent\\.standing\\.[a-f0-9-]{36}"))return false;
        try{return Terms.read(payload)!=null;}catch(RuntimeException invalid){return false;}
    }
    static String apply(CareerTransfers.Effect e,String hash) {
        var terms=Terms.read(e.payload());
        if(!e.id().equals(key(terms.order,e.player(),terms.faction)))return "REFUSED";
        var sector=Global.getSector();
        if(sector==null || sector.getFaction(terms.faction)==null)return "WAIT";
        float before=sector.getPlayerFaction().getRelationship(terms.faction);
        float raw=terms.target(before)-before;
        if(!terms.absolute && !exerelin.campaign.DiplomacyManager.haveRandomRelationships("player",terms.faction)){
            float bounded=exerelin.utilities.NexUtilsReputation.getClampedRelationshipDelta("player",terms.faction,raw);
            raw=raw>0?Math.max(0,Math.min(raw,bounded)):Math.min(0,Math.max(raw,bounded));
        }
        return CoopPersonalReputation.applyFaction(sector,e.player(),e.id(),hash,terms.faction,raw,null);
    }
}
