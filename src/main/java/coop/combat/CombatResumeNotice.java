package coop.combat;

import java.util.Objects;

/** RC8 appends a historical pause line when the command UI is opened.
 * Acknowledge actual progress after closure without erasing unrelated combat history. */
final class CombatResumeNotice {
    private Object scope;
    private boolean pending;
    private float stoppedAt;
    // Wall time during a frozen stream must not rearm history. A distinct
    // authoritative pause, engine round, or sustained play starts a fresh pair.
    private static final float HISTORY_SECONDS=6f;
    private long revision=Long.MIN_VALUE;
    private float lastResume=Float.NEGATIVE_INFINITY;
    private float lastWait=Float.NEGATIVE_INFINITY;
    private float actualResume=Float.NEGATIVE_INFINITY;
    private int reason;

    private void bind(Object current,long next) {
        if (!Objects.equals(current,scope) || revision!=next) {
            if(!Objects.equals(current,scope))pending=false;
            scope=current;
            revision=next;
            lastResume=lastWait=actualResume=Float.NEGATIVE_INFINITY;
            reason=0;
        }
    }

    boolean announceWait(Object current,long rev,float elapsed,boolean authorityPaused) {
        bind(current,rev);
        actualResume=Float.NEGATIVE_INFINITY;
        int type=authorityPaused?1:2;
        if(current==null || !Float.isFinite(elapsed) || reason==type && elapsed-lastWait<HISTORY_SECONDS)return false;
        reason=type;
        lastWait=elapsed;
        return true;
    }

    boolean recent(float elapsed) {
        return Float.isFinite(elapsed) && elapsed>=actualResume && elapsed-actualResume<2f;
    }

    boolean observe(Object current, boolean held, boolean ready, float elapsed) {
        return observe(current,held,ready,elapsed,0L);
    }
    boolean observe(Object current,boolean held,boolean ready,float elapsed,long rev) {
        bind(current,rev);
        if(held || !ready)actualResume=Float.NEGATIVE_INFINITY;
        if (current == null || !Float.isFinite(elapsed)) return false;
        if (held) {
            pending = true;
            stoppedAt = elapsed;
        }
        if (!ready || !pending || elapsed <= stoppedAt) return false;
        pending = false;
        actualResume=elapsed;
        if(elapsed-lastResume<HISTORY_SECONDS)return false;
        lastResume=elapsed;
        return true;
    }
}
