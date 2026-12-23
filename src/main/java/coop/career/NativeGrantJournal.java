package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import coop.net.CoopJson;
import java.util.Map;
import java.util.function.DoubleSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Only a synchronous, unchanged readback can authorize another attempt. A later
 * matching total alone cannot attribute an ambiguous change to this operation. */
final class NativeGrantJournal {
    private NativeGrantJournal() {}

    private static String prior(Map<String,String> book,String id,String hash) {
        String raw=book.get(id);
        if(raw==null)return "NEW";
        try {
            var r=CoopJson.parseObject(raw);
            if(!hash.equals(r.get("hash")))return "REVIEW";
            return switch((String)r.get("state")){
                case "RETRY_NATIVE" -> "NEW";
                case "GRANTED" -> "GRANTED";
                case "APPLIED" -> "APPLIED";
                case "REFUSED" -> "REFUSED";
                default -> "REVIEW";
            };
        } catch(RuntimeException invalid){return "REVIEW";}
    }

    private static String mark(Map<String,String> book,String id,String hash,String state,String before,String after) {
        book.put(id,json(Map.of("state",state,"hash",hash,"before",before,"after",after)));
        return state.equals("RETRY_NATIVE")?"PENDING":state;
    }

    static String experience(Map<String,String> book,CareerTransfers.Effect grant,String hash,CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        var stats=sector==null?null:sector.getPlayerStats();
        if(stats==null||fleet==null||sector.getPlayerFleet()!=fleet)return "WAIT";
        String id=grant.id(),state=prior(book,id,hash);
        if(!state.equals("NEW")&&!state.equals("GRANTED"))return state;
        CareerAssetCheckpoint.beginMutation();
        try{
            if(state.equals("NEW")){
                long xp=stats.getXP(),reserve=stats.getBonusXp(),used=stats.getBonusXPUsed(grant.quantity());
                if(xp<0||used<0||reserve<0)return "REVIEW";
                long expected=Math.addExact(xp,Math.addExact(grant.quantity(),used));
                String before=xp+"/"+reserve,after=expected+"/"+(reserve-used);
                mark(book,id,hash,"CALLING",before,after);
                try {stats.addXP(grant.quantity(),null,false,true,false);}
                catch(RuntimeException|LinkageError failure){
                    // Observe before another reward or a normal XP change can touch this counter.
                    String actual=stats.getXP()+"/"+stats.getBonusXp();
                    mark(book,id,hash,after.equals(actual)?"GRANTED":before.equals(actual)?"RETRY_NATIVE":"REVIEW",before,after);
                    throw failure;
                }
                String actual=stats.getXP()+"/"+stats.getBonusXp();
                if(!actual.equals(after) && !(used>reserve && stats.getXP()==expected))return mark(book,id,hash,actual.equals(before)?"RETRY_NATIVE":"REVIEW",before,after);
                mark(book,id,hash,"GRANTED",before,after);
            }
            // XP and a possible level-up are separate irreversible writes.
            var row=CoopJson.parseObject(book.get(id));
            String before=(String)row.get("before"),after=(String)row.get("after");
            if(before==null||after==null||!hash.equals(row.get("hash")))return "REVIEW";
            mark(book,id,hash,"LEVELING",before,after);
            stats.levelUpIfNeeded();
            return mark(book,id,hash,"APPLIED",before,after);
        } finally {CareerAssetCheckpoint.endMutation();}
    }

    static String supplies(Map<String,String> book,CareerTransfers.Effect grant,String hash,CampaignFleetAPI fleet) {
        String id=grant.id(),state=prior(book,id,hash);
        if(!state.equals("NEW"))return state.equals("GRANTED")?"REVIEW":state;
        if(fleet==null||fleet.getFleetData()==null||fleet.getCargo()==null||fleet.getBattle()!=null)return "WAIT";
        var cargo=fleet.getCargo();
        DoubleSupplier read=()->cargo.getCommodityQuantity(grant.item());
        float before=CareerAssetCheckpoint.readBack(read),after=before+grant.quantity();
        if(!Float.isFinite(before))return "WAIT";
        if(!CareerAssetCheckpoint.validCargoDelta(before,grant.quantity()))return "REVIEW";
        String a=Float.toHexString(before),b=Float.toHexString(after);
        CareerAssetCheckpoint.beginMutation();
        try{
            mark(book,id,hash,"CALLING",a,b);
            try {cargo.addCommodity(grant.item(),grant.quantity());}
            catch(RuntimeException|LinkageError failure) {
                mark(book,id,hash,observed(read,before,after),a,b);
                throw failure;
            }
            return mark(book,id,hash,observed(read,before,after),a,b);
        }finally{CareerAssetCheckpoint.endMutation();}
    }
    private static String observed(DoubleSupplier read,float before,float after){
        float actual=CareerAssetCheckpoint.readBack(read);
        return actual==after?"APPLIED":actual==before?"RETRY_NATIVE":"REVIEW";
    }
}
