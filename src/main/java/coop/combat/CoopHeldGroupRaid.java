package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.MilitaryResponseScript;
import com.fs.starfarer.api.impl.campaign.command.WarSimScript;
import com.fs.starfarer.api.impl.campaign.econ.impl.OrbitalStation;
import com.fs.starfarer.api.impl.campaign.fleets.FleetFactoryV3;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteSegment;
import com.fs.starfarer.api.impl.campaign.intel.group.FGAction;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI.GenericPayloadAction;
import com.fs.starfarer.api.impl.campaign.intel.group.PerseanLeaguePunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.intel.group.SindrianDiktatPunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryAttack;
import com.fs.starfarer.api.impl.campaign.intel.group.TTMercenaryReversedAttack;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI.FleetActionDelegate;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.api.util.Misc;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Delays stock aggregate damage while a group member is held by a cooperative encounter. */
final class CoopHeldGroupRaid extends FGRaidAction {
    private static final Set<String> KNOWN_GROUPS = Set.of(GenericRaidFGI.class.getName(),
            SindrianDiktatPunitiveExpedition.class.getName(), PerseanLeaguePunitiveExpedition.class.getName(),
            TTMercenaryAttack.class.getName(), TTMercenaryReversedAttack.class.getName(),
            "exerelin.campaign.intel.hostileactivity.PoliceRaidFGI");

    private final List<CampaignFleetAPI> held = new ArrayList<>();
    private boolean aggregatePending;
    private boolean aggregateWasHeld;
    private boolean nativeDurationEnded;
    private transient boolean insideNativeAdvance;

    @SuppressWarnings("unchecked")
    private CoopHeldGroupRaid(FGRaidAction action, StockFields fields) {
        super(action.getParams(), action.getOrigDurDays());
        setIntel(action.getIntel());
        setId(action.getId());
        setDurDays(action.getDurDays());
        setElapsed(action.getElapsed());
        originalDuration = (float) fields.originalDuration.get(action);
        interval = (IntervalUtil) fields.interval.get(action);
        computedSubstages = (boolean) fields.computedSubstages.get(action);
        raidCount = action.getRaidCount();
        bombardCount = (int) fields.bombardCount.get(action);
        stages = (List<RaidSubstage>) fields.stages.get(action);
        scripts = (List<MilitaryResponseScript>) fields.scripts.get(action);
    }

    static boolean hold(SectorAPI sector, GenericRaidFGI group, FGRaidAction action, CampaignFleetAPI fleet) {
        if (!livePhysicalRaid(sector, group, action) || !fleet.isAlive()
                || group.getFleets().stream().noneMatch(candidate -> candidate == fleet)) return false;
        if (action instanceof CoopHeldGroupRaid gated) {
            gated.track(fleet);
            return true;
        }
        if (action.getClass() != FGRaidAction.class || Access.FIELDS == null) return false;

        var actions = group.getActions();
        int index = uniqueSlot(actions, action);
        if (index < 0) return false;
        var fields = Access.FIELDS;
        CoopHeldGroupRaid gated = new CoopHeldGroupRaid(action, fields);
        var segments = new ArrayList<RouteSegment>();
        for (var segment : group.getRoute().getSegments()) {
            if (segment.custom == action) segments.add(segment);
        }
        var current = group.getRoute().getCurrent();
        if (current != null && current.custom == action && !segments.contains(current)) segments.add(current);
        Map<BaseAssignmentAI, FleetActionDelegate> delegates = new LinkedHashMap<>();
        for (var sibling : group.getFleets()) {
            if (sibling.getScripts() == null) continue;
            for (var script : sibling.getScripts()) {
                if (script instanceof BaseAssignmentAI ai
                        && CoopHeldCrisisRoute.underlyingDelegate(ai.getDelegate()) == action)
                    delegates.put(ai, ai.getDelegate());
            }
        }

        // All three native references must change together. Fleet callbacks keep the same arrival gate.
        try {
            actions.set(index, gated);
            fields.payload.set(group, gated);
            segments.forEach(segment -> segment.custom = gated);
            delegates.forEach((ai, old) -> ai.setDelegate(CoopHeldCrisisRoute.withUnderlyingDelegate(old, gated)));
            gated.track(fleet);
            return true;
        } catch (RuntimeException | LinkageError blocked) {
            delegates.forEach(BaseAssignmentAI::setDelegate);
            segments.forEach(segment -> segment.custom = action);
            if (fields.payload.get(group) == gated) fields.payload.set(group, action);
            if (actions.get(index) == gated) actions.set(index, action);
            CoopLog.warn(CoopHeldGroupRaid.class, "Unable to install the native grouped raid commit gate", blocked);
            return false;
        }
    }

    private static boolean livePhysicalRaid(SectorAPI sector, GenericRaidFGI group, FGRaidAction action) {
        if (!KNOWN_GROUPS.contains(group.getClass().getName())) return false;
        if (group.getParams() == null || !group.getParams().playerTargeted || group.getRaidAction() != action
                || action.getIntel() != group || group.isAborted() || group.isEnded() || group.isEnding()
                || action.isActionFinished() || !group.isSpawnedFleets() || group.isSpawning()
                || action.getParams() == null || action.getWhere() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        var route = group.getRoute();
        // The native unspawned route consumes its action immediately after notifySegmentFinished.
        return route != null && memory != null && memory.get(RouteManager.KEY) instanceof RouteManager manager
                && !manager.getRoutesForSource(route.getSource()).contains(route);
    }

    private static int uniqueSlot(List<FGAction> actions, FGRaidAction action) {
        int found = -1;
        for (int i = 0; i < actions.size(); i++) {
            if (actions.get(i) != action) continue;
            if (found >= 0) return -1;
            found = i;
        }
        return found;
    }

    private void track(CampaignFleetAPI fleet) {
        if (held.stream().noneMatch(candidate -> candidate == fleet)) held.add(fleet);
    }

    void untrack(CampaignFleetAPI fleet) {
        held.removeIf(candidate -> candidate == fleet);
    }

    private boolean hasHeldSurvivor() {
        held.removeIf(fleet -> !fleet.isAlive() || !Boolean.TRUE.equals(fleet.isDoNotAdvanceAI())
                || !Boolean.TRUE.equals(fleet.isNoAutoDespawn())
                || intel.getFleets().stream().noneMatch(candidate -> candidate == fleet));
        return !held.isEmpty();
    }

    @Override public void directFleets(float amount) {
        if (aggregatePending || nativeDurationEnded) {
            if (hasHeldSurvivor()) {
                if (nativeDurationEnded) return;
            } else {
                boolean resume = aggregatePending && !RouteManager.isPlayerInSpawnRange(getWhere().getCenter());
                aggregatePending = false;
                if (resume) {
                    commitRemainingRaid();
                    return;
                }
                if (nativeDurationEnded) {
                    setActionFinished(true);
                    return;
                }
            }
        }
        insideNativeAdvance = true;
        try {
            super.directFleets(amount);
        } finally {
            insideNativeAdvance = false;
        }
    }

    @Override public void autoresolve() {
        if (hasHeldSurvivor()) {
            // Every market uses shared system strength; the final call commits group-wide losses.
            aggregatePending = true;
            aggregateWasHeld = true;
            return;
        }
        if (aggregateWasHeld && intel.isSpawnedFleets()) {
            commitRemainingRaid();
        } else {
            super.autoresolve();
        }
    }

    private void commitRemainingRaid() {
        if (isActionFinished()) return;
        var faction = intel.getFaction();
        float startingStrength = WarSimScript.getFactionStrength(faction, params.where);
        float enemyStrength = WarSimScript.getEnemyStrength(faction, params.where, ((GenericRaidFGI) intel).getParams().playerTargeted);
        float currentStrength = startingStrength;
        float survival = 1f;
        for (var market : Misc.getMarketsInLocation(params.where)) {
            if (!params.allowAnyHostileMarket && !params.allowedTargets.contains(market)) continue;
            if (!params.allowNonHostileTargets && !faction.isHostileTo(market.getFaction())) continue;
            float defense = enemyStrength + WarSimScript.getStationStrength(market.getFaction(), params.where, market.getPrimaryEntity());
            survival *= 1f - Math.min(.75f, .5f * defense / Math.max(1f, currentStrength));
            if (defense >= currentStrength) continue;

            // Keep the stock cumulative strength and losses for every defense. Market effects use
            // only the native quota left after any live sibling performed its own raid while waiting.
            int remaining = params.raidsPerColony - getRaidCount().getCount(market);
            if (remaining > 0) {
                var station = Misc.getStationIndustry(market);
                if (station != null) {
                    OrbitalStation.disrupt(station);
                    station.reapply();
                }
                for (int i = 0; i < remaining; i++) performRaid(null, market);
            }
            currentStrength = startingStrength * survival;
        }

        if (survival < 1f) {
            for (var fleet : intel.getFleets()) {
                FleetFactoryV3.applyDamageToFleet(fleet, 1f - survival, false, intel.getRandom());
            }
        }
        if (getSuccessFraction() <= 0f) intel.abort();
        setActionFinished(true);
    }

    @Override public boolean canRaid(CampaignFleetAPI fleet, MarketAPI market) {
        return !nativeDurationEnded && !holdsPhysicalArrival(fleet) && super.canRaid(fleet, market);
    }

    @Override public void performRaid(CampaignFleetAPI fleet, MarketAPI market) {
        if (fleet == null || (!nativeDurationEnded && !holdsPhysicalArrival(fleet))) {
            super.performRaid(fleet, market);
        }
    }

    private boolean holdsPhysicalArrival(CampaignFleetAPI fleet) {
        // Native stage initialization can create a fresh AI delegate after the outer hold installed.
        return fleet != null && Boolean.TRUE.equals(fleet.isDoNotAdvanceAI())
                && Boolean.TRUE.equals(fleet.isNoAutoDespawn())
                && held.stream().anyMatch(candidate -> candidate == fleet);
    }

    @Override public void removeAggroMilitaryScripts(boolean clearAssignments) {
        if (clearAssignments && hasHeldSurvivor()) {
            super.removeAggroMilitaryScripts(false);
            for (CampaignFleetAPI fleet : intel.getFleets()) {
                if (held.stream().noneMatch(candidate -> candidate == fleet)) fleet.clearAssignments();
            }
        } else {
            super.removeAggroMilitaryScripts(clearAssignments);
        }
    }

    @Override public void setActionFinished(boolean finished) {
        if (finished && insideNativeAdvance && hasHeldSurvivor()) {
            // Stock directFleets must observe its own deadline immediately. The outer group
            // releases or retires the action after the battle rather than dropping its pending work.
            nativeDurationEnded = true;
            return;
        }
        if (finished) {
            aggregatePending = false;
            nativeDurationEnded = false;
        }
        super.setActionFinished(finished);
    }

    @Override public boolean isActionFinished() {
        return super.isActionFinished() || (insideNativeAdvance && nativeDurationEnded);
    }

    private record StockFields(VarHandle payload, VarHandle originalDuration, VarHandle interval,
                               VarHandle computedSubstages, VarHandle bombardCount,
                               VarHandle stages, VarHandle scripts) {}

    private static final class Access {
        private static final StockFields FIELDS = stockFields();

        private static StockFields stockFields() {
            try {
                var group = MethodHandles.privateLookupIn(GenericRaidFGI.class, MethodHandles.lookup());
                var raid = MethodHandles.privateLookupIn(FGRaidAction.class, MethodHandles.lookup());
                return new StockFields(group.findVarHandle(GenericRaidFGI.class, "raidAction", GenericPayloadAction.class),
                        raid.findVarHandle(FGRaidAction.class, "originalDuration", float.class),
                        raid.findVarHandle(FGRaidAction.class, "interval", IntervalUtil.class),
                        raid.findVarHandle(FGRaidAction.class, "computedSubstages", boolean.class),
                        raid.findVarHandle(FGRaidAction.class, "bombardCount", int.class),
                        raid.findVarHandle(FGRaidAction.class, "stages", List.class),
                        raid.findVarHandle(FGRaidAction.class, "scripts", List.class));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                CoopLog.warn(CoopHeldGroupRaid.class, "Native grouped raid commit hook is unavailable", unavailable);
                return null;
            }
        }
    }
}
