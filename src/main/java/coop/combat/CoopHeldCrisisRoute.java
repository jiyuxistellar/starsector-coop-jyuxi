package coop.combat;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.DebugFlags;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.SindrianDiktatPunitiveExpedition;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HIActionStage;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PEActionStage;
import com.fs.starfarer.api.impl.campaign.intel.punitive.PunitiveExpeditionIntel;
import com.fs.starfarer.api.impl.campaign.intel.raid.ActionStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel.RaidStageStatus;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseAssignmentAI.FleetActionDelegate;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexCrisisTarget;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Holds the exact native arrival and dependent off-screen legacy outcomes. */
final class CoopHeldCrisisRoute {
    private CoopHeldCrisisRoute() {}

    static void hold(SectorAPI sector, CampaignFleetAPI fleet) {
        List<EveryFrameScript> fleetScripts = fleet.getScripts();
        List<EveryFrameScript> sectorScripts = sector.getScripts();
        if (fleetScripts == null || sectorScripts == null) return;
        for (EveryFrameScript script : fleetScripts) {
            if (!(script instanceof BaseAssignmentAI ai)) continue;
            var nativeAction = ai.getDelegate();
            if (nativeAction != null && (nativeAction.getClass() == PEActionStage.class
                    || nativeAction.getClass() == HIActionStage.class || nativeAction.getClass() == FGRaidAction.class
                    || CoopNexCrisisTarget.supports(nativeAction)
                    || nativeAction instanceof CoopHeldGroupRaid)) {
                ai.setDelegate(new ArrivalGate(fleet, nativeAction));
            }
        }
        for (EveryFrameScript script : List.copyOf(sectorScripts)) {
            if (script instanceof HeldAction held && held.fleet == fleet && held.sameSubject(sector)) {
                held.waiting = true;
                return;
            }
            if (script instanceof HeldGroupAction held && held.fleet == fleet && held.sameSubject(sector)) {
                held.waiting = true;
                return;
            }
            if (script instanceof HeldLegacyAggregate held && held.track(sector, fleet)) return;
            if (script instanceof GenericRaidFGI group && group.getRaidAction() instanceof FGRaidAction action) {
                var market = soleGroupMarket(sector, group, action);
                if (market != null && hasSoleFleet(group, fleet)) {
                    install(sector, group, new HeldGroupAction(group, action, fleet, market));
                    return;
                }
                if (CoopHeldGroupRaid.hold(sector, group, action, fleet)) return;
            }
            if (!(script instanceof RaidIntel raid)) continue;
            MarketAPI market = openLegacyTarget(raid);
            if (market == null || !market.isInEconomy() || !market.isPlayerOwned()) continue;
            var action = raid.getActionStage();
            if (action == null || raid.getStageIndex(action) < raid.getCurrentStage()) continue;
            var routes = participatingRoutes(sector, raid);
            if (routes == null) continue;
            if (routes.size() == 1 && routes.get(0).getActiveFleet() == fleet) {
                install(sector, raid, new HeldAction(raid, action, routes.get(0), fleet, market));
                return;
            }
            if (routes.size() > 1 && (LegacyClock.forAction(action) != null || NexRaidExpiry.supports(action))) {
                var held = new HeldLegacyAggregate(raid, action, market);
                if (held.track(sector, fleet)) {
                    install(sector, raid, held);
                    return;
                }
            }
        }
    }

    private static void install(SectorAPI sector, EveryFrameScript nativeScript, EveryFrameScript timer) {
        try {
            sector.addScript(timer);
            sector.removeScript(nativeScript);
        } catch (RuntimeException | LinkageError ex) {
            sector.removeScript(timer);
            if (!sector.getScripts().contains(nativeScript)) sector.addScript(nativeScript);
            CoopLog.warn(CoopHeldCrisisRoute.class, "Unable to defer the held fleet's native crisis clock", ex);
        }
    }

    static void release(SectorAPI sector, CampaignFleetAPI fleet) {
        List<EveryFrameScript> fleetScripts = fleet.getScripts();
        if (fleetScripts != null) for (EveryFrameScript script : fleetScripts) {
            if (script instanceof BaseAssignmentAI ai && ai.getDelegate() instanceof ArrivalGate gate
                    && gate.fleet == fleet) ai.setDelegate(gate.original);
        }
        List<EveryFrameScript> sectorScripts = sector.getScripts();
        if (sectorScripts != null) for (EveryFrameScript script : sectorScripts) {
            if (script instanceof HeldAction held && held.fleet == fleet) held.waiting = false;
            if (script instanceof HeldGroupAction held && held.fleet == fleet) held.waiting = false;
            if (script instanceof HeldLegacyAggregate held) held.untrack(fleet);
            if (script instanceof GenericRaidFGI group && group.getRaidAction() instanceof CoopHeldGroupRaid gated)
                gated.untrack(fleet);
        }
    }

    static FleetActionDelegate underlyingDelegate(FleetActionDelegate delegate) {
        return delegate instanceof ArrivalGate gate ? gate.original : delegate;
    }

    static FleetActionDelegate withUnderlyingDelegate(FleetActionDelegate delegate, FleetActionDelegate target) {
        return delegate instanceof ArrivalGate gate ? new ArrivalGate(gate.fleet, target) : target;
    }

    private static MarketAPI openLegacyTarget(RaidIntel raid) {
        if (raid.isEnding() || raid.isEnded() || raid.isFailed()) return null;
        if (raid instanceof PunitiveExpeditionIntel expedition && (raid.getClass() == PunitiveExpeditionIntel.class
                || raid.getClass().getName().equals("exerelin.campaign.intel.Nex_PunitiveExpeditionIntel"))) {
            var action = expedition.getActionStage();
            return action != null && action.getClass() == PEActionStage.class && expedition.getOutcome() == null
                    ? expedition.getTarget() : null;
        }
        if (raid.getClass() == HegemonyInspectionIntel.class) {
            var inspection = (HegemonyInspectionIntel) raid;
            return inspection.getOutcome() == null ? inspection.getTarget() : null;
        }
        return CoopNexCrisisTarget.market(raid);
    }

    private static List<RouteData> participatingRoutes(SectorAPI sector, RaidIntel raid) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(RouteManager.KEY) instanceof RouteManager manager)) return null;
        var routes = manager.getRoutesForSource(raid.getRouteSourceId());
        if (routes.stream().anyMatch(route -> route.getSpawner() != raid)) return null;
        // BaseRaidStage excludes routes already assigned to return independently from the active operation.
        return routes.stream().filter(route -> !BaseRaidStage.STRAGGLER.equals(route.getCustom())).toList();
    }

    private static RouteData soleRoute(SectorAPI sector, RaidIntel raid) {
        var routes = participatingRoutes(sector, raid);
        return routes != null && routes.size() == 1 ? routes.get(0) : null;
    }

    private static MarketAPI soleGroupMarket(SectorAPI sector, GenericRaidFGI group, FGRaidAction action) {
        if ((group.getClass() != GenericRaidFGI.class && group.getClass() != SindrianDiktatPunitiveExpedition.class)
                || action.getClass() != FGRaidAction.class
                || group.getRaidAction() != action || group.getParams() == null || !group.getParams().playerTargeted
                || group.isEnding() || group.isEnded() || group.isAborted() || action.isActionFinished()
                || !group.isSpawnedFleets() || group.isSpawning()) return null;
        // After physical spawn the stock group's abstract route has been removed from RouteManager.
        // Only this one market must depend on the held fleet's remaining action.
        var memory = sector.getMemoryWithoutUpdate();
        var abstractRoute = group.getRoute();
        if (memory == null || abstractRoute == null || !(memory.get(RouteManager.KEY) instanceof RouteManager manager)
                || manager.getRoutesForSource(abstractRoute.getSource()).contains(abstractRoute)) return null;
        var params = action.getParams();
        if (params == null || params.allowAnyHostileMarket || params.tryToCaptureObjectives
                || params.allowedTargets.size() != 1) return null;
        var market = params.allowedTargets.get(0);
        return market != null && market.isInEconomy() && market.isPlayerOwned() && action.canRaid(null, market) ? market : null;
    }

    private static boolean hasSoleFleet(GenericRaidFGI group, CampaignFleetAPI fleet) {
        var fleets = group.getFleets();
        return fleets.size() == 1 && fleets.get(0) == fleet && fleet.isAlive();
    }

    private static final class HeldLegacyAggregate implements EveryFrameScript {
        private final RaidIntel raid;
        private final ActionStage action;
        private final MarketAPI market;
        private final String faction;
        private final Map<RouteData, CampaignFleetAPI> heldRoutes = new LinkedHashMap<>();
        private boolean detached;

        HeldLegacyAggregate(RaidIntel raid, ActionStage action, MarketAPI market) {
            this.raid = raid;
            this.action = action;
            this.market = market;
            faction = market.getFactionId();
        }

        private boolean open() {
            return raid.getActionStage() == action && raid.getStageIndex(action) >= raid.getCurrentStage()
                    && action.getStatus() == RaidStageStatus.ONGOING && openLegacyTarget(raid) == market
                    && market.isInEconomy() && market.isPlayerOwned() && Objects.equals(faction, market.getFactionId());
        }

        boolean track(SectorAPI sector, CampaignFleetAPI fleet) {
            if (detached || !open() || !fleet.isAlive()) return false;
            var routes = participatingRoutes(sector, raid);
            if (routes == null) return false;
            for (RouteData route : routes) {
                if (route.getActiveFleet() != fleet) continue;
                heldRoutes.put(route, fleet);
                return true;
            }
            return false;
        }

        void untrack(CampaignFleetAPI fleet) {
            heldRoutes.values().removeIf(held -> held == fleet);
        }

        @Override public void advance(float amount) {
            SectorAPI sector = Global.getSector();
            if (sector == null || detached) return;
            var routes = open() ? participatingRoutes(sector, raid) : null;
            if (routes == null) heldRoutes.clear();
            else heldRoutes.entrySet().removeIf(entry -> !routes.contains(entry.getKey())
                    || entry.getKey().getActiveFleet() != entry.getValue()
                    || !entry.getValue().isAlive()
                    || !Boolean.TRUE.equals(entry.getValue().isDoNotAdvanceAI())
                    || !Boolean.TRUE.equals(entry.getValue().isNoAutoDespawn()));
            VarHandle clock = LegacyClock.forAction(action);
            boolean nexRaid = NexRaidExpiry.supports(action);
            if ((clock == null && !nexRaid) || heldRoutes.isEmpty()) {
                if (!sector.getScripts().contains(raid)) sector.addScript(raid);
                sector.removeScript(this);
                detached = true;
            } else if (raid.getStageIndex(action) == raid.getCurrentStage() && dependsOnHeldFleet()) {
                int originalStage = raid.getCurrentStage();
                boolean advanced = nexRaid ? NexRaidExpiry.advance(action, Misc.getDays(amount), () -> raid.advance(amount))
                        : advanceWithExpiryHeld(clock, amount);
                if (advanced) {
                    if (nexRaid && raid.getCurrentStage() > originalStage && action.getStatus() == RaidStageStatus.SUCCESS)
                        raid.setExtraDays(Math.max(0f, raid.getExtraDays() - action.getExtraDaysUsed()));
                    return;
                }
            }
            raid.advance(amount);
        }

        private boolean dependsOnHeldFleet() {
            var system = market.getStarSystem();
            if (system == null || (action instanceof HIActionStage && !market.getFaction().isHostileTo(raid.getFaction()))) {
                return false;
            }
            var attacker = raid.getFaction();
            return heldRoutes.values().stream().anyMatch(fleet -> fleet.getContainingLocation() == system
                    && fleet.getFaction() == attacker && !fleet.isStationMode()
                    && !fleet.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_TRADE_FLEET)
                    && !fleet.getMemoryWithoutUpdate().getBoolean(MemFlags.MEMORY_KEY_SMUGGLER));
        }

        private boolean advanceWithExpiryHeld(VarHandle clock, float amount) {
            float remaining = (float) clock.get(action);
            if (!Float.isFinite(remaining) || remaining > 0f || !Float.isFinite(amount) || amount < 0f) return false;
            if (RouteManager.isPlayerInSpawnRange(market.getPrimaryEntity())) return false;
            float days = Misc.getDays(amount);
            float elapsed = remaining - days;
            // Both RC8 stages check status inside super.advance before decrementing this field.
            if (action instanceof PEActionStage && (DebugFlags.PUNITIVE_EXPEDITION_DEBUG || DebugFlags.FAST_RAIDS)) {
                elapsed -= days * 100f;
            }
            if (!Float.isFinite(elapsed)) return false;
            clock.set(action, 1f);
            try {
                raid.advance(amount);
                remaining = elapsed;
            } finally {
                clock.set(action, remaining);
            }
            return true;
        }

        @Override public boolean isDone() { return detached || raid.isDone(); }
        @Override public boolean runWhilePaused() { return raid.runWhilePaused(); }
    }

    /** D's raiders use the stock elapsed cutoff, which can resolve all routes in one call. */
    static final class NexRaidExpiry {
        private static final VarHandle DEADLINE = stageField("maxDays");
        private static final VarHandle ELAPSED = stageField("elapsed");

        static boolean supports(ActionStage action) {
            if (action == null || DEADLINE == null || ELAPSED == null) return false;
            return switch (action.getClass().getName()) {
                case "exerelin.campaign.intel.raid.NexRaidActionStage",
                     "exerelin.campaign.intel.raid.RemnantRaidActionStage" -> true;
                default -> false;
            };
        }

        static boolean advance(ActionStage action, float days, Runnable nativeAdvance) {
            if (!supports(action) || !Float.isFinite(days) || days < 0f) return false;
            float original = (float) DEADLINE.get(action);
            float elapsed = (float) ELAPSED.get(action) + days;
            float guard = Math.nextUp(elapsed);
            if (!Float.isFinite(original) || !Float.isFinite(guard) || elapsed <= original) return false;
            // Let stock route work and actual successes go through. Before a pending fleet resumes,
            // temporarily defer only the elapsed cutoff and the associated aggregate autoresolve.
            DEADLINE.set(action, guard);
            try {
                nativeAdvance.run();
            } finally {
                DEADLINE.set(action, original);
            }
            return true;
        }

        private static VarHandle stageField(String name) {
            try {
                return MethodHandles.privateLookupIn(BaseRaidStage.class, MethodHandles.lookup())
                        .findVarHandle(BaseRaidStage.class, name, float.class);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopHeldCrisisRoute.class, "Native Nex raid expiry is unavailable", failure);
                return null;
            }
        }
    }

    private static final class LegacyClock {
        private static final VarHandle PUNITIVE = find(PEActionStage.class);
        private static final VarHandle INSPECTION = find(HIActionStage.class);

        static VarHandle forAction(ActionStage action) {
            if (action.getClass() == PEActionStage.class) return PUNITIVE;
            if (action.getClass() == HIActionStage.class) return INSPECTION;
            return null;
        }

        private static VarHandle find(Class<?> stage) {
            try {
                return MethodHandles.privateLookupIn(stage, MethodHandles.lookup())
                        .findVarHandle(stage, "untilAutoresolve", float.class);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopHeldCrisisRoute.class, "Native legacy crisis expiry is unavailable", failure);
                return null;
            }
        }
    }

    private static final class HeldGroupAction implements EveryFrameScript {
        private final GenericRaidFGI group;
        private final FGRaidAction action;
        private final CampaignFleetAPI fleet;
        private final MarketAPI market;
        private final String faction;
        private boolean waiting = true;
        private boolean detached;
        private float deferredAmount;

        HeldGroupAction(GenericRaidFGI group, FGRaidAction action, CampaignFleetAPI fleet, MarketAPI market) {
            this.group = group;
            this.action = action;
            this.fleet = fleet;
            this.market = market;
            faction = market.getFactionId();
        }

        private boolean sameSubject(SectorAPI sector) {
            return ownsMarketAction(sector) && hasSoleFleet(group, fleet);
        }

        private boolean ownsMarketAction(SectorAPI sector) {
            return soleGroupMarket(sector, group, action) == market && Objects.equals(faction, market.getFactionId());
        }

        @Override public void advance(float amount) {
            SectorAPI sector = Global.getSector();
            if (sector == null || detached) return;
            boolean same = sameSubject(sector);
            if (waiting && same) {
                if (group.getCurrentAction() != action) {
                    group.advance(amount);
                } else if (Float.isFinite(amount) && amount > 0f && Float.isFinite(deferredAmount + amount)) {
                    deferredAmount += amount;
                }
                return;
            }
            // Stock group advancement prunes the actual battle losses and determines the result.
            var survivors = group.getFleets();
            boolean lostSoleFleet = !waiting && !fleet.isAlive()
                    && (survivors.isEmpty() || (survivors.size() == 1 && survivors.get(0) == fleet));
            float elapsed = group.getCurrentAction() == action && ownsMarketAction(sector) && (same || lostSoleFleet)
                    ? deferredAmount : 0f;
            deferredAmount = 0f;
            if (!sector.getScripts().contains(group)) sector.addScript(group);
            sector.removeScript(this);
            detached = true;
            group.advance(amount + elapsed);
        }

        @Override public boolean isDone() { return detached || group.isDone(); }
        @Override public boolean runWhilePaused() { return group.runWhilePaused(); }
    }

    private static final class HeldAction implements EveryFrameScript {
        private final RaidIntel raid;
        private final ActionStage action;
        private final RouteData route;
        private final CampaignFleetAPI fleet;
        private final MarketAPI market;
        private final String faction;
        private boolean waiting = true;
        private boolean detached;
        private float deferredAmount;

        private HeldAction(RaidIntel raid, ActionStage action, RouteData route, CampaignFleetAPI fleet, MarketAPI market) {
            this.raid = raid;
            this.action = action;
            this.route = route;
            this.fleet = fleet;
            this.market = market;
            faction = market.getFactionId();
        }

        private boolean sameSubject(SectorAPI sector) {
            return raid.getActionStage() == action && raid.getStageIndex(action) >= raid.getCurrentStage()
                    && action.getStatus() == RaidStageStatus.ONGOING && openLegacyTarget(raid) == market
                    && market.isInEconomy() && market.isPlayerOwned() && Objects.equals(faction, market.getFactionId())
                    && soleRoute(sector, raid) == route && route.getActiveFleet() == fleet && fleet.isAlive();
        }

        @Override public void advance(float amount) {
            SectorAPI sector = Global.getSector();
            if (sector == null || detached) return;
            boolean same = sameSubject(sector);
            boolean actionOpen = raid.getStageIndex(action) == raid.getCurrentStage()
                    && action.getStatus() == RaidStageStatus.ONGOING && openLegacyTarget(raid) == market
                    && market.isInEconomy() && market.isPlayerOwned() && Objects.equals(faction, market.getFactionId());
            if (waiting && same && actionOpen) {
                if (Float.isFinite(amount) && amount > 0f && Float.isFinite(deferredAmount + amount)) {
                    deferredAmount += amount;
                }
                return;
            }
            if (waiting && same) {
                raid.advance(amount);
                return;
            }
            // Native advancement reads the actual campaign fleet and market after the hold.
            // A destroyed fleet's native route may already have been removed by RouteManager.
            boolean lostOnlyHeldRoute = false;
            if (!waiting && !fleet.isAlive()) {
                var routes = participatingRoutes(sector, raid);
                lostOnlyHeldRoute = routes != null && (routes.isEmpty() || (routes.size() == 1 && routes.get(0) == route));
            }
            float elapsed = actionOpen && (same || lostOnlyHeldRoute) ? deferredAmount : 0f;
            deferredAmount = 0f;
            if (!sector.getScripts().contains(raid)) sector.addScript(raid);
            sector.removeScript(this);
            detached = true;
            raid.advance(amount + elapsed);
        }

        @Override public boolean isDone() { return detached || raid.isDone(); }
        @Override public boolean runWhilePaused() { return raid.runWhilePaused(); }
    }

    private static final class ArrivalGate implements FleetActionDelegate {
        private final CampaignFleetAPI fleet;
        private final FleetActionDelegate original;

        ArrivalGate(CampaignFleetAPI fleet, FleetActionDelegate original) {
            this.fleet = fleet;
            this.original = original;
        }

        @Override public boolean canRaid(CampaignFleetAPI actor, MarketAPI market) {
            return actor != fleet && original.canRaid(actor, market);
        }

        @Override public void performRaid(CampaignFleetAPI actor, MarketAPI market) {
            if (actor != fleet) original.performRaid(actor, market);
        }

        @Override public String getRaidApproachText(CampaignFleetAPI actor, MarketAPI market) {
            return original.getRaidApproachText(actor, market);
        }

        @Override public String getRaidActionText(CampaignFleetAPI actor, MarketAPI market) {
            return original.getRaidActionText(actor, market);
        }

        @Override public String getRaidPrepText(CampaignFleetAPI actor, SectorEntityToken from) {
            return original.getRaidPrepText(actor, from);
        }

        @Override public String getRaidInSystemText(CampaignFleetAPI actor) {
            return original.getRaidInSystemText(actor);
        }

        @Override public String getRaidDefaultText(CampaignFleetAPI actor) {
            return original.getRaidDefaultText(actor);
        }
    }
}
