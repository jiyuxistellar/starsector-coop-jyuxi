package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.*;

/** Native Academy data, artifact and VIP are mission flags. No tradable replacement is fabricated. */
final class ResearchCustody {
    static final String KEY="coop.career.research.v1";
    static final String VIP_FAILURE_ORIGINS="researchVipFailureOrigins";
    private final Map<String,Object> data;
    private final Map<String,String> saved;
    ResearchCustody(Map<String,Object> data){this.data=data;saved=CareerBoard.table(data,"research");}
    record Entry(String stage,String holder,String executor,String state,long version,long absent,boolean deliveryPending) {
        static Entry from(String raw){
            var m=CoopJson.parseObject(raw);
            return new Entry((String)m.get("stage"),(String)m.get("holder"),(String)m.get("executor"),
                    (String)m.get("state"),((Number)m.get("version")).longValue(),((Number)m.get("absent")).longValue(),
                    Long.valueOf(1).equals(m.get("deliveryPending")));
        }
        String wire(){return CoopNexCommandLedger.json(Map.of("stage",stage,"holder",holder,"executor",executor,
                "state",state,"version",version,"absent",absent,"deliveryPending",deliveryPending?1:0));}
    }
    Entry get(String id){var raw=saved.get(id);return raw==null?null:Entry.from(raw);}
    boolean deliveryPending(String id) {
        var entry = get(id);
        return entry != null && entry.deliveryPending;
    }
    private Entry put(String id,Entry entry){saved.put(id,entry.wire());return entry;}
    Entry observe(String id,String stage,boolean carrying,boolean acceptedNow,String actor){
        Entry p=get(id);
        if(p==null){
            String state=carrying?(acceptedNow?"HELD":"UNKNOWN"):"BEFORE";
            return put(id,new Entry(stage,state.equals("HELD")?actor:"",state.equals("HELD")?actor:"",state,1,0,false));
        }
        if(p.stage.equals(stage))return p;
        boolean acquired=carrying&&p.state.equals("BEFORE");
        return put(id,new Entry(stage,acquired?actor:p.holder,acquired?actor:p.executor,acquired?"HELD":p.state,p.version+1,p.absent,p.deliveryPending));
    }
    Entry presence(String id,boolean connected,long now){
        var p=get(id);if(p==null||!p.state.equals("HELD"))return p;
        long next=absentSince(p.absent,connected,now);
        if(next==p.absent)return p;
        return put(id,new Entry(p.stage,p.holder,p.executor,p.state,p.version+1,next,p.deliveryPending));
    }
    boolean canTake(Entry p,String actor,long now,long grace){
        return p!=null&&p.state.equals("HELD")&&!p.deliveryPending&&!actor.equals(p.holder)&&graceElapsed(p.absent,now,grace);
    }

    static long absentSince(long previous,boolean connected,long now){
        return connected?0:previous==0?Math.max(1,now):previous;
    }

    static boolean graceElapsed(long absent,long now,long grace){
        return absent>0&&now>=absent&&now-absent>=grace;
    }
    boolean take(String id,long version,String actor,long now,long grace){
        var p=get(id);if(p==null||version!=p.version||!canTake(p,actor,now,grace))return false;
        put(id,new Entry(p.stage,p.holder,actor,"ESCROW",version+1,0,false));return true;
    }

    boolean deliverable(Entry p,String actor) {
        return p!=null && carries(p) && !p.deliveryPending && p.executor.equals(actor);
    }

    boolean beginDelivery(String id, String actor) {
        var prior = get(id);
        if (!deliverable(prior, actor)) return false;
        put(id, new Entry(prior.stage, prior.holder, prior.executor, prior.state, prior.version+1, 0, true));
        return true;
    }

    /** Used only if the native adapter reports that it made no mutation. */
    void rejectDelivery(String id, String actor) {
        var prior = get(id);
        if (prior == null || !prior.deliveryPending || !actor.equals(prior.executor)) return;
        put(id, new Entry(prior.stage, prior.holder, prior.executor, prior.state, prior.version+1, 0, false));
    }

    /** Read back the same registered mission after a successful native callback or an interrupted save. */
    void confirmNativeDelivery(String id, String host, BaseHubMission mission) {
        var prior = get(id);
        if (prior == null || !carries(prior) || (!prior.deliveryPending && !host.equals(prior.executor))) return;
        var nativeStage = mission.getCurrentStage();
        boolean artifact = mission instanceof GADerelictArtifact && nativeStage == GADerelictArtifact.Stage.COMPLETED
                && (prior.stage.equals("RETURN_TO_ACADEMY") || prior.stage.equals("COMPLETED"));
        boolean vip = mission instanceof GADeliverVIP && nativeStage == GADeliverVIP.Stage.COMPLETED
                && (prior.stage.equals("DELIVER_VIP") || prior.stage.equals("COMPLETED"));
        boolean probe = mission instanceof GAProbePackage && nativeStage == GAProbePackage.Stage.COMPLETED
                && (prior.stage.equals("RETURN_TO_ACADEMY") || prior.stage.equals("COMPLETED"));
        if (!artifact && !vip && !probe) return;
        var result = mission.getResult();
        // RC8 sets the stage and success result before paying out. Ending follows the payout.
        if (result != null && result.success && (mission.isEnding() || mission.isEnded())) {
            put(id, new Entry("COMPLETED", prior.holder, prior.executor, "DELIVERED", prior.version+1, 0, false));
        }
    }

    /** Native surrender, expiry and decivilization all end the same passenger obligation. */
    Entry confirmNativeVipFailure(String id, GADeliverVIP mission) {
        var prior = get(id);
        if (prior == null || "FAILED".equals(prior.state) || "DELIVERED".equals(prior.state)) return prior;
        var stage = mission.getCurrentStage();
        if (stage != GADeliverVIP.Stage.FAILED && stage != GADeliverVIP.Stage.FAILED_DECIV) return prior;
        var result = mission.getResult();
        if (result == null || result.success || !(mission.isEnding() || mission.isEnded())) return prior;
        CareerBoard.table(data, VIP_FAILURE_ORIGINS).putIfAbsent(id, prior.wire());
        return put(id, new Entry(((GADeliverVIP.Stage) stage).name(), prior.holder, prior.executor,
                "FAILED", prior.version+1, 0, false));
    }

    void delivered(String id) {
        var prior = get(id);
        if (prior != null && carries(prior)) {
            put(id, new Entry(prior.stage, prior.holder, prior.executor, "DELIVERED", prior.version+1, 0, false));
        }
    }

    private static boolean carries(Entry entry) {
        return "HELD".equals(entry.state) || "ESCROW".equals(entry.state);
    }
}
