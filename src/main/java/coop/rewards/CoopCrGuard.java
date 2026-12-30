package coop.rewards;

import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** G01 v1. No implicit migration: a save from before opt-in has no pending fees. */
public final class CoopCrGuard {
    private CoopCrGuard() {}
    public static final String KEY="coop.readinessItems.v1";
    static boolean enabled(){return Boolean.parseBoolean(System.getProperty("coop.crSettlementV1","true"));}
    // A legacy tactical callback also runs outside an attached campaign.
    // Advertise capability at handshake, create new items only for bound worlds.
    static boolean active(){
        if(!enabled())return traceActive(false,"DISABLED");
        if(com.fs.starfarer.api.Global.getSector()==null)return traceActive(false,"NO_SECTOR");
        var data=com.fs.starfarer.api.Global.getSector().getPersistentData();
        return traceActive(data!=null && data.get("coop.campaignId") instanceof String world && !world.isBlank()
                && data.get("coop.seedString") instanceof String seed && !seed.isBlank(),"WORLD_CHECK");
    }
    private static boolean traceActive(boolean active,String reason) {
        coop.presence.Flight.changeFlagForCr(reason,active);
        return active;
    }
    public static String version(String build){return enabled()?build+"+cr-ledger-1":build;}
    static void check(boolean ok){
        if(!ok)throw new IllegalStateException("战备核销证据不一致，请保留原档并核对原舰。");
    }
    static String hash(Object value){return CoopChecksum.sha256Text(json(value));}
    static String id(Map<String,String> row){
        return hash(List.of("BATTLE_CR_V1",row.get("campaign"),row.get("branch"),row.get("encounter"),
                row.get("session"),row.get("battle"),row.get("ledger"),row.get("owner"),row.get("member")));
    }
    static Map<String,String> rows(Map<String,Object> data){
        if(!data.containsKey(KEY))return Map.of();
        var result=new TreeMap<String,String>();
        if(!(data.get(KEY) instanceof Map<?,?> saved))throw new IllegalStateException("战备凭据不可读");
        saved.forEach((k,v)->result.put((String)k,(String)v));
        return result;
    }
    static Map<String,String> read(String id,String encoded){
        check(encoded!=null && encoded.length()>64);
        var row=new TreeMap<String,String>();
        CoopJson.parseObject(encoded.substring(64)).forEach((k,v)->row.put(k,(String)v));
        check(encoded.substring(0,64).equals(hash(row)) && id.equals(id(row)) && "1".equals(row.get("v")));
        return row;
    }
    static void save(Map<String,Object> data, Map<String,String> row){
        check(enabled());
        var all=new TreeMap<>(rows(data));
        String id=id(row),value=hash(row)+json(row);
        var prior=all.get(id);
        if(prior!=null){
            var old=read(id,prior);
            for(String key:List.of("origin","authority","producer","permit","role"))
                check(Objects.equals(old.get(key),row.get(key)));
            if("DONE".equals(old.get("state")))check(prior.equals(value));
        }
        if(value.equals(prior))return;
        all.put(id,value);
        data.put(KEY,new LinkedHashMap<>(all));
        check(all.equals(data.get(KEY)));
        trace("persisted",row,Objects.equals(row.get("campaign"),data.get("coop.campaignId")));
        CoopReturnAudit.persisted(row);
    }
    public static void beforeDirect(coop.session.CoopSessionState s,coop.net.CoopMessages.AllyBattleResult r,String payload){
        if(active())CoopCrLedger.beforeDirect(s,r,payload);
    }
    static boolean allowsRepair(Map<String,Object> data,String owner,String member){
        if(CoopCrLedger.unresolved(data,owner,member)){
            coop.presence.Flight.log("CR","REPAIR_GATE","CHANGE","HOLD","UNRESOLVED","","",owner,member);return false;}
        for(var entry:rows(data).entrySet()){
            var row=read(entry.getKey(),entry.getValue());
            if("OWNER".equals(row.get("role")) && owner.equals(row.get("owner")) && member.equals(row.get("member"))
                    && (!"DONE".equals(row.get("state")) || "EXTENDED".equals(row.get("verdict")))){
                if(coop.presence.Flight.on())coop.presence.Flight.log("CR","REPAIR_GATE","CHANGE","HOLD","OWNER_PENDING",row.get("ledger"),row.get("battle"),owner,member);
                return false;}
        }
        coop.presence.Flight.log("CR","REPAIR_GATE","CHANGE","INFO","CR_ONLY","","",owner,member);
        return true;
    }
    // Empty or destroyed-only outcomes have an ordinary tactical receipt but
    // no possible survivor fee. For all other outcomes require the *whole*
    // matching survivor set, not just one row with the same operation label.
    private static boolean bound(Map<String,Object> data,String side){
        if(!data.containsKey(side))return true;
        if(!(data.get(side) instanceof Map<?,?> pending))return false;
        for(var item:pending.entrySet()){
            if(!(item.getKey() instanceof String op)||!(item.getValue() instanceof String raw))return false;
            var loss=new CoopRewardJson.ObjectValue(raw);
            CoopRewardLossDelivery.validate(loss);
            if(!op.equals(loss.getString("ledger")))return false;
            var survivors=new CoopRewardJson.ObjectValue(loss.getString("payload")).getString("survivors");
            var expected=new HashSet<String>();
            if(!survivors.isEmpty())for(String line:survivors.split("\n"))
                expected.add(coop.campaign.CoopDelimited.split(line).get(0));
            for(var entry:rows(data).entrySet()){
                var part=read(entry.getKey(),entry.getValue());
                if(!op.equals(part.get("ledger")))continue;
                if(!Objects.equals(data.get("coop.campaignId"),part.get("campaign"))
                        ||!CoopCrLedger.origin(loss).equals(part.get("origin"))
                        ||!loss.getString("owner").equals(part.get("owner"))
                        ||!expected.remove(part.get("member")))return false;
            }
            if(!expected.isEmpty())return false;
        }
        return true;
    }
    public static boolean canResume(Map<String,Object> data){
        if(enabled()){
            try {
                // Never migrate a private experimental ledger into a v1 session.
                for(var entry:rows(data).entrySet()){
                    var row=read(entry.getKey(),entry.getValue());
                    if("EXTENDED".equals(row.get("verdict"))){
                        trace("resumeBlocked=UNSUPPORTED",row,Objects.equals(row.get("campaign"),data.get("coop.campaignId")));
                        return false;
                    }
                }
                return bound(data,CoopRewardLossDelivery.OUT)&&bound(data,CoopRewardLossDelivery.IN);
            } catch(RuntimeException badRecord){
                coop.util.CoopLog.warn(CoopCrGuard.class,"战备关联原单不可核对，请保留原档",badRecord);
                return false;
            }
        }
        try{verifyArchive(data);return true;}
        catch(RuntimeException ex){
            coop.util.CoopLog.warn(CoopCrGuard.class,"战备待核，无法关闭协议继续联机",ex);
            return false;
        }
    }
    public static void verifyArchive(Map<String,Object> data){
        canPublish(data);
        for(var entry:rows(data).entrySet()){
            String rowId=entry.getKey();
            var row=read(rowId,entry.getValue());
            try {CoopCrLedger.verifyComplete(data,row);}
            catch(RuntimeException failure){
                if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","CR_COMPLETION","CHECK","HOLD","COMPLETION_PROOF",
                        row.get("ledger"),row.get("battle"),row.get("owner"),row.get("member"),"ledgerId",coop.presence.Flight.hash("crRow",rowId),"status",coop.presence.Flight.code(row.get("state")));
                trace("saveBlocked=COMPLETION_PROOF",row,Objects.equals(row.get("campaign"),data.get("coop.campaignId")));
                throw failure;
            }
            if(coop.presence.Flight.on()) coop.presence.Flight.log("CR","CR_COMPLETION","CHECK","OK","PROOF_VERIFIED",
                    row.get("ledger"),row.get("battle"),row.get("owner"),row.get("member"),"ledgerId",coop.presence.Flight.hash("crRow",rowId),"status",coop.presence.Flight.code(row.get("state")));
        }
    }
    private static String tag(String value){
        return value==null?"missing":hash(value).substring(0,12);
    }
    private static String label(String value){
        return value!=null && value.matches("[A-Z_]{1,36}")?value:"unknown";
    }
    static String summary(Map<String,String> row,boolean campaign){
        String receipt=row.get("receipt");
        return " row="+tag(id(row))+" ledger="+tag(row.get("ledger"))+" owner="+tag(row.get("owner"))
                +" member="+tag(row.get("member"))+" round="+tag(row.get("battle"))
                +" campaign="+tag(row.get("campaign"))+" sameWorld="+campaign
                +" role="+label(row.get("role"))+" state="+label(row.get("state"))
                +" reason="+label(row.get("reason"))+" verdict="+label(row.get("verdict"))
                +" receipt="+(receipt==null?"MISSING":receipt.matches("[0-9a-f]{64}")?"FORMAT_OK":"INVALID");
    }
    static void trace(String event,Map<String,String> row,boolean campaign){
        try {coop.util.CoopLog.info(CoopCrGuard.class,"Coop CR "+event+summary(row,campaign));}
        catch(RuntimeException | LinkageError ignored){ /* Diagnostics never authorize or abort a write. */ }
    }
    // The original disjunction, in its original order. "campaign" and the
    // receipt reference have already been read by the caller. Do not re-test
    // an operand just to explain a short circuit.
    private static boolean publishable(String rowId,Map<String,String> row,boolean campaign,String receipt){
        String state=row.get("state");
        int first=!"DONE".equals(state) ? 1 : "EXTENDED".equals(row.get("verdict")) ? 2
                : !campaign ? 3 : receipt==null ? 4 : !receipt.matches("[0-9a-f]{64}") ? 5 : 6;
        if(coop.presence.Flight.on()){
            String reason=switch(first){
                case 1 -> "STATE_NOT_DONE";
                case 2 -> "EXTENDED";
                case 3 -> "CAMPAIGN_MISMATCH";
                case 4 -> "RECEIPT_MISSING";
                case 5 -> "RECEIPT_FORMAT";
                default -> "ROW_PASSED";
            };
            String skip="NOT_EVALUATED";
            coop.presence.Flight.log("CR","CR_PUBLISH_ROW","CHECK",first<6?"HOLD":"OK",reason,
                    row.get("ledger"),row.get("battle"),row.get("owner"),row.get("member"),
                    "ledgerId",coop.presence.Flight.hash("crRow",rowId),"status",coop.presence.Flight.code(state),"check",first==1?"FAIL":"PASS",
                    "decision",first<2?skip:first==2?"FAIL":"PASS",
                    "identityMatch",first<3?skip:first==3?"FAIL":"PASS",
                    "receiptSeen",first<4?skip:first==4?"MISSING":"PRESENT",
                    "validation",first<5?skip:first==5?"INVALID":"VALID");
        }
        return first==6;
    }
    public static void canPublish(Map<String,Object> data){
        boolean waiting=CoopRewardLossDelivery.waitingForOriginal(data);
        if(waiting) coop.presence.Flight.log("CR","CR_PUBLISH_GATE","CHECK","HOLD","WAIT_ORIGINAL","","","","","lookup","NOT_EVALUATED");
        check(!waiting);
        boolean unresolved=CoopCrLedger.unresolved(data,null,null);
        if(unresolved) coop.presence.Flight.log("CR","CR_PUBLISH_GATE","CHECK","HOLD","UNRESOLVED","","","","","lookup","NOT_EVALUATED");
        check(!unresolved);
        for(var entry:rows(data).entrySet()){
            String rowId=entry.getKey();
            var row=read(rowId,entry.getValue());
            boolean campaign=row.get("campaign").equals(data.get("coop.campaignId"));
            String receipt=row.get("receipt");
            if(!publishable(rowId,row,campaign,receipt)){
                trace("saveBlocked",row,campaign);
                check(false);
            }
        }
    }
}
