package coop.rewards;

import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import coop.util.CoopLog;

/** Native campaign damage and readiness restoration for one already selected owner hull. */
final class CoopSelectedShipRepair {
    private static final float FULL = .9999f;
    record Result(boolean complete, String reason) {}

    static Result restore(FleetMemberAPI member) {
        return restore(member,"","");
    }
    static Result restore(FleetMemberAPI member,String observation,String shipId) {
        try {
            if (member == null || member.getStatus() == null) return new Result(false, "missing-status");
            RepairTrackerAPI tracker = member.getRepairTracker();
            if (tracker == null) return new Result(false, "missing-repair-tracker");
            float raw = tracker.getBaseCR(), cap = tracker.getMaxCR();
            if (!unit(raw) || !unit(cap)) return new Result(false, "invalid-readiness");
            boolean active = !member.isMothballed() && !tracker.isMothballed() && !tracker.isCrashMothballed();
            float target = active ? Math.max(raw, cap) : raw;
            FleetMemberStatusAPI status = member.getStatus();
            int count = status.getNumStatuses();
            boolean[] permanent = new boolean[count];
            boolean[] detached = new boolean[count];
            float[] hull = new float[count];
            boolean hasPermanent = false;
            for (int i = 0; i < count; i++) {
                permanent[i] = status.isPermaDetached(i);
                detached[i] = status.isDetached(i);
                hull[i] = status.getHullFraction(i);
                hasPermanent |= permanent[i];
            }
            if (count > 0 && permanent[0]) return new Result(false, "permanent-root");
            // This restores repairable armor grids and detachable modules. It does
            // not touch variant/D-mods, ammo state, crew, or mothball/override state.
            if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","REPAIR_BEGIN","BEFORE","INFO","SELECTED_ONLY",observation,"","",shipId,"member",coop.presence.Flight.ref(member),"base",raw,"cap",cap,"active",active,"target",target,"hp",count==0?null:hull[0]);
        status.repairFully();
            if (status.getNumStatuses() != count) return new Result(false, "changed-module-layout");
            if (count == 0) {
                if (!full(status.getHullFraction())) return new Result(false, "incomplete-root");
            } else for (int i = 0; i < count; i++) {
                if (permanent[i]) {
                    if (!status.isPermaDetached(i) || detached[i] != status.isDetached(i)
                            || Float.compare(hull[i], status.getHullFraction(i)) != 0)
                        return new Result(false, "changed-permanent-module");
                } else if (status.isPermaDetached(i) || status.isDetached(i) || !full(status.getHullFraction(i))) {
                    return new Result(false, "incomplete-module-" + i);
                }
            }
            // Native aggregate needsRepairs includes permanent losses. Where no
            // such row exists, it also verifies that current armor is restored.
            if (!hasPermanent && status.needsRepairs()) return new Result(false, "incomplete-armor");
            // getCR() is crew-adjusted (and may be temporarily overridden). Only
            // the native raw value may be written, bounded by this hull's cap.
            if (target > raw) tracker.setCR(target);
            float restored = tracker.getBaseCR();
        if(coop.presence.Flight.on())coop.presence.Flight.log("REWARD","REPAIR_READBACK","AFTER",!unit(restored)||restored+.0001f<target?"FAIL":"OK","BASE_CR",observation,"","",shipId,"member",coop.presence.Flight.ref(member),"base",restored,"target",target);
            if (!unit(restored) || restored + .0001f < target) return new Result(false, "incomplete-readiness");
            // Historical counters are cleared only after current damage passes.
            status.resetDamageTaken();
            member.setStatUpdateNeeded(true);
            return new Result(true, "complete");
        } catch (RuntimeException | LinkageError ex) {
            coop.presence.Flight.caught("REPAIR_EXECUTION","UNRESOLVED",ex);
            CoopLog.warn(CoopSelectedShipRepair.class, "Coop selected owner repair incomplete; safe repair retry retained", ex);
            return new Result(false, "native-repair-failure");
        }
    }

    private static boolean full(float value) { return Float.isFinite(value) && value >= FULL; }
    private static boolean unit(float value) { return Float.isFinite(value) && value >= 0f && value <= 1f; }
    static boolean needsReadiness(FleetMemberAPI member) {
        if (member == null || member.getRepairTracker() == null || member.isMothballed()) return false;
        var tracker = member.getRepairTracker();
        if (tracker.isMothballed() || tracker.isCrashMothballed()) return false;
        float raw = tracker.getBaseCR(), cap = tracker.getMaxCR();
        return unit(raw) && unit(cap) && raw + .0001f < cap;
    }
    /** Diagnostics must never turn a successful native repair into a failed receipt. */
    static String readback(FleetMemberAPI member) {
        try {
            if (member == null) return "member=missing";
            var status = member.getStatus();var tracker = member.getRepairTracker();
            return "member=" + member.getId()
                    + " hull=" + (status == null ? "missing" : status.getHullFraction())
                    + " rootHull=" + (status == null ? "missing" : status.getNumStatuses() > 0 ? status.getHullFraction(0) : status.getHullFraction())
                    + " needsRepairs=" + (status == null ? "missing" : status.needsRepairs())
                    + " baseCR=" + (tracker == null ? "missing" : tracker.getBaseCR())
                    + " maxCR=" + (tracker == null ? "missing" : tracker.getMaxCR())
                    + " effectiveCR=" + (tracker == null ? "missing" : tracker.getCR());
        } catch (RuntimeException | LinkageError ex) {
            return "readback=unavailable reason=" + ex.getClass().getSimpleName();
        }
    }
    private CoopSelectedShipRepair() {}
}
