package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.CampaignObjective;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.util.Misc;
import coop.util.CoopLog;

import java.util.List;
import java.util.function.BiFunction;

/** Performs native world writes after the campaign ledger accepts a skeleton delta. */
final class CoopSkeletonNativeWrites {
    private final BiFunction<SectorAPI, String, SectorEntityToken> findEntity;

    CoopSkeletonNativeWrites(BiFunction<SectorAPI, String, SectorEntityToken> findEntity) {
        this.findEntity = findEntity;
    }

    void apply(CoopWorldDelta delta) {
        apply(delta, null);
    }

    void apply(CoopWorldDelta delta, CampaignFleetAPI capturingGuest) {
        var sector = Global.getSector();
        if (sector == null) return;
        switch (delta.kind()) {
            case OBJECTIVE_OWNERSHIP -> applyObjectiveOwnership(sector, delta, capturingGuest);
            case GATE_ACTIVATED -> applyGateState(sector, delta);
            case SURVEY -> applySurveyLevel(sector, delta);
            case RUINS_EXPLORED -> applyRuinsExplored(sector, delta);
            default -> throw new IllegalArgumentException("not a campaign skeleton delta: " + delta.kind());
        }
    }

    /**
     * Flip a campaign objective's owner the way vanilla's own capture does — {@code setFaction} plus
     * clearing the non-functional memory flag ({@code rulecmd/salvage/Objectives.control}, api_src
     * lines 304-312). Runs on both roles since Phase 12c: host&rarr;guest for a war-sim flip, and
     * guest&rarr;host for an objective the guest captured in its own dialog.
     *
     * The host also reports a witnessed guest seizure to the stock war simulation. Replayed
     * world state on guests carries no capture witness.
     */
    private void applyObjectiveOwnership(SectorAPI sector, CoopWorldDelta delta, CampaignFleetAPI capturingGuest) {
        String factionId = delta.newStateJson().trim();
        if (factionId.isEmpty()) {
            return;
        }
        SectorEntityToken objective = findEntity.apply(sector, delta.entityId());
        if (objective == null) {
            CoopLog.warn(CoopSkeletonNativeWrites.class, "OBJECTIVE_OWNERSHIP for unknown entity "
                    + delta.entityId() + "; skipping");
            return;
        }
        var current = objective.getFaction();
        if (!CoopSkeletonMutationWatcher.shouldSetObjectiveFaction(
                current == null ? null : current.getId(), factionId)) {
            return;
        }
        objective.setFaction(factionId);
        MemoryAPI memory = objective.getMemoryWithoutUpdate();
        if (memory != null) {
            memory.unset(MemFlags.OBJECTIVE_NON_FUNCTIONAL);
        }
        var next = objective.getFaction();
        if (next != null && next.isPlayerFaction() && !objective.hasTag(Tags.COMM_RELAY)
                && objective.getCustomPlugin() instanceof CampaignObjective plugin) plugin.setHacked(false);
        if (current != null && next != null && factionId.equals(next.getId()) && sector.getListenerManager() != null
                && witnessed(capturingGuest, objective) && !delta.consumed()) {
            ListenerUtil.reportObjectiveChangedHands(objective, current, next);
        }
        CoopLog.info(CoopSkeletonNativeWrites.class, "Coop applied OBJECTIVE_OWNERSHIP entity="
                + delta.entityId() + " faction=" + factionId);
    }

    static boolean witnessed(CampaignFleetAPI guest, SectorEntityToken objective) {
        if (guest == null || objective == null || !guest.isAlive() || guest.isDespawning() || guest.getBattle() != null || !objective.hasTag(Tags.OBJECTIVE)
                || guest.getContainingLocation() == null || guest.getContainingLocation() != objective.getContainingLocation()
                || guest.getLocation() == null || objective.getLocation() == null) return false;
        float dx = guest.getLocation().x - objective.getLocation().x;
        float dy = guest.getLocation().y - objective.getLocation().y;
        float range = Math.max(250, guest.getRadius() + objective.getRadius() + 100);
        return dx * dx + dy * dy <= range * range;
    }

    /**
     * Mirror the peer's gate state. Vanilla's {@code madeActive} latch is private and derived
     * ({@code GateEntityPlugin.advance}, api_src lines 274-284, sets it once
     * {@code canUseGates() && isScanned(entity)}), so setting the inputs is both sufficient and
     * reflection-free: this client's own gate plugin latches on its next frame.
     *
     * <p>The sector-global flags are applied even when the gate itself does not resolve — they are
     * the half that makes every gate usable — and are only ever set, never unset.
     *
     * <p>Runs on both roles now that either player can scan: host&rarr;guest carries the story's
     * activation plus {@code $canScanGates}, guest&rarr;host carries the guest's own scan.
     * {@code $numGatesScanned} is <em>not</em> on the wire — it is derived here instead, by calling
     * vanilla's own {@code addGateScanned()} whenever this client actually flips a gate's scanned
     * flag from a peer report. That keeps the counter equal to the number of gates this client knows
     * to be scanned on both sides (the Galatia questline reads it as a rules condition) without a
     * shared counter two independent polls would have to agree on.
     */
    private void applyGateState(SectorAPI sector, CoopWorldDelta delta) {
        CoopSkeletonMutationWatcher.GateState state =
                CoopSkeletonMutationWatcher.decodeGateState(delta.newStateJson());
        MemoryAPI sectorMemory = sector.getMemoryWithoutUpdate();
        SectorEntityToken gate = findEntity.apply(sector, delta.entityId());
        if (gate == null) {
            CoopLog.warn(CoopSkeletonNativeWrites.class, "GATE_ACTIVATED for unknown entity "
                    + delta.entityId() + "; applying sector gate flags only");
        }
        CoopSkeletonMutationWatcher.GateApply apply = CoopSkeletonMutationWatcher.decideGate(state,
                sectorMemory != null && sectorMemory.getBoolean(GateEntityPlugin.GATES_ACTIVE),
                sectorMemory != null && sectorMemory.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES),
                gate == null || GateEntityPlugin.isScanned(gate),
                sectorMemory != null && sectorMemory.getBoolean(GateEntityPlugin.CAN_SCAN_GATES));
        if (apply.isNoOp()) {
            return;
        }
        if (sectorMemory != null) {
            setGateFlag(sectorMemory, apply.setGatesActive(), GateEntityPlugin.GATES_ACTIVE);
            setGateFlag(sectorMemory, apply.setCanUseGates(), GateEntityPlugin.PLAYER_CAN_USE_GATES);
            setGateFlag(sectorMemory, apply.setCanScanGates(), GateEntityPlugin.CAN_SCAN_GATES);
        }
        applyScannedGate(delta, gate, apply);
        CoopLog.info(CoopSkeletonNativeWrites.class, "Coop applied GATE_ACTIVATED entity="
                + delta.entityId() + " " + apply);
    }

    private static void setGateFlag(MemoryAPI memory, boolean required, String flag) {
        if (required) memory.set(flag, true);
    }

    private void applyScannedGate(CoopWorldDelta delta, SectorEntityToken gate,
                                  CoopSkeletonMutationWatcher.GateApply apply) {
        if (!apply.setScanned() || gate.getMemoryWithoutUpdate() == null) return;
        gate.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
        // Vanilla's own counter, bumped exactly where rules.csv bumps it (alongside
        // "$gateScanned = true"). Idempotent because decideGate only asks for the write when the
        // flag is not already set.
        GateEntityPlugin.addGateScanned();
        // 2026-09-14 (S4-H): the flag and the counter are only two thirds of vanilla's
        // gateScanSel rule; the third is "GateCMD notifyScanned", which puts the gate into
        // GateEntityPlugin.getGateData().scanned (what the Intel > Gates tab lists) and advances
        // the gate plugin once so it activates at once when the quest is already done. Without
        // it the peer's map showed the gate scanned while its intel tab did not.
        try {
            GateCMD.notifyScanned(gate);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopSkeletonNativeWrites.class, "Coop GATE_ACTIVATED entity="
                    + delta.entityId() + ": GateCMD.notifyScanned threw; the gate is flagged"
                    + " scanned but may be missing from the Gates intel tab", ex);
        }
        coop.career.AcademyGateSurvey.afterSharedScan(Global.getSector(), gate);
    }

    /**
     * Raise a planet's survey level to the reported one (Phase 12c, plan gap 5). Max-wins by ordinal:
     * the level is monotonic in vanilla (nothing ever lowers it), so taking the higher of the two
     * makes the apply idempotent, commutative and reorder-proof — a SEEN arriving after a FULL, which
     * two independently polling clients can absolutely produce, is simply dropped.
     *
     * <p>FULL goes through {@code Misc.setFullySurveyed} (api_src {@code util/Misc.java:3003-3009})
     * rather than the plain setter, because the enum is only half of "fully surveyed": vanilla also
     * flips every {@code MarketConditionAPI.setSurveyed} bit, and without that the peer's planet reads
     * as FULL with its conditions still hidden. {@code withNotification=false} — the message belongs
     * to the player who actually ran the survey.
     */
    private void applySurveyLevel(SectorAPI sector, CoopWorldDelta delta) {
        MarketAPI market = planetMarketForDelta(sector, delta);
        if (market == null) {
            return;
        }
        MarketAPI.SurveyLevel incoming;
        try {
            incoming = MarketAPI.SurveyLevel.valueOf(delta.newStateJson().trim());
        } catch (IllegalArgumentException ex) {
            CoopLog.warn(CoopSkeletonNativeWrites.class, "SURVEY entity=" + delta.entityId()
                    + " carries unknown level '" + delta.newStateJson() + "'; skipping");
            return;
        }
        MarketAPI.SurveyLevel current = market.getSurveyLevel();
        if (current != null && incoming.ordinal() <= current.ordinal()) {
            return;
        }
        if (incoming == MarketAPI.SurveyLevel.FULL) {
            setFullySurveyed(market);
        } else {
            market.setSurveyLevel(incoming);
        }
        CoopLog.info(CoopSkeletonNativeWrites.class, "Coop applied SURVEY entity=" + delta.entityId()
                + " level=" + incoming + " (was " + current + ")");
    }

    /**
     * Vanilla's routine first, so an engine update to it is picked up for free. Its two writes are
     * repeated inline if the class will not load: every static field on {@code Misc} initializes off
     * {@code Global.getSettings()} ({@code util/Misc.java:196}), which exists in the game and not in
     * a unit test, and a {@code NoClassDefFoundError} there must not cost the guest its survey.
     */
    private static void setFullySurveyed(MarketAPI market) {
        try {
            Misc.setFullySurveyed(market, null, false);
            return;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopSkeletonNativeWrites.class,
                    "Misc.setFullySurveyed unavailable; applying its writes directly", ex);
        }
        List<MarketConditionAPI> conditions = market.getConditions();
        if (conditions != null) {
            for (MarketConditionAPI condition : conditions) {
                if (condition != null) {
                    condition.setSurveyed(true);
                }
            }
        }
        market.setSurveyLevel(MarketAPI.SurveyLevel.FULL);
    }

    /**
     * Mirror the {@code $ruinsExplored} flag vanilla's {@code salRuins_postSalvagePerform} rule sets
     * on the acting client only. One-way: the flag is never cleared, so a report that says anything
     * but {@code true} is ignored rather than unsetting a flag the local player earned.
     */
    private void applyRuinsExplored(SectorAPI sector, CoopWorldDelta delta) {
        if (!Boolean.parseBoolean(delta.newStateJson().trim())) {
            return;
        }
        MarketAPI market = planetMarketForDelta(sector, delta);
        if (market == null) {
            return;
        }
        MemoryAPI memory = market.getMemoryWithoutUpdate();
        if (memory == null
                || memory.getBoolean(CoopSkeletonMutationWatcher.RUINS_EXPLORED_FLAG)) {
            return;
        }
        memory.set(CoopSkeletonMutationWatcher.RUINS_EXPLORED_FLAG, true);
        CoopLog.info(CoopSkeletonNativeWrites.class, "Coop applied RUINS_EXPLORED entity="
                + delta.entityId());
    }

    /** Resolves the planet market a {@link CoopWorldDelta.Kind#SURVEY}-family delta targets. */
    private MarketAPI planetMarketForDelta(SectorAPI sector, CoopWorldDelta delta) {
        SectorEntityToken entity = findEntity.apply(sector, delta.entityId());
        MarketAPI market = entity == null ? null : entity.getMarket();
        if (market == null) {
            CoopLog.warn(CoopSkeletonNativeWrites.class, delta.kind() + " for entity "
                    + delta.entityId() + " with no market here; skipping");
        }
        return market;
    }

}
