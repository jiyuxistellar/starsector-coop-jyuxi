package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.CoopJson;
import java.util.Map;
import static coop.compat.CoopNexCommandLedger.json;

/** Debit and reverse one approved ground support shot on the actual guest-owned member. */
final class NexShipReadiness {
    static final String KIND="NEX_GROUND_SHIP_CR";
    static final int SCALE=10000;
    private NexShipReadiness() {}

    static boolean valid(String id,String item,String payload,int qty) {
        return id.matches("nex-fire\\.[a-f0-9-]{36}\\.(cost|refund)") && item!=null && !item.isBlank() && item.length()<=128
                && "ignisPluvia".equals(payload) && Math.abs((long)qty)>0 && Math.abs((long)qty)<=SCALE
                && (qty<0)==id.endsWith(".cost");
    }
    static String apply(CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        String raw=receipts.get(effect.id());
        Map<String,Object> prior=raw==null?Map.of():CoopJson.parseObject(raw);
        if (raw!=null && !hash.equals(prior.get("hash"))) return "REVIEW";
        if ("APPLIED".equals(prior.get("state"))) return "APPLIED";
        if (fleet==null || fleet.getFleetData()==null) return "WAIT";
        FleetMemberAPI member=null;
        for (var ship:fleet.getFleetData().getMembersListCopy()) if (effect.item().equals(ship.getId())) {
            if (member!=null) return "REVIEW";
            member=ship;
        }
        boolean refund=effect.quantity()>0;
        if (member==null || member.getRepairTracker()==null) return refund ? "WAIT" : "REFUSED";
        var tracker=member.getRepairTracker();
        int now=Math.round(tracker.getBaseCR()*SCALE);
        int after;
        if (raw!=null) {
            after=((Number)prior.get("after")).intValue();
            if (now==after) { receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLIED"))); return "APPLIED"; }
            if (now!=((Number)prior.get("before")).intValue()) return "REVIEW";
        } else {
            if (!refund && (fleet.getBattle()!=null || tracker.isMothballed() || member.getHullSpec()==null
                    || Math.round(tracker.getCR()*SCALE)<-effect.quantity() || now< -effect.quantity())) return "REFUSED";
            if (refund) {
                String debitId=effect.id().substring(0,effect.id().length()-7)+".cost";
                var debit=new CareerTransfers.Effect(debitId,effect.player(),KIND,effect.item(),effect.payload(),-effect.quantity());
                var done=CoopJson.parseObject(receipts.getOrDefault(debitId,"{}"));
                if (!"APPLIED".equals(done.get("state")) || !CareerBoard.hash(json(debit.wire())).equals(done.get("hash"))) return "REVIEW";
            }
            after=refund ? Math.min(Math.max(now,Math.round(tracker.getMaxCR()*SCALE)),now+effect.quantity()) : now+effect.quantity();
            receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLYING","before",now,"after",after)));
        }
        if (after!=now) tracker.applyCREvent((after-now)/(float)SCALE,effect.id(),refund?"退还地面支援整备度":"火雨天降");
        if (Math.round(tracker.getBaseCR()*SCALE)!=after) return "REVIEW";
        receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLIED")));
        return "APPLIED";
    }
}
