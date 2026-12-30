package coop.rewards;

import com.fs.starfarer.api.campaign.BattleAPI;
import coop.compat.CoopEncounterBattleIdentity;
import coop.util.CoopLog;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Process-local observations only. Never calls the engine, resolves a binding or supplies a receipt. */
public final class CoopReturnAudit implements AutoCloseable {
    private static final ThreadLocal<CoopReturnAudit> current = new ThreadLocal<>();
    private static final AtomicLong sequence = new AtomicLong();
    private final CoopReturnAudit parent;
    private final Object result;
    private final long number = sequence.incrementAndGet();
    private final CoopCrTrace token=CoopCrObservation.active();
    private final CoopCrTrace.Window trace=token!=null?new CoopCrTrace.Window():null;
    private BattleAPI scopedBattle;
    private String entry;
    private Object context;
    private BattleAPI dialogBattle, resultBattle;
    private boolean readResult;
    private String stage = "enter";

    private CoopReturnAudit(Object result) {
        this.result = result;
        parent = current.get();
    }

    public static CoopReturnAudit begin(Object dialog, Object result) {
        try {
            if (!Boolean.getBoolean("coop.cutAudit") && !CoopCrTrace.enabled()) return null;
            var audit = new CoopReturnAudit(result);
            current.set(audit);
            audit.entry="dialog="+ref(dialog)+" result="+ref(result);
            if(audit.token==null)audit.log(audit.entry);
            return audit;
        } catch (RuntimeException | LinkageError ignored) { return null; }
    }

    @Override public void close() {
        try {
            if (parent == null) current.remove(); else current.set(parent);
            log("end");
            CoopCrObservation.returned(token,scopedBattle);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private static String ref(Object o) { return o == null ? "none" : Integer.toHexString(System.identityHashCode(o)); }
    private static String tag(String id) { return id == null ? "?" : CoopCrGuard.hash(id).substring(0,12); }
    private void match(BattleAPI battle) {
        if(token==null)return;
        var original=CoopEncounterBattleIdentity.original(battle);
        if(scopedBattle==null && CoopCrObservation.owns(token,original)) {
            scopedBattle=original;
            log(entry);
        }
    }
    private void log(String data) {
        if(token!=null && !CoopCrObservation.owns(token,scopedBattle))return;
        try { CoopLog.info(CoopReturnAudit.class,"Coop return audit cb="+number+" stage="+stage+" "+data); }
        catch (RuntimeException | LinkageError ignored) { }
    }
    private String compare(BattleAPI observed) {
        var original = CoopEncounterBattleIdentity.original(observed);
        return "dialogBattle="+(context==null?"?":ref(original))+" resultBattle="+(readResult?ref(resultBattle):"?")
                +" same="+(original==null || resultBattle==null ? "?" : original==resultBattle);
    }

    public static void context(Object source, BattleAPI battle) {
        try {
            var a=current.get();
            if (a!=null) {
                a.match(battle);
                a.context=source;
                a.dialogBattle=battle;
                a.log("contextBefore="+ref(battle));
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }

    public static void ending(Object source, BattleAPI battle) {
        try {
            var a=current.get();
            if (a!=null && a.context==source) a.log("contextExit="+ref(battle)+" "+a.compare(battle));
        } catch (RuntimeException | LinkageError ignored) { }
    }

    static void seal(BattleAPI battle, CoopEncounterRecovery.Binding b) {
        try {
            var a=current.get();
            if (a!=null) {
                if(a.token!=null && a.token!=b.current.trace)return;
                a.match(battle);
                a.stage="seal";
                a.log("battle="+ref(battle)+" binding="+ref(b)+" round="+tag(b.current.id));
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }

    static void window(CoopEncounterRecovery recovery,com.fs.starfarer.api.combat.EngagementResultAPI result,
                       String stage,BattleAPI observed,CoopEncounterRecovery.Binding binding) {
        try {
            var a=current.get();
            if(a!=null && a.trace!=null && a.result==result
                    && CoopCrObservation.owns(a.token,CoopEncounterBattleIdentity.original(a.dialogBattle)))
                a.trace.observe(a.number,recovery,a.dialogBattle,observed,binding,result,stage);
        } catch(RuntimeException | LinkageError ignored) { }
    }

    static void phase(Object result, String phase, BattleAPI battle, CoopEncounterRecovery.Binding b) {
        try {
            var a=current.get();
            if (a!=null && a.result==result) {
                a.stage=phase;
                a.resultBattle=CoopEncounterBattleIdentity.original(battle);
                a.readResult=true;
                a.log("vsContextBefore "+a.compare(a.dialogBattle)+" rawResultBattle="+ref(battle)
                        +" binding="+ref(b)+" round="+(b==null?"?":tag(b.current.id))
                        +" sealed="+(b==null?"?":b.current.crProof!=null));
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }

    static void sample(CoopEncounterRecovery.Binding b, CoopEncounterRecovery.Participant p,
                       Object fleet, Object tracker, String origin, String rosterCheck,
                       float base, float effective, List<?> events) {
        try {
            var a=current.get();
            if (a!=null) a.log("round="+tag(b.current.id)+" owner="+tag(p.owner)+" member="+tag(p.memberId)
                    +" hull="+ref(p.member)+" fleet="+ref(fleet)+" origin="+origin
                    +" roster="+(!"BOUND".equals(origin)?"?":rosterCheck.isEmpty())
                    +" tracker="+ref(tracker)+" base="+base+" effective="+effective
                    +" events="+(events==null?"?":events.size()));
        } catch (RuntimeException | LinkageError ignored) { }
    }

    static void persisted(Map<String,String> row) {
        try {
            var a=current.get();
            if (a!=null) a.log("round="+tag(row.get("battle"))+" owner="+tag(row.get("owner"))
                    +" member="+tag(row.get("member"))+" state="+row.get("state")+" receiptPresent="+(row.get("receipt")!=null));
        } catch (RuntimeException | LinkageError ignored) { }
    }
}
