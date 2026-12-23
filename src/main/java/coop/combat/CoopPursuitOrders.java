package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.CoopEncounterRounds;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Campaign-thread records. The target, round, occupied seats and closed parent change in one map replacement. */
final class CoopPursuitOrders {
    static final String KEY="coop.career.pursuitOrders.v1";
    static final String PENDING="SELECTED", ENTERED="ENTERED", REVIEW="REVIEW", END="SETTLED";
    private CoopPursuitOrders() {}

    @SuppressWarnings("unchecked")
    static Map<String,String> orders(Map<String,Object> data) {
        return (Map<String,String>)data.computeIfAbsent(KEY,k->new LinkedHashMap<String,String>());
    }
    static Map<String,Object> data() { return Global.getSector().getPersistentData(); }

    // Keep the target in the key so a damaged value blocks only its own target.
    private static String key(String target,String parent) { return json(List.of(target,parent)); }
    private static String encode(Map<String,Object> row) {
        String body=json(row);
        return CoopChecksum.sha256Text(body)+body;
    }
    private static Map<String,Object> decode(String key,String value) {
        String body=value.substring(64);
        if (!value.startsWith(CoopChecksum.sha256Text(body))) throw new IllegalStateException("pursuit checksum");
        var row=new LinkedHashMap<String,Object>(CoopJson.parseObject(body));
        if (!key.equals(key((String)row.get("target"),(String)row.get("parent"))))
            throw new IllegalStateException("pursuit binding");
        return row;
    }
    static Map<String,Object> read(Map<String,Object> data,String target,String parent) {
        if (data==null || !data.containsKey(KEY)) return Map.of();
        String key=key(target,parent);
        String value=orders(data).get(key);
        return value==null?Map.of():decode(key,value);
    }
    static boolean blocked(Map<String,Object> data,String target) {
        if (target==null || target.isBlank() || data==null || !data.containsKey(KEY)) return false;
        try {
            for (var e:orders(data).entrySet()) {
                var pair=(List<?>)CoopJson.parse(e.getKey());
                if (!target.equals(pair.get(0))) continue;
                var row=decode(e.getKey(),e.getValue());
                if (!END.equals(row.get("phase"))) return true;
            }
        } catch (RuntimeException invalid) { return true; }
        return false;
    }
    static boolean preparing(Map<String,Object> data,String id) {
        if (data==null || !data.containsKey(KEY)) return false;
        for (var e:orders(data).entrySet()) {
            try {
                var row=decode(e.getKey(),e.getValue());
                if (PENDING.equals(row.get("phase")) && ((List<?>)row.get("occupied")).contains(id)) return true;
            } catch (RuntimeException damaged) { /* the indexed target stays isolated */ }
        }
        return false;
    }

    static boolean chosen(Map<String,Object> data,String parent) {
        if (data==null || parent==null || parent.isBlank() || !data.containsKey(KEY)) return false;
        for (var k:orders(data).keySet()) if (parent.equals(((List<?>)CoopJson.parse(k)).get(1))) return true;
        return false;
    }

    /** Only RC8's plain manual PURSUE has this tariff. No guest amount or paid option is accepted. */
    static boolean select(Map<String,Object> data,String session,String parent,String owner,String target,
                          String next,String version,Set<String> seats,long now,String route) {
        return select(data,session,parent,owner,target,next,version,seats,now,route,null);
    }
    static boolean select(Map<String,Object> data,String session,String parent,String owner,String target,
                          String next,String version,Set<String> seats,long now,String route,Map<String,Object> paid) {
        if (data==null || session.isBlank() || parent.isBlank() || version.isBlank() || next.isBlank()
                || !CoopEncounterTargetHolds.validId(target) || next.equals(parent) || !seats.contains(owner)
                || chosen(data,parent) || CoopWorldEvidence.blocked(data,target)
                || paid==null && CoopGuestForce.exists(data,parent)) return false;
        // A second pursuit of the very same fleet must extend the current active child.
        String predecessor="";
        for (var e:orders(data).entrySet()) {
            var scope=(List<?>)CoopJson.parse(e.getKey());
            if (!target.equals(scope.get(0))) continue;
            var prior=decode(e.getKey(),e.getValue());
            if (END.equals(prior.get("phase"))) continue;
            if (!ENTERED.equals(prior.get("phase")) || !parent.equals(prior.get("next"))
                    || !session.equals(prior.get("session")) || !owner.equals(prior.get("owner"))) return false;
            predecessor=e.getKey();
        }
        var row=new LinkedHashMap<String,Object>();
        row.put("session",session);
        row.put("owner",owner);
        row.put("operation",UUID.randomUUID().toString());
        row.put("version",version);
        row.put("route",route);
        row.put("parent",parent);
        row.put("result","WIN");
        row.put("choice","PURSUE");
        row.put("target",target);
        row.put("next",next);
        row.put("phase",PENDING);
        row.put("due",Long.toString(now>Long.MAX_VALUE-60000?Long.MAX_VALUE:now+60000));
        row.put("fees",Map.of("credits","NOT_REQUIRED","storyPoints","NOT_REQUIRED","supplies","NOT_REQUIRED"));
        if (paid!=null) {
            if (!"DELEGATED".equals(route) || !"PAID".equals(paid.get("state")) || !owner.equals(paid.get("owner"))
                    || !parent.equals(paid.get("round")) || !target.equals(paid.get("target"))
                    || !paid.equals(CoopGuestForce.read(data,parent))) return false;
            row.put("choice","FORCE_ENGAGE");row.put("nativePayer",owner);
            row.put("fees",Map.of("reference",row.get("operation"),"status","COMMITTED","source","RC8_GUEST_FORCE",
                    "payer",owner,"storyPoints","1","receipt",paid.get("id"),"before",paid.get("before"),"after",paid.get("after")));
        }
        row.put("eligible",List.copyOf(new TreeSet<>(seats)));
        row.put("occupied",row.get("eligible"));
        row.put("holder",parent);
        String key=key(target,parent);
        var table=orders(data);
        if (!predecessor.isEmpty()) {
            var copy=new LinkedHashMap<>(table);
            var old=decode(predecessor,table.get(predecessor));
            old.put("phase",END);
            old.put("resolution","CONTINUED");
            copy.put(predecessor,encode(old));
            copy.put(key,encode(row));
            data.put(KEY,copy);
        } else if (table.putIfAbsent(key,encode(row))!=null) return false;
        return read(data,target,parent).get("operation").equals(row.get("operation"));
    }

    // Evidence of the already finished parent survives losing the native dialog. Never a minting authority.
    static void rememberParent(Map<String,Object> data,CoopHostedTransfer tx,Map<String,Object> proof) {
        var row=read(data,tx.target,tx.parent);
        if (!tx.sameOrder(row) || !PENDING.equals(row.get("phase")) || !tx.parent.equals(row.get("holder"))
                || !tx.parent.equals(proof.get("round")) || !tx.session.equals(proof.get("session"))
                || !(proof.get("earned") instanceof List<?> roster) || roster.isEmpty())
            throw new IllegalStateException("unbound parent return");
        if (row.containsKey("parentProof")) {
            if (!proof.equals(row.get("parentProof"))) throw new IllegalStateException("conflicting parent return");
            return;
        }
        row.put("parentProof",proof);
        String encoded=encode(row);
        orders(data).put(key(tx.target,tx.parent),encoded);
        if (!row.equals(read(data,tx.target,tx.parent))) throw new IllegalStateException("failed parent return readback");
    }

    static String beforeForce(Map<String,Object> data,CoopHostedTransfer tx,String payer,long now,Map<String,String> wallet) {
        if (!payer.equals(tx.owner) || wallet==null || Integer.parseInt(wallet.get("storyPoints"))<1
                || !ready(data,tx.session,tx.parent,tx.target,tx.child,payer,Set.of(payer),now)) return "";
        var row=read(data,tx.target,tx.parent);
        if (!tx.sameOrder(row) || row.containsKey("nativeDispatch")
                || !"PURSUE".equals(row.get("choice"))) return "";
        row.put("choice","FORCE_ENGAGE");
        row.put("nativePayer",payer);
        row.put("storyBefore",Map.copyOf(wallet));
        row.put("fees",Map.of("status","CONFIRMING","reference",row.get("operation"),"storyPoints","1","payer",payer));
        orders(data).put(key(tx.target,tx.parent),encode(row));
        return row.equals(read(data,tx.target,tx.parent))?(String)row.get("operation"):"";
    }
    static boolean afterForce(Map<String,Object> data,CoopHostedTransfer tx,String payer,String operation,Map<String,String> after) {
        var row=read(data,tx.target,tx.parent);
        if (!tx.sameOrder(row) || !operation.equals(row.get("operation")) || !payer.equals(row.get("nativePayer")) || !payer.equals(tx.owner)
                || !tx.session.equals(row.get("session")) || !tx.child.equals(row.get("next"))
                || !"FORCE_ENGAGE".equals(row.get("choice")) || !(row.get("fees") instanceof Map<?,?> fees)
                || !"CONFIRMING".equals(fees.get("status")) || !"HOSTED".equals(row.get("route"))) return false;
        if (after!=null) row.put("storyAfter",Map.copyOf(after));
        boolean proven=deltaOne(row);
        row.put("fees",Map.of("status",proven?"COMMITTED":"RECONCILING","reference",operation,"payer",payer,
                "storyPoints","1","credits","NOT_REQUIRED","supplies","NOT_REQUIRED","source","RC8_FORCE_CONFIRM"));
        orders(data).put(key(tx.target,tx.parent),encode(row));
        if (!proven) tx.cancel(tx.session,tx.child,"VERIFY_ORIGINAL_PAYMENT");
        return proven && confirmedForce(read(data,tx.target,tx.parent));
    }
    private static boolean deltaOne(Map<String,Object> row) {
        if (!(row.get("storyBefore") instanceof Map<?,?> before) || !(row.get("storyAfter") instanceof Map<?,?> after)
                || !before.keySet().equals(after.keySet()) || !before.keySet().containsAll(Set.of("credits","supplies","storyPoints")))
            return false;
        try {
            int first=Integer.parseInt((String)before.get("storyPoints"));
            return first>=1 && Integer.toString(first-1).equals(after.get("storyPoints"))
                    && before.keySet().stream().allMatch(k->"storyPoints".equals(k) || Objects.equals(before.get(k),after.get(k)));
        } catch (NumberFormatException malformed) {return false;}
    }
    static boolean guestPaid(Map<String,Object> row) {
        return "DELEGATED".equals(row.get("route")) && "FORCE_ENGAGE".equals(row.get("choice"));
    }
    static boolean verifyGuest(Map<String,Object> data,Map<String,Object> row) {
        if (!guestPaid(row)) return false;
        var fee=CoopGuestForce.read(data,(String)row.get("parent"));
        return "PAID".equals(fee.get("state")) && row.get("owner").equals(fee.get("owner"))
                && row.get("owner").equals(row.get("nativePayer")) && row.get("target").equals(fee.get("target"))
                && Map.of("reference",row.get("operation"),"status","COMMITTED","source","RC8_GUEST_FORCE",
                    "payer",row.get("owner"),"storyPoints","1","receipt",fee.get("id"),"before",fee.get("before"),
                    "after",fee.get("after")).equals(row.get("fees"));
    }
    static boolean guestDispatched(Map<String,Object> data,String session,String parent,String target,String next,
                                  String player,String lease,String receipt) {
        var row=read(data,target,parent);
        if (!verifyGuest(data,row) || !PENDING.equals(row.get("phase")) || !session.equals(row.get("session"))
                || !next.equals(row.get("next")) || !player.equals(row.get("owner")) || !lease.equals(row.get("version"))
                || !receipt.equals(((Map<?,?>)row.get("fees")).get("receipt"))) return false;
        row.put("nativeDispatch","CONFIRMED_PAID");
        orders(data).put(key(target,parent),encode(row));return true;
    }
    static boolean confirmedForce(Map<String,Object> row) {
        return "FORCE_ENGAGE".equals(row.get("choice")) && "HOSTED".equals(row.get("route"))
                && row.get("owner").equals(row.get("nativePayer")) && deltaOne(row)
                && Map.of("status","COMMITTED","reference",row.get("operation"),"payer",row.get("owner"),
                   "storyPoints","1","credits","NOT_REQUIRED","supplies","NOT_REQUIRED","source","RC8_FORCE_CONFIRM").equals(row.get("fees"));
    }
    // A callback can throw after changing native balances. A saved CALLING may never authorize a retry.
    static boolean dispatch(Map<String,Object> data,CoopHostedTransfer tx,String payer,long now,
                            java.util.function.Supplier<Map<String,String>> wallet,Runnable action) {
        if (!ready(data,tx.session,tx.parent,tx.target,tx.child,tx.owner,Set.of(tx.owner),now)) return false;
        var row=read(data,tx.target,tx.parent);
        if (!tx.sameOrder(row) || row.containsKey("nativeDispatch")) return false;
        boolean paid=confirmedForce(row);
        if (paid && !payer.equals(tx.owner)) return false;
        var before=wallet.get();
        if (before==null || paid && !before.equals(row.get("storyAfter"))) {
            tx.cancel(tx.session,tx.child,"WALLET_UNAVAILABLE");
            return false;
        }
        if (!row.equals(read(data,tx.target,tx.parent))) return false;
        row.put("nativeDispatch","CALLING");
        row.put("nativePayer",payer);
        row.put("nativeBefore",before);
        String key=key(tx.target,tx.parent);
        String start=encode(row);
        orders(data).put(key,start);
        if (!start.equals(orders(data).get(key))) throw new IllegalStateException("cannot seal pursuit dispatch");
        boolean completed=false;
        try {
            action.run();
            completed=true;
        } finally {
            var after=wallet.get();
            var current=read(data,tx.target,tx.parent);
            if (!tx.sameOrder(current))
                throw new IllegalStateException("pursuit operation replaced");
            boolean unchanged=before.equals(after);
            if (after!=null) current.put("nativeAfter",after);
            current.put("nativeDispatch",completed && unchanged ? (paid?"CONFIRMED_PAID":"CONFIRMED_FREE") : "REVIEW");
            if (!completed || !unchanged) {
                // Never turn a wallet delta into an invented price, authorization or refund.
                current.put(paid?"dispatchUncertain":"fees",Map.of("status",after==null || unchanged?"UNKNOWN":"BALANCE_CHANGED",
                        "reference",row.get("operation"),"payer",payer));
            }
            orders(data).put(key,encode(current));
            if (!completed || !unchanged) tx.cancel(tx.session,tx.child,"VERIFY_ORIGINAL_PAYMENT");
        }
        var done=read(data,tx.target,tx.parent);
        return (paid?"CONFIRMED_PAID":"CONFIRMED_FREE").equals(done.get("nativeDispatch")) && PENDING.equals(done.get("phase"));
    }

    static boolean ready(Map<String,Object> data,String session,String parent,String target,String next,
                         String owner,Set<String> players,long now) {
        var row=read(data,target,parent);
        return PENDING.equals(row.get("phase")) && owner.equals(row.get("owner")) && session.equals(row.get("session"))
                && parent.equals(row.get("holder")) && next.equals(row.get("next"))
                && (!row.containsKey("nativeDispatch") || (confirmedForce(row)||verifyGuest(data,row)?"CONFIRMED_PAID":"CONFIRMED_FREE").equals(row.get("nativeDispatch")))
                && now<Long.parseLong((String)row.get("due")) && players.contains(owner)
                && ((List<?>)row.get("eligible")).containsAll(players)
                && (confirmedForce(row) || verifyGuest(data,row) || "PURSUE".equals(row.get("choice"))
                    && Map.of("credits","NOT_REQUIRED","storyPoints","NOT_REQUIRED","supplies","NOT_REQUIRED").equals(row.get("fees")));
    }

    /** Called synchronously at the authority's COMMIT, before external callbacks or acknowledgements. */
    static void enter(Map<String,Object> data,String session,String parent,String target,String next,String owner,
                      Set<String> players,long now) {
        if (!ready(data,session,parent,target,next,owner,players,now)
                || (confirmedForce(read(data,target,parent)) || guestPaid(read(data,target,parent))) && !"CONFIRMED_PAID".equals(read(data,target,parent).get("nativeDispatch"))) throw new IllegalStateException("pursuit transfer refused");
        var row=read(data,target,parent);
        row.put("phase",ENTERED);
        row.put("occupied",List.copyOf(new TreeSet<>(players)));
        row.put("holder",next);
        row.put("parentClosed","true");
        orders(data).put(key(target,parent),encode(row));
    }

    static void isolate(Map<String,Object> data,String session,String parent,String target,String reason) {
        if (target.isBlank() || parent.isBlank() || data==null) return;
        var row=read(data,target,parent);
        if (row.isEmpty()) {
            row=new LinkedHashMap<>();
            row.put("parent",parent);
            row.put("session",session);
            row.put("target",target);
            row.put("choice","UNRESOLVED");
            row.put("holder",parent);
        } else if (!PENDING.equals(row.get("phase")) || !session.equals(row.get("session"))) return;
        row.put("occupied",List.of());
        row.put("phase",REVIEW);
        row.put("reason",reason);
        orders(data).put(key(target,parent),encode(row));
    }
    /** The world authority can close only its own matching returned child. An old CANCEL never enters here. */
    static void settled(Map<String,Object> data,String session,String target,String parent,String child) {
        var row=read(data,target,parent);
        if (!ENTERED.equals(row.get("phase")) || !session.equals(row.get("session"))
                || !child.equals(row.get("holder")) || !child.equals(row.get("next"))) return;
        row.put("phase",END);
        row.put("resolution","WORLD_RECEIPT");
        row.put("occupied",List.of());
        orders(data).put(key(target,parent),encode(row));
    }

    static void closeWitnessedTarget(Map<String,Object> data,String session,String battle,String target) {
        if (!CoopDelegatedReceipt.has(data,battle)) return;
        var receipt=CoopWorldEvidence.read(data,battle);
        if (!CoopWorldEvidence.DONE.equals(receipt.get("state")) || !session.equals(receipt.get("session"))
                || !target.equals(receipt.get("target")) || !CoopWorldEvidence.sameRound(data,receipt)) return;
        var round=CoopEncounterRounds.get(data,battle);
        if (round!=null && !round.parent().isEmpty()) {
            var prior=read(data,target,round.parent());
            // Loading deliberately removed the live room. Only the exact successor and its confirmed
            // campaign result may discharge the archived handover, never a fresh session or target.
            if ("DELEGATED".equals(prior.get("route")) && session.equals(prior.get("session"))
                    && round.authority().equals(prior.get("owner")) && "PURSUE".equals(prior.get("choice"))
                    && battle.equals(prior.get("next")) && battle.equals(prior.get("holder"))
                    && "true".equals(prior.get("parentClosed"))
                    && (ENTERED.equals(prior.get("phase")) || REVIEW.equals(prior.get("phase"))
                        && "LOADED_WITHOUT_NATIVE_SCENE".equals(prior.get("reason")))) {
                prior.put("phase",END);
                prior.put("resolution","ORIGINAL_CHILD_RECEIPT");
                prior.put("occupied",List.of());
                orders(data).put(key(target,round.parent()),encode(prior));
            }
        }
        var old=read(data,target,battle);
        if (!REVIEW.equals(old.get("phase")) || !"AUTHORITY_OFFLINE".equals(old.get("reason"))
                || !session.equals(old.get("session")) || !"UNRESOLVED".equals(old.get("choice"))
                || !CoopDelegatedReceipt.has(data,battle)) return;
        old.put("phase",END);
        old.put("resolution","ORIGINAL_WORLD_RECEIPT");
        orders(data).put(key(target,battle),encode(old));
    }
    static boolean cancelledParent(Map<String,Object> data,String sid,String target,String parent,String child) {
        if (sid==null || child==null || target==null || parent==null || child.equals(parent)) return false;
        var row=read(data,target,parent);
        return REVIEW.equals(row.get("phase")) && "HOSTED".equals(row.get("route"))
                && "WIN".equals(row.get("result")) && sid.equals(row.get("session"))
                && parent.equals(row.get("holder")) && child.equals(row.get("next"))
                && !row.containsKey("parentClosed") && List.of().equals(row.get("occupied"))
                && CoopEncounterRounds.get(data,child)==null
                && ("CONFIRMED_FREE".equals(row.get("nativeDispatch")) && "PURSUE".equals(row.get("choice"))
                    && Map.of("credits","NOT_REQUIRED","storyPoints","NOT_REQUIRED","supplies","NOT_REQUIRED").equals(row.get("fees"))
                    || "CONFIRMED_PAID".equals(row.get("nativeDispatch")) && confirmedForce(row));
    }

    static void finishCancelledParent(Map<String,Object> data,String sid,String target,String parent,String child,String operation) {
        if (!cancelledParent(data,sid,target,parent,child)) return;
        var row=read(data,target,parent);
        if (operation==null || !operation.equals(row.get("operation"))) return;
        row.put("phase",END);
        row.put("resolution","PARENT_NATIVE_RETURN_ONLY");
        orders(data).put(key(target,parent),encode(row));
    }

    // A native menu can return before the bridge sees the loss of its pending transfer.
    // Only retire a provably expired preparation. The target and every fee remain in review.
    static void reconcileExpiredHost(Map<String,Object> data, String sid, long now, String liveChild) {
        if (sid == null || data == null || !data.containsKey(KEY)) return;
        for (var entry : orders(data).entrySet()) {
            var row=decode(entry.getKey(), entry.getValue());
            if (!PENDING.equals(row.get("phase")) || !"HOSTED".equals(row.get("route"))
                    || !sid.equals(row.get("session")) || now < Long.parseLong((String)row.get("due"))) continue;
            String child=(String)row.get("next"), parent=(String)row.get("parent");
            if (child==null || child.isBlank() || parent==null || !parent.equals(row.get("holder"))
                    || child.equals(parent) || row.containsKey("parentClosed")
                    || CoopEncounterRounds.get(data,child)!=null || child.equals(liveChild))
                throw new IllegalStateException("追击交接与已登记轮次不符，请结束原战场并核对原单。");
            row.put("occupied",List.of());
            row.put("phase",REVIEW);
            row.put("reason","HOSTED_PREPARATION_EXPIRED");
            row.put("resolution","CHILD_NOT_COMMITTED");
            entry.setValue(encode(row));
            coop.util.CoopLog.info(CoopPursuitOrders.class,"Coop expired hosted handoff retained for review op="+row.get("operation"));
        }
    }

    static void loaded(SectorAPI sector) {
        var data=sector.getPersistentData();
        if (!data.containsKey(KEY)) return;
        for (var e:orders(data).entrySet()) {
            try {
                var row=decode(e.getKey(),e.getValue());
                if (END.equals(row.get("phase"))) continue;
                String target=(String)row.get("target"),holder=(String)row.get("holder");
                var proof=CoopEncounterRounds.defeat(data,holder,target);
                boolean uncertainFee="FORCE_ENGAGE".equals(row.get("choice")) ? !(confirmedForce(row)||verifyGuest(data,row)) || !"CONFIRMED_PAID".equals(row.get("nativeDispatch")) : row.containsKey("nativeDispatch") && !"CONFIRMED_FREE".equals(row.get("nativeDispatch"))
                        || row.get("fees") instanceof Map<?,?> fees && fees.containsKey("status");
                boolean entered=holder.equals(row.get("next")) && "true".equals(row.get("parentClosed"));
                boolean noCostParent="DELEGATED".equals(row.get("route")) && holder.equals(row.get("parent"))
                        && proof!=null && proof.authority().equals(row.get("owner"))
                        && "LOADED_WITHOUT_NATIVE_SCENE".equals(row.get("reason"))
                        && Map.of("credits","NOT_REQUIRED","storyPoints","NOT_REQUIRED","supplies","NOT_REQUIRED").equals(row.get("fees"));
                if (proof!=null && proof.returnSettled() && holder.equals(proof.round()) && target.equals(proof.target())
                        && !uncertainFee && (!Set.of("PURSUE","FORCE_ENGAGE").contains(row.get("choice")) || entered || noCostParent)
                        && (!CoopWorldEvidence.known(data,holder) || CoopDelegatedReceipt.has(data,holder))) {
                    row.put("phase",END);
                    row.put("resolution","CONFIRMED_DEFEAT");
                } else {
                    if (REVIEW.equals(row.get("phase"))) continue;
                    row.put("phase",REVIEW);
                    row.put("reason","LOADED_WITHOUT_NATIVE_SCENE");
                }
                row.put("occupied",List.of());
                e.setValue(encode(row));
            } catch (RuntimeException unreadable) {
                coop.util.CoopLog.warn(CoopPursuitOrders.class,"Cannot read pursuit receipt, retaining target",unreadable);
            }
        }
    }
}
