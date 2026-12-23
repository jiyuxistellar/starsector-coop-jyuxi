package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.StrategicModulePlugin;
import com.fs.starfarer.api.campaign.ai.TacticalModulePlugin;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.fleet.CoopGuestMirrorHandle;
import coop.career.CoopKallichorePatrol;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;
import coop.time.CoopFastForwardLock;
import coop.util.CoopDebug;
import coop.util.CoopLog;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongPredicate;

/**
 * Host-side bridge between vanilla's own pursuit AI and the guest's local combat (Phase 14, rebuilt by
 * Phase 14b).
 *
 * <h2>What changed in 14b, and why</h2>
 * Phase 14 concluded that "vanilla never retasks to hunt the mirror" and made this class the
 * <em>initiator</em>: it injected {@code addAssignmentAtStart(INTERCEPT, mirror, ...)} to fake a chase
 * and fired {@code ENGAGE_GUEST} at a flat 500 su whenever a hostile's {@code pickEncounterOption}
 * said ENGAGE. Both halves were wrong.
 *
 * <ul>
 *   <li><b>The spike watched the wrong signal.</b> Vanilla pursuit is not an assignment change at all —
 *       {@code TacticalModule} never touches assignments; it steers with
 *       {@code fleet.setMoveDestination(...)} ({@code nb/com/fs/starfarer/campaign/ai/TacticalModule
 *       .java:673-676}) after storing the quarry in {@code this.target} (:1049-1058). Watching
 *       assignments could never have seen a native chase.</li>
 *   <li><b>Nothing excludes the mirror as a hunt candidate.</b> {@code canBeEngaged()} and the
 *       {@code noEngaging} fader — the per-frame shield the mirror carries — appear <em>nowhere</em> in
 *       {@code TacticalModule} or {@code StrategicModule}; they are read only by {@code BaseLocation}'s
 *       battle-initiation code. The one flag that does exclude a target is
 *       {@code $cfai_ignoredByOtherFleets} ({@code StrategicModule.java:505}), which Phase 14 removed
 *       from mirror creation. The mirror also gets <em>less</em> protection than the real player fleet:
 *       {@code Misc.isPlayerOrCombinedPlayerPrimary} is false for it, so the "doesn't know who you are"
 *       early-out in {@code isHostileTo} (:1110-1112) and the {@code $cfai_recentlyDefeatedByPlayer}
 *       check (:321-323, guarded by {@code isPlayerFleet()} at :282) both skip it.</li>
 *   <li><b>The injected INTERCEPT was a permanent engage licence.</b> {@code isAllowedToEngage} clears
 *       every ignore flag when the fleet's current assignment already targets the entity
 *       ({@code StrategicModule.java:510-512}) and short-circuits the whole give-up heuristic for an
 *       INTERCEPT pointed at its own target (:551-553, :638-640). The playtest showed the consequence:
 *       {@code Coop injected INTERCEPT->guest mirror on Raiders (pirates)} repeating on the dot every
 *       30 s for ten minutes — a siege vanilla would have abandoned after a day and a half.</li>
 * </ul>
 *
 * <h2>The model now: read vanilla's decision, don't override it</h2>
 * The primary signal is {@code ai.getTacticalModule().getTarget() == mirror}. By the time that holds,
 * vanilla has already selected the mirror as its tactical target after visibility, hostility,
 * strength/personality and pursuit-patience checks. However, it can be a frame late when the real
 * guest pilots directly into a hostile: collision processing can run before the AI target updates.
 * Therefore the primary model also has a narrow <b>contact guard</b>: when the engine's side-effect-free
 * {@code pickEncounterOption(...)} says this hostile would ENGAGE, and the latency/speed-adjusted
 * contact envelope has been reached, the watcher hands the encounter to the guest even if
 * {@code huntingMirror} has not caught up. It does not trigger this guard while the fleets are far
 * apart, and it does not override a vanilla non-engage encounter choice.
 *
 * <p>This is a pre-contact safety handoff, not a hard engine lock. It substantially narrows the race
 * window but requires in-game testing to verify that the host watcher always runs before the engine's
 * battle-initiation/autoresolve path on supported Starsector builds.
 *
 * <p>Visible pursuit is now vanilla's own {@code setMoveDestination}. Nothing is injected.
 *
 * <h2>The fallback, behind a flag</h2>
 * It is possible that some gate not visible in the decompile keeps a mirror out of the candidate loop
 * in practice. {@code -Dcoop.pursuit.synthesized=true} (or the sector memory flag
 * {@code $coopSynthesizedPursuit}) switches to a synthesized model that re-implements the same gates
 * through public API — visibility, {@code isAllowedToEngage}, the pursuit-patience budget, the
 * all-civilian veto — and steers with {@link TacticalModulePlugin#setPriorityTarget} (:1085-1089),
 * which overrides target selection (:461-466) <em>without</em> touching assignments, so
 * {@code isAllowedToEngage} keeps applying instead of being short-circuited the way the old INTERCEPT
 * injection short-circuited it. Default off; the smoke test decides which model is live.
 *
 * <h2>Post-defeat protection</h2>
 * A fleet the guest just beat used to re-fire {@code ENGAGE_GUEST} as soon as its cooldown lapsed.
 * Vanilla's own answer is {@code $cfai_recentlyDefeatedByPlayer}, which is useless here (player-fleet
 * only). The mechanism that works against an arbitrary target is the do-not-attack tracker:
 * {@code StrategicModule.isAllowedToEngage} consults it <em>first</em>, unconditionally, above the
 * assignment-target override that defeats the ignore flags ({@code StrategicModule.java:500-502}).
 * {@link #noteBattleConcluded} queues it and the next scan applies it, following vanilla's own idiom
 * (see {@code TutorialLeashAssignmentAI:56-57}): {@code ai.doNotAttack(mirror, days)} paired with
 * {@code getTacticalModule().setTarget(null)}, because {@code isAllowedToEngage} is only re-checked for
 * a held target on the next frame (:179-181).
 *
 * <h2>The one load-bearing protection (unchanged)</h2>
 * {@code mirror.getBattle() != null} &rarr; {@code battle.leave(mirror, false)} is a
 * <b>recovery path, not an assertion</b>. The battle <em>pull-in</em> path bypasses
 * {@code canBeEngaged()} entirely: {@code FleetInteractionDialogPluginImpl.pullInNearbyFleets} runs
 * whenever the host opens any vanilla fleet dialog, honours only
 * {@link MemFlags#FLEET_IGNORES_OTHER_FLEETS}, and grants player-faction fleets (the mirror) a 700 su
 * join radius. The mirror carries that flag, but the eject stays because pull-in is reachable in
 * ordinary host play and a silently autoresolved mirror corrupts a fleet whose owner was never in a
 * battle. It runs every frame; everything else runs on {@link #SCAN_INTERVAL_MILLIS}.
 *
 * <h2>Pause: the world stops, so the handoff stops (2026-09-06 smoke)</h2>
 * A paused {@code CampaignEngine} still advances every {@code EveryFrameScript} with {@code amount=0},
 * so the pump — and this watcher with it — keeps running while the shared world is frozen. Every
 * timing rule here is wall-clock ({@link #SCAN_INTERVAL_MILLIS}, {@link #ENGAGE_COOLDOWN_MILLIS},
 * {@link #HANDOFF_GRACE_MILLIS}, {@link #PENDING_GRACE_TTL_MILLIS}), so a pause used to keep burning
 * them: the guest pressed pause next to a hostile, fifteen seconds of a cooldown or a handoff grace
 * lapsed against a frozen geometry, and {@code ENGAGE_GUEST} went out at a player whose world was not
 * running. The engine's own rule is the opposite — nothing engages a paused player, because the AI
 * that would decide to is not being advanced — and the coop layer has to give the same guarantee.
 *
 * <p>{@link #tick} therefore reads {@code sector.isPaused()} and does two things with it. It holds the
 * scan (the battle eject above it is unaffected; that recovery is per-frame for a reason), and it
 * <em>freezes</em> the watcher's clock for the duration, so the cooldowns, the handoff grace and the
 * queued post-defeat window measure running time only. The pause is a <b>defer, not a drop</b>: the
 * chaser is still adjacent when the world resumes, so the next scan hands it off on exactly the terms
 * it would have had. Freezing rather than merely gating is what keeps a two-minute pause from
 * silently expiring the {@link #PENDING_GRACE_TTL_MILLIS} window a fleet the guest just beat depends
 * on.
 *
 * <p>The host's clock is the right thing to read because the pause is shared and host-authoritative:
 * {@code CoopSharedPauseCoordinator.effectivePaused()} ORs the guest's key and screen intents into it
 * and {@code syncHostSharedPause} applies that to this sector, so "the guest is paused" is visible
 * here as "our own clock is stopped". The one gap it cannot close is the ~1 RTT between the guest's
 * key press and the intent landing; that half is closed guest-side, where {@code CoopBattleBridge}
 * parks an inbound handoff while its own engine is paused.
 *
 * <h2>Customs: a synthesized inspection chase</h2>
 * A patrol that detects a transponder-off guest mirror now closes on it and pushes
 * {@code DIALOG_BEGIN} on contact; the guest resolves the stop locally against its own cargo
 * ({@link CoopCustomsDialogStaging}).
 *
 * <p><b>Why this has to be synthesized (added 2026-08-19 after the 14b smoke).</b> Vanilla's
 * inspection pursuit is player-only, in three separate places: {@code StrategicModule}'s
 * {@code ORBIT_PASSIVE}/{@code FOLLOW} clause allows an engage only when the target
 * <em>is the player fleet</em> and the chaser is {@code $isPatrol} (:617-625); the whole
 * transponder-suspicion block in {@code TacticalModule.advance} sits behind
 * {@code campaignFleet2.isPlayerFleet()} (:282-314) and is what sets {@code $cfai_makeAggressive}
 * and {@code $sawPlayerTransponderOff}; and {@code Misc.isPlayerOrCombinedPlayerPrimary} is false for
 * a mirror. No native patrol will ever hunt it. The first 14b build only hailed inside a flat 600 su,
 * which the smoke session reported as patrols ignoring a dark guest until it nearly collided with them.
 *
 * <p>The start gate is detection and nothing else — from the moment
 * {@code mirror.getVisibilityLevelTo(patrol) != NONE} the patrol closes, so it chases from wherever it
 * spotted the guest, and going dark or outrunning it works. Every exit (patience spent, contact lost,
 * transponder back on, the stop fired, turn to hostility) runs through the one method that removes the
 * assignment and stamps the cooldown, so the chase cannot outlive its reason.
 *
 * <p>The trigger logic is a pure function ({@link #decide}) over a {@link FleetView}, so every gate is
 * unit-tested without an engine, in the same shape as {@code CoopGuestRouteMaterializer.RouteView}.
 */
public final class CoopNpcThreatWatcher {

    /**
     * Slack added to the two fleets' radii to get the hand-off distance.
     *
     * <p><b>Contact, not a design number.</b> The engine measures fleet-to-fleet distance edge to edge
     * — {@code getVisibilityLevelTo} and {@code isVisibleToSensorsOf} both subtract
     * {@code this.getRadius() + other.getRadius()} ({@code BaseCampaignEntity.java:1118-1120, 1195-1197})
     * and {@code StrategicModule}'s "close enough to keep engaging" test is literally
     * {@code dist <= combinedRadius} (:519-538). So the handoff fires at
     *
     * <pre>contact = chaser.getRadius() + mirror.getRadius() + CONTACT_MARGIN_SU</pre>
     *
     * <p>The margin is one scan interval at the fastest closing speed the Phase 14 spike measured:
     * {@code 340 su/s} (a burn-17 patrol) x {@code SCAN_INTERVAL_MILLIS} (0.25 s) = 85 su, rounded up
     * to 100 for message-processing slack. That is the smallest margin that guarantees the watcher
     * cannot step over the contact band between two scans. It deliberately does <em>not</em> include a
     * "looks close enough" allowance: the user decision on 2026-08-19 is that outrunning a chaser must
     * work exactly as it does in vanilla, so the guest is dropped into the encounter at contact and not
     * before.
     *
     * <p><b>Latency-aware safety envelope.</b> The flat number is the floor, not the whole margin:
     * {@link #handoffMargin} budgets both message legs, one scan interval and processing slack. If the
     * RTT is not measured yet (or link-quality reporting fails), it assumes
     * {@link #UNKNOWN_RTT_FALLBACK_MILLIS} rather than misclassifying "unknown" as a zero-latency
     * loopback. This default is conservative but cannot guarantee safety on every WAN; once measured,
     * the actual p95 RTT takes over.
     */
    static final float CONTACT_MARGIN_SU = 100f;

    /**
     * RTT assumption until link-quality sampling has produced a p95 value. A null p95 is "unknown",
     * not proof of a local/zero-latency connection; at 340 su/s this gives a 255 su margin at 1x and
     * 510 su at the session's 2x fast-forward speed before actual RTT samples arrive.
     */
    static final int UNKNOWN_RTT_FALLBACK_MILLIS = 200;

    /**
     * Message-processing slack in the time-to-contact budget: the frames spent turning an inbound
     * {@code ENGAGE_GUEST} into a started battle on the guest (drain, dialog-free frame check,
     * autosave kick-off) on top of the two network legs and the scan quantum.
     */
    static final long PROCESSING_SLACK_MILLIS = 100L;

    /**
     * The fastest closing speed the Phase 14 spike measured (a burn-17 patrol running down a stopped
     * mirror). Used only when the engine cannot supply the pair's real closing speed, so an unreadable
     * velocity fails toward an earlier handoff rather than a missed one.
     */
    static final float SPIKE_CLOSING_SPEED_SU_PER_SEC = 340f;

    /**
     * Fallback model only: how close a hostile must be before the synthesized pursuit gives it a
     * priority target. Vanilla's own acquisition has no distance constant (it is purely sensor
     * visibility), so this exists solely to bound the work the fallback does per scan.
     */
    static final float PURSUIT_ACQUIRE_SU = 2000f;

    /**
     * How long one issued inspection-chase {@code INTERCEPT} lasts before the engine drops it, in
     * campaign days. Deliberately far shorter than the patience budget it serves (3 days) and
     * re-issued while the chase is live, so the worst case if the watcher ever loses track of a patrol
     * — it leaves the mirror's location mid-chase and is never scanned again — is half a day of
     * orphaned assignment rather than the ten-minute siege the deleted hostile-chase injection produced.
     */
    static final float CUSTOMS_PURSUIT_ASSIGNMENT_DAYS = 0.5f;

    /**
     * How many consecutive scans a patrol may fail to see the mirror before it gives up. Twelve scans
     * is 3 s at {@link #SCAN_INTERVAL_MILLIS}, which is long enough to ride out a fleet clipping the
     * edge of a nebula and short enough that going dark shakes a tail promptly.
     */
    static final int CUSTOMS_UNSEEN_SCAN_LIMIT = 12;

    /** Duration of a fallback-model priority target, in campaign days. */
    static final float PURSUIT_PRIORITY_DAYS = 2f;

    /**
     * Vanilla's pursuit patience, re-implemented for the fallback model from
     * {@code StrategicModule.java:554-588}: a chaser gives up after {@code 1.5} days, or {@code 3.0} if
     * it is a patrol, plus {@code 0.1} per point of burn level. (Vanilla also subtracts
     * {@code 1.5 x |recentlyStoppedPursuing|}, which has no public accessor; the fallback is therefore
     * slightly more persistent than vanilla, never less.)
     */
    static final float PURSUIT_BUDGET_DAYS = 1.5f;
    static final float PURSUIT_BUDGET_DAYS_PATROL = 3f;
    static final float PURSUIT_BUDGET_PER_BURN = 0.1f;

    /**
     * Per-fleet handoff cooldown, tuned to vanilla re-engagement pacing (revised 2026-08-19 from
     * 120 s after user review): vanilla grants only ~3 s of post-encounter unengageability
     * ({@code FleetEncounterContext.setNoEngaging(3f)}) and everything else is physics. 15 s covers the
     * handoff round trip (dialog-free frame, autosave, dialog) without adding un-vanilla safety. It is
     * transport-latency insurance, not the pacing mechanism — the real pacing is now vanilla's own
     * {@link #postDefeatGraceDays} do-not-attack window plus its pursuit-patience timer.
     */
    static final long ENGAGE_COOLDOWN_MILLIS = 15000L;
    /** Fallback model: a priority target lasts days of campaign time; re-asserting sooner just churns. */
    static final long PURSUIT_COOLDOWN_MILLIS = 30000L;
    /** Customs is effectively once per encounter; vanilla's own latch ({@code $tOff_didAlready}) agrees. */
    static final long CUSTOMS_COOLDOWN_MILLIS = 600000L;

    /**
     * Global suppression after any handoff, on top of the per-fleet cooldown. {@code ENGAGE_GUEST} is
     * a round trip: the guest has to reach a dialog-free frame, autosave, and start the battle before
     * its {@code BATTLE_BEGIN} comes back and {@code coopBattleActive} goes true. Without this window
     * a second, <em>different</em> hostile in the same system could be handed off inside that gap and
     * the guest would be queued into two fights.
     */
    static final long HANDOFF_GRACE_MILLIS = 15000L;

    /**
     * The engine reads behind a {@link FleetView} are not free over a busy system, and the decisions
     * they feed move on a scale of seconds. The per-frame work is the battle-eject recovery only.
     */
    static final long SCAN_INTERVAL_MILLIS = 250L;

    /** Rate limit for the (dormant) per-hostile pursuit dump. */
    static final long DIAGNOSTIC_INTERVAL_MILLIS = 5000L;

    /**
     * The largest gap between two ticks that a paused frame may credit to the pause (see the class
     * doc's pause section). Paused campaign frames arrive at frame rate, so a real pause is thousands
     * of 16 ms steps; a gap this long is not a pause, it is the campaign pump not having run at all —
     * the host in its own battle, a save, an alt-tabbed process. Crediting those would push the
     * cooldowns arbitrarily far into the future on the strength of time nobody spent paused.
     */
    static final long PAUSE_STEP_CAP_MILLIS = 1000L;

    /**
     * How long a queued post-battle do-not-attack stays queued before it is dropped. The fleet has to
     * be in the mirror's location for the next scan to reach it; if the guest jumped out first there is
     * nothing left to protect.
     */
    static final long PENDING_GRACE_TTL_MILLIS = 30000L;

    /** Vanilla's own post-encounter forget window is {@code 0.5 + random()} days (TacticalModule:176). */
    static final float POST_DEFEAT_GRACE_DAYS_BASE = 0.5f;
    static final float POST_DEFEAT_GRACE_DAYS_JITTER = 1.0f;

    /** Opt-in switch for the synthesized-pursuit fallback model. */
    public static final String SYNTHESIZED_PURSUIT_PROPERTY = "coop.pursuit.synthesized";

    private static final String PLAYER_MIRROR_TAG = CoopMirrorTags.PLAYER_MIRROR_TAG;
    private static final String NPC_MIRROR_TAG = CoopMirrorTags.NPC_MIRROR_TAG;

    /** What the watcher should do about one nearby fleet this scan. */
    public enum Action {
        NONE,
        /** Hand the fight to the guest: {@code ENGAGE_GUEST}. */
        ENGAGE_GUEST,
        /** Fallback model only: point the chaser at the mirror via {@code setPriorityTarget}. */
        STEER_PURSUIT,
        /** Start or sustain a patrol's synthesized inspection chase of the dark mirror. */
        CUSTOMS_PURSUE,
        /** Host-synthesized patrol stop: {@code DIALOG_BEGIN}. Ends the chase. */
        CUSTOMS_DIALOG,
        /** Abandon an inspection chase and stand the patrol down. */
        CUSTOMS_GIVE_UP
    }

    /**
     * Everything {@link #decide} needs about one nearby fleet, read off the engine once per scan.
     *
     * @param engagePick     the engine's own side-effect-free verdict
     *                       ({@code pickEncounterOption(null, mirror, true) == ENGAGE})
     * @param visible        {@code mirror.getVisibilityLevelTo(fleet) != NONE} — the engine's only range
     *                       gate, and the one that makes stealth work
     * @param huntingMirror  {@code getTacticalModule().getTarget() == mirror}: vanilla has decided to
     *                       hunt, with its target-selection gates applied. Useful telemetry, but not
     *                       required by the primary model once the latency-adjusted contact guard fires.
     * @param allowedToEngage {@code getStrategicModule().isAllowedToEngage(mirror)} — fallback model only
     * @param pursuitDays    {@code getTacticalModule().getPursuitDays()} — fallback model only
     * @param pursuitBudgetDays vanilla's patience for this chaser: the fallback model's give-up timer
     *                          and the inspection chase's give-up timer both read it
     * @param contactDistance the chaser's radius + the mirror's radius + {@link #handoffMargin}
     * @param customsPursuing whether this patrol is already running a synthesized inspection chase
     * @param customsPursuitDays campaign days elapsed since that chase started
     * @param customsUnseenScans consecutive scans of that chase in which the mirror was undetectable
     * @param closingSpeedSuPerSec how fast the gap between chaser and mirror is actually shrinking —
     *                             the two velocities projected on the separation vector, clamped at 0
     *                             for a pair that is not closing. {@link Float#NaN} means the engine
     *                             could not supply it (no location, no velocity, coincident fleets),
     *                             and {@link #handoffMargin} then falls back to
     *                             {@link #SPIKE_CLOSING_SPEED_SU_PER_SEC}.
     */
    public record FleetView(String coopFleetId, String fleetName, String factionId,
                            boolean hostile, boolean engagePick, boolean patrol,
                            boolean combatCapable, boolean visible, boolean huntingMirror,
                            boolean allowedToEngage, float pursuitDays, float pursuitBudgetDays,
                            float distance, float contactDistance,
                            boolean customsPursuing, float customsPursuitDays, int customsUnseenScans,
                            float closingSpeedSuPerSec) {
    }

    /** Live state of one patrol's synthesized inspection chase. Mutable; owned by the watcher. */
    private static final class CustomsPursuit {
        private final long startedAtTimestamp;
        private final CampaignFleetAPI patrol;
        private final CampaignFleetAPI mirror;
        private int unseenScans;

        private CustomsPursuit(long startedAtTimestamp, CampaignFleetAPI patrol, CampaignFleetAPI mirror) {
            this.startedAtTimestamp = startedAtTimestamp;
            this.patrol = patrol;
            this.mirror = mirror;
        }
    }

    /** One original patrol can pursue or hail only one guest at a time. Shared by the room's watchers. */
    public static final class CustomsClaims {
        private record Claim(CampaignFleetAPI mirror, long dialogUntil) {}

        private final Map<CampaignFleetAPI, Claim> claims = new IdentityHashMap<>();
        private long lastFrame = Long.MIN_VALUE;
        private long activeMillis;

        private void noteFrame(long now, boolean paused) {
            if (!paused && lastFrame != Long.MIN_VALUE) activeMillis += Math.max(0L, now - lastFrame);
            lastFrame = now;
        }

        private boolean available(CampaignFleetAPI patrol, CampaignFleetAPI mirror) {
            Claim claim = claims.get(patrol);
            return claim == null || (claim.dialogUntil() == 0L ? claim.mirror() == mirror : activeMillis >= claim.dialogUntil());
        }

        private void pursue(CampaignFleetAPI patrol, CampaignFleetAPI mirror) {
            claims.put(patrol, new Claim(mirror, 0L));
        }

        private void dispatched(CampaignFleetAPI patrol, CampaignFleetAPI mirror) {
            claims.values().removeIf(claim -> claim.dialogUntil() > 0L && activeMillis >= claim.dialogUntil());
            // Match the receiving queue's timeout, which also excludes frames paused by the room.
            claims.put(patrol, new Claim(mirror, activeMillis + CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS));
        }

        private int releasePursuit(CustomsPursuit pursuit) {
            Claim claim = claims.get(pursuit.patrol);
            if (claim != null && claim.dialogUntil() == 0L && claim.mirror() == pursuit.mirror) {
                claims.remove(pursuit.patrol);
            }
            return removeOurInterceptAssignments(pursuit.patrol, pursuit.mirror);
        }

        public void clear() {
            claims.clear();
            lastFrame = Long.MIN_VALUE;
            activeMillis = 0L;
        }
    }

    /** Cooldown state per (fleet, action). Split out so the throttle is unit-testable. */
    public static final class Cooldowns {
        private final Map<String, Long> lastFiredAtMillis = new HashMap<>();

        public boolean isReady(String key, long nowMillis, long cooldownMillis) {
            Long last = lastFiredAtMillis.get(key);
            return last == null || nowMillis - last >= cooldownMillis;
        }

        public void mark(String key, long nowMillis) {
            lastFiredAtMillis.put(key, nowMillis);
        }

        public void clear() {
            lastFiredAtMillis.clear();
        }

        public int size() {
            return lastFiredAtMillis.size();
        }
    }

    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final BooleanSupplier synthesizedPursuit;
    private final IntSupplier p95RttMillis;
    private final LongPredicate encounterHandoffStarted;
    private final CustomsClaims customsClaims;
    private final Cooldowns cooldowns = new Cooldowns();
    /** coopFleetId -> deadline for applying the post-battle do-not-attack window. */
    private final Map<String, Long> pendingPostDefeatGrace = new HashMap<>();
    /** coopFleetId -> live synthesized inspection chase of the dark guest mirror. */
    private final Map<String, CustomsPursuit> customsPursuits = new HashMap<>();
    private final Map<String, Long> lastDiagnosticAtMillis = new HashMap<>();
    /** Chasers whose latency-derived margin has already been reported once (diagnostics only). */
    private final Set<String> loggedDerivedMargin = new HashSet<>();
    private long nextScanAtMillis;
    private long lastHandoffAtMillis = Long.MIN_VALUE;
    private CommissionHandoff commissionHandoff;
    /** Wall-clock millis this watcher has spent with the shared world paused (class doc: Pause). */
    private long pausedMillisTotal;
    /** Wall clock of the previous {@link #tick}; the pause accumulator's other endpoint. */
    private long lastFrameAtMillis = Long.MIN_VALUE;
    /** Edge latch so the pause hold logs once per pause rather than once per frame. */
    private boolean pauseHoldLogged;
    private int ejectCount;
    private int graceAppliedCount;

    /** Test/initialization constructor: no link measurement, so the conservative startup RTT is used. */
    public CoopNpcThreatWatcher(CoopNetService service, CoopSessionState session) {
        this((CoopMessageTransport) service, session);
    }

    public CoopNpcThreatWatcher(CoopMessageTransport service, CoopSessionState session) {
        this(service, session, () -> 0, ignored -> false);
    }

    /**
     * @param p95RttMillis the measured 95th-percentile round trip to the guest, or {@code 0} when the
     *                     link has produced no sample yet (the pump maps a null to 0). An unknown
     *                     value uses {@link #UNKNOWN_RTT_FALLBACK_MILLIS}; it is not assumed to be
     *                     loopback.
     */
    public CoopNpcThreatWatcher(CoopNetService service, CoopSessionState session,
                                IntSupplier p95RttMillis) {
        this((CoopMessageTransport) service, session, p95RttMillis);
    }

    public CoopNpcThreatWatcher(CoopMessageTransport service, CoopSessionState session,
                                IntSupplier p95RttMillis) {
        this(service, session, p95RttMillis, ignored -> false);
    }

    /**
     * @param encounterHandoffStarted callback invoked before the handoff message is sent; it returns
     *                                true only when the host successfully asserted the shared clock hold
     */
    public CoopNpcThreatWatcher(CoopNetService service, CoopSessionState session,
                                IntSupplier p95RttMillis, LongPredicate encounterHandoffStarted) {
        this((CoopMessageTransport) service, session, p95RttMillis, encounterHandoffStarted);
    }

    public CoopNpcThreatWatcher(CoopMessageTransport service, CoopSessionState session,
                                IntSupplier p95RttMillis, LongPredicate encounterHandoffStarted) {
        this(service, session, p95RttMillis, encounterHandoffStarted, new CustomsClaims());
    }

    public CoopNpcThreatWatcher(CoopMessageTransport service, CoopSessionState session,
                                IntSupplier p95RttMillis, LongPredicate encounterHandoffStarted,
                                CustomsClaims customsClaims) {
        this.service = Objects.requireNonNull(service, "service");
        this.session = Objects.requireNonNull(session, "session");
        this.synthesizedPursuit = CoopNpcThreatWatcher::synthesizedPursuitConfigured;
        this.p95RttMillis = Objects.requireNonNull(p95RttMillis, "p95RttMillis");
        this.encounterHandoffStarted = Objects.requireNonNull(encounterHandoffStarted, "encounterHandoffStarted");
        this.customsClaims = Objects.requireNonNull(customsClaims, "customsClaims");
    }

    // ---- pure decision core ----------------------------------------------------------------------

    /**
     * The trigger predicate. {@code coopBattleActive} covers the watched player fighting or preparing
     * an encounter. The watcher checks shared-clock pauses separately before scanning the location.
     *
     * @param synthesizedPursuit true for the fallback model (the watcher decides pursuit itself);
     *                           false for the primary model (vanilla's own target is the signal)
     */
    public static Action decide(FleetView view, boolean synthesizedPursuit, boolean mirrorTransponderOn,
                                boolean coopBattleActive, boolean engageReady, boolean pursuitReady,
                                boolean customsReady) {
        if (view == null) {
            return Action.NONE;
        }
        if (!view.combatCapable() || view.distance() < 0f) {
            // A chase whose quarry or chaser has become unreadable still has to be cleaned up.
            return view.customsPursuing() ? Action.CUSTOMS_GIVE_UP : Action.NONE;
        }
        // An inspection chase in flight outranks everything, including a turn to hostility: it owns an
        // assignment on the patrol, so its exit has to run before any other branch can claim the fleet.
        if (view.customsPursuing()) {
            return decideCustomsPursuit(view, mirrorTransponderOn, coopBattleActive);
        }
        if (view.hostile()) {
            return decideHostile(view, synthesizedPursuit, coopBattleActive, engageReady, pursuitReady);
        }
        return decideCustomsStart(view, mirrorTransponderOn, coopBattleActive, customsReady);
    }

    /**
     * Should this patrol start hunting the dark mirror? The gate is detection and nothing else: from
     * the moment a patrol can see a transponder-off guest it starts closing, exactly as vanilla's
     * inspection pursuit does against the real player fleet. There is deliberately no distance constant
     * here — the flat 600 su trigger this replaced was what made patrols read as "hails you only if you
     * bump into them" (in-game report, 2026-08-19).
     */
    private static Action decideCustomsStart(FleetView view, boolean mirrorTransponderOn,
                                             boolean coopBattleActive, boolean customsReady) {
        // No engagePick term here (removed 2026-08-20): engagePick is a strength-ratio read, and
        // against a weak guest fleet EVERY patrol picks engage — which starved customs entirely
        // (live: 1592 visible-contact probes, zero customs arms, patrols parked on top of a dark
        // guest). A non-hostile patrol can never actually fire the vanilla engage path, and decide()
        // routes genuinely hostile fleets away before this branch, so the term defended nothing.
        // The start gate is detection and nothing else, as the class doc always said.
        if (coopBattleActive || mirrorTransponderOn || !view.patrol()
                || !view.visible() || !customsReady) {
            return Action.NONE;
        }
        // Already on top of the guest: skip straight to the stop rather than issuing a chase to a
        // destination the patrol is standing on.
        return view.distance() <= view.contactDistance() ? Action.CUSTOMS_DIALOG : Action.CUSTOMS_PURSUE;
    }

    /**
     * Every exit from an inspection chase. Vanilla's patrols stand down when the suspicion goes away
     * (transponder back on), when they lose the contact, and when their patience runs out; the budget
     * is vanilla's own — 3 days for a {@code $isPatrol} fleet plus 0.1 per burn level
     * ({@code StrategicModule.java:554-588}), already computed into {@code pursuitBudgetDays}.
     */
    private static Action decideCustomsPursuit(FleetView view, boolean mirrorTransponderOn,
                                               boolean coopBattleActive) {
        // engagePick removed here too (2026-08-20, same defect as decideCustomsStart): a mid-chase
        // strength-ratio flip would have aborted the pursuit for no reason. A patrol that turns
        // genuinely hostile mid-chase still gives up via the hostile() term and is picked up by the
        // hostile branch on the next scan.
        if (coopBattleActive || mirrorTransponderOn || view.hostile() || !view.patrol()
                || view.customsPursuitDays() > view.pursuitBudgetDays()
                || view.customsUnseenScans() > CUSTOMS_UNSEEN_SCAN_LIMIT) {
            return Action.CUSTOMS_GIVE_UP;
        }
        if (view.distance() <= view.contactDistance()) {
            return Action.CUSTOMS_DIALOG;
        }
        return Action.CUSTOMS_PURSUE;
    }

    /**
     * Why an inspection chase gave up, for the log line the smoke test greps. Pure, so the reason a
     * test asserts on is the reason the log prints.
     */
    public static String customsGiveUpReason(FleetView view, boolean mirrorTransponderOn,
                                             boolean coopBattleActive) {
        if (view == null) {
            return "gone";
        }
        if (!view.combatCapable() || view.distance() < 0f) {
            return "gone";
        }
        if (coopBattleActive) {
            return "coopBattle";
        }
        if (mirrorTransponderOn) {
            return "transponderOn";
        }
        if (view.hostile()) {
            return "turnedHostile";
        }
        if (!view.patrol()) {
            return "noLongerPatrol";
        }
        if (view.customsUnseenScans() > CUSTOMS_UNSEEN_SCAN_LIMIT) {
            return "lostContact";
        }
        if (view.customsPursuitDays() > view.pursuitBudgetDays()) {
            return "outOfPatience";
        }
        return "other";
    }

    private static Action decideHostile(FleetView view, boolean synthesizedPursuit,
                                        boolean coopBattleActive, boolean engageReady,
                                        boolean pursuitReady) {
        // The engine itself says this fleet would not take the fight (DISENGAGE / HOLD): do not
        // synthesize one it would have refused. In the primary model this also separates a genuine
        // hunt from TacticalModule's maintain-contact and evade branches, which set the same target.
        if (!view.engagePick()) {
            return Action.NONE;
        }
        if (!synthesizedPursuit) {
            // Primary model: prefer vanilla's own hunt signal, but do not require it at contact.
            // When the remote player pilots their real fleet directly into a hostile, the host-side
            // mirror can enter the collision envelope before TacticalModule updates its target to the
            // mirror. Waiting for huntingMirror in that case leaves a frame-order race: BaseLocation
            // can form/resolve an AI battle before ENGAGE_GUEST reaches the owner. The contact envelope
            // already includes the scan interval, measured closing speed, fast-forward and 2x p95 RTT;
            // at that boundary, the same vanilla pure encounter pick above is enough to hand the
            // interaction to the actual player. Farther away, an untargeted fleet is still left alone.
            return contactReached(view, coopBattleActive, engageReady) ? Action.ENGAGE_GUEST : Action.NONE;
        }
        // Fallback: re-implement vanilla's gates over the public API before steering anything.
        if (!view.visible() || !view.allowedToEngage() || view.pursuitDays() > view.pursuitBudgetDays()) {
            return Action.NONE;
        }
        if (contactReached(view, coopBattleActive, engageReady)) {
            return Action.ENGAGE_GUEST;
        }
        if (view.distance() <= PURSUIT_ACQUIRE_SU && pursuitReady) {
            return Action.STEER_PURSUIT;
        }
        return Action.NONE;
    }

    private static boolean contactReached(FleetView view, boolean coopBattleActive, boolean engageReady) {
        return !coopBattleActive && engageReady && view.distance() <= view.contactDistance();
    }

    /**
     * The handoff distance for one chaser before an RTT measurement is available: edge-to-edge contact
     * plus the conservative unknown-RTT margin. Kept as the shorthand for
     * {@link #contactDistance(float, float, float, int)}.
     */
    public static float contactDistance(float chaserRadius, float mirrorRadius) {
        return contactDistance(chaserRadius, mirrorRadius, Float.NaN, 0);
    }

    /** Edge-to-edge contact plus {@link #handoffMargin} for this pair on this link, at 1x. */
    public static float contactDistance(float chaserRadius, float mirrorRadius,
                                        float closingSpeedSuPerSec, int p95RttMillis) {
        return contactDistance(chaserRadius, mirrorRadius, closingSpeedSuPerSec, p95RttMillis, 1f);
    }

    /** Edge-to-edge contact plus {@link #handoffMargin} at the campaign's current speed. */
    public static float contactDistance(float chaserRadius, float mirrorRadius,
                                        float closingSpeedSuPerSec, int p95RttMillis,
                                        float campaignSpeedMult) {
        return Math.max(0f, chaserRadius) + Math.max(0f, mirrorRadius)
                + handoffMargin(closingSpeedSuPerSec, p95RttMillis, campaignSpeedMult);
    }

    /**
     * Phase 20 M6: the handoff margin re-derived in time-to-contact terms.
     *
     * <pre>margin = max(CONTACT_MARGIN_SU, closingSpeed x (2 x p95Rtt + SCAN_INTERVAL + SLACK) / 1000)</pre>
     *
     * <p><b>Why the budget has those three terms.</b> {@code ENGAGE_GUEST} is a round trip, and the
     * distance that matters is how far the chaser closes while it is in flight: one leg out, the
     * guest's reply leg back (hence {@code 2 x p95}, and p95 not the mean because the tail is what
     * produces the visible failure), one {@link #SCAN_INTERVAL_MILLIS} because the watcher can only
     * notice contact on a scan boundary, and {@link #PROCESSING_SLACK_MILLIS} for the frames the guest
     * spends turning the message into a started battle. Fire later than that and the two fleets are
     * already overlapping — or worse, vanilla's own battle-initiation code has pulled the mirror in —
     * by the time the guest's battle exists.
     *
     * <p><b>Unknown RTT is not zero RTT.</b> The link API reports null until enough telemetry arrives,
     * and the caller maps that to 0; it does not know that a peer is loopback. The prior flat fallback
     * left a race window during the first seconds of a WAN session. We now budget
     * {@link #UNKNOWN_RTT_FALLBACK_MILLIS} until a measured p95 is available. This intentionally opens
     * the dialog earlier during startup; after a sample arrives, the measured p95 controls the margin.
     *
     * @param closingSpeedSuPerSec the pair's real closing speed, or {@link Float#NaN} when the engine
     *                             could not supply it (then {@link #SPIKE_CLOSING_SPEED_SU_PER_SEC}).
     *                             A receding or stationary pair clamps to 0 and keeps the floor.
     * @param p95RttMillis         measured p95 RTT; {@code <= 0} means "not measured".
     */
    public static float handoffMargin(float closingSpeedSuPerSec, int p95RttMillis) {
        return handoffMargin(closingSpeedSuPerSec, p95RttMillis, 1f);
    }

    /**
     * The margin at a campaign speed other than 1x.
     *
     * <p><b>Why a multiplier is needed at all.</b> Every term of the budget is wall-clock (RTT, the
     * wall-throttled scan interval, processing slack) while the closing speed is su per <em>campaign</em>
     * second, and the two are only the same thing at 1x. Under shared fast-forward
     * {@code CampaignState.advance} runs {@code campaignSpeedupMult} engine advances per wall frame,
     * so the chaser really covers {@code mult x} the computed distance inside the same budget and an
     * unscaled margin fires the handoff after contact — the exact failure the Phase 20 M6 derivation
     * exists to prevent. The multiplier is clamped at 1 so this can only ever widen the band, never
     * narrow it (the audit's rule); an unknown p95 uses the conservative startup RTT assumption.
     *
     * @param campaignSpeedMult campaign seconds per wall second right now — see
     *                          {@link #campaignSpeedMult(SectorAPI)}.
     */
    public static float handoffMargin(float closingSpeedSuPerSec, int p95RttMillis,
                                      float campaignSpeedMult) {
        int effectiveP95 = p95RttMillis <= 0 ? UNKNOWN_RTT_FALLBACK_MILLIS : p95RttMillis;
        float closing = Float.isNaN(closingSpeedSuPerSec)
                ? SPIKE_CLOSING_SPEED_SU_PER_SEC
                : Math.max(0f, closingSpeedSuPerSec);
        float mult = Float.isNaN(campaignSpeedMult) ? 1f : Math.max(1f, campaignSpeedMult);
        long budgetMillis = 2L * effectiveP95 + SCAN_INTERVAL_MILLIS + PROCESSING_SLACK_MILLIS;
        return Math.max(CONTACT_MARGIN_SU, closing * mult * budgetMillis / 1000f);
    }

    /**
     * How many campaign seconds this client is running per wall second, read off vanilla's public
     * fast-forward getter ({@code CampaignUIAPI.isFastForward()}, the same lever
     * {@code CoopTimeLock.capture()} uses). A session forces {@code campaignSpeedupMult} to
     * {@link CoopFastForwardLock#SESSION_MULT}, so fast-forward means exactly that multiple.
     *
     * <p>Only an affirmative "yes, fast-forwarding" widens the band; a UI that is absent or will not
     * answer reads as 1x, which is Phase 14's geometry unchanged.
     */
    static float campaignSpeedMult(SectorAPI sector) {
        try {
            CampaignUIAPI ui = sector == null ? null : sector.getCampaignUI();
            return ui != null && ui.isFastForward() ? CoopFastForwardLock.SESSION_MULT : 1f;
        } catch (RuntimeException | LinkageError ex) {
            return 1f;
        }
    }

    /** Vanilla's pursuit patience for one chaser ({@code StrategicModule.java:554-588}). */
    public static float pursuitBudgetDays(boolean patrol, float burnLevel) {
        float base = patrol ? PURSUIT_BUDGET_DAYS_PATROL : PURSUIT_BUDGET_DAYS;
        return base + Math.max(0f, burnLevel) * PURSUIT_BUDGET_PER_BURN;
    }

    /**
     * The post-defeat do-not-attack window, in campaign days. Vanilla uses
     * {@code 0.5f + 1.0f * Math.random()}; the jitter here is derived from the fleet id instead so the
     * host's world stays a pure function of its inputs (the coop RNG rules only bind seeded generation,
     * but a free {@code Math.random()} in a replicated simulation is a habit worth not forming).
     */
    public static float postDefeatGraceDays(String coopFleetId) {
        int hash = coopFleetId == null ? 0 : coopFleetId.hashCode();
        float fraction = (hash & 0xFF) / 255f;
        return POST_DEFEAT_GRACE_DAYS_BASE + POST_DEFEAT_GRACE_DAYS_JITTER * fraction;
    }

    /** Cooldown key so the same fleet's engage/pursuit/customs throttles stay independent. */
    public static String cooldownKey(String coopFleetId, Action action) {
        return action.name() + ":" + (coopFleetId == null ? "" : coopFleetId);
    }

    /** True when the synthesized-pursuit fallback is switched on for this client. */
    public static boolean synthesizedPursuitConfigured() {
        if (Boolean.getBoolean(SYNTHESIZED_PURSUIT_PROPERTY)) {
            return true;
        }
        try {
            SectorAPI sector = Global.getSector();
            MemoryAPI memory = sector == null ? null : sector.getMemoryWithoutUpdate();
            return memory != null && memory.getBoolean("$coopSynthesizedPursuit");
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    // ---- engine driving --------------------------------------------------------------------------

    /** Session (re)start: forget every throttle so a fresh session behaves like a fresh world. */
    public void reset() {
        cooldowns.clear();
        pendingPostDefeatGrace.clear();
        clearCustomsPursuits();
        lastDiagnosticAtMillis.clear();
        loggedDerivedMargin.clear();
        nextScanAtMillis = 0L;
        lastHandoffAtMillis = Long.MIN_VALUE;
        commissionHandoff = null;
        // The freeze is session state like everything else above: a resumed session's deadlines are
        // all cleared here, so carrying the offset that produced them would only skew the next one.
        pausedMillisTotal = 0L;
        lastFrameAtMillis = Long.MIN_VALUE;
        pauseHoldLogged = false;
        ejectCount = 0;
        graceAppliedCount = 0;
    }

    public int ejectCount() {
        return ejectCount;
    }

    /** How many post-battle do-not-attack windows have actually been stamped onto a chaser. */
    public int graceAppliedCount() {
        return graceAppliedCount;
    }

    /**
     * Battle end for one host fleet: restart its {@code ENGAGE_GUEST} cooldown and queue vanilla's
     * post-encounter forget window against the guest mirror.
     *
     * <p>The cooldown restart is Phase 15's fix and is unchanged: {@link #ENGAGE_COOLDOWN_MILLIS} stays
     * 15 s, but it is stamped at battle <em>end</em> rather than at handoff, so a fight longer than the
     * cooldown does not leave the fleet re-armed the instant the guest comes back — before the
     * reconciliation that would tell the watcher the fleet is now a wreck has landed.
     *
     * <p>Phase 14b adds the real fix for the 27-second rematch. Fifteen seconds of transport insurance
     * is not a gameplay pacing rule; vanilla's is {@code getDoNotAttack()}, which
     * {@code StrategicModule.isAllowedToEngage} consults first and unconditionally, for any target
     * (:500-502) — unlike the {@code $cfai_*} ignore flags, which an assignment aimed at the target
     * silently cancels (:510-512), and unlike {@code $cfai_recentlyDefeatedByPlayer}, which
     * {@code TacticalModule} only reads for the real player fleet (:282, :321-323). Applying it needs
     * the sector, so it is queued here and stamped by the next {@link #tick} — a frame later at most.
     *
     * <p>Called for both directions: the host's own battles (via the reconciler) and the guest's (via
     * the {@code BATTLE_END} the bridge receives, which carries the battle's {@code coopFleetId}s).
     */
    public void noteBattleConcluded(String coopFleetId, long nowMillis) {
        if (coopFleetId == null || coopFleetId.isEmpty()) {
            return;
        }
        // Both deadlines are stored in the pause-frozen clock (class doc: Pause), so a battle that
        // ends into a paused world still gets its full cooldown and its full window to be applied.
        long now = activeMillis(nowMillis);
        cooldowns.mark(cooldownKey(coopFleetId, Action.ENGAGE_GUEST), now);
        pendingPostDefeatGrace.put(coopFleetId, now + PENDING_GRACE_TTL_MILLIS);
        CoopLog.debug(CoopNpcThreatWatcher.class, "Coop restarted the ENGAGE_GUEST cooldown and queued a"
                + " post-defeat do-not-attack window at battle end coopFleetId=" + coopFleetId);
    }

    /** True when this fleet may be handed off again (test seam for {@link #noteBattleConcluded}). */
    public boolean isEngageReady(String coopFleetId, long nowMillis) {
        return cooldowns.isReady(cooldownKey(coopFleetId, Action.ENGAGE_GUEST), activeMillis(nowMillis),
                ENGAGE_COOLDOWN_MILLIS);
    }

    /** Fleet ids still waiting for their post-battle do-not-attack window (test seam). */
    public boolean isPostDefeatGracePending(String coopFleetId) {
        return pendingPostDefeatGrace.containsKey(coopFleetId);
    }

    /** True while this patrol is running a synthesized inspection chase (test seam). */
    public boolean isCustomsPursuing(String coopFleetId) {
        return customsPursuits.containsKey(coopFleetId);
    }

    /** How many patrols are currently chasing the dark guest mirror (test seam). */
    public int customsPursuitCount() {
        return customsPursuits.size();
    }

    /** Host-only, once per pump frame while the session is streaming. Never throws. */
    private String watchedPlayerId="";
    public void scopePlayer(String id){watchedPlayerId=id==null?"":id;}
    private boolean sendToWatchedPlayer(CoopMessages.Message message){
        String id=watchedPlayerId.isBlank()?session.remotePlayerId():watchedPlayerId;
        if(!watchedPlayerId.isBlank()||service.peerCapacity()>1){
            return id!=null&&!id.isBlank() && service.sendToPeerIfConnected(id,message);
        }
        service.send(message);
        return true;
    }
    public void tick(SectorAPI sector, long nowMillis, boolean coopBattleActive) {
        if (sector == null) {
            return;
        }
        try {
            boolean paused = worldPaused(sector);
            customsClaims.noteFrame(nowMillis, paused);
            long now = noteFrame(nowMillis, paused);
            // O(1) handle rather than a sector-wide scan (see CoopGuestMirrorHandle). This used to be
            // the first statement of every frame — a full location+fleet walk, above the scan throttle
            // below, with no early exit on a host whose guest had not connected yet. It stays above the
            // throttle because the battle eject under it is load-bearing per frame; it is just free now.
            CampaignFleetAPI mirror = watchedPlayerId.isBlank()?CoopGuestMirrorHandle.current():CoopGuestMirrorHandle.current(watchedPlayerId);
            if (mirror == null) {
                clearCustomsPursuits();
                return;
            }
            ejectFromBattleIfNeeded(mirror);
            if (paused) {
                // Nothing engages a paused player. The eject above still runs (it is a recovery, not a
                // decision), the clock is frozen by noteFrame, and the scan resumes where it left off.
                logPauseHoldEdge(true);
                return;
            }
            logPauseHoldEdge(false);
            if (now < nextScanAtMillis) {
                return;
            }
            nextScanAtMillis = now + SCAN_INTERVAL_MILLIS;
            expirePendingGrace(now);
            scan(sector, mirror, now, coopBattleActive);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop NPC threat watcher pass failed", ex);
        }
    }

    private void clearCustomsPursuits() {
        customsPursuits.values().forEach(customsClaims::releasePursuit);
        customsPursuits.clear();
    }

    /**
     * Is the shared world stopped this frame? An unreadable clock counts as paused: the failure mode
     * of guessing "running" is an unasked-for battle on the guest, and the failure mode of guessing
     * "paused" is a handoff one scan late.
     */
    private static boolean worldPaused(SectorAPI sector) {
        try {
            return sector.isPaused();
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    /**
     * Advances the pause accumulator and returns the watcher's own clock: wall clock minus every
     * millisecond the shared world has spent paused. Every deadline this class stores — the scan
     * throttle, the per-fleet cooldowns, the handoff grace, the queued post-defeat window — is in
     * that clock, so a pause defers them instead of expiring them (class doc: Pause).
     *
     * <p>Package private as the test seam: it is the whole of the freeze, and it needs no engine.
     */
    long noteFrame(long nowMillis, boolean worldPaused) {
        long previous = lastFrameAtMillis;
        lastFrameAtMillis = nowMillis;
        if (worldPaused && previous != Long.MIN_VALUE) {
            long delta = nowMillis - previous;
            if (delta > 0L) {
                pausedMillisTotal += Math.min(delta, PAUSE_STEP_CAP_MILLIS);
            }
        }
        return activeMillis(nowMillis);
    }

    /** A wall-clock stamp from outside this class, translated into the pause-frozen clock. */
    private long activeMillis(long wallMillis) {
        return wallMillis - pausedMillisTotal;
    }

    /**
     * The inverse, for the one thing that must stay on wall clock: the {@code sentAtMillis} stamped
     * on an outbound message, which is a transport fact and not one of this class's deadlines.
     */
    private long wallMillis(long activeMillis) {
        return activeMillis + pausedMillisTotal;
    }

    /** How long the shared world has been paused under this watcher, in millis (test seam). */
    long pausedMillisTotal() {
        return pausedMillisTotal;
    }

    private void logPauseHoldEdge(boolean held) {
        if (held == pauseHoldLogged) {
            return;
        }
        pauseHoldLogged = held;
        CoopLog.info(CoopNpcThreatWatcher.class, held
                ? "Coop threat watcher HELD: the shared world is paused; no ENGAGE_GUEST or customs"
                        + " stop goes out and every cooldown is frozen until it runs again"
                : "Coop threat watcher RESUMED after " + pausedMillisTotal
                        + " ms of shared pause; any threat still at contact is handed off now");
    }

    /**
     * Load-bearing recovery, every frame. The dialog pull-in path can drag the mirror into a real
     * host battle without ever consulting {@code canBeEngaged()}; leaving it there means silent
     * autoresolve rounds against a fleet whose owner is not in a battle.
     *
     * <p><b>Unless the owner invited it (Phase 33).</b> A mirror whose
     * {@link CoopMirrorTags#ALLY_ALLOWED_FLAG} is set is in that battle because its owner turned
     * {@code coop_ally} on, and the losses are the point; ejecting it would undo the feature every
     * frame. The flag is written from the owner's snapshot by
     * {@code CoopFleetMirror.applyPlayerMirrorPosture}, so it can only be true while the owner's
     * consent is live. Everything else — an NPC mirror, a partner mirror whose owner said no —
     * still gets the eject and its WARN.
     */
    void ejectFromBattleIfNeeded(CampaignFleetAPI mirror) {
        if (allyAllowed(mirror)) {
            return;
        }
        BattleAPI battle;
        try {
            battle = mirror.getBattle();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (battle == null) {
            return;
        }
        ejectCount++;
        try {
            battle.leave(mirror, false);
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop EJECTED the guest mirror from a battle it was"
                    + " pulled into (eject #" + ejectCount + ", stillInBattle="
                    + (safeBattle(mirror) != null) + "). This is the pull-in path"
                    + " (FleetInteractionDialogPluginImpl.pullInNearbyFleets), not a shield failure.");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop FAILED to eject the guest mirror from a battle"
                    + " — autoresolve may damage a fleet whose owner is not fighting", ex);
        }
    }

    /**
     * Whether this fleet's owner has consented to it fighting as an AI ally (Phase 33). Read off
     * fleet memory rather than asked of {@code CoopFleetMirror}, because this class holds a
     * {@code CampaignFleetAPI} and nothing else; an absent flag — every NPC mirror, and a partner
     * mirror with the toggle off — is false, which is exactly the pre-0.1.4 behaviour.
     */
    static boolean allyAllowed(CampaignFleetAPI mirror) {
        if (mirror == null) {
            return false;
        }
        try {
            MemoryAPI memory = mirror.getMemoryWithoutUpdate();
            return memory != null && memory.getBoolean(CoopMirrorTags.ALLY_ALLOWED_FLAG);
        } catch (RuntimeException | LinkageError ignored) {
            // A mirror that cannot answer for its memory has not consented to anything: eject.
            return false;
        }
    }

    private void expirePendingGrace(long nowMillis) {
        Iterator<Map.Entry<String, Long>> it = pendingPostDefeatGrace.entrySet().iterator();
        while (it.hasNext()) {
            if (nowMillis >= it.next().getValue()) {
                it.remove();
            }
        }
    }

    private void scan(SectorAPI sector, CampaignFleetAPI mirror, long nowMillis, boolean coopBattleActive) {
        LocationAPI location = mirror.getContainingLocation();
        if (location == null) {
            return;
        }
        boolean synthesized = synthesizedPursuitEnabled();
        boolean transponderOn = transponderOn(mirror);
        boolean diagnostics = CoopDebug.diagnosticsEnabled();
        int p95Rtt = readP95RttMillis();
        // Read once per scan: the handoff band has to cover the distance the chaser really closes
        // during the round trip, and fast-forward doubles that for the same wall-clock budget.
        float speedMult = campaignSpeedMult(sector);
        // The handoff round trip has not closed yet: treat it as "a coop battle is starting".
        // The never-fired sentinel must be checked explicitly: nowMillis - Long.MIN_VALUE overflows
        // negative, which read as "inside the grace window" forever and muzzled every ENGAGE_GUEST
        // and DIALOG_BEGIN this class exists to send (found in-game 2026-08-19).
        boolean handedOff = lastHandoffAtMillis != Long.MIN_VALUE
                && nowMillis - lastHandoffAtMillis < HANDOFF_GRACE_MILLIS;
        // Always mutable: the Set.of() "optimization" this used to have made the unconditional
        // add() below throw UnsupportedOperationException on the first fleet of every scan whenever
        // no chase was live — which is every scan from session start, killing the whole watcher
        // (found in-game 2026-08-19: every fleet ignored the guest).
        Set<String> seenThisScan = new HashSet<>();
        var bridge = CoopBattleBridge.active();
        String threatenedPlayer = watchedPlayerId.isBlank() ? session.remotePlayerId() : watchedPlayerId;
        String employer = threatenedPlayer == null || sector.getPersistentData() == null ? ""
                : coop.career.PersonalCommissions.forPlayer(sector,threatenedPlayer);
        var commission = employer.isBlank() ? null : sector.getFaction(employer);
        for (CampaignFleetAPI fleet : fleetsIn(location)) {
            if (bridge != null && bridge.holdsEncounterTarget(fleet)) continue;
            if (fleet == null || fleet == mirror || isMirror(fleet) || isPlayerFleet(sector, fleet)) {
                continue;
            }
            if (!CoopKallichorePatrol.canFollow(fleet, mirror)) continue;
            String coopFleetId = safeId(fleet);
            if (com.fs.starfarer.api.impl.campaign.ids.Factions.LUDDIC_PATH.equals(factionOf(fleet))
                    && coop.career.CrisisPatherTithe.protectedFrom(sector,threatenedPlayer,coopFleetId)) continue;
            seenThisScan.add(coopFleetId);
            boolean visible = canSee(fleet, mirror);
            CustomsPursuit pursuit = trackCustomsVisibility(coopFleetId, fleet, mirror, visible);
            var decision = decisionForGuest(fleet,mirror,commission);
            FleetView view = viewOf(fleet, mirror, coopFleetId, decision, visible, pursuit,
                    elapsedDaysSince(pursuit), p95Rtt, speedMult);
            applyPendingGraceIfQueued(fleet, mirror, view);
            boolean battleBusy = coopBattleActive || handedOff;
            if (diagnostics) {
                dumpPursuitState(view, synthesized, nowMillis);
                logDerivedMarginOnce(view, p95Rtt, speedMult);
            }
            var inspectionMarket = coop.career.GuestMercenaryPatrolReport.inspectionMarket(
                    fleet, mirror, threatenedPlayer, transponderOn, pursuit != null);
            boolean clearedTransponder = transponderOn && inspectionMarket == null;
            Action action = decide(view, synthesized, clearedTransponder, battleBusy,
                    cooldowns.isReady(cooldownKey(view.coopFleetId(), Action.ENGAGE_GUEST),
                            nowMillis, ENGAGE_COOLDOWN_MILLIS),
                    cooldowns.isReady(cooldownKey(view.coopFleetId(), Action.STEER_PURSUIT),
                            nowMillis, PURSUIT_COOLDOWN_MILLIS),
                    cooldowns.isReady(cooldownKey(view.coopFleetId(), Action.CUSTOMS_DIALOG),
                            nowMillis, CUSTOMS_COOLDOWN_MILLIS));
            if ((action == Action.ENGAGE_GUEST || action == Action.CUSTOMS_PURSUE || action == Action.CUSTOMS_DIALOG)
                    && coop.career.NativeZigguratPatrolChoice.awaitingHail(fleet, mirror)) continue;
            if ((action == Action.CUSTOMS_PURSUE || action == Action.CUSTOMS_DIALOG)
                    && !customsClaims.available(fleet, mirror)) continue;
            switch (action) {
                case ENGAGE_GUEST -> {
                    fireEngageGuest(view, nowMillis, decision.commissionWar());
                    handedOff = true;
                }
                case STEER_PURSUIT -> steerPursuit(fleet, mirror, view, nowMillis);
                case CUSTOMS_PURSUE -> pursueForInspection(fleet, mirror, view);
                case CUSTOMS_DIALOG -> {
                    var kind = inspectionMarket == null ? CoopMessages.DialogKind.CUSTOMS : CoopMessages.DialogKind.INSPECTION;
                    if (fireCustomsDialog(view, nowMillis, kind)) {
                        if (inspectionMarket != null)
                            coop.career.GuestMercenaryPatrolReport.noteInspection(inspectionMarket, threatenedPlayer,
                                    20f + java.util.concurrent.ThreadLocalRandom.current().nextFloat() * 10f);
                        endCustomsPursuit(fleet, mirror, view, nowMillis, "caught");
                        customsClaims.dispatched(fleet, mirror);
                        lastHandoffAtMillis = nowMillis;
                        handedOff = true;
                    }
                }
                case CUSTOMS_GIVE_UP -> endCustomsPursuit(fleet, mirror, view, nowMillis,
                        customsGiveUpReason(view, clearedTransponder, battleBusy));
                case NONE -> {
                    // nothing to synthesize for this fleet this scan
                }
            }
        }
        forgetUnscannedCustomsPursuits(seenThisScan);
    }

    /**
     * Advances (or seeds) the lost-contact counter for a live inspection chase. Runs before
     * {@link #decide} so the count the decision reads is this scan's, not the previous one's.
     */
    private CustomsPursuit trackCustomsVisibility(String coopFleetId, CampaignFleetAPI patrol,
                                                 CampaignFleetAPI mirror, boolean visible) {
        CustomsPursuit pursuit = customsPursuits.get(coopFleetId);
        if (pursuit == null) {
            return null;
        }
        if (pursuit.patrol != patrol || pursuit.mirror != mirror) {
            customsPursuits.remove(coopFleetId);
            customsClaims.releasePursuit(pursuit);
            return null;
        }
        if (visible) {
            pursuit.unseenScans = 0;
        } else {
            pursuit.unseenScans++;
        }
        return pursuit;
    }

    /**
     * Drops chase state for a patrol that was not in the mirror's location this scan — it jumped out,
     * despawned, or the guest left. Use the original handles to clear the patrol's abandoned order.
     */
    private void forgetUnscannedCustomsPursuits(Set<String> seenThisScan) {
        if (customsPursuits.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<String, CustomsPursuit>> it = customsPursuits.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            String id = entry.getKey();
            if (!seenThisScan.contains(id)) {
                customsClaims.releasePursuit(entry.getValue());
                it.remove();
                CoopLog.info(CoopNpcThreatWatcher.class, "Coop customs pursuit gaveUp reason=outOfScan"
                        + " coopFleetId=" + id);
            }
        }
    }

    private boolean synthesizedPursuitEnabled() {
        try {
            return synthesizedPursuit.getAsBoolean();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    // Package-private so the wall-clock/pause-boundary handoff contract can be regression-tested
    // without requiring a live campaign AI graph.
    void fireEngageGuest(FleetView view, long nowMillis) {
        fireEngageGuest(view,nowMillis,"");
    }

    void fireEngageGuest(FleetView view, long nowMillis, String commissionWar) {
        cooldowns.mark(cooldownKey(view.coopFleetId(), Action.ENGAGE_GUEST), nowMillis);
        lastHandoffAtMillis = nowMillis;
        boolean hostHandoffHold = false;
        try {
            // nowMillis belongs to the pause-frozen watcher clock. The pump timeout uses its raw
            // wall clock, so pass the inverse-translated stamp or a long prior pause can make the
            // new 30 s handoff hold expire on its very first frame.
            hostHandoffHold = encounterHandoffStarted.test(wallMillis(nowMillis));
        } catch (RuntimeException | LinkageError ex) {
            // A failed hold callback is a serious safety degradation, but it must not crash the
            // watcher and silently suppress the handoff message itself.
            CoopLog.warn(CoopNpcThreatWatcher.class,
                    "Could not establish the local encounter handoff hold before ENGAGE_GUEST", ex);
        }
        commissionHandoff = hostHandoffHold && !commissionWar.isBlank()
                ? new CommissionHandoff(commissionWar,view.factionId(),wallMillis(nowMillis)) : null;
        sendToWatchedPlayer(CoopMessages.engageGuest(session.sessionId(), service.nextSeq(),
                wallMillis(nowMillis), view.coopFleetId(), view.fleetName(), view.factionId(),
                hostHandoffHold,commissionWar));
        CoopLog.info(CoopNpcThreatWatcher.class, "Coop ENGAGE_GUEST sent coopFleetId=" + view.coopFleetId()
                + " fleet=" + view.fleetName() + " faction=" + view.factionId()
                + " trigger=" + (view.huntingMirror() ? "vanilla-pursuit" : "contact-guard")
                + " rttMode=" + (readP95RttMillis() <= 0 ? "fallback-"
                        + UNKNOWN_RTT_FALLBACK_MILLIS + "ms" : "measured")
                + " dist=" + String.format("%.1f", view.distance())
                + " contact=" + String.format("%.1f", view.contactDistance())
                + " vanillaHunting=" + view.huntingMirror());
    }

    private record CommissionHandoff(String employer,String enemy,long startedAt) { }

    public long expiredCommissionHandoff(SectorAPI sector) {
        var pending = commissionHandoff;
        if (pending == null || sector == null || watchedPlayerId.isBlank()) return Long.MIN_VALUE;
        var employer = sector.getFaction(pending.employer());
        var enemy = sector.getFaction(pending.enemy());
        if (employer != null && enemy != null && employer.isHostileTo(enemy)
                && pending.employer().equals(coop.career.PersonalCommissions.forPlayer(sector,watchedPlayerId))) return Long.MIN_VALUE;
        commissionHandoff = null;
        return pending.startedAt();
    }

    /**
     * Starts or sustains a patrol's inspection chase of the dark mirror.
     *
     * <h3>Why an assignment and not {@code setPriorityTarget}</h3>
     * {@code setPriorityTarget} is the right tool for a <em>hostile</em> chaser and the wrong one here,
     * and the decompile is unambiguous about why. The priority target is only promoted to
     * {@code this.target} <em>after</em> the candidate loop ({@code TacticalModule.java:461-466}); on
     * the next tactical interval that same loop walks the mirror again, and because a patrol is not
     * hostile to it the mirror falls through to the loop's tail, which reads
     * {@code if (campaignFleet2 != this.target) continue; this.setTarget(null); this.priorityTarget =
     * null;} ({@code :485-487}). A non-hostile priority target therefore erases itself within one
     * interval (0.05–0.1 days, {@code :207-209}) and no chase happens.
     *
     * <p>An {@code INTERCEPT} assignment steers through the assignment/navigation modules instead,
     * which the Phase 14 spike proved works against a mirror (closed 389 &rarr; 17 su at 151 su/s).
     * This is the same call the Phase 14b hostile path deleted, and it is safe <em>here</em> for two
     * reasons the hostile case did not have: a non-hostile patrol cannot turn the
     * {@code isAllowedToEngage} short-circuit ({@code StrategicModule.java:551-553}) into an
     * engagement licence, because no battle can form against the mirror and the stop is our own
     * synthesized {@code DIALOG_BEGIN}; and every exit path in {@link #decideCustomsPursuit} routes
     * through {@link #endCustomsPursuit}, which removes the assignment. The ten-minute siege came from
     * a chase with no exit, not from the assignment.
     *
     * <p>Idempotent: the assignment is only issued when the patrol is not already running ours.
     */
    private void pursueForInspection(CampaignFleetAPI patrol, CampaignFleetAPI mirror, FleetView view) {
        boolean starting = !customsPursuits.containsKey(view.coopFleetId());
        if (starting) {
            customsPursuits.put(view.coopFleetId(), new CustomsPursuit(clockTimestamp(), patrol, mirror));
            customsClaims.pursue(patrol, mirror);
            CoopLog.info(CoopNpcThreatWatcher.class, "Coop customs pursuit starting coopFleetId="
                    + view.coopFleetId() + " fleet=" + view.fleetName() + " (" + view.factionId() + ")"
                    + " dist=" + String.format("%.1f", view.distance())
                    + " patienceDays=" + String.format("%.1f", view.pursuitBudgetDays()));
        }
        if (hasOurInterceptAssignment(patrol, mirror)) {
            return;
        }
        try {
            CampaignFleetAIAPI ai = patrol.getAI();
            if (ai == null) {
                return;
            }
            ai.addAssignmentAtStart(FleetAssignment.INTERCEPT, mirror,
                    CUSTOMS_PURSUIT_ASSIGNMENT_DAYS, null);
            CoopLog.info(CoopNpcThreatWatcher.class, "Coop customs pursuit chasing coopFleetId="
                    + view.coopFleetId() + " fleet=" + view.fleetName()
                    + " dist=" + String.format("%.1f", view.distance())
                    + " elapsedDays=" + String.format("%.2f", view.customsPursuitDays()));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop failed to issue an inspection chase for"
                    + " coopFleetId=" + view.coopFleetId(), ex);
        }
    }

    /**
     * Ends an inspection chase: drops the state, removes every {@code INTERCEPT} we pointed at the
     * mirror, and stamps the customs cooldown so the patrol does not immediately re-acquire. The
     * cooldown is stamped on <em>every</em> exit, the stop included, which is what keeps a patrol that
     * just hailed the guest from turning round and hailing again.
     */
    private void endCustomsPursuit(CampaignFleetAPI patrol, CampaignFleetAPI mirror, FleetView view,
                                   long nowMillis, String reason) {
        CustomsPursuit pursuit = customsPursuits.remove(view.coopFleetId());
        cooldowns.mark(cooldownKey(view.coopFleetId(), Action.CUSTOMS_DIALOG), nowMillis);
        int removed = pursuit == null ? removeOurInterceptAssignments(patrol, mirror) : customsClaims.releasePursuit(pursuit);
        if (pursuit == null && removed == 0) {
            return;
        }
        CoopLog.info(CoopNpcThreatWatcher.class, "Coop customs pursuit " + reason + " coopFleetId="
                + view.coopFleetId() + " fleet=" + view.fleetName()
                + " dist=" + String.format("%.1f", view.distance())
                + " elapsedDays=" + String.format("%.2f", view.customsPursuitDays())
                + " unseenScans=" + view.customsUnseenScans()
                + " assignmentsCleared=" + removed);
    }

    private static boolean hasOurInterceptAssignment(CampaignFleetAPI patrol, CampaignFleetAPI mirror) {
        try {
            CampaignFleetAIAPI ai = patrol.getAI();
            if (ai == null) {
                return false;
            }
            FleetAssignmentDataAPI current = ai.getCurrentAssignment();
            return current != null && current.getAssignment() == FleetAssignment.INTERCEPT
                    && current.getTarget() == mirror;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * Removes every {@code INTERCEPT} on this fleet that points at the mirror. Scans the whole queue
     * rather than only the current assignment: ours is added at the start, so a chase that gets
     * re-issued while an earlier one is still queued would otherwise leave a second copy behind and
     * the patrol would resume chasing the moment the first expired.
     */
    private static int removeOurInterceptAssignments(CampaignFleetAPI patrol, CampaignFleetAPI mirror) {
        try {
            CampaignFleetAIAPI ai = patrol.getAI();
            if (ai == null) {
                return 0;
            }
            int removed = 0;
            for (FleetAssignmentDataAPI assignment : ai.getAssignmentsCopy()) {
                if (assignment == null || assignment.getAssignment() != FleetAssignment.INTERCEPT
                        || assignment.getTarget() != mirror) {
                    continue;
                }
                ai.removeAssignment(assignment);
                removed++;
            }
            return removed;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop failed to clear an inspection chase"
                    + " assignment", ex);
            return 0;
        }
    }

    /** Campaign days a chase has been running, from the engine clock. Zero when nothing is running. */
    private static float elapsedDaysSince(CustomsPursuit pursuit) {
        if (pursuit == null) {
            return 0f;
        }
        try {
            CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
            return clock == null ? 0f : clock.getElapsedDaysSince(pursuit.startedAtTimestamp);
        } catch (RuntimeException | LinkageError ex) {
            return 0f;
        }
    }

    private static long clockTimestamp() {
        try {
            CampaignClockAPI clock = Global.getSector() == null ? null : Global.getSector().getClock();
            return clock == null ? 0L : clock.getTimestamp();
        } catch (RuntimeException | LinkageError ex) {
            return 0L;
        }
    }

    private boolean fireCustomsDialog(FleetView view, long nowMillis, CoopMessages.DialogKind kind) {
        boolean sent = sendToWatchedPlayer(CoopMessages.dialogBegin(session.sessionId(), service.nextSeq(),
                wallMillis(nowMillis), view.coopFleetId(), view.factionId(),
                kind));
        if (!sent) return false;
        CoopLog.info(CoopNpcThreatWatcher.class, "Coop DIALOG_BEGIN sent kind=" + kind
                + " coopFleetId=" + view.coopFleetId() + " fleet=" + view.fleetName()
                + " faction=" + view.factionId() + " dist=" + String.format("%.1f", view.distance()));
        return true;
    }

    /**
     * Fallback model only. {@code setPriorityTarget} overrides {@code TacticalModule}'s candidate
     * selection (:461-466) without adding an assignment, so {@code isAllowedToEngage} keeps deciding
     * every frame — unlike the injected {@code INTERCEPT} this replaces, which cancelled the ignore
     * flags and the give-up timer outright ({@code StrategicModule.java:510-512, 551-553}).
     */
    private void steerPursuit(CampaignFleetAPI chaser, CampaignFleetAPI mirror, FleetView view,
                              long nowMillis) {
        cooldowns.mark(cooldownKey(view.coopFleetId(), Action.STEER_PURSUIT), nowMillis);
        TacticalModulePlugin tactical = tacticalModule(chaser);
        if (tactical == null) {
            return;
        }
        try {
            tactical.setPriorityTarget(mirror, PURSUIT_PRIORITY_DAYS, false);
            CoopLog.info(CoopNpcThreatWatcher.class, "Coop steered synthesized pursuit onto the guest"
                    + " mirror: " + view.fleetName() + " (" + view.factionId() + ") dist="
                    + String.format("%.1f", view.distance()));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop failed to set a pursuit priority target", ex);
        }
    }

    /**
     * Stamps the queued post-battle do-not-attack window onto a chaser, vanilla's own idiom: the
     * tracker entry plus {@code setTarget(null)} to interrupt the pursuit already in progress (see
     * {@code TutorialLeashAssignmentAI:54-58}). {@code CampaignFleetAIAPI.doNotAttack} is a max-merge
     * so it never shortens an entry vanilla itself set.
     */
    private void applyPendingGraceIfQueued(CampaignFleetAPI fleet, CampaignFleetAPI mirror, FleetView view) {
        if (!pendingPostDefeatGrace.containsKey(view.coopFleetId())) {
            return;
        }
        pendingPostDefeatGrace.remove(view.coopFleetId());
        float days = postDefeatGraceDays(view.coopFleetId());
        try {
            CampaignFleetAIAPI ai = fleet.getAI();
            if (ai == null) {
                return;
            }
            ai.doNotAttack(mirror, days);
            TacticalModulePlugin tactical = tacticalModule(fleet);
            if (tactical != null && tactical.getTarget() == mirror) {
                tactical.setTarget(null);
            }
            graceAppliedCount++;
            CoopLog.info(CoopNpcThreatWatcher.class, "Coop post-defeat grace applied coopFleetId="
                    + view.coopFleetId() + " fleet=" + view.fleetName() + " days="
                    + String.format("%.2f", days));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNpcThreatWatcher.class, "Coop failed to apply the post-defeat do-not-attack"
                    + " window for coopFleetId=" + view.coopFleetId(), ex);
        }
    }

    /** Never let a link-quality read take a scan down; an unreadable link is an unmeasured link. */
    private int readP95RttMillis() {
        try {
            return Math.max(0, p95RttMillis.getAsInt());
        } catch (RuntimeException | LinkageError ex) {
            return 0;
        }
    }

    /**
     * Dormant diagnostic (CoopDebug): one line per chaser the first time latency actually widened its
     * handoff band. Once per chaser, not per scan — the point is to show which fleets the WAN margin
     * is reaching and by how much, and a per-scan version of that is a 4 Hz log flood.
     */
    private void logDerivedMarginOnce(FleetView view, int p95Rtt, float speedMult) {
        float flat = contactDistance(0f, 0f);
        float derived = handoffMargin(view.closingSpeedSuPerSec(), p95Rtt, speedMult);
        if (derived <= flat || !loggedDerivedMargin.add(view.coopFleetId())) {
            return;
        }
        CoopLog.info(CoopNpcThreatWatcher.class, "Coop handoff margin widened by latency"
                + " fleet=" + view.fleetName() + " (" + view.factionId() + ")"
                + " p95Rtt=" + p95Rtt + "ms"
                + " speedMult=" + speedMult
                + " closing=" + (Float.isNaN(view.closingSpeedSuPerSec())
                        ? "unknown(" + SPIKE_CLOSING_SPEED_SU_PER_SEC + ")"
                        : String.format("%.1f", view.closingSpeedSuPerSec()) + " su/s")
                + " margin=" + String.format("%.1f", derived) + " su (flat " + flat + ")"
                + " contact=" + String.format("%.1f", view.contactDistance()));
    }

    /**
     * Dormant diagnostic (CoopDebug). This is how a smoke test tells the primary model from the
     * fallback: {@code hunting=true} anywhere in the dump means vanilla is targeting the mirror on its
     * own and the primary model is live.
     */
    private void dumpPursuitState(FleetView view, boolean synthesized, long nowMillis) {
        Long last = lastDiagnosticAtMillis.get(view.coopFleetId());
        if (last != null && nowMillis - last < DIAGNOSTIC_INTERVAL_MILLIS) {
            return;
        }
        lastDiagnosticAtMillis.put(view.coopFleetId(), nowMillis);
        CoopLog.info(CoopNpcThreatWatcher.class, "Coop pursuit probe model="
                + (synthesized ? "synthesized" : "vanilla")
                + " fleet=" + view.fleetName() + " (" + view.factionId() + ")"
                + " hostile=" + view.hostile() + " visible=" + view.visible()
                + " engagePick=" + view.engagePick() + " hunting=" + view.huntingMirror()
                + " allowedToEngage=" + view.allowedToEngage()
                + " pursuitDays=" + String.format("%.2f", view.pursuitDays())
                + "/" + String.format("%.2f", view.pursuitBudgetDays())
                + " dist=" + String.format("%.1f", view.distance())
                + " contact=" + String.format("%.1f", view.contactDistance())
                + " patrol=" + view.patrol()
                + " customsPursuit=" + (view.customsPursuing() ? "chasing" : "idle")
                + " customsDays=" + String.format("%.2f", view.customsPursuitDays())
                + " customsUnseen=" + view.customsUnseenScans());
    }

    // ---- engine reads (all best-effort) ----------------------------------------------------------

    private static FleetView viewOf(CampaignFleetAPI fleet, CampaignFleetAPI mirror, String coopFleetId, GuestDecision decision,
                                    boolean visible, CustomsPursuit pursuit, float customsPursuitDays,
                                    int p95RttMillis, float campaignSpeedMult) {
        TacticalModulePlugin tactical = tacticalModule(fleet);
        StrategicModulePlugin strategic = strategicModule(fleet);
        boolean patrol = isPatrol(fleet);
        float closingSpeed = closingSpeed(fleet, mirror);
        return new FleetView(
                coopFleetId,
                safeName(fleet),
                factionOf(fleet),
                decision.hostile(),
                decision.engage(),
                patrol,
                isCombatCapable(fleet),
                visible,
                tactical != null && tactical.getTarget() == mirror,
                isAllowedToEngage(strategic, mirror),
                pursuitDays(tactical),
                pursuitBudgetDays(patrol, burnLevel(fleet)),
                distance(fleet, mirror),
                contactDistance(radius(fleet), radius(mirror), closingSpeed, p95RttMillis,
                        campaignSpeedMult),
                pursuit != null,
                customsPursuitDays,
                pursuit == null ? 0 : pursuit.unseenScans,
                closingSpeed);
    }

    record GuestDecision(boolean hostile, boolean engage, String commissionWar) { }

    static GuestDecision decisionForGuest(CampaignFleetAPI fleet, CampaignFleetAPI mirror,
                                          com.fs.starfarer.api.campaign.FactionAPI employer) {
        if (employer == null || fleet.getFaction() == null || mirror.getFaction() == null) return nativeDecision(fleet,mirror);
        String previous = mirror.getFaction().getId();
        String commissioned = employer.getId();
        if (previous == null || commissioned == null || previous.equals(commissioned)) return nativeDecision(fleet,mirror);
        boolean atWar = employer.isHostileTo(fleet.getFaction());
        // Only the read-only native encounter sample sees the commission. Presence and player standings stay separate.
        try {
            mirror.setFaction(commissioned);
            if (mirror.getFaction() != null && commissioned.equals(mirror.getFaction().getId())) {
                var sample = nativeDecision(fleet,mirror);
                return new GuestDecision(sample.hostile(),sample.engage(),sample.hostile() && atWar ? commissioned : "");
            }
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopNpcThreatWatcher.class,"Unable to sample the commissioned encounter",unavailable);
        } finally {
            if (mirror.getFaction() == null || !previous.equals(mirror.getFaction().getId())) mirror.setFaction(previous);
        }
        return nativeDecision(fleet,mirror);
    }

    private static GuestDecision nativeDecision(CampaignFleetAPI fleet,CampaignFleetAPI mirror) {
        return new GuestDecision(isHostileTo(fleet,mirror),picksEngage(fleet,mirror),"");
    }

    /**
     * How fast the gap between two fleets is actually shrinking, in su/s: the relative velocity
     * projected onto the unit separation vector. Positive means closing; a receding or parallel pair
     * clamps to 0, and anything the engine will not answer for comes back as {@link Float#NaN} so
     * {@link #handoffMargin} can fall back rather than silently treat "unknown" as "stationary".
     */
    static float closingSpeed(CampaignFleetAPI chaser, CampaignFleetAPI mirror) {
        try {
            Vector2f pc = chaser.getLocation();
            Vector2f pm = mirror.getLocation();
            Vector2f vc = chaser.getVelocity();
            Vector2f vm = mirror.getVelocity();
            if (pc == null || pm == null || vc == null || vm == null) {
                return Float.NaN;
            }
            // Separation points from the chaser to the mirror; the chaser closes when its relative
            // velocity has a component along it, so the sign convention is (vChaser - vMirror) . sep.
            float sx = pm.x - pc.x;
            float sy = pm.y - pc.y;
            float length = (float) Math.sqrt(sx * sx + sy * sy);
            if (!(length > 0f)) {
                // Coincident (or NaN coordinates): there is no separation direction to project onto.
                return Float.NaN;
            }
            float closing = ((vc.x - vm.x) * sx + (vc.y - vm.y) * sy) / length;
            return Float.isNaN(closing) ? Float.NaN : Math.max(0f, closing);
        } catch (RuntimeException | LinkageError ex) {
            return Float.NaN;
        }
    }

    /**
     * The engine's only range gate on pursuit ({@code TacticalModule.java:271-273}). Direction matters:
     * {@code target.getVisibilityLevelTo(observer)} answers "how well does the observer see the
     * target", so the mirror is the receiver and the chaser the argument.
     */
    private static boolean canSee(CampaignFleetAPI observer, CampaignFleetAPI mirror) {
        try {
            return mirror.getVisibilityLevelTo(observer) != SectorEntityToken.VisibilityLevel.NONE;
        } catch (RuntimeException | LinkageError ex) {
            // Unknown visibility must not manufacture a sighting: stealth fails safe toward the guest.
            return false;
        }
    }

    private static TacticalModulePlugin tacticalModule(CampaignFleetAPI fleet) {
        try {
            CampaignFleetAIAPI ai = fleet.getAI();
            return ai instanceof ModularFleetAIAPI modular ? modular.getTacticalModule() : null;
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static StrategicModulePlugin strategicModule(CampaignFleetAPI fleet) {
        try {
            CampaignFleetAIAPI ai = fleet.getAI();
            return ai instanceof ModularFleetAIAPI modular ? modular.getStrategicModule() : null;
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean isAllowedToEngage(StrategicModulePlugin strategic, CampaignFleetAPI mirror) {
        if (strategic == null) {
            return false;
        }
        try {
            return strategic.isAllowedToEngage(mirror);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static float pursuitDays(TacticalModulePlugin tactical) {
        if (tactical == null) {
            return 0f;
        }
        try {
            return tactical.getPursuitDays();
        } catch (RuntimeException | LinkageError ex) {
            return 0f;
        }
    }

    private static float burnLevel(CampaignFleetAPI fleet) {
        try {
            return fleet.getCurrBurnLevel();
        } catch (RuntimeException | LinkageError ex) {
            return 0f;
        }
    }

    private static float radius(CampaignFleetAPI fleet) {
        try {
            return fleet.getRadius();
        } catch (RuntimeException | LinkageError ex) {
            return 0f;
        }
    }

    private static boolean picksEngage(CampaignFleetAPI fleet, CampaignFleetAPI mirror) {
        try {
            CampaignFleetAIAPI ai = fleet.getAI();
            if (ai == null) {
                return false;
            }
            // pureCheck overload: the engine's real engage-or-not decision, with no side effects.
            return ai.pickEncounterOption(null, mirror, true) == CampaignFleetAIAPI.EncounterOption.ENGAGE;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isHostileTo(CampaignFleetAPI fleet, CampaignFleetAPI mirror) {
        try {
            CampaignFleetAIAPI ai = fleet.getAI();
            if (ai != null) {
                return ai.isHostileTo(mirror);
            }
            return fleet.isHostileTo(mirror);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isPatrol(CampaignFleetAPI fleet) {
        try {
            MemoryAPI memory = fleet.getMemoryWithoutUpdate();
            return memory != null && memory.getBoolean(MemFlags.MEMORY_KEY_PATROL_FLEET);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isCombatCapable(CampaignFleetAPI fleet) {
        try {
            return !fleet.isStationMode() && fleet.getFleetPoints() > 0f;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean transponderOn(CampaignFleetAPI fleet) {
        try {
            return fleet.isTransponderOn();
        } catch (RuntimeException | LinkageError ex) {
            // Unknown transponder state must not synthesize a running-dark stop.
            return true;
        }
    }

    private static List<CampaignFleetAPI> fleetsIn(LocationAPI location) {
        try {
            List<CampaignFleetAPI> fleets = location.getFleets();
            return fleets == null ? List.of() : fleets;
        } catch (RuntimeException | LinkageError ex) {
            return List.of();
        }
    }

    private static boolean isMirror(CampaignFleetAPI fleet) {
        try {
            MemoryAPI memory = fleet.getMemoryWithoutUpdate();
            return memory != null
                    && (memory.getBoolean(PLAYER_MIRROR_TAG) || memory.contains(NPC_MIRROR_TAG));
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isPlayerFleet(SectorAPI sector, CampaignFleetAPI fleet) {
        try {
            return fleet == sector.getPlayerFleet();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static BattleAPI safeBattle(CampaignFleetAPI fleet) {
        try {
            return fleet.getBattle();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static String safeId(CampaignFleetAPI fleet) {
        try {
            String id = fleet.getId();
            return id == null ? "" : id;
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    private static String safeName(CampaignFleetAPI fleet) {
        try {
            String name = fleet.getName();
            return name == null ? "" : name;
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    private static String factionOf(CampaignFleetAPI fleet) {
        try {
            return fleet.getFaction() == null || fleet.getFaction().getId() == null
                    ? "" : fleet.getFaction().getId();
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    private static float distance(CampaignFleetAPI a, CampaignFleetAPI b) {
        try {
            Vector2f pa = a.getLocation();
            Vector2f pb = b.getLocation();
            if (pa == null || pb == null) {
                return -1f;
            }
            float dx = pa.x - pb.x;
            float dy = pa.y - pb.y;
            return (float) Math.sqrt(dx * dx + dy * dy);
        } catch (RuntimeException | LinkageError ex) {
            return -1f;
        }
    }
}
