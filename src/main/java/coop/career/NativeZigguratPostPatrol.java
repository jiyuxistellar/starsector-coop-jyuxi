package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FactionAPI.ShipPickMode;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers.OrderFleetInterceptPlayerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionFleetAutoDespawn;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerAction;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger.TriggerActionContext;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import coop.fleet.CoopGuestMirrorHandle;
import org.lwjgl.util.vector.Vector2f;

import java.util.List;
import java.util.Random;
import java.util.UUID;

/** Host-side native Hegemony and Diktat Ziggurat patrols bound to the recovered ship's actual guest. */
final class NativeZigguratPostPatrol extends DelayedFleetEncounter {
    static final String OWNER = "$coopZigguratPatrolOwner";
    static final String MEMBER = "$coopZigguratPatrolMember";
    static final String SCHEDULE = "$coopZigguratPatrolSchedule";
    private static final float INTERCEPT_DAYS = 1000f;

    enum Branch {
        HEGEMONY(Factions.HEGEMONY, "$gaPZ_hegemony"),
        DIKTAT(Factions.DIKTAT, "$gaPZ_diktat"),
        DIKTAT_SECOND(Factions.DIKTAT, "$gaPZ_diktatSecond");

        final String faction;
        final String flag;
        Branch(String faction, String flag) { this.faction = faction; this.flag = flag; }
    }

    private final String schedule;
    private final String owner;
    private final String member;
    private final Branch branch;

    private NativeZigguratPostPatrol(String schedule, String owner, String member, Branch branch) {
        super(new Random(UUID.fromString(CareerBoard.hash(schedule)).getLeastSignificantBits()), "gaPZ");
        this.schedule = schedule;
        this.owner = owner;
        this.member = member;
        this.branch = branch;
    }

    static void schedule(SectorAPI sector, String owner, String member) {
        if (sector != Global.getSector() || sector.getListenerManager() == null || sector.getIntelManager() == null || sector.getScripts() == null
                || !CoopZigguratRecovery.owns(CoopGuestMirrorHandle.current(owner), member)) return;
        var journal = CareerBoard.table(sector.getPersistentData(), "zigguratNativePatrolSchedules");
        install(sector, owner, member, Branch.HEGEMONY, journal);
        install(sector, owner, member, Branch.DIKTAT, journal);
    }

    static boolean scheduleSecond(SectorAPI sector, CampaignFleetAPI first, String owner, String member) {
        if (sector != Global.getSector() || sector.getListenerManager() == null || sector.getIntelManager() == null
                || sector.getScripts() == null || branch(first) != Branch.DIKTAT
                || !owner.equals(first.getMemoryWithoutUpdate().get(OWNER))
                || !member.equals(first.getMemoryWithoutUpdate().get(MEMBER))
                || CoopGuestMirrorHandle.current(owner) == null) return false;
        return install(sector, owner, member, Branch.DIKTAT_SECOND,
                CareerBoard.table(sector.getPersistentData(), "zigguratNativePatrolSchedules"));
    }

    static boolean abortSecondForSurrender(SectorAPI sector, String owner, String member) {
        if (sector.getScripts() == null) return false;
        NativeZigguratPostPatrol match = null;
        for (var script : sector.getScripts()) {
            if (script instanceof NativeZigguratPostPatrol patrol && patrol.branch == Branch.DIKTAT_SECOND
                    && patrol.owner.equals(owner) && patrol.member.equals(member)) {
                if (match != null && match != patrol) return false;
                match = patrol;
            }
        }
        if (match == null) return true;
        match.setAlwaysAbort();
        return Float.compare(match.playerFleetSizeAbortMult, 0f) == 0;
    }

    private static boolean install(SectorAPI sector, String owner, String member, Branch branch,
                                   java.util.Map<String, String> journal) {
        String key = member + "." + branch.name();
        if (journal.containsKey(key)) return owner.equals(journal.get(key));
        if (sector.getScripts().stream().noneMatch(script -> script instanceof NativeZigguratPostPatrol patrol
                && key.equals(patrol.schedule) && owner.equals(patrol.owner))) {
            var patrol = new NativeZigguratPostPatrol(key, owner, member, branch);
            try {
                patrol.install();
                if (!sector.getScripts().contains(patrol)) throw new IllegalStateException("Missing native Ziggurat patrol schedule");
            } catch (RuntimeException | LinkageError failure) {
                sector.removeScript(patrol);
                sector.getIntelManager().removeIntel(patrol);
                sector.getListenerManager().removeListener(patrol);
                throw failure;
            }
        }
        journal.put(key, owner);
        return true;
    }

    private void install() {
        if (branch == Branch.DIKTAT_SECOND) setDelay(10f, 15f);
        else setDelayShort();
        setLocationCoreOnly(true, branch.faction);
        setEncounterFromSomewhereInSystem();
        setRequireFactionPresence(branch.faction);
        setDoNotAbortWhenPlayerFleetTooStrong();
        beginCreate();
        if (branch == Branch.HEGEMONY) {
            triggerCreateFleet(FleetSize.HUGE, FleetQuality.VERY_HIGH, Factions.HEGEMONY, FleetTypes.TASK_FORCE, new Vector2f());
            setFleetSource("coatl", "chicomoztoc");
        } else if (branch == Branch.DIKTAT_SECOND) {
            triggerCreateFleet(FleetSize.MEDIUM, FleetQuality.DEFAULT, Factions.DIKTAT, FleetTypes.INSPECTION_FLEET, new Vector2f());
            setFleetSource("sindria");
            triggerSetFleetFaction(Factions.DIKTAT);
        } else {
            triggerCreateFleet(FleetSize.HUGE, FleetQuality.SMOD_1, Factions.LIONS_GUARD, FleetTypes.PATROL_LARGE, new Vector2f());
            setFleetSource("sindria");
            triggerSetFleetFaction(Factions.DIKTAT);
            triggerFleetSetShipPickMode(ShipPickMode.PRIORITY_THEN_ALL);
            triggerFleetSetNoFactionInName();
            triggerMakeNoRepImpact();
        }
        if (branch != Branch.DIKTAT_SECOND) triggerSetFleetOfficers(OfficerNum.MORE, OfficerQuality.HIGHER);
        triggerSetFleetFlag(branch.flag);
        if (branch == Branch.DIKTAT_SECOND) {
            triggerFleetAllowLongPursuit();
            triggerSetFleetAlwaysPursue();
            triggerOrderFleetInterceptPlayer();
            triggerOrderFleetMaybeEBurn();
        } else {
            triggerSetStandardAggroInterceptFlags();
        }
        triggerFleetMakeImportantPermanent(null);
        triggerFleetAddDefeatTriggerPermanent("GAPZGoAwayTrigger");
        endCreate();
    }

    @Override public void beginCreate() {
        super.beginCreate();
        checker = new GuestSpawnChecker();
        getCurrTrigger().setCondition(checker);
        for (var link : connections) {
            if (link.to == Stage.ENDED && !(link.checker instanceof GlobalBooleanChecker)) link.checker = new GuestAbort();
        }
    }

    @Override public void endCreate() {
        triggerCustomAction(new GuestPlace());
        triggerSetGlobalMemoryValue(globalEndFlag, true);
        endTrigger();
        int bound = 0;
        for (var trigger : getTriggers()) {
            if (trigger.getCondition() != checker) continue;
            int order = CoopKallichorePatrol.uniqueAction(trigger, OrderFleetInterceptPlayerAction.class);
            if (order < 0) continue;
            var actions = trigger.getActions();
            actions.set(order, new CoopKallichorePatrol.GuestIntercept(owner, actions.get(order), OWNER));
            bound++;
        }
        if (bound != 1) throw new IllegalStateException("Unexpected native Ziggurat patrol trigger layout");
        accept(null, null);
    }

    boolean acceptsOrder(TriggerAction order, String player) {
        return owner.equals(player) && actor() != null && getTriggers().stream().anyMatch(trigger ->
                trigger.getCondition() == checker && trigger.getActions().contains(order));
    }

    private CampaignFleetAPI actor() {
        var fleet = CoopKallichorePatrol.mirror(owner);
        return fleet != null && fleet.isAlive() && !fleet.isDespawning()
                && (branch == Branch.DIKTAT_SECOND || CoopZigguratRecovery.owns(fleet, member)) ? fleet : null;
    }

    static boolean bound(CampaignFleetAPI fleet) { return branch(fleet) != null; }

    static Branch branch(CampaignFleetAPI fleet) {
        if (fleet == null) return null;
        var memory = fleet.getMemoryWithoutUpdate();
        var faction = fleet.getFaction();
        if (memory == null || faction == null || !(memory.get(OWNER) instanceof String owner) || owner.isBlank()
                || !(memory.get(MEMBER) instanceof String member) || member.isBlank()) return null;
        Branch matched = null;
        for (var branch : Branch.values()) {
            if (!memory.getBoolean(branch.flag)) continue;
            if (matched != null || !branch.faction.equals(faction.getId())
                    || !(member + "." + branch.name()).equals(memory.get(SCHEDULE))) return null;
            matched = branch;
        }
        return matched;
    }

    static void bindCleanup(CampaignFleetAPI patrol) {
        if (branch(patrol) == null || patrol.getScripts() == null) return;
        for (var script : List.copyOf(patrol.getScripts())) {
            if (script.getClass() != MissionFleetAutoDespawn.class) continue;
            var owner = patrol.getMemoryWithoutUpdate().getString(OWNER);
            patrol.addScript(new GuestPatrolCleanup(patrol, owner));
            patrol.removeScript(script);
            return;
        }
    }

    /** The stock auto-despawn interval follows the guest, including when the host is across the sector. */
    private static final class GuestPatrolCleanup implements EveryFrameScript {
        private final CampaignFleetAPI patrol;
        private final String owner;
        private float awayDays;

        GuestPatrolCleanup(CampaignFleetAPI patrol, String owner) {
            this.patrol = patrol;
            this.owner = owner;
        }

        @Override public boolean isDone() { return !patrol.isAlive() || patrol.isDespawning(); }
        @Override public boolean runWhilePaused() { return false; }

        @Override public void advance(float amount) {
            var sector = Global.getSector();
            if (sector == null || sector.getClock() == null) return;
            var battle = coop.combat.CoopBattleBridge.active();
            if (NativeZigguratPatrolChoice.holds(sector, patrol.getId())
                    || battle != null && battle.holdsDiktatHandoverTarget(patrol.getId())) {
                awayDays = 0f;
                patrol.setNoEngaging(2f);
                return;
            }
            if (patrol.getCurrentAssignment() == null) Misc.giveStandardReturnToSourceAssignments(patrol);
            var actor = CoopGuestMirrorHandle.current(owner);
            boolean away = actor == null || (actor.getContainingLocation() != patrol.getContainingLocation()
                    && Misc.getDistanceLY(actor, patrol) > 3f);
            if (!away) {
                awayDays = 0f;
                return;
            }
            awayDays += sector.getClock().convertToDays(amount);
            if (awayDays > 30f && patrol.getBattle() == null)
                patrol.despawn(FleetDespawnReason.PLAYER_FAR_AWAY, null);
        }
    }

    @Override public void reportFleetTransitingGate(CampaignFleetAPI fleet, SectorEntityToken from, SectorEntityToken to) {
        if (fleet == null || fleet != actor() || from == null || to == null) return;
        if (getCurrentStage() == Stage.WAITING && getElapsedInCurrentStage() < waitDays * 0.9f) return;
        if (Misc.getDistanceLY(from, to) > 2f) madeGateTransit = true;
        if (initialTransitFrom == null) initialTransitFrom = from.getContainingLocation();
    }

    private final class GuestAbort implements ConditionChecker {
        @Override public boolean conditionsMet() { return escaped(actor()); }
    }

    private boolean escaped(CampaignFleetAPI fleet) {
        return fleet != null && madeGateTransit && initialTransitFrom != null
                && Misc.getDistanceLY(initialTransitFrom.getLocation(), fleet.getLocationInHyperspace()) > 2f;
    }

    private final class GuestSpawnChecker extends CanSpawnFleetConditionChecker {
        @Override public void advance(float amount) {
            var fleet = actor();
            if (conditionsMet || fleet == null) return;
            var system = fleet.getStarSystem();
            if (system == null) return;
            if (system != lastSystemPlayerWasIn) daysInSystem = 0f;
            lastSystemPlayerWasIn = system;
            daysInSystem += Global.getSector().getClock().convertToDays(amount);
        }

        @Override public void doCheck() {
            conditionsMet = !isInTimeout() && daysInSystem > daysBeforeInSystem && eligible(actor());
            if (conditionsMet) typePicked = EncounterType.FROM_SOMEWHERE_IN_SYSTEM;
        }

        boolean eligible(CampaignFleetAPI fleet) {
            return fleet != null && lastSystemPlayerWasIn != null && fleet.getStarSystem() == lastSystemPlayerWasIn
                    && fleet.getContainingLocation() == lastSystemPlayerWasIn && fleet.getBattle() == null
                    && !fleet.isInHyperspaceTransition() && !escaped(fleet)
                    && nativeCore(Global.getSector(), lastSystemPlayerWasIn, fleet, branch);
        }
    }

    static boolean nativeCore(SectorAPI sector, StarSystemAPI system, CampaignFleetAPI actor, Branch branch) {
        if (system == null || sector.getEconomy() == null || actor.getLocationInHyperspace() == null
                || sector.getEconomy().getMarkets(system).stream().noneMatch(market -> branch.faction.equals(market.getFactionId()))) return false;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (market.isHidden() || market.getContainingLocation() == null
                    || !market.getContainingLocation().hasTag(Tags.THEME_CORE_POPULATED)) continue;
            if (market.getLocation() != null && Misc.getDistance(market.getLocation(), actor.getLocationInHyperspace()) < 5000f) return true;
        }
        return false;
    }

    private static final class DeferredPlacement extends IllegalStateException {
        DeferredPlacement(String reason) { super(reason); }
    }

    // RC8 removes a trigger after its last action. Leave the same trigger pending on an invalidated
    // encounter. In particular, never run its global end flag after a rejected placement.
    @Override protected void runTriggers() {
        try {
            super.runTriggers();
        } catch (DeferredPlacement changed) {
            Global.getLogger(NativeZigguratPostPatrol.class).warn("Post-recovery patrol deferred " + schedule, changed);
        }
    }

    private final class GuestPlace implements TriggerAction {
        @Override public void doAction(TriggerActionContext context) {
            var actor = actor();
            var patrol = context.fleet;
            if (context.mission != NativeZigguratPostPatrol.this || !(checker instanceof GuestSpawnChecker check)
                    || !check.eligible(actor) || patrol == null || patrol.getCommander() == null
                    || patrol.getFaction() == null || !branch.faction.equals(patrol.getFaction().getId())) {
                throw new DeferredPlacement("Missing or changed Ziggurat patrol, commander, mission or actor");
            }
            var memory = patrol.getMemoryWithoutUpdate();
            var ai = patrol.getAI();
            if (ai == null || memory == null || !owner.equals(memory.get(OWNER))
                    || memory.get(MEMBER) != null && !member.equals(memory.get(MEMBER))
                    || memory.get(SCHEDULE) != null && !schedule.equals(memory.get(SCHEDULE))) {
                throw new DeferredPlacement("Missing AI or conflicting patrol assignment");
            }
            for (var other : Branch.values()) {
                if (other != branch && memory.getBoolean(other.flag)) throw new DeferredPlacement("Conflicting patrol branch");
            }
            var system = actor.getStarSystem();
            boolean placed = false;
            for (var existing : system.getFleets()) {
                if (existing == patrol) placed = true;
                else if (patrol.getId() != null && patrol.getId().equals(existing.getId()))
                    throw new DeferredPlacement("Ambiguous Ziggurat patrol id");
            }
            if (placed) {
                if (member.equals(memory.get(MEMBER)) && schedule.equals(memory.get(SCHEDULE))) return;
                throw new DeferredPlacement("Unrelated fleet already in system");
            }
            var current = patrol.getCurrentAssignment();
            if (current == null || current.getAssignment() != FleetAssignment.INTERCEPT || current.getTarget() != actor) {
                throw new DeferredPlacement("Intercept no longer targets the recovered ship carrier");
            }
            var possibleOrigins = new WeightedRandomPicker<MarketAPI>(genRandom);
            for (var market : Global.getSector().getEconomy().getMarkets(system)) {
                if (market.getPrimaryEntity() == null || market.getFaction() == null) continue;
                if (market.getFaction() == patrol.getFaction()) possibleOrigins.add(market, market.getSize() * 10000f);
                else if (!market.getFaction().isHostileTo(patrol.getFaction())) possibleOrigins.add(market, market.getSize());
            }
            var origin = possibleOrigins.pick();
            Vector2f position = origin == null ? Misc.getPointAtRadius(actor.getLocation(), 3000f)
                    : pickLocationWithinArc(genRandom, actor, Misc.getAngleInDegrees(actor.getLocation(), origin.getPrimaryEntity().getLocation()),
                            30f, 3000f, 3000f, 3000f);
            memory.set(MEMBER, member);
            memory.set(SCHEDULE, schedule);
            var host = Global.getSector().getPlayerFleet();
            if (host != null && host != actor) ai.doNotAttack(host, INTERCEPT_DAYS);
            for (var observer : CoopGuestMirrorHandle.allCurrent().values()) {
                if (observer != actor) ai.doNotAttack(observer, INTERCEPT_DAYS);
            }
            system.addEntity(patrol);
            bindCleanup(patrol);
            patrol.setLocation(position.x, position.y);
            memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET,
                    Misc.getPointAtRadius(actor.getLocation(), 2000f * (0.5f + 0.5f * genRandom.nextFloat())), 2f);
            setTimeout();
        }
    }
}
