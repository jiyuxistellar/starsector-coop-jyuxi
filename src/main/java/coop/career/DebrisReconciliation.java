package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopJson;
import coop.util.CoopLog;
import java.util.*;
import java.util.function.LongSupplier;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * ROADMAP 1.1 §2.1.3. Legacy receipts cannot authorize a native roll.
 * New offers require a separate host journal, fleet binding and explicit paired confirmation.
 * This class deliberately exposes no switch to bypass that requirement.
 */
final class DebrisReconciliation {
    private static final String REVIEW="RECONCILING";
    private static final String BLOCKED="BLOCKED";
    private static final String CANCEL="coopDebrisCancel";
    private final Map<String,String> host, local;
    private final String actor;
    private final SharedDebrisSalvage snapshots;
    private final LongSupplier clock;

    DebrisReconciliation(SectorAPI sector,String actor,LongSupplier clock) {
        this.actor=actor;
        this.clock=clock;
        host=CareerBoard.table(sector.getPersistentData(),"sharedDebris");
        local=SharedDebrisSalvage.localTable(sector,actor);
        snapshots=new SharedDebrisSalvage(sector,actor,clock);
    }

    private static Map<String,Object> read(Map<String,String> table,String key) {
        String raw=table.get(key);
        if (raw==null) return Map.of();
        return new LinkedHashMap<>(CoopJson.parseObject(raw));
    }

    // Only the timed HELD format unambiguously precedes BEGIN. A WRITING row can still have 'until'.
    private static boolean untouched(Map<String,Object> row) {
        return "HELD".equals(row.get("state")) && row.get("until") instanceof Number
                && !row.containsKey("beforeAccidents") && !row.containsKey("nativeStarted");
    }

    private static void hold(Map<String,String> table,String key,Map<String,Object> row,String owner) {
        if (row.isEmpty() || REVIEW.equals(row.get("state"))) return;
        var copy=new LinkedHashMap<>(row);
        copy.put("reviewFrom",Objects.toString(row.get("state"),"UNKNOWN"));
        copy.put("state",REVIEW);
        if (row.get("nonce") instanceof String nonce) copy.putIfAbsent("operationId",nonce);
        if (owner!=null && !owner.isBlank()) copy.putIfAbsent("owner",owner);
        copy.put("missingEvidence","HOST_NATIVE_DEBRIS_RESULT");
        table.put(key,json(copy));
    }

    private static boolean localUnknown(Map<String,Object> row) {
        if (row.isEmpty()) return false;
        String state=Objects.toString(row.get("state"),"");
        if ("DONE".equals(state) || "FINISH".equals(state) || "TAKEN".equals(state)) return false;
        if (row.containsKey("beforeAccidents") || row.containsKey("nativeStarted")) return true;
        // CANCEL on older versions could be submitted after the callback had already run.
        return !Set.of("PENDING","GRANTED","DENIED","CANCELLED").contains(state);
    }

    /** Never infer a payout, cancellation, or safe re-roll from a field cursor or a balance delta. */
    void reconcileAuthority() {
        for (String k:List.copyOf(host.keySet())) {
            try {
                var row=read(host,k);
                if (!"DONE".equals(row.get("state")) && !untouched(row))
                    hold(host,k,row,null);
            } catch (RuntimeException invalid) {
                // A corrupt resource must not prevent unrelated fields or the campaign from ticking.
                warnOnce(k,invalid);
            }
        }
    }

    private final Set<String> unreadable=new HashSet<>();
    private void warnOnce(String k,RuntimeException invalid) {
        if (unreadable.size()<128 && unreadable.add(k))
            CoopLog.warn(getClass(),"B16: retained unreadable debris row for host review, field="+k,invalid);
    }

    void flush() {
        for (String k:List.copyOf(local.keySet())) {
            try {
                var row=read(local,k);
                if (localUnknown(row)) hold(local,k,row,actor);
            } catch (RuntimeException invalid) { warnOnce(k,invalid); }
        }
    }

    /** Every incoming request, including a delayed BEGIN or an old FINISH, goes through this gate. */
    Map<String,Object> authority(String player,Map<String,Object> request) {
        String location=CareerBoard.word((String)request.get("location"),200);
        String field=CareerBoard.word((String)request.get("field"),200);
        String nonce=(String)request.get("nonce");
        if (nonce==null || !UUID.fromString(nonce).toString().equals(nonce))
            throw new IllegalArgumentException("invalid debris request");
        String k=CareerBoard.hash(json(List.of(location,field)));
        Map<String,Object> row;
        try { row=read(host,k); }
        catch (RuntimeException invalid) {
            warnOnce(k,invalid);
            return SharedDebrisSalvage.answer(request,"REVIEW","");
        }
        if (row.isEmpty()) return SharedDebrisSalvage.answer(request,BLOCKED,"");
        boolean own=player!=null && !player.isBlank() && player.equals(row.get("owner")) && nonce.equals(row.get("nonce"));
        if (!location.equals(row.get("location")) || !field.equals(row.get("field")))
            return SharedDebrisSalvage.answer(request,"REVIEW","");
        if ("DONE".equals(row.get("state"))) {
            String cursor=Objects.toString(row.get("cursor"),"");
            try {
                if (!SharedDebrisSalvage.Cursor.read(cursor).scavenged())
                    return SharedDebrisSalvage.answer(request,"REVIEW","");
            } catch (RuntimeException malformed) { return SharedDebrisSalvage.answer(request,"REVIEW",""); }
            return SharedDebrisSalvage.answer(request,own?"DONE":"TAKEN",cursor);
        }
        if (untouched(row)) {
            // Only an existing, proven pre-start reservation may be released. No new CLAIM/BEGIN.
            if (own && "CANCEL".equals(request.get("verb")))
                return snapshots.authority(player,null,request);
            if (SalvageReservations.expired(row,clock.getAsLong())) {
                var expired=new LinkedHashMap<>(row);
                expired.put("verb","CANCEL");
                try {
                    if (row.get("owner") instanceof String id && !id.isBlank() && row.get("nonce") instanceof String old
                            && old.equals(UUID.fromString(old).toString())) snapshots.authority(id,null,expired);
                } catch (IllegalArgumentException malformed) { warnOnce(k,malformed); }
            }
            return SharedDebrisSalvage.answer(request,BLOCKED,"");
        }
        hold(host,k,row,null);
        return SharedDebrisSalvage.answer(request,own?"REVIEW":"DENIED","");
    }

    /** No delayed message is allowed to promote a local pre-start operation to AUTHORIZED. */
    void result(Map<String,Object> reply) {
        String k=CareerBoard.hash(json(List.of(reply.get("location"),reply.get("field"))));
        var row=read(local,k);
        if (row.isEmpty() || !Objects.equals(row.get("nonce"),reply.get("nonce"))) return;
        if (localUnknown(row)) { hold(local,k,row,actor); return; }
        if ("FINISH".equals(row.get("state")) && "DONE".equals(reply.get("decision"))
                && row.get("cursor") instanceof String c && c.equals(reply.get("cursor"))
                && SharedDebrisSalvage.Cursor.read(c).scavenged()) snapshots.result(reply);
    }

    void execute(InteractionDialogAPI dialog,String option) {
        if (CANCEL.equals(option)) { dialog.dismiss(); return; }
        String key;
        try { key=SharedDebrisSalvage.dialogKey(dialog); }
        catch (RuntimeException | LinkageError invalid) {
            explain(dialog,option," 无法核实场地标识，已保留原记录。");
            return;
        }
        String info="";
        if (key!=null) {
            try {
                var row=read(local,key);
                if (localUnknown(row)) hold(local,key,row,actor);
                if (row.isEmpty()) row=read(host,key);
                if (!row.isEmpty()) info=" 原操作 "+Objects.toString(row.get("nonce"),"编号缺失")+" 的记录已保留。";
            } catch (RuntimeException invalid) {
                warnOnce(key,invalid); info=" 原记录无法读取，已保留原件。";
            }
        }
        explain(dialog,option,info);
    }

    static void explain(InteractionDialogAPI dialog,String option,String info) {
        if (CANCEL.equals(option)) { dialog.dismiss(); return; }
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("离开碎片场",CANCEL);
        dialog.getTextPanel().addPara("联机共享碎片场暂不能新开打捞。"
                +info+" 离开不会扣料、退款或转交。已有货单可到联机生涯情报查看。");
    }

    List<Map<String,Object>> snapshots(LocationAPI location) { return snapshots.snapshots(location); }
    void applySnapshot(Map<String,Object> message) { snapshots.applySnapshot(message); }
}
