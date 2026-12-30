package coop.net;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.abilities.FractureJumpAbility;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import coop.rewards.CoopSharedRewardService;
import coop.campaign.CoopBarGenerationSuppressor;
import coop.campaign.CoopBaseAuthority;
import coop.campaign.CoopCampaignReplicator;
import coop.campaign.CoopLocalInteraction;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopBattleEntityId;
import coop.combat.CoopCombatInputCommand;
import coop.combat.CoopBattleResult;
import coop.combat.CoopBattleResultReconciler;
import coop.combat.CoopNpcThreatWatcher;
import coop.config.CoopOptionsRegistry;
import coop.fleet.CoopDiktatHullPresence;
import coop.fleet.CoopFleetMirror;
import coop.fleet.CoopFleetMirrorRegistry;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopFleetSnapshotFactory;
import coop.fleet.CoopFleetVisibilityProbe;
import coop.fleet.CoopNpcFleetMotion;
import coop.fleet.CoopNpcFleetReplicator;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSuppressor;
import coop.fleet.CoopPlayerFleetRelayCodec;
import coop.fleet.CoopRespawnNotifier;
import coop.handshake.CoopHandshakeManifest;
import coop.interaction.CoopInteractionClaim;
import coop.interaction.CoopInteractionGate;
import coop.interaction.CoopInteractionTargetCache;
import coop.interaction.CoopRejectTracker;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopSaveCheckpoint;
import coop.seed.CoopSeedSync;
import coop.seed.CoopSectorFingerprint;
import coop.session.CoopIronModeGuard;
import coop.session.CoopLobbyState;
import coop.session.CoopPlayerInfo;
import coop.session.CoopPeerReconnectGraceRegistry;
import coop.session.CoopSessionState;
import coop.time.CoopClockReconciler;
import coop.time.CoopFastForwardLock;
import coop.time.CoopSharedPauseCoordinator;
import coop.time.CoopTimeLock;
import coop.ui.CoopHudState;
import coop.util.CoopDebug;
import coop.util.CoopFrameProfiler;
import coop.util.CoopLog;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

public class CoopNetPump implements EveryFrameScript, AutoCloseable {
    private volatile boolean closed;
    private static final long PING_INTERVAL_MILLIS = 3000L;
    // Campaign fleet snapshots stream at 10 Hz over UDP (COOP_MP_DESIGN.md section 8.4). Since
    // Phase 29 M2 the rate is one of CoopCadenceTier's certified tiers rather than a fixed constant;
    // this is the tier every session starts and re-starts at.
    private static final long FLEET_SNAPSHOT_INTERVAL_MILLIS =
            CoopCadenceTier.DEFAULT.intervalMillis();
    /**
     * How long a chosen interpolation delay is held before another change is allowed. Five seconds is
     * one {@code LINK_STATUS} interval: long enough that the delay is a setting rather than a signal
     * the cursor is chasing, short enough that a link that genuinely turned jittery is accommodated
     * inside the first few seconds of it.
     */
    private static final long INTERP_DELAY_HOLD_MILLIS = 5_000L;
    /**
     * Smallest change in the interpolation delay worth applying: a quarter of the default tier's send
     * interval. The delay is sized from an estimator whose own output moves a few milliseconds either
     * way on a link that is doing nothing unusual, and every applied change moves the timeline's
     * target; a step below this is estimator noise, not a link that changed.
     */
    private static final long INTERP_DELAY_STEP_MILLIS = 25L;
    /** How often each side reports what it is receiving. */
    private static final long LINK_STATUS_INTERVAL_MILLIS = 5_000L;
    /** How often the fallback/degraded rules are evaluated. Cheap; the rules are all time thresholds. */
    private static final long LINK_EVAL_INTERVAL_MILLIS = 1_000L;
    /**
     * How long after a battle ends the discarded-sample tally is held before it is logged (S5-A): two
     * PING intervals, which is longer than it takes the answers to PINGs sent during the fight to come
     * back and be dropped.
     */
    private static final long COMBAT_SAMPLE_SETTLE_MILLIS = 2L * PING_INTERVAL_MILLIS;
    /** A peer LINK_STATUS older than this is no longer evidence about the peer's UDP path. */
    private static final long PEER_LINK_STATUS_FRESH_MILLIS = 10_000L;
    /** The guest logs its connection doctor block this long after session start even if no UDP came. */
    private static final long GUEST_DOCTOR_DEADLINE_MILLIS = 15_000L;
    /** Per-kind rate limit for the campaign-feed connection notices. */
    private static final long FEED_MIN_INTERVAL_MILLIS = 30_000L;
    private static final String FEED_FALLBACK = "fallback";
    private static final String FEED_CADENCE_DOWN = "cadenceDown";
    private static final String FEED_CADENCE_UP = "cadenceUp";
    private static final String FEED_FALLBACK_RECOVERED = "fallbackRecovered";
    private static final String FEED_DEGRADED = "degraded";
    private static final String FEED_DEGRADED_RECOVERED = "degradedRecovered";
    private static final String FEED_RECONNECT_WAIT = "reconnectWait";
    private static final String FEED_RECONNECT_ENDED = "reconnectEnded";
    /** 0.1.1: reliable one-shots that reached a socket but were never acknowledged; see endSessionAfterDrop. */
    /**
     * 0.1.1: the {@code netfault} debug outage going live, and ending.
     *
     * <p>Both kinds are suffixed with the fault's own {@code endsAtMillis} at the call site, the way
     * {@link #FEED_OPTIONS} is suffixed with the option it carries. {@link #postFeed} dedupes per
     * kind for 30 s, and a tester firing three short faults in a row would otherwise see one banner
     * and find one line in the {@code feed} verb's record — which is the exact opposite of what these
     * lines exist for.
     */
    private static final String FEED_NET_FAULT_ACTIVE = "netFaultActive";
    private static final String FEED_NET_FAULT_ENDED = "netFaultEnded";
    /**
     * How long a guest that has just sent a deterministic reject holds its socket open so the reject
     * can leave it. Two seconds is far past any local flush and still short enough that a player
     * staring at the failure dialog never notices it; the ordinary case exits in the same frame.
     */
    private static final long TERMINAL_STOP_LINGER_MILLIS = 2_000L;








    private static final String FEED_SAVE_DEFERRED = "saveDeferred";
    private static final String FEED_SAVE_CAUGHT_UP = "saveCaughtUp";
    private static final String FEED_SAVE_ABANDONED = "saveAbandoned";
    private static final String FEED_PARTNER_LEFT = "partnerLeft";
    private static final String FEED_DESYNC = "desync";
    private static final String FEED_OPTIONS = "options";
    private static final java.awt.Color FEED_WARN_COLOR = new java.awt.Color(255, 220, 120);
    private static final java.awt.Color FEED_BAD_COLOR = new java.awt.Color(255, 170, 90);
    private static final java.awt.Color FEED_GOOD_COLOR = new java.awt.Color(150, 230, 150);
    /**
     * Phase 16: how often the guest ships its save-recovery snapshot to the host. It only has to be
     * fresher than the host's save cadence, and it carries the whole cargo manifest, so it is a slow
     * timer rather than a stream.
     */
    private static final long GUEST_SNAPSHOT_INTERVAL_MILLIS = 30_000L;
    private String lastAssetSnapshot="";
    private long lastAssetSnapshotAt;
    private record GuestSnapshotSequence(String lease,long sequence) {}
    private final Map<String,GuestSnapshotSequence> assetSnapshotSequences=new HashMap<>();
    private static final String DEFAULT_PLAYER_FACTION_ID = "player";
    /**
     * Ceiling on the Phase 18 debug delay queue. Only reachable with the lever on and a peer
     * spamming claims; past it the host arbitrates immediately rather than growing without bound.
     */
    private static final int MAX_DELAYED_INTERACTION_CLAIMS = 256;
    /**
     * Synthetic claim id for the colony-management core tab (Phase 24 / the gate's blind spot). Not
     * an entity id: it is prefixed so it can never collide with one, and both players claim the same
     * one so the second player into the colony editor is refused the way a dialog race is.
     */
    static final String COLONY_MANAGEMENT_ENTITY_ID = CoopLocalInteraction.COLONY_MANAGEMENT_ID;
    /** What the banners call {@link #COLONY_MANAGEMENT_ENTITY_ID}. */
    static final String COLONY_MANAGEMENT_ENTITY_NAME = CoopLocalInteraction.COLONY_MANAGEMENT_NAME;
    private static final String HOST_PORT_FLAG = CoopOptionsRegistry.HOST_PORT;
    private static final String CONNECT_HOST_FLAG = CoopOptionsRegistry.CONNECT_HOST;
    private static final String CONNECT_PORT_FLAG = CoopOptionsRegistry.CONNECT_PORT;
    private static final String PLAYER_NAME_PROPERTY = CoopOptionsRegistry.PLAYER_NAME;
    /** Explicit-consent override: adopt the host's campaign id over a mismatching stored one (6b). */
    static final String ADOPT_CAMPAIGN_ID_PROPERTY = CoopOptionsRegistry.ADOPT_CAMPAIGN_ID;

    // CoopFrameProfiler section keys. Compile-time constants so the hot path never builds a string.
    private static final String SECTION_CFG_PROPERTIES = "cfg.systemProperties";
    private static final String SECTION_CFG_MEMORY_FLAGS = "cfg.memoryFlags";
    private static final String SECTION_FLUSH_OUTBOUND_PRE = "net.flushOutbound.pre";
    private static final String SECTION_DETECT_DISCONNECT = "net.detectPeerDisconnect";
    private static final String SECTION_GUEST_INPUT_BLOCKER = "input.guestBlocker";
    private static final String SECTION_LOBBY_HELLO = "lobby.hello";
    private static final String SECTION_DRAIN_INBOUND = "net.drainInbound";
    private static final String SECTION_MIRROR_SHIELDS = "fleet.mirrorShields";
    private static final String SECTION_HANDSHAKE_MANIFEST = "handshake.manifest";
    private static final String SECTION_SEED_LOCK_REQUEST = "seed.lockRequest";
    private static final String SECTION_HOLD_PAUSED = "session.holdPaused";
    private static final String SECTION_LOBBY = "session.lobby";
    private static final String SECTION_OPTIONS_POLICY = "session.optionsPolicy";
    private static final String SECTION_BATTLE_BRIDGE = "battle.bridge";
    private static final String SECTION_SHARED_PAUSE = "time.sharedPause";
    private static final String SECTION_TIME_APPLY = "time.applySnapshot";
    private static final String SECTION_TIME_FAST_FORWARD = "time.fastForwardLock";
    private static final String SECTION_TIME_CLOCK_RECONCILE = "time.clockReconcile";
    private static final String SECTION_TIME_SEND = "time.sendSnapshot";
    private static final String SECTION_FLEET_MIRROR = "fleet.syncMirror";
    private static final String SECTION_FLEET_DATAGRAMS = "fleet.drainDatagrams";
    private static final String SECTION_FLEET_SNAPSHOT_SEND = "fleet.sendSnapshot";
    private static final String SECTION_RESPAWN_NOTIFIER = "fleet.respawnNotifier";
    private static final String SECTION_GUEST_SNAPSHOT_SEND = "save.sendGuestSnapshot";
    private static final String SECTION_SAVE_CHECKPOINT = "save.tickCheckpoint";
    /**
     * The whole NPC replication step. Its components are timed separately: the guest's sweep as
     * {@link #SECTION_NPC_SUPPRESSOR} here, the host's four steps from inside
     * {@link CoopNpcFleetReplicator} through the profiler's static seam.
     */
    private static final String SECTION_NPC_REPLICATION = "npc.syncReplication";
    private static final String SECTION_NPC_SUPPRESSOR = "npc.suppressor";
    private static final String SECTION_NPC_THREAT_WATCHER = "npc.threatWatcher";
    private static final String SECTION_BASE_REPLICATION = "base.syncReplication";
    private static final String SECTION_BAR_SUPPRESSOR = "bar.suppressGeneration";
    private static final String SECTION_INTERACTION_GATE = "interaction.gate";
    private static final String SECTION_DEBUG_DIALOG_STATE = "debug.dialogState";
    private static final String SECTION_REPLICATOR_SYNC = "replicator.sync";
    private static final String SECTION_REPLICATOR_WORLD_DELTAS = "replicator.worldDeltas";
    private static final String SECTION_REPLICATOR_ORBIT_SYNC = "replicator.orbitSync";
    private static final String SECTION_REPLICATOR_REP_SYNC = "replicator.playerRepSync";
    private static final String SECTION_REPLICATOR_BAR_POOL = "replicator.barPool";
    private static final String SECTION_REPLICATOR_BAR_ACCEPT = "replicator.barAccept";
    private static final String SECTION_REPLICATOR_COLONY = "replicator.colonyLifecycle";
    private static final String SECTION_REPLICATOR_COLONY_MGMT = "replicator.colonyManagement";
    private static final String SECTION_REPLICATOR_COLONY_INCOME = "replicator.colonyIncome";
    private static final String SECTION_REPLICATOR_EXPEDITIONS = "replicator.expeditionWarnings";
    private static final String SECTION_REPLICATOR_MARKET_GATE = "replicator.marketSyncGate";
    private static final String SECTION_PING = "net.sendPing";
    private static final String SECTION_LINK_SUPERVISION = "net.linkSupervision";
    private static final String SECTION_RECONNECT = "net.reconnectGrace";
    private static final String SECTION_PORT_MAPPER = "net.portMapper";
    private static final String SECTION_FLUSH_OUTBOUND_POST = "net.flushOutbound.post";
    /**
     * Per-message-type section keys, precomputed so the inbound drain never concatenates a string:
     * indexed by {@link CoopMessages.Type#ordinal()}.
     */
    private static final String[] SECTION_BY_MESSAGE_TYPE = buildMessageTypeSections();

    private static String[] buildMessageTypeSections() {
        CoopMessages.Type[] types = CoopMessages.Type.values();
        String[] names = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            names[i] = "msg." + types[i].name();
        }
        return names;
    }

    private final CoopNetService service;
    private final CoopPrimaryRecoveryFlow primaryRecovery;
    private final coop.career.CareerChannel careerChannel;
    private final coop.compat.CoopNexCommandChannel nexCommandChannel;
    private final CoopSessionState sessionState;
    private final LongSupplier clockMillis;
    private long nextPingAtMillis;
    private boolean startupConfigChecked;
    private boolean openingFlightPending;
    private boolean tutorialNoticeShown;
    /** Phase 31: whether the game-version refusal has already produced its marker and dialog. */
    private boolean gameVersionRefusalRaised;
    private boolean memoryConfigWarningLogged;



    /** Guest: the reject reason a terminal stop is waiting to send; null when none. See tickTerminalStop. */
    private String pendingTerminalStopReason;
    /** When that wait gives up and closes the loop regardless. */
    private long terminalStopDeadlineMillis;
    // ---- Phase 20 red-team state -----------------------------------------------------------------
    /** Shared throttle for every "this could be a packet flood" log line below. */
    private static final long FAILURE_LOG_INTERVAL_MILLIS = 10_000L;
    /** A. A14: frames that threw out of the body, and the next frame one may be logged. */
    private long frameFailureCount;
    private long nextFrameFailureLogAtMillis;
    /**
     * A8: the newest accepted sender stream-time stamp, in the sender's own milliseconds.
     * {@link Long#MIN_VALUE} means "nothing accepted yet", which is the one sample that cannot be
     * bounded -- the two processes' stream clocks start at their own process starts and have no
     * agreed origin, so the first stamp from a peer is definitionally arbitrary.
     */
    private long latestAcceptedSampleMillis = Long.MIN_VALUE;
    private long rejectedSampleStampCount;
    private long nextSampleStampLogAtMillis;
    /** A4: messages refused because the sender had neither a session nor a grace window. */
    private long unprovenPeerAnswersRefused;
    private boolean unprovenPeerRefusalLogged;




    /** B5: the port mapper result version last published to the log and the intel page. */
    private long lastPublishedPortMapperVersion = -1L;
    /** C6: next frame a FLEET_ROSTER_REQUEST may go out. */
    private long nextRosterRequestAtMillis;
    /** C10: wireToken caches, re-derived whenever the id behind them changes. */
    private String cachedSessionId;
    private String cachedSessionToken = "";
    private String cachedLocalPlayerId;
    private String cachedLocalSenderToken = "";
    private String cachedRemotePlayerId;
    private String cachedRemoteSenderToken = "";
    private boolean preSessionCampaignDropWarned;
    private long nextTimeSnapshotAtMillis;
    /**
     * Phase 29 line item (landed with 7b): the FLEET_SNAPSHOT stream is stamped with stream time and
     * consumed by the interpolation buffer, so its cadence is measured in game time — under 2x
     * fast-forward the wall send rate doubles and the buffer keeps the same sample depth.
     */
    private final CoopStreamCadence fleetSnapshotCadence =
            new CoopStreamCadence(FLEET_SNAPSHOT_INTERVAL_MILLIS);
    private long nextGuestSnapshotAtMillis;
    private String guestSnapshotLocation;
    private boolean respawnArchivePending;
    private final CoopReliableTextParts guestSnapshotParts = new CoopReliableTextParts();
    private CoopTimeLock.TimeSnapshot latestTimeSnapshot;
    private final CoopSaveCheckpoint saveCheckpoint = new CoopSaveCheckpoint();
    /**
     * Phase 29 M1 wire prerequisite: outbound stream stamping, sender-side redundancy, and the
     * receive-side epoch watermark for the UDP state streams. The stream clock advances by campaign
     * dt (0 while paused) at the top of every frame; the watermark and redundancy reset on the
     * session edges in {@link #syncNpcReplication} so a new session's restarted epochs are accepted
     * and no stale section leaks across sessions.
     */
    private final CoopStreamClock streamClock = new CoopStreamClock();
    private final CoopDatagramRedundancy datagramRedundancy = new CoopDatagramRedundancy();
    private final CoopDatagramInbox datagramInbox;
    /**
     * Phase 29 M1: the remote peer's render cursor, shared by the player mirror and every NPC mirror.
     * Fed by every accepted datagram section and set stamp; advanced by campaign dt each frame in
     * {@link #advanceMirrorMotion}; reset on the session edges beside the watermark.
     */
    private final coop.fleet.CoopMotionTimeline motionTimeline = new coop.fleet.CoopMotionTimeline();
    private CoopFleetMirror fleetMirror = new CoopFleetMirror();
    /**
     * Phase 27 M3: remote player state is keyed by authenticated player id. The existing V1 mirror,
     * roster cache and timeline are borrowed by the current compatibility peer; additional registered
     * peers get independent mirrors and stream state until the remaining gameplay arbitration moves
     * off the V1 singleton fields.
     */
    private final coop.fleet.CoopPlayerFleetMirrorRegistry playerFleetMirrorRegistry =
            new coop.fleet.CoopPlayerFleetMirrorRegistry(id -> new CoopFleetMirror());
    /**
     * Phase 20 M4 roster split: the remote player's last {@code FLEET_ROSTER}, recombined with each
     * UDP tick into the full snapshot the mirror consumes. See {@link coop.fleet.CoopRosterCache}.
     */
    private final coop.fleet.CoopRosterCache rosterCache = new coop.fleet.CoopRosterCache();
    /** The 16-hex fleet hash of the last roster this side put on the wire; "" means "send one". */
    private String lastSentRosterHash = "";
    /** Accepted peers awaiting the host's own roster; never forces a broadcast to other peers. */
    private final java.util.Set<String> pendingHostRosterRecipients = new java.util.LinkedHashSet<>();
    /** Types already warned about for exceeding the UDP budget; a 10 Hz stream may log once. */
    private final java.util.EnumSet<CoopMessages.Type> escalationLoggedTypes =
            java.util.EnumSet.noneOf(CoopMessages.Type.class);
    /**
     * Phase 20.1 M2 link supervision: RTT/loss/silence measurement and the UDP-blocked decision. It
     * only ever measures and reports — the TCP socket closing stays the sole disconnect trigger,
     * because a peer in combat or writing a coordinated autosave is legitimately silent for minutes
     * (its pump is not running) and no silence threshold can tell that apart from a dead link.
     */
    private final CoopLinkQuality linkQuality = new CoopLinkQuality();
    /** True once a gameplay session has armed the supervision; drives the session-edge reset. */
    private boolean linkSupervisionArmed;
    /** Whether the state streams are currently wrapped in {@code STATE_DATAGRAM} TCP messages. */
    private boolean stateStreamFallbackActive;
    /**
     * Phase 29 M2 adaptive cadence. The host runs the controller and announces its answer on
     * {@code LINK_STATUS}; the guest never evaluates one and applies what it is told, except that
     * its own TCP fallback pins the floor locally. One decision-maker per link is what keeps both
     * ends sending at the same rate, which is what makes an interpolation delay measured in send
     * intervals mean the same thing on both sides.
     */
    private final CoopCadenceController cadenceController = new CoopCadenceController();
    /** The tier this side's UDP state streams are sending at right now. */
    private CoopCadenceTier stateStreamTier = CoopCadenceTier.DEFAULT;
    /** The tier the peer last announced; the receive-side interval the interpolation delay is sized in. */
    private CoopCadenceTier peerCadenceTier = CoopCadenceTier.DEFAULT;
    /** The interpolation delay currently pushed into {@link #motionTimeline}, in milliseconds. */
    private long interpolationDelayMillis =
            Math.round(coop.fleet.CoopMotionTimeline.DELAY_SECONDS * 1000.0);
    /** Wall clock of the last delay change; the hold half of the delay hysteresis. */
    private long interpolationDelayChangedAtMillis;
    private long nextLinkStatusAtMillis;
    private long nextLinkEvalAtMillis;
    /** The peer's latest {@code LINK_STATUS}; the other half of the UDP-blocked evidence. */
    private CoopMessages.LinkStatus peerLinkStatus;
    private long peerLinkStatusAtMillis;
    private boolean guestDoctorLogged;
    /** Per-kind next-allowed stamp for the campaign feed notices (see {@link #postFeed}). */
    private final CoopNoticeDelivery<java.awt.Color> noticeDelivery =
            new CoopNoticeDelivery<>(FEED_MIN_INTERVAL_MILLIS, this::deliverNotice);
    private final CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> inboundRouter;

    // ---- Phase 20.2 reconnect grace / 20.3 port mapper ------------------------------------------

    /** Secondary guests have independent grace windows; the legacy coordinator still owns the primary peer. */
    private final CoopPeerConnectionLifecycle peerLifecycle;


    // ---- Phase 21 lobby --------------------------------------------------------------------------



    private final CoopLobbyFlow lobbyFlow=new CoopLobbyFlow(CoopNetPump.class,new LobbyFlowPort(),
            this::nowMillis,FEED_GOOD_COLOR,FEED_WARN_COLOR);
    private final CoopInboundSchedule inboundSchedule;
    /**
     * "No connection generation". Deliberately not 0: the transport's counter starts there, and a
     * sentinel a real value can equal is a comparison that silently passes.
     */
    private static final long NO_CONNECTION_GENERATION = Long.MIN_VALUE;



    /**
     * Cap on {@link CoopPrimaryRecoveryFlow#graceBufferedInbound}. Newest-refused rather than oldest-evicted: the entries
     * already held came in first and are the likelier partner traffic, so a flood must not be able to
     * push them out.
     */
    static final int MAX_GRACE_BUFFERED_INBOUND = CoopPrimaryRecoveryFlow.MAX_GRACE_BUFFERED_INBOUND;


    /**
     * Generation for the remaining synchronous lobby, admission and resume ports. Routed battle,
     * career and reliable receipt handlers receive their own immutable inbound entry.
     */
    private long dispatchingConnectionGeneration = NO_CONNECTION_GENERATION;
    private final CoopReliableReceiveFlow reliableReceive;
    /**
     * net-fix-7: every snapshot type this pump has forced a producer to re-send after the transport's
     * queue cap discarded one. Bounded by the number of message types, and read by tests — the forced
     * resend itself is a hash reset inside a producer and has no other observable edge.
     */
    private final java.util.EnumSet<CoopMessages.Type> overflowSnapshotResendsForced =
            java.util.EnumSet.noneOf(CoopMessages.Type.class);
















    // ---- Phase 21 desync dialogs ------------------------------------------------------------------
    /**
     * The one that outranks the lobby and the connecting screen and yields only to reconnect
     * (see {@link coop.ui.CoopDialogArbiter}).
     */
    private final coop.ui.CoopDialogController desyncDialogs =
            new coop.ui.CoopDialogController("desync", this::nowMillis);
    /**
     * The classified reason the dialog on screen is about, or null when none is up. Also what the HUD
     * reads to say the {@code COOP-*} code out loud, and what {@link #desyncOwnsReason} matches the
     * connecting dialog's raw failure text against.
     */
    private coop.ui.CoopDesyncReason desyncReason;
    private long dismissedSeedEpoch=-1;
    private String dismissedSeedReason;

    // ---- in-game log markers ----------------------------------------------------------------------
    /**
     * The note box for a log marker: the lowest-ranked coop dialog, and the only one that is safe to
     * simply never show. The marker line is already in the log by the time this is asked for.
     */
    private final coop.ui.CoopDialogController markDialogs =
            new coop.ui.CoopDialogController("mark", this::nowMillis);
    /**
     * The marker itself: the per-session counter, both log lines, the partner's copy and the HUD
     * acknowledgement. Every seam is a bound {@code this::} reference rather than a lambda over a
     * field, because the fields below it are not assigned yet when this initialiser runs.
     */
    private final coop.mark.CoopMarkService markService = new coop.mark.CoopMarkService(
            this::markRole,
            this::markSessionId,
            this::markSeq,
            this::nowMillis,
            this::markSend,
            this::markWorld,
            coop.ui.CoopHudNotice::show,
            this::requestMarkNoteBox);
    /** The session the marker counter is counting for; a new one resets it. */
    private String markSessionKey = "";

    // ---- Phase 21 session stats -------------------------------------------------------------------
    private final CoopCampaignStatistics statistics;
    /** Consecutive lobby frames with no campaign UI to show the gate on; see {@link #tickLobby()}. */
    /** Wall clock of the last SAVE_CHECKPOINT sent or received; exemption (b) of the death rule. */
    private long lastSaveCheckpointAtMillis;
    /**
     * 0.1.1: the thread that notices this player quitting to the menu, or null while no gameplay
     * session is live. Started and stopped on the session-active edge in
     * {@link #tickSessionLeaveWatchdog()} rather than being kept alive for the process: there is
     * nothing to report outside a session, and a thread polling the engine's state for a mod that
     * currently has no partner is a thread that exists for no reason.
     */
    private CoopSessionLeaveWatchdog leaveWatchdog;
    /** Mirrors the watchdog's lifetime so the edge is one boolean rather than a null check. */
    private boolean leaveWatchdogArmed;

    /** 0.1.1: one leave per process; the watchdog latches too, this covers the onGameLoad path. */
    private boolean sessionLeaveSent;

    /** Host: the router mapping negotiated for this session's port, or null when not hosting. */
    private CoopPortMapper portMapper;
    private boolean portMapperReportLogged;
    private java.util.function.IntFunction<CoopPortMapper> portMapperFactory;
    /** Guest: what it dialled, so the connection-doctor block can name it. */
    private String guestConnectHost = "";
    private int guestConnectPort;

    // ---- Phase 20.4 lobby password ---------------------------------------------------------------
    /**
     * Reject text for a failed password. Deliberately says nothing about which half was wrong and
     * never quotes the attempt: the log line and the wire both carry the same three words.
     */
    static final String LOBBY_REJECT_PASSWORD = CoopLobbyAdmission.LOBBY_REJECT_PASSWORD;
    /**
     * What the guest's HUD says after that reject (F4). The wire reason plus the only thing the
     * player can actually do about it, because the password is fixed at launch.
     */
    static final String LOBBY_REJECT_PASSWORD_HELP =
            CoopLobbyAdmission.LOBBY_REJECT_PASSWORD_HELP;


    // Nonces belong to sockets, not to the room. A second guest must not consume the first proof.


    private final CoopLobbyAdmission lobbyAdmission=new CoopLobbyAdmission(CoopNetPump.class,
            new LobbyAdmissionPort(),this::nowMillis,FEED_WARN_COLOR);





    /** This save's stable player id; see {@link #adoptStableLocalPlayerId()}. */
    private Supplier<String> storedLocalPlayerIdSupplier = CoopSeedSync::currentLocalPlayerId;
    private Consumer<String> localPlayerIdStore = CoopSeedSync::storeLocalPlayerId;

    // ---- Phase 20.6 session intel ----------------------------------------------------------------
    /**
     * Feed behind the "Coop Session" intel page. Owned by the pump because everything the page shows
     * is something the pump already computes for {@code LINK_STATUS}, the connection doctor or the
     * feed banners; the page itself holds no state (see {@link coop.ui.CoopSessionIntel}).
     */
    private final coop.ui.CoopSessionIntelFeed intelFeed = new coop.ui.CoopSessionIntelFeed();
    /**
     * Phase 28 milestone 2: this campaign's host-authoritative policy. The lambda reads the role
     * live rather than capturing it, because a pump is built before the role is decided (a host
     * started from the sector-memory flags is {@code NONE} for its first frames).
     */
    private final coop.config.CoopOptionsPolicy optionsPolicy =
            new coop.config.CoopOptionsPolicy(this::isPolicyAuthority);
    /**
     * The policy version the peer has been told about, or -1 when it has been told nothing on this
     * session. Reset on both session edges and on a resume, which is what makes the establish and
     * resume broadcasts fall out of the same one comparison instead of needing their own call sites.
     */
    private int lastSentOptionsVersion = -1;
    /** The policy version this client last posted a feed line for; -1 before the first read. */
    private int lastAnnouncedOptionsVersion = -1;
    /**
     * Guest: the policy version this client has already acknowledged with {@code OPTIONS_APPLIED},
     * or -1 when it has acknowledged nothing on this session. Reset on the session edge so a
     * returning guest re-acknowledges rather than leaving the host pending forever.
     */
    private int lastSentOptionsAppliedVersion = -1;
    /**
     * Assigned in the constructor rather than inline so it shares the pump's injected clock: the
     * Phase 15 mirror freeze compares a mark stamped with {@code clockMillis} against a timeout
     * measured inside {@code applySet}, and two different clocks there would silently break it.
     */
    private CoopFleetMirrorRegistry npcFleetRegistry;
    private final CoopNpcFleetSuppressor npcFleetSuppressor = new CoopNpcFleetSuppressor();
    private final CoopBarGenerationSuppressor barGenerationSuppressor = new CoopBarGenerationSuppressor();
    private final CoopNpcFleetReplicator npcFleetReplicator;
    private final CoopBaseAuthority baseAuthority;
    /**
     * Session-scoped, not link-scoped: true from the first connect of a co-op session until that
     * session is really over, <em>through</em> a reconnect grace window. See
     * {@link #syncNpcReplication()} for why a held drop is not a session edge.
     */
    private boolean npcReplicationStreaming;
    /** Link-scoped twin of {@link #npcReplicationStreaming}: true exactly while the link is up. */
    private boolean npcLinkStreaming;
    private boolean baseReplicationStreaming;
    private boolean barSuppressionArmed;
    private String lastNpcDebug;
    /** Guest-side pre-check for the diagnostics dump: -1 means "nothing seen yet, always build". */
    private int lastNpcMirrorCount = -1;
    private int lastNpcMirrorIdsHash;
    private long nextNpcProbeAtMillis;
    private final CoopInteractionGate interactionGate = new CoopInteractionGate();
    private final CoopInteractionTargetCache interactionTargets = new CoopInteractionTargetCache();
    private coop.campaign.CoopHyperspaceWeatherSync weatherSync;
    private final CoopBattleBridge battleBridge;
    private final BooleanSupplier battleProbeSource;
    private final CoopNpcThreatWatcher.CustomsClaims customsClaims = new CoopNpcThreatWatcher.CustomsClaims();
    private final CoopNpcThreatWatcher npcThreatWatcher;
    private final java.util.Map<String,CoopNpcThreatWatcher> peerThreatWatchers=new java.util.LinkedHashMap<>();
    private final CoopBattleResultReconciler battleResultReconciler;
    /**
     * Phase 33: {@code ALLY_BATTLE_RESULT} ledger ids already applied to the local fleet, oldest
     * first. {@link coop.combat.CoopAllyLossApplier} is idempotent on its own - a second pass finds
     * the destroyed ships gone and the survivors already at the reported numbers - but idempotent is
     * not the same as free: the second pass would still post a second banner and a second feed line
     * naming losses the player already read about. The ledger stops it a step earlier.
     *
     * <p>A duplicate can only arrive inside one session, so this is not saved, and the ring is the
     * same shape and size as the credit ledger's for the same reason.
     */
    private boolean hasAppliedSharedLoss(String id){var sector=Global.getSector();return pendingSharedLossReceipts.get(id)==sector&&sector!=null||appliedAllyLedgerIds.contains(id)||sector!=null&&sector.getPersistentData()!=null&&Boolean.TRUE.equals(sector.getPersistentData().get("coop.appliedSharedLoss:"+id));}
    private final java.util.Set<String> appliedAllyLedgerIds = new java.util.LinkedHashSet<>();
    /** How many applied ally ledger ids to remember; see {@link #appliedAllyLedgerIds}. */
    static final int ALLY_LEDGER_CAPACITY = 512;
    /**
     * Phase 33 test seam: the owner's real fleet as {@link coop.combat.CoopAllyLossApplier} needs it.
     * The production value reads {@code Global.getSector().getPlayerFleet()}; a test hands in a fake
     * so the real applier still runs and the assertions are about what it was asked to do.
     */
    private Supplier<coop.combat.CoopAllyLossApplier.PlayerFleetOps> allyFleetOps =
            CoopNetPump::localPlayerFleetOps;
    private final CoopCampaignReplicator campaignReplicator;
    /** Phase 17: watches the local player fleet for the vanilla wipe respawn's object swap. */
    private final CoopRespawnNotifier respawnNotifier = new CoopRespawnNotifier();
    private String localInteractionEntityId;
    private String guestScreenBattleTarget = "";
    private String lastBlockedInteractionKey;
    private final java.util.Map<String,String> interactionPlayerNames = new java.util.LinkedHashMap<>();
    /** Phase 30 bridge lever: a guest-side screen-level pause intent asserted by the agent bridge. */
    private boolean bridgePauseIntent;
    /** Phase 18: the local claim the host rejected, until its dialog is actually closed. */
    private final CoopRejectTracker rejectTracker = new CoopRejectTracker();
    /** Phase 20 M6: the guest's own unanswered-claim timer (the "waiting for the host" notice). */
    private final coop.interaction.CoopClaimWaitTracker claimWaitTracker =
            new coop.interaction.CoopClaimWaitTracker();
    /**
     * Phase 18 debug lever ({@link CoopDebug#INTERACTION_DELAY_PROPERTY}): inbound claims held on
     * the host until their release stamp. Empty and untouched unless the property is set.
     */
    private final ArrayDeque<DelayedInteractionClaim> delayedInteractionClaims = new ArrayDeque<>();
    private final CoopHandshakeFlow handshakeFlow;
    /** Shared read-only campaign identity dependency used by outbound fleet snapshots too. */
    private final Supplier<String> storedCampaignIdSupplier;
    private final CoopTimeLock timeLock;
    private final CoopSharedPauseCoordinator pauseCoordinator = new CoopSharedPauseCoordinator();
    /**
     * Phase 7b: forces vanilla's toggle fast-forward mode + the shared 2x multiplier for the life of
     * the session, and owns the field write that mirrors the host's fast-forward onto the guest.
     * Constructing it touches no engine state; it resolves its handles lazily on first enforcement.
     */
    private final CoopFastForwardLock fastForwardLock = new CoopFastForwardLock();
    /**
     * Phase 7c: guest-side campaign-clock drift reconciler. Owns every write to the campaign clock
     * (cal + the cached timestamp field) and nothing else — in particular it never touches the dt
     * handed to {@code streamClock.advance} or {@link #advanceMirrorMotion}, which would couple it to
     * the Phase 29 M1 motion pipeline. Constructing it touches no engine state; the timestamp handle
     * resolves lazily on the first guest snapshot. No-op for the host role (never ticked below).
     */
    private final coop.time.CoopDockedFleetLogistics dockedFleetLogistics = new coop.time.CoopDockedFleetLogistics(this::isSessionPlayable);
    private final coop.time.CoopMarketDialogMemory marketDialogMemory = new coop.time.CoopMarketDialogMemory();
    private final coop.time.CoopHostMarketUiClock hostMarketUiClock =
            new coop.time.CoopHostMarketUiClock(this::isSessionPlayable, () -> pauseCoordinator.effectivePaused(),
                    () -> marketDialogMemory.tick(isSessionPlayable()?sectorOrNull():null));
    private final coop.input.CoopCoreUiHotkeys coreUiHotkeys = new coop.input.CoopCoreUiHotkeys(this::coreUiSessionActive);
    private final coop.interaction.CoopJumpInteractionHold jumpInteractionHold =
            new coop.interaction.CoopJumpInteractionHold(this::coreUiSessionActive, this::occupiedJumpNotice);
    private final CoopClockReconciler clockReconciler = new CoopClockReconciler();
    /** Session edge for the reconciler's sample ring: pre-session samples are meaningless. */
    private boolean clockReconcilerArmed;
    /** Guest dialog-open edge; the ring is cleared on open -> closed (pre-dialog samples are stale). */
    private boolean clockReconcilerDialogWasOpen;
    /** The snapshot object last fed to the reconciler; each TIME_SNAPSHOT message is one sample. */
    private CoopTimeLock.TimeSnapshot lastReconciledTimeSnapshot;
    // Host: the effective pause we applied last frame, used to detect vanilla auto-pause edges (the
    // host pause key itself is captured by CoopHostPauseInputListener, not here).
    private boolean hostEffectivePauseApplied;
    private boolean hostHadBlockingUi;
    private boolean hostSharedPauseInitialized;
    /**
     * Phase 20 live QA (F2/F3): true while the pause currently on this client's clock is one the pump
     * itself applied because no gameplay session was active. It is the difference between "coop is
     * holding the world" and "the player pressed pause", and only the first is coop's to release.
     */
    private boolean coopHoldPaused;
    /**
     * Frame profiler (diagnostic only, dormant unless {@code coop.debug.frameProfile} is on). Freshly
     * installed per pump so a game reload starts from clean accumulators rather than folding a dead
     * session's numbers into the new one.
     */
    private final CoopFrameProfiler profiler = CoopFrameProfiler.installFresh();
    /**
     * Dev wiretap (diagnostic only, dormant unless {@code coop.debug.wiretap} is on). Freshly
     * installed per pump for the same reason the profiler is; assigned in the constructor because it
     * rides the pump's injected clock.
     */
    private final CoopWiretap wiretap;
    /**
     * Local character name for {@link #localPlayerName(CoopConnectionRole)}. A field rather than a
     * constructor parameter so the existing eight constructor overloads stay as they are; tests
     * replace it through {@link #setCharacterNameSupplier(Supplier)}.
     */
    private Supplier<String> characterNameSupplier = CoopNetPump::characterNameFromSector;

    public CoopNetPump(CoopNetService service) {
        this(service, CoopSessionClock::millis);
    }

    public CoopNetPump(CoopNetService service, LongSupplier clockMillis) {
        this(service, new CoopSessionState(), clockMillis);
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis) {
        this(service, sessionState, clockMillis, CoopHandshakeManifest::capture, CoopIronModeGuard::isIronModeActive);
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier) {
        this(service, sessionState, clockMillis, new CoopTimeLock(),
                CoopHandshakeFlow.Inputs.forLoadedCampaign(manifestSupplier, ironModeSupplier));
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier,
                       Supplier<CoopSeedSync.SeedData> hostSeedSupplier, Supplier<String> sectorFingerprintSupplier) {
        this(service, sessionState, clockMillis, manifestSupplier, ironModeSupplier,
                hostSeedSupplier, sectorFingerprintSupplier, CoopSeedSync::currentSectorSeedString);
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier,
                       Supplier<CoopSeedSync.SeedData> hostSeedSupplier,
                       Supplier<String> sectorFingerprintSupplier,
                       Supplier<String> sectorSeedStringSupplier) {
        this(service, sessionState, clockMillis, manifestSupplier, ironModeSupplier,
                hostSeedSupplier, sectorFingerprintSupplier, sectorSeedStringSupplier, new CoopTimeLock());
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier,
                       Supplier<CoopSeedSync.SeedData> hostSeedSupplier,
                       Supplier<String> sectorFingerprintSupplier,
                       Supplier<String> sectorSeedStringSupplier,
                       CoopTimeLock timeLock) {
        this(service, sessionState, clockMillis, manifestSupplier, ironModeSupplier,
                hostSeedSupplier, sectorFingerprintSupplier, sectorSeedStringSupplier, timeLock,
                CoopSeedSync::currentCampaignId,
                CoopSeedSync::storeCampaignId,
                () -> Boolean.parseBoolean(System.getProperty(ADOPT_CAMPAIGN_ID_PROPERTY)),
                CoopSeedSync::currentSectorFingerprintCanonical,
                CoopSeedSync::hasStoredSeedData);
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier,
                       Supplier<CoopSeedSync.SeedData> hostSeedSupplier,
                       Supplier<String> sectorFingerprintSupplier,
                       Supplier<String> sectorSeedStringSupplier,
                       CoopTimeLock timeLock,
                       Supplier<String> storedCampaignIdSupplier,
                       Consumer<String> campaignIdStore,
                       BooleanSupplier adoptCampaignIdSupplier,
                       Supplier<String> canonicalFingerprintSupplier,
                       BooleanSupplier priorCoopSessionSupplier) {
        this(service, sessionState, clockMillis, manifestSupplier, ironModeSupplier,
                hostSeedSupplier, sectorFingerprintSupplier, sectorSeedStringSupplier, timeLock,
                storedCampaignIdSupplier, campaignIdStore, adoptCampaignIdSupplier,
                canonicalFingerprintSupplier, priorCoopSessionSupplier,
                () -> System.clearProperty(ADOPT_CAMPAIGN_ID_PROPERTY));
    }

    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier,
                       Supplier<CoopSeedSync.SeedData> hostSeedSupplier,
                       Supplier<String> sectorFingerprintSupplier,
                       Supplier<String> sectorSeedStringSupplier,
                       CoopTimeLock timeLock,
                       Supplier<String> storedCampaignIdSupplier,
                       Consumer<String> campaignIdStore,
                       BooleanSupplier adoptCampaignIdSupplier,
                       Supplier<String> canonicalFingerprintSupplier,
                       BooleanSupplier priorCoopSessionSupplier,
                       Runnable adoptCampaignIdConsumer) {
        this(service, sessionState, clockMillis, manifestSupplier, ironModeSupplier,
                hostSeedSupplier, sectorFingerprintSupplier, sectorSeedStringSupplier, timeLock,
                storedCampaignIdSupplier, campaignIdStore, adoptCampaignIdSupplier,
                canonicalFingerprintSupplier, priorCoopSessionSupplier, adoptCampaignIdConsumer, null);
    }

    /** Production-default fingerprint path with an atomic digest/canonical snapshot supplier. */
    public CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                       Supplier<CoopHandshakeManifest> manifestSupplier, BooleanSupplier ironModeSupplier,
                       Supplier<CoopSeedSync.SeedData> hostSeedSupplier,
                       Supplier<String> sectorFingerprintSupplier,
                       Supplier<String> sectorSeedStringSupplier,
                       CoopTimeLock timeLock,
                       Supplier<String> storedCampaignIdSupplier,
                       Consumer<String> campaignIdStore,
                       BooleanSupplier adoptCampaignIdSupplier,
                       Supplier<String> canonicalFingerprintSupplier,
                       BooleanSupplier priorCoopSessionSupplier,
                       Runnable adoptCampaignIdConsumer,
                       Supplier<CoopSectorFingerprint.Snapshot> sectorFingerprintSnapshotSupplier) {
        this(service, sessionState, clockMillis, timeLock, new CoopHandshakeFlow.Inputs(
                manifestSupplier, ironModeSupplier, hostSeedSupplier, sectorFingerprintSupplier,
                sectorFingerprintSnapshotSupplier, sectorSeedStringSupplier, storedCampaignIdSupplier,
                campaignIdStore, adoptCampaignIdSupplier, adoptCampaignIdConsumer,
                canonicalFingerprintSupplier, priorCoopSessionSupplier));
    }

    private CoopNetPump(CoopNetService service, CoopSessionState sessionState, LongSupplier clockMillis,
                        CoopTimeLock timeLock, CoopHandshakeFlow.Inputs handshakeInputs) {
        this.service = Objects.requireNonNull(service, "service");
        this.sessionState = Objects.requireNonNull(sessionState, "sessionState");
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
        this.inboundSchedule = new CoopInboundSchedule(this.service, this::dispatchOneInbound,
                this::freezeMissionClaimReceipt);
        this.reliableReceive = new CoopReliableReceiveFlow(this.service, this.sessionState,
                this::isGameplaySessionActive, this::authenticatedGameplayPeerId, this.clockMillis);
        this.peerLifecycle = new CoopPeerConnectionLifecycle(this.service, this.sessionState,
                this::isGameplaySessionActive, configuredReconnectGraceMillis());
        this.storedCampaignIdSupplier = handshakeInputs.storedCampaignIdSupplier();
        this.handshakeFlow = new CoopHandshakeFlow(this.service, this.sessionState, this.clockMillis,
                handshakeInputs, CoopNetPump.class, new HandshakePort(), () -> openingFlightPending);
        this.timeLock = Objects.requireNonNull(timeLock, "timeLock");
        this.timeLock.setPauseCoordinator(pauseCoordinator);
        this.timeLock.setFastForwardLock(fastForwardLock);
        this.timeLock.setHostPauseInputAllowed(this::isSessionPlayable);
        this.npcFleetRegistry = new CoopFleetMirrorRegistry(CoopFleetMirror::new, clockMillis);
        this.campaignReplicator = new CoopCampaignReplicator(service, sessionState, clockMillis);
        this.campaignReplicator.setCargoPodClaim((visitor, pod) -> visitor.equals(interactionGate.holderOf(pod)));
        this.weatherSync = new coop.campaign.CoopHyperspaceWeatherSync(service, sessionState);
        this.careerChannel = new coop.career.CareerChannel(service, sessionState, clockMillis, this::isGameplaySessionActive);
        this.careerChannel.setCommissionDock((owner, market) -> owner.equals(interactionGate.holderOf(
                coop.time.CoopMarketTradePolicy.marketInteractionId(market))));
        this.nexCommandChannel = new coop.compat.CoopNexCommandChannel(service, sessionState, clockMillis, this::isGameplaySessionActive);
        coop.ui.CoopNexerelinCommandIntel.setSource(nexCommandChannel);
        this.battleBridge = new CoopBattleBridge(service, sessionState, clockMillis, pauseCoordinator);
        battleBridge.mirrorDeliveryPending(() -> fleetMirror.peekAllyBattleOutcome()!=null
                || allyTransfer!=null && Objects.equals(allyTransfer.session,sessionState.sessionId()));
        connectCareerEncounters();
        connectRewardRecovery();

        // S5-A: a PING answered across a battle times a stopped pump, not the link. The bridge is the
        // only thing that knows a battle is open on either side, so it supplies that state here rather
        // than the measurement reaching into it.
        this.linkQuality.setCombatWindow(CoopLinkQuality.CombatWindow.of(
                this::eitherSideInCombat, battleBridge::lastCombatEndedAtMillis));
        // The own-fleet probe's battle flag reads the same truth source, not "a combat engine exists"
        // (which stays true after a load).
        this.battleProbeSource = battleBridge::isAnyCoopBattleActive;
        coop.debug.CoopOwnFleetProbe.setBattleSource(battleProbeSource);
        // Phase 20 M6: the pre-contact handoff band is derived against the measured link, so the
        // watcher reads p95 RTT from the same place the HUD does. Null (no PONG yet) maps to 0, which
        // the watcher treats as "unmeasured" and answers with Phase 14's flat loopback geometry.
        this.npcThreatWatcher = new CoopNpcThreatWatcher(service, sessionState,
                this::p95RttMillisOrZero, this::beginEncounterHandoffHold, customsClaims);
        observeCampaignBattlesAndMarkets();
        // Phase 21: the trade / mission / salvage / colony tallies. The replicator owns those
        // handlers and their de-duplication ledgers; the pump owns the counters they feed.
        this.statistics = new CoopCampaignStatistics(service, sessionState, clockMillis, new StatisticsPort());
        this.campaignReplicator.setStatsSink(statistics);
        this.npcFleetReplicator = new CoopNpcFleetReplicator(service, sessionState, clockMillis,
                streamClock, this::sendStateDatagram);
        this.battleBridge.setBattleEntryFleetSync(npcFleetReplicator::captureBattleTarget,
                this::applyBattleEntryFleets, streamClock::gameTimeMillis);
        // Phase 32 addition A: the base authority is the only writer of the hidden-base market-id
        // table and the replicator the only reader, so they share the replicator's instance.
        this.baseAuthority = new CoopBaseAuthority(service, sessionState, clockMillis,
                campaignReplicator.marketIds());
        // Phase 15: the host integrates every battle's campaign deltas through this one reconciler,
        // whether they arrived as a guest BATTLE_RESULT or came from the host's own battle bridge.
        this.battleResultReconciler = new CoopBattleResultReconciler(
                new CoopBattleResultReconciler.EngineFleets(
                        CoopNetPump::sectorOrNull,
                        npcFleetReplicator::forceResendSet,
                        coopFleetId -> notePeerThreatBattleConcluded(
                                coopFleetId, clockMillis.getAsLong())));
        battleBridge.setForceCapture(this::sendForceFrame);
        battleBridge.setWorldWriter(this::applyWitnessedWorld);
        battleBridge.setWorldCallbacks(result->careerChannel.recordDiktatBattleResult(result),
                result->statistics.noteBattleForStats(result));
        connectBattleFleets();
        registerSaveNotifications();
        // Same static-seam deal as the profiler: the transport's send hook has no handle on the pump.
        this.wiretap = CoopWiretap.installFresh(clockMillis);
        this.datagramInbox = new CoopDatagramInbox(service, clockMillis, linkQuality, wiretap, new DatagramPort());
        // Phase 20.2. Built here (not lazily on the first drop) so the configured window is parsed and
        // logged while a bad property is still a startup problem rather than a mid-session surprise.
        this.primaryRecovery = new CoopPrimaryRecoveryFlow(configuredReconnectGraceMillis(),
                new CoopPrimaryRecoveryFlow.Services(service,sessionState,clockMillis,peerLifecycle.registry(),reliableReceive::clear,
                        pauseCoordinator,linkQuality,clockReconciler,battleBridge,intelFeed,desyncDialogs),
                new RecoveryPort(),CoopNetPump.class,
                new CoopPrimaryRecoveryFlow.Colors(FEED_WARN_COLOR,FEED_BAD_COLOR,FEED_GOOD_COLOR));
        this.inboundRouter = createInboundRouter();
        publishCampaignViews();
        scheduleFirstFrame(clockMillis.getAsLong());
        // net-fix-1: the outbound twin of dispatchInbound's grace whitelist, installed on the
        // transport itself. Last, so every field the two predicates read is assigned. Semantic
        // traffic written onto an unproven socket during a grace window is not delivered - the
        // receiver's own whitelist drops it - so it has to stay queued rather than be written.
        service.setOutboundWriteGate(
                type -> peerProvenForOutbound() || allowedDuringReconnectGrace(type));
    }

    private void connectCareerEncounters() {
        careerChannel.setNativeZigguratOwnership(this::ownerRosterHasZiggurat, battleBridge::holdsCampaignTargetId);
        careerChannel.setNativeDiktatCustody(this::ownerRosterZigguratPresence, battleBridge::holdsBattleEncounterTargetId);
        careerChannel.setDiktatRecipient(new CoopDiktatRecipientFleets(npcFleetRegistry), battleBridge::canPrepareDiktatPatrol);
        battleBridge.setDiktatEncounterChannel(careerChannel);
        battleBridge.setDiktatHandoverHold(careerChannel::holdsDiktatSurrenderTarget);
        campaignReplicator.setAcceptedMissionObserver(mission -> {
            battleBridge.observeAcceptedMission(mission);
            careerChannel.accepted(mission);
        });
    }

    private void connectRewardRecovery() {
        battleBridge.setRewardLossReady(this::hasPersistedSharedLoss);
        battleBridge.setRewardLossHandler(this::handleAllyBattleResult);
        battleBridge.setRewardRecoveryOwner(member -> {
            var owner = playerFleetMirrorRegistry.identityForEngineMemberId(member.getId());
            return owner == null ? null : new CoopSharedRewardService.RecoveryOwner(
                    owner.playerId(), owner.ownerFleetMemberId());
        });
        battleBridge.setRewardAssetSync(() -> {
            nextGuestSnapshotAtMillis = 0L;
            guestSnapshotParts.clear();
            assetSnapshotSequences.clear();
            answeredImage=null; answeredBinding=null;
            lastSentRosterHash = "";
        });
    }

    private void observeCampaignBattlesAndMarkets() {
        // Stock callbacks describe the result. Actual scene entry/return belongs to the battle bridge.
        campaignReplicator.setBattleObserver(new CoopCampaignReplicator.BattleObserver() {
            @Override public void onBattleOccurred(boolean playerWon) { battleBridge.onBattleOccurred(playerWon); }
            @Override public void onPlayerEngagement(String outcome) { battleBridge.onPlayerEngagement(outcome); }
        });
        campaignReplicator.setMarketCloseObserver(this::onLocalMarketClosed);
        campaignReplicator.setMarketAccessCheck(market -> {
            String key = coop.time.CoopMarketTradePolicy.marketInteractionId(market);
            return Objects.equals(sessionState.localPlayerId(), interactionGate.holderOf(key));
        });
    }

    private void connectBattleFleets() {
        battleBridge.setNpcMemberResolver(npcFleetRegistry::hostMemberId);
        battleBridge.setCommissionRoster(this::commissionRoster);
        battleBridge.setBattleResultSink(this::onLocalBattleResult);
        battleBridge.setCombatInboundDrainer(this::drainCombatInbound);
        battleBridge.setCombatEntityMapper(this::remoteBattleEntityKey);
        battleBridge.setRemoteCombatMemberResolver(this::remoteCombatMember);
        battleBridge.setBattleFleetSink(new CoopBattleBridge.BattleFleetListener() {
            @Override public void onLocalBattleBegun(List<String> npcFleetIds) {
                CoopNetPump.this.onLocalBattleBegun(npcFleetIds);
            }
            @Override public void onBattleConcluded(List<String> npcFleetIds, boolean localBattle) {
                CoopNetPump.this.onBattleConcluded(npcFleetIds, localBattle);
            }
        });
    }

    private String remoteBattleEntityKey(ShipAPI ship) {
        if (ship == null) return null;
        String engineMember;
        try {
            engineMember = ship.getFleetMemberId();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        var owner = playerFleetMirrorRegistry.identityForEngineMemberId(engineMember);
        if (owner == null || owner.playerId() == null || owner.playerId().isBlank()
                || owner.playerId().equals(sessionState.localPlayerId())
                || owner.ownerFleetMemberId() == null || owner.ownerFleetMemberId().isBlank()) return null;
        return new CoopBattleEntityId(owner.playerId(), owner.ownerFleetMemberId()).wireKey();
    }

    private FleetMemberAPI remoteCombatMember(String entityKey) {
        if (!battleBridge.isBattleAuthority() || !isGameplaySessionActive()) return null;
        CoopBattleEntityId id;
        try {
            id = CoopBattleEntityId.fromWireKey(entityKey);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        // The authority checks the connection lease before asking for the native member.
        var mirror = playerFleetMirrorRegistry.mirrorFor(id.playerId());
        return mirror == null ? null : mirror.combatMemberForOwner(id.localEntityId());
    }

    private void registerSaveNotifications() {
        saveCheckpoint.setSender(this::sendSaveCheckpoint);
        saveCheckpoint.setResultReporter(this::sendSaveCheckpointResult);
        CoopSaveCheckpoint.setActive(saveCheckpoint);
        CoopStallNotice.setActive(this::sendStallNotice);
    }

    private void publishCampaignViews() {
        coop.ui.CoopSessionIntelFeed.install(intelFeed);
        coop.ui.CoopNexerelinOperationsIntel.setSource(campaignReplicator::nexerelinOperationIntelView);
        coop.ui.CoopNexerelinOperationsIntel.setGroundBattleSource(campaignReplicator::nexerelinGroundBattleView);
        coop.ui.CoopNexerelinOperationsIntel.setCovertActionSource(campaignReplicator::nexerelinCovertActionView);
        coop.config.CoopOptionsPolicy.install(optionsPolicy);
    }

    private void scheduleFirstFrame(long now) {
        nextPingAtMillis = now + PING_INTERVAL_MILLIS;
        nextLinkStatusAtMillis = now + LINK_STATUS_INTERVAL_MILLIS;
        nextLinkEvalAtMillis = now + LINK_EVAL_INTERVAL_MILLIS;
        linkQuality.reset(now);
        nextTimeSnapshotAtMillis = now + CoopTimeLock.SNAPSHOT_INTERVAL_MILLIS;
        nextGuestSnapshotAtMillis = now;
        // Lobby release sends the first stats snapshot. The periodic clock starts one interval later.
        statistics.startBroadcastClock(now);
    }

    /**
     * The configured grace window, defaulting when the property is unusable. Bad networking
     * properties already log once from {@code maybeStartFromSystemProperties}; a pump that refused to
     * construct over one would take the whole mod down instead.
     */
    private static long configuredReconnectGraceMillis() {
        try {
            return CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis();
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Unusable "
                    + CoopNetStartupConfig.RECONNECT_GRACE_PROPERTY + "; using the "
                    + CoopNetStartupConfig.DEFAULT_RECONNECT_GRACE_SECONDS + " s default", ex);
            return CoopNetStartupConfig.DEFAULT_RECONNECT_GRACE_SECONDS * 1000L;
        }
    }

    /** Test-only read of the grace state machine. */
    CoopReconnectCoordinator reconnectCoordinatorForTest() {
        return primaryRecovery.coordinator();
    }

    CoopPeerReconnectGraceRegistry peerReconnectGraceForTest() {
        return peerLifecycle.registry();
    }

    /** Test-only read of the NPC fleet replicator, e.g. to observe the guest presence pass. */
    CoopNpcFleetReplicator npcFleetReplicatorForTest() {
        return npcFleetReplicator;
    }

    /** Test read: pre-drop messages applied after a grace window opened; see {@link #survivesTheDropEdge}. */
    long preDropMessagesAppliedForTest() {
        return primaryRecovery.preDropMessagesApplied();
    }

    /** Test read: pre-drop messages the drop edge had already invalidated. */
    long preDropMessagesDiscardedForTest() {
        return primaryRecovery.preDropMessagesDiscarded();
    }

    /**
     * Replayed reliable messages this side had already applied; see {@link CoopReliableReceiveFlow}.
     *
     * <p>Not a test-only read: the bridge's {@code status} verb reports it, because the number that
     * tells a link-drop smoke run the replay worked is "the peer re-sent and we recognised it", and
     * that fact exists nowhere else. Named plainly rather than {@code …ForTest} for the same reason.
     */
    public long reliableDuplicatesDropped() {
        return reliableReceive.duplicates();
    }

    /** How many applied reliable seqs are remembered for {@code senderId}. */
    public int appliedReliableSeqCount(String senderId) {
        return reliableReceive.count(senderId);
    }

    /** The same count across every sender, which is what {@code status} reports. */
    public int appliedReliableSeqTotal() {
        return reliableReceive.total();
    }

    /** Test read: snapshot types re-sent after a queue-cap drop; see {@link #resendSnapshotsDroppedByQueueOverflow}. */
    java.util.Set<CoopMessages.Type> overflowSnapshotResendsForcedForTest() {
        return java.util.Collections.unmodifiableSet(overflowSnapshotResendsForced);
    }

    // ---- Phase 30 agent-bridge accessors (dev tooling) -----------------------------------------
    //
    // The dormant agent bridge (coop.debug.CoopAgentBridge, -Dcoop.debug.bridge=<port>) is installed
    // as its own transient script, deliberately outside this pump's session lifecycle: it has to
    // answer before and without an active coop session. When a session *is* up it still needs the
    // pump's collaborators to answer queries through the replication code rather than a parallel set
    // of readers, and it finds this pump by scanning the sector's transient scripts. These are plain
    // getters; nothing here mutates pump state.

    /** Bridge-only: the live session record (role, handshake, seed). */
    public CoopSessionState sessionStateForBridge() {
        return sessionState;
    }

    /** Bridge-only: the transport, for its connection role. */
    public CoopNetService netServiceForBridge() {
        return service;
    }

    /** Bridge-only: the owner of the market/survey/objective capture and apply facades. */
    public CoopCampaignReplicator campaignReplicatorForBridge() {
        return campaignReplicator;
    }

    /** Bridge-only: the shared pause coordinator behind the bridge's {@code pause} verb. */
    public CoopSharedPauseCoordinator pauseCoordinatorForBridge() {
        return pauseCoordinator;
    }

    /**
     * Bridge-only: the feed the campaign notices are written into, for the {@code feed} verb.
     *
     * <p>This pump's own instance rather than {@code CoopSessionIntelFeed.active()}: the static
     * handle is uninstalled at session teardown, and the transcript of a session that just ended is
     * exactly what the verb is for.
     */
    public coop.ui.CoopSessionIntelFeed intelFeedForBridge() {
        return intelFeed;
    }

    /**
     * Bridge-only: the coop dialog controllers, in the precedence order {@code CoopDialogArbiter}
     * gives them, so the {@code screen} verb can report the one that would actually be on screen.
     */
    public java.util.List<coop.ui.CoopDialogController> coopDialogsForBridge() {
        return java.util.List.of(primaryRecovery.dialogs(), desyncDialogs, lobbyFlow.lobbyDialogController(), lobbyFlow.connectingDialogController(),
                markDialogs);
    }

    /** Bridge-only: the same predicate the pump gates gameplay replication on. */
    public boolean gameplaySessionActiveForBridge() {
        return isGameplaySessionActive();
    }

    /** A native loot panel may open only after this visitor owns the shared interaction. */
    public boolean holdsLocalInteractionClaim(String entityId) {
        return entityId != null && entityId.equals(localInteractionEntityId)
                && sessionState.localPlayerId().equals(interactionGate.holderOf(entityId))
                && !rejectTracker.isRejected(entityId);
    }

    public Map<String, Number> cargoPodContents(SectorEntityToken pod) {
        return campaignReplicator.cargoPodContents(pod);
    }

    public boolean holdsLocalCargoPodClaim(String id) {
        return holdsLocalInteractionClaim(id) && !campaignReplicator.worldLedger().isConsumed(id);
    }

    public void reportCargoPodRemainder(SectorEntityToken pod, String original, Map<String, Number> before) {
        if (holdsLocalCargoPodClaim(original)) campaignReplicator.reportCargoPodRemainder(pod, original, before);
    }

    /**
     * Bridge-only guest pause lever (Phase 30). The guest has no authority over the clock, so the
     * only honest thing its {@code pause} verb can do is raise the same screen-level intent an open
     * blocking screen raises and let the host decide — which means the intent has to live somewhere
     * the pump's own per-frame recompute ORs in, not in the coordinator's latch that recompute
     * overwrites.
     *
     * @return true when the lever moved (nothing is sent for a repeat of the level it already held)
     */
    public boolean setBridgePauseIntent(boolean on) {
        if (bridgePauseIntent == on) {
            return false;
        }
        bridgePauseIntent = on;
        return true;
    }

    /** Bridge-only: the lever's current level, for {@code status} and for tests. */
    public boolean bridgePauseIntent() {
        return bridgePauseIntent;
    }

    /**
     * Bridge-only: the very predicate the guest's screen-pause intent is driven by, so the bridge's
     * {@code status} verb reports the screen state that actually holds the shared clock rather than a
     * second opinion about what counts as a blocking screen.
     */
    public static boolean blockingScreenOpenForBridge(SectorAPI sector) {
        return sector != null && isVanillaBlockingScreenOpen(sector);
    }

    // ---- Phase 21: in-campaign lobby --------------------------------------------------------------

    /**
     * The predicate the campaign clock is gated on: a session that exists <em>and</em> that both
     * players have agreed to start.
     *
     * <p>Used in exactly two places - the early return of {@link #maybeHoldPausedUntilSessionReady()}
     * and the top of {@link #syncSharedPause()} - and nowhere else. Every other
     * {@link #isGameplaySessionActive()} caller keeps the old predicate, because the state streams
     * are what carry the guest from "seed locked" to "snapshot applied", and gating them behind the
     * lobby would make the ready gate unreachable.
     */
    private boolean isSessionPlayable() {
        return isGameplaySessionActive() && sessionState.lobbyReleased();
    }

    /**
     * The outbound twin of {@link #dispatchInbound}'s grace whitelist (Phase 20.2).
     *
     * <p>During a reconnect grace window the session record is deliberately still live, so every
     * "is there a session?" gate stays true — while the socket in the peer slot may belong to
     * anybody, the transport having freed the slot on the drop. Inbound has always been filtered
     * down to the messages that can prove identity; outbound was not, so a stranger who dialled the
     * freed slot was handed the campaign's options policy and a {@code TIME_SNAPSHOT} stamped with
     * the held session id before saying a word. Nothing but the challenge/resume exchange leaves
     * this client until the window closes on an accepted resume.
     */
    private boolean peerProvenForOutbound() {
        return !primaryRecovery.coordinator().active();
    }

    /**
     * The pump's own wall clock, as an instance method so the dialog controllers can be handed it
     * from their field initialisers (a lambda over the final field cannot be, it is not assigned yet).
     */
    private long nowMillis() {
        return clockMillis.getAsLong();
    }

    /** Test/bridge read: the lobby roster this client is rendering. */
    coop.session.CoopLobbyRoster lobbyRosterForTest() {
        return lobbyFlow.rosterForTest();
    }

    /** Test read: whether the lobby dialog is being asked for. */
    boolean lobbyDialogRequestedForTest() {
        return lobbyFlow.lobbyDialogController().isRequested();
    }

    /** Test read: whether the connecting dialog is being asked for. */
    coop.ui.CoopConnectingDialog.View connectingViewForTest() {
        return lobbyFlow.connectingView();
    }

    /** Test read: the guest's coordinated-save checkpoint state. */
    coop.save.CoopSaveCheckpoint saveCheckpointForTest() {
        return saveCheckpoint;
    }

    boolean connectingDialogRequestedForTest() {
        return lobbyFlow.connectingDialogController().isRequested();
    }

    /** Test read: whether a desync dialog is being asked for. */
    boolean desyncDialogRequestedForTest() {
        return desyncDialogs.isRequested();
    }

    /** Test read: the classified reason behind the desync dialog, or null. */
    coop.ui.CoopDesyncReason desyncReasonForTest() {
        return desyncReason;
    }

    /** Test seam: the player pressed Close on the desync dialog. */
    void desyncCloseForTest() {
        onDesyncDialogClosed();
    }

    /** Test seam: the player pressed the reconnect dialog's give-up option. */
    void endReconnectWaitForTest() {
        primaryRecovery.endWaitFromUi();
    }

    /** Test seam: the player pressed the reconnect dialog's "wait longer" option. */
    void extendReconnectWaitForTest() {
        primaryRecovery.extendReconnectWait();
    }

    // ---- Phase 21 desync dialogs -------------------------------------------------------------------

    /**
     * The single funnel every loud failure goes through: classify, write the {@code [COOP-DOCTOR]}
     * marker, post the feed line, and ask for the dialog.
     *
     * <p><b>Why one funnel and not a call at each of the eight reject sites.</b> The sites differ in
     * exactly two things — the raw text and which {@link coop.ui.CoopDesyncReason.Source} it came
     * from — and everything after that must be identical on both machines or the two marker lines
     * cannot be matched up in a support thread. Eight copies of the same six calls is eight chances
     * for one of them to drift.
     *
     * <p><b>{@code sessionIdAtReject} is a parameter, not a read.</b> Every reject site calls
     * {@code sessionState.rejectHandshake} or ends the reconnect window, and both of those clear the
     * canonical session — including the id. The correlation id has to be captured <em>before</em>
     * that, so the caller passes it in. For a lobby-stage reject there is no session id yet (the
     * handshake is what mints it), and the callers pass the provisional lobby id instead; it is
     * host-minted and therefore also the same string on both machines, which is the only property
     * the correlation actually needs.
     *
     * @param rawReason        the producer's exact text
     * @param source           where it came from; decides the fallback kind and the phrasing
     * @param sessionIdAtReject the session id captured before the state cleared it
     */
    /**
     * The correlation id the marker line carries, read <em>before</em> the reject clears it.
     *
     * <p>{@code rejectHandshake} and every reconnect terminal end run
     * {@code clearCanonicalSession()}, which drops the session id. Reading it afterwards yields
     * {@code <none>} on both machines, which is exactly the field a support thread needs to match
     * two pastes. Hence the read-first rule, and hence this being a separate method the reject sites
     * call on their first line.
     *
     * <p>Lobby-stage rejects (a mod mismatch, a seed mismatch) happen before the handshake mints a
     * session id at all. Those fall back to the provisional lobby id, which is host-minted and echoed
     * to the guest in {@code LOBBY_ACCEPT} — so it is the same string on both machines, which is the
     * only property the correlation actually needs.
     */
    private String desyncCorrelationId() {
        String sessionId = sessionState.sessionId();
        if (sessionId != null && !sessionId.trim().isEmpty()) {
            return sessionId;
        }
        return sessionState.provisionalLobbyId();
    }

    /**
     * What a reject site calls once it has finished doing its own work: stop a guest that would
     * otherwise loop on a deterministic reject, then classify, log the marker, post the feed line and
     * ask for the dialog.
     *
     * <p>Called <em>after</em> the site's wire reply and log line, not before. Everything in here is
     * total — {@link coop.ui.CoopDoctorMarker#log} and {@link coop.ui.CoopFeed#post} both swallow —
     * but the reject the peer is waiting for still belongs on the socket first.
     */
    private void noteDesync(String rawReason, coop.ui.CoopDesyncReason.Source source,
                            String correlationId) {
        if (source != coop.ui.CoopDesyncReason.Source.SESSION_RESUME) {
            // Seed and mod rejects only: a resume reject leaves the guest's connect loop alone on
            // purpose, because a fresh lobby round is the documented way back in after a grace expiry.
            goTerminalOnGuestReject(rawReason);
        }
        raiseDesyncDialog(rawReason, source, correlationId);
    }

    /**
     * Marker and feed line without the dialog, for the host's side of a resume reject.
     *
     * <p>The host turning a resume request away is not a session ending for the host: its grace window
     * is still running and the real guest may still come back, and the reconnect dialog explaining
     * that is already the right thing on its screen. What the host owes the support thread is the
     * matching {@code [COOP-DOCTOR]} line, so the two logs can be lined up on the same id — and that
     * is all this writes.
     */
    private void noteDesyncMarkerOnly(String rawReason, coop.ui.CoopDesyncReason.Source source,
                                      String correlationId) {
        coop.ui.CoopDesyncReason reason;
        try {
            reason = withWindowSeconds(coop.ui.CoopDesyncReason.classify(rawReason, source));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not classify a desync reason: " + rawReason, ex);
            return;
        }
        coop.ui.CoopDoctorMarker.log(reason, correlationId, service.role(),
                sessionState.localName(), sessionState.remoteName());
    }

    /**
     * Stamps the window length the dialog prints. The coordinator's reason strings are bare phrases
     * and this is the only place that knows the number.
     *
     * <p>For a window that ran out, the number is how long it was actually open: "wait longer" moves
     * the deadline without changing the configured length, so a world held for three minutes used to
     * be reported to the player as the sixty seconds it was launched with. Everything else still
     * reports the configured length, which is all there is to say about a window that has not run.
     */
    private coop.ui.CoopDesyncReason withWindowSeconds(coop.ui.CoopDesyncReason reason) {
        long millis = primaryRecovery.coordinator().graceMillis();
        if (reason.sessionCause() == coop.ui.CoopDesyncReason.SessionCause.GRACE_EXPIRED
                && primaryRecovery.coordinator().expiredWindowMillis() >= 0L) {
            millis = primaryRecovery.coordinator().expiredWindowMillis();
        }
        return reason.withGraceSeconds((int) (millis / 1000L));
    }

    private void raiseDesyncDialog(String rawReason, coop.ui.CoopDesyncReason.Source source,
                                   String sessionIdAtReject) {
        coop.ui.CoopDesyncReason reason;
        try {
            reason = coop.ui.CoopDesyncReason.classify(rawReason, source);
            if (source == coop.ui.CoopDesyncReason.Source.SESSION_RESUME) {
                reason = withWindowSeconds(reason);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not classify a desync reason: " + rawReason, ex);
            return;
        }
        desyncReason = reason;
        // The marker first, before anything that touches the UI: it is the artifact a support thread
        // is built on, and it has to be in the log even on a frame where every dialog call throws.
        coop.ui.CoopDoctorMarker.log(reason, sessionIdAtReject, service.role(),
                sessionState.localName(), sessionState.remoteName());
        // postFeed also records the line on the intel page's event log (see postFeed), so the page
        // still names the code after the banner has scrolled away and the dialog has been dismissed.
        postFeed(FEED_DESYNC, clockMillis.getAsLong(), coop.ui.CoopDesyncDialog.feedLine(reason),
                FEED_WARN_COLOR);
        requestDesyncDialog(reason);
    }

    /**
     * Guest half of the no-auto-retry rule. The three deterministic rejects cannot become acceptable
     * without a relaunch on one side or the other, so the retry loop is stopped and the reject is
     * marked terminal — otherwise the guest reconnects every 5 s, earns the identical reject, and
     * buries its own dialog under a stream of new ones. Exactly the brake the wrong-password path
     * already applies (see {@link #handleLobbyReject}).
     *
     * <p>The host is deliberately untouched: it rewinds to {@code HOST_WAITING} on the drop and keeps
     * its lobby open for a corrected guest, which is the pre-Phase-21 behaviour and the right one.
     */
    private void goTerminalOnGuestReject(String rawReason) {
        if (service.role() != CoopConnectionRole.GUEST || pendingTerminalStopReason != null) {
            return;
        }
        // Armed, not executed. See tickTerminalStop.
        pendingTerminalStopReason = rawReason == null ? "" : rawReason;
        terminalStopDeadlineMillis = clockMillis.getAsLong() + TERMINAL_STOP_LINGER_MILLIS;
    }

    /**
     * Closes the guest's connect loop once the reject that ended it has actually left the socket
     * (Phase 21 live smoke, wrong-seed guest).
     *
     * <p><b>The defect.</b> {@code stopReconnecting} closes every link, and a link closing drops
     * whatever is still queued on it. The rejects are queued by {@code sendTo} from inside an inbound
     * handler and only reach the wire on the frame's closing {@code flushOutbound}, so calling
     * {@code stopReconnecting} from the same handler threw the reject away before it was ever
     * written. The host then saw a bare disconnect: no {@code SEED_LOCK_REJECT}, no matching
     * {@code [COOP-DOCTOR]} line, and - until the eligibility rule below - a 60 s reconnect grace for
     * a session the guest had just refused.
     *
     * <p><b>The linger.</b> Called immediately after the frame's closing flush, so in the ordinary
     * case the wait is a few microseconds: the flush hands the bytes to the kernel, the queue reads
     * empty, and the loop stops on the same frame the reject was queued. The deadline is the backstop
     * for a socket that is not draining ({@link #TERMINAL_STOP_LINGER_MILLIS}), and a peer that
     * closed first needs no linger at all - there is nothing left to write to.
     *
     * <p>Deliberately not a "wait N frames" counter: frames are however long the game makes them, and
     * what this is waiting for is the queue, which the transport can already answer.
     */
    private void tickTerminalStop() {
        if (pendingTerminalStopReason == null) {
            return;
        }
        long now = clockMillis.getAsLong();
        // Idle, not depth-zero: a reject the kernel took only the first bytes of sits in the peer's
        // pendingWrite, where the depth cannot see it, and closing on that frame truncates the very
        // frame the linger exists to deliver.
        boolean queueEmpty = service.outboundIdle();
        boolean expired = now >= terminalStopDeadlineMillis;
        boolean linkAlreadyGone = !service.isConnected();
        if (!queueEmpty && !expired && !linkAlreadyGone) {
            return;
        }
        String reason = pendingTerminalStopReason;
        pendingTerminalStopReason = null;
        if (expired && !queueEmpty) {
            CoopLog.warn(CoopNetPump.class, "Coop could not flush the reject to the host within "
                    + (TERMINAL_STOP_LINGER_MILLIS / 1000L) + " s; closing the connect loop anyway."
                    + " The host will see a bare disconnect rather than the reason.");
        }
        try {
            service.stopReconnecting(reason);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not stop the connect loop after a reject", ex);
        }
    }

    private void requestDesyncDialog(coop.ui.CoopDesyncReason reason) {
        if (!coop.ui.CoopDialogArbiter.mayRequest(coop.ui.CoopDialogArbiter.DESYNC,
                primaryRecovery.dialogs().isRequested() ? coop.ui.CoopDialogArbiter.RECONNECT : null)) {
            // Only reconnect outranks this, and it is on screen exactly while the link might still
            // come back. The reason is kept, so the next tick re-offers the dialog once it is gone.
            return;
        }
        // The two lower-ranked screens are asking about a join that has already failed.
        lobbyFlow.yieldToDesync();
        desyncDialogs.request(coop.ui.CoopDesyncDialog.forReason(reason, service.role(),
                this::onDesyncDialogClosed, desyncRetryAction(reason)));
    }

    /**
     * What "Try again" does. Always null today, and the reason is worth writing down rather than
     * rediscovering.
     *
     * <p>{@link coop.ui.CoopDesyncReason#retryable()} is false for every seed and mod reason by
     * construction, so the only candidate is a transient session cause —
     * {@link coop.ui.CoopDesyncReason.SessionCause#HOST_IN_GRACE}, the host being mid-grace for
     * somebody else. And that is exactly the case where nothing needs re-arming: this path never
     * calls {@link #goTerminalOnGuestReject}, so the guest's TCP connect loop was never stopped, it
     * is still dialling every few seconds, and {@link #tickDesyncDialog()} drops this dialog by
     * itself the moment a fresh handshake validates. A button labelled "Try again" that starts
     * nothing is worse than no button: it invites the player to press it and conclude the mod is
     * broken when nothing visibly happens.
     *
     * <p>The one re-arm the transport does offer, {@code CoopNetService.connect}, is not usable here:
     * it runs a full {@code shutdownLocked} first, which would tear down a link that may already be
     * back up by the time the player reads the dialog.
     */
    private Runnable desyncRetryAction(coop.ui.CoopDesyncReason reason) {
        return null;
    }

    /** Close: log it and drop the dialog. Nothing else — the session ended when the reject landed. */
    private void onDesyncDialogClosed() {
        if (desyncReason != null) {
            // The rejection is terminal and remains in the HUD. Closing the seed explanation
            // must not reclassify the very same attempt as a different install on the next tick.
            if (desyncReason.kind()==coop.ui.CoopDesyncReason.Kind.SEED && sessionState.rejectTerminal()
                    && service.role()==CoopConnectionRole.GUEST) {
                dismissedSeedReason=desyncReason.rawReason();
                dismissedSeedEpoch=sessionState.lifecycleEpoch();
            }
            CoopLog.info(CoopNetPump.class, "Coop desync dialog closed (" + desyncReason.code() + ")");
        }
        desyncReason = null;
        desyncDialogs.close();
    }

    /**
     * The HUD line for {@link CoopLobbyState#REJECTED}.
     *
     * <p>Two different rejects land in that state and only one of them used to be readable.
     * {@code guestRejectLobby} stores {@link coop.session.CoopSessionState#rejectReason()}, which the
     * HUD has always printed. {@code rejectHandshake} — every mod mismatch, every seed and campaign
     * mismatch — stores its text in a different field, so the HUD fell back to a bare "connection
     * rejected" for precisely the failures that need the most explaining.
     *
     * <p>So: the lobby reason when there is one, otherwise the desync code and its three-word cause,
     * which is what the dialog and the feed banner beside it are both already saying. The player ends
     * up with "rejected: COOP-SEED, seed mismatch" on the HUD after the dialog has been dismissed,
     * which is enough to find the {@code [COOP-DOCTOR]} line in the log.
     */
    private String rejectedHudStatus() {
        String lobbyReason = sessionState.rejectReason();
        if (lobbyReason != null && !lobbyReason.trim().isEmpty()) {
            return CoopHudState.rejectedStatus(lobbyReason);
        }
        coop.ui.CoopDesyncReason reason = desyncReason;
        if (reason == null) {
            String raw = sessionState.handshakeRejectReason();
            if (raw == null || raw.trim().isEmpty()) {
                return CoopHudState.rejectedStatus(null);
            }
            // No classified reason yet (the HUD can render on the same frame the reject lands, before
            // the funnel has run): classify defensively rather than print the raw diff, which is a
            // multi-line developer artifact and would run off the HUD line.
            reason = coop.ui.CoopDesyncReason.classify(raw, coop.ui.CoopDesyncReason.Source.OTHER);
        }
        return CoopHudState.rejectedStatus(
                reason.code() + ", " + coop.ui.CoopDesyncDialog.shortCause(reason));
    }

    /** True when a desync dialog already owns this exact failure text; see {@link #desyncOwnsFailure}. */
    private boolean desyncOwnsReason(String rawReason) {
        coop.ui.CoopDesyncReason current = desyncReason;
        if(rawReason==null)return false;
        if(current!=null)return current.rawReason().equals(rawReason.trim());
        return dismissedSeedReason!=null && dismissedSeedEpoch==sessionState.lifecycleEpoch()
                && sessionState.rejectTerminal() && rawReason.equals(sessionState.handshakeRejectReason())
                && dismissedSeedReason.equals(rawReason.trim());
    }

    /**
     * Frame tick, run before {@link #tickLobby()} so the lower-ranked controllers see this one's
     * request on the same frame. Outside {@code tickLobby} on purpose: that method returns early for
     * a released lobby and for {@code role == NONE}, and both are states a desync dialog has to
     * survive — a resume reject arrives precisely when the session is being torn down.
     */
    private void tickDesyncDialog() {
        if (desyncReason != null && sessionState.handshakeValidated()) {
            // A later handshake succeeded, so whatever this dialog is about has been superseded. Only
            // reachable on the host, which stays in its lobby and can admit a corrected guest.
            onDesyncDialogClosed();
            return;
        }
        if (desyncReason != null && !desyncDialogs.isRequested()) {
            // Held back by the reconnect dialog on an earlier frame; re-offer now that it is gone.
            requestDesyncDialog(desyncReason);
        }
        desyncDialogs.tick();
    }

    // ---- Phase 21 session stats --------------------------------------------------------------------

    /**
     * Resolves a guest allowed to submit gameplay events. The no-envelope-sender fallback is retained
     * only for the original one-peer compatibility protocol; an explicit unknown sender never inherits
     * the primary guest's identity. The envelope session, handshake and seed lock must all match.
     */
    private String authenticatedGameplayPeerId(CoopMessages.Message message) {
        if (message == null || service.role() != CoopConnectionRole.HOST
                || sessionState.sessionId() == null
                || !sessionState.sessionId().equals(message.sessionId())) {
            return null;
        }
        // A sender-less envelope is unambiguous only while exactly one peer is registered.
        if ((message.senderId() == null || message.senderId().isBlank())
                && sessionState.peerRegistry().snapshot().size() != 1) {
            return null;
        }
        String playerId = lobbyAdmission.registeredHostPeerId(message);
        if (playerId == null) {
            return null;
        }
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                sessionState.peerRegistry().find(playerId).orElse(null);
        if (peer == null || peer.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                || !peer.handshakeValidated() || !sessionState.sessionId().equals(peer.sessionId())
                || !peer.seedLocked()) {
            return null;
        }
        return playerId;
    }

    private final class StatisticsPort implements CoopCampaignStatistics.SessionAccess {
        public boolean playable() { return isSessionPlayable(); }
        public boolean active() { return isGameplaySessionActive(); }
        public boolean peerProven() { return peerProvenForOutbound(); }
        public boolean reconnecting() { return primaryRecovery.coordinator().active(); }
        public String authenticatedPlayer(CoopMessages.Message message) { return authenticatedGameplayPeerId(message); }
        public void logSent(CoopMessages.Message message) { log("outbound", message); }
        public SectorAPI sector() { return sectorOrNull(); }
        public boolean blockingScreen(SectorAPI sector) { return isVanillaBlockingScreenOpen(sector); }
    }

    /** Test read: the live tally. */
    coop.stats.CoopSessionStats sessionStatsForTest() {
        return statistics.sessionStats();
    }

    // Test seams for the lobby's option callbacks. In play these are Runnables the dialog holds;
    // a unit test has no engine to press an option on, so it presses them here instead.

    void lobbyStartForTest() {
        lobbyFlow.onLobbyStartPressed();
    }

    void lobbyStartAnywayForTest() {
        lobbyFlow.onLobbyStartAnyway();
    }

    void lobbyCancelCountdownForTest() {
        lobbyFlow.onLobbyCancelCountdown();
    }

    void lobbyReadyToggleForTest(boolean ready) {
        lobbyFlow.onLobbyReadyToggled(ready);
    }

    void connectingCancelForTest() {
        lobbyFlow.onConnectingCancelled();
    }

    // Test seams for the battle bridge's two edges. In play these arrive from
    // CoopBattleBridge.BattleFleetListener; a unit test has no engine to fight a battle in.

    void battleBegunForTest() {
        onLocalBattleBegun(java.util.List.of());
    }

    void battleConcludedForTest() {
        onBattleConcluded(java.util.List.of(), true);
    }

    // ---- host side ---------------------------------------------------------------------------------

    // ---- Phase 28 milestone 2: host policy options -------------------------------------------------

    /** Test/page read: this campaign's policy, as this client sees it. */
    public coop.config.CoopOptionsPolicy optionsPolicy() {
        return optionsPolicy;
    }

    /**
     * Who owns this campaign's policy: everyone except a guest.
     *
     * <p>Not "is the host", deliberately. A client that has not started hosting yet is
     * {@link CoopConnectionRole#NONE} - which is precisely when a player sets the rules for the
     * session they are about to open - and its campaign's rules are nobody else's. A guest is the
     * one role whose policy comes off the wire, and it is the one role refused here.
     */
    private boolean isPolicyAuthority() {
        return service.role() != CoopConnectionRole.GUEST;
    }

    /**
     * One frame of the policy layer, host side only: seed the campaign if it has never been seeded,
     * advance the boundary of the one key that has a consumer, announce a local change, and send the
     * snapshot the guest is owed.
     *
     * <p>The guest half is not here - it is two lines in {@link #syncGuestSharedPauseIntent()} and
     * the {@code OPTIONS_SNAPSHOT} handler - because there is nothing for a guest to decide.
     */
    private void tickOptionsPolicy() {
        if (!isPolicyAuthority()) {
            // The guest half runs after syncSharedPause (see advanceFrame): that is where its
            // boundary is crossed, and acknowledging from here would report it a frame late.
            return;
        }
        optionsPolicy.ensureSeeded(coop.config.CoopOptionsStore.system());
        // The host's pending means "sent, not yet acknowledged", and the acknowledgement is the
        // guest's OPTIONS_APPLIED (see handleOptionsApplied). With nobody to acknowledge - no guest
        // connected, or the session not playable - there is no boundary to wait for and a pending
        // change would hang on the page forever, so it promotes on the spot.
        //
        // This used to be an advanceBoundary gated on !guestScreenPauseIntent(), which read "the
        // guest has nothing open". It is degenerate whenever the option is already off: the guest
        // then holds no screen pause even while it sits in a core tab, so turning the option back ON
        // promoted the host's applied value immediately while the guest - correctly - stayed
        // pending, and the two disagreed about the rule in force.
        if (!hasAcknowledgingGuest()) {
            optionsPolicy.acknowledgeAllApplied();
        }
        announceLocalPolicyChange();
        maybeSendOptionsSnapshot();
    }

    /** True when there is a guest that owes this host an {@code OPTIONS_APPLIED}. */
    private boolean hasAcknowledgingGuest() {
        return service.role() == CoopConnectionRole.HOST && service.isConnected()
                && isSessionPlayable();
    }

    /**
     * Guest: tell the host once per version that every boundary has been crossed here.
     *
     * <p>Sent only when nothing is pending locally, which is the whole content of the message: the
     * guest's own {@code advanceBoundary} calls (see {@link #syncGuestSharedPauseIntent()}) are what
     * clear the pending state, and this is the report that they have.
     */
    private void maybeSendOptionsApplied() {
        if (service.role() != CoopConnectionRole.GUEST || !service.isConnected()
                || !isGameplaySessionActive()) {
            // A guest that drops re-acknowledges on the way back in; the host's own no-guest rule
            // above has already promoted anything that was pending while it was gone.
            lastSentOptionsAppliedVersion = -1;
            return;
        }
        int version = optionsPolicy.version();
        if (version <= 0 || version == lastSentOptionsAppliedVersion
                || optionsPolicy.hasPendingChanges()) {
            return;
        }
        String sessionId = sessionState.sessionId();
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return;
        }
        CoopMessages.Message message = CoopMessages.optionsApplied(sessionId, service.nextSeq(),
                clockMillis.getAsLong(), version);
        service.send(message);
        log("outbound", message);
        lastSentOptionsAppliedVersion = version;
    }

    /**
     * Host: the guest has crossed its boundaries for {@code policyVersion}, so the host's pending
     * values may promote.
     *
     * <p>An acknowledgement of an older version is ignored rather than applied: the host has changed
     * something since, and that newer change is still owed its own boundary.
     */
    private void handleOptionsApplied(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        int version;
        try {
            version = CoopMessages.parseOptionsApplied(message).policyVersion();
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not read an OPTIONS_APPLIED", ex);
            return;
        }
        optionsPolicy.acknowledgeApplied(version);
    }

    /**
     * The host's own banner for a change it just made. Version-driven rather than called from the
     * options page, so a change made from anywhere - the page today, a console command later -
     * announces itself exactly once.
     */
    private void announceLocalPolicyChange() {
        int version = optionsPolicy.version();
        if (lastAnnouncedOptionsVersion < 0) {
            // First read of this campaign's policy: seeding is not a change and gets no banner.
            lastAnnouncedOptionsVersion = version;
            return;
        }
        if (version <= lastAnnouncedOptionsVersion) {
            return;
        }
        lastAnnouncedOptionsVersion = version;
        String key = optionsPolicy.lastChangedKey();
        if (coop.config.CoopOptionsPolicy.RESET_MARKER.equals(key)) {
            // A reset moves several keys at once and so names none of them. Without this the one
            // player action on the page that changes the most produced the only silence.
            postOptionsResetFeedLine(version);
            return;
        }
        if (key.isEmpty() || !coop.config.CoopOptionsPolicy.isPolicyKey(key)) {
            return;
        }
        postOptionsFeedLine(key, optionsPolicy.effective(key), true);
    }

    /**
     * Host: the whole policy, whenever the guest's copy could be behind ours.
     *
     * <p>One comparison covers all three cases the plan names - the send behind the lobby release,
     * the re-send on a resume, and the send after a change - because each of them either bumps the
     * version or resets {@link #lastSentOptionsVersion} to -1.
     */
    private void maybeSendOptionsSnapshot() {
        if (service.role() != CoopConnectionRole.HOST || !service.isConnected()
                || !peerProvenForOutbound() || !isSessionPlayable()) {
            return;
        }
        int version = optionsPolicy.version();
        if (version == lastSentOptionsVersion) {
            return;
        }
        String sessionId = sessionState.sessionId();
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return;
        }
        CoopMessages.Message message = CoopMessages.optionsSnapshot(sessionId, service.nextSeq(),
                clockMillis.getAsLong(), optionsPolicy.values(), version,
                optionsPolicy.lastChangedKey());
        service.send(message);
        log("outbound", message);
        lastSentOptionsVersion = version;
    }

    /**
     * Guest: adopt the host's policy wholesale.
     *
     * <p>Session-gated like every other campaign message: a snapshot that arrives before the
     * lobby/handshake/seed-lock pipeline has run on this connection would be a stranger setting the
     * rules of a campaign it has not joined.
     */
    private void handleOptionsSnapshot(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        CoopMessages.OptionsSnapshot snapshot;
        try {
            snapshot = CoopMessages.parseOptionsSnapshot(message);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not read an OPTIONS_SNAPSHOT", ex);
            return;
        }
        coop.config.CoopOptionsPolicy.SnapshotResult result = optionsPolicy.applySnapshot(
                snapshot.values(), snapshot.policyVersion(), snapshot.changedKey());
        if (result.stale()) {
            return;
        }
        String changed = snapshot.changedKey();
        if (coop.config.CoopOptionsPolicy.RESET_MARKER.equals(changed)) {
            // Gated on something having actually moved here, which is also what keeps the resume
            // re-send quiet: it carries the same marker, but by then this client already holds the
            // reset values and changedKeys() is empty.
            if (!result.changedKeys().isEmpty()) {
                postOptionsResetFeedLine(result.version());
            }
            return;
        }
        if (changed.isEmpty() || !result.changedKeys().contains(changed)) {
            // An establish/resume broadcast, or a re-send of something we already hold: the values
            // are now right either way, and there is no event to narrate.
            return;
        }
        postOptionsFeedLine(changed, optionsPolicy.effective(changed), false);
    }

    /**
     * One banner and one intel-page event for a policy change.
     *
     * <p>Throttled per key <em>and value</em>: a player flipping a toggle back and forth gets both
     * lines, while a peer that alternates a value at wire speed gets one line per direction per 30 s
     * instead of a scrolling wall. Feed lines are the one part of this that a remote peer can drive.
     */
    private void postOptionsFeedLine(String key, String value, boolean local) {
        postFeed(FEED_OPTIONS + ":" + key + "=" + value, clockMillis.getAsLong(),
                coop.ui.CoopOptionsView.changeLine(key, value, local), FEED_WARN_COLOR);
    }

    /**
     * The one line a whole-policy reset gets, identical on both sides. Keyed by version rather than
     * by key/value so two resets in a row are two lines instead of one throttled away.
     */
    private void postOptionsResetFeedLine(int version) {
        postFeed(FEED_OPTIONS + ":reset=" + version, clockMillis.getAsLong(),
                coop.ui.CoopOptionsView.RESET_LINE, FEED_WARN_COLOR);
    }

    // ---- lobby option callbacks ---------------------------------------------------------------------

    // ---- guest side --------------------------------------------------------------------------------

    // ---- shared view --------------------------------------------------------------------------------

    // ---- inbound ------------------------------------------------------------------------------------

    // ---- 0.1.1 netfault: schedule step, HUD feed and campaign feed --------------------------------

    /**
     * Last reading of this instance's deliberate outage, taken on the campaign thread once a frame.
     *
     * <p>Volatile and cached rather than read live by {@link #hudState}, because the HUD renders on
     * the render thread and {@link CoopNetService#netFaultStatus()} takes the transport's lifecycle
     * lock — the same lock the network poll holds while it is reading sockets. A cosmetic line is
     * never worth a chance of stalling a frame behind a socket read.
     */
    private volatile CoopNetService.NetFaultStatus netFaultStatus =
            CoopNetService.NetFaultStatus.INACTIVE;

    /**
     * Steps the netfault schedule and posts the two campaign-feed lines the HUD countdown cannot: one
     * when the outage actually starts and one when it ends.
     *
     * <p>The feed gets exactly these two, and never the countdown — the countdown is a per-second
     * value, and per-second writes are what make the vanilla text panel flash (which is why the HUD
     * draws it instead). What the feed is for here is the record: {@link #postFeed} also files each
     * line on the intel page's event log, which is what the bridge's {@code feed} verb reads, so a
     * smoke run can prove afterwards that the outage it saw was the one it asked for.
     */

    private final class LobbyFlowPort implements CoopLobbyFlow.Port {
        public boolean retryGuestCopy() { return retryWithGuestCopyIdentity(); }
        public long inboundGeneration(){return dispatchingConnectionGeneration;}
        public CoopNetService network(){return service;}
        public CoopSessionState session(){return sessionState;}
        public boolean gameplayActive(){return isGameplaySessionActive();}
        public boolean peerProvenForOutbound(){return CoopNetPump.this.peerProvenForOutbound();}
        public String registeredHostPeerId(CoopMessages.Message message){return lobbyAdmission.registeredHostPeerId(message);}
        public boolean hostWaiting(){return primaryRecovery.coordinator().hostWaiting();}
        public boolean reconnectActive(){return primaryRecovery.coordinator().active();}
        public long remainingMillis(long now){return primaryRecovery.coordinator().remainingMillis(now);}
        public long peerRemainingMillis(String id,long now){return peerLifecycle.registry().remainingMillis(id,now);}
        public boolean reconnectDialogRequested(){return primaryRecovery.dialogs().isRequested();}
        public boolean desyncDialogRequested(){return desyncDialogs.isRequested();}
        public boolean snapshotReceived(){return latestTimeSnapshot!=null;}
        public boolean desyncOwnsReason(String reason){return CoopNetPump.this.desyncOwnsReason(reason);}
        public void postFeed(String kind,long now,String text,java.awt.Color color){CoopNetPump.this.postFeed(kind,now,text,color);}
        public void outbound(CoopMessages.Message message){log("outbound",message);}
        public void updateCreditRoster(List<CoopMessages.LobbyPlayer> players){campaignReplicator.updateCreditRoster(players);}
        public void updateInteractionNames(List<CoopMessages.LobbyPlayer> players){
            interactionPlayerNames.clear();
            for(var player:players){
                if(interactionPlayerNames.size()>=coop.net.CoopNetStartupConfig.MAX_ROOM_PLAYERS_V1)break;
                if(player.name()!=null&&!player.name().isBlank())interactionPlayerNames.put(player.playerId(),player.name());
            }
        }
        public void statsAfterRelease(long now){statistics.maybeSendSessionStats(now,true);}
        public void endSessionAdmission(){lobbyAdmission.endSessionAdmission();}
    }
    private final class LobbyAdmissionPort implements CoopLobbyAdmission.Port {
        public CoopNetService network(){return service;}
        public CoopSessionState session(){return sessionState;}
        public long dispatchGeneration(){return dispatchingConnectionGeneration;}
        public boolean guestReconnecting(){return primaryRecovery.coordinator().guestReconnecting();}
        public boolean hostWaiting(){return primaryRecovery.coordinator().hostWaiting();}
        public void endHostWaitForReturningPartner(){primaryRecovery.endHostWaitForReturningPartner();}
        public void answerResumeChallenge(String nonce){primaryRecovery.answerResumeChallenge(nonce);}
        public boolean forgetDepartedGuestLobbyRows(String keep,String why){return lobbyFlow.forgetDepartedGuestLobbyRows(keep,why);}
        public void replyToInboundConnection(CoopMessages.Message inbound,CoopMessages.Message reply){CoopNetPump.this.replyToInboundConnection(inbound,reply);}
        public void outbound(CoopMessages.Message message){log("outbound",message);}
        public void noteResumePasswordFailure(){noteDesyncMarkerOnly(LOBBY_REJECT_PASSWORD,coop.ui.CoopDesyncReason.Source.SESSION_RESUME,desyncCorrelationId());}
        public void noteEvent(String event){intelFeed.noteEvent(event);}
    }

    private void tickNetFault() {
        CoopNetService.NetFaultStatus previous = netFaultStatus;
        // Reading the status is also what steps the schedule (it expires a due fault and latches the
        // armed-to-active flip), so this call is the tick, not just a poll of one.
        CoopNetService.NetFaultStatus current = service.netFaultStatus();
        netFaultStatus = current;
        if (previous.active() == current.active()) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (current.active()) {
            postFeed(FEED_NET_FAULT_ACTIVE + ":" + current.endsAtMillis(), now,
                    "Co-op test: net fault (" + current.mode() + ") active for "
                            + current.seconds() + " s.", FEED_WARN_COLOR);
        } else {
            postFeed(FEED_NET_FAULT_ENDED + ":" + previous.endsAtMillis(), now,
                    "Co-op test: net fault ended.", FEED_WARN_COLOR);
        }
    }

    /**
     * The cached fault reading as the HUD wants it, or null when there is none. Null rather than an
     * "inactive" record so {@link CoopHudState#formatNetFaultLine} has one thing to check.
     */
    private CoopHudState.NetFault hudNetFault() {
        CoopNetService.NetFaultStatus status = netFaultStatus;
        if (!status.present()) {
            return null;
        }
        return new CoopHudState.NetFault(status.mode(), status.seconds(), status.armed(),
                status.startsInSeconds(), status.remainingSeconds());
    }

    // ---- Phase 20.6 link HUD accessor ------------------------------------------------------------

    /**
     * Builds the link HUD without engine access. Connection probing may poll the transport;
     * status, presence, pause, drift and link reads therefore retain their original order.
     * The caller supplies its own live sector pause flag for presentation only.
     */
    public CoopHudState hudState(boolean paused) {
        CoopConnectionRole role = service.role();
        CoopLobbyState lobby = sessionState.connectionState();
        boolean active = isGameplaySessionActive();
        String badge = hudRoleBadge(role);
        String status = hudConnectionStatus(role, lobby, active);
        status = CoopHudState.battlePresenceStatus(status, active && service.isConnected(),
                battleBridge.isRemoteBattleActive(), remoteDisplayName());
        String display = CoopHudState.displayHolder(hudRawPauseHolder(role, active), role);
        String pauseHolder = display.isEmpty() ? null : display;
        Integer driftGameHours = hudDriftGameHours(role, active);
        HudLinkData link = hudLinkData(active);
        // A debug outage remains visible after the session itself has gone away.
        return new CoopHudState(badge, status, paused, pauseHolder, driftGameHours,
                link.rttMillis(), link.lossPercent(), link.transport(), link.cadenceHz(), hudNetFault());
    }

    private static String hudRoleBadge(CoopConnectionRole role) {
        return role == CoopConnectionRole.HOST ? CoopHudState.BADGE_HOST
                : role == CoopConnectionRole.GUEST ? CoopHudState.BADGE_GUEST : CoopHudState.BADGE_COOP;
    }

    /** Shared connected/rejected/absent rules, with role-specific grace and waiting wording. */
    private String hudConnectionStatus(CoopConnectionRole role, CoopLobbyState lobby, boolean active) {
        if (role != CoopConnectionRole.HOST && role != CoopConnectionRole.GUEST)
            return CoopHudState.STATUS_NO_SESSION;
        boolean host = role == CoopConnectionRole.HOST;
        if (host ? primaryRecovery.coordinator().hostWaiting() : primaryRecovery.coordinator().guestReconnecting())
            return host ? CoopHudState.STATUS_GUEST_DISCONNECTED_HOLDING : CoopHudState.STATUS_RECONNECTING;
        CoopLobbyState connected = host ? CoopLobbyState.HOST_CONNECTED : CoopLobbyState.GUEST_CONNECTED;
        if (lobby == connected) {
            if (!active) return CoopHudState.STATUS_HANDSHAKING;
            return sessionState.lobbyReleased() ? CoopHudState.STATUS_SESSION_ACTIVE : CoopHudState.STATUS_IN_LOBBY;
        }
        return switch (lobby) {
            case REJECTED -> rejectedHudStatus();
            case NONE -> CoopHudState.STATUS_NO_SESSION;
            default -> primaryRecovery.peerDroppedAfterLiveSession()
                    ? (host ? CoopHudState.STATUS_GUEST_DISCONNECTED_HOLDING : CoopHudState.STATUS_RECONNECTING)
                    : (host ? CoopHudState.STATUS_WAITING_FOR_GUEST : CoopHudState.STATUS_CONNECTING);
        };
    }

    private String hudRawPauseHolder(CoopConnectionRole role, boolean active) {
        if (!active) return "";
        if (pauseCoordinator.reconnectHold()) return CoopHudState.HOLDER_RECONNECT;
        if (role == CoopConnectionRole.HOST) return hostPauseHolder();
        if (role != CoopConnectionRole.GUEST) return "";
        // The host names the holder; the guest does not retain its own pause-key intent.
        String fromHost = latestTimeSnapshot == null ? "" : latestTimeSnapshot.pausedBy();
        if (fromHost != null && !fromHost.isEmpty()) return fromHost;
        return pauseCoordinator.observedPaused() ? CoopHudState.HOLDER_HOST : "";
    }

    private Integer hudDriftGameHours(CoopConnectionRole role, boolean active) {
        if (role != CoopConnectionRole.GUEST || !active) return null;
        long driftMillis = clockReconciler.driftEstimateMillisForHud();
        long hours = Math.round(driftMillis / 3_600_000.0);
        return hours == 0L ? null : (int) hours;
    }

    private record HudLinkData(Integer rttMillis, Integer lossPercent, String transport, Integer cadenceHz) {
        private static final HudLinkData NONE = new HudLinkData(null, null, null, null);
    }

    /** Session-only readings; a dead session must not display stale link measurements. */
    private HudLinkData hudLinkData(boolean active) {
        if (!active) return HudLinkData.NONE;
        long now = clockMillis.getAsLong();
        Integer rttMillis = linkQuality.rttMillis();
        Integer lossPercent = linkQuality.lossPercent(now);
        String transport = stateStreamFallbackActive ? CoopHudState.TRANSPORT_TCP_FALLBACK : CoopHudState.TRANSPORT_UDP;
        return new HudLinkData(rttMillis, lossPercent, transport, stateStreamTier.hz());
    }

    /**
     * Raw shared-pause holder token as only the host can compute it, in coordinator precedence order.
     * Feeds both the host's own HUD line and the {@code pausedBy} field of the outbound
     * {@code TIME_SNAPSHOT} that lets the guest label its HUD correctly. Empty string = nobody.
     */
    private String hostPauseHolder() {
        // Phase 20.2 first: nobody chose this pause and no pause key clears it, so naming any player
        // as the holder while the world is held for a reconnect would be a lie.
        if (pauseCoordinator.reconnectHold()) {
            return CoopHudState.HOLDER_RECONNECT;
        }
        if (pauseCoordinator.hostPauseIntent() || pauseCoordinator.hostScreenPauseIntent()) {
            return CoopHudState.HOLDER_HOST;
        }
        if (pauseCoordinator.guestKeyPauseIntent()) {
            return CoopHudState.HOLDER_GUEST;
        }
        if (pauseCoordinator.guestScreenPauseIntent()) {
            return CoopHudState.HOLDER_GUEST_SCREEN;
        }
        if (pauseCoordinator.eitherInCombat()) {
            return CoopHudState.HOLDER_COMBAT;
        }
        return "";
    }

    @Override
    public boolean isDone() {
        return closed;
    }

    @Override
    public boolean runWhilePaused() {
        return true;
    }

    private long nextBrowserStatusAtNanos;




    /** Optional browser diagnostic IPC: bounded immutable capture only, never file I/O. */
    private void publishBrowserStatus() {
        try {
            if (!coop.presence.CoopBrowserStatusFile.enabled()) return;
            long now = System.nanoTime();
            if (nextBrowserStatusAtNanos != 0 && now - nextBrowserStatusAtNanos < 0) return;
            nextBrowserStatusAtNanos = now + 1_000_000_000L;
            BrowserStatusSnapshot snapshot = captureBrowserStatus(now);
            coop.presence.Flight.link(snapshot.connectionStatus(),snapshot.role(),snapshot.players());
            coop.presence.CoopBrowserStatusFile.publish(snapshot.connectionStatus(),snapshot.role(),snapshot.players());
        } catch (RuntimeException | LinkageError ignored) {
            // Optional diagnostics cannot change the session's behavior.
        }
    }

    record BrowserStatusSnapshot(String connectionStatus,String role,int players) {}

    /** Immutable snapshot, read only; separated so current session/peer decisions can be verified. */
    BrowserStatusSnapshot captureBrowserStatus(long now) {
        CoopConnectionRole role = service.role();
        CoopLobbyState state = sessionState.connectionState();
        return new BrowserStatusSnapshot(browserConnection(role, state), role.name(), browserPlayerCount(role, now));
    }

    private String browserConnection(CoopConnectionRole role, CoopLobbyState state) {
        if (state == CoopLobbyState.REJECTED) return "REJECTED";
        if (role == CoopConnectionRole.NONE) return "NONE";
        if (primaryRecovery.coordinator().active()) return "RECONNECTING";
        if (state != CoopLobbyState.HOST_CONNECTED && state != CoopLobbyState.GUEST_CONNECTED)
            return role == CoopConnectionRole.HOST ? "WAITING" : "CONNECTING";
        if (!isGameplaySessionActive()) return "HANDSHAKING";
        return sessionState.lobbyReleased() ? "ACTIVE" : "LOBBY";
    }

    private int browserPlayerCount(CoopConnectionRole role, long now) {
        if (role == CoopConnectionRole.HOST) {
            int count = 1;
            for (var peer : sessionState.peerRegistry().snapshot()) {
                if (peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED && peer.handshakeValidated()
                        && peer.seedLocked() && service.isPeerConnected(peer.playerId())) count++;
            }
            return count <= 4 ? count : -1;
        }
        // The guest has authoritative attendance only while the lobby roster exists.
        if (role == CoopConnectionRole.GUEST && !sessionState.lobbyReleased() && isGameplaySessionActive())
            return lobbyFlow.observedGuestPlayers(now);
        return -1;
    }

    @Override
    public void advance(float amount) {
        // During synchronous serialization, keep inbound messages queued. Cut expiry is driven
        // explicitly by saveSource. Reentrant frames cannot start a purchase or consume a result.
        if (closed || saveCut.active()) return;
        // Red-team A14: nothing below may take the pump down. An EveryFrameScript that throws is
        // removed by the engine, so one unhandled RuntimeException anywhere in the frame body -- or
        // one LinkageError from a mod-load skew that only shows up on a rarely-taken branch -- ends
        // the whole session silently, mid-game, with the world already half-synchronised. The frame
        // is the right granularity: a frame that fails part way through is recoverable (every
        // subsystem below is idempotent per frame and re-runs next frame), a dead pump is not.
        try {
            advanceFrame(amount);
        } catch (RuntimeException | LinkageError ex) {
            noteFrameFailure(ex);
        } finally {
            publishBrowserStatus();
        }
    }

    /**
     * Log-throttled record of a frame that threw. Rate-limited because the failure that reaches here
     * is by definition one this code did not anticipate, and an every-frame stack trace at 60 Hz is
     * how a log file becomes a gigabyte.
     */
    private void noteFrameFailure(Throwable ex) {
        frameFailureCount++;
        long now = clockMillis.getAsLong();
        if (now < nextFrameFailureLogAtMillis) {
            return;
        }
        nextFrameFailureLogAtMillis = now + FAILURE_LOG_INTERVAL_MILLIS;
        CoopLog.warn(CoopNetPump.class, "Coop pump frame failed (" + frameFailureCount
                + " total); the pump keeps running", ex);
    }

    /** How many frames have thrown out of the body; diagnostics and tests. */
    long frameFailureCount() {
        return frameFailureCount;
    }

    /**
     * One campaign frame, in wire order. Each stage returns the start time of the next
     * profiler section. No stage holds timestamps or deferred work across frames here.
     */
    private void advanceFrame(float amount) {
        long sectionStart = beginCampaignFrame(amount);
        sectionStart = updateConnectionsBeforeReceive(sectionStart);
        sectionStart = receiveMessagesAndUpdateLobby(sectionStart);
        sectionStart = advanceBattleAndCampaignTime(amount, sectionStart);
        sectionStart = synchronizeFleetsAndCheckpoints(amount, sectionStart);
        sectionStart = synchronizeCampaignWorld(sectionStart);
        finishCampaignFrame(sectionStart);
    }

    private long beginCampaignFrame(float amount) {
        // Open the transport budgets before the first flush, and isolate guest saves by session.
        service.beginFrame();
        if (service.role() == CoopConnectionRole.HOST) {
            CoopGuestSnapshotStore.bindSession(sessionState.sessionId());
        }
        profiler.beginFrame();
        CoopDebug.pollFrame();
        coop.debug.CoopOwnFleetProbe.INSTANCE.tickFromGlobal(clockMillis.getAsLong());
        CoopWiretap.pollFrame();
        streamClock.advance(amount, isSectorPausedForStream());
        linkQuality.noteFrame(clockMillis.getAsLong());
        return profiler.start();
    }

    private long updateConnectionsBeforeReceive(long sectionStart) {
        maybeRefuseForGameVersion();
        maybeStartFromSystemProperties();
        sectionStart = profiler.split(SECTION_CFG_PROPERTIES, sectionStart);
        maybeStartFromMemoryFlags();
        updateOpeningFlight();
        sectionStart = profiler.split(SECTION_CFG_MEMORY_FLAGS, sectionStart);
        service.flushOutbound();
        resendSnapshotsDroppedByQueueOverflow();
        sectionStart = profiler.split(SECTION_FLUSH_OUTBOUND_PRE, sectionStart);

        // Arm supervision before receiving LINK_STATUS, so a new session keeps its first reading.
        primaryRecovery.detectPeerDisconnect();
        processPeerDisconnectEvents(clockMillis.getAsLong());
        tickPeerReconnectGrace(clockMillis.getAsLong());
        syncLinkSupervisionArming();
        sectionStart = profiler.split(SECTION_DETECT_DISCONNECT, sectionStart);
        primaryRecovery.tickReconnect();
        sectionStart = profiler.split(SECTION_RECONNECT, sectionStart);
        tickPortMapper();
        sectionStart = profiler.split(SECTION_PORT_MAPPER, sectionStart);
        syncGuestInputBlocker();
        sectionStart = profiler.split(SECTION_GUEST_INPUT_BLOCKER, sectionStart);
        primaryRecovery.maybeSendSessionResumeRequest();
        lobbyAdmission.maybeSendLobbyHello();
        return profiler.split(SECTION_LOBBY_HELLO, sectionStart);
    }

    private long receiveMessagesAndUpdateLobby(long sectionStart) {
        drainInbound();
        reliableReceive.flushReliableAcks();
        drainDelayedGuestMessages();
        sectionStart = profiler.split(SECTION_DRAIN_INBOUND, sectionStart);
        assertMirrorEngagementShields();
        sectionStart = profiler.split(SECTION_MIRROR_SHIELDS, sectionStart);
        maybeSendHandshakeManifest();
        sectionStart = profiler.split(SECTION_HANDSHAKE_MANIFEST, sectionStart);
        maybeSendSeedLockRequest();
        handshakeFlow.applyDeferredSeedOffer();
        sectionStart = profiler.split(SECTION_SEED_LOCK_REQUEST, sectionStart);

        // Dialog priority and the release of the lobby both use the roster just received.
        tickDesyncDialog();
        if (!openingFlightPending) lobbyFlow.tickLobby();
        tickMarkDialog();
        sectionStart = profiler.split(SECTION_LOBBY, sectionStart);
        statistics.tickSessionStats(clockMillis.getAsLong());
        tickOptionsPolicy();
        return profiler.split(SECTION_OPTIONS_POLICY, sectionStart);
    }

    private long advanceBattleAndCampaignTime(float amount, long sectionStart) {
        maybeHoldPausedUntilSessionReady();
        sectionStart = profiler.split(SECTION_HOLD_PAUSED, sectionStart);
        // Battle entry/return changes the effective pause and releases fleet mirror freezes.
        tickBattleBridge();
        tickAllyBattle();
        sectionStart = profiler.split(SECTION_BATTLE_BRIDGE, sectionStart);
        syncSharedPause();
        maybeSendOptionsApplied();
        sectionStart = profiler.split(SECTION_SHARED_PAUSE, sectionStart);
        syncFastForwardLock();
        sectionStart = profiler.split(SECTION_TIME_FAST_FORWARD, sectionStart);
        if (!holdDebrisClock()) maybeApplyTimeSnapshot();
        sectionStart = profiler.split(SECTION_TIME_APPLY, sectionStart);
        if (!debrisClockHeld) tickClockReconciler(amount);
        sectionStart = profiler.split(SECTION_TIME_CLOCK_RECONCILE, sectionStart);
        maybeSendTimeSnapshot();
        return profiler.split(SECTION_TIME_SEND, sectionStart);
    }

    private long synchronizeFleetsAndCheckpoints(float amount, long sectionStart) {
        syncFleetMirror();
        sectionStart = profiler.split(SECTION_FLEET_MIRROR, sectionStart);
        drainFleetDatagrams();
        sectionStart = profiler.split(SECTION_FLEET_DATAGRAMS, sectionStart);
        // Apply this frame's samples before publishing the next local fleet snapshot.
        advanceMirrorMotion(amount);
        tickRespawnNotifier();
        sectionStart = profiler.split(SECTION_RESPAWN_NOTIFIER, sectionStart);
        maybeSendFleetSnapshot();
        sectionStart = profiler.split(SECTION_FLEET_SNAPSHOT_SEND, sectionStart);
        maybeSendGuestSnapshot();
        sectionStart = profiler.split(SECTION_GUEST_SNAPSHOT_SEND, sectionStart);
        tickSaveCheckpoint();
        sectionStart = profiler.split(SECTION_SAVE_CHECKPOINT, sectionStart);
        tickSessionLeaveWatchdog();
        tickNetFault();
        syncNpcReplication();
        sectionStart = profiler.split(SECTION_NPC_REPLICATION, sectionStart);
        tickNpcThreatWatcher();
        return profiler.split(SECTION_NPC_THREAT_WATCHER, sectionStart);
    }

    private long synchronizeCampaignWorld(long sectionStart) {
        syncBaseReplication();
        sectionStart = profiler.split(SECTION_BASE_REPLICATION, sectionStart);
        syncBarGeneration();
        sectionStart = profiler.split(SECTION_BAR_SUPPRESSOR, sectionStart);
        syncInteractionGate();
        sectionStart = profiler.split(SECTION_INTERACTION_GATE, sectionStart);
        debugDialogState();
        sectionStart = profiler.split(SECTION_DEBUG_DIALOG_STATE, sectionStart);
        syncCampaignReplicator();
        sectionStart = profiler.split(SECTION_REPLICATOR_SYNC, sectionStart);
        campaignReplicator.tickWorldDeltas();
        sectionStart = profiler.split(SECTION_REPLICATOR_WORLD_DELTAS, sectionStart);
        campaignReplicator.tickOrbitSync();
        sectionStart = profiler.split(SECTION_REPLICATOR_ORBIT_SYNC, sectionStart);
        campaignReplicator.tickPlayerRepSync();
        sectionStart = profiler.split(SECTION_REPLICATOR_REP_SYNC, sectionStart);
        campaignReplicator.tickNexerelinDiplomacySync();
        campaignReplicator.tickNexerelinOperationIntelSync();
        campaignReplicator.tickNexerelinGroundBattleSync();
        campaignReplicator.tickNexerelinCovertActionSync();
        careerChannel.tick(guestCut.active());
        nexCommandChannel.tick();
        // Detect acceptance while the vanished offer is still present in the host's board.
        campaignReplicator.tickBarAcceptance();
        sectionStart = profiler.split(SECTION_REPLICATOR_BAR_ACCEPT, sectionStart);
        campaignReplicator.tickBarPool();
        campaignReplicator.tickHostBountySync();
        sectionStart = profiler.split(SECTION_REPLICATOR_BAR_POOL, sectionStart);
        campaignReplicator.tickColonyLifecycle();
        sectionStart = profiler.split(SECTION_REPLICATOR_COLONY, sectionStart);
        campaignReplicator.tickColonyManagement();
        sectionStart = profiler.split(SECTION_REPLICATOR_COLONY_MGMT, sectionStart);
        campaignReplicator.tickColonyIncome();
        sectionStart = profiler.split(SECTION_REPLICATOR_COLONY_INCOME, sectionStart);
        campaignReplicator.tickExpeditionWarnings();
        sectionStart = profiler.split(SECTION_REPLICATOR_EXPEDITIONS, sectionStart);
        campaignReplicator.tickMarketSyncGate();
        synchronizeWeather();
        return profiler.split(SECTION_REPLICATOR_MARKET_GATE, sectionStart);
    }

    private void synchronizeWeather() {
        if (!isGameplaySessionActive()) {
            weatherSync.reset();
            return;
        }
        try {
            weatherSync.tick(sectorOrNull(), clockMillis.getAsLong());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop weather patch send skipped", ex);
        }
    }

    private void finishCampaignFrame(long sectionStart) {
        maybeSendPing();
        sectionStart = profiler.split(SECTION_PING, sectionStart);
        tickLinkSupervision();
        sectionStart = profiler.split(SECTION_LINK_SUPERVISION, sectionStart);
        service.flushOutbound();
        // A guest must flush the rejection before it can close the transport.
        tickTerminalStop();
        profiler.record(SECTION_FLUSH_OUTBOUND_POST, sectionStart);
        profiler.endFrame();
    }

    // ---- Phase 20.3: port mapper + connection doctor ----------------------------------------------

    /**
     * Starts the router mapping for a host port, once per session. Nothing touches the network until
     * the first {@link #tickPortMapper()}, so this is safe on the frame the host socket opens.
     *
     * <p><b>Both host start paths read the same JVM property.</b> {@code coop.portMapping} is a
     * launch-time setting, not a per-campaign one: a host started from the sector-memory flags (the
     * in-game control path) still reads {@code -Dcoop.portMapping} rather than looking for a memory
     * flag of its own. There is no second place to configure it, and adding one would mean two answers
     * to "will this host try UPnP".
     */
    private void startPortMapper(int port) {
        if (portMapper != null) {
            return;
        }
        boolean enabled = true;
        try {
            enabled = CoopNetStartupConfig.fromSystemProperties().portMappingEnabled();
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class,
                    "Unusable coop port-mapping property; attempting automatic mapping anyway", ex);
        }
        try {
            portMapper = portMapperFactory == null
                    ? CoopPortMapper.start(port, enabled, clockMillis)
                    : portMapperFactory.apply(port);
            portMapperReportLogged = false;
        } catch (RuntimeException | LinkageError ex) {
            portMapper = null;
            CoopLog.warn(CoopNetPump.class, "Coop port mapping could not start; the host is reachable"
                    + " only through whatever the router already allows", ex);
        }
    }

    /**
     * One slice of the mapping negotiation per frame, then the connection-doctor block exactly once,
     * when the mapper reports it has stopped trying. Cheap after that: {@code tick} on a finished
     * mapper is a switch that falls through to "no work left", and the report flag short-circuits.
     */
    private void tickPortMapper() {
        CoopPortMapper mapper = portMapper;
        if (mapper == null) {
            return;
        }
        try {
            mapper.tick(clockMillis.getAsLong());
            // Red-team B5: not once per session, once per distinct verdict. The mapping is renewed
            // for as long as the host runs, and a renewal can fail or repair it - after which the
            // log line and the intel page both still showed the verdict from the first minute of the
            // session. resultVersion() moves exactly when result() would read differently.
            long version = mapper.resultVersion();
            if (mapper.result().finished()
                    && (!portMapperReportLogged || version != lastPublishedPortMapperVersion)) {
                portMapperReportLogged = true;
                lastPublishedPortMapperVersion = version;
                CoopLog.infoNetworkReport(CoopNetPump.class,
                        CoopConnectionDoctor.hostReport(mapper.port(), mapper.result(),
                                lobbyAdmission.hasPassword(), service.peerCapacity()));
                // Phase 20.6: the same verdict, on the intel page, where a host can read it without
                // opening starsector.log.
                intelFeed.noteReachability(mapper.result());
            }
        } catch (RuntimeException | LinkageError ex) {
            // The mapper swallows its own failures, so reaching here means something structural.
            // Drop it rather than log every frame; the host stays reachable by manual forwarding.
            portMapper = null;
            CoopLog.warn(CoopNetPump.class, "Coop port mapper failed; giving up on automatic mapping", ex);
        }
    }

    /**
     * Permanently releases this game's composed runtime. The transport is borrowed: its owner sends
     * the final leave and calls {@code CoopNetService.shutdown()} separately before this operation.
     * A recoverable peer disconnect must not call close, because the same pump resumes that session.
     */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        primaryRecovery.close();
        inboundRouter.close();
        noticeDelivery.close();
        inboundSchedule.clear();
        reliableReceive.clear();
        peerLifecycle.clear();
        try { lobbyFlow.close(); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not close the outgoing lobby UI", ex);
        }
        // Release only this pump's callbacks. An old close must not clear a newer static owner.
        publicationReceipts=null;
        saveCheckpoint.setSender(null);
        saveCheckpoint.setResultReporter(null);
        saveCheckpoint.reset();
        coreUiHotkeys.close();
        lobbyAdmission.endSessionAdmission();
        interactionTargets.clear();
        resetNpcThreatWatchers();
        // The mod plugin sends its final leave and closes the transport separately. A pump owns
        // these composed game resources, not the socket's shutdown policy.
        try { battleBridge.close(); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not close the outgoing battle runtime", ex);
        }
        try { releaseMarketUiState(); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not release outgoing market UI state", ex);
        }
        try { careerChannel.releaseMining(); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not restore the outgoing campaign's mining settings", ex);
        }
        wiretap.close();
        shutdownPortMapper();
        shutdownSessionLeaveWatchdog();
        coop.debug.CoopOwnFleetProbe.clearBattleSource(battleProbeSource);
    }

    /** Stops the outgoing pump's daemon watchdog after the final leave has been sent. */
    public void shutdownSessionLeaveWatchdog() {
        CoopSessionLeaveWatchdog watchdog = leaveWatchdog;
        leaveWatchdog = null;
        leaveWatchdogArmed = false;
        if (watchdog == null) {
            return;
        }
        try {
            watchdog.stop();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not stop the session-leave watchdog", ex);
        }
    }

    /**
     * Releases the router mapping. Called from {@code CoopModPlugin.onGameLoad}, which is the only
     * teardown hook the engine gives a mod — there is no quit-to-menu or exit callback. A process that
     * exits without reaching it leaves the mapping to expire on its own: the lease
     * ({@link CoopPortMapper#LEASE_SECONDS}) is an hour, and both UPnP and NAT-PMP drop it then.
     */
    public void shutdownPortMapper() {
        CoopPortMapper mapper = portMapper;
        portMapper = null;
        portMapperReportLogged = false;
        if (mapper == null) {
            return;
        }
        try {
            mapper.shutdown();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop port mapper did not shut down cleanly", ex);
        }
    }

    /** Test seam: production talks to the real router; tests pass {@code CoopPortMapper::startOffline}. */
    void setPortMapperFactory(java.util.function.IntFunction<CoopPortMapper> factory) {
        this.portMapperFactory = factory;
    }

    /** Test-only read of the mapper the host start paths created. */
    CoopPortMapper portMapperForTest() {
        return portMapper;
    }

    /**
     * The Phase 31 game-version refusal, or null when this install may start a session.
     *
     * <p>One choke point for all three ways a session begins - the lobby that opens on a game load,
     * a new game started from the co-op New Game dialog, and a guest connect - because all three go
     * through {@link #maybeStartFromSystemProperties()} or {@link #maybeStartFromMemoryFlags()}, and
     * those two are the only places in the mod that call {@code startHost} or {@code connect}.
     * Gating them means no port is opened and no connection is attempted, which is stronger than
     * gating the lobby: {@code CoopSessionState.lobbyReleased} only decides when a session that is
     * already connected starts playing.
     */
    private coop.handshake.CoopGameVersionCheck.Result gameVersionRefusal() {
        coop.handshake.CoopGameVersionCheck.Result result;
        try {
            result = coop.handshake.CoopGameVersionCheck.remembered();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        return result != null && result.refuses() ? result : null;
    }

    /**
     * Says so, once, on the first campaign frame after a refused load: the doctor marker, the feed
     * line and the dialog, exactly as a wire reject would.
     *
     * <p>Deliberately not raised from {@code onApplicationLoad}, where the check runs: there is no
     * campaign UI at that point, and a dialog is the only surface a player actually reads. Waiting
     * for the first frame costs nothing, because {@link #gameVersionRefusal()} has already stopped
     * the two start paths below from doing anything.
     */
    private void maybeRefuseForGameVersion() {
        if (gameVersionRefusalRaised) {
            return;
        }
        coop.handshake.CoopGameVersionCheck.Result result = gameVersionRefusal();
        if (result == null) {
            return;
        }
        gameVersionRefusalRaised = true;
        CoopLog.error(CoopNetPump.class, result.mismatchMessage()
                + "; refusing to start a co-op session (no port opened, no connection attempted)");
        raiseDesyncDialog(result.rawReason(), coop.ui.CoopDesyncReason.Source.OTHER,
                desyncCorrelationId());
    }

    private void maybeStartFromSystemProperties() {
        if (gameVersionRefusal() != null) {
            return;
        }
        if (service.role() != CoopConnectionRole.NONE || startupConfigChecked) {
            return;
        }

        startupConfigChecked = true;
        CoopNetStartupConfig config;
        try {
            config = CoopNetStartupConfig.fromSystemProperties();
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Invalid coop networking JVM properties", ex);
            return;
        }
        if (!config.isPresent()) {
            return;
        }
        try {
            if (config.role() == CoopConnectionRole.HOST) {
                service.startHost(config.port());
                beginLocalRole(CoopConnectionRole.HOST);
                startPortMapper(config.port());
                CoopLog.info(CoopNetPump.class, "Coop host started from JVM property "
                        + CoopNetStartupConfig.HOST_PORT_PROPERTY + "=" + config.port());
            } else if (config.role() == CoopConnectionRole.GUEST) {
                beginLocalRole(CoopConnectionRole.GUEST);
                guestConnectHost = config.host();
                guestConnectPort = config.port();
                service.connect(config.host(), config.port());
                CoopLog.info(CoopNetPump.class, "Coop guest started from JVM properties "
                        + CoopNetStartupConfig.CONNECT_HOST_PROPERTY + "=" + config.host() + ", "
                        + CoopNetStartupConfig.CONNECT_PORT_PROPERTY + "=" + config.port());
            }
        } catch (RuntimeException ex) {
            reportStartupFailure(config, ex);
        }
    }

    /**
     * The socket would not open. Says so on screen instead of leaving the player on a campaign with
     * no lobby, no pause hold and a log line blaming the launch properties: {@code startHost} rolls
     * its own transport back and rethrows, so the only trace used to be that one misleading WARN
     * while the partner's connect loop retried forever against a closed port.
     */
    private void reportStartupFailure(CoopNetStartupConfig config, RuntimeException ex) {
        String what = config.role() == CoopConnectionRole.HOST
                ? "could not open the co-op host port " + config.port()
                : "could not start the co-op connection to " + config.host() + ":" + config.port();
        String detail = ex.getMessage() == null ? ex.toString() : ex.getMessage();
        CoopLog.error(CoopNetPump.class, "Coop " + what + "; no session will start", ex);
        raiseDesyncDialog(what + " (" + detail + "). Another program - often a game instance that has"
                        + " not finished shutting down - may already hold it. Free the port or pick"
                        + " another, then relaunch.",
                coop.ui.CoopDesyncReason.Source.OTHER, desyncCorrelationId());
    }

    /**
     * Takes the local role and settles this client's identity before anything is sent: a stable
     * player id (see {@link #adoptStableLocalPlayerId()}) has to be in place before it becomes the
     * transport's sender id and rides the first {@code LOBBY_HELLO}.
     */
    private void beginLocalRole(CoopConnectionRole role) {
        if (role == CoopConnectionRole.HOST) {
            sessionState.startHost(localPlayerName(CoopConnectionRole.HOST));
        } else {
            sessionState.startGuest(localPlayerName(CoopConnectionRole.GUEST));
        }
        adoptStableLocalPlayerId();
        service.setLocalSenderId(sessionState.localPlayerId());
        lobbyAdmission.resetHello();
        handshakeFlow.resetOutgoingRound();
    }

    /**
     * Replaces the per-process {@code UUID} with the one this save has used since its first coop
     * launch, minting and storing it when there is none.
     *
     * <p>Player id is the key of everything per-player that rides the save, and the Phase 21 stats
     * tally is where a per-launch id shows: {@code notePlayer} matches on id, so every reload — and
     * the documented rejoin-by-loading-the-autosave — appended a fresh column with zeroed counters
     * beside the old one, which kept the numbers and was never marked away. Never fatal: a save that
     * will not answer keeps the freshly minted id and the launch proceeds.
     */
    private void adoptStableLocalPlayerId() {
        try {
            String stored = storedLocalPlayerIdSupplier.get();
            if (stored != null && !stored.trim().isEmpty()) {
                String id = stored.trim();
                if (sessionState.role() == CoopConnectionRole.GUEST) {
                    try {
                        id = coop.seed.CoopGuestCopyIdentity.resolve(id);
                    } catch (java.io.IOException | RuntimeException ex) {
                        CoopLog.warn(CoopNetPump.class, "Could not read the local guest profile", ex);
                    }
                }
                sessionState.adoptLocalPlayerId(id);
                return;
            }
            localPlayerIdStore.accept(sessionState.localPlayerId());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not settle a stable local player id;"
                    + " this launch uses a fresh one", ex);
        }
    }

    /** The connecting dialog calls this only after the player chooses a separate guest seat. */
    boolean retryWithGuestCopyIdentity() {
        var target = service.guestTarget();
        if (target == null || sessionState.role() != CoopConnectionRole.GUEST
                || !sessionState.rejectTerminal() || sessionState.sessionId() != null
                || sessionState.remotePlayerId() != null
                || !CoopSessionState.HOST_ID_CONFLICT.equals(sessionState.rejectReason())) return false;
        try {
            String source = sessionState.localPlayerId();
            String saved = storedLocalPlayerIdSupplier.get();
            if (source == null || saved == null) return false;
            // Never rename a host fleet in place. A locally remembered guest
            // can retry only after the existing personal recovery path ran.
            String guestId = coop.seed.CoopGuestCopyIdentity.resolve(source);
            if (source.equals(guestId) || !guestId.equals(saved.trim())) return false;
            sessionState.startGuest(sessionState.localName());
            sessionState.adoptLocalPlayerId(guestId);
            lobbyFlow.resetLobbyState();
            lobbyAdmission.dropResetRound();
            handshakeFlow.resetOutgoingRound();
            service.setLocalSenderId(guestId);
            service.connect(target.host(), target.port());
            return true;
        } catch (java.io.IOException | RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Could not reopen the copied save as a separate guest", ex);
            return false;
        }
    }

    private void maybeStartFromMemoryFlags() {
        if (gameVersionRefusal() != null) {
            return;
        }
        if (service.role() != CoopConnectionRole.NONE) {
            return;
        }

        SectorAPI sector;
        try {
            sector = Global.getSector();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (sector == null) {
            return;
        }
        consumeMemoryFlags(sector.getMemoryWithoutUpdate());
    }

    /** The flag half of {@link #maybeStartFromMemoryFlags()}, separated so it can be driven in tests. */
    void consumeMemoryFlags(MemoryAPI memory) {
        boolean hosting = memory.contains(HOST_PORT_FLAG);
        boolean joining = memory.contains(CONNECT_HOST_FLAG) && memory.contains(CONNECT_PORT_FLAG);
        if (!hosting && !joining) {
            return;
        }
        // Read once, then clear, before anything can throw. Sector memory is serialized into the
        // save, and this method runs every frame while the role is NONE: a flag left standing made
        // "consumed" a lie twice over - a bind failure repeated the open/bind/close cycle at frame
        // rate behind a single WARN, and the flags re-fired on every later load of that save, so a
        // one-off console join silently redialled the recorded address months later.
        Object hostPortValue = hosting ? memory.get(HOST_PORT_FLAG) : null;
        Object connectHostValue = joining ? memory.get(CONNECT_HOST_FLAG) : null;
        Object connectPortValue = joining ? memory.get(CONNECT_PORT_FLAG) : null;
        memory.unset(HOST_PORT_FLAG);
        memory.unset(CONNECT_HOST_FLAG);
        memory.unset(CONNECT_PORT_FLAG);

        try {
            if (hosting) {
                int port = parsePort(hostPortValue, HOST_PORT_FLAG);
                service.startHost(port);
                beginLocalRole(CoopConnectionRole.HOST);
                // Same launch-time -Dcoop.portMapping property as the JVM-property path; see
                // startPortMapper for why there is no memory-flag equivalent.
                startPortMapper(port);
                CoopLog.info(CoopNetPump.class, "Coop host control consumed memory flag " + HOST_PORT_FLAG + "=" + port);
                return;
            }

            String host = String.valueOf(connectHostValue).trim();
            int port = parsePort(connectPortValue, CONNECT_PORT_FLAG);
            if (host.isEmpty()) {
                throw new IllegalArgumentException(CONNECT_HOST_FLAG + " is blank");
            }
            beginLocalRole(CoopConnectionRole.GUEST);
            guestConnectHost = host;
            guestConnectPort = port;
            service.connect(host, port);
            CoopLog.info(CoopNetPump.class,
                    "Coop guest control consumed memory flags " + CONNECT_HOST_FLAG + "=" + host
                            + ", " + CONNECT_PORT_FLAG + "=" + port);
        } catch (RuntimeException ex) {
            if (!memoryConfigWarningLogged) {
                CoopLog.warn(CoopNetPump.class, "Invalid coop networking memory flags", ex);
                memoryConfigWarningLogged = true;
            }
        }
    }

    private void updateOpeningFlight() {
        var sector = sectorOrNull();
        openingFlightPending = service.role() != CoopConnectionRole.NONE && !isGameplaySessionActive()
                && coop.newgame.CoopOpeningTutorial.waitsForLocalFlight(sector);
        if (openingFlightPending && !tutorialNoticeShown && sector.getCampaignUI() != null) {
            tutorialNoticeShown = true;
            sector.getCampaignUI().addMessage("联机连接已启动。请完成本地飞行教学，再进入加拉提亚联机大厅。");
        }
    }

    /**
     * Name this client announces in {@code LOBBY_HELLO}; it becomes {@link CoopPlayerInfo#name()} and
     * is what the presence indicator and the partner's mirror fleet are labelled with.
     *
     * <p>Resolution order: {@code -Dcoop.playerName}, then the local character's own name, then the
     * role literal. The character name is only readable once the sector exists, which it does at
     * every call site -- both {@code maybeStartFrom*} paths run from {@link #advance(float)}, i.e.
     * after the campaign is up. The result is not cached here; it is captured once by
     * {@code CoopSessionState.startHost/startGuest} at session start, which is the same moment.
     */
    String localPlayerName(CoopConnectionRole role) {
        String configured = configuredPlayerName();
        if (configured != null && !configured.trim().isEmpty()) {
            return configured.trim();
        }
        String characterName = characterNameSupplier.get();
        if (characterName != null && !characterName.trim().isEmpty()) {
            return characterName.trim();
        }
        return role == CoopConnectionRole.HOST ? "Host" : "Guest";
    }

    /**
     * The {@code coop.playerName} option, through the options store rather than
     * {@code System.getProperty}: that is what lets it be set from the settings file as well as from
     * a {@code -D}, on the same precedence every other coop option follows.
     */
    private static String configuredPlayerName() {
        try {
            return coop.config.CoopOptionsStore.system()
                    .raw(coop.config.CoopOptionsRegistry.PLAYER_NAME);
        } catch (RuntimeException | LinkageError ex) {
            // No engine settings surface (a unit test, a very early frame). The -D layer is still the
            // one that matters here, and it is readable without any of that.
            return System.getProperty(PLAYER_NAME_PROPERTY);
        }
    }

    /** Test seam: the production supplier reads the sector, which a unit test does not have. */
    void setCharacterNameSupplier(Supplier<String> supplier) {
        this.characterNameSupplier = Objects.requireNonNull(supplier, "characterNameSupplier");
    }

    private static String characterNameFromSector() {
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return "";
            }
            PersonAPI player = sector.getPlayerPerson();
            if (player == null) {
                return "";
            }
            String name = player.getNameString();
            return name == null ? "" : name.trim();
        } catch (Throwable ex) {
            return "";
        }
    }

    private int parsePort(Object value, String flagName) {
        int port;
        if (value instanceof Number number) {
            port = number.intValue();
        } else {
            port = Integer.parseInt(String.valueOf(value).trim());
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException(flagName + " must be in range 1..65535");
        }
        return port;
    }

    /**
     * Consumes peer-local transport drop edges. The primary peer remains on the proven V1 reconnect
     * state machine; secondary peers must never pause or clear the shared campaign when they blip.
     */
    private void processPeerDisconnectEvents(long now) {
        peerLifecycle.observeDisconnects(window -> {
            String playerId = window.playerId();
            battleBridge.observeDelegatedDrop(window.sessionId(), playerId, window.peerSessionId(), window.expiresAtMillis());
            if (window.remainingMillis(now) == 0L) return;
            lobbyFlow.markReconnecting(playerId, now, window.remainingMillis(now));
            pauseCoordinator.removeGuestIntent(playerId);
            CoopLog.warn(CoopNetPump.class, "Coop guest " + playerId
                    + " disconnected; its independent reconnect grace has "
                    + window.remainingMillis(now) + " ms remaining (attach generation "
                    + window.attachGeneration() + ")");
            postFeed(FEED_RECONNECT_WAIT, now, "联机：访客 " + playerId
                    + " 断线，正在等待其单独重连；其他玩家的会话继续。", FEED_WARN_COLOR);
        });
    }

    /** Expires only secondary peers whose saved lease and reconnecting status still match the window. */
    private void tickPeerReconnectGrace(long now) {
        peerLifecycle.expire(now, expired -> {
            String playerId = expired.playerId();
            long expiredAt = now;
            if (sessionState.remoteControlEnabled() && sessionState.independentGuestRecovery()) {
                try {
                    battleBridge.beforeHostGraceExpires(expired.sessionId(), playerId, expiredAt);
                } catch (RuntimeException | LinkageError failure) {
                    CoopLog.warn(CoopNetPump.class, "Retaining original battle receipts after peer expiry", failure);
                }
            }
            boolean rosterChanged = lobbyFlow.expirePeer(playerId, expiredAt);
            pauseCoordinator.removeGuestIntent(playerId);
            lobbyFlow.removeReportedProgress(playerId);
            playerFleetMirrorRegistry.removePeer(playerId);
            releasePeerInteractions(playerId);
            boolean stateRemoved = sessionState.removePeer(playerId);
            boolean linkRemoved = service.removePeerConnection(playerId, "per-peer reconnect grace expired");
            CoopLog.warn(CoopNetPump.class, "Coop expired only peer " + playerId
                    + " after its reconnect grace; session=" + stateRemoved + ", roster="
                    + rosterChanged + ", link=" + linkRemoved);
            postFeed(FEED_RECONNECT_ENDED, expiredAt, "联机：访客 " + playerId
                    + " 的重连期限已结束；其他玩家的共享会话未被结束。", FEED_WARN_COLOR);
        });
    }









    /**
     * Re-sends the snapshots the transport's outbound queue cap discarded (net-fix-7).
     *
     * <p>The cap drops the oldest coalescable message when a peer's socket has stopped draining, on
     * the reasoning that a superseded snapshot is the one thing whose loss changes nothing. That is
     * only true if the producer sends another one — and two of them will not. {@code NPC_FLEET_SET}
     * is suppressed while the roster's content hash is unchanged, and the bar pool's
     * {@code MISSION_POOL_SNAPSHOT} the same way, so a dropped copy stayed dropped until the roster
     * actually changed or the link reconnected. On the guest that reads as NPC fleets that are there
     * and should not be, or gone and should not be, for as long as the sector stays quiet.
     *
     * <p>The other coalescable types are genuinely periodic and heal themselves:
     * {@code TIME_SNAPSHOT}, {@code LINK_STATUS} and {@code STATE_DATAGRAM} are re-sent every few
     * frames. {@code PLAYER_REP_SNAPSHOT} is on a 30 s timer rather than a hash, which heals but
     * slowly, so it is pulled forward here too rather than left to drift for half a minute.
     */
    private void resendSnapshotsDroppedByQueueOverflow() {
        java.util.Set<CoopMessages.Type> dropped = service.drainOverflowDroppedSnapshotTypes();
        if (dropped.isEmpty()) {
            return;
        }
        for (CoopMessages.Type type : dropped) {
            switch (type) {
                case NPC_FLEET_SET -> {
                    npcFleetReplicator.forceResendSet();
                    overflowSnapshotResendsForced.add(type);
                }
                case MISSION_POOL_SNAPSHOT -> {
                    campaignReplicator.forceResendMissionPool();
                    overflowSnapshotResendsForced.add(type);
                }
                case PLAYER_REP_SNAPSHOT -> {
                    campaignReplicator.forceResendPlayerRepSnapshot();
                    overflowSnapshotResendsForced.add(type);
                }
                case NEX_DIPLOMACY_SNAPSHOT -> {
                    campaignReplicator.forceResendNexerelinDiplomacySnapshot();
                    overflowSnapshotResendsForced.add(type);
                }
                case NEX_OPERATION_INTEL_SNAPSHOT -> {
                    campaignReplicator.forceResendNexerelinOperationIntelSnapshot();
                    overflowSnapshotResendsForced.add(type);
                }
                case NEX_GROUND_BATTLE_SNAPSHOT -> {
                    campaignReplicator.forceResendNexerelinGroundBattleSnapshot();
                    overflowSnapshotResendsForced.add(type);
                }
                case NEX_COVERT_ACTION_SNAPSHOT -> {
                    campaignReplicator.forceResendNexerelinCovertActionSnapshot();
                    overflowSnapshotResendsForced.add(type);
                }
                default -> {
                    // TIME_SNAPSHOT, LINK_STATUS, STATE_DATAGRAM: the next tick sends another.
                }
            }
        }
        CoopLog.warn(CoopNetPump.class, "Coop outbound queue overflow discarded snapshot types "
                + dropped + "; forcing a resend of the ones whose producer suppresses unchanged"
                + " content, because for those the discarded copy was the only one");
    }

    // ---- Phase 20.2: in-session reconnect grace ---------------------------------------------------




















    /**
     * The only vocabulary an unproven peer may speak while a grace window is open: the resume
     * exchange itself, a lobby hello, and the heartbeat that keeps the half-open detector honest.
     * Deliberately a whitelist — a new message type must be argued into this window rather than fall
     * into it.
     *
     * <p>A new process can send a hello, but a live reservation requires proof of the old lease.
     */
    static boolean allowedDuringReconnectGrace(CoopMessages.Type type) {
        return CoopPrimaryRecoveryFlow.allowedDuringReconnectGrace(type);
    }

    /**
     * Of the messages that arrived over the <em>proven</em> pre-drop connection and were parked by
     * {@link #drainTerminalRejectsBeforeDrop()}, the ones still worth applying once the drop edge has
     * run (net-fix-2).
     *
     * <p>The rule is not "is it safe from a stranger" - these did not come from a stranger, they came
     * from the partner, before the link died. The rule is "did the drop edge already destroy what
     * this would have been applied to". {@code primaryRecovery.detectPeerDisconnect()} clears the session token,
     * rewinds the lobby round (hello/manifest/seed-lock flags, the outstanding password nonce), and
     * runs {@link #resetInteractionState()}. So:
     *
     * <ul>
     *   <li><b>Applied</b> - campaign deltas, events and snapshots. They describe the world, not this
     *   connection: a MARKET_TXN the partner made a frame before its router died is as true after the
     *   drop as before it, and dropping it is a silent divergence that survives the resume (the
     *   forced rebroadcast heals host-to-guest snapshot state only, and nothing at all heals
     *   guest-to-host events).</li>
     *   <li><b>Discarded</b> - INTERACTION_* and DIALOG_BEGIN, because resetInteractionState() has
     *   already released every claim they refer to and applying one re-creates the permanent
     *   "Remote player is interacting" lock that reset exists to clear; the lobby, handshake,
     *   seed-lock and resume vocabularies, because the drop edge rewound the round they belong to and
     *   the new connection runs its own; LINK_STATUS/PING/PONG and READY_STATE, which measure or
     *   describe a connection that no longer exists.</li>
     * </ul>
     *
     * <p>Enumerated in full, with no {@code default -> true}: a message type added later must be
     * argued onto this list rather than inherit a pass.
     */
    static boolean survivesTheDropEdge(CoopMessages.Type type) {
        return CoopPrimaryRecoveryFlow.survivesTheDropEdge(type);
    }





    /**
     * Guest-side hold. The guest's clock follows the host's {@code TIME_SNAPSHOT}, and there will be
     * no more of those until the link is back — so the last one is re-stamped as paused and the
     * every-frame re-apply that already exists becomes the hold. Reusing that path rather than adding
     * a second {@code setPaused} caller is what keeps the guest's own interaction-dialog exemption
     * (see {@link #maybeApplyTimeSnapshot()}) intact: with the reconnect dialog open, vanilla owns the
     * clock and pauses it anyway, and this is the backstop for the frames before it manages to open.
     */
    private void holdGuestClockForReconnect() {
        if (latestTimeSnapshot == null) {
            return;
        }
        latestTimeSnapshot = new CoopTimeLock.TimeSnapshot(
                true,
                false,
                latestTimeSnapshot.timestampMillis(),
                latestTimeSnapshot.campaignDay(),
                latestTimeSnapshot.sentAtMillis(),
                CoopHudState.HOLDER_RECONNECT);
    }

    /** Cancel the guest's still-priming jump when the connection that authorized play ends. */
    private void cancelPendingGuestTransverseJump() {
        if (service.role() != CoopConnectionRole.GUEST || !isSessionPlayable()) return;
        var sector = sectorOrNull();
        var fleet = sector == null ? null : sector.getPlayerFleet();
        if (fleet != null && !fleet.isInHyperspaceTransition()
                && fleet.getAbility(Abilities.TRANSVERSE_JUMP) instanceof FractureJumpAbility jump
                && jump.showProgressIndicator()) {
            jump.deactivate();
        }
    }

    /**
     * The forced full rebroadcast a resume owes the returning peer. It does not build a second
     * broadcast path: the session-start rebroadcast <em>is</em> the streaming edges in
     * {@link #syncNpcReplication()}, {@link #syncBaseReplication()}, {@link #syncBarGeneration()} and
     * {@link #syncCampaignReplicator()}, all gated on {@code service.isConnected()}. They already went
     * inactive on the drop, so the resume frame takes the active edge and everything — NPC set, base
     * set, bar/mission pool, faction relations, player rep snapshot, colony state — is re-sent from
     * scratch, and the two cadenced streams that are not edge-driven are pulled forward by hand.
     *
     * <p>The NPC and base flags are deliberately <em>not</em> cleared here any more: since a held drop
     * stopped being a session edge (see {@link #syncNpcReplication()}), clearing them would replay the
     * whole session start on the resume — a second {@code wiretap.sessionStarted()} with no matching
     * end, a wiped battle-result dedup set that lets a re-sent {@code BATTLE_RESULT} apply twice, and
     * on the guest the very spawner-suppression re-run this change exists to stop. The two resets the
     * host actually owes the returning peer are the two right below, which the start edge would have
     * called anyway.
     *
     * <p>The NPC replicator gets {@link CoopNpcFleetReplicator#rearmFullBroadcast()} rather than the
     * full {@link CoopNpcFleetReplicator#reset()} the start edge itself would call: a full reset also
     * unregisters the guest's presence with the vanilla fleet managers, and an unregistered guest is
     * exactly what lets those managers despawn the fleets around it. Presence must stay registered
     * through a resume.
     */
    private void forceFullRebroadcast(String returningPlayer) {
        // Reliable traffic can include a pre-resume recheck. The new connection
        // must earn its own verdict, even if it retained the same seat lease.
        if(service.role()==CoopConnectionRole.GUEST && guestCut.parked())
            guestCut.permitChallenge(false);
        barSuppressionArmed = false;
        npcFleetReplicator.rearmFullBroadcast();
        baseAuthority.reset();
        if (returningPlayer == null) {
            datagramInbox.resetStreams();
            datagramRedundancy.reset();
            lastSentRosterHash = "";
            pendingHostRosterRecipients.clear();
            rosterCache.reset();
            playerFleetMirrorRegistry.resetRosters();
        } else {
            // The other seats still have active transports and complete commander rosters.
            datagramInbox.resetSender(CoopMessages.wireToken(returningPlayer));
            playerFleetMirrorRegistry.resetForResume(returningPlayer);
            sendKnownPlayerRostersTo(returningPlayer);
            service.sendToPeerIfConnected(returningPlayer, CoopMessages.fleetRosterRequest(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong()));
        }
        // Phase 28 M2: the returning peer may have missed a policy change while it was gone, and
        // the resume broadcast the plan asks for is exactly this one line - the periodic comparison
        // in maybeSendOptionsSnapshot does the rest.
        lastSentOptionsVersion = -1;
        // ...and the returning guest owes the host a fresh acknowledgement of it.
        lastSentOptionsAppliedVersion = -1;
        // The returning guest's clock is frozen until the first snapshot lands, so it does not wait
        // out the 5 Hz cadence; the guest snapshot is cheap and re-establishes the save material.
        nextTimeSnapshotAtMillis = 0L;
        nextGuestSnapshotAtMillis = 0L;
        guestSnapshotParts.clear();
        // Phase 32 (red-team P0-1): the storage-unlock baseline and the commission first-poll are
        // once-per-session and the replicator is NOT torn down by a reconnect grace
        // (campaignReplicatorShouldBeActive keeps it alive), so nothing re-armed them. Both kept
        // polling into a dead link while the peer was away, burning their world-ledger entries on
        // sends that reached nobody. Re-arming them here is the same guarantee the base set and the
        // roster get one line up; the ledger refusal that would otherwise swallow the resend is
        // handled by the replicator's baseline emit path.
        campaignReplicator.rearmSessionBaselines();
    }



    /**
     * The peer's last word, dispatched before this frame acts on the drop that came with it (Phase 21
     * live smoke, wrong-seed guest).
     *
     * <p>A guest that rejects deterministically sends the reject and closes, so the bytes and the FIN
     * land in the same poll on this side. {@code primaryRecovery.detectPeerDisconnect()} runs before
     * {@link CoopInboundSchedule#drainCampaign()} for a reason that must not be undone - the drop edge has to open the
     * reconnect window before the resume request already sitting in the queue is dispatched, or a
     * returning guest is answered "no window is open" - so this cannot be a blanket pre-drain. It is
     * a whitelist of the three "here is why this is over" messages instead: everything else is put
     * aside in {@link CoopInboundSchedule} and reaches {@code drainInbound} in its original order, a few
     * lines later, exactly as before.
     *
     * <p>Dispatching them here rather than after the teardown is what makes the two logs match: the
     * session record is still whole, so {@code handleSeedLockReject} reads the same session id the
     * guest stamped on its own {@code [COOP-DOCTOR]} line, and the drop that follows is then judged
     * against a session the reject has already ended.
     */
    private void drainTerminalRejectsBeforeDrop() {
        inboundSchedule.drainTerminalRejectsBeforeDrop();
    }

    private void drainInbound() {
        inboundSchedule.drainCampaign();
        primaryRecovery.discardUnprovenAfterDrain();
    }

    private CoopNetService.Inbound freezeMissionClaimReceipt(CoopNetService.Inbound entry) {
        if (entry.message().type() != CoopMessages.Type.MISSION_CLAIM_REQUEST
                || entry.connectionProvenAtRead() != null) return entry;
        long generation = entry.connectionGeneration();
        boolean proof = admitsMissionClaimConnection(entry.message(), primaryRecovery.isPreDropProven(generation),
                generation, null);
        return new CoopNetService.Inbound(entry.message(), generation, proof);
    }

    /**
     * The peer's verdicts on a join; see {@link #drainTerminalRejectsBeforeDrop()}.
     *
     * <p>{@code HANDSHAKE_RESULT} carries both the accept and the reject - the distinction is in the
     * payload - so it is whitelisted whole rather than parsed here. Dispatching an accept a few lines
     * early costs nothing: it validates a handshake the drop is about to tear down anyway, exactly as
     * it would have from the ordinary drain.
     *
     * <p><b>{@code LOBBY_REJECT} is deliberately not on this list</b>, symmetrical as it would look.
     * The guest's answer to it is F5's: enter {@code REJECTED} <em>after</em> the drop edge has
     * rewound the lobby, so the reason survives on the HUD and {@code noteChannelConnected} rearms on
     * the next connection. Pulling it forward puts the rewind last, which wipes the reason the player
     * is owed. The seed and handshake rejects have no such ordering to protect - what they owe is a
     * doctor marker carrying the session id, and that only exists before the teardown.
     */
    static boolean isTerminalRejectType(CoopMessages.Type type) {
        return CoopMessageRoutingPolicy.isTerminalRejectType(type);
    }

    /**
     * Control/state messages whose handlers are safe to run on the COMBAT frame. Campaign actions
     * (including ENGAGE_GUEST and DIALOG_BEGIN) are deliberately left queued until the engine returns
     * to CAMPAIGN. BATTLE_TRANSITION is connection-scoped and not replayed across a replacement socket.
     */
    static boolean isCombatInboundType(CoopMessages.Type type) {
        return CoopMessageRoutingPolicy.isCombatInboundType(type);
    }

    private void drainCombatInbound() {
        if(sessionState.role()==CoopConnectionRole.NONE)return;
        try {
            service.beginFrame();
            primaryRecovery.detectPeerDisconnect();
            processPeerDisconnectEvents(clockMillis.getAsLong());
            tickPeerReconnectGrace(clockMillis.getAsLong());
            // No campaign dialog controller here. Only bounded connection control progresses.
            primaryRecovery.coordinator().tick(clockMillis.getAsLong());
            primaryRecovery.maybeSendSessionResumeRequest();
            boolean connectionOnly=battleBridge.connectionOnlyDrain();
            if(!connectionOnly && isGameplaySessionActive() && service.isConnected())drainCombatDatagrams();
            var drain = inboundSchedule.drainCombat(connectionOnly);
            service.diagnosticDeferred(drain.deferred());
            maybeSendPing();
            reliableReceive.flushReliableAcks();
            service.flushOutbound();
            if (drain.dispatched() > 0 && CoopDebug.diagnosticsEnabled()) {
                CoopLog.debug(CoopNetPump.class, "Coop combat inbound drain dispatched=" + drain.dispatched()
                        + " scannedDeferred=" + drain.scannedDeferred() + " polled=" + drain.polled()
                        + " deferred=" + drain.deferred());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop combat inbound drain failed; queued messages remain for"
                    + " campaign recovery", ex);
        } finally {
            publishBrowserStatus();
        }
    }

    /** Test read: messages the grace gate held and a resume then released (S4-I). */
    long graceBufferedReleasedForTest() {
        return primaryRecovery.graceBufferedReleased();
    }

    /** Test read: messages the grace gate held and then threw away (S4-I). */
    long graceBufferedDiscardedForTest() {
        return primaryRecovery.graceBufferedDiscarded();
    }

    /** Test read: how many messages are held at the gate right now (S4-I). */
    int graceBufferedPendingForTest() {
        return primaryRecovery.graceBufferedPending();
    }

    private boolean fromDifferentSession(CoopMessages.Message message) {
        String session = message.sessionId();
        return session != null && !session.isEmpty() && !session.equals(sessionState.sessionId());
    }

    private boolean admitReconnectControl(CoopMessages.Message message, long generation) {
        // A replacement may have been attached since this frame began. Establish its drop edge first.
        primaryRecovery.detectPeerDisconnect();
        processPeerDisconnectEvents(clockMillis.getAsLong());
        tickPeerReconnectGrace(clockMillis.getAsLong());
        if (!service.isCurrentInboundConnection(generation, message.senderId())) {
            service.diagnosticReconnect(message.senderId(), coop.util.CoopNetworkDiagnostics.Event.STALE_CONTROL);
            return false;
        }
        if (service.hasPendingSessionLeave(message.senderId(), sessionState.sessionId())) return false;
        if (matchingResumeSender(message)) return true;
        service.diagnosticReconnect(message.senderId(), coop.util.CoopNetworkDiagnostics.Event.SENDER_MISMATCH);
        return false;
    }

    private boolean matchingResumeSender(CoopMessages.Message message) {
        if (service.role() == CoopConnectionRole.HOST && message.type() == CoopMessages.Type.SESSION_RESUME_REQUEST) {
            try {
                return CoopMessages.parseResumePlayerId(message).equals(message.senderId());
            } catch (RuntimeException malformed) {
                return false;
            }
        }
        return service.role() != CoopConnectionRole.GUEST || !primaryRecovery.coordinator().guestReconnecting()
                || Objects.equals(sessionState.remotePlayerId(), message.senderId());
    }

    private void dispatchOneInbound(CoopNetService.Inbound entry) {
        var message = entry.message();
        long connectionGeneration = entry.connectionGeneration();
        Boolean missionClaimProven = entry.connectionProvenAtRead();
        if (CoopReconnectInbox.isControl(message.type()) && !admitReconnectControl(message, connectionGeneration))
            return;
        if (message.type() == CoopMessages.Type.SESSION_LEAVE
                && (service.sessionLeaveWasUnproven(message, connectionGeneration) || fromDifferentSession(message))) {
            service.consumedSessionLeave(message, connectionGeneration);
            return;
        }
        // A terminal message's frozen proof survives later failed replacement attempts. This is
        // deliberately only the exact leave receipt, never permission for its whole old generation.
        boolean preDropProven = (message.type() == CoopMessages.Type.MISSION_CLAIM_REQUEST
                    && Boolean.TRUE.equals(missionClaimProven))
                || primaryRecovery.isPreDropProven(connectionGeneration)
                || (CoopMessages.isReliableOneShot(message.type())
                    && isSecondaryPreDropProven(message, connectionGeneration))
                || (message.type() == CoopMessages.Type.SESSION_LEAVE
                    && service.sessionLeaveWasProven(message, connectionGeneration));
        logInbound(message);
        // Any inbound TCP message proves the peer's process is alive and its pump is running.
        // That is what lets the UDP-blocked rule tell "the network eats UDP" apart from "the peer
        // is in combat", where both transports go quiet together.
        linkQuality.noteInboundTcp(clockMillis.getAsLong());
        // Log-and-drop guard: handlers throw freely (missing payload fields, unknown enum values,
        // out-of-order lobby messages). Letting one escape kills EveryFrameScript.advance() and
        // with it the whole pump, so a version-skewed peer or a stray connection could take the
        // session down. One bad message is a bug to log, never a peer to disconnect (Phase 12b).
        long dispatchStart = profiler.start();
        // The lobby and resume adapters still need their scoped legacy field. A synchronous
        // nested drain must restore the outer receipt before it sends its own response.
        long previousGeneration = dispatchingConnectionGeneration;
        this.dispatchingConnectionGeneration = connectionGeneration;
        try {
            dispatchInbound(entry, preDropProven);
        } catch (RuntimeException | LinkageError ex) {
            // LinkageError too (red-team C9): a handler that reaches an engine class this build
            // does not have throws Error, not Exception, and the whole point of this guard is
            // that no single inbound message may take the pump down.
            CoopLog.warn(CoopNetPump.class, "Coop dropped malformed/unexpected message type="
                    + message.type() + " seq=" + message.seq(), ex);
        } finally {
            this.dispatchingConnectionGeneration = previousGeneration;
            if (message.type() == CoopMessages.Type.SESSION_LEAVE)
                service.consumedSessionLeave(message, connectionGeneration);
        }
        // Per-type so one expensive handler stands out in the summary rather than hiding inside
        // the aggregate drain cost. Runs on the throwing path too: the catch above swallows.
        profiler.record(SECTION_BY_MESSAGE_TYPE[message.type().ordinal()], dispatchStart);
    }

    private void dispatchOneInbound(CoopMessages.Message message, long connectionGeneration) {
        dispatchOneInbound(new CoopNetService.Inbound(message, connectionGeneration));
    }

    /**
     * A secondary's independent grace already records its proved outgoing generation and lease.
     * Only that tail survives: the replacement's new generation cannot inherit its membership.
     */
    private boolean isSecondaryPreDropProven(CoopMessages.Message message, long generation) {
        return peerLifecycle.provesTail(message, generation, clockMillis);
    }

    /** Claims are non-reliable, but still need this exact socket's proof or its frozen tail. */
    private boolean admitsMissionClaimConnection(CoopMessages.Message message, boolean preDropProven,
            long connectionGeneration, Boolean receiptProven) {
        if (service.role() != CoopConnectionRole.HOST) return false;
        // A captured false cannot inherit this same socket's later resume proof.
        if (receiptProven != null) return receiptProven;
        return preDropProven || isSecondaryPreDropProven(message, connectionGeneration)
                || service.isPeerConnectionProven(connectionGeneration, message.senderId());
    }

    private void dispatchInbound(CoopNetService.Inbound entry, boolean preDropProven) {
        var message = entry.message();
        long generation = entry.connectionGeneration();
        if (!primaryRecovery.admitDuringGrace(message, preDropProven, generation)) return;
        if (message.type() == CoopMessages.Type.MISSION_CLAIM_REQUEST
                && !admitsMissionClaimConnection(message, preDropProven, generation, entry.connectionProvenAtRead())) return;
        if (CoopMessages.isReliableOneShot(message.type())
                && !reliableReceive.admitOneShot(message, preDropProven)) return;
        inboundRouter.dispatch(message.type(), entry);
    }

    // Kept for the historical admission fixture that supplies a precomputed grace proof.
    private void dispatchInbound(CoopMessages.Message message, boolean preDropProven, long generation,
                                 Boolean receiptProven) {
        dispatchInbound(new CoopNetService.Inbound(message, generation, receiptProven), preDropProven);
    }

    private void handleLobbyHello(CoopMessages.Message message) {
        // A frame can cross a deadline while processing inbound messages.
        if (sessionState.role() == CoopConnectionRole.HOST) {
            processPeerDisconnectEvents(clockMillis.getAsLong());
            tickPeerReconnectGrace(clockMillis.getAsLong());
            primaryRecovery.coordinator().tick(clockMillis.getAsLong());
        }
        lobbyAdmission.handleLobbyHello(message);
    }
    private void handleLobbyChallenge(CoopMessages.Message message){lobbyAdmission.handleLobbyChallenge(message);}
    private void handleLobbyAccept(CoopMessages.Message message){lobbyAdmission.handleLobbyAccept(message);}
    private void handleLobbyReject(CoopMessages.Message message){lobbyAdmission.handleLobbyReject(message);}
    private void handleReadyState(CoopMessages.Message message){lobbyFlow.handleReadyState(message);}
    private void handleLobbyStatus(CoopMessages.Message message){lobbyFlow.handleLobbyStatus(message);}

    private void handleSessionResumeAccept(CoopMessages.Message message){primaryRecovery.handleSessionResumeAccept(message);}
    private void handleSessionResumeReject(CoopMessages.Message message){primaryRecovery.handleSessionResumeReject(message);}

    private CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> createInboundRouter() {
        var router = new CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound>(
                CoopMessages.Type.class, entry -> {
                    if (!isGameplaySessionActive()) warnPreSessionCampaign(entry.message());
                });
        registerLobbyAndSessionRoutes(router);
        registerTransportRoutes(router);
        registerCampaignRoutes(router);
        registerBattleRoutes(router);
        return router;
    }

    private void registerLobbyAndSessionRoutes(CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> router) {
        registerInboundMessage(router, CoopMessages.Type.LOBBY_HELLO, this::handleLobbyHello);
        registerInboundMessage(router, CoopMessages.Type.LOBBY_CHALLENGE, this::handleLobbyChallenge);
        registerInboundMessage(router, CoopMessages.Type.LOBBY_ACCEPT, this::handleLobbyAccept);
        registerInboundMessage(router, CoopMessages.Type.LOBBY_REJECT, this::handleLobbyReject);
        registerInboundMessage(router, CoopMessages.Type.HANDSHAKE_MANIFEST, this::handleHandshakeManifest);
        registerInboundMessage(router, CoopMessages.Type.HANDSHAKE_RESULT, this::handleHandshakeResult);
        registerInboundMessage(router, CoopMessages.Type.SEED_LOCK_REQUEST, this::handleSeedLockRequest);
        registerInboundMessage(router, CoopMessages.Type.SEED_LOCK_ACK, this::handleSeedLockAck);
        registerInboundMessage(router, CoopMessages.Type.SEED_LOCK_REJECT, this::handleSeedLockReject);
        registerInboundMessage(router, CoopMessages.Type.READY_STATE, this::handleReadyState);
        registerInboundMessage(router, CoopMessages.Type.LOBBY_STATUS, this::handleLobbyStatus);
        registerInboundMessage(router, CoopMessages.Type.OPTIONS_SNAPSHOT, this::handleOptionsSnapshot);
        registerInboundMessage(router, CoopMessages.Type.OPTIONS_APPLIED, this::handleOptionsApplied);
        registerInboundMessage(router, CoopMessages.Type.SESSION_LEAVE, this::handleSessionLeave);
        registerInboundMessage(router, CoopMessages.Type.SESSION_RESUME_REQUEST, message -> {
            if (mayAnswerUnprovenPeer(message.type())) primaryRecovery.handleSessionResumeRequest(message);
        });
        registerInboundMessage(router, CoopMessages.Type.SESSION_RESUME_ACCEPT, this::handleSessionResumeAccept);
        registerInboundMessage(router, CoopMessages.Type.SESSION_RESUME_REJECT, this::handleSessionResumeReject);
    }

    private void registerTransportRoutes(CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> router) {
        registerInboundMessage(router, CoopMessages.Type.PING, message -> {
            if (mayAnswerUnprovenPeer(message.type())) sendPong(message);
        });
        registerInboundMessage(router, CoopMessages.Type.PONG, this::handlePong);
        registerInboundMessage(router, CoopMessages.Type.STALL_NOTICE, this::handleStallNotice);
        registerInboundMessage(router, CoopMessages.Type.LINK_STATUS, this::handleLinkStatus);
        router.register(CoopMessages.Type.RELIABLE_ACK, entry ->
                reliableReceive.receiveAck(entry.message(), entry.connectionGeneration()));
        registerInboundMessage(router, CoopMessages.Type.STATE_DATAGRAM, message -> {
            if (isGameplaySessionActive()) datagramInbox.receiveCampaign(CoopMessages.parseStateDatagram(message));
        });
    }

    private void registerCampaignRoutes(CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> router) {
        registerInboundMessage(router, CoopMessages.Type.TIME_SNAPSHOT, this::handleTimeSnapshot);
        registerInboundMessage(router, CoopMessages.Type.PAUSE_INTENT, this::handlePauseIntent);
        registerInboundMessage(router, CoopMessages.Type.INTERACTION_CLAIM, this::handleInteractionClaim);
        registerInboundMessage(router, CoopMessages.Type.INTERACTION_ACCEPT, this::handleInteractionAccept);
        registerInboundMessage(router, CoopMessages.Type.INTERACTION_REJECT, this::handleInteractionReject);
        registerInboundMessage(router, CoopMessages.Type.INTERACTION_RELEASE, this::handleInteractionRelease);
        registerInboundMessage(router, CoopMessages.Type.NPC_FLEET_SET, this::handleNpcFleetSet);
        registerInboundMessage(router, CoopMessages.Type.BASE_SET, this::handleBaseSet);
        registerInboundMessage(router, CoopMessages.Type.GUEST_SNAPSHOT, this::handleGuestSnapshot);
        registerInboundMessage(router, CoopMessages.Type.SAVE_CUT_REQUEST, this::answerSaveCut);
        registerInboundMessage(router, CoopMessages.Type.SAVE_CUT_REPLY, ignored -> { });
        registerInboundMessage(router, CoopMessages.Type.SAVE_CHECKPOINT, this::handleSaveCheckpoint);
        registerInboundMessage(router, CoopMessages.Type.SAVE_CHECKPOINT_RESULT, this::handleSaveCheckpointResult);
        registerInboundMessage(router, CoopMessages.Type.RESPAWN_PLAYER, this::handleRespawnPlayer);
        registerInboundMessage(router, CoopMessages.Type.FLEET_ROSTER_REQUEST, this::handleFleetRosterRequest);
        registerInboundMessage(router, CoopMessages.Type.FLEET_ROSTER, this::handleFleetRoster);
        registerInboundMessage(router, CoopMessages.Type.SESSION_STATS, statistics::handleSessionStats);
        registerInboundMessage(router, CoopMessages.Type.SHIP_LOST, statistics::handleShipLost);
        registerInboundMessage(router, CoopMessages.Type.HYPERSPACE_WEATHER, message -> {
            if (isGameplaySessionActive()) weatherSync.handle(message, sectorOrNull());
        });
        router.register(CoopMessages.Type.CAREER, this::handleCareerReceipt);
        registerInboundMessage(router, CoopMessages.Type.NEX_COMMAND, message -> nexCommandChannel.handle(message));
        registerInboundMessage(router, CoopMessages.Type.MARK, message -> {
            if (isGameplaySessionActive()) markService.applyInbound(message);
            else warnPreSessionCampaign(message);
        });
        for (var type : campaignReplicator.inboundTypes()) registerInboundMessage(router, type, this::handleCampaignInbound);
    }

    private void registerBattleRoutes(CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> router) {
        router.register(CoopMessages.Type.BATTLE_RESULT, this::handleBattleResult);
        registerInboundMessage(router, CoopMessages.Type.ALLY_BATTLE_JOIN, this::handleAllyBattleJoin);
        registerInboundMessage(router, CoopMessages.Type.ALLY_BATTLE_RESULT, this::routeAllyBattleResult);
        for (var type : battleBridge.inboundTypes()) router.register(type, this::handleBattleMessage);
    }

    private void handleCareerReceipt(CoopNetService.Inbound receipt) {
        var message = receipt.message();
        CoopCareerCutTrace.wire("DISPATCH",message,receipt.connectionGeneration(),-1,message.senderId());
        careerChannel.handle(message, () -> service.isPeerConnectionProven(receipt.connectionGeneration(), message.senderId()));
    }

    private void routeAllyBattleResult(CoopMessages.Message message) {
        if (isGameplaySessionActive() && battleBridge.relayDelegatedControl(message)) return;
        handleAllyBattleResult(message);
    }

    private static void registerInboundMessage(CoopInboundRouter<CoopMessages.Type, CoopNetService.Inbound> router,
                                               CoopMessages.Type type, Consumer<CoopMessages.Message> handler) {
        router.register(type, receipt -> handler.accept(receipt.message()));
    }

    private void handleCampaignInbound(CoopMessages.Message message) {
        if (!isGameplaySessionActive()) { warnPreSessionCampaign(message); return; }
        campaignReplicator.handle(message);
    }

    private void warnPreSessionCampaign(CoopMessages.Message message) {
        if (!preSessionCampaignDropWarned) {
            preSessionCampaignDropWarned = true;
            CoopLog.warn(CoopNetPump.class, "Coop ignoring pre-session campaign message type=" + message.type());
        }
    }

    private final class HandshakePort implements CoopHandshakeFlow.Port {
        public long dispatchGeneration() { return dispatchingConnectionGeneration; }
        public String admittedPlayerId(long generation) { return lobbyAdmission.admittedPlayerId(generation); }
        public String registeredHostPeerId(CoopMessages.Message message) {
            return lobbyAdmission.registeredHostPeerId(message);
        }
        public void replyToInboundConnection(CoopMessages.Message inbound, CoopMessages.Message reply) {
            CoopNetPump.this.replyToInboundConnection(inbound, reply);
        }
        public void log(String direction, CoopMessages.Message message) { CoopNetPump.this.log(direction, message); }
        public String desyncCorrelationId() { return CoopNetPump.this.desyncCorrelationId(); }
        public void noteDesync(String reason, coop.ui.CoopDesyncReason.Source source, String correlationId) {
            CoopNetPump.this.noteDesync(reason, source, correlationId);
        }
        public void resetCheckpointHistory() { saveCheckpoint.reset(); clearGuestCut(); }
        public void removeLobbyPeer(String peerId) { lobbyFlow.removeRejectedPeer(peerId); }
        public void postWarning(String key, long now, String message) { postFeed(key, now, message, FEED_WARN_COLOR); }
        public java.util.Optional<coop.session.CoopPeerReconnectGraceRegistry.Window> completeResumeWithRotatedLease(
                String peerId, String sessionId, String oldLease, String newLease, long acceptedAt) {
            return peerLifecycle.registry().completeResumeWithRotatedLease(peerId, sessionId, oldLease, newLease, acceptedAt);
        }
    }

    private void maybeSendHandshakeManifest() { handshakeFlow.maybeSendHandshakeManifest(); }



    // ---- Phase 20.4: optional lobby password -----------------------------------------------------

    /** Proof responses belong to this socket, including an unproven duplicate player ID. */
    private void replyToInboundConnection(CoopMessages.Message inbound, CoopMessages.Message reply) {
        service.sendToConnection(dispatchingConnectionGeneration, inbound.senderId(), reply);
    }



    /** Test seam: the password is a launch property everywhere else. */
    void setLobbyPasswordForTest(String password) {
        lobbyAdmission.setPasswordForTest(password);
    }

    /** Test seam: the save's persistent data everywhere else. See {@link #adoptStableLocalPlayerId()}. */
    void setLocalPlayerIdStoreForTest(Supplier<String> reader, Consumer<String> writer) {
        this.storedLocalPlayerIdSupplier = reader == null ? () -> "" : reader;
        this.localPlayerIdStore = writer == null ? id -> { } : writer;
    }

    private void handleHandshakeManifest(CoopMessages.Message message) { handshakeFlow.handleHandshakeManifest(message); }


    private void maybeSendSeedLockRequest() { handshakeFlow.maybeSendSeedLockRequest(); }









    private void handleHandshakeResult(CoopMessages.Message message) {
        String previous=sessionState.sessionId();
        handshakeFlow.handleHandshakeResult(message);
        if(service.role()==CoopConnectionRole.GUEST && sessionState.handshakeValidated()
                && !java.util.Objects.equals(previous,sessionState.sessionId())){
            latestTimeSnapshot=null;
            lastReconciledTimeSnapshot=null;
        }
    }

    private void handleSeedLockRequest(CoopMessages.Message message) { handshakeFlow.handleSeedLockRequest(message); }




    private void handleSeedLockAck(CoopMessages.Message message) { handshakeFlow.handleSeedLockAck(message); }

    private void handleSeedLockReject(CoopMessages.Message message) { handshakeFlow.handleSeedLockReject(message); }

    private void handleTimeSnapshot(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        latestTimeSnapshot = CoopTimeLock.fromMessage(message);
    }

    /**
     * <b>Phase 20 M6 latency audit — the hold has no deadline, and that is the design.</b> The one
     * failure a slow handshake could produce here would be a timeout that gave up on the hold and let
     * the host's clock run while the guest was still negotiating; at 200 ms RTT with 2% loss the
     * lobby/handshake/seed-lock exchange is several round trips of TCP with retransmits, so any fixed
     * budget would eventually be the thing that broke. There is no such budget: the predicate is
     * purely {@code role != NONE && !isGameplaySessionActive()}, evaluated every frame, and the only
     * exit is the session actually becoming active. A handshake that never completes leaves the host
     * paused forever, which is the correct outcome — there is no public clock setter and no drivable
     * fast-advance, so campaign time the guest missed cannot be given back.
     *
     * <p><b>The counterpart risk — the hold outliving its reason — is what the live QA caught
     * (finding F2).</b> The old comment claimed the hold could not become a permanent pause intent
     * because {@link #syncHostSharedPause()} seeds {@code hostPauseIntent} from whatever it observes
     * on the first active frame. That seeding was the bug: the thing it observed was <em>this
     * method's own {@code setPaused(true)}</em>, so the moment the session went live the hold was
     * promoted to "the host player pressed pause" and nothing but a key press could clear it. On a
     * fresh start that merely cost the host one keystroke; after a reconnect-grace expiry and a
     * lobby rejoin it stranded a live session paused with no player able to say why.
     *
     * <p>So the hold is now <em>owned</em>: {@link #coopHoldPaused} records that this pump, not the
     * player, put the clock where it is, and the release in {@code syncHostSharedPause} both skips
     * the intent seeding and lets {@code effectivePaused} unpause the sector. A pause the pump did
     * not apply is never claimed and therefore never released — a host who paused before hosting, or
     * a vanilla auto-pause, still owns its own pause across the whole hold.
     *
     * <p><b>Guest half (finding F3).</b> Solo play is not supported (mod enabled = coop rules), and a
     * guest between sessions was the one client still free-running: during the host's 95 s hold the
     * guest's clock ran 1.4 game-days ahead and the Phase 7c reconciler had to slew it back after the
     * rejoin. It holds on the same terms now, with one exemption that is not negotiable: never force
     * {@code setPaused} while an interaction dialog is open. That is the memory rule behind the
     * blank-options trade-tab freeze, and it covers the reconnect dialog too — that dialog is itself
     * an interaction dialog, so vanilla is already pausing the game while it is up.
     */
    private void maybeHoldPausedUntilSessionReady() {
        // Hold the local clock from the moment this client takes a coop role until the session is
        // fully established (peer connected + handshake validated + seed lock done). Otherwise time
        // advances during the multi-second connect and the two campaigns start days apart; there is
        // no public clock-setter or drivable fast-advance to let either side catch up afterwards, so
        // we prevent the gap instead of closing it. Once the session is active the hold is released
        // and the host's normal pause/unpause mirrors to the guest.
        CoopConnectionRole role = service.role();
        // Phase 21: isSessionPlayable(), not isGameplaySessionActive(). The lobby sits between "the
        // session exists" and "the players agreed to start it", and the hold is what keeps the world
        // still for it. Everything else - state streams, BASE_SET, fleet mirrors, TIME_SNAPSHOT -
        // keeps its old predicate on purpose: that traffic is how the guest reaches the phase where
        // it is allowed to press Ready at all.
        if (role == CoopConnectionRole.NONE || isSessionPlayable() || openingFlightPending) {
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            if (role == CoopConnectionRole.GUEST && isGuestAnyInteractionDialogOpen()) {
                // Vanilla owns the clock while a dialog is up and pauses it anyway; forcing pause
                // underneath one is what froze the guest's station dialog with no options.
                return;
            }
            if (sector.isPaused()) {
                // Either our own hold from an earlier frame, or somebody else's pause. Both mean
                // there is nothing to do; the ownership flag already says which it is.
                return;
            }
            sector.setPaused(true);
            if (!coopHoldPaused) {
                coopHoldPaused = true;
                CoopLog.info(CoopNetPump.class, "Coop " + role
                        + " holding the campaign paused: no gameplay session is active"
                        + " connectionState=" + sessionState.connectionState()
                        + " handshakeValidated=" + sessionState.handshakeValidated()
                        + " lobbyReleased=" + sessionState.lobbyReleased()
                        + " gameplaySessionActive=" + isGameplaySessionActive());
            }
        } catch (RuntimeException | LinkageError ex) {
            // No active sector yet (e.g. still on a menu); nothing to pause.
        }
    }

    /**
     * The other half of {@link #maybeHoldPausedUntilSessionReady()}: the session is live, so the
     * pump's own hold is over. Clears the ownership flag and reports whether this frame is the one
     * that ended it, which is what tells the host's shared-pause seeding not to mistake the hold for
     * a pause the player asked for.
     *
     * <p>Deliberately does not touch the clock itself. On the host the release is
     * {@code setPaused(effectivePaused)} in {@link #syncHostSharedPause()}, which is the one place
     * allowed to drive that clock; on the guest it is the host's {@code TIME_SNAPSHOT}, re-applied
     * every frame by {@link #maybeApplyTimeSnapshot()}. Unpausing the guest here instead would let it
     * run for the 0-200 ms before the first snapshot lands — the exact free-running the guest hold
     * exists to stop.
     */
    private boolean consumeCoopHoldRelease() {
        if (!coopHoldPaused || pauseCoordinator.reconnectHold()) {
            // A reconnect window is the other reason coop holds the clock, and on the host the
            // session stays active right through it — so "the session is live" is not on its own
            // enough to say the hold is over.
            return false;
        }
        coopHoldPaused = false;
        CoopLog.info(CoopNetPump.class, "Coop " + service.role()
                + " releasing its pause hold: the gameplay session is active");
        return true;
    }

    /**
     * Claims the pause a reconnect window is about to put on the clock (Phase 20 live QA, F2). The
     * window's hold is coop's, exactly like the no-session hold, and it has to be recorded as such
     * <em>before</em> it is applied: after an expiry the sector is left paused by it, the no-session
     * hold then finds the clock already stopped and applies nothing, and without this claim nothing
     * would remember whose pause it is. That is the live path that stranded a rejoined session paused
     * with {@code hostIntent=true} and no player able to say why.
     *
     * <p>A clock that is <em>already</em> paused when the window opens is deliberately not claimed:
     * that pause belongs to the player (or to vanilla), and coop must not release what it did not
     * take.
     */
    private void claimCoopPauseHoldForReconnect() {
        if (coopHoldPaused) {
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null || sector.isPaused()) {
                return;
            }
            coopHoldPaused = true;
        } catch (RuntimeException | LinkageError ex) {
            // No sector to hold; the window still runs, there is just no clock to own.
        }
    }

    /**
     * Phase 11 shared pause. Dispatches by role each frame while the session is active:
     * <ul>
     *   <li><b>Host:</b> capture the host's own (vanilla) pause edges as {@code hostPauseIntent},
     *   compute {@code effectivePaused} as the OR of host/guest/combat intents, and apply it to the
     *   sector clock. The Phase 7 {@code TIME_SNAPSHOT} then carries that pause to the guest.</li>
     *   <li><b>Guest:</b> derive the local intent from any open vanilla-blocking screen (plus the
     *   pause-key intent flipped by {@code CoopCampaignInputBlocker}) and forward it to the host via
     *   {@code PAUSE_INTENT} when it changes. The guest never drives {@code setPaused} from its own
     *   intent; its clock follows the host snapshot.</li>
     * </ul>
     */
    private void syncSharedPause() {
        // Phase 21 gate: while the lobby is open the shared-pause machinery stays parked. The clock
        // is held by the owned hold above, and running the intent exchange here would let the guest's
        // own lobby dialog (a blocking screen) publish a PAUSE_INTENT for a world nobody is playing
        // yet. resetSharedPauseState() is safe to reach every lobby frame: it early-returns as soon
        // as there is nothing to clear, and it sends nothing in any case.
        if (!isSessionPlayable()) {
            resetSharedPauseState();
            return;
        }
        if (service.role() == CoopConnectionRole.HOST) {
            syncHostSharedPause();
        } else if (service.role() == CoopConnectionRole.GUEST) {
            // The guest's clock is the host snapshot's to drive; all the release does here is stop
            // this pump from re-asserting the hold (see consumeCoopHoldRelease).
            consumeCoopHoldRelease();
            syncGuestSharedPauseIntent();
        }
    }

    /**
     * The host-side contact watcher calls this before sending ENGAGE_GUEST. Pause immediately rather
     * than waiting for the guest's screen-pause packet to make the network round trip: otherwise the
     * campaign can keep advancing through the exact window in which vanilla may auto-resolve contact.
     * The hold is later transferred to the observed guest screen or battle state, and has a 30 s
     * timeout for a missing/unopenable guest dialog.
     */
    private boolean beginEncounterHandoffHold(long nowMillis) {
        return beginEncounterHandoffHold(sessionState.remotePlayerId(), nowMillis);
    }

    private boolean beginEncounterHandoffHold(String player, long nowMillis) {
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                CoopLog.warn(CoopNetPump.class,
                        "Coop encounter handoff hold could not find a current sector; not advertising held clock");
                return false;
            }
            boolean wasPaused = sector.isPaused();
            boolean capturedExternalPause = pauseCoordinator.beginEncounterHandoffHold(player, wasPaused, nowMillis);
            if (capturedExternalPause) {
                // The pause was already visible in the engine but absent from the coordinator. Capture
                // it before the temporary hold can make effectivePaused() true.
                CoopLog.info(CoopNetPump.class,
                        "Coop preserved a pre-existing external campaign pause during encounter handoff");
            }
            if (!wasPaused) {
                sector.setPaused(true);
            }
            // Mark the pause as already applied so the normal edge detector does not misclassify this
            // owned safety hold as a manual host pause and leave it latched after the hold transfers.
            hostEffectivePauseApplied = true;
            pauseCoordinator.setObservedPaused(true);
            CoopLog.info(CoopNetPump.class,
                    "Coop armed encounter handoff pause hold before ENGAGE_GUEST");
            return true;
        } catch (RuntimeException | LinkageError ex) {
            pauseCoordinator.setEncounterHandoffHold(false, nowMillis);
            CoopLog.warn(CoopNetPump.class,
                    "Coop encounter handoff hold could not pause immediately; cleared the temporary hold", ex);
            return false;
        }
    }

    private void syncHostSharedPause() {
        SectorAPI sector;
        try {
            sector = Global.getSector();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (sector == null) {
            return;
        }
        try {
            if (pauseCoordinator.encounterHandoffHold()) {
                peerThreatWatchers.forEach((player,watcher) -> {
                    long expired = watcher.expiredCommissionHandoff(sector);
                    if (expired != Long.MIN_VALUE) pauseCoordinator.cancelEncounterHandoff(player,expired);
                });
            }
            CoopSharedPauseCoordinator.EncounterHandoffRelease handoffRelease =
                    pauseCoordinator.advanceEncounterHandoffHold(nowMillis(),
                            CoopSharedPauseCoordinator.ENCOUNTER_HANDOFF_HOLD_TIMEOUT_MILLIS);
            if (handoffRelease != CoopSharedPauseCoordinator.EncounterHandoffRelease.NONE) {
                String message = "Coop encounter handoff pause hold released reason=" + handoffRelease;
                if (handoffRelease == CoopSharedPauseCoordinator.EncounterHandoffRelease.TIMEOUT) {
                    CoopLog.warn(CoopNetPump.class, message
                            + "; no guest dialog/battle acknowledgement arrived within the safety window");
                } else {
                    CoopLog.info(CoopNetPump.class, message);
                }
            }
            hostMarketUiClock.finishInput(sector);
            boolean observed = sector.isPaused();
            boolean trading = coop.time.CoopMarketTradePolicy.isTrading(sector.getCampaignUI())
                    || coop.time.CoopMarketTradePolicy.continuesWorldForCommission(sector.getCampaignUI());
            boolean jumpUi = coop.time.CoopJumpUiPolicy.continuesWorld(sector.getCampaignUI());
            boolean barAcknowledgement = coop.time.CoopMarketTradePolicy.continuesWorldAfterBarTask(sector.getCampaignUI());
            boolean ownsUi = isVanillaBlockingScreenOpen(sector);
            boolean denialCloseEdge = jumpInteractionHold.consumeDenialCloseEdge(sector);
            boolean tradePauseEdge = ownsUi || hostHadBlockingUi || denialCloseEdge;
            hostHadBlockingUi = ownsUi;
            pauseCoordinator.setHostScreenPauseIntent(ownsUi && !trading && !jumpUi && !barAcknowledgement
                    && !coop.time.CoopCoreUiPolicy.continuesWorld(sector.getCampaignUI()));
            // Phase 20 live QA (F2): the clock may still be paused by the pump's own no-session hold,
            // and that pause belongs to coop, not to the host player. Consumed here, on the first
            // active frame, because this is the only place that decides what the pause means.
            boolean releasedCoopHold = consumeCoopHoldRelease();
            if (!hostSharedPauseInitialized) {
                // First active frame: seed the host's intent from the current clock state rather than
                // treating it as an edge — unless what we are looking at is our own hold, in which
                // case seeding it would turn "waiting for the guest" into a permanent host pause that
                // only a key press could clear. Anything the player actually asserted during the hold
                // (a pre-hold pause, a vanilla auto-pause) is already in hostPauseIntent or is a
                // pause the hold never claimed, so it survives either way.
                //
                // coopHoldPaused is read as well as the release, because the release can be deferred:
                // consumeCoopHoldRelease refuses while a reconnect window still owns the clock, and on
                // that frame the pause on screen is just as much coop's as it is on the frame the hold
                // ends (Phase 21 red-team blocker 1).
                //
                // By design, a pause the *host player* pressed while the lobby was up is dropped on
                // the release frame. The pause key is consumed by CoopHostPauseInputListener and
                // routed into a shared-pause path that does not run until the session is playable, so
                // there is nothing left to seed from; the host presses it again on a live world. The
                // alternative -- seeding true -- is the F2 latch, and a session stuck paused with no
                // player able to say why is far worse than a lost keystroke.
                if (!pauseCoordinator.encounterHandoffHold() && !tradePauseEdge) {
                    pauseCoordinator.setHostPauseIntent(observed && !releasedCoopHold && !coopHoldPaused);
                }
                // When first activated in the middle of a held handoff, preserve the intent captured
                // by beginEncounterHandoffHold() instead of overwriting it from our own safety pause.
                hostSharedPauseInitialized = true;
            } else if (observed != hostEffectivePauseApplied && !tradePauseEdge) {
                // The clock changed without us setting it AND not via the pause key (that is consumed
                // by CoopHostPauseInputListener and routed to onHostPauseKey). So this is vanilla
                // auto-pause (combat/messages); treat it as the host's own pause intent.
                pauseCoordinator.setHostPauseIntent(observed);
            }
            boolean effective = pauseCoordinator.effectivePaused();
            hostMarketUiClock.applyWorldPause(sector, effective);
        if(coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","WORLD_PAUSE_INTENT","CHANGE","INFO","HOST_APPLY_RETURN","","","","","pausedBefore",observed,"paused",effective,"market",trading,"dialogOpen",ownsUi,"released",releasedCoopHold,"held",coopHoldPaused,"scope","WORLD");
            hostEffectivePauseApplied = effective;
            // Record what the host clock now shows so the host pause key resolves against it.
            pauseCoordinator.setObservedPaused(effective);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply host shared pause", ex);
        }
    }

    private void syncGuestSharedPauseIntent() {
        if (!service.isConnected()) {
            return;
        }
        // Screen pause: a level forwarded only when it changes (open/close of a blocking screen).
        try {
            SectorAPI sector = Global.getSector();
            CampaignUIAPI ui = sector == null ? null : sector.getCampaignUI();
            boolean trading = coop.time.CoopMarketTradePolicy.isTrading(ui)
                    || coop.time.CoopMarketTradePolicy.continuesWorldForCommission(ui);
            boolean jumpUi = coop.time.CoopJumpUiPolicy.continuesWorld(ui);
            boolean barAcknowledgement = coop.time.CoopMarketTradePolicy.continuesWorldAfterBarTask(ui);
            boolean independentEncounter = ui != null && !ui.isShowingMenu()
                    && ui.getCurrentCoreTab() == null
                    && battleBridge.continuesWorldForGuestEncounter(ui.getCurrentInteractionDialog());
            boolean dialogOrMenu = ui != null && isBlockingDialogOrMenuOpen(ui)
                    && !trading && !jumpUi && !barAcknowledgement && !independentEncounter;
            boolean coreTab = ui != null && isCoreTabOpen(ui);
            if (!coreTab) {
                // Retain the legacy setting's stored/synchronized boundary and acknowledgement.
                // Page pause is fixed by CoopCoreUiPolicy; this value no longer controls it.
                optionsPolicy.advanceBoundary(coop.config.CoopOptionsRegistry.PAUSE_ON_GUEST_SCREENS);
            }
            // Ordinary market trading releases only its screen intent. Military/story dialogs and
            // the game menu still hold the world. Native restock timers are deferred separately;
            // the input ownership predicate remains unchanged so trading controls keep working.
            // The bridge lever rides the same level as a screen (Phase 30). Without it the verb only
            // flipped the coordinator's latch and this line recomputed it from the real UI on the
            // very next frame, so a scripted "pause" on the guest was a no-op that reported success.
            boolean screenOpen = bridgePauseIntent || dialogOrMenu || (coreTab && !trading
                    && !coop.time.CoopCoreUiPolicy.continuesWorld(ui));
            String battleTarget = screenOpen && !bridgePauseIntent && ui != null && !ui.isShowingMenu() && !coreTab
                    ? CoopBattleBridge.guestFleetInteractionTarget(ui.getCurrentInteractionDialog()) : "";
            boolean targetChanged = !battleTarget.equals(guestScreenBattleTarget);
        if(coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","LOCAL_UI_INTENT","CHANGE","INFO","GUEST_LEVEL","","","","","market",trading,"dialogOpen",dialogOrMenu,"screen",coreTab,"held",screenOpen,"controlHeld",bridgePauseIntent,"changed",targetChanged);
            guestScreenBattleTarget = battleTarget;
            if (pauseCoordinator.updateGuestScreenLevel(screenOpen) || screenOpen && targetChanged) {
                sendPauseIntent(CoopMessages.PauseSource.SCREEN, screenOpen);
            }
        } catch (RuntimeException | LinkageError ex) {
            // No sector / UI yet; leave the screen level as-is.
        }
        // Manual pause: forwarded on every key press (resolved against the observed pause state) so a
        // host force-clear can never leave the two out of sync.
        if (pauseCoordinator.consumeGuestKeyPress()) {
            sendPauseIntent(CoopMessages.PauseSource.KEY, pauseCoordinator.desiredKeyPause());
        }
    }

    private void sendPauseIntent(CoopMessages.PauseSource source, boolean paused) {
        CoopMessages.Message message = CoopMessages.pauseIntent(
                sessionState.sessionId(),
                service.nextSeq(),
                clockMillis.getAsLong(),
                source,
                paused,
                pauseCoordinator.nextLocalSeq(),
                source == CoopMessages.PauseSource.SCREEN && paused ? guestScreenBattleTarget : "");
        service.send(message);
        log("outbound", message);
    }

    /**
     * The full predicate: every vanilla screen that takes the keyboard away from the campaign.
     *
     * <p><b>Still the whole thing, deliberately.</b> Phase 28 split the shared-pause intent into two
     * terms so {@code coop.pauseOnGuestScreens} can drop the core-tab half, but the guest input
     * blocker's suspend logic ({@code syncGuestInputBlocker}) must keep using all of it: what it
     * asks is "does a screen own the keyboard", which is true whatever the pause policy says. Wiring
     * the option in here instead would trap the guest inside its own dialogs the moment the world
     * was allowed to keep running - the exact failure the suspend logic exists to prevent.
     */
    private static boolean isVanillaBlockingScreenOpen(SectorAPI sector) {
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui == null) {
            return false;
        }
        return isBlockingDialogOrMenuOpen(ui) || isCoreTabOpen(ui);
    }

    /**
     * The half of the predicate that pauses the shared world no matter what the policy says: an
     * interaction dialog (Phase 12 market correctness) or the in-game menu.
     */
    private static boolean isBlockingDialogOrMenuOpen(CampaignUIAPI ui) {
        // Phase 28 review (decompiled CampaignState, 0.98a): opening a core tab from the button bar
        // sets the same dialogType field that isShowingDialog() reads, so a core tab alone reports
        // as "showing dialog". Subtract exactly that case, or coop.pauseOnGuestScreens=false could
        // never stop the guest's screen pause. Keyed on getCurrentInteractionDialog(): a docked
        // market dialog reports a core tab too, and that one must keep pausing (Phase 12 open-time
        // snapshot model). isVanillaBlockingScreenOpen keeps the full union, so the input blocker's
        // suspend logic is unaffected.
        boolean coreTabOnly = ui.getCurrentCoreTab() != null && ui.getCurrentInteractionDialog() == null;
        return (ui.isShowingDialog() && !coreTabOnly) || ui.isShowingMenu();
    }

    /**
     * Native core input ownership, independent of which pages pause the shared world.
     * The legacy option boundary remains for stored/synchronized configuration compatibility.
     */
    private static boolean isCoreTabOpen(CampaignUIAPI ui) {
        return ui.getCurrentCoreTab() != null;
    }

    private void handlePauseIntent(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        // Phase 18 latency lever: the pause intent rides the same guest->host leg as the interaction
        // claim, so a faithful WAN simulation must delay both. Without this the guest's screen-pause
        // freezes the host within a TIME_SNAPSHOT cadence and the claim race is unreachable by hand
        // on localhost — the exact gap the lever exists to close. Same queue as the claims, so the
        // two release in receive order relative to each other, which is what a real link preserves.
        int delayMillis = CoopDebug.interactionClaimDelayMillis();
        if (delayMillis > 0 && queueDelayedGuestMessage(message, delayMillis)) {
            return;
        }
        applyPauseIntent(message);
    }

    private void applyPauseIntent(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || message == null) {
            return;
        }
        // Pause is a world-wide effect, so an unknown TCP sender must not be allowed to create an
        // arbitrary pause-holder row in CoopSharedPauseCoordinator. Resolve the sender through the
        // same authenticated peer table used by per-peer lobby progress. The sender-less fallback in
        // registeredHostPeerId is retained only for the original, one-peer compatibility protocol.
        String playerId = lobbyAdmission.registeredHostPeerId(message);
        if (playerId == null) {
            CoopLog.warn(CoopNetPump.class, "Coop ignoring pause intent from an unregistered peer senderId="
                    + message.senderId());
            return;
        }
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                sessionState.peerRegistry().find(playerId).orElse(null);
        if (peer == null || !peer.handshakeValidated() || peer.sessionId() == null
                || !peer.sessionId().equals(sessionState.sessionId())) {
            CoopLog.warn(CoopNetPump.class, "Coop ignoring pause intent before this peer's accepted handshake"
                    + " playerId=" + playerId);
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopMessages.PauseSource source = CoopMessages.PauseSource.valueOf(
                payload.requiredString("source"));
        boolean paused = Boolean.parseBoolean(payload.requiredString("paused"));
        coop.presence.Flight.log("PAUSE","PAUSE_ASKED","READ","INFO","INCOMING","","",playerId,"","pauseSource",source,"paused",paused);
        if (paused && source == CoopMessages.PauseSource.SCREEN
                && !battleBridge.otherGuestEncounterOwner(payload.optionalString("battleTarget", ""), playerId).isEmpty())
            paused = false;
        long intentSeq = payload.requiredLong("intentSeq");
        boolean applied = source == CoopMessages.PauseSource.SCREEN
                ? pauseCoordinator.applyGuestScreenPauseIntent(playerId, paused, intentSeq)
                : pauseCoordinator.applyGuestKeyPauseIntent(playerId, paused, intentSeq);
        coop.presence.Flight.log("PAUSE","PAUSE_APPLIED","RETURN",applied?"OK":"SKIP","LOCAL_RESULT","","",playerId,"","pauseSource",source,"paused",paused,"seq",intentSeq,"applied",applied);
        if (applied) {
            CoopLog.info(CoopNetPump.class, "Coop guest pause intent applied playerId=" + playerId
                    + " source=" + source + " paused=" + paused + " intentSeq=" + intentSeq);
        }
    }

    private void resetSharedPauseState() {
        guestScreenBattleTarget = "";
        if (pauseCoordinator.reconnectHold()) {
            // Phase 21 made this reachable with a hold standing: a peer that drops while the lobby is
            // still open opens a grace window AND parks the shared-pause machinery on the same frame.
            // The grace hold is the session's, not this frame's, and clearing it here would drop the
            // world's only pause in the middle of a primaryRecovery.coordinator().
            return;
        }
        // The bridge lever belongs to the session it was pulled in; carrying it across the edge would
        // pause the next one with nothing on screen to explain it.
        bridgePauseIntent = false;
        if (!hostSharedPauseInitialized
                && !pauseCoordinator.guestKeyPauseIntent()
                && !pauseCoordinator.guestScreenPauseIntent()
                && !pauseCoordinator.guestScreenLevel()
                && !pauseCoordinator.eitherInCombat()) {
            return;
        }
        pauseCoordinator.reset();
        hostSharedPauseInitialized = false;
        hostEffectivePauseApplied = false;
        hostHadBlockingUi = false;
    }

    private boolean debrisClockHeld;

    /** A held cargo is a witness. Even one native supply tick can invalidate the
     * exact pre-image before Intel opens. Never change H's pause vote, drop a
     * packet or relax the cargo comparison. Leave native dialog transitions alone. */
    private boolean holdDebrisClock() {
        // A broken link doesn't release the physical escrow. Only the original
        // local campaign carrying its receipt may hold this client's clock.
        var sector=sectorOrNull();
        boolean held=sector!=null && coop.save.CoopDebrisCargo.localHold(sector.getPersistentData());
        if (debrisClockHeld!=held) {
            debrisClockHeld=held;
            clockReconciler.clearSamples();
            CoopLog.info(getClass(),"Coop B16 guest cargo clock held="+held);
            if (held) postFeed("debris-owner-clock",clockMillis.getAsLong(),
                    "碎片场原单待核，本席暂停消耗。请在情报的待处理战后／剧情事项中核对房主原单。",
                    FEED_WARN_COLOR);
        }
        if (held && !isGuestAnyInteractionDialogOpen() && !sector.isPaused()) sector.setPaused(true);
        return held;
    }

    private void maybeApplyTimeSnapshot() {
        // A host writing its native save does not advance its campaign, but the last time
        // packet can still say running. Pause locally only, never issue a player pause vote.
        if(service.role()==CoopConnectionRole.GUEST && (cutHolding()
                || guestCut.awaitingVerdict(clockMillis.getAsLong()))){
            var sector=sectorOrNull();
            if(sector!=null && !sector.isPaused()){sector.setPaused(true);coop.presence.Flight.log("PAUSE","SAVE_TIME","WRITE","INFO","CUT_OR_VERDICT",guestCut.request(),"","","");}
            return;
        }
        if (service.role() != CoopConnectionRole.GUEST
                || !isGameplaySessionActive()
                || latestTimeSnapshot == null) {
            return;
        }

        // D11CA: native dialogs own their LOCAL pause/transition state, including ordinary
        // markets. Trading may release the HOST world through its separate SCREEN intent;
        // that is not permission to overwrite the trader's native UI clock every frame.
        // Mirroring false here can clobber the paused phase required to return from a core
        // tab, just as mirroring true can clobber its brief advancing phase. Keep receiving
        // snapshots; resume the normal mirror and fresh reconciliation once the dialog closes.
        /* Native dialog owns its pause. No inference about the cause from a boolean. */
        if (isGuestAnyInteractionDialogOpen()) {
            coop.presence.Flight.changeFlag("DIALOG_GUARD",true);
            return;
        }
        coop.presence.Flight.changeFlag("DIALOG_GUARD",false);

        // Phase 7c: read the LOCAL pause state before applying the snapshot. The reconciler's
        // pause-agreement gate discards samples taken across a pause mirror edge (the two clocks are
        // legitimately running at different rates for those frames), and timeLock.apply() below is
        // exactly what closes that edge — reading after it would make the gate a no-op.
        boolean guestPausedAtMeasurement = isSectorPausedForStream();

        try {
            timeLock.apply(latestTimeSnapshot);
            // The guest's clock mirrors the host snapshot; record it so the guest pause key resolves
            // against the observed state instead of blindly toggling a private intent.
            pauseCoordinator.setObservedPaused(latestTimeSnapshot.paused());
            // The snapshot is re-applied every frame, but it is one measurement: feed it to the
            // reconciler once, or the ring fills at frame rate with one stale host stamp against an
            // advancing guest clock and the estimate biases negative by up to a snapshot interval.
            if (latestTimeSnapshot != lastReconciledTimeSnapshot) {
                lastReconciledTimeSnapshot = latestTimeSnapshot;
                clockReconciler.onSnapshot(latestTimeSnapshot.timestampMillis(),
                        latestTimeSnapshot.paused(), latestTimeSnapshot.fastForward(),
                        guestPausedAtMeasurement);
            }
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply coop time snapshot", ex);
        }
    }

    /**
     * Phase 7c frame entry, guest-only. Also owns the reconciler's two ring-invalidating edges: the
     * session edge (pre-session samples are meaningless) and the guest's interaction-dialog
     * open&rarr;closed edge (vanilla owned the local clock while the dialog was up, so every sample
     * taken before it is stale). The host never ticks: its clock is the authority.
     */
    private void tickClockReconciler(float amount) {
        boolean active = isGameplaySessionActive();
        if (active != clockReconcilerArmed) {
            clockReconcilerArmed = active;
            clockReconciler.clearSamples();
            clockReconcilerDialogWasOpen = false;
        }
        if (!active || service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        boolean dialogOpen = isGuestAnyInteractionDialogOpen();
        if (clockReconcilerDialogWasOpen != dialogOpen) {
            clockReconciler.clearSamples();
        }
        clockReconcilerDialogWasOpen = dialogOpen;
        // D11CA: no old slew target may write through native market/core-UI transitions.
        if (dialogOpen) {
            return;
        }
        try {
            clockReconciler.tick(amount, isSectorPausedForStream());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to reconcile the guest campaign clock", ex);
        }
    }

    private boolean isGuestAnyInteractionDialogOpen() {
        try {
            var sector = Global.getSector();
            return sector != null && sector.getCampaignUI() != null
                    && sector.getCampaignUI().getCurrentInteractionDialog() != null;
        } catch (RuntimeException | LinkageError ex) { return false; }
    }

    private void maybeSendTimeSnapshot() {
        if (service.role() != CoopConnectionRole.HOST || !service.isConnected()
                || !peerProvenForOutbound() || !isGameplaySessionActive()) {
            return;
        }

        long now = clockMillis.getAsLong();
        if (now < nextTimeSnapshotAtMillis) {
            return;
        }

        try {
            CoopTimeLock.TimeSnapshot snapshot = timeLock.capture(now, hostPauseHolder());
            CoopMessages.Message message = CoopMessages.timeSnapshot(
                    sessionState.sessionId(),
                    service.nextSeq(),
                    snapshot.paused(),
                    snapshot.fastForward(),
                    snapshot.timestampMillis(),
                    snapshot.campaignDay(),
                    snapshot.sentAtMillis(),
                    snapshot.pausedBy());
            service.send(message);
            log("outbound", message);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to capture coop time snapshot", ex);
        } finally {
            nextTimeSnapshotAtMillis = now + CoopTimeLock.SNAPSHOT_INTERVAL_MILLIS;
        }
    }

    private boolean shouldStreamFleet() {
        return service.role() != CoopConnectionRole.NONE
                && service.isConnected()
                && isGameplaySessionActive();
    }

    /**
     * Keeps the mirrors unengageable, every frame, regardless of traffic. The engine's battle gate is
     * {@code canBeEngaged()}, driven by the ~1 s {@code noCombat} fader; the mirror driving paths
     * deliberately do not touch it, so this pass is the whole shield. It runs while paused too
     * ({@link #runWhilePaused()} is true), which is required: the shield must hold across dialogs and
     * pauses.
     *
     * <p>{@code fleetMirror} — the remote <em>player's</em> mirror, present on host and guest alike —
     * is shielded unconditionally: that is the PvP block, and on the host it also keeps the guest's
     * mirror out of NPC battles. The guest's NPC mirrors get the same treatment except for the single
     * fleet the player has explicitly targeted, which is released so the encounter can open at all
     * (see {@link CoopFleetMirror#assertEngagementShield(Object)}).
     */
    private void assertMirrorEngagementShields() {
        // One clock read for the whole pass: the mirrors rate-limit their engine call against it (the
        // noEngaging fader lasts ~1 s, so refreshing it every frame per mirror was pure allocation).
        long now = clockMillis.getAsLong();
        // All accepted remote player mirrors are protected, not only the V1 primary guest mirror.
        // If no row has been created yet, preserve the old no-session test/transition behaviour.
        playerFleetMirrorRegistry.assertEngagementShields(now);
        playerFleetMirrorRegistry.assertSensorStates();
        if (!playerFleetMirrorRegistry.containsMirror(fleetMirror)) {
            fleetMirror.assertEngagementShield(now);
            // Phase 14b: the remote player's sensor identity has to be re-pinned every frame.
            fleetMirror.assertSensorState();
        }
        if (npcFleetRegistry.size() == 0) {
            // Host (or a guest before the first NPC_FLEET_SET): nothing to shield, so skip the sector
            // read entirely rather than paying for it every frame.
            return;
        }
        ScreenTargets targets = screenTargets();
        npcFleetRegistry.assertEngagementShields(targets.engagementTarget(), now);
        // 2026-09-13: the other half of the same sector read. While a dialog IS open the registry
        // holds structural rebuilds of the mirror it opened on — a roster rebuilt underneath an open
        // encounter dialog reads 0% CR for every ship (see CoopFleetMirrorRegistry's class doc).
        npcFleetRegistry.noteDialogInteraction(targets.dialogTarget(), now);
        // Same frame, same clock read: post-battle freezes expire on wall time, not on the host
        // happening to send another NPC_FLEET_SET (it only sends one when its set hash changes, so
        // a lost BATTLE_RESULT used to freeze a mirror indefinitely).
        npcFleetRegistry.expirePendingReconcile(now);
    }

    /**
     * The local player's interaction target, split by whether a dialog owns the screen. Exactly one
     * of the two is ever non-null, and the split is the point:
     *
     * <ul>
     *   <li>{@code engagementTarget} — the fleet the player is <em>walking into</em>, which is what
     *       the engagement shield releases for. Null once a dialog is up: by then the encounter has
     *       been constructed and vanilla's {@code FleetInteractionDialogPluginImpl} — which never
     *       consults the fader — drives the battle, so the shield can go straight back up.</li>
     *   <li>{@code dialogTarget} — the fleet an <em>open</em> dialog is talking to, which is the
     *       window in which a mirror's roster must not be rebuilt underneath it.</li>
     * </ul>
     *
     * <p>Read here rather than in the mirrors or the registry so both stay engine-dumb, and read once
     * per frame rather than twice because this is on the per-frame path.
     */
    private record ScreenTargets(Object engagementTarget, Object dialogTarget) {
    }

    private static final ScreenTargets NO_SCREEN_TARGETS = new ScreenTargets(null, null);

    private ScreenTargets screenTargets() {
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return NO_SCREEN_TARGETS;
            }
            CampaignFleetAPI player = sector.getPlayerFleet();
            Object playerTarget = player == null ? null : player.getInteractionTarget();
            CampaignUIAPI ui = sector.getCampaignUI();
            InteractionDialogAPI dialog = ui == null ? null : ui.getCurrentInteractionDialog();
            boolean dialogOpen = ui != null && (ui.isShowingDialog() || dialog != null);
            if (!dialogOpen) {
                return new ScreenTargets(playerTarget, null);
            }
            // The dialog's own target first: the player fleet's is cleared on some exit paths while
            // the dialog is still up, and it is the dialog's reference that is showing the 0% CR.
            Object dialogTarget = dialog == null ? null : dialog.getInteractionTarget();
            return new ScreenTargets(null, dialogTarget == null ? playerTarget : dialogTarget);
        } catch (RuntimeException | LinkageError ex) {
            // Hot path, once per frame: an unreadable sector just means "no target this frame".
            return NO_SCREEN_TARGETS;
        }
    }

    private void syncFleetMirror() {
        // Red-team C6: before the teardown check, because a stuck roster is a live-session condition.
        maybeRequestFleetRoster();
        // Tear the mirror fleet down the moment the session is no longer streaming (disconnect,
        // reject, session end) so a stale AI fleet is never left behind in the world.
        if (!shouldStreamFleet()) {
            // Both halves of the roster split reset on the same edge (Phase 20 M4): a new session
            // owes the peer a fresh FLEET_ROSTER, and a cached roster from the last one would be
            // matched against ticks from a different fleet entirely. A resume re-sends FLEET_ROSTER
            // on its own, so resetting these on every link drop costs nothing extra.
            lastSentRosterHash = "";
            pendingHostRosterRecipients.clear();
            rosterCache.reset();
            playerFleetMirrorRegistry.resetRosters();
            nextRosterRequestAtMillis = 0L;
            // The mirror itself is disposed only on a real session end (b2c1988's sessionHeld rule),
            // not on a drop inside a reconnect grace window. Live evidence 2026-09-19: the partner's
            // player mirror was disposed on every blip alongside the NPC mirrors that fix already
            // covers, so the host's CoopGuestPresence logged "released (no guest mirror)" and every
            // vanilla disposable-fleet manager despawned the guest's fleets, which respawned under new
            // ids on resume. primaryRecovery.coordinator().end() and a SESSION_LEAVE both still run this dispose, because
            // primaryRecovery.coordinator().active() is false by then while shouldStreamFleet() still is too.
            if (!primaryRecovery.coordinator().active()) {
                boolean primaryWasRegistered = playerFleetMirrorRegistry.containsMirror(fleetMirror);
                playerFleetMirrorRegistry.disposeAll();
                if (!primaryWasRegistered && fleetMirror.hasMirrorFleet()) {
                    fleetMirror.dispose();
                }
            }
        }
    }

    private void maybeSendFleetSnapshot() {
        if (!shouldStreamFleet()) {
            return;
        }
        if (!fleetSnapshotCadence.shouldSend(streamClock.gameTimeMillis(),
                clockMillis.getAsLong(), streamClock.isFrozen())) {
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            CoopFleetSnapshot snapshot = CoopFleetSnapshotFactory.captureLocalPlayer(
                    sector, sessionState.localPlayerId(), sessionState.localName());
            if (snapshot == null) {
                return;
            }
            // Reliable half first: a tick naming a roster the peer has never seen is held, so sending
            // the roster on the same frame the hash changes keeps that window to one round trip.
            maybeSendFleetRoster(snapshot);
            String datagram = datagramRedundancy.compose(
                    sessionToken(),
                    localSenderToken(),
                    CoopMessages.Type.FLEET_SNAPSHOT,
                    streamClock.nextEpoch(), streamClock.gameTimeMillis(),
                    CoopFleetSnapshot.Tick.of(snapshot).encode());
            sendStateDatagram(datagram);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to capture coop fleet snapshot", ex);
        }
    }

    /**
     * Phase 20 M4 roster split, send side: the immutable half of the local fleet goes out on reliable
     * TCP when it changes, and only then. "Changes" covers the session edges too, because
     * {@link #lastSentRosterHash} is cleared whenever this side stops streaming and on an accepted
     * resume — a returning peer has no roster and would otherwise hold its mirror until the local
     * player happened to gain or lose a ship.
     *
     * @return true when a roster went out (test seam)
     */
    boolean maybeSendFleetRoster(CoopFleetSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        boolean targetedSent = false;
        if (service.role() == CoopConnectionRole.HOST && !pendingHostRosterRecipients.isEmpty()) {
            for (String recipient : java.util.List.copyOf(pendingHostRosterRecipients)) {
                if (!isReadyRosterRecipient(recipient)) {
                    pendingHostRosterRecipients.remove(recipient);
                    continue;
                }
                CoopMessages.Message response = CoopMessages.fleetRoster(sessionState.sessionId(),
                        service.nextSeq(), clockMillis.getAsLong(),
                        coop.fleet.CoopFleetRoster.of(snapshot).encode());
                if (service.sendToPeerIfConnected(recipient, response)) {
                    pendingHostRosterRecipients.remove(recipient);
                    targetedSent = true;
                    log("outbound", response);
                }
            }
        }
        if (snapshot.fleetHash16().equals(lastSentRosterHash)) {
            return targetedSent;
        }
        CoopMessages.Message roster = CoopMessages.fleetRoster(sessionState.sessionId(),
                service.nextSeq(), clockMillis.getAsLong(),
                coop.fleet.CoopFleetRoster.of(snapshot).encode());
        service.send(roster);
        log("outbound", roster);
        lastSentRosterHash = snapshot.fleetHash16();
        CoopLog.info(CoopNetPump.class, "Coop sent FLEET_ROSTER ships=" + snapshot.members().size()
                + " fleetHash16=" + lastSentRosterHash);
        return true;
    }

    /** Host or guest: the authenticated sender's roster, cached in that player's independent row. */
    private void handleFleetRoster(CoopMessages.Message message) {
        if (!isGameplaySessionActive()) {
            return;
        }
        coop.fleet.CoopFleetRoster roster;
        try {
            roster = coop.fleet.CoopFleetRoster.decode(CoopMessages.parseFleetRoster(message));
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to decode coop FLEET_ROSTER", ex);
            return;
        }
        String playerId = roster.playerId();
        if (!isAuthorizedFleetOwner(message, playerId)) {
            CoopLog.warn(CoopNetPump.class, "Coop dropped FLEET_ROSTER whose body identity did not match"
                    + " the authenticated sender (bodyPlayerId=" + playerId
                    + ", senderId=" + message.senderId() + ")");
            return;
        }
        String playerName = roster.username();
        CoopFleetMirror preferredMirror = null;
        coop.fleet.CoopRosterCache preferredCache = null;
        coop.fleet.CoopMotionTimeline preferredTimeline = null;
        if (playerId.equals(sessionState.remotePlayerId())) {
            // Reuse the existing V1 objects for the current partner: this keeps combat hooks, HUD
            // probes and the shipped one-guest behaviour tied to the same mirror instance.
            preferredMirror = fleetMirror;
            preferredCache = rosterCache;
            preferredTimeline = motionTimeline;
        }
        if (!playerFleetMirrorRegistry.acceptRoster(playerId, playerName, roster,
                preferredMirror, preferredCache, preferredTimeline)) {
            CoopLog.warn(CoopNetPump.class, "Coop refused player fleet roster because the mirror registry"
                    + " is full or its sender identity is inconsistent: " + playerId);
            return;
        }
        CoopLog.info(CoopNetPump.class, "Coop cached FLEET_ROSTER from " + playerId
                + " ships=" + roster.members().size() + " fleetHash16=" + roster.fleetHash16());
        if (service.role() == CoopConnectionRole.HOST) {
            // Existing guests need this player's roster, and this player needs the rosters already
            // cached from existing guests. Do both at the roster edge: waiting for a mismatch request
            // is insufficient because a motion tick without a roster is intentionally dropped.
            // A legacy or incomplete header can be enriched from this same owner’s last reliable roster.
            var accepted = playerFleetMirrorRegistry.rosterCacheFor(playerId).current();
            relayPlayerFleetRoster(playerId, accepted.encode());
            sendKnownPlayerRostersTo(playerId);
        }
    }

    /** Sends a validated guest roster to every other accepted guest, without the broadcast fallback. */
    private void relayPlayerFleetRoster(String sourcePlayerId, String encodedRoster) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        long now = clockMillis.getAsLong();
        for (coop.session.CoopPeerSessionRegistry.PeerSnapshot target : sessionState.peerRegistry().snapshot()) {
            if (target.playerId().equals(sourcePlayerId)
                    || target.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                    || !target.handshakeValidated() || !target.seedLocked()) {
                continue;
            }
            CoopMessages.Message relay = CoopMessages.fleetRoster(sessionState.sessionId(),
                    service.nextSeq(), now, encodedRoster);
            service.sendToPeerIfConnected(target.playerId(), relay);
        }
    }

    /** Supplies already-cached guest rosters to a newly ready peer or to a peer requesting a re-send. */
    private void sendKnownPlayerRostersTo(String recipientPlayerId) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()
                || !isReadyRosterRecipient(recipientPlayerId)) {
            return;
        }
        // A new peer needs the unchanged host roster, but must not invalidate every peer's cache.
        pendingHostRosterRecipients.add(recipientPlayerId);
        for (String sourcePlayerId : playerFleetMirrorRegistry.playerIds()) {
            if (sourcePlayerId.equals(recipientPlayerId) || !isReadyRosterRecipient(sourcePlayerId)) {
                continue;
            }
            coop.fleet.CoopRosterCache cache = playerFleetMirrorRegistry.rosterCacheFor(sourcePlayerId);
            coop.fleet.CoopFleetRoster roster = cache == null ? null : cache.current();
            if (roster == null) {
                continue;
            }
            CoopMessages.Message relay = CoopMessages.fleetRoster(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), roster.encode());
            service.sendToPeerIfConnected(recipientPlayerId, relay);
        }
    }

    private boolean isReadyRosterRecipient(String playerId) {
        if (playerId == null || sessionState.sessionId() == null) return false;
        return sessionState.peerRegistry().find(playerId)
                .filter(peer -> peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                        && peer.handshakeValidated() && peer.seedLocked()
                        && sessionState.sessionId().equals(peer.sessionId()))
                .isPresent();
    }

    /** Guest-side fleet messages may come only from the connected host in this campaign. */
    private boolean isCurrentFleetHost(CoopMessages.Message message) {
        if (message == null || service.role() != CoopConnectionRole.GUEST
                || !isGameplaySessionActive() || sessionState.sessionId() == null
                || !sessionState.sessionId().equals(message.sessionId())) return false;
        String hostId = sessionState.remotePlayerId();
        String senderId = message.senderId();
        return hostId != null && (senderId == null || senderId.isEmpty() || hostId.equals(senderId));
    }

    /** Only accept fleet records under the full identity proven by the TCP connection. */
    private boolean isAuthorizedFleetOwner(CoopMessages.Message message, String playerId) {
        if (playerId == null || playerId.trim().isEmpty()) {
            return false;
        }
        String senderId = message == null ? null : message.senderId();
        if (service.role() == CoopConnectionRole.GUEST) {
            String expectedHost = sessionState.remotePlayerId();
            if (!isCurrentFleetHost(message)) {
                return false;
            }
            // Compatibility: a legacy unstamped roster may only describe the connected host. A
            // relayed guest roster must be explicitly host-stamped by the transport identity binder.
            if (playerId.equals(expectedHost)) {
                return true;
            }
            return expectedHost.equals(senderId)
                    && !playerId.equals(sessionState.localPlayerId());
        }
        if (service.role() == CoopConnectionRole.HOST) {
            String authenticatedId = authenticatedGameplayPeerId(message);
            return authenticatedId != null && authenticatedId.equals(playerId);
        }
        return false;
    }

    /**
     * Phase 7b: while a session is live BOTH roles run vanilla's toggle fast-forward mode and the
     * same {@code campaignSpeedupMult}; when it ends, the local client goes back to whatever the
     * player had. Two branches only — the lock tracks the was-enforcing edge itself.
     */
    private void syncFastForwardLock() {
        if (service.role() != CoopConnectionRole.NONE && isGameplaySessionActive()) {
            fastForwardLock.enforceSessionState();
        } else {
            fastForwardLock.restoreDefaultsIfEnforcing();
        }
    }

    // ---- Phase 17: fleet wipe --------------------------------------------------------------------

    /**
     * Wiped client: notice vanilla's respawn swapping the player fleet out from under us and tell the
     * partner. The mod builds none of the respawn — {@code CampaignState.showShuttleDialog()} already
     * hands back two ships, 80% of the credits, the officers, the skills and the reputation — this is
     * the notification the partner would otherwise never get.
     *
     * <p>The detection is reset whenever the session stops streaming, so a reconnect (or a session that
     * has not started yet) re-seeds the tracked reference instead of banner-ing on the first swap it
     * happens to see.
     */
    private void tickRespawnNotifier() {
        if (!shouldStreamFleet()) {
            respawnNotifier.reset();
            return;
        }
        CoopRespawnNotifier.Respawn respawn =
                respawnNotifier.onFrame(CoopRespawnNotifier.engineProbe(sectorOrNull()));
        if (respawn == null) {
            return;
        }
        String localPlayerId = sessionState.localPlayerId();
        if (localPlayerId == null) {
            return;
        }
        // Publish the native replacement in this frame even if the previous fleet just reported.
        lastSentRosterHash = "";
        fleetSnapshotCadence.forceNext();
        if (service.role() == CoopConnectionRole.GUEST) {
            respawnArchivePending = true;
            nextGuestSnapshotAtMillis = 0L;
        }
        CoopLog.info(CoopNetPump.class, "Coop local fleet was destroyed; vanilla respawn placed it at "
                + (respawn.destinationName().isEmpty() ? "an unknown destination" : respawn.destinationName()));
        try {
            CoopMessages.Message message = CoopMessages.respawnPlayer(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                    localPlayerId, respawn.destinationName());
            service.send(message);
            log("outbound", message);
            service.flushOutbound();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to send RESPAWN_PLAYER", ex);
        }
    }

    /**
     * Red-team B4: tells the peer this process is about to stop pumping, and stamps the same
     * exemption locally. Flushed inline, because the stall starts as soon as this returns - a notice
     * sitting in the outbound queue while the engine writes a save is worth nothing.
     *
     * <p>Both roles send it; that is the whole point (see {@link CoopStallNotice}). It is separate
     * from {@code SAVE_CHECKPOINT}, whose semantics are untouched: that one orders a coordinated
     * autosave and stays host-only.
     */
    void sendStallNotice(String reason, long expectedMillis) {
        if (service.role() == CoopConnectionRole.NONE || !service.isConnected()
                || !isGameplaySessionActive()) {
            return;
        }
        try {
            CoopMessages.Message notice = CoopMessages.stallNotice(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), reason, expectedMillis);
            service.send(notice);
            log("outbound", notice);
            service.flushOutbound();
            // Our own silence measurement is about to be an artefact of our own stall as well.
            lastSaveCheckpointAtMillis = clockMillis.getAsLong();
            CoopLog.info(CoopNetPump.class, "Coop announced a local stall (" + reason + ", ~"
                    + expectedMillis + " ms) so the partner does not read it as a dead link");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to send STALL_NOTICE", ex);
        }
    }

    /** Peer: it is about to go quiet on purpose. Same exemption stamp a SAVE_CHECKPOINT gives. */
    private void handleStallNotice(CoopMessages.Message message) {
        if (!isGameplaySessionActive()) {
            return;
        }
        lastSaveCheckpointAtMillis = clockMillis.getAsLong();
        CoopLog.info(CoopNetPump.class, "Coop partner announced a stall ("
                + CoopMessages.parseStallReason(message) + ", ~"
                + CoopMessages.parseStallExpectedMillis(message) + " ms); the link-death rule is"
                + " exempt for " + (CoopLinkQuality.DEATH_SAVE_EXEMPT_MILLIS / 1000L) + " s");
    }

    // ---- Phase 20 red-team C6: roster retry -------------------------------------------------------

    /** How often a stuck roster mismatch may ask the peer to re-send. */
    private static final long ROSTER_REQUEST_INTERVAL_MILLIS = 5_000L;

    /**
     * Asks the peer for its {@code FLEET_ROSTER} when the local cache has been stuck on a hash it
     * does not hold (red-team C6).
     *
     * <p>The send side only ever transmits a roster when {@code fleetHash16} changes, so a roster
     * that was dropped - rejected pre-session, lost to a frame that threw, refused by an outbound
     * queue - is never re-sent, and the receiving mirror holds its last roster until the peer happens
     * to gain or lose a ship. {@link coop.fleet.CoopRosterCache} already detects exactly that state
     * (5 s of ticks naming a roster it does not have); this turns the detection into a repair.
     */
    private void maybeRequestFleetRoster() {
        if (!isGameplaySessionActive()
                || (!rosterCache.mismatchLogged() && !playerFleetMirrorRegistry.anyRosterMismatchLogged())) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (now < nextRosterRequestAtMillis) {
            return;
        }
        nextRosterRequestAtMillis = now + ROSTER_REQUEST_INTERVAL_MILLIS;
        CoopMessages.Message request = CoopMessages.fleetRosterRequest(
                sessionState.sessionId(), service.nextSeq(), now);
        if (service.role() == CoopConnectionRole.HOST) {
            for (coop.session.CoopPeerSessionRegistry.PeerSnapshot peer : sessionState.peerRegistry().snapshot()) {
                coop.fleet.CoopRosterCache cache = playerFleetMirrorRegistry.rosterCacheFor(peer.playerId());
                boolean mismatch = cache != null && cache.mismatchLogged();
                if (peer.playerId().equals(sessionState.remotePlayerId())) mismatch |= rosterCache.mismatchLogged();
                if (mismatch && isReadyRosterRecipient(peer.playerId())) {
                    service.sendToPeerIfConnected(peer.playerId(), request);
                }
            }
        } else {
            service.send(request);
        }
        log("outbound", request);
        CoopLog.info(CoopNetPump.class, "Coop asked the partner to re-send its FLEET_ROSTER;"
                + " the local cache has been holding a stale roster");
    }

    /** Authenticate the requester before scheduling a roster repair under its own identity. */
    private void handleFleetRosterRequest(CoopMessages.Message message) {
        if (!isGameplaySessionActive()) {
            return;
        }
        if (service.role() == CoopConnectionRole.HOST) {
            String recipient = authenticatedGameplayPeerId(message);
            if (recipient == null) return;
            sendKnownPlayerRostersTo(recipient);
        } else if (isCurrentFleetHost(message)) {
            lastSentRosterHash = "";
        }
    }

    /** Partner: banner the wipe, since the only other cue is the mirror teleporting across the sector. */
    private void handleRespawnPlayer(CoopMessages.Message message) {
        if (!isGameplaySessionActive()) {
            return;
        }
        try {
            CoopMessages.Payload payload = CoopMessages.payload(message);
            String playerId = payload.requiredString("playerId");
            if (!isAuthorizedFleetOwner(message, playerId)) return;
            String destination = payload.requiredString("destinationName");
            if (service.role() == CoopConnectionRole.HOST) {
                for (var target : sessionState.peerRegistry().snapshot()) {
                    if (target.playerId().equals(playerId) || !isReadyRosterRecipient(target.playerId())) continue;
                    service.sendToPeerIfConnected(target.playerId(), CoopMessages.respawnPlayer(sessionState.sessionId(),
                            service.nextSeq(), clockMillis.getAsLong(), playerId, destination));
                }
            }
            String name = playerId.equals(sessionState.remotePlayerId()) ? sessionState.remoteName() : null;
            if (name == null) name = sessionState.peerRegistry().find(playerId).map(peer -> peer.name()).orElse(null);
            if (name == null || name.isEmpty()) {
                name = "远端玩家";
            }
            String banner = destination.isEmpty()
                    ? name + "的舰队已被摧毁，并在星区其他位置重建。"
                    : name + "的舰队已被摧毁，并在“" + destination + "”重建。";
            CoopLog.info(CoopNetPump.class, "Coop " + banner);
            SectorAPI sector = sectorOrNull();
            CampaignUIAPI ui = sector == null ? null : sector.getCampaignUI();
            if (ui != null) {
                ui.addMessage(banner);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply RESPAWN_PLAYER", ex);
        }
    }

    // ---- Phase 16: coordinated saves + guest snapshot -------------------------------------------

    /**
     * Guest &rarr; host, every {@link #GUEST_SNAPSHOT_INTERVAL_MILLIS}: the guest's own campaign state,
     * so the host always has something current to embed when it saves. Also send on arrival so the
     * destination and the jump's fuel charge enter the same recoverable image.
     */
    // One immutable pair for this pump only. Never reconstruct a missing BEFORE from a later balance.
    static final class ForceRetry {
        private java.util.Map<String,String> order=java.util.Map.of();
        private String before="",after="";
        private coop.save.CoopGuestFleetImage.ForceImage paid;
        private static java.util.Map<String,String> key(java.util.Map<String,String> tag){
            var copy=new java.util.TreeMap<>(tag);copy.remove("forceStage");return java.util.Map.copyOf(copy);
        }
        void remember(java.util.Map<String,String> tag,CoopGuestSnapshot snapshot,coop.save.CoopGuestFleetImage.ForceImage image) {
            if(tag.containsKey("forceChild"))return;
            if("BEFORE".equals(tag.get("forceStage"))){
                clear();order=key(tag);before=coop.save.CoopGuestFleetImage.paymentCopy(snapshot);
            }else if("AFTER".equals(tag.get("forceStage")) && order.equals(key(tag)) && paid==null && !before.isEmpty()){
                after=coop.save.CoopGuestFleetImage.paymentCopy(snapshot);paid=image;
            }
        }
        void clear(){order=java.util.Map.of();before=after="";paid=null;}
        boolean resend(java.util.Map<String,String> tag,coop.save.CoopGuestFleetImage.ForceImage now,
                       java.util.function.BiPredicate<java.util.Map<String,String>,String> send){
            if(paid==null || now==null || after.isEmpty() || !order.equals(key(tag))
                    || !paid.revision().equals(now.revision()) || !paid.parent().equals(now.parent())
                    || paid.points()!=now.points() || !paid.other().equals(now.other()))return false;
            var fields=new java.util.TreeMap<>(order);fields.put("forceStage","BEFORE");
            var second=after;
            if(!send.test(java.util.Map.copyOf(fields),before)||after!=second)return false;
            fields.put("forceStage","AFTER");return send.test(java.util.Map.copyOf(fields),second);
        }
    }
    private final ForceRetry paymentRetry=new ForceRetry();

    private boolean sendPaymentWitness(java.util.Map<String,String> tag,String body) {
        var fields=new java.util.TreeMap<String,Object>(tag);fields.put("body",body);
        var packet=new CoopMessages.Message(CoopMessages.Type.GUEST_SNAPSHOT,sessionState.sessionId(),service.nextSeq(),clockMillis.getAsLong(),
                coop.compat.CoopNexCommandLedger.json(fields));
        if(!CoopReliableTextParts.send(packet,service::nextSeq,service::send))return false;
        service.flushOutbound();return true;
    }
    private coop.save.CoopGuestFleetImage.ForceImage sendForceFrame(java.util.Map<String,String> tag) {
        boolean after="AFTER".equals(tag.get("forceStage"));
        boolean connected=peerProvenForOutbound() && service.isConnected() && isGameplaySessionActive();
        if(service.role()!=CoopConnectionRole.GUEST || !connected&&!after)return null;
        var sector=sectorOrNull();
        if (sector==null || sector.getPlayerFleet()==null || sector.getPlayerFleet().isInHyperspaceTransition()
                || coop.save.CoopDebrisCargo.localHold(sector.getPersistentData())) return null;
        long now=clockMillis.getAsLong();
        var snapshot=CoopGuestSnapshotFactory.capture(sector,sessionState.sessionId(),sessionState.localPlayerId(),
                sessionState.localName(),storedCampaignIdSupplier.get(),sessionState.seedString(),now);
        var frame=coop.save.CoopGuestFleetImage.forceImage(snapshot);
        if(frame==null) {
            frame=coop.save.CoopGuestFleetImage.paymentEvidence(sector,snapshot);
            CoopLog.info(getClass(),"Coop pursuit payment witness stage="+tag.get("forceStage")+" available="+(frame!=null));
        }
        if(frame==null || "BEFORE".equals(tag.get("forceStage")) && frame.points()<=0)return null;
        if("CHECK".equals(tag.get("forceStage")))return frame;
        try {
            if("REPLAY".equals(tag.get("forceStage")))
                return paymentRetry.resend(tag,frame,this::sendPaymentWitness)?frame:null;
            paymentRetry.remember(tag,snapshot,frame);
            if(!connected)return frame; // A local debit is not an acknowledgement.
            return sendPaymentWitness(tag,snapshot.encodeBody()) || after?frame:null;
        }catch(RuntimeException disconnected) {
            CoopLog.warn(getClass(),"Coop force witness transmission interrupted, stage="+tag.get("forceStage"),disconnected);
            return after?frame:null;
        }
    }

    private void maybeSendGuestSnapshot() {
        if (service.role() != CoopConnectionRole.GUEST || !service.isConnected()
                || !peerProvenForOutbound() || !isGameplaySessionActive()) {
            return;
        }
        long now = clockMillis.getAsLong();
        try {
            var sector = sectorOrNull();
            var fleet = sector == null ? null : sector.getPlayerFleet();
            if (sector != null && coop.save.CoopDebrisCargo.localHold(sector.getPersistentData())) return;
            // Fuel may already be charged while the engine still reports the departure location.
            if (fleet == null || fleet.isInHyperspaceTransition()) return;
            var location = fleet.getContainingLocation();
            String locationId = location == null ? null : location.getId();
            boolean arrival = locationId != null && !locationId.isBlank() && !locationId.equals(guestSnapshotLocation);
            String owner = sessionState.localPlayerId();
            String checkpoint = coop.career.CareerAssetCheckpoint.identity(sector, owner)
                    + "|" + coop.save.CoopGuestFleetImage.assetRevision(sector, owner);
            boolean changed = !checkpoint.equals(lastAssetSnapshot) && now - lastAssetSnapshotAt >= 1_000;
            if (now < nextGuestSnapshotAtMillis && !changed && !arrival) return;
            guestSnapshotLocation = locationId;
            lastAssetSnapshotAt = now;
            nextGuestSnapshotAtMillis = now + (respawnArchivePending || arrival ? 1_000L : GUEST_SNAPSHOT_INTERVAL_MILLIS);
            CoopGuestSnapshot snapshot = CoopGuestSnapshotFactory.capture(
                    sector,
                    sessionState.sessionId(),
                    owner,
                    sessionState.localName(),
                    storedCampaignIdSupplier.get(),
                    sessionState.seedString(),
                    now);
            if (snapshot == null) {
                return;
            }
            CoopMessages.Message message = CoopMessages.guestSnapshot(
                    sessionState.sessionId(), service.nextSeq(), now, snapshot.encodeBody());
            if (!CoopReliableTextParts.send(message, service::nextSeq, service::send)) {
                CoopLog.warn(CoopNetPump.class, "Guest snapshot exceeded its transfer capacity");
                return;
            }
            if (!snapshot.getFleetImage().isEmpty() || !snapshot.getWalletImage().isEmpty() || !snapshot.getArtifactProof().isEmpty()) {
                lastAssetSnapshot=coop.career.CareerAssetCheckpoint.identity(sector,owner)
                        +"|"+coop.save.CoopGuestFleetImage.assetRevision(sector,owner);
                if (!snapshot.getFleetImage().isEmpty()) respawnArchivePending = false;
            }
            if (!respawnArchivePending) nextGuestSnapshotAtMillis = now + GUEST_SNAPSHOT_INTERVAL_MILLIS;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to send the coop guest snapshot", ex);
        }
    }

    /** Host: hold a sender-bound guest snapshot for the next {@code beforeGameSave()}. */
    private void handleGuestSnapshot(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        try {
            String senderId = lobbyAdmission.registeredHostPeerId(message);
            if (senderId == null) {
                CoopLog.warn(CoopNetPump.class,
                        "Coop rejected GUEST_SNAPSHOT from an unregistered/disconnected peer");
                return;
            }
            coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                    sessionState.peerRegistry().find(senderId).orElse(null);
            if (peer == null || peer.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                    || !peer.handshakeValidated() || !peer.seedLocked()) {
                CoopLog.warn(CoopNetPump.class, "Coop rejected GUEST_SNAPSHOT before peer seed-lock: "
                        + senderId);
                return;
            }
            // Reject fragments from a superseded socket before they enter the new lease's buffer.
            var archiveSector = sectorOrNull();
            if (archiveSector != null && coop.save.CoopDebrisFence.tracked(archiveSector.getPersistentData(),senderId)
                    && (!senderId.equals(message.senderId()) || !sessionState.sessionId().equals(message.sessionId())
                    || !service.isCurrentInboundConnection(dispatchingConnectionGeneration,senderId)
                    || !service.isPeerConnectionProven(dispatchingConnectionGeneration,senderId))) return;
            boolean provenImage=senderId.equals(message.senderId()) && sessionState.sessionId().equals(message.sessionId())
                    && service.isCurrentInboundConnection(dispatchingConnectionGeneration,senderId)
                    && service.isPeerConnectionProven(dispatchingConnectionGeneration,senderId);
            // Never let a partial image from a previous socket acquire first-visit eligibility.
            String imageScope=senderId+"|"+peer.peerSessionId()+"|"+dispatchingConnectionGeneration+"|"+provenImage;
            var complete = guestSnapshotParts.accept(imageScope, message, clockMillis.getAsLong());
            if (complete == null) return;
            CoopGuestSnapshot snapshot = CoopGuestSnapshot.decodeBody(
                    CoopMessages.requiredPayloadString(complete, "body"));
            if (!sessionState.sessionId().equals(snapshot.getSessionId())) {
                CoopLog.warn(CoopNetPump.class, "Coop rejected GUEST_SNAPSHOT from " + senderId
                        + " because snapshot session does not match the active session");
                return;
            }
            if (!senderId.equals(snapshot.getPlayerId())) {
                CoopLog.warn(CoopNetPump.class, "Coop rejected GUEST_SNAPSHOT identity mismatch: sender="
                        + senderId + " bodyPlayerId=" + snapshot.getPlayerId());
                return;
            }
            String campaign = storedCampaignIdSupplier.get();
            if (campaign == null || campaign.isBlank() || !campaign.equals(snapshot.getCampaignId())
                    || sessionState.seedString() == null || !sessionState.seedString().equals(snapshot.getSeedString())) {
                CoopLog.warn(CoopNetPump.class, "Coop ignored a guest archive from a different campaign");
                return;
            }
            var accepted=assetSnapshotSequences.get(senderId);
            if (accepted!=null && peer.peerSessionId().equals(accepted.lease()) && complete.seq()<=accepted.sequence()) return;
            if(coop.save.CoopGuestFleetImage.paymentOnly(snapshot)) {
                if(!provenImage || !CoopMessages.payload(complete).raw().containsKey("forceRound")
                        || archiveSector==null || coop.save.CoopDebrisFence.tracked(archiveSector.getPersistentData(),senderId)
                        || coop.save.CoopGuestFleetImage.forceImage(snapshot)==null)return;
                assetSnapshotSequences.put(senderId,new GuestSnapshotSequence(peer.peerSessionId(),complete.seq()));
                battleBridge.observeGuestForce(senderId,peer.peerSessionId(),complete,snapshot);
                return; // never publish a payment-only packet as a recovery image
            }
            if (archiveSector != null && !coop.save.CoopDebrisFence.accepts(archiveSector.getPersistentData(),snapshot)) return;
            assetSnapshotSequences.put(senderId,new GuestSnapshotSequence(peer.peerSessionId(),complete.seq()));
            CoopGuestSnapshotStore.publish(senderId, snapshot);
            if (provenImage && CoopMessages.payload(complete).raw().containsKey("forceRound"))
                battleBridge.observeGuestForce(senderId,peer.peerSessionId(),complete,snapshot);
            careerChannel.acceptGuestAssetCheckpoint(snapshot,peer.peerSessionId(),provenImage);
            // Credits belong to the authenticated sender, not the singleton compatibility guest.
            statistics.sessionStats().noteNetWorth(senderId, (long) snapshot.getCredits());
            if (CoopDebug.diagnosticsEnabled()) {
                CoopLog.info(CoopNetPump.class,
                        "Coop guest snapshot received from " + senderId + ": " + snapshot.summary());
            }
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply GUEST_SNAPSHOT", ex);
        }
    }

    /**
     * Host side of {@link CoopSaveCheckpoint}: puts a checkpoint on the wire and flushes it straight
     * away. The flush is load-bearing for the session-end checkpoint, which is sent moments before the
     * transport is torn down and would otherwise die in the outbound queue.
     */
    private boolean sendSaveCheckpoint(long checkpointId, String reason) {
        if (service.role() != CoopConnectionRole.HOST || !service.isConnected()
                || !isGameplaySessionActive()) {
            return false;
        }
        try {
            CoopMessages.Message message = CoopMessages.saveCheckpoint(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                    checkpointId, reason);
            if(CoopSaveCheckpoint.REASON_HOST_SAVE.equals(reason) && !publishedCut.isEmpty()){
                String request=publishedCut;publishedCut="";
                publicationReceipts.sent(checkpointId);
        coop.presence.Flight.log("SAVE","PUBLISHED_LOCAL","WRITE","INFO","PERSONAL_PENDING",request,"","","","id",checkpointId,"published",true,"msgSeq",message.seq());
                CoopLog.info(getClass(),"Coop cut HOST_FILE request="+request+" checkpoint="+checkpointId+" personal=pending");
                postFeed("save-host-only",clockMillis.getAsLong(),"联机：房主本地已保存，仍需确认客机写盘。",FEED_WARN_COLOR);
                message=new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),
                        coop.compat.CoopNexCommandLedger.json(java.util.Map.of(
                                "checkpointId",checkpointId,"reason",reason,"request",request)));
            }
            service.send(message);
            log("outbound", message);
            service.flushOutbound();
            // Exemption (b) of the link-death rule: both processes stop to write a save around a
            // checkpoint, and a late-game sector save runs well past the 15 s silence threshold.
            lastSaveCheckpointAtMillis = clockMillis.getAsLong();
            return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to send SAVE_CHECKPOINT", ex);
            return false;
        }
    }

    private void handleSaveCheckpoint(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        try {
            // Same exemption stamp as the sender's: the guest is about to stop pumping to write its
            // own coordinated autosave, and so, right now, is the host.
            lastSaveCheckpointAtMillis = clockMillis.getAsLong();
            CoopMessages.Payload payload = CoopMessages.payload(message);
            String request=payload.optionalString("request","");
            long checkpointId=payload.requiredLong("checkpointId");
        coop.presence.Flight.log("SAVE","PUBLICATION_IN","READ","INFO","CHECKPOINT",request,"","","","id",checkpointId,"msgSeq",message.seq());
            String reason=payload.requiredString("reason");
            if(request.isEmpty()){
                if(!guestCut.request().isEmpty() || !sessionState.sessionId().equals(message.sessionId())) return;
                saveCheckpoint.onCheckpointReceived(checkpointId,reason,clockMillis.getAsLong());
                return;
            }
            if(!CoopSaveCheckpoint.REASON_HOST_SAVE.equals(reason)
                    || !message.sessionId().equals(sessionState.sessionId())
                    || !java.util.Objects.equals(sessionState.remotePlayerId(),message.senderId())
                    || message.senderId()==null || guestCut.done(request) || guestCut.writing())return;
            long now=clockMillis.getAsLong();
            String verify=payload.optionalString("verify","");
            if(!verify.isEmpty()){
                String player=sessionState.localPlayerId(),lease=sessionState.peerSessionId();
                if(!peerProvenForOutbound() || !guestCut.awaiting(message.sessionId(),player,lease,request,verify,now))
                    return;
                if(checkpointId<=0 || !"current".equals(payload.optionalString("verdict",""))){
                    resyncSave(request,"host-declined");guestCut.finish();return;
                }
                if (!guestCut.permitChallenge(campaignReplicator.readyToRecheckGuestCut())) {
                    CoopLog.info(getClass(),"Coop cut WAIT_APPLIED request="+request);
                    return;
                }
                if(!guestCut.confirm(message.sessionId(),player,lease,request,verify,now))return;
                CoopLog.info(getClass(),"Coop cut RECONFIRMED request="+request+" checkpoint="+checkpointId);
            }else{
                boolean held=cutHolding();
                if(!guestCut.request().equals(request)){
                    resyncSave(request,"unmatched");return;
                }
                if(guestCut.parked()){
                    CoopLog.info(getClass(),"Coop cut RECHECK_REQUIRED request="+request+" checkpoint="+checkpointId);
                    return;
                }
                if(!held || !guestCut.commit(message.sessionId(),request))return;
            }
            if(!saveCheckpoint.acceptBound(checkpointId,now)){
                resyncSave(request,"sequence");guestCut.finish();
            }
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply SAVE_CHECKPOINT", ex);
        }
    }

    /**
     * Guest &rarr; host (0.1.1): what became of the checkpoint the host ordered. Flushed inline for
     * the same reason the checkpoint itself is — the frames around a coordinated save are exactly
     * the frames where both processes stop pumping, and a report sitting in the outbound queue
     * behind a save is a report the host reads a second and a half late, if at all.
     *
     * @return true when the report reached the wire, which is what {@link CoopSaveCheckpoint} reads
     *         to decide whether it still owes one
     */
    private boolean sendSaveCheckpointResult(long checkpointId, String outcome, long waitedMillis) {
        if (service.role() != CoopConnectionRole.GUEST || !service.isConnected()
                || !peerProvenForOutbound() || !isGameplaySessionActive()) {
            return false;
        }
        try {
            CoopMessages.Message message = CoopMessages.saveCheckpointResult(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                    checkpointId, outcome, waitedMillis);
            String reportRequest=null, reportActor=null;
            if(guestCut.writing()) {
                message=new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),
                    coop.compat.CoopNexCommandLedger.json(Map.of("request",guestCut.request(),"bind",guestCut.binding(),
                        "checkpointId",checkpointId,"outcome",outcome,"waitedMillis",waitedMillis)));
                CoopLog.info(getClass(),"Coop cut PERSONAL request="+(reportRequest=guestCut.request())+" checkpoint="+checkpointId
                        +" seat="+(reportActor=sessionState.localPlayerId())+" outcome="+outcome+" seq="+message.seq());
                if(CoopMessages.CHECKPOINT_RESULT_ABANDONED.equals(outcome))
                    postFeed(FEED_SAVE_ABANDONED,clockMillis.getAsLong(),"联机：本席共同存档写入失败，保留原档。请重新同步后由房主另存。",FEED_WARN_COLOR);
            }
            coop.presence.Flight.log("SAVE","PERSONAL_SEND","BEFORE","INFO","DISPATCH",reportRequest,"",reportActor,"","id",checkpointId,"outcome",coop.presence.Flight.saveOutcome(outcome),"waitMs",waitedMillis);
            service.send(message);
            log("outbound", message);
            service.flushOutbound();
            coop.presence.Flight.log("SAVE","PERSONAL_SEND","RETURN","INFO","FLUSH_RETURNED",reportRequest,"",reportActor,"","id",checkpointId,"outcome",coop.presence.Flight.saveOutcome(outcome));
            return true;
        } catch (RuntimeException | LinkageError ex) {
            coop.presence.Flight.caught("PERSONAL_SEND","RETURN_FALSE",ex);
            CoopLog.warn(CoopNetPump.class, "Failed to send SAVE_CHECKPOINT_RESULT", ex);
            return false;
        }
    }

    /**
     * Host: the guest's answer to a checkpoint. Feed lines rather than a dialog — the coordinated
     * save is a background arrangement and none of the three outcomes is worth a modal — but they
     * are on the intel page's event log too (see {@link #postFeed}), which is where a host looks
     * afterwards to work out whether the two saves are paired.
     */
    private void handleSaveCheckpointResult(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        if(!CoopMessages.payload(message).optionalString("verify","").isEmpty()){
            answerSaveRecheck(message);return;
        }
        long checkpointId = CoopMessages.parseCheckpointResultId(message);
        String outcome = CoopMessages.parseCheckpointResultOutcome(message);
        long waited = CoopMessages.parseCheckpointResultWaitedMillis(message);
        long now = clockMillis.getAsLong();
        var fields=CoopMessages.payload(message);
        String request=fields.optionalString("request","");
        if(publicationReceipts!=null || !request.isEmpty()) {
            String player=authenticatedGameplayPeerId(message);
            if(publicationReceipts==null || player==null || !player.equals(message.senderId())
                    || !publicationReceipts.record(message.sessionId(),request,checkpointId,player,
                            fields.optionalString("bind",""),outcome)){
                coop.presence.Flight.log("SAVE","REPORT_SKIPPED","CHECK","SKIP","NOT_ACCEPTED",request,"",player,"","id",checkpointId,"msgSeq",message.seq());
        CoopLog.warn(getClass(),"Coop cut ignored receipt id="+checkpointId+" seat="+player);
                return;
            }
            boolean complete=publicationReceipts.complete();
        coop.presence.Flight.log("SAVE","REPORT_ACCEPTED","READBACK","OK","RECORDED",request,"",player,"","id",checkpointId,"outcome",coop.presence.Flight.saveOutcome(outcome),"waitMs",waited,"complete",complete,"msgSeq",message.seq());
            String who=playerNameForPeer(player);
            CoopLog.info(getClass(),"Coop cut RECEIPT request="+request+" checkpoint="+checkpointId
                    +" seat="+player+" outcome="+outcome+" seq="+message.seq()+" allSaved="+complete);
            if(complete)
                postFeed(FEED_SAVE_CAUGHT_UP,now,"联机：第 "+checkpointId+" 次共同保存的所有有效席位均已写盘。",FEED_GOOD_COLOR);
            else if(CoopMessages.CHECKPOINT_RESULT_ABANDONED.equals(outcome))
                postFeed(FEED_SAVE_ABANDONED+"-"+player,now,"联机："+who+" 写盘失败，本次共同保存未完成。请重新同步后另存。",FEED_WARN_COLOR);
            else if(CoopMessages.CHECKPOINT_RESULT_DEFERRED.equals(outcome))
                postFeed(FEED_SAVE_DEFERRED+"-"+player,now,"联机：第 "+checkpointId+" 次共同保存仍待 "+who+" 写盘，尚未全部完成。",FEED_WARN_COLOR);
            return;
        }
        String name = remoteDisplayName();
        switch (outcome) {
            case CoopMessages.CHECKPOINT_RESULT_DEFERRED -> {
                CoopLog.info(CoopNetPump.class, "Coop save checkpoint " + checkpointId
                        + " is parked on the guest behind an open screen (" + waited
                        + " ms so far); it runs when the screen closes");
                postFeed(FEED_SAVE_DEFERRED, now, "联机：" + name + " 当前打开了会阻塞保存的界面，关闭界面后将继续保存。", FEED_WARN_COLOR);
            }
            case CoopMessages.CHECKPOINT_RESULT_SAVED -> {
                CoopLog.info(CoopNetPump.class, "Coop save checkpoint " + checkpointId
                        + " finally saved on the guest after " + waited + " ms behind a screen");
                postFeed(FEED_SAVE_CAUGHT_UP, now, "联机：" + name + " 的存档已完成补存。",
                        FEED_GOOD_COLOR);
            }
            case CoopMessages.CHECKPOINT_RESULT_ABANDONED -> {
                CoopLog.warn(CoopNetPump.class, "Coop save checkpoint " + checkpointId
                        + " was never saved on the guest: a screen stayed open for " + waited
                        + " ms. The two saves are out of step until the next host save.");
                postFeed(FEED_SAVE_ABANDONED, now, "联机：" + name + " 未能完成第 " + checkpointId + " 次存档检查点，双方存档可能不同步。", FEED_WARN_COLOR);
            }
            default -> CoopLog.warn(CoopNetPump.class, "Coop ignoring SAVE_CHECKPOINT_RESULT with an"
                    + " unknown outcome '" + outcome + "' for checkpoint " + checkpointId);
        }
    }

    private void resyncSave(String request,String why){
        CoopLog.warn(getClass(),"Coop cut RESYNC request="+request+" reason="+why);
        coop.presence.Flight.log("SAVE","RESYNC_SAVE","HOLD","HOLD",switch(why){
            case "proof-expired-or-missing" -> "PROOF_MISSING";
            case "disconnect-during-write" -> "LOST_DURING_WRITE";
            default -> "RESYNC_NEEDED";
        },request,"","","");
        postFeed(FEED_SAVE_ABANDONED,clockMillis.getAsLong(),
                "联机：无法确认这代共同存档，未覆盖原档。请重新同步后由房主另存。",FEED_WARN_COLOR);
    }

    private void answerSaveRecheck(CoopMessages.Message message){
        String player=authenticatedGameplayPeerId(message);
        if(player==null || !player.equals(message.senderId()))return;
        var fields=CoopMessages.payload(message);
        String nonce=fields.optionalString("verify",""), batch=fields.optionalString("request","");
        if(nonce.length()!=36 || batch.length()!=36)return;
        var peer=sessionState.peerRegistry().find(player).orElse(null);
        if(peer==null || peer.peerSessionId()==null || !CoopSaveExchange.binding(batch,player,peer.peerSessionId())
                .equals(fields.optionalString("live","")))return;
        boolean same=publicationReceipts!=null && publicationReceipts.matches(message.sessionId(),batch,player,
                fields.optionalString("bind","")) && publicationReceipts.open(player);
        var reply=new CoopMessages.Message(CoopMessages.Type.SAVE_CHECKPOINT,message.sessionId(),
                service.nextSeq(),clockMillis.getAsLong(),coop.compat.CoopNexCommandLedger.json(Map.of(
                    "checkpointId",same?publicationReceipts.number():0L,"reason",CoopSaveCheckpoint.REASON_HOST_SAVE,
                    "request",batch,"verify",nonce,"verdict",same?"current":"resync")));
        service.sendToPeerIfConnected(player,reply);
        service.flushOutbound();
        coop.presence.Flight.log("SAVE","VERIFY_BATCH","RETURN","INFO",same?"CURRENT":"RESYNC",batch,"",player,"");
        CoopLog.info(getClass(),"Coop cut RECHECK_REPLY request="+batch+" seat="+player+" current="+same+" seq="+reply.seq());
    }

    private void recheckSave(){
        if(!guestCut.parked() || service.role()!=CoopConnectionRole.GUEST)return;
        String room=sessionState.sessionId(),player=sessionState.localPlayerId(),lease=sessionState.peerSessionId();
        long now=clockMillis.getAsLong();
        if(!guestCut.retained(room,player,now)){
            resyncSave(guestCut.request(),"proof-expired-or-missing");guestCut.finish();return;
        }
        if(!isGameplaySessionActive() || !service.isConnected() || !peerProvenForOutbound())return;
        if(!guestCut.permitChallenge(campaignReplicator.readyToRecheckGuestCut()))return;
        String nonce=guestCut.ask(room,player,lease,now);
        if(nonce.isEmpty())return;
        String request=guestCut.request();
        var verify=new CoopMessages.Message(CoopMessages.Type.SAVE_CHECKPOINT_RESULT,room,service.nextSeq(),now,
                coop.compat.CoopNexCommandLedger.json(Map.of("request",request,"verify",nonce,
                    "bind",guestCut.binding(),"live",CoopSaveExchange.binding(request,player,lease),
                    "checkpointId",0L,"outcome","recheck","waitedMillis",0L)));
        try{
            service.send(verify);service.flushOutbound();
            coop.presence.Flight.log("SAVE","VERIFY_BATCH","SEND","INFO","RECHECK",request,"",player,"");
            CoopLog.info(getClass(),"Coop cut RECHECK request="+request+" seq="+verify.seq());
        }catch(RuntimeException e){CoopLog.warn(getClass(),"Coop cut recheck will retry",e);}
    }

    /** Guest: retry the parked coordinated autosave until a frame the engine will honour it. */
    private void tickSaveCheckpoint() {
        recheckSave();
        if (!saveCheckpoint.isAutosavePending()) {
            return;
        }
        if (service.role() != CoopConnectionRole.GUEST) {
            saveCheckpoint.cancel();
            return;
        }
        checkpointWrite=guestCut.writing();
        try {
            saveCheckpoint.tick(CoopSaveCheckpoint.engineTarget(sectorOrNull()),clockMillis.getAsLong(),()->{
                if(!checkpointWrite || !guestCut.writing()) throw new IllegalStateException("共同存档没有有效的切点");
                verifyGuestWrite(sectorOrNull());
            });
        } finally {
            if(checkpointWrite && !saveCheckpoint.isAutosavePending())guestCut.finish();
            checkpointWrite=false;
        }
    }

    // ---- 0.1.1: a deliberate quit, told rather than guessed ---------------------------------------

    /**
     * Starts and stops {@link CoopSessionLeaveWatchdog} on the session-active edge.
     *
     * <p>Same shape as {@link #tickClockReconciler}'s arming flag, and for the same reason: there is
     * no session-start callback, only a predicate that changes value on some frame.
     */
    private void tickSessionLeaveWatchdog() {
        boolean active = isGameplaySessionActive();
        if (active == leaveWatchdogArmed) {
            return;
        }
        leaveWatchdogArmed = active;
        try {
            if (leaveWatchdog != null) {
                leaveWatchdog.stop();
                leaveWatchdog = null;
            }
            if (active) {
                // A fresh one per session rather than a restarted one: the departure latch is what
                // stops a watchdog sending twice, and re-arming a latched instance would give the
                // next session a watchdog that can never fire.
                leaveWatchdog = new CoopSessionLeaveWatchdog(this::sendSessionLeaveInline);
                leaveWatchdog.start();
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop could not " + (active ? "start" : "stop")
                    + " the session-leave watchdog; a quit to the menu will look like a dropped"
                    + " link to the partner", ex);
        }
    }

    /**
     * Tells the partner this campaign session is ending, written and flushed on the calling
     * thread. Public because {@code CoopModPlugin.onGameLoad} is the other producer: the watchdog
     * catches a quit to the title screen, {@code onGameLoad} catches loading a different save, and
     * whichever notices first is the only one that speaks.
     *
     * <p><b>Called off the campaign thread.</b> The watchdog's poll thread and a JVM shutdown hook
     * both reach this, so it touches the transport and the session record and nothing else — no
     * sector, no UI, no engine call of any kind. {@link CoopNetService#send} and
     * {@link CoopNetService#flushOutbound} take the transport's own lifecycle lock, which is what
     * makes an inline write from another thread safe; this is the same inline-flush path
     * {@link #sendStallNotice} uses from {@code beforeGameSave}.
     */
    private CoopMessages.Message pendingLeave;
    public synchronized void sendSessionLeaveInline(String reason) {
        if (sessionLeaveSent) return;
        try {
            if (service.role()==CoopConnectionRole.NONE || !service.isConnected()) {
                CoopLog.info(CoopNetPump.class,"Coop leave not written: disconnected");
                return;
            }
            boolean first=pendingLeave==null || !java.util.Objects.equals(pendingLeave.sessionId(),sessionState.sessionId());
            if (first) pendingLeave=CoopMessages.sessionLeave(sessionState.sessionId(),service.nextSeq(),clockMillis.getAsLong(),reason);
            sessionLeaveSent=service.flushLeave(pendingLeave, first);
            if (sessionLeaveSent) {
                log("outbound",pendingLeave);
                CoopLog.info(CoopNetPump.class,"Coop leave frame written locally; remote receipt unknown");
            } else CoopLog.info(CoopNetPump.class,"Coop leave write unconfirmed: queued, blocked or disconnected");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class,"Coop leave write failed",ex);
        }
    }

    /**
     * An authenticated leave notice ends the session immediately. A JVM shutdown notice only
     * confirms that the game process is exiting.
     *
     * <p>Two shapes, one outcome. If a grace window is already open — the pre-drop case, where the
     * leave was written just before the socket died and is read on the frame after the window opened
     * — {@link CoopReconnectCoordinator#end} runs the whole teardown through the listener, dialog
     * included. Otherwise the socket is still up and there is no window to close, so the same
     * teardown runs here: {@code primaryRecovery.endSessionAfterDrop()} (which is where the unacknowledged-reliable
     * drain and the credit refunds live) and then the dialog.
     */
    /**
     * Cleans up only a non-primary guest after its authenticated {@code SESSION_LEAVE}.
     *
     * <p>The shared V1 reconnect coordinator is intentionally not involved here: its ids, timers,
     * expected datagram token and global campaign state still represent the primary peer. Removing a
     * secondary player must not clear any of those or dispose the other players' mirrors. This path
     * is implemented ahead of increasing the runtime cap; the global disconnect detector still needs
     * a per-peer generation/lifecycle migration before more than one live peer may be enabled.
     */
    private void handleSecondaryPeerLeave(CoopMessages.Message message, String peerId) {
        coop.session.CoopPeerSessionRegistry.PeerSnapshot snapshot =
                sessionState.peerRegistry().find(peerId).orElse(null);
        String displayName = snapshot == null ? peerId : snapshot.name();
        String reason = CoopMessages.parseSessionLeaveReason(message);
        long now = clockMillis.getAsLong();

        // A proved clean leave has no transport drop event. Revoke the exact
        // seat before removing its mirror, including a sole pilot leaving H.
        if (snapshot != null && sessionState.remoteControlAgreed(peerId)
                && sessionState.independentGuestRecovery()) {
            battleBridge.observeDelegatedDrop(snapshot.sessionId(), peerId, snapshot.peerSessionId(), now);
            battleBridge.beforeHostGraceExpires(snapshot.sessionId(), peerId, now);
        }

        // A membership change before the lobby is released invalidates the group's previous ready
        // decision. Remove the departing row first, then reset only the remaining guests' ready flags.
        boolean rosterChanged = lobbyFlow.removeDepartedPeer(peerId, displayName, now);

        peerLifecycle.registry().remove(peerId);
        pauseCoordinator.removeGuestIntent(peerId);
        lobbyFlow.removeReportedProgress(peerId);
        boolean mirrorRemoved = playerFleetMirrorRegistry.removePeer(peerId);
        releasePeerInteractions(peerId);
        boolean stateRemoved = sessionState.removePeer(peerId);
        boolean connectionRemoved = service.removePeerConnection(peerId, "SESSION_LEAVE: " + reason);

        CoopLog.info(CoopNetPump.class, "Coop removed secondary player " + peerId
                + " (" + displayName + ") after SESSION_LEAVE"
                + "; sessionState=" + stateRemoved
                + " roster=" + rosterChanged
                + " fleetMirror=" + mirrorRemoved
                + " connection=" + connectionRemoved);

        // No session token reset, reconnect grace or desync dialog belongs to a secondary departure.
        postFeed(FEED_PARTNER_LEFT, now, "联机：" + displayName + " 已离开共享会话。",
                FEED_WARN_COLOR);
    }

    private void handleSessionLeave(CoopMessages.Message message) {
        if (service.role() == CoopConnectionRole.HOST && sessionState.remoteControlEnabled()
                && sessionState.independentGuestRecovery()
                && (message.senderId() == null || message.senderId().isBlank() || fromDifferentSession(message)
                    || !service.sessionLeaveWasProven(message, dispatchingConnectionGeneration)
                        && !service.isPeerConnectionProven(dispatchingConnectionGeneration, message.senderId()))) return;
        // Once multi-guest capacity is enabled, a clean leave from a non-primary guest must only
        // remove that guest. The original V1 disconnect/reconnect path below is deliberately retained
        // for the primary peer and for guest-side receipt of the host's leave.
        if (service.role() == CoopConnectionRole.HOST
                && message.senderId() != null && !message.senderId().trim().isEmpty()) {
            String peerId = lobbyAdmission.registeredHostPeerId(message);
            if (peerId == null) {
                // SESSION_LEAVE is connection-scoped and may omit a session id on shutdown, but an
                // explicit unknown sender must never inherit the primary peer's authority to end the
                // shared campaign.
                CoopLog.warn(CoopNetPump.class, "Coop ignoring SESSION_LEAVE from an unregistered"
                        + " peer senderId=" + message.senderId());
                return;
            }
            String primaryId = sessionState.remotePlayerId();
            if (sessionState.independentGuestRecovery() || primaryId == null || !peerId.equals(primaryId)) {
                handleSecondaryPeerLeave(message, peerId);
                return;
            }
        }
        if (!isGameplaySessionActive()) {
            return;
        }
        String reason = CoopMessages.parseSessionLeaveReason(message);
        String name = remoteDisplayName();
        long now = clockMillis.getAsLong();
        CoopLog.warn(CoopNetPump.class, "Coop received a partner session leave (" + reason
                + ") as " + service.role() + "; closing the shared session");
        String departure = CoopMessages.LEAVE_REASON_EXIT.equals(reason)
                ? " 的游戏进程已结束。" : " 已退出游戏。";
        postFeed(FEED_PARTNER_LEFT, now, "联机：" + name + departure, FEED_WARN_COLOR);
        // Refuse the grace for the drop edge that follows this frame: the socket is about to close
        // behind the partner's process, and without this the ordinary edge would open a window.
        primaryRecovery.noteDeliberateLeave();
        if (primaryRecovery.coordinator().active()) {
            // The listener runs releaseReconnectHold, endSessionAfterDrop and the dialog.
            primaryRecovery.coordinator().end(CoopReconnectCoordinator.REASON_PARTNER_LEFT);
            return;
        }
        String correlationId = desyncCorrelationId();
        // Read before endSessionAfterDrop, exactly as ReconnectListener.onEnded does: that call
        // rewinds the session record and the correlation id goes with it.
        primaryRecovery.clearDroppedFlag();
        service.setExpectedSessionToken(null);
        primaryRecovery.endSessionAfterDrop();
        noteDesync(CoopReconnectCoordinator.REASON_PARTNER_LEFT,
                coop.ui.CoopDesyncReason.Source.SESSION_RESUME, correlationId);
    }

    private void drainCombatDatagrams() {
        datagramInbox.drainCombat(battleBridge::deferCombatDatagrams);
    }

    private void receiveCombatInputs(String playerId, CoopMessages.Datagram datagram) {
        // Only the host turns authenticated guest input into local engine commands.
        if (service.role() != CoopConnectionRole.HOST) return;
        long receivedAt = Math.max(0L, clockMillis.getAsLong());
        for (CoopMessages.DatagramSection section : datagram.sections()) {
            CoopCombatInputCommand command = CoopCombatInputCommand.decodeBody(section.body());
            battleBridge.enqueueCombatInput(playerId, command, receivedAt);
        }
    }

    private void receiveCombatAuthorityChunks(String playerId, CoopMessages.Datagram datagram) {
        // Reassemble host snapshots only on the guest, under the already authenticated identity.
        if (service.role() != CoopConnectionRole.GUEST) return;
        long receivedAt = Math.max(0L, clockMillis.getAsLong());
        for (CoopMessages.DatagramSection section : datagram.sections()) {
            battleBridge.enqueueAuthorityFrameChunk(playerId, section.body(), section.chunk(),
                    section.epoch(), receivedAt);
        }
    }

    private void drainFleetDatagrams() {
        datagramInbox.drainCampaign();
    }

    long datagramSenderMismatchCount() {
        return datagramInbox.senderMismatches();
    }

    long datagramDecodeFailureCount() {
        return datagramInbox.decodeFailures();
    }

    private final class DatagramPort implements CoopDatagramInbox.Port {
        public boolean matchesSession(String token) { return sessionMatches(token); }
        public String playerForToken(String token) { return playerIdForSenderToken(token); }
        public boolean routeDelegated(String player, CoopMessages.Datagram datagram, long now) {
            return battleBridge.routeDelegatedDatagram(player, datagram, now);
        }
        public void combatInput(String player, CoopMessages.Datagram datagram) {
            receiveCombatInputs(player, datagram);
        }
        public boolean receivesCampaignAuthority(String player) {
            return service.role() == CoopConnectionRole.GUEST && sessionState.remoteControlAgreed(player)
                    && !primaryRecovery.coordinator().active() && isSessionPlayable()
                    && service.isPeerConnectionProven(service.connectionGeneration(), player);
        }
        public void authorityFrame(String player, CoopMessages.Datagram datagram) {
            receiveCombatAuthorityChunks(player, datagram);
        }
        public void fleetTick(String player, CoopMessages.DatagramSection section) {
            if (applyFleetSnapshotSection(player, section) && service.role() == CoopConnectionRole.HOST)
                relayPlayerFleetTick(player, section);
        }
        public void relayedFleetTick(String sender, CoopMessages.DatagramSection section) {
            applyRelayedFleetSnapshotSection(sender, section);
        }
        public void fleetMotion(CoopMessages.DatagramSection section, List<CoopNpcFleetMotion> motion) {
            handleNpcFleetMotion(section, motion);
        }
    }

    /**
     * How far ahead of everything already known a sender stream-time stamp may jump: five game
     * minutes. Generous by three orders of magnitude against the 100 ms cadence these stamps arrive
     * on, which is the point - it is a sanity bound, not a jitter filter.
     */
    private static final long MAX_SAMPLE_ADVANCE_MILLIS = 300_000L;

    /**
     * Validates one {@code sentGameTimeMillis} before it is allowed to move the render cursor
     * (red-team A8). {@link coop.fleet.CoopMotionTimeline#noteSample} only ever raises its high-water
     * mark, so a single stamp of {@code Long.MAX_VALUE} parks the cursor at the end of time and every
     * real sample after it is silently older - every mirror freezes for the rest of the session, with
     * nothing in the log. The same field is read off the TCP {@code NPC_FLEET_SET} payload, so the
     * check lives here, at each read, rather than inside the timeline.
     *
     * <p>The <em>first</em> stamp of a session is accepted whatever it says, and cannot be otherwise:
     * the two processes' stream clocks start when their processes did and share no origin, so a host
     * that has been running for three hours legitimately stamps three hours ahead of a guest that
     * just launched. Every stamp after it is bounded against what has already been accepted.
     *
     * @return true when the stamp may be used
     */
    private boolean acceptSampleStamp(long sentGameTimeMillis) {
        if (sentGameTimeMillis < 0L) {
            noteRejectedSampleStamp(sentGameTimeMillis, "negative");
            return false;
        }
        if (latestAcceptedSampleMillis != Long.MIN_VALUE) {
            long ceiling = Math.max(latestAcceptedSampleMillis, streamClock.gameTimeMillis())
                    + MAX_SAMPLE_ADVANCE_MILLIS;
            if (sentGameTimeMillis > ceiling) {
                noteRejectedSampleStamp(sentGameTimeMillis, "more than "
                        + (MAX_SAMPLE_ADVANCE_MILLIS / 1000L) + " s of game time past " + ceiling);
                return false;
            }
        }
        latestAcceptedSampleMillis = Math.max(latestAcceptedSampleMillis, sentGameTimeMillis);
        return true;
    }

    private void noteRejectedSampleStamp(long stamp, String why) {
        rejectedSampleStampCount++;
        long now = clockMillis.getAsLong();
        if (now < nextSampleStampLogAtMillis) {
            return;
        }
        nextSampleStampLogAtMillis = now + FAILURE_LOG_INTERVAL_MILLIS;
        CoopLog.warn(CoopNetPump.class, "Coop dropped a state sample stamped " + stamp
                + " ms (" + why + "); " + rejectedSampleStampCount + " so far this session");
    }

    /** Sample stamps refused by {@link #acceptSampleStamp}; test read. */
    long rejectedSampleStampCount() {
        return rejectedSampleStampCount;
    }

    /**
     * The state-stream router both producers send through ({@link CoopStateStreamSink}): UDP
     * normally, wrapped in a TCP {@code STATE_DATAGRAM} while the fallback is on. The wrapped bytes
     * are the datagram verbatim, so the receiving side is the same code either way.
     */
    void sendStateDatagram(String datagram) {
        if (datagram == null) {
            return;
        }
        if (!stateStreamFallbackActive) {
            int bytes = CoopMessages.utf8Length(datagram);
            if (bytes <= CoopNetService.MAX_DATAGRAM_BYTES) {
                service.sendDatagram(datagram);
                return;
            }
            escalateOversizedDatagram(datagram, bytes);
            return;
        }
        // The wiretap's send hook lives in the transport's UDP flush, which this path bypasses; call
        // it here so a fallback session still log-diffs against the peer's receive side.
        wiretap.recordSend(datagram, datagram.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        service.send(CoopMessages.stateDatagram(sessionState.sessionId(), service.nextSeq(),
                clockMillis.getAsLong(), datagram));
    }

    /**
     * Phase 20 M4 escalation: a composed datagram above {@link CoopNetService#MAX_DATAGRAM_BYTES}
     * goes out wrapped in TCP rather than as an IP-fragmented UDP packet, which on a lossy path is
     * strictly worse than the reliable wire. This should never fire — the producers pack to fit — so
     * it is logged once per type and counted, which is what turns "never" into evidence.
     *
     * <p>No Deflate layer: the plan lists compression as conditional, and the reliable path is
     * already there. Compressing to sneak under an MTU would trade a bounded, observable behaviour
     * for a size that depends on the payload's entropy.
     */
    private void escalateOversizedDatagram(String datagram, int bytes) {
        CoopMessages.Type type;
        try {
            type = CoopMessages.parseDatagramHeader(datagram).type();
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Coop cannot escalate an unparseable datagram", ex);
            return;
        }
        service.noteDatagramEscalatedToTcp();
        wiretap.recordEscalation(type);
        if (escalationLoggedTypes.add(type)) {
            CoopLog.warn(CoopNetPump.class, "Coop " + type + " composed to " + bytes + " B, above the "
                    + CoopNetService.MAX_DATAGRAM_BYTES
                    + " B UDP budget; routing it over TCP (logged once per type)");
        }
        wiretap.recordSend(datagram, bytes);
        service.send(CoopMessages.stateDatagram(sessionState.sessionId(), service.nextSeq(),
                clockMillis.getAsLong(), datagram));
    }

    /**
     * Phase 20 M4: the tick carries no identity of its own, so the sender is the envelope's
     * {@code senderId} — the field the transport validated — rather than a body field a spoofer would
     * get to choose. The roster cache turns the tick back into the snapshot the mirror has always
     * taken; mirror semantics are unchanged by this phase.
     */
    private boolean applyFleetSnapshotSection(String playerId, CoopMessages.DatagramSection section) {
        String playerName = playerNameForPeer(playerId);
        CoopFleetMirror preferredMirror = null;
        coop.fleet.CoopRosterCache preferredCache = null;
        coop.fleet.CoopMotionTimeline preferredTimeline = null;
        if (playerId.equals(sessionState.remotePlayerId())) {
            preferredMirror = fleetMirror;
            preferredCache = rosterCache;
            preferredTimeline = motionTimeline;
        }
        CoopFleetSnapshot.Tick tick = CoopFleetSnapshot.Tick.decode(section.body());
        coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult result =
                playerFleetMirrorRegistry.applyTick(playerId, playerName, tick,
                        section.sentGameTimeMillis(), streamClock.gameTimeMillis(), clockMillis.getAsLong(),
                        localPlayerFactionId(), preferredMirror, preferredCache, preferredTimeline);
        if (result == coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult.INVALID_SAMPLE_STAMP) {
            // Keep the existing diagnostic counter for the singleton compatibility peer. Multi-peer
            // rows enforce their own watermarks in the registry and can no longer poison one another.
            if (playerId.equals(sessionState.remotePlayerId())) {
                noteRejectedSampleStamp(section.sentGameTimeMillis(), "per-player future/negative stamp");
            }
            return false;
        }
        if (result == coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult.CAPACITY_REACHED) {
            CoopLog.warn(CoopNetPump.class, "Coop refused player fleet tick because the mirror registry"
                    + " is full; playerId=" + playerId);
            return false;
        }
        return result == coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult.APPLIED;
    }

    /** Applies a guest-originated tick after the authenticated host has relayed it to other guests. */
    private void applyRelayedFleetSnapshotSection(String relaySenderToken,
                                                   CoopMessages.DatagramSection section) {
        if (service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        String relaySenderId = playerIdForSenderToken(relaySenderToken);
        String expectedHost = sessionState.remotePlayerId();
        // Only the connected host may assert another player's identity in a relay envelope.
        if (expectedHost == null || !expectedHost.equals(relaySenderId)) {
            datagramInbox.noteSenderMismatch(relaySenderToken);
            return;
        }
        CoopPlayerFleetRelayCodec.Relay relay = CoopPlayerFleetRelayCodec.decode(section.body());
        String sourcePlayerId = relay.playerId();
        if (sourcePlayerId.equals(sessionState.localPlayerId()) || sourcePlayerId.equals(expectedHost)) {
            CoopLog.warn(CoopNetPump.class, "Coop dropped relayed fleet tick with invalid origin identity="
                    + sourcePlayerId);
            return;
        }
        // Motion is meaningless until the host's reliable roster has arrived. Dropping this one tick
        // is safe: the host emits another on the next cadence, unlike the structural roster itself.
        if (!playerFleetMirrorRegistry.hasRoster(sourcePlayerId)) {
            return;
        }
        CoopFleetSnapshot.Tick tick = CoopFleetSnapshot.Tick.decode(relay.encodedTick());
        coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult result =
                playerFleetMirrorRegistry.applyTick(sourcePlayerId,
                        playerNameForPeer(sourcePlayerId), tick,
                        section.sentGameTimeMillis(), streamClock.gameTimeMillis(), clockMillis.getAsLong(),
                        localPlayerFactionId(), null, null, null);
        if (result == coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult.INVALID_SAMPLE_STAMP) {
            noteRejectedSampleStamp(section.sentGameTimeMillis(), "relayed peer future/negative stamp");
        } else if (result == coop.fleet.CoopPlayerFleetMirrorRegistry.ApplyResult.CAPACITY_REACHED) {
            CoopLog.warn(CoopNetPump.class, "Coop refused relayed fleet tick because the mirror registry"
                    + " is full; playerId=" + sourcePlayerId);
        }
    }

    /**
     * Relays one already-authenticated player tick to the other seed-locked guests. The outgoing
     * envelope is stamped with the host identity; the payload keeps the original player ID. A fresh
     * host epoch gives all relayed players one collision-free stream watermark at each receiver.
     */
    private void relayPlayerFleetTick(String sourcePlayerId, CoopMessages.DatagramSection sourceSection) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()
                || sourcePlayerId == null || sourcePlayerId.equals(sessionState.localPlayerId())) {
            return;
        }
        String encodedBody = CoopPlayerFleetRelayCodec.encode(sourcePlayerId, sourceSection.body());
        String raw = CoopMessages.datagram(sessionToken(), localSenderToken(),
                CoopMessages.Type.PLAYER_FLEET_RELAY, service.nextSeq(),
                sourceSection.sentGameTimeMillis(), 0, encodedBody);
        boolean fitsUdp = CoopMessages.utf8Length(raw) <= CoopNetService.MAX_DATAGRAM_BYTES;
        for (coop.session.CoopPeerSessionRegistry.PeerSnapshot target : sessionState.peerRegistry().snapshot()) {
            if (target.playerId().equals(sourcePlayerId)
                    || target.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                    || !target.handshakeValidated() || !target.seedLocked()) {
                continue;
            }
            if (fitsUdp && service.sendDatagramToPeerIfConnected(target.playerId(), raw)) {
                continue;
            }
            // UDP relay can exceed the MTU by the origin envelope even when the source tick fitted.
            // Existing TCP fallback runs the same parse/auth/watermark path on the other side.
            CoopMessages.Message fallback = CoopMessages.stateDatagram(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), raw);
            service.sendToPeerIfConnected(target.playerId(), fallback);
        }
    }

    private String playerNameForPeer(String playerId) {
        if (playerId == null) {
            return "";
        }
        if (playerId.equals(sessionState.remotePlayerId())) {
            return sessionState.remoteName() == null ? playerId : sessionState.remoteName();
        }
        String name = playerFleetMirrorRegistry.playerNameFor(playerId);
        return name == null || name.trim().isEmpty() ? playerId : name;
    }

    /** Maps a short wire token to the full player id held by the lobby/session registry. */
    private String playerIdForSenderToken(String senderToken) {
        if (senderToken == null || senderToken.isEmpty()) {
            return null;
        }
        String singletonRemote = sessionState.remotePlayerId();
        if (service.role() == CoopConnectionRole.GUEST) {
            return singletonRemote != null && CoopMessages.wireToken(singletonRemote).equals(senderToken)
                    ? singletonRemote : null;
        }
        if (service.role() != CoopConnectionRole.HOST) {
            return null;
        }

        // The V1 singleton is also present in the peer registry once the lobby is accepted. Seed the
        // match with it for compatibility, then walk every validated peer before returning. Returning
        // early for the singleton used to miss a collision between its truncated token and another
        // guest's token, which would have assigned the other guest's stream to the singleton mirror.
        String match = singletonRemote != null
                && CoopMessages.wireToken(singletonRemote).equals(senderToken) ? singletonRemote : null;
        for (coop.session.CoopPeerSessionRegistry.PeerSnapshot peer : sessionState.peerRegistry().snapshot()) {
            if (peer.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                    || !peer.handshakeValidated() || !peer.seedLocked()
                    || !CoopMessages.wireToken(peer.playerId()).equals(senderToken)) {
                continue;
            }
            if (match != null && !match.equals(peer.playerId())) {
                // Fail closed on a truncated wire-token collision rather than assigning one player's
                // state stream to whichever row happened to iterate first.
                return null;
            }
            match = peer.playerId();
        }
        return match;
    }

    /** Narrow seam for identity-routing regression tests. */
    String playerIdForSenderTokenForTest(String senderToken) {
        return playerIdForSenderToken(senderToken);
    }

    private void handleNpcFleetMotion(CoopMessages.DatagramSection section,
                                      List<CoopNpcFleetMotion> motions) {
        if (service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        if (!acceptSampleStamp(section.sentGameTimeMillis())) {
            return;
        }
        double sampleTimeSeconds = section.sentGameTimeMillis() / 1000.0;
        motionTimeline.noteSample(sampleTimeSeconds);
        npcFleetRegistry.applyMotion(motions, sampleTimeSeconds);
    }

    /**
     * Phase 29 M1: one cursor read per frame, then every mirror (partner player mirror + NPC mirrors)
     * renders its buffered trajectory at it. The cursor advances by campaign dt — zero while paused,
     * so a shared pause freezes all mirrors in place and unpause resumes without a hop.
     */
    private void advanceMirrorMotion(float amount) {
        double gameDt = isSectorPausedForStream() ? 0.0 : amount;
        double cursor = motionTimeline.advance(gameDt);
        if (!Double.isNaN(cursor)) {
            // The current V1 remote shares this cursor with the host-owned NPC mirrors on a guest.
            // Extra accepted players each advance their own sender-time timeline.
            playerFleetMirrorRegistry.advanceMotion(sessionState.remotePlayerId(), motionTimeline,
                    cursor, gameDt);
            if (!playerFleetMirrorRegistry.containsMirror(fleetMirror)) {
                fleetMirror.advanceMotion(cursor, gameDt);
            }
            npcFleetRegistry.advanceMotion(cursor, gameDt);
        } else {
            // Extra peer streams may already have samples even while the legacy shared cursor has not.
            playerFleetMirrorRegistry.advanceMotion(sessionState.remotePlayerId(), motionTimeline,
                    Double.NaN, gameDt);
        }
        if (CoopDebug.diagnosticsEnabled()) {
            String report = coop.fleet.CoopMotionSpeedProbe.INSTANCE.maybeReport(clockMillis.getAsLong());
            if (report != null) {
                CoopLog.info(CoopNetPump.class, report);
            }
        }
    }

    private void handleNpcFleetSet(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        try {
            // One payload parse for both fields — the set blob is large and this path is profiled.
            java.util.Map<String, Object> payload = CoopMessages.decodePayload(message);
            String encoded = String.valueOf(payload.getOrDefault("set", ""));
            // The sender's stream-time stamp (Phase 29 M1) so set-fed positions land in the same
            // interpolation buffers the UDP motion sections fill. Validated exactly as the datagram
            // sections' stamps are (red-team A8) - same field, same failure, different wire.
            long stampMillis =
                    payload.get("gameTimeMillis") instanceof Number n ? n.longValue() : 0L;
            if (!acceptSampleStamp(stampMillis)) {
                return;
            }
            double sampleTimeSeconds = stampMillis / 1000.0;
            motionTimeline.noteSample(sampleTimeSeconds);
            // Split-stamped so the profiler can separate decode cost from apply cost; both stamps are
            // 0 and noteNpcSetApply is a no-op when profiling is off.
            long decodeStart = profiler.start();
            CoopNpcFleetSetSnapshot set = CoopNpcFleetSetSnapshot.decode(encoded);
            long applyStart = profiler.start();
            npcFleetRegistry.applySet(set, sampleTimeSeconds);
            var aid = payload.get("distressAid");
            npcFleetRegistry.applyDistressAid(aid instanceof Map<?, ?> offers ? offers : Map.of(), sessionState.localPlayerId());
            var nearby = payload.get("nearbyDistress");
            npcFleetRegistry.applyNearbyDistress(nearby instanceof Map<?, ?> signals ? signals : Map.of());
            profiler.noteNpcSetApply(encoded.length(), decodeStart, applyStart);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply NPC_FLEET_SET", ex);
        }
    }

    private boolean applyBattleEntryFleets(CoopNpcFleetSetSnapshot targets, long stampMillis) {
        if (!acceptSampleStamp(stampMillis)) {
            return false;
        }
        if (!targets.fleets().isEmpty()) {
            double sampleTimeSeconds = stampMillis / 1000.0;
            motionTimeline.noteSample(sampleTimeSeconds);
            npcFleetRegistry.upsertForBattle(targets, sampleTimeSeconds);
        }
        return true;
    }

    /**
     * Phase 9 NPC fleet replication. The host streams its authoritative NPC population; the guest
     * renders host mirrors and suppresses its own NPC simulation. Mirrors are created/disposed by the
     * NPC_FLEET_SET handler and motion by the datagram drain; this method drives the host sender, the
     * guest suppressor sweep, and session-edge (re)set/teardown.
     *
     * <p><b>A held drop is not a session edge (0.1.2).</b> This used to key its session edges on
     * {@code shouldStreamFleet()}, which is {@code isConnected()} plus a live session record — so a
     * link that dropped inside a {@link CoopReconnectCoordinator} grace window read as a session end
     * and the resume read as a fresh session start. Live evidence, 2026-09-19: nine blips in one
     * session (a player minimising a fullscreen game), and each one disposed every NPC mirror and
     * rebuilt it (271 "Created coop NPC mirror fleet" lines for 104 distinct fleets) while the
     * re-armed suppressor's {@code endGuestBaseIntel} ended all six mirrored hidden bases and
     * {@link #syncBaseReplication()} built them again under new market ids. {@code sessionHeld} below
     * is the same rule {@link #campaignReplicatorShouldBeActive()} already used for the campaign
     * replicator, and {@link CoopBaseAuthority#reset()} already cites for its market-id table.
     *
     * <p><b>The reset split.</b> Session-scoped state — the host replicator's set hashes, the guest
     * spawner suppressor, the threat watcher, the battle-result dedup set, the wiretap accumulators,
     * the mirrors themselves — belongs to the session and is held across the window. Link-scoped
     * state is reset on every link edge, held or not, because all of it would otherwise carry a
     * sample across the stall: the datagram watermark and redundancy depth (the returning peer may be
     * a fresh process whose epochs restart at zero, which a stale high-water mark would swallow
     * whole), the motion timeline (its cursor advances by campaign dt, so a stall leaves it pointing
     * minutes behind the first sample back and every mirror interpolates across the gap), the
     * accepted-stamp high-water mark (same restart-at-zero shape; clearing it re-applies the
     * documented "first stamp of a session is accepted whatever it says" rule to the first stamp
     * after the stall) and the motion speed probe, whose averages the stall would poison.
     *
     * <p>Mirrors need no correction beyond that: the host's resume forces a full rebroadcast and
     * {@link CoopFleetMirrorRegistry#applySet} disposes every mirror missing from the incoming set, so
     * fleets that died or spawned on the host during the stall are reconciled by the first NPC_FLEET_SET.
     */
    private void syncNpcReplication() {
        boolean active = shouldStreamFleet();
        // Non-IDLE coordinator = the session record is being held for a resume, so the link being down
        // says nothing about whether the session is over.
        boolean sessionHeld = primaryRecovery.coordinator().active();
        if (active && !npcReplicationStreaming) {
            // Fresh session start (first connect, or a new session after a window really expired):
            // rebroadcast the full set and re-arm the guest suppressor. A resume never reaches this
            // branch (sessionHeld keeps npcReplicationStreaming true across the window), so the full
            // reset here - including the guest's presence registration - is always the right call.
            npcFleetReplicator.reset();
            npcFleetSuppressor.reset();
            resetNpcThreatWatchers();
            battleResultReconciler.reset();
            wiretap.sessionStarted();
            npcReplicationStreaming = true;
        } else if (!active && npcReplicationStreaming && !sessionHeld) {
            // Session really ended: drop all guest NPC mirrors so no stale AI fleet is left behind.
            // Evaluated every frame rather than only on the drop edge, so the teardown still runs
            // exactly once when a window expires minutes after isConnected() went false.
            npcFleetRegistry.disposeAll();
            resetNpcThreatWatchers();
            // Final size summary while the numbers still exist — this is the Phase 20.1 histogram.
            wiretap.sessionEnded();
            npcReplicationStreaming = false;
            lastNpcDebug = null;
            lastNpcMirrorCount = -1;
            lastNpcMirrorIdsHash = 0;
        }
        if (active != npcLinkStreaming) {
            // Link edge, both directions and regardless of any hold: nothing that spans the outage may
            // be interpolated or believed. See the reset split in this method's javadoc.
            datagramInbox.resetStreams();
            datagramRedundancy.reset();
            playerFleetMirrorRegistry.resetStreamState();
            motionTimeline.reset();
            latestAcceptedSampleMillis = Long.MIN_VALUE;
            coop.fleet.CoopMotionSpeedProbe.INSTANCE.reset();
            npcLinkStreaming = active;
        }
        if (!active) {
            return;
        }
        try {
            if (service.role() == CoopConnectionRole.HOST) {
                // Sub-sections (npc.systemDriver / npc.guestPresence / npc.sendSet / npc.sendMotion)
                // are recorded from inside the replicator through the profiler's static seam.
                npcFleetReplicator.tick();
            } else if (CoopNpcFleetSuppressor.activeForRole(service.role())) {
                long suppressorStart = profiler.start();
                npcFleetSuppressor.tick(Global.getSector(), clockMillis.getAsLong());
                profiler.record(SECTION_NPC_SUPPRESSOR, suppressorStart);
            }
            maybeDumpNpcDiagnostics();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to sync NPC fleet replication", ex);
        }
    }

    /**
     * Phase 13 host-authoritative pirate / Luddic-Path bases. The host polls the two pollable base
     * managers and broadcasts {@code BASE_SET} on set-hash change; the guest reconciles its own intel
     * manager against the last received set (idempotently, on a low-rate tick as well as on arrival).
     *
     * <p>Session-edge behaviour mirrors {@link #syncNpcReplication()}, down to the same
     * {@code sessionHeld} rule: a fresh (re)start re-arms the host rebroadcast so the guest always
     * gets a full set on a fresh connection, while a drop inside a reconnect grace window is not an
     * edge at all. Nothing is torn down when the session ends — unlike NPC mirrors, mirrored bases are
     * ordinary campaign content the guest keeps, and the suppressor's session-start cleanup handles
     * them on the next connect. Holding the edge across the window is what keeps that cleanup from
     * running on a resume, which is what ended and rebuilt six mirrored hidden bases under new market
     * ids on every blip of the 2026-09-19 session.
     */
    private void syncBaseReplication() {
        boolean active = shouldStreamFleet();
        boolean sessionHeld = primaryRecovery.coordinator().active();
        if (active && !baseReplicationStreaming) {
            baseAuthority.reset();
            baseReplicationStreaming = true;
        } else if (!active && baseReplicationStreaming && !sessionHeld) {
            baseReplicationStreaming = false;
        }
        if (!active) {
            return;
        }
        try {
            if (service.role() == CoopConnectionRole.HOST) {
                baseAuthority.tickHost();
            } else if (CoopBaseAuthority.reconcilesForRole(service.role())) {
                baseAuthority.tickGuest();
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to sync host-authoritative bases", ex);
        }
    }

    /**
     * Phase 12c guest bar-offer suppression. The host's portside bar pool is the only pool, so the
     * guest's {@code BarEventManager} script registration is removed once per session (its
     * sector-memory instance stays — see {@link CoopBarGenerationSuppressor}). Vanilla re-adds the
     * script on every game load, so the session edge re-arms the removal, exactly like the Phase 9
     * fleet spawner suppression.
     */
    private void syncBarGeneration() {
        boolean active = service.isConnected() && isGameplaySessionActive();
        if (active && !barSuppressionArmed) {
            barGenerationSuppressor.reset();
            barSuppressionArmed = true;
        } else if (!active && barSuppressionArmed) {
            barSuppressionArmed = false;
        }
        if (!active || !CoopBarGenerationSuppressor.activeForRole(service.role())) {
            return;
        }
        try {
            barGenerationSuppressor.tick(Global.getSector());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to suppress guest bar event generation", ex);
        }
    }

    private void handleBaseSet(CoopMessages.Message message) {
        if (!CoopBaseAuthority.reconcilesForRole(service.role()) || !isGameplaySessionActive()) {
            return;
        }
        try {
            // Take the session edge eagerly. Inbound dispatch runs before syncBaseReplication() in
            // advance(), so on the session-start frame a BASE_SET can arrive while
            // baseReplicationStreaming is still false — the lazy edge in syncBaseReplication() would
            // then reset() AFTER this apply and wipe the freshly stored set (and the host, whose set
            // hash hasn't changed, never resends). Caught live 2026-08-19.
            if (shouldStreamFleet() && !baseReplicationStreaming) {
                baseAuthority.reset();
                baseReplicationStreaming = true;
            }
            baseAuthority.applySet(CoopMessages.requiredPayloadString(message, "bases"));
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply BASE_SET", ex);
        }
    }

    private void maybeDumpNpcDiagnostics() {
        if (!CoopDebug.diagnosticsEnabled()) {
            return;
        }
        String state;
        if (service.role() == CoopConnectionRole.HOST) {
            state = "host fleets=" + npcFleetReplicator.lastFleetCount()
                    + " hash=" + shortHash(npcFleetReplicator.lastSetHash());
        } else {
            // Pre-check before building anything: size plus a rolling hash of the ids. The set copy
            // and the concat below are only worth paying for when one of them moved (perf audit #16).
            int size = npcFleetRegistry.size();
            int idsHash = npcFleetRegistry.fleetIdsHash();
            if (size == lastNpcMirrorCount && idsHash == lastNpcMirrorIdsHash) {
                maybeDumpVisibilityProbe();
                return;
            }
            lastNpcMirrorCount = size;
            lastNpcMirrorIdsHash = idsHash;
            state = "guest mirrors=" + size + " ids=" + npcFleetRegistry.fleetIds();
        }
        if (!state.equals(lastNpcDebug)) {
            CoopLog.info(CoopNetPump.class, "Coop NPC-set " + state);
            lastNpcDebug = state;
        }
        maybeDumpVisibilityProbe();
    }

    /**
     * Detection-parity probe (CoopDebug only, throttled). Dumps per-fleet sensor profile + the engine's
     * {@code VisibilityLevel} verdict and detection range, keyed by {@code coopFleetId} so the host and
     * guest logs can be diffed line-for-line to see exactly why a fleet visible on the host is not
     * rendered on the guest (not created vs low profile vs weak observer vs out of range).
     */
    private void maybeDumpVisibilityProbe() {
        long now = clockMillis.getAsLong();
        if (now < nextNpcProbeAtMillis) {
            return;
        }
        nextNpcProbeAtMillis = now + 2000L;
        String dump = service.role() == CoopConnectionRole.HOST
                ? CoopFleetVisibilityProbe.dumpHost(Global.getSector())
                : CoopFleetVisibilityProbe.dumpGuest(Global.getSector());
        CoopLog.info(CoopNetPump.class, dump);
    }

    private static String shortHash(String hash) {
        if (hash == null || hash.isEmpty()) {
            return "(none)";
        }
        return hash.length() <= 8 ? hash : hash.substring(0, 8);
    }

    /**
     * Belt-and-braces: {@link CoopNetService} already drops datagrams whose token is not this
     * session's, so nothing that reaches here should fail this. It stays because the pump's own view
     * of the session id is what the apply paths trust, and the two must never disagree silently.
     */
    private boolean sessionMatches(String datagramToken) {
        String token = sessionToken();
        return !token.isEmpty() && token.equals(datagramToken);
    }

    // ---- Phase 20 red-team C10: cached wire tokens ------------------------------------------------
    // wireToken is a SHA-256; these three were recomputed per outbound datagram AND per received
    // section, i.e. tens of hashes a second, for three strings that change only on a session edge.
    // The cache keys on the id itself, so a session edge invalidates it without anyone remembering to.

    /** {@code wireToken(sessionId)}, or "" when there is no session. */
    String sessionToken() {
        String sessionId = sessionState.sessionId();
        if (sessionId == null) {
            cachedSessionId = null;
            cachedSessionToken = "";
            return "";
        }
        if (!sessionId.equals(cachedSessionId)) {
            cachedSessionId = sessionId;
            cachedSessionToken = CoopMessages.wireToken(sessionId);
        }
        return cachedSessionToken;
    }

    /** {@code wireToken(localPlayerId)}, or "" before a role is started. */
    String localSenderToken() {
        String playerId = sessionState.localPlayerId();
        if (playerId == null) {
            cachedLocalPlayerId = null;
            cachedLocalSenderToken = "";
            return "";
        }
        if (!playerId.equals(cachedLocalPlayerId)) {
            cachedLocalPlayerId = playerId;
            cachedLocalSenderToken = CoopMessages.wireToken(playerId);
        }
        return cachedLocalSenderToken;
    }

    /** {@code wireToken(remotePlayerId)}, or "" before a partner is known. */
    String remoteSenderToken() {
        String playerId = sessionState.remotePlayerId();
        if (playerId == null) {
            cachedRemotePlayerId = null;
            cachedRemoteSenderToken = "";
            return "";
        }
        if (!playerId.equals(cachedRemotePlayerId)) {
            cachedRemotePlayerId = playerId;
            cachedRemoteSenderToken = CoopMessages.wireToken(playerId);
        }
        return cachedRemoteSenderToken;
    }

    private String localPlayerFactionId() {
        try {
            SectorAPI sector = Global.getSector();
            if (sector != null && sector.getPlayerFaction() != null) {
                return sector.getPlayerFaction().getId();
            }
        } catch (RuntimeException | LinkageError ex) {
            // fall through to the vanilla player faction id
        }
        return DEFAULT_PLAYER_FACTION_ID;
    }

    private void handleInteractionClaim(CoopMessages.Message message) {
        // Only the host arbitrates. Assign a host receive sequence and accept the first claim per
        // entity; reject later claims with already_claimed_by:<playerId> until the holder releases.
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        int delayMillis = CoopDebug.interactionClaimDelayMillis();
        if (delayMillis > 0 && queueDelayedGuestMessage(message, delayMillis)) {
            return;
        }
        arbitrateInteractionClaim(message);
    }

    /**
     * Phase 18 latency lever. Parks the message with a release stamp instead of sleeping: the pump
     * thread is the campaign thread, so blocking here would stall the whole game rather than
     * simulate a slow link. {@link #drainDelayedGuestMessages()} releases in receive order, which is
     * exactly the ordering {@code CoopInteractionGate} arbitrates on — and, because
     * {@code PAUSE_INTENT} shares the queue, the same relative order a real link would deliver the
     * guest's pause alongside its claim.
     *
     * @return true when the message was parked (the caller must not process it now).
     */
    private boolean queueDelayedGuestMessage(CoopMessages.Message message, int delayMillis) {
        if (delayedInteractionClaims.size() >= MAX_DELAYED_INTERACTION_CLAIMS) {
            CoopLog.warn(CoopNetPump.class, "Coop debug interaction-delay queue is full ("
                    + MAX_DELAYED_INTERACTION_CLAIMS + "); processing " + message.type() + " seq="
                    + message.seq() + " immediately");
            return false;
        }
        long releaseAt = clockMillis.getAsLong() + delayMillis;
        delayedInteractionClaims.addLast(new DelayedInteractionClaim(message, releaseAt));
        CoopLog.info(CoopNetPump.class, "Coop debug delaying " + message.type() + " seq="
                + message.seq() + " by " + delayMillis + "ms ("
                + CoopDebug.INTERACTION_DELAY_PROPERTY + ")");
        return true;
    }

    /** Releases every parked message whose stamp has passed. No-op (one size check) when dormant. */
    private void drainDelayedGuestMessages() {
        if (delayedInteractionClaims.isEmpty()) {
            return;
        }
        long now = clockMillis.getAsLong();
        while (!delayedInteractionClaims.isEmpty()
                && delayedInteractionClaims.peekFirst().releaseAtMillis() <= now) {
            DelayedInteractionClaim due = delayedInteractionClaims.pollFirst();
            try {
                switch (due.message().type()) {
                    case PAUSE_INTENT -> applyPauseIntent(due.message());
                    case INTERACTION_RELEASE -> applyInteractionRelease(due.message());
                    default -> arbitrateInteractionClaim(due.message());
                }
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopNetPump.class, "Coop dropped delayed " + due.message().type()
                        + " seq=" + due.message().seq(), ex);
            }
        }
    }

    private void arbitrateInteractionClaim(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String entityId = payload.requiredString("entityId");
        var marketTarget = coop.time.CoopMarketTradePolicy.marketEntity(sectorOrNull(), entityId);
        if (marketTarget != null) entityId = coop.time.CoopMarketTradePolicy.interactionEntityId(marketTarget);
        String entityName = payload.requiredString("entityName");
        String playerId = payload.requiredString("playerId");
        String owner = battleBridge.otherGuestEncounterOwner(payload.optionalString("battleTarget", ""), message.senderId());
        if (!owner.isEmpty()) {
            CoopMessages.Message reject = CoopMessages.interactionReject(sessionState.sessionId(),
                    service.nextSeq(), clockMillis.getAsLong(), entityId, "already_claimed_by:" + owner);
            service.sendTo(message.senderId(), reject);
            CoopLog.info(CoopNetPump.class, "Coop spectator fleet interaction rejected target="
                    + payload.requiredString("battleTarget") + " localEntity=" + entityId);
            return;
        }
        CoopInteractionGate.ClaimResult result = interactionGate.arbitrate(entityId, playerId, entityName);
        if (result.accepted()) {
            CoopMessages.Message accept = CoopMessages.interactionAccept(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                    entityId, playerId, entityName, result.hostSeq());
            service.send(accept);
            log("outbound", accept);
            CoopLog.info(CoopNetPump.class, "Coop interaction claim accepted entityId=" + entityId
                    + " playerId=" + playerId + " hostSeq=" + result.hostSeq());
        } else {
            CoopMessages.Message reject = CoopMessages.interactionReject(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                    entityId, result.rejectReason());
            service.sendTo(message.senderId(), reject);
            log("outbound", reject);
            CoopLog.info(CoopNetPump.class, "Coop interaction claim rejected entityId=" + entityId
                    + " requester=" + playerId + " " + result.rejectReason());
        }
    }

    private void handleInteractionAccept(CoopMessages.Message message) {
        // Guest mirrors the host's authoritative decision. When the accepted player is the remote
        // player, this is what locks the guest out via blockingClaimFor.
        if (service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        CoopInteractionClaim claim = new CoopInteractionClaim(
                payload.requiredString("entityId"),
                payload.requiredString("playerId"),
                payload.requiredString("entityName"),
                payload.requiredLong("hostSeq"));
        interactionGate.applyAccepted(claim);
        // The host has ruled on this entity, so the wait is over whichever way it went. Nothing is
        // posted for an answer that arrives late: the accept simply leaves the dialog where it is.
        claimWaitTracker.onAnswered(claim.entityId());
    }

    /**
     * Our optimistic local interaction lost the race (Phase 18).
     *
     * <p>Two things deliberately do <em>not</em> happen here. The dialog is not dismissed on this
     * call: we are inside the inbound drain, several pump steps before the interaction gate runs,
     * and tearing the screen down from under a half-processed frame is exactly the kind of
     * mid-frame engine surgery that has bitten this mod before. It is deferred one frame to
     * {@link #forceCloseRejectedDialog}, which re-issues until the dialog is really gone while
     * {@link #applyLocalBlocking} re-asserts the block every frame in the meantime.
     *
     * <p>And {@code localInteractionEntityId} is not cleared. Clearing it was the reject re-claim
     * loop: the per-frame detector then saw an untracked open dialog and claimed it again, every
     * frame, at up to 60 msg/s plus a warn per frame. Keeping it, plus the reject tracker, means
     * one claim and one reject per lost race.
     */
    private void handleInteractionReject(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String entityId = payload.requiredString("entityId");
        String reason = payload.requiredString("reason");
        claimWaitTracker.onAnswered(entityId);
        String holderId = reason.startsWith("already_claimed_by:")
                ? reason.substring("already_claimed_by:".length()) : null;
        if (rejectTracker.onRejected(entityId, holderId)) {
            CoopLog.warn(CoopNetPump.class, "Coop interaction rejected entityId=" + entityId + " "
                    + reason + "; closing the local dialog");
        }
    }

    private void handleInteractionRelease(CoopMessages.Message message) {
        // The debug latency lever delays the guest's CLAIM; a RELEASE that overtook it would be
        // applied to nothing and the delayed claim would then take the entity for good (audit
        // 2026-09-04 #8). Same queue, same relative order a real link would deliver.
        if (service.role() == CoopConnectionRole.HOST) {
            int delayMillis = CoopDebug.interactionClaimDelayMillis();
            if (delayMillis > 0 && queueDelayedGuestMessage(message, delayMillis)) {
                return;
            }
        }
        applyInteractionRelease(message);
    }

    /** Preserve locks during reconnect grace, release only the departing player's locks afterward. */
    private void releasePeerInteractions(String playerId) {
        for (var claim : interactionGate.claims()) {
            if (claim.playerId().equals(playerId) && interactionGate.release(claim.entityId(), playerId)) {
                service.send(CoopMessages.interactionRelease(sessionState.sessionId(), service.nextSeq(),
                        clockMillis.getAsLong(), claim.entityId(), playerId));
            }
        }
    }

    private void applyInteractionRelease(CoopMessages.Message message) {
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String entityId = payload.requiredString("entityId");
        String playerId = payload.requiredString("playerId");
        boolean released = interactionGate.release(entityId, playerId);
        if (released && service.role() == CoopConnectionRole.HOST) {
            service.send(CoopMessages.interactionRelease(sessionState.sessionId(), service.nextSeq(),
                    clockMillis.getAsLong(), entityId, playerId));
        }
        // Deliberately does NOT cancel a pending forced close. If the winner releases the entity in
        // the same breath as our reject, letting our dialog stay would leave the guest holding an
        // open, unclaimed shop the host is now free to open too - the exact both-in-one-shop state
        // this phase exists to prevent. The dialog closes; re-docking re-claims it cleanly.
    }

    private final CoopRoomSaveCut saveCut=new CoopRoomSaveCut();
    private final CoopRoomSaveCut.Source saveSource=new CoopRoomSaveCut.Source() {
        @Override public void expire(long now) {
            processPeerDisconnectEvents(now);
            tickPeerReconnectGrace(now);
            var primary=primaryRecovery.coordinator();
            if (primary.hostWaiting() && primary.remainingMillis(now)==0) primaryRecovery.tickReconnect();
            if (saveExchange!=null && checkingPeers) saveExchange.validate(saveSeats());
        }
        @Override public boolean localSceneRequired() {
            return primaryRecovery.pendingConfirmation() || battleBridge.needsOriginalSceneForSave();
        }
        @Override public String state(long now) {
            var facts=new java.util.TreeMap<String,Object>();
            facts.put("epoch",sessionState.lifecycleEpoch());
            facts.put("hostSent",service.sentSequenceUpperBound());
            if (saveExchange!=null && checkingPeers && !saveSeats().isEmpty()) {
                String observed=campaignReplicator.worldSaveCut(sectorOrNull());
                saveExchange.verifyWorld(observed);
                // The reply signs network addresses. Cold startup knows only the native ids.
                // Include both in each stable sample. Neither can stand in for the other.
                facts.put("sharedWorld",observed);
                facts.put("appliedWorld",campaignReplicator.localWorldCut(sectorOrNull()));
            }
            facts.put("room",java.util.Objects.toString(sessionState.sessionId(),""));
            facts.put("primary",primaryRecovery.coordinator().saveWindow());
            for (var peer:sessionState.peerRegistry().snapshot()) {
                var lease=java.util.Objects.toString(peer.peerSessionId(),"");
                boolean reserved=primaryRecovery.reservedAtCut(peer, now);
                String fingerprint=coop.handshake.CoopChecksum.sha256Text(lease);
                if (reserved) facts.put("primaryOffline", java.util.List.of(peer.playerId(),fingerprint));
                facts.put("peer/"+peer.playerId(),java.util.List.of(reserved ? "RECONNECTING" : peer.status().name(),
                        peer.seedLocked() && (reserved || sessionState.lobbyReleased())?"seed":"lobby",fingerprint));
            }
            for (var entry:peerLifecycle.registry().snapshot().entrySet()) {
                var w=entry.getValue();
                facts.put("drop/"+entry.getKey(),java.util.List.of(w.attachGeneration(),w.openedAtMillis(),w.expiresAtMillis()));
            }
            return coop.compat.CoopNexCommandLedger.json(facts);
        }
    };
    public static Runnable localSaveMarker(Map<String,Object> data) {return CoopRoomSaveCut.local(data);}
    public boolean preparingRoomSave() {return inspectedSession!=null;}
    public static boolean verifySavedRoom(Map<String,Object> data) {
        coop.presence.Flight.Cold cold=coop.presence.Flight.on()?new coop.presence.Flight.Cold():null;
        try {
            if (!CoopRoomSaveCut.intact(data,cold)) {
                coop.presence.Flight.log("SAVE","LOAD_CUT","CHECK","HOLD","NOT_INTACT","","","","");
                if(cold!=null)cold.skipped("NOT_INTACT");
                return false;
            }
            var sector=Global.getSector();
            if(sector==null || sector.getPersistentData()!=data){
                if(cold!=null)cold.skipped(sector==null?"NO_SECTOR":"DIFFERENT_DATA");
                return true;
            }
            return CoopRoomSaveCut.loadedWorld(data,sector,cold);
        }
        catch(RuntimeException | LinkageError invalid) {
            if(cold!=null)cold.skipped("INVALID");
            coop.presence.Flight.caught("LOAD_CUT","INVALID",invalid); return false;
        }
    }

    public void preflightRoomSave() {
        if (service.role()==CoopConnectionRole.HOST && sessionState.sessionId()!=null) {
            coop.presence.Flight.log("SAVE","DEFERRED_GATE","BEFORE","INFO","PREFLIGHT","","","","");
            inboundSchedule.checkDeferredBeforeSave();
            CoopRoomSaveCut.preflight(saveSource);
        }
    }
    private CoopSaveExchange saveExchange;
    private boolean checkingPeers;
    private Runnable saveIdle=()->java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L);
    private final CoopGuestCut guestCut=new CoopGuestCut();
    private String publishedCut="";
    private CoopSaveReceipts publicationReceipts;
    public boolean announcePublication(){
        if(publishedCut.isEmpty()) return false;
        saveCheckpoint.announcePublishedCut();
        return true;
    }
    private boolean checkpointWrite;
    private void clearGuestCut(){
        guestCut.reset(); answeredImage=null; answeredBinding=null; publishedCut="";
    }
    private boolean cutHolding(){
        if(!guestCut.active())return false;
        if(!isGameplaySessionActive() || !peerProvenForOutbound()){
            if(guestCut.writing()){
                saveCheckpoint.cancel();resyncSave(guestCut.request(),"disconnect-during-write");guestCut.finish();
            } else guestCut.park();
            return false;
        }
        boolean writing=guestCut.writing();
        boolean held=guestCut.hold(sessionState.sessionId(),sessionState.localPlayerId(),
                sessionState.peerSessionId(),clockMillis.getAsLong());
        if(!held && writing){
            saveCheckpoint.cancel();resyncSave("","identity-changed");
        }
        return held;
    }
    private String answeredBinding;
    private CoopMessages.Message answeredImage;
    private void answerSaveCut(CoopMessages.Message request) {
        if (service.role()!=CoopConnectionRole.GUEST || !isGameplaySessionActive() || !peerProvenForOutbound()
                || !sessionState.sessionId().equals(request.sessionId()) || request.senderId()==null
                || !request.senderId().equals(sessionState.remotePlayerId())
                || !service.isCurrentInboundConnection(dispatchingConnectionGeneration,request.senderId())) return;
        var fields=CoopMessages.payload(request);
        String player=sessionState.localPlayerId(), lease=sessionState.peerSessionId();
        String id=fields.requiredString("request");
        if (!player.equals(fields.requiredString("owner")) || id.length()>64 || lease==null) return;
        String bind=CoopSaveExchange.binding(id,player,lease);
        if (!bind.equals(fields.requiredString("bind"))) return;
        if ("abort".equals(fields.optionalString("decision",""))) {
            guestCut.cancel(bind,request.seq());
            coop.presence.Flight.log("SAVE","CANCEL_PENDING","RETURN","INFO","HANDLER_RETURNED",id,"","","");
            CoopLog.info(getClass(),"Coop cut ABORT request="+id+" held="+guestCut.active());
            return;
        }
        if(primaryRecovery.pendingConfirmation()){coop.presence.Flight.log("SAVE","ANSWER_GATE","CHECK","HOLD","RECOVERY",id,"",player,"");return;}
        if(guestCut.writing()){coop.presence.Flight.log("SAVE","ANSWER_GATE","CHECK","HOLD","WRITING",id,"",player,"");return;}
        if(saveCheckpoint.isAutosavePending()){coop.presence.Flight.log("SAVE","ANSWER_GATE","CHECK","HOLD","AUTOSAVE",id,"",player,"");return;}
        var sector=sectorOrNull();
        String proof=fields.optionalString("appliedReturn","");
        String hold=sector==null || sector.getPlayerFleet()==null || sector.getPlayerFleet().isInHyperspaceTransition()
                ?"FLEET":battleBridge.saveHold(bind,proof);
        if (!hold.isEmpty()) {
            coop.presence.Flight.log("SAVE","ANSWER_GATE","CHECK","HOLD",coop.presence.Flight.code(hold),id,"",player,"");
            CoopLog.info(getClass(),"Coop cut HELD request="+id+" reason="+hold+" probe="+request.seq()+" seal="+!proof.isEmpty());
            return;
        }
        // The disputed original draft exists only at the producer and cannot be reconstructed
        // from the ship snapshot. Keep the old common generation until evidence is complete.
        if(coop.rewards.CoopSharedRewardService.heldRepair(sector.getPersistentData(),request.senderId(),player)){
            coop.presence.Flight.log("SAVE","ANSWER_GATE","CHECK","HOLD","OWNER_PROOF",id,"",player,"");
            CoopLog.info(getClass(),"Coop shared cut held reason=OWNER_PROOF request="+id);
            return;
        }
        if (!guestCut.active() || !bind.equals(answeredBinding) || answeredImage==null || !request.sessionId().equals(answeredImage.sessionId())) {
            long now=clockMillis.getAsLong();
            // Reject retired and parked probes before applying their world or site rows.
            if(!coop.presence.Flight.check("SAVE","ANSWER_GATE","PREPARE",id,"",player,"",guestCut.canPrepare(request.sessionId(),id,request.seq())))return;
            try {coop.rewards.CoopCrGuard.verifyArchive(sector.getPersistentData());}
            catch(RuntimeException conflict){coop.presence.Flight.caught("CATCH_NET_PUMP","EXISTING_HANDLER",conflict);
                CoopLog.warn(getClass(),"Coop cut HELD request="+id+" reason=unresolvedReadiness",conflict);
                return;
            }
            String cursor=fields.optionalString("cursor","");
            var sites=CoopSaveExchange.commissions(bind,request.seq(),cursor,fields.raw());
            campaignReplicator.verifyRelationsBeforeReply(sector,
                    fields.optionalString("relations",""),fields.optionalString("cursor",""));
            int installed=campaignReplicator.applySaveCommissions(sector,cursor,request.seq(),sites);
            if(!sites.isEmpty())CoopLog.info(getClass(),"Coop cut SITES request="+id+" rows="+sites.size()+" installed="+installed);
            String appliedWorld=campaignReplicator.worldSaveCut(sector,id);
            var image=CoopGuestSnapshotFactory.capture(sector,request.sessionId(),player,sessionState.localName(),
                            storedCampaignIdSupplier.get(),sessionState.seedString(),now);
            if (image==null) return;
            String receipt;
            try { receipt=coop.save.CoopDebrisCargo.saveReceipt(sector,image); }
            catch (RuntimeException conflict) {coop.presence.Flight.caught("CATCH_NET_PUMP","EXISTING_HANDLER",conflict);
                CoopLog.warn(getClass(),"Coop cut HELD request="+id+" reason=invalidDebrisReceipt");
                return;
            }
            if (!appliedWorld.equals(campaignReplicator.worldSaveCut(sector))) {
                CoopLog.info(getClass(),"Coop cut HELD request="+id+" reason=WORLD_CHANGED");
                return;
            }
            if(!coop.presence.Flight.check("SAVE","ANSWER_GATE","START",id,"",player,"",guestCut.start(request.sessionId(),id,bind,request.seq(),now,image)))return;
            guestCut.attest(player,appliedWorld,image);
            guestCut.rememberReceipt(receipt);
            if(!sector.isPaused()){sector.setPaused(true); coop.presence.Flight.log("PAUSE","SAVE_PAUSE","WRITE","INFO","NEW_REQUEST",id,"",player,"","prior",false);}
            else coop.presence.Flight.log("PAUSE","SAVE_PAUSE","READ","UNKNOWN","OWNER_NOT_VISIBLE",id,"",player,"","prior",true);
            CoopLog.info(getClass(),"Coop cut LOCK request="+id+" assets="+CoopGuestCut.fingerprint(image));
            answeredImage=new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,request.sessionId(),service.nextSeq(),now,
                    CoopSaveExchange.response(id,player,lease,receipt.isEmpty()?image:null,request.seq(),appliedWorld,receipt));
            answeredBinding=bind;
        coop.presence.Flight.log("SAVE","GUEST_RESPONSE","GENERATED","OK","SNAPSHOT",id,"",player,"","msgSeq",answeredImage.seq(),"requestSeq",request.seq(),"world",coop.presence.Flight.hash("worldState",appliedWorld),"receipt",!receipt.isEmpty());
            CoopLog.info(getClass(),"Coop cut BUILT request="+id+" probe="+request.seq()+" seq="+answeredImage.seq()
                    +" seat="+player+" image="+receipt.isEmpty()+" seal="+!proof.isEmpty()+" world="+appliedWorld);
        }
        CoopCareerCutTrace.wire("BUILT",answeredImage,service.connectionGeneration(),-1,request.senderId());
        boolean queued=CoopReliableTextParts.send(answeredImage,service::nextSeq,service::send);
        service.flushOutbound();
        coop.presence.Flight.log("SAVE","RESPONSE_FLUSH","RETURN",queued?"INFO":"HOLD","NOT_REMOTE_ACK",id,"","","","queued",queued,"seq",answeredImage.seq());
        CoopLog.info(getClass(),"Coop cut FLUSH request="+id+" seq="+answeredImage.seq()+" queued="+queued);
    }
    private Map<String,CoopSaveExchange.Seat> saveSeats() {
        var seats=new java.util.TreeMap<String,CoopSaveExchange.Seat>();
        for (var peer:sessionState.peerRegistry().snapshot()) {
            if (!peer.seedLocked() || peer.status()!=coop.session.CoopPeerSessionRegistry.Status.CONNECTED) continue;
            var id=peer.playerId();
            if (primaryRecovery.coordinator().hostWaiting()
                    && primaryRecovery.reservedAtCut(peer, clockMillis.getAsLong())) continue;
            long generation=service.peerConnectionGeneration(id);
            if (!peer.handshakeValidated() || generation<=0 || !service.isPeerConnectionProven(generation,id))
                throw new IllegalStateException("保存时席位尚未重新核实 "+id);
            var prior=assetSnapshotSequences.get(id);
            long floor=prior!=null && peer.peerSessionId().equals(prior.lease())?prior.sequence():-1;
            seats.put(id,new CoopSaveExchange.Seat(peer.peerSessionId(),generation,floor));
        }
        return seats;
    }
    private void gatherSave(Map<String,Object> data) {
        coop.presence.Flight.log("SAVE","GATHER_ENTRY","BEFORE","INFO","BEFORE_LOBBY_CHECK","","","","");
        if (!sessionState.lobbyReleased()) return;
        saveSource.expire(clockMillis.getAsLong());
        var seats=saveSeats();
        String sampledRequest;
        saveExchange=new CoopSaveExchange(inspectedSession,sampledRequest=saveCut.request(),storedCampaignIdSupplier.get(),
                sessionState.seedString(),seats,System::nanoTime);
        if (!seats.isEmpty()) {
            campaignReplicator.publishRelationsBeforeCut();
            String currentWorld=campaignReplicator.worldSaveCut(sectorOrNull(),saveCut.request());
            saveExchange.requireWorld(currentWorld);
        coop.presence.Flight.log("SAVE","WORLD_AT_CUT","READ","OK","HOST",sampledRequest,"","","","world",coop.presence.Flight.hash("worldState",currentWorld),"count",seats.size());
            CoopLog.info(getClass(),"Coop cut OPEN request="+saveCut.request()+" seats="+seats.keySet()
                    +" at="+clockMillis.getAsLong()+" world="+currentWorld);
        }
        var sites=seats.isEmpty()?List.<List<String>>of():campaignReplicator.saveCommissions(sectorOrNull());
        saveExchange.collect(id->{
            long sent=service.nextSeq();
            coop.presence.Flight.log("SAVE","PROBE_BUILT","BEFORE","INFO","REQUEST",sampledRequest,"",id,"","conn",seats.get(id).generation(),"seq",sent);
        CoopCareerCutTrace.event("PROBE",()->"request="+coop.util.CoopCutTrace.tag(saveCut.request())
                    +" seat="+coop.util.CoopCutTrace.tag(id)+" gen="+seats.get(id).generation()+" probe="+sent);
            String proof=battleBridge.appliedReturnProof(id,CoopSaveExchange.binding(saveCut.request(),id,seats.get(id).lease()));
            CoopLog.info(getClass(),"Coop cut PROBE request="+saveCut.request()+" seat="+id+" seq="+sent
                    +" seal="+!proof.isEmpty()+" at="+clockMillis.getAsLong());
            service.sendToPeerIfConnected(id,new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REQUEST,
                    inspectedSession,sent,clockMillis.getAsLong(),saveExchange.probe(id,sent,proof,sites)));
        },()->{
            service.flushOutbound();
            saveSource.expire(clockMillis.getAsLong());
            if(coop.presence.Flight.on()) coop.presence.Flight.enter(sampledRequest);
            try {inboundSchedule.drainSave(entry->{
                long generation=entry.connectionGeneration();
                var who=entry.message().senderId();
                if (service.isCurrentInboundConnection(generation,who) && service.isPeerConnectionProven(generation,who))
                    saveExchange.accept(entry.message(),generation,clockMillis.getAsLong());
            });} finally {coop.presence.Flight.leave();}
            if (!seats.equals(saveSeats())) throw new IllegalStateException("联机席位已变更，请重新保存");
        },saveIdle);
        saveExchange.validate(saveSeats());
        if (!seats.isEmpty()) saveExchange.verifyWorld(campaignReplicator.worldSaveCut(sectorOrNull()));
        saveExchange.stage(data,(player,reply)->{
            String lease=seats.get(player).lease();
            CoopGuestSnapshotStore.publish(player,reply.image());
            coop.presence.Flight.log("SAVE","STAGE_PEER","RETURN","INFO","SNAPSHOT_PUBLISHED",sampledRequest,"",player,"");
            long observedSequence;
            assetSnapshotSequences.put(player,new GuestSnapshotSequence(lease,observedSequence=reply.sequence()));
            coop.presence.Flight.log("SAVE","STAGE_PEER","WRITE","INFO","SEQUENCE_STORED",sampledRequest,"",player,"","seq",observedSequence);
            careerChannel.acceptGuestAssetCheckpoint(reply.image(),lease,true);
            coop.presence.Flight.log("SAVE","STAGE_PEER","RETURN","INFO","ASSET_HANDLER_RETURNED",sampledRequest,"",player,"","sideEffects","UNKNOWN");
        });
    }
    private String inspectedSession;
    private long inspectedEpoch;
    public void preflightRoomSave(com.fs.starfarer.api.campaign.SectorAPI sector) {
        coop.presence.Flight.log("SAVE","HOST_PRECHECK","BEFORE","INFO","BEFORE_ROLE_CHECK","","","","");
        if (service.role()!=CoopConnectionRole.HOST || sessionState.sessionId()==null) return;
        coop.presence.Flight.log("SAVE","DEFERRED_GATE","BEFORE","INFO","INSPECT","","","","");
        inboundSchedule.checkDeferredBeforeSave();
        publishedCut="";
        battleBridge.verifyHostedSave(sector.getPersistentData(),clockMillis.getAsLong());
        saveCut.inspect(sector.getPersistentData(),saveSource,clockMillis.getAsLong());
        inspectedSession=sessionState.sessionId();
        inspectedEpoch=sessionState.lifecycleEpoch();
        gatherSave(sector.getPersistentData());
    }
    private void verifyGuestWrite(com.fs.starfarer.api.campaign.SectorAPI sector) {
            coop.rewards.CoopCrGuard.verifyArchive(sector.getPersistentData());
            var current=CoopGuestSnapshotFactory.capture(sector,sessionState.sessionId(),sessionState.localPlayerId(),
                    sessionState.localName(),storedCampaignIdSupplier.get(),sessionState.seedString(),clockMillis.getAsLong());
            String writeRequest;
            CoopLog.info(getClass(),"Coop cut WRITE request="+(writeRequest=guestCut.request())+" assets="+CoopGuestCut.fingerprint(current));
            guestCut.verify(current);
            guestCut.verifyReceipt(coop.save.CoopDebrisCargo.saveReceipt(sector,current));
            coop.presence.Flight.log("SAVE","PERSONAL_VERIFY","VERIFY","OK","IMAGE_AND_RECEIPT",writeRequest,"","","");
            if(guestCut.recovered())guestCut.verifyRecovered(campaignReplicator.worldSaveCut(sector),current);
    }

    public void captureRoomSave(com.fs.starfarer.api.campaign.SectorAPI sector) {
        if(checkpointWrite && guestCut.writing()){
            verifyGuestWrite(sector);
        }
        if(service.role()==CoopConnectionRole.HOST && sessionState.sessionId()!=null){
            coop.presence.Flight.log("SAVE","DEFERRED_GATE","BEFORE","INFO","CAPTURE","","","","");
            inboundSchedule.checkDeferredBeforeSave();
        }
        if (inspectedSession!=null) {
            saveCut.requireOpen();
            if (saveExchange!=null && sector!=null) {
                saveSource.expire(clockMillis.getAsLong());
                saveExchange.validate(saveSeats());
                checkingPeers=true;
                saveCut.peers(saveExchange.proofs(sector.getPersistentData()));
            }
            if (sector==null || service.role()!=CoopConnectionRole.HOST
                    || !inspectedSession.equals(sessionState.sessionId()) || inspectedEpoch!=sessionState.lifecycleEpoch())
                throw new IllegalStateException("存档过程中联机会话已改变");
        }
        if (sector!=null && service.role()==CoopConnectionRole.HOST && sessionState.sessionId()!=null)
            saveCut.capture(sector.getPersistentData(),saveSource,clockMillis);
    }
    public void finishRoomSave(boolean published) {
        try {
            if (published && inspectedSession!=null && (service.role()!=CoopConnectionRole.HOST
                    || !inspectedSession.equals(sessionState.sessionId()) || inspectedEpoch!=sessionState.lifecycleEpoch())) {
                saveCut.finish(true);
                throw new IllegalStateException("保存期间房间改变，禁止向新会话广播旧检查点");
            }
            if(inspectedSession!=null)CoopLog.info(getClass(),"Coop cut FINISH published="+published+" at="+clockMillis.getAsLong());
            saveCut.finish(published);
            if(saveExchange!=null && inspectedSession!=null && service.role()==CoopConnectionRole.HOST
                    && inspectedSession.equals(sessionState.sessionId()) && inspectedEpoch==sessionState.lifecycleEpoch()){
                if(published){
                    publishedCut=saveExchange.requestId();
                    publicationReceipts=saveExchange.publication();
        coop.presence.Flight.log("SAVE","HOST_PUBLICATION","WRITE","OK","PERSONAL_PENDING",publishedCut,"","","");
                    CoopCareerCutTrace.event("PUBLISHED",()->"request="+coop.util.CoopCutTrace.tag(publishedCut));
                }
                else try{
                    saveExchange.cancelProbes((player,body)->service.sendToPeerIfConnected(player,
                            new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REQUEST,inspectedSession,
                                    service.nextSeq(),clockMillis.getAsLong(),body)));
                    service.flushOutbound();
                } catch(RuntimeException ex){coop.presence.Flight.caught("CATCH_NET_PUMP","EXISTING_HANDLER",ex);CoopLog.warn(getClass(),"Coop cut abort send failed; guest lock expires",ex);}
            }
            if (battleBridge != null) {
                if (published && inspectedSession == null && !checkpointWrite
                        && service.role() == CoopConnectionRole.GUEST) {
                    battleBridge.reportPreBattlePersonalWrite();
                } else {
                    battleBridge.reportPreBattlePublication(published && inspectedSession != null);
                }
            }
        } finally { inspectedSession=null; saveExchange=null; checkingPeers=false; }
    }

    public void beforeMarketRestockSave() { dockedFleetLogistics.beforeSave(); marketDialogMemory.beforeSave(); campaignReplicator.beforeMarketRestockSave(); }
    public void afterMarketRestockSave() { try { campaignReplicator.afterMarketRestockSave(); } finally {
            try { marketDialogMemory.afterSave(isSessionPlayable()?sectorOrNull():null); }
            finally { dockedFleetLogistics.afterSave(sectorOrNull()); }
        } }
    public void releaseMarketUiState() { jumpInteractionHold.sync(null,false);coreUiHotkeys.sync(null,false);dockedFleetLogistics.sync(sectorOrNull(),false);marketDialogMemory.release();hostMarketUiClock.sync(sectorOrNull(),false); }

    private void syncInteractionGate() {
        if (service.role() == CoopConnectionRole.NONE
                || !service.isConnected()
                || !isGameplaySessionActive()) {
            resetInteractionState();
            campaignReplicator.syncTradingMarkets(java.util.Set.of());
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            jumpInteractionHold.sync(sector, coreUiSessionActive());
            detectLocalInteraction(sector);
            var claims = interactionGate.claims();
            interactionTargets.retainClaims(sector, claims);
            java.util.Set<String> tradingMarkets = new java.util.HashSet<>();
            for (var claim : claims) {
                var target = interactionMarketTarget(sector, claim.entityId());
                if (coop.time.CoopMarketTradePolicy.isMarket(target)) tradingMarkets.add(target.getMarket().getId());
            }
            campaignReplicator.syncTradingMarkets(tradingMarkets);
            applyLocalBlocking(sector);
            pollClaimWait();
        } catch (RuntimeException | LinkageError ex) {coop.presence.Flight.caught("CATCH_NET_PUMP","EXISTING_HANDLER",ex);
            CoopLog.warn(CoopNetPump.class, "Failed to sync coop interaction gate", ex);
        }
    }

    /**
     * Phase 20 M6: tell the guest once when the host has not answered its claim within
     * {@code max(1000, 4 x p95 RTT)} ms. The dialog stays open and usable either way — this is an
     * affordance, not a gate. Bypasses {@link #postFeed}'s per-kind rate limit on purpose: the tracker
     * already emits at most one line per claim, and two different docks a few seconds apart are two
     * things the player wants to hear about, not a flap.
     */
    private void pollClaimWait() {
        if (service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        String entityName = claimWaitTracker.pendingEntityName();
        String warning = claimWaitTracker.pollWarning(clockMillis.getAsLong(), p95RttMillisOrZero());
        if (warning == null) {
            return;
        }
        coop.ui.CoopFeed.post(warning, FEED_WARN_COLOR);
        intelFeed.noteEvent(warning + " (" + entityName + ")");
        CoopLog.info(CoopNetPump.class, "Coop interaction claim unanswered after "
                + coop.interaction.CoopClaimWaitTracker.waitThresholdMillis(p95RttMillisOrZero())
                + " ms entity=" + entityName);
    }

    /**
     * Is either client inside a battle right now? The bridge's own flags answer for both sides on both
     * roles; the shared combat pause intent is folded in because on the host it is asserted at
     * {@code BATTLE_BEGIN} time, one step ahead of anything else that could tell us.
     */
    private boolean eitherSideInCombat() {
        return battleBridge.isAnyCoopBattleActive() || pauseCoordinator.eitherInCombat();
    }

    /** The measured p95 RTT with "no sample yet" folded to 0 (the unmeasured/loopback contract). */
    private int p95RttMillisOrZero() {
        Integer p95 = linkQuality.p95RttMillis();
        return p95 == null ? 0 : p95;
    }

    private void detectLocalInteraction(SectorAPI sector) {
        var opened = CoopLocalInteraction.observe(sector, service.role() == CoopConnectionRole.GUEST,
                jumpInteractionHold, battleBridge::usesBattleInteractionGate);
        String currentEntityId = opened.claim().id();
        if (opened.battleOwned()) {
            releaseSharedEncounterInteraction(currentEntityId);
            return;
        }
        if (forceCloseRejectedDialog(opened.visible().id(), opened.visible().name(), opened::dismissRejected)) {
            if (opened.clearTransitAfterRejection()) jumpInteractionHold.clear();
            return;
        }

        if (Objects.equals(currentEntityId, localInteractionEntityId)) {
            return;
        }

        // The local interaction we were tracking has ended (dialog closed or target changed):
        // release the claim and tell the remote client.
        if (localInteractionEntityId != null) {
            sendInteractionRelease(localInteractionEntityId);
            if (service.role() == CoopConnectionRole.HOST) {
                interactionGate.release(localInteractionEntityId, sessionState.localPlayerId());
            }
            localInteractionEntityId = null;
        }

        // A new local interaction just opened: host arbitrates locally and broadcasts the accept;
        // guest requests the claim from the host. A still-rejected entity is skipped so a dialog
        // that reopens inside the forced-close window cannot restart the claim/reject ping-pong.
        if (currentEntityId != null && !rejectTracker.isRejected(currentEntityId)) {
            beginLocalInteraction(currentEntityId, opened.claim().name(), opened.battleRequestTarget());
        }
    }

    private void releaseSharedEncounterInteraction(String currentEntityId) {
        if (currentEntityId != null) {
            rejectTracker.onDialogClosed(currentEntityId);
            claimWaitTracker.onAnswered(currentEntityId);
        }
        if (localInteractionEntityId == null) return;
        // This branch deliberately retains the sent id across transport callbacks. The ordinary
        // interaction-change path above deliberately reads the current field after sending.
        String released = localInteractionEntityId;
        sendInteractionRelease(released);
        if (service.role() == CoopConnectionRole.HOST)
            interactionGate.release(released, sessionState.localPlayerId());
        rejectTracker.onDialogClosed(released);
        localInteractionEntityId = null;
    }

    /**
     * Phase 18 forced close: dismiss the local player's dialog for an entity whose claim the host
     * rejected, on the frame after the reject arrived, and keep re-issuing until it is gone.
     *
     * <p>Narrow by construction — {@link CoopRejectTracker#onFrame} only fires while the dialog
     * currently open is the rejected one, so a dialog on any other entity is never touched.
     *
     * <p>Interaction with the rest of the guest machinery is passive: the input blocker is
     * suspended/unsuspended by {@code syncGuestInputBlocker} from whether a blocking screen is
     * open, so it releases by itself on the frame after the dialog goes; and nothing here touches
     * {@code setPaused} — the guest's screen-pause intent simply stops being sent once the dialog
     * closes, and the host's snapshot resumes driving the guest clock.
     *
     * @return true when a dismissal was issued this frame (the caller skips its claim/release
     *         bookkeeping while the close is in flight).
     */
    private boolean forceCloseRejectedDialog(CampaignUIAPI ui, InteractionDialogAPI dialog,
                                             String openEntityId, String openEntityName) {
        return forceCloseRejectedDialog(openEntityId, openEntityName,
                banner -> CoopLocalInteraction.dismissRejected(ui, dialog, openEntityId, banner));
    }

    private boolean forceCloseRejectedDialog(String openEntityId, String openEntityName, Consumer<String> dismiss) {
        CoopRejectTracker.Action action = rejectTracker.onFrame(openEntityId);
        if (action == CoopRejectTracker.Action.NONE) return false;
        try {
            String banner = null;
            if (action == CoopRejectTracker.Action.DISMISS_AND_NOTIFY) {
                String name = openEntityName == null || openEntityName.isEmpty() ? "此地点" : openEntityName;
                String holderId = rejectTracker.holderFor(openEntityId);
                if (holderId == null) holderId = interactionGate.holderOf(openEntityId);
                banner = interactionPlayerName(holderId) + "正在使用“" + name + "”，请稍后重试。";
            }
            dismiss.accept(banner);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to force-close rejected interaction dialog entityId=" + openEntityId, ex);
        }
        return true;
    }

    /** Resolve the actual visitor, never the host that relayed the authoritative decision. */
    private String interactionPlayerName(String playerId) {
        if (playerId == null || playerId.isBlank()) return "其他玩家";
        // Guests know other guests through the host's lobby roster, not a direct connection.
        String known = interactionPlayerNames.get(playerId);
        if (known != null && !known.isBlank()) return known;
        var row = lobbyFlow.row(playerId);
        if (row != null && row.name() != null && !row.name().isBlank()) return row.name();
        String name = displayNameFor(playerId);
        if (!playerId.equals(name) && name != null && !name.isBlank()) return name;
        name = playerFleetMirrorRegistry.playerNameFor(playerId);
        return name == null || name.isBlank() ? "其他玩家" : name;
    }

    private String occupiedJumpNotice(String entityId) {
        String holder = interactionGate.holderOf(entityId);
        if (holder == null || holder.equals(sessionState.localPlayerId())) return null;
        return interactionPlayerName(holder) + "正在使用此跳跃点，请等其完成跃迁后重试。";
    }

    /** Primary compatibility peer name for two-player connection status. */
    private String remoteDisplayName() {
        String name = sessionState.remoteName();
        return name == null || name.isEmpty() ? "另一名玩家" : name;
    }

    /**
     * Phase 18: {@code reportPlayerClosedMarket} routed through the campaign replicator. Only a
     * confirmation signal for the reject bookkeeping — see {@link CoopRejectTracker} for why the
     * per-frame observation stays authoritative — and the hook Phase 24's diff-on-close will use.
     */
    private void onLocalMarketClosed(String entityId, String marketId) {
        var target = coop.time.CoopMarketTradePolicy.marketEntity(sectorOrNull(), entityId);
        if (target != null) entityId = coop.time.CoopMarketTradePolicy.interactionEntityId(target);
        if (rejectTracker.onDialogClosed(entityId) || rejectTracker.onDialogClosed(marketId)) {
            CoopLog.info(CoopNetPump.class, "Coop rejected interaction cleared by market close"
                    + " marketId=" + marketId);
        }
    }

    private void beginLocalInteraction(String entityId, String entityName, String battleTarget) {
        localInteractionEntityId = entityId;
        String localPlayerId = sessionState.localPlayerId();
        if (service.role() == CoopConnectionRole.HOST) {
            CoopInteractionGate.ClaimResult result = interactionGate.arbitrate(entityId, localPlayerId, entityName);
            if (result.accepted()) {
                CoopMessages.Message accept = CoopMessages.interactionAccept(
                        sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                        entityId, localPlayerId, entityName, result.hostSeq());
                service.send(accept);
                log("outbound", accept);
            } else if (rejectTracker.onRejected(entityId, result.rejectedByPlayerId())) {
                // Phase 18 applied to the host's own lost race. Logging it and leaving the dialog up
                // put both players in the same shop - exactly the state this gate exists to prevent,
                // and the host is the side whose open market screen the guest's re-open re-rolls.
                // The same tracker the guest uses closes it on the next frame, banner included, and
                // localInteractionEntityId stays set so no re-claim loop starts.
                CoopLog.warn(CoopNetPump.class, "Host opened interaction on entityId=" + entityId
                        + " already claimed by " + result.rejectedByPlayerId()
                        + "; closing the local dialog");
            }
        } else {
            CoopMessages.Message claim = CoopMessages.interactionClaim(
                    sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                    entityId, entityName, localPlayerId, battleTarget);
            service.send(claim);
            log("outbound", claim);
            // Phase 20 M6: start the round-trip clock. The dialog is already open (optimistic model);
            // this only decides when the player is told that the confirmation is taking a while.
            claimWaitTracker.onClaimSent(entityId, entityName, clockMillis.getAsLong());
        }
    }

    private void sendInteractionRelease(String entityId) {
        // The player closed the dialog. Whatever the host was going to say about it no longer needs
        // a "still waiting" notice attached to a screen that is gone.
        claimWaitTracker.onAnswered(entityId);
        CoopMessages.Message release = CoopMessages.interactionRelease(
                sessionState.sessionId(), service.nextSeq(), clockMillis.getAsLong(),
                entityId, sessionState.localPlayerId());
        service.send(release);
        log("outbound", release);
    }

    private void applyLocalBlocking(SectorAPI sector) {
        String localPlayerId = sessionState.localPlayerId();
        CoopInteractionClaim blocking = localPlayerId == null
                ? null
                : interactionGate.blockingClaimFor(localPlayerId, claim -> {
                    var target = interactionMarketTarget(sector, claim.entityId());
                    return !battleBridge.isRemotePlayerInCombat(claim.playerId())
                            && !interactionTargets.knownJumpPoint(claim.entityId())
                            && !coop.time.CoopMarketTradePolicy.isMarket(target);
                });
        if (blocking != null) {
            CampaignUIAPI ui = sector.getCampaignUI();
            if (ui != null) {
                // Engine-level guard: stop a new interaction dialog from opening this frame.
                ui.setDisallowPlayerInteractionsForOneFrame();
            }
            // Guest-only input lock (consume world input except camera). No-op on host.
            timeLock.setInteractionBlocked(true);
            String noticeKey = blocking.entityId() + "\n" + blocking.playerId() + "\n" + blocking.entityName();
            if (!noticeKey.equals(lastBlockedInteractionKey)) {
                if (ui != null) {
                    ui.addMessage(interactionPlayerName(blocking.playerId()) + "正在与此地点交互：" + blocking.entityName());
                }
                lastBlockedInteractionKey = noticeKey;
            }
        } else {
            timeLock.setInteractionBlocked(false);
            lastBlockedInteractionKey = null;
        }
    }

    /** A classification hint only; claim admission and native execution keep their fresh lookup. */
    private SectorEntityToken interactionMarketTarget(SectorAPI sector, String entityId) {
        return interactionTargets.marketEntity(sector, entityId, clockMillis.getAsLong(),
                COLONY_MANAGEMENT_ENTITY_ID.equals(entityId) || npcFleetRegistry.containsFleetId(entityId));
    }

    private void resetInteractionState() {
        paymentRetry.clear();
        jumpInteractionHold.sync(null, false);
        interactionTargets.clear();
        interactionPlayerNames.clear();
        // Session end / disconnect also ends any pending forced close and drops parked claims: the
        // dialog the rejection referred to belongs to a session that no longer exists.
        boolean hadRejection = rejectTracker.clear();
        claimWaitTracker.clear();
        boolean hadDelayedClaims = !delayedInteractionClaims.isEmpty();
        delayedInteractionClaims.clear();
        // The gate itself is asked, not just the four side flags. A remote claim accepted inside
        // this frame's inbound drain is recorded in the gate and in none of them (applyLocalBlocking
        // has not run for it yet), so a link that dies on that same frame used to skip the clear and
        // carry the claim into the next session, where it blocked every local interaction.
        if (localInteractionEntityId == null && lastBlockedInteractionKey == null
                && !hadRejection && !hadDelayedClaims && interactionGate.isEmpty()) {
            return;
        }
        localInteractionEntityId = null;
        lastBlockedInteractionKey = null;
        interactionGate.clear();
        try {
            timeLock.setInteractionBlocked(false);
        } catch (RuntimeException ex) {
            // No active sector to clear the blocker on; the blocker is removed by syncGuestInputBlocker.
        }
    }

    private String lastDialogDebug = "";

    /**
     * Dormant diagnostic (guest only), off unless {@link CoopDebug#diagnosticsEnabled()}: logs the
     * interaction-dialog + coop gate/pause state whenever it changes, to investigate why a guest's
     * station dialog options fail to repopulate after exiting the trade core tab. {@code hasOptions()}
     * distinguishes a population failure (false) from a pure render glitch (true).
     */
    private void debugDialogState() {
        if (!CoopDebug.diagnosticsEnabled()
                || service.role() != CoopConnectionRole.GUEST || !isGameplaySessionActive()) {
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            CampaignUIAPI ui = sector.getCampaignUI();
            if (ui == null) {
                return;
            }
            InteractionDialogAPI dialog = ui.getCurrentInteractionDialog();
            String state;
            if (dialog == null) {
                state = "dialog=none"
                        + " coreTab=" + ui.getCurrentCoreTab()
                        + " showDialog=" + ui.isShowingDialog()
                        + " showMenu=" + ui.isShowingMenu()
                        + " paused=" + sector.isPaused();
            } else {
                SectorEntityToken target = dialog.getInteractionTarget();
                boolean hasOptions = false;
                try {
                    hasOptions = dialog.getOptionPanel() != null && dialog.getOptionPanel().hasOptions();
                } catch (RuntimeException ignored) {
                    // option panel not ready this frame
                }
                String localPlayerId = sessionState.localPlayerId();
                CoopInteractionClaim blocking = localPlayerId == null
                        ? null : interactionGate.blockingClaimFor(localPlayerId);
                state = "dialog=" + (target == null ? "null" : target.getId())
                        + " hasOptions=" + hasOptions
                        + " coreTab=" + ui.getCurrentCoreTab()
                        + " showDialog=" + ui.isShowingDialog()
                        + " paused=" + sector.isPaused()
                        + " inFastAdvance=" + sector.isInFastAdvance()
                        + " blocked=" + (blocking != null)
                        + " screenOwnsInput=" + isVanillaBlockingScreenOpen(sector)
                        + " trackedEntity=" + localInteractionEntityId;
            }
            if (!state.equals(lastDialogDebug)) {
                CoopLog.info(CoopNetPump.class, "Coop dialog-debug " + state);
                lastDialogDebug = state;
            }
        } catch (RuntimeException | LinkageError ex) {
            // diagnostics must never disrupt the pump
        }
    }

    /**
     * Phase 14 solo own-fleet combat. Drives the battle lifecycle on the engaging client, the shared
     * combat pause intent on the host, and the spectator status panel on whichever client is not
     * fighting. Runs while paused (the spectator's world is paused by definition) and while the
     * session is down, so the bridge can log a discarded battle result and release the panel.
     */
    private void tickBattleBridge() {
        flushSharedAllyResults();
        try {
            battleBridge.tickCampaign(Global.getSector(), isGameplaySessionActive(), clockMillis.getAsLong());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to tick coop battle bridge", ex);
        }
    }

    private void handleBattleMessage(CoopMessages.Message message) {
        handleBattleMessage(new CoopNetService.Inbound(message, dispatchingConnectionGeneration));
    }

    private void handleBattleMessage(CoopNetService.Inbound receipt) {
        var message = receipt.message();
        if (!isGameplaySessionActive()) {
            CoopLog.warn(CoopNetPump.class,
                    "Coop ignoring pre-session battle message type=" + message.type());
            return;
        }
        // A claimed player id/recipient lease is not proof of this socket. In
        // particular, stale FIFO tail packets and spare reconnect sockets must
        // never acquire tactical pause or delegated authority controls.
        if ((battleBridge.inboundRequiresProvenSocket(message.type())
                || message.type()==CoopMessages.Type.BATTLE_BEGIN && CoopMessages.payload(message).raw().containsKey("soloFreeV1")
                || message.type()==CoopMessages.Type.BATTLE_END && CoopMessages.payload(message).raw().containsKey("soloMember"))
                && !service.isPeerConnectionProven(receipt.connectionGeneration(), message.senderId())) return;
        battleBridge.handle(message);
    }

    /**
     * Phase 15 host side: the guest fought a battle and is reporting its campaign consequences. Only
     * the host integrates — {@code BATTLE_RESULT} is a guest&rarr;host report, never a broadcast.
     */
    private boolean applyWitnessedWorld(CoopBattleResult result) {
        if (service.role()!=CoopConnectionRole.HOST || !isGameplaySessionActive()) return false;
        String patrol=battleBridge.applyWitnessedPatrol(result);
        return patrol!=null && battleResultReconciler.applyWitnessed(result,battleBridge.witnessedStation(result),patrol);
    }
    private void handleBattleResult(CoopNetService.Inbound receipt) {
        var message = receipt.message();
        if (service.role() != CoopConnectionRole.HOST || !isGameplaySessionActive()) {
            return;
        }
        try {
            CoopMessages.Payload payload = CoopMessages.payload(message);
            String battleId = payload.requiredString("battleId");
            String engagingPlayerId = payload.requiredString("engagingPlayerId");
            if (!acceptsBattleResultOrigin(message, battleId, engagingPlayerId)) {
                return;
            }
            if (battleBridge.consumeWitnessedResult(message,service.isPeerConnectionProven(
                    receipt.connectionGeneration(),engagingPlayerId))) return;
            if(!battleBridge.delegatedCampaignResultAllowed(message)){CoopLog.warn(CoopNetPump.class,"Coop delegated campaign result blocked until room return commit");return;}
            CoopBattleResult result = CoopBattleResult.decode(
                    battleId,
                    engagingPlayerId,
                    payload.requiredString("outcome"),
                    (int) payload.requiredLong("engagingFleetSize"),
                    payload.requiredString("body"));
            if (!battleBridge.canApplyEncounterTargets(result, payload.optionalString("patrolReceiptV1", ""),
                    service.isPeerConnectionProven(receipt.connectionGeneration(), engagingPlayerId),message.seq())) {
                CoopLog.warn(CoopNetPump.class, "Coop battle result names a fleet in another active encounter");
                return;
            }
            var station = battleBridge.prepareStationResult(result, payload.raw().containsKey("stationReceiptV1")
                    ? payload.requiredString("stationReceiptV1") : "");
            var sector = Global.getSector();
            rememberExplorationDefeats(sector, result, battleId, engagingPlayerId);
            if (service.isPeerConnectionProven(receipt.connectionGeneration(), engagingPlayerId)) {
                coop.career.CoopZigguratVictory.applyGuestSoloReturn(sector, result);
                coop.career.NativePlanetkillerStart.recordGuestNexusVictory(sector, result);
            }
            // Dedup guarantee: apply() is the battle-id ledger and returns false for a repeat, so a
            // resent BATTLE_RESULT cannot double-count the guest's battle.
            if (battleResultReconciler.apply(result, station, battleBridge.preparedPatrolTarget(battleId))) {
                careerChannel.recordDiktatBattleResult(result);
                battleBridge.confirmWorldResult(message);
                battleBridge.reconciledBounty(result);
                statistics.noteBattleForStats(result);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to apply BATTLE_RESULT", ex);
        }
    }

    private void rememberExplorationDefeats(SectorAPI sector, CoopBattleResult result, String battleId, String player) {
        if (sector == null || !"WIN".equals(result.outcome())) return;
        for (var target : result.destroyedFleetIds()) {
            if (!target.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)) continue;
            var defeat = coop.career.CoopEncounterRounds.defeat(sector.getPersistentData(), battleId, target);
            if (defeat == null || !defeat.returnSettled() || !player.equals(defeat.authority())) continue;
            coop.campaign.CoopDefenderMarker.remember(sector, battleId, target,
                    coop.campaign.CoopExplorationDefenders.resolve(sector, target));
        }
    }

    private boolean ownerRosterHasZiggurat(String owner, String member) {
        return ownerRosterZigguratPresence(owner, member) == CoopDiktatHullPresence.PRESENT;
    }

    private CoopDiktatHullPresence ownerRosterZigguratPresence(String owner, String member) {
        if (!isReadyRosterRecipient(owner) || !service.isPeerConnected(owner)) return CoopDiktatHullPresence.UNKNOWN;
        var cache = playerFleetMirrorRegistry.rosterCacheFor(owner);
        var roster = cache == null ? null : cache.current();
        return CoopDiktatHullPresence.in(owner, member, roster, hullId -> {
            var settings = Global.getSettings();
            var hull = settings == null ? null : settings.getHullSpec(hullId);
            return hull != null && "ziggurat".equals(hull.getBaseHullId());
        });
    }

    private Set<String> commissionRoster(String player) {
        var peer = sessionState.peerRegistry().find(player).orElse(null);
        if (peer == null || !peer.seedLocked() || !peer.handshakeValidated()
                || !Objects.equals(peer.sessionId(), sessionState.sessionId())) return Set.of();
        var cache = playerFleetMirrorRegistry.rosterCacheFor(player);
        var roster = cache == null ? null : cache.current();
        if (roster == null || !player.equals(roster.playerId()) || roster.members().size() > coop.save.CoopGuestSnapshotRecoveryExecutor.MAX_SHIPS) return Set.of();
        return roster.members().stream().map(coop.fleet.CoopFleetSnapshot.Member::fleetMemberId)
                .filter(id -> id != null && !id.isBlank() && id.length() <= 256)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * A campaign result mutates host-owned fleets, so its claimed owner must be the authenticated
     * TCP peer and, on new builds, must match the session/player namespace embedded in battleId.
     * Legacy opaque ids remain accepted only for the one-peer compatibility transport.
     */
    private boolean acceptsBattleResultOrigin(CoopMessages.Message message, String battleId,
                                              String engagingPlayerId) {
        String senderId = message.senderId() == null ? "" : message.senderId().trim();
        String ownerId = engagingPlayerId == null ? "" : engagingPlayerId.trim();
        if (senderId.isEmpty()) {
            CoopLog.warn(CoopNetPump.class, "Coop rejected BATTLE_RESULT without an authenticated TCP sender "
                    + "engagingPlayerId=" + ownerId + " battleId=" + battleId);
            return false;
        }
        if (!Objects.equals(message.sessionId(), sessionState.sessionId())) {
            CoopLog.warn(CoopNetPump.class, "Coop rejected BATTLE_RESULT for a different session sender="
                    + senderId + " envelopeSession=" + message.sessionId()
                    + " currentSession=" + sessionState.sessionId() + " battleId=" + battleId);
            return false;
        }
        if (ownerId.isEmpty() || !senderId.equals(ownerId)) {
            CoopLog.warn(CoopNetPump.class, "Coop rejected BATTLE_RESULT sender/player mismatch sender="
                    + senderId + " engagingPlayerId=" + ownerId + " battleId=" + battleId);
            return false;
        }
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                sessionState.peerRegistry().find(senderId).orElse(null);
        if (peer == null || !peer.handshakeValidated() || !peer.seedLocked()) {
            CoopLog.warn(CoopNetPump.class, "Coop rejected BATTLE_RESULT from a peer that is not "
                    + "handshake/seed-lock ready sender=" + senderId + " battleId=" + battleId);
            return false;
        }
        if (coop.combat.CoopBattleIdentity.isNamespacedId(battleId)) {
            if (!coop.combat.CoopBattleIdentity.belongsTo(
                    battleId, message.sessionId(), ownerId)
                    || !message.sessionId().equals(sessionState.sessionId())) {
                CoopLog.warn(CoopNetPump.class, "Coop rejected BATTLE_RESULT with foreign battle identity "
                        + "sender=" + senderId + " session=" + message.sessionId()
                        + " currentSession=" + sessionState.sessionId() + " battleId=" + battleId);
                return false;
            }
        } else if (service.peerCapacity() > 1) {
            CoopLog.warn(CoopNetPump.class, "Coop rejected legacy unscoped BATTLE_RESULT on multi-peer "
                    + "transport sender=" + senderId + " battleId=" + battleId);
            return false;
        }
        return true;
    }

    // ---- Phase 33: AI-ally battles ---------------------------------------------------------------

    /**
     * The piloting side, once per frame: ask the partner's mirror whether vanilla pulled it into a
     * battle here, and whether that battle has finished.
     *
     * <p>Both halves are one-shot by construction - {@code takeAllyBattleJoin} and
     * {@code takeAllyBattleOutcome} hand their value over once per battle and then answer null - so
     * this is a poll rather than a listener, and a frame that has nothing to report costs two null
     * checks.
     *
     * <p><b>Why a poll at all, and why here.</b> The 2026-09-20 spike measured the join landing on
     * the guest's engine only after the encounter dialog closed, because no per-frame mod code runs
     * under a blocking screen. There is no callback for "vanilla added a fleet to a battle", so the
     * mirror watches its own {@code getBattle()} and the pump reads what it saw the next frame it
     * gets one. The step sits in the battle-bridge slot, immediately behind
     * {@link #tickBattleBridge()} and ahead of {@link #syncFleetMirror()}: the bridge has already
     * settled this frame's battle lifecycle, and taking the outcome is what releases the mirror's
     * member-state freeze, so doing it before the snapshot apply means the freeze ends and the
     * owner's next snapshot lands in the same frame instead of one later.
     */
    private void tickAllyBattle() {
        if (!isGameplaySessionActive()) {
            return;
        }
        try {
            coop.combat.CoopAllyBattleJoin join = fleetMirror.takeAllyBattleJoin();
            if (join != null) {
                sendAllyBattleJoin(join);
            }
            if (allyTransfer != null && !Objects.equals(allyTransfer.session,sessionState.sessionId())) {
                allyTransfer.mirror.finishAllyBattleOutcome(allyTransfer.original);
                allyTransfer=null;
            }
            if (allyTransfer == null) {
                var outcome=fleetMirror.peekAllyBattleOutcome();
                // Also support mirrors implementing only the original destructive read.
                if (outcome==null) outcome=fleetMirror.takeAllyBattleOutcome();
                if (outcome==null) return;
                allyTransfer=new AllyTransfer(fleetMirror,outcome,sessionState.sessionId(),sessionState.localPlayerId());
            }
            sendAllyBattleResult(allyTransfer);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to poll the coop ally battle surface", ex);
        }
    }

    private void sendAllyBattleJoin(coop.combat.CoopAllyBattleJoin join) {
        long now = clockMillis.getAsLong();
        CoopMessages.Message message = CoopMessages.allyBattleJoin(sessionState.sessionId(),
                service.nextSeq(), now, join.ownerPlayerId(), sessionState.localPlayerId(),
                join.enemySummary());
        service.send(message);
        service.flushOutbound();
        CoopLog.info(CoopNetPump.class, "Coop ALLY_BATTLE_JOIN sent owner=" + join.ownerPlayerId()
                + " enemy=" + (join.enemySummary().isEmpty() ? "(unnamed)" : join.enemySummary()));
    }

    /**
     * Sent whether or not the battle cost the owner anything. An empty outcome is the owner's only
     * word that the fight is over - the alternative is a HUD line about a battle that never gets an
     * ending - and it is cheap: one message per battle, not per frame.
     */
    private static final class AllyTransfer {
        final CoopFleetMirror mirror;
        final coop.combat.CoopAllyBattleOutcome original;
        final String session,pilot;
        String ledger;
        CoopMessages.Message message;
        AllyTransfer(CoopFleetMirror mirror,coop.combat.CoopAllyBattleOutcome original,String session,String pilot) {
            this.mirror=mirror;
            this.original=original;
            this.session=session;
            this.pilot=pilot;
        }
    }
    private AllyTransfer allyTransfer;

    private void sendAllyBattleResult(AllyTransfer transfer) {
        var outcome=transfer.original;
        if (transfer.ledger==null) transfer.ledger=transfer.session+"-"+transfer.pilot+"-"+service.nextSeq();
        String ledgerId=transfer.ledger;
        if (transfer.message==null) transfer.message=CoopMessages.allyBattleResult(transfer.session,
                service.nextSeq(),clockMillis.getAsLong(),ledgerId,transfer.pilot,outcome);
        if (!Objects.equals(transfer.session,sessionState.sessionId())
                || !Objects.equals(transfer.pilot,sessionState.localPlayerId())) return;
        // A normal return transfers every seat to either transport or bridge.
        // Flush/logging may fail afterwards and must never recreate a ledger.
        boolean queued=battleBridge.submitBattleEvent(transfer.message);
        allyTransfer=null;
        transfer.mirror.finishAllyBattleOutcome(outcome);
        service.flushOutbound();
        CoopLog.info(CoopNetPump.class, "Coop ALLY_BATTLE_RESULT queued="+queued+" ledger=" + ledgerId
                + " owner=" + outcome.ownerPlayerId()
                + " destroyed=" + outcome.destroyedMemberIds().size()
                + " survivors=" + outcome.survivors().size()
                + (outcome.isEmpty() ? " (nothing to apply; the owner still gets its banner)" : ""));
    }

    /**
     * Owner side: the partner's engine has this player's fleet in a fight. One HUD line, because the
     * campaign is about to stop and the owner deserves to know whose battle stopped it.
     */
    private void handleAllyBattleJoin(CoopMessages.Message message) {
        if (droppedBeforeTheSession(message.type())) {
            return;
        }
        CoopMessages.AllyBattleJoin join;
        try {
            join = CoopMessages.parseAllyBattleJoin(message);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to read an ALLY_BATTLE_JOIN", ex);
            return;
        }
        if (!isLocalAllyOwner(join.ownerPlayerId(), message.type())) {
            return;
        }
        String pilot = displayNameFor(join.pilotPlayerId());
        String line = join.enemySummary().isEmpty()
                ? "你的舰队正在与" + pilot + "并肩作战。"
                : "你的舰队正在与" + pilot + "并肩对抗" + join.enemySummary() + "。";
        coop.ui.CoopHudNotice.show(line);
        CoopLog.info(CoopNetPump.class, "Coop ALLY_BATTLE_JOIN pilot=" + join.pilotPlayerId()
                + " enemy=" + (join.enemySummary().isEmpty() ? "(unnamed)" : join.enemySummary()));
    }

    /**
     * Owner side: apply what the partner's battle did to this player's real fleet, once per ledger
     * id, then say so on the HUD and - when something actually changed - in the campaign feed.
     *
     * <p>The feed line goes through {@link coop.ui.CoopFeed} directly rather than through
     * {@link #postFeed}. That helper exists to keep a flapping link from spamming the feed and
     * carries a thirty second minimum per kind; two battles inside thirty seconds is an ordinary
     * afternoon, and swallowing the second one would lose the only record of what it cost.
     */
    private final java.util.Map<String,CoopMessages.Message> pendingSharedAllyResults=new java.util.LinkedHashMap<>();
    private long nextSharedResultRetryAt;
    private final java.util.Map<String,SectorAPI> pendingSharedLossReceipts=new java.util.LinkedHashMap<>();
    private static boolean outsideLossCampaign(){var settings=Global.getSettings();var state=settings==null?null:settings.getCurrentState();return state!=null&&state!=com.fs.starfarer.api.GameState.CAMPAIGN;}
    private boolean hasPersistedSharedLoss(String id){var sector=Global.getSector();return sector!=null&&sector.getPersistentData()!=null&&Boolean.TRUE.equals(sector.getPersistentData().get("coop.appliedSharedLoss:"+id));}
    private static final String SHARED_LOSS_INTENT="coop.applyingSharedLoss:";
    private boolean beginSharedLossIntent(String id, String payload) {
        var sector = Global.getSector();
        if (sector == null || sector.getPersistentData() == null) return false;
        var data = sector.getPersistentData();
        String key = SHARED_LOSS_INTENT + id;
        try {
            if (data.containsKey(key)) {
                CoopLog.warn(CoopNetPump.class, "Coop owner loss remains uncertain after interrupted application; retain save and logs ledger=" + id);
                return false;
            }
            // persistSharedLossReceipt writes the original proof after fleet mutation.
            // A partial restore can retain it without the applied flag or intent.
            // A same-id ship may now be a rescue. Neither write nor ACK on this evidence.
            if (data.containsKey("coop.confirmedHullLoss:" + id)) {
                CoopLog.warn(CoopNetPump.class, "Coop owner loss proof without complete receipt; restore original checkpoint ledger=" + id);
                return false;
            }
            if (lossIntentJournalFull(data)) {
                CoopLog.warn(CoopNetPump.class, "Coop owner loss intent journal full; application deferred");
                return false;
            }
            data.put(key, payload);
            if (!coop.presence.Flight.check("BATTLE","LOSS_INTENT","READBACK",id,"","","",payload.equals(data.get(key)))) throw new IllegalStateException("Loss intent not retained");
            return true;
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Coop owner loss intent or receipt store unavailable; no fleet writes attempted", ex);
            return false;
        }
    }

    private static boolean lossIntentJournalFull(java.util.Map<String, Object> data) {
        int uncertain = 0;
        for (String key : data.keySet()) {
            if (!key.startsWith(SHARED_LOSS_INTENT)) continue;
            String ledger = key.substring(SHARED_LOSS_INTENT.length());
            if (Boolean.TRUE.equals(data.get("coop.appliedSharedLoss:" + ledger))) continue;
            if (++uncertain >= 256) return true;
        }
        return false;
    }

    private void persistSharedLossReceipt(String id){var sector=Global.getSector();if(sector==null){
            coop.presence.Flight.log("BATTLE","LOSS_PERSIST","CHECK","HOLD","NO_SECTOR",id,"","","");return;}
        String step="INTENT";
        // Successful fleet writes must never be replayed because the receipt store was temporarily unavailable.
        pendingSharedLossReceipts.put(id,sector);
        try{
            var data=sector.getPersistentData();
            if(!(data.get(SHARED_LOSS_INTENT+id) instanceof String payload))
                throw new IllegalStateException("Missing original loss payload");
            step="CONTENT_CONFLICT";String proofKey="coop.confirmedHullLoss:"+id;
            if(data.containsKey(proofKey) && !payload.equals(data.get(proofKey)))
                throw new IllegalStateException("Conflicting original loss receipt");
            // Keep the exact original even when all hulls survived. The boolean
            // is a replay barrier, not proof of a different set of casualties.
            step="CONTENT_WRITE";data.put(proofKey,payload);
            coop.presence.Flight.log("BATTLE","LOSS_CONTENT","WRITE","INFO","PUT_RETURNED",id,"","","");
            step="CONTENT_READ";
            if(!coop.presence.Flight.check("BATTLE","LOSS_CONTENT","READBACK",id,"","","",payload.equals(data.get(proofKey))))throw new IllegalStateException("Loss receipt not retained");
            step="APPLIED_WRITE";data.put("coop.appliedSharedLoss:"+id,Boolean.TRUE);
            coop.presence.Flight.log("BATTLE","LOSS_APPLIED","WRITE","INFO","PUT_RETURNED",id,"","","");
            step="APPLIED_READ";
            if(!coop.presence.Flight.check("BATTLE","LOSS_APPLIED","READBACK",id,"","","",Boolean.TRUE.equals(data.get("coop.appliedSharedLoss:"+id))))
                throw new IllegalStateException("Loss application receipt not retained");
            pendingSharedLossReceipts.remove(id);try{data.remove(SHARED_LOSS_INTENT+id);}catch(RuntimeException cleanup){coop.presence.Flight.caught("LOSS_CLEANUP","DEFERRED",cleanup);CoopLog.warn(CoopNetPump.class,"Coop completed owner loss intent cleanup deferred",cleanup);}}
        catch(RuntimeException ex){
            coop.presence.Flight.log("BATTLE","LOSS_PERSIST","CATCH","HOLD",step,id,"","","","pending",true);
            coop.presence.Flight.caught("LOSS_PERSIST","DEFERRED",ex);
            CoopLog.warn(CoopNetPump.class,"Coop owner loss receipt persistence deferred",ex);}
    }

    private void flushSharedAllyResults() {
        if(!isGameplaySessionActive() || clockMillis.getAsLong()<nextSharedResultRetryAt)return;
        for(String id:new java.util.ArrayList<>(pendingSharedLossReceipts.keySet())){if(pendingSharedLossReceipts.get(id)==Global.getSector()){
            coop.presence.Flight.log("BATTLE","LOSS_RETRY","START","INFO","RECEIPT_ONLY",id,"","","");persistSharedLossReceipt(id);
        }else pendingSharedLossReceipts.remove(id);}
        if(pendingSharedAllyResults.isEmpty())return;
        nextSharedResultRetryAt=clockMillis.getAsLong()+1000;
        var sector=Global.getSector();
        if(sector==null || outsideLossCampaign() || isVanillaBlockingScreenOpen(sector))return;
        var messages=new java.util.ArrayList<>(pendingSharedAllyResults.values());pendingSharedAllyResults.clear();
        for(var message:messages)if(java.util.Objects.equals(message.sessionId(),sessionState.sessionId()))handleAllyBattleResult(message);
    }

    private void handleAllyBattleResult(CoopMessages.Message message) {
        if (droppedBeforeTheSession(message.type())) {
            return;
        }
        CoopMessages.AllyBattleResult result;
        try {
            result = CoopMessages.parseAllyBattleResult(message);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to read an ALLY_BATTLE_RESULT", ex);
            return;
        }
        String observedOwner;
        if (!isLocalAllyOwner(observedOwner=result.outcome().ownerPlayerId(), message.type())) {
            return;
        }
        String ledgerId = result.ledgerId();
        boolean shared = ledgerId.startsWith("shared:");
        coop.presence.Flight.log("BATTLE","LOSS_OWNER","CHECK","OK","LOCAL_OWNER",ledgerId,"",observedOwner,"","shared",shared);
        if (shared && deferSharedAllyResultWhileBlocked(ledgerId, message)) return;
        coop.combat.CoopAllyLossApplier.PlayerFleetOps verified=null;
        if (shared && !hasAppliedSharedLoss(ledgerId) && !result.outcome().isEmpty()) {
            // Preflight the whole roster before a single irreversible write.
            // A missing member can be temporarily off-fleet or in a transfer.
            try {
                verified=allyFleetOps.get();
                var ids=verified==null?null:verified.memberIds();
                var required=new java.util.HashSet<String>();
                boolean exact=ids!=null;
                for(var id:result.outcome().destroyedMemberIds())
                    exact=exact && required.add(id) && java.util.Collections.frequency(ids,id)==1;
                for(var ship:result.outcome().survivors())
                    exact=exact && required.add(ship.memberId()) && java.util.Collections.frequency(ids,ship.memberId())==1;
                if(!exact) {
                    coop.presence.Flight.log("BATTLE","LOSS_ROSTER","CHECK","HOLD","NOT_EXACT",ledgerId,"",observedOwner,"");
                    CoopLog.warn(CoopNetPump.class,"Holding owner loss until exact roster is present ledger="+ledgerId);
                    return;
                }
            } catch(RuntimeException | LinkageError unavailable) {
                CoopLog.warn(CoopNetPump.class,"Could not read owner roster before loss application",unavailable);
                return;
            }
        }
        if (!claimAllyLedger(ledgerId, message, shared)) return;
        String pilot = displayNameFor(result.pilotPlayerId());
        var insurance = coop.career.NexReplicatedInsurance.beforeLoss(Global.getSector(),
                sessionState.localPlayerId(), ledgerId, result.outcome());
        coop.combat.CoopAllyLossApplier.Report report;
        try {
            if(shared)coop.rewards.CoopCrGuard.beforeDirect(sessionState,result,message.payloadJson());
            if(shared)coop.rewards.CoopBattleAssetAudit.delivery(sessionState,result,false);
            report = coop.combat.CoopAllyLossApplier.apply(result.outcome(), verified==null?allyFleetOps.get():verified,ledgerId,observedOwner);
            if(shared)coop.rewards.CoopBattleAssetAudit.delivery(sessionState,result,true);
        } catch (RuntimeException | LinkageError ex) {
            if (shared) retrySharedAllyResult(ledgerId, message);
            CoopLog.warn(CoopNetPump.class, "Failed to apply an ALLY_BATTLE_RESULT ledger="
                    + result.ledgerId(), ex);
            return;
        }
        insurance.run();
        battleBridge.refreshDelegatedAssets();
        String banner = coop.combat.CoopAllyLossApplier.banner(pilot, report);
        coop.ui.CoopHudNotice.show(banner);
        if (report.changedAnything()) {
            coop.ui.CoopFeed.post(banner, FEED_WARN_COLOR);
        }
        CoopLog.info(CoopNetPump.class, "Coop ALLY_BATTLE_RESULT applied ledger=" + result.ledgerId()
                + " pilot=" + result.pilotPlayerId()
                + " removed=" + report.removed()
                + " damaged=" + report.damaged().size());
        finishAllyReceipt(ledgerId, shared, message, report);
    }

    private boolean claimAllyLedger(String ledgerId, CoopMessages.Message message, boolean shared) {
        if (hasAppliedSharedLoss(ledgerId) || !appliedAllyLedgerIds.add(ledgerId)) {
            coop.presence.Flight.log("BATTLE","LOSS_DUPLICATE","CHECK","SKIP","NO_REAPPLY",ledgerId,"","","");
            if (pendingSharedLossReceipts.get(ledgerId) == Global.getSector()) persistSharedLossReceipt(ledgerId);
            CoopLog.info(CoopNetPump.class, "Coop ALLY_BATTLE_RESULT already applied ledger="
                    + ledgerId + "; nothing changed");
            return false;
        }
        while (appliedAllyLedgerIds.size() > ALLY_LEDGER_CAPACITY) {
            java.util.Iterator<String> oldest = appliedAllyLedgerIds.iterator();
            oldest.next();
            oldest.remove();
        }
        return !shared || beginSharedAllyResultApplication(ledgerId, message.payloadJson());
    }

    private void finishAllyReceipt(String ledgerId, boolean shared, CoopMessages.Message message,
                                  coop.combat.CoopAllyLossApplier.Report report) {
        boolean failedWrites = report.failedWrites() > 0;
        if (shared) {
            if (failedWrites || !report.unknownIds().isEmpty()) {
                coop.presence.Flight.log("BATTLE","LOSS_CHECK","CHECK","HOLD",failedWrites?"WRITE_FAILURE":"UNKNOWN_IDS",ledgerId,"","","","failed",failedWrites,"shortCircuit",failedWrites);
                retrySharedAllyResult(ledgerId, message);
            } else if (Global.getSector() != null && Global.getSector().getPersistentData() != null) {
                coop.presence.Flight.log("BATTLE","LOSS_CHECK","CHECK","OK","PERSIST_ALLOWED",ledgerId,"","","");
                persistSharedLossReceipt(ledgerId);
            } else coop.presence.Flight.log("BATTLE","LOSS_CHECK","CHECK","HOLD","STORE_UNAVAILABLE",ledgerId,"","","");
        }
        if (!report.unknownIds().isEmpty() || failedWrites) {
            // Either the two engines disagree about this fleet's roster or the engine refused a
            // write. Both mean the owner's fleet is not what the battle left, and the next snapshot
            // will not fix it: the owner is the snapshot's source.
            CoopLog.warn(CoopNetPump.class, "Coop ALLY_BATTLE_RESULT ledger=" + ledgerId
                    + " did not apply in full: unknownIds=" + report.unknownIds()
                    + " failedWrites=" + report.failedWrites());
        }
    }

    private boolean deferSharedAllyResultWhileBlocked(String ledgerId, CoopMessages.Message message) {
        var sector = Global.getSector();
        if (sector != null && !outsideLossCampaign() && !isVanillaBlockingScreenOpen(sector)) return false;
        // The initial deferral may replace an existing ledger even at capacity; failure retry may not.
        if (pendingSharedAllyResults.size() < 16 || pendingSharedAllyResults.containsKey(ledgerId))
            pendingSharedAllyResults.put(ledgerId, message);
        return true;
    }

    private boolean beginSharedAllyResultApplication(String ledgerId, String payload) {
        if (pendingSharedLossReceipts.size() >= 256) {
            appliedAllyLedgerIds.remove(ledgerId);
            CoopLog.warn(CoopNetPump.class, "Coop owner loss receipt journal full; application deferred");
            return false;
        }
        if (beginSharedLossIntent(ledgerId, payload)) return true;
        appliedAllyLedgerIds.remove(ledgerId);
        return false;
    }

    private void retrySharedAllyResult(String ledgerId, CoopMessages.Message message) {
        appliedAllyLedgerIds.remove(ledgerId);
        if (pendingSharedAllyResults.size() < 16) {
            pendingSharedAllyResults.put(ledgerId, message);
            coop.presence.Flight.log("BATTLE","LOSS_RETRY","QUEUE","INFO","QUEUED",ledgerId,"","","");
        } else coop.presence.Flight.log("BATTLE","LOSS_RETRY","QUEUE","HOLD","QUEUE_FULL",ledgerId,"","","");
    }

    /**
     * The pre-session gate the dispatch switch's {@code default} branch applies, stated here because
     * these two types have their own cases and would otherwise inherit nothing. Same one warn per
     * session: a peer speaking campaign vocabulary before the lobby, handshake and seed lock have run
     * on this connection is worth a line, not a line per frame.
     */
    private boolean droppedBeforeTheSession(CoopMessages.Type type) {
        if (isGameplaySessionActive()) {
            return false;
        }
        if (!preSessionCampaignDropWarned) {
            preSessionCampaignDropWarned = true;
            CoopLog.warn(CoopNetPump.class, "Coop ignoring pre-session campaign message type=" + type);
        }
        return true;
    }

    /**
     * Whether an ally message is addressed to this player. N-guest scaffolding: today the only two
     * ids in a session are the local one and the partner's, so a third id is a bug rather than a
     * neighbour's battle - but the check is by id, not by role, so the day a second guest exists
     * this routes instead of mis-applying.
     */
    private boolean isLocalAllyOwner(String ownerPlayerId, CoopMessages.Type type) {
        String local = sessionState.localPlayerId();
        if (local != null && local.equals(ownerPlayerId)) {
            return true;
        }
        CoopLog.debug(CoopNetPump.class, "Coop ignoring " + type + " for owner=" + ownerPlayerId
                + "; this client is " + local);
        return false;
    }

    /** A player id as a person: local name, the primary compatibility name, or any registered peer name. */
    String displayNameFor(String playerId) {
        if (playerId == null || playerId.isEmpty()) {
            return "your partner";
        }
        if (playerId.equals(sessionState.localPlayerId())) {
            String local = sessionState.localName();
            return local == null || local.isEmpty() ? playerId : local;
        }
        if (playerId.equals(sessionState.remotePlayerId())) {
            return remoteDisplayName();
        }
        // Do not fall back to the raw id for a registered secondary guest. Diagnostics and feed
        // notices must use the same per-player registry as the message authorization path.
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                sessionState.peerRegistry().find(playerId).orElse(null);
        if (peer != null && peer.name() != null && !peer.name().isBlank()) {
            return peer.name();
        }
        return playerId;
    }

    /** Production {@link #allyFleetOps}: the local player's real fleet, or null when there is none. */
    private static coop.combat.CoopAllyLossApplier.PlayerFleetOps localPlayerFleetOps() {
        SectorAPI sector = Global.getSector();
        return coop.combat.CoopAllyLossApplier.ops(sector == null ? null : sector.getPlayerFleet());
    }

    /** Test seam for {@link #allyFleetOps}; the real applier still runs against what this returns. */
    void installAllyFleetOpsForTest(Supplier<coop.combat.CoopAllyLossApplier.PlayerFleetOps> ops) {
        this.allyFleetOps = Objects.requireNonNull(ops, "ops");
    }

    /**
     * The local client just finished piloting a battle. The host integrates it in-process; the guest
     * freezes the mirrors it beat and reports to the host. There is deliberately no path where a
     * client sends itself a {@code BATTLE_RESULT}.
     */
    private void onLocalBattleResult(CoopBattleResult result) {
        try {
            if (service.role() == CoopConnectionRole.HOST) {
                // Dedup guarantee: apply() is the battle-id ledger and returns false for a repeat.
                if (battleResultReconciler.apply(result, null, battleBridge.localNativePatrolTarget(result.battleId()))) {
                    careerChannel.recordDiktatBattleResult(result);
                    battleBridge.reconciledBounty(result);
                    statistics.noteBattleForStats(result);
                }
                return;
            }
            long now = clockMillis.getAsLong();
            for (String coopFleetId : result.involvedFleetIds()) {
                npcFleetRegistry.markPendingReconcile(coopFleetId, now);
            }
            var report=CoopMessages.battleResult(sessionState.sessionId(), service.nextSeq(), now,
                    result.battleId(), result.engagingPlayerId(), result.outcome(),
                    result.engagingFleetSize(), result.encodeBody(), battleBridge.stationResultReceipt(result),
                    careerChannel.diktatResultReceipt(result.battleId()));
            battleBridge.rememberDelegatedReport(report);
            service.send(report);
            service.flushOutbound();
            CoopLog.info(CoopNetPump.class, "Coop BATTLE_RESULT sent battleId=" + result.battleId()
                    + " destroyed=" + result.destroyedFleetIds().size()
                    + " survivors=" + result.survivingFleets().size());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to dispatch the local coop battle result", ex);
        }
    }

    /**
     * The local client has just started piloting a battle against these host fleets. The guest
     * freezes their mirrors immediately — see {@code CoopBattleBridge.BattleFleetListener} for the
     * drain-ordering reason this cannot wait for the battle to end. The host has nothing to do here:
     * it fights the real fleets and vanilla keeps them correct.
     */
    private void onLocalBattleBegun(List<String> coopFleetIds) {
        // Phase 21, both roles: the pre-battle roster is the only unambiguous point to read the
        // fleet from, and the host fights its own battles here too.
        statistics.captureRosterBeforeBattle();
        if (service.role() == CoopConnectionRole.HOST) {
            return;
        }
        long now = clockMillis.getAsLong();
        for (String coopFleetId : coopFleetIds) {
            try {
                npcFleetRegistry.markPendingReconcile(coopFleetId, now);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopNetPump.class,
                        "Failed to freeze the mirror of coopFleetId=" + coopFleetId, ex);
            }
        }
    }

    /**
     * A battle just ended, with the host {@code coopFleetId}s it involved. Fired well ahead of the
     * result itself so neither side acts on stale pacing state while reconciliation is in flight.
     *
     * <p>The host restarts those fleets' engage cooldowns whichever side fought — a fleet the guest
     * just beat must not re-fire {@code ENGAGE_GUEST} into the reconciliation gap. The guest freezes
     * mirrors only for battles <em>it</em> fought: a fleet the host fought is already reconciled in
     * the host's own world, so its next {@code NPC_FLEET_SET} is the truth and must be applied, not
     * held back.
     */
    private void onBattleConcluded(List<String> coopFleetIds, boolean localBattle) {
        long now = clockMillis.getAsLong();
        // Phase 21: arm the hull-loss diff. It settles on a later frame, once the recovery screen is
        // gone -- see maybeSettleShipLosses.
        statistics.armShipLossDiff();
        boolean host = service.role() == CoopConnectionRole.HOST;
        if (!host && !localBattle) {
            return;
        }
        for (String coopFleetId : coopFleetIds) {
            try {
                if (host) {
                    notePeerThreatBattleConcluded(coopFleetId, now);
                } else {
                    npcFleetRegistry.markPendingReconcile(coopFleetId, now);
                }
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopNetPump.class,
                        "Failed to note the end of a coop battle for coopFleetId=" + coopFleetId, ex);
            }
        }
    }

    private static SectorAPI sectorOrNull() {
        try {
            return Global.getSector();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * Whether stream time should hold this frame. No sector (title screen, teardown) counts as
     * paused: stamps must only advance while the campaign world actually moves, or the receiver's
     * interpolation cursor would chase time that no fleet motion ever filled.
     */
    private static boolean isSectorPausedForStream() {
        SectorAPI sector = sectorOrNull();
        if (sector == null) {
            return true;
        }
        try {
            return sector.isPaused();
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    /**
     * Phase 14 host-side synthesis against the guest mirror: the {@code ENGAGE_GUEST} handoff, the
     * injected {@code INTERCEPT} chase, the customs {@code DIALOG_BEGIN}, and the load-bearing
     * battle-eject recovery. Host-only; the guest has no mirror of itself to defend.
     */
    private void notePeerThreatBattleConcluded(String fleet,long at){
        npcThreatWatcher.noteBattleConcluded(fleet,at);
        for(var watcher:peerThreatWatchers.values())watcher.noteBattleConcluded(fleet,at);
    }
    private void resetNpcThreatWatchers() {
        npcThreatWatcher.reset();
        peerThreatWatchers.values().forEach(CoopNpcThreatWatcher::reset);
        peerThreatWatchers.clear();
        customsClaims.clear();
    }

    private void tickNpcThreatWatcher() {
        if (!shouldStreamFleet() || service.role() != CoopConnectionRole.HOST) {
            return;
        }
        try {
            SectorAPI sector = Global.getSector();
            long now = clockMillis.getAsLong();
            var ready=sessionState.peerRegistry().snapshot().stream().filter(p->p.status()==coop.session.CoopPeerSessionRegistry.Status.CONNECTED&&p.handshakeValidated()&&p.seedLocked()).toList();
            var ids = new java.util.HashSet<String>();
            for (var peer : ready) ids.add(peer.playerId());
            peerThreatWatchers.entrySet().removeIf(entry -> {
                if (ids.contains(entry.getKey())) return false;
                entry.getValue().reset();
                return true;
            });
            for(var peer:ready){
                var watcher=peerThreatWatchers.computeIfAbsent(peer.playerId(),id->{
                    var w=new CoopNpcThreatWatcher(service,sessionState,this::p95RttMillisOrZero,
                            startedAt -> beginEncounterHandoffHold(id, startedAt),customsClaims);w.scopePlayer(id);return w;
                });
                // A different guest's battle does not block this guest's encounters on the running campaign map.
                watcher.tick(sector, now, battleBridge.isRemotePlayerInCombat(peer.playerId()));
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to tick coop NPC threat watcher", ex);
        }
    }

    private void syncCampaignReplicator() {
        // Register the Phase 12 campaign event listener once the session is active and tear it down
        // (clearing all replicated state) when the session ends, mirroring the fleet-mirror lifecycle.
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            boolean active = campaignReplicatorShouldBeActive();
            if (active && !campaignReplicator.isRegistered()) {
                campaignReplicator.registerOn(sector);
            } else if (!active && campaignReplicator.isRegistered()) {
                campaignReplicator.dispose(sector);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to sync coop campaign replicator", ex);
        }
    }

    /**
     * Whether the campaign replicator belongs on the sector this frame; package private as the test
     * seam for the grace rule.
     *
     * <p>A reconnect window is deliberately <em>not</em> a teardown. {@code dispose} is session-end
     * work — it drops the world/colony/salvage baselines and ends every mirrored expedition warning —
     * and running it for a three-second blip took the guest's read, unstarred warning entries away and
     * gave them back on resume as fresh, re-starred interrupts. The session record is alive for the
     * whole window (that is what the window is), so the replicator stays with it.
     */
    boolean campaignReplicatorShouldBeActive() {
        return (service.isConnected() || primaryRecovery.coordinator().active()) && isGameplaySessionActive();
    }

    private boolean coreUiSessionActive() {
        return !closed&&service.isConnected()&&service.role()!=CoopConnectionRole.NONE&&isSessionPlayable();
    }

    private void syncGuestInputBlocker() {
        boolean connectedActive = service.isConnected() && isGameplaySessionActive();
        boolean guest = service.role() == CoopConnectionRole.GUEST && connectedActive;
        boolean host = service.role() == CoopConnectionRole.HOST && connectedActive;
        try {
            dockedFleetLogistics.sync(connectedActive?sectorOrNull():null,connectedActive);
            marketDialogMemory.tick(connectedActive?sectorOrNull():null);
            timeLock.syncGuestInputBlocker(guest);
            // Phase 11: the host needs its pause-key interceptor so the shared clock never flickers.
            timeLock.syncHostInputListener(host);
            hostMarketUiClock.sync(Global.getSector(), host || guest, host);
            jumpInteractionHold.sync(connectedActive?sectorOrNull():null, connectedActive&&isSessionPlayable());
            coreUiHotkeys.sync(Global.getSector(),connectedActive&&isSessionPlayable());
            // Suspend the guest blocker's consumption while a vanilla blocking screen owns the
            // keyboard, so the guest can advance/dismiss its own interaction dialog (spacebar to the
            // options, ESC to leave). The shared screen-pause already stops both clocks there.
            if (guest) {
                timeLock.setInputBlockerSuspended(isGuestScreenOwningInput());
            }
            // Both roles: either player may be the one who sees something wrong.
            timeLock.syncMarkInputListener(connectedActive, this::onMarkKey);
            syncMarkSession();
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopNetPump.class, "Failed to sync coop campaign input listeners", ex);
        }
    }

    // ---- in-game log markers ----------------------------------------------------------------------

    /** The marker counter is per session: a new session id starts again at {@code #1}. */
    private void syncMarkSession() {
        String session = sessionState.sessionId() == null ? "" : sessionState.sessionId();
        if (session.equals(markSessionKey)) {
            return;
        }
        markSessionKey = session;
        markDialogs.close();
        markService.reset();
        coop.ui.CoopHudNotice.clear();
    }

    /** The marker key went down. Wrapped: a marker must never cost the frame it was pressed on. */
    private void onMarkKey() {
        try {
            markService.onKeyPressed();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopNetPump.class, "Coop log marker failed", ex);
        }
    }

    private String markRole() {
        return service.role() == CoopConnectionRole.GUEST
                ? coop.mark.CoopMarkFormat.ROLE_GUEST : coop.mark.CoopMarkFormat.ROLE_HOST;
    }

    private String markSessionId() {
        return sessionState.sessionId();
    }

    private long markSeq() {
        return service.nextSeq();
    }

    private void markSend(CoopMessages.Message message) {
        service.send(message);
        log("outbound", message);
    }

    /**
     * What the world looked like on the frame the key went down: the campaign day, where the local
     * player's fleet is, and whether the campaign map is free enough to put a note box on.
     *
     * <p>Every read is wrapped and every failure degrades to "unknown" rather than going up the
     * stack. The marker is pressed when something is already wrong, which is the worst possible
     * moment for the diagnostic aid to be the thing that throws.
     */
    private coop.mark.CoopMarkService.World markWorld() {
        SectorAPI sector;
        try {
            sector = Global.getSector();
        } catch (RuntimeException | LinkageError ex) {
            return coop.mark.CoopMarkService.World.unknown();
        }
        if (sector == null) {
            return coop.mark.CoopMarkService.World.unknown();
        }
        float day = 0f;
        try {
            // One monotonic number rather than the cycle/month/day triple, the same on both installs
            // modulo whatever drift the reconciler has not taken out yet, because lining the two
            // logs up is the entire job. Built from the calendar fields: a cycle is twelve 30-day
            // months. getElapsedDaysSince(0L) is not usable here; the engine treats a zero
            // timestamp as "never" and answers Float.MAX_VALUE (live-verified 2026-09-19, both logs
            // carried a 39-digit day).
            com.fs.starfarer.api.campaign.CampaignClockAPI clock = sector.getClock();
            if (clock != null) {
                day = clock.getCycle() * 360f + (clock.getMonth() - 1) * 30f + (clock.getDay() - 1)
                        + clock.getHour() / 24f;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Keep 0: a marker with no day still marks the spot in both files.
        }
        String location = "unknown";
        try {
            com.fs.starfarer.api.campaign.CampaignFleetAPI fleet = sector.getPlayerFleet();
            com.fs.starfarer.api.campaign.LocationAPI containing =
                    fleet == null ? null : fleet.getContainingLocation();
            if (containing != null) {
                location = coop.mark.CoopMarkFormat.location(containing.getName(),
                        containing.isHyperspace());
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Keep "unknown".
        }
        boolean mapFree;
        try {
            mapFree = !isVanillaBlockingScreenOpen(sector) && !battleBridge.isAnyCoopBattleActive();
        } catch (RuntimeException | LinkageError ex) {
            mapFree = false;
        }
        return new coop.mark.CoopMarkService.World(day, location, mapFree);
    }

    /**
     * Asks for the note box, unless a higher-ranked coop dialog is already asking for the slot. A
     * marker never waits its turn: the line it exists for is already written, and a box that opened
     * minutes later would be attached to something the player has stopped thinking about.
     */
    private void requestMarkNoteBox(String markerId) {
        if (!markMayRequest()) {
            markService.onNoteBoxClosed();
            return;
        }
        markDialogs.request(new coop.ui.CoopMarkDialog(markerId, this::onMarkNoteDone));
    }

    private void onMarkNoteDone(String markerId, String note) {
        markService.onNoteEntered(markerId, note);
        markDialogs.close();
    }

    private boolean markMayRequest() {
        return coop.ui.CoopDialogArbiter.mayRequest(coop.ui.CoopDialogArbiter.MARK,
                primaryRecovery.dialogs().isRequested() ? coop.ui.CoopDialogArbiter.RECONNECT : null,
                desyncDialogs.isRequested() ? coop.ui.CoopDialogArbiter.DESYNC : null,
                lobbyFlow.lobbyDialogController().isRequested() ? coop.ui.CoopDialogArbiter.LOBBY : null,
                lobbyFlow.connectingDialogController().isRequested() ? coop.ui.CoopDialogArbiter.CONNECTING : null);
    }

    /**
     * One {@code showInteractionDialog} attempt for the note box, and a yield if anything that
     * outranks it turned up while it was waiting. Closing reports a cancel, so the service is never
     * left holding a marker whose box has gone.
     */
    private void tickMarkDialog() {
        if (markDialogs.isRequested() && !markMayRequest()) {
            markDialogs.close();
            return;
        }
        markDialogs.tick();
    }

    /** Test read: whether the marker note box is being asked for. */
    boolean markDialogRequestedForTest() {
        return markDialogs.isRequested();
    }

    /** Test read: the marker service, for the counter and the two-halves protocol. */
    coop.mark.CoopMarkService markServiceForTest() {
        return markService;
    }

    private boolean isGuestScreenOwningInput() {
        try {
            SectorAPI sector = Global.getSector();
            return sector != null && isVanillaBlockingScreenOpen(sector);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private boolean isGameplaySessionActive() {
        return sessionState.handshakeValidated() && sessionState.seedLong() != null;
    }

    /**
     * Heartbeat, both roles (Phase 20.1 M2 added the host half). The guest's ping has always been the
     * half-open-connection detector; the host now pings too because RTT is measured by whoever sent
     * the ping, and a host with no RTT sample cannot fill in its own HUD or {@code LINK_STATUS}.
     */
    private void maybeSendPing() {
        if (service.role() == CoopConnectionRole.NONE || !service.isConnected()) {
            return;
        }
        if (sessionState.connectionState() != CoopLobbyState.NONE
                && !sessionState.handshakeValidated()) {
            return;
        }
        // No seed-lock-phase suppression: the host holds paused through seed lock, which is exactly
        // the window where a half-open connection would otherwise stay invisible. Pre-lobby
        // suppression (above) stays.

        long now = clockMillis.getAsLong();
        if (now < nextPingAtMillis) {
            return;
        }

        CoopMessages.Message ping = CoopMessages.ping(sessionState.sessionId(), service.nextSeq(), now);
        service.send(ping);
        linkQuality.notePingSent(ping.seq(), now);
        log("outbound", ping);
        nextPingAtMillis = now + PING_INTERVAL_MILLIS;
    }

    /** Times the PONG against the PING it answers; an unmatched seq contributes no sample. */
    private void handlePong(CoopMessages.Message message) {
        linkQuality.notePongReceived(CoopMessages.requiredPayloadLong(message, "pingSeq"),
                clockMillis.getAsLong());
    }

    /** Stores the peer's report; read by the fallback rule and the connection doctor. */
    private void handleLinkStatus(CoopMessages.Message message) {
        peerLinkStatus = CoopMessages.parseLinkStatus(message);
        peerLinkStatusAtMillis = clockMillis.getAsLong();
        peerCadenceTier = peerLinkStatus.cadenceTier();
        // Applied on arrival rather than at the next 1 s tick: the host pulls a LINK_STATUS forward
        // precisely so the guest can follow the tier immediately, and waiting out the tick would
        // spend most of the saving it was sent to buy. The guest's own fallback still outranks it.
        if (service.role() == CoopConnectionRole.GUEST && !stateStreamFallbackActive) {
            applyCadenceTier(peerCadenceTier, "host set " + peerCadenceTier.hz() + " Hz", true,
                    peerLinkStatusAtMillis);
        }
        // Phase 20.6: the partner's own reading, so the page can answer "does my partner see the
        // same numbers" without either player having to read a log.
        intelFeed.notePeerLink(peerLinkStatus);
    }

    /** The peer's latest report, or null when none has arrived; test/bridge read. */
    CoopMessages.LinkStatus peerLinkStatus() {
        return peerLinkStatus;
    }

    /** Whether the state streams are currently wrapped in TCP; test/bridge read. */
    boolean stateStreamFallbackActive() {
        return stateStreamFallbackActive;
    }

    /** The interval both state streams are currently sending at; test read. */
    long stateStreamIntervalMillis() {
        return fleetSnapshotCadence.intervalMillis();
    }

    /** The receive-side epoch watermark, so tests can assert a datagram reached the apply path. */
    CoopDatagramWatermark datagramWatermark() {
        return datagramInbox.watermark();
    }

    /** PlayerId-keyed remote fleet mirrors; test seam for the Phase 27 multi-player migration. */
    coop.fleet.CoopPlayerFleetMirrorRegistry playerFleetMirrorRegistryForTest() {
        return playerFleetMirrorRegistry;
    }

    /** The guest NPC mirror registry; test read for the reconnect-grace hold. */
    CoopFleetMirrorRegistry npcFleetRegistryForTest() {
        return npcFleetRegistry;
    }

    /**
     * Test seam: swaps in a registry built over fake mirrors, so a test can watch what a drop does
     * and does not dispose without standing up an engine fleet.
     */
    void installNpcFleetRegistryForTest(CoopFleetMirrorRegistry registry) {
        this.npcFleetRegistry = Objects.requireNonNull(registry, "registry");
    }

    /** The partner player's mirror; test read for the reconnect-grace hold. */
    CoopFleetMirror fleetMirrorForTest() {
        return fleetMirror;
    }

    /**
     * Test seam: swaps in a fake player mirror, so a test can watch what a drop does and does not
     * dispose without standing up an engine fleet.
     */
    void installFleetMirrorForTest(CoopFleetMirror mirror) {
        this.fleetMirror = Objects.requireNonNull(mirror, "mirror");
    }

    /** The guest spawner suppressor; test read for the once-per-session arming. */
    CoopNpcFleetSuppressor npcFleetSuppressorForTest() {
        return npcFleetSuppressor;
    }

    /** Session-scoped NPC streaming flag: true through a reconnect grace, false once it is over. */
    boolean npcReplicationStreamingForTest() {
        return npcReplicationStreaming;
    }

    /** Session-scoped base streaming flag: true through a reconnect grace, false once it is over. */
    boolean baseReplicationStreamingForTest() {
        return baseReplicationStreaming;
    }

    /** The host-authoritative base replicator; test read for the stored desired set. */
    CoopBaseAuthority baseAuthorityForTest() {
        return baseAuthority;
    }

    /** The peer's cached fleet roster (Phase 20 M4); test/bridge read. */
    coop.fleet.CoopRosterCache rosterCache() {
        return rosterCache;
    }

    /** The 16-hex hash of the last roster this side sent; test read. */
    String lastSentRosterHash() {
        return lastSentRosterHash;
    }

    private void sendPong(CoopMessages.Message ping) {
        CoopMessages.Message pong = CoopMessages.pong(
                ping.sessionId(),
                service.nextSeq(),
                clockMillis.getAsLong(),
                ping.seq());
        // A pong answers one ping: it is only meaningful to the peer whose RTT sample it closes.
        service.sendTo(ping.senderId(), pong);
        log("outbound", pong);
    }

    // ---- Phase 20.1 M2 link supervision ---------------------------------------------------------

    /**
     * Once a frame: feed the transport's UDP stamp into the measurement, then on a 1 s tick run the
     * UDP-blocked and degraded rules, and on a 5 s tick ship a {@code LINK_STATUS}.
     *
     * <p>Nothing here can end a session. See {@link CoopLinkQuality} for why silence is not evidence
     * of death in this codebase.
     */
    private void tickLinkSupervision() {
        if (!linkSupervisionArmed) {
            return;
        }
        long now = clockMillis.getAsLong();
        CoopDatagramStats stats = service.datagramStats();
        if (stats.lastInboundDatagramAtMillis() > 0L) {
            // Only the transport knows which datagrams actually came off the UDP socket; ones that
            // arrived wrapped in TCP must not count as evidence that UDP works, or the fallback could
            // never be left.
            linkQuality.noteUdpInbound(stats.lastInboundDatagramAtMillis());
        }

        if (now >= nextLinkEvalAtMillis) {
            nextLinkEvalAtMillis = now + LINK_EVAL_INTERVAL_MILLIS;
            boolean fallback = linkQuality.evaluateFallback(now, peerUdpInboundOkOrNull(now));
            applyStateStreamFallback(fallback, linkQuality.fallbackReason(), true, now);
            // Order matters: the fallback flag is an input to the tier, and the tier is what actually
            // sets the intervals. Running the cadence pick in the same tick is what makes the
            // TCP-wrapped mode present as the pinned floor tier rather than as a second mechanism.
            tickCadence(now, fallback);
            tickInterpolationDelay(now);
            tickDegradedNotice(now);
            maybeLogCombatSampleDrops(now);
            maybeLogGuestDoctor(now, stats);
            maybeDeclareLinkDead(now);
        }

        if (now >= nextLinkStatusAtMillis) {
            nextLinkStatusAtMillis = now + LINK_STATUS_INTERVAL_MILLIS;
            sendLinkStatus(now, stats);
        }
    }

    /**
     * Arms and disarms the supervision on the gameplay-session edge. Runs near the TOP of the frame,
     * before the inbound drain: arming clears the peer's last report and the measurements, and doing
     * that after the drain would throw away a {@code LINK_STATUS} that arrived on the very frame the
     * session went live.
     */
    private void syncLinkSupervisionArming() {
        boolean active = service.role() != CoopConnectionRole.NONE && isGameplaySessionActive();
        if (active == linkSupervisionArmed) {
            return;
        }
        long now = clockMillis.getAsLong();
        linkSupervisionArmed = active;
        if(active)coop.rewards.CoopBattleAssetAudit.roster(sessionState,null);
        // Phase 28 M2: the peer on the other side of this edge has been told nothing, so the next
        // frame owes it the whole policy. On the way out, a guest also forgets the host's rules -
        // a campaign that keeps running solo must not still be living under a policy nobody is
        // broadcasting (and whose default is the safe, pre-Phase-28 behaviour).
        lastSentOptionsVersion = -1;
        lastSentOptionsAppliedVersion = -1;
        if (!active && service.role() != CoopConnectionRole.HOST) {
            optionsPolicy.clearSyncedView();
            lastAnnouncedOptionsVersion = -1;
        }
        // Silent on both edges: a session starting or ending is not a connection event the player
        // needs a banner for.
        applyStateStreamFallback(false, active ? "session started" : "session ended", false, now);
        resetLinkSupervision(now);
        if (active) {
            nextLinkStatusAtMillis = now + LINK_STATUS_INTERVAL_MILLIS;
            nextLinkEvalAtMillis = now + LINK_EVAL_INTERVAL_MILLIS;
        }
    }

    private void resetLinkSupervision(long now) {
        linkQuality.reset(now);
        peerLinkStatus = null;
        peerLinkStatusAtMillis = 0L;
        guestDoctorLogged = false;
        noticeDelivery.reset();
        // Phase 29 M2: a session edge is not a connection event, so the tier goes back to default
        // silently. Without this the next session would inherit the dead link's floor and spend its
        // first thirty seconds at 5 Hz for no reason.
        cadenceController.reset();
        peerCadenceTier = CoopCadenceTier.DEFAULT;
        applyCadenceTier(CoopCadenceTier.DEFAULT, "session edge", false, now);
        interpolationDelayMillis = Math.round(coop.fleet.CoopMotionTimeline.DELAY_SECONDS * 1000.0);
        interpolationDelayChangedAtMillis = 0L;
        motionTimeline.setDelaySeconds(coop.fleet.CoopMotionTimeline.DELAY_SECONDS);
    }

    /**
     * Phase 29 M2 cadence pick, on the 1 s supervision tick.
     *
     * <p>The host evaluates and announces; the guest applies. A tier change on the host pulls the
     * next {@code LINK_STATUS} forward to <em>now</em> rather than waiting up to five seconds for the
     * regular one: for those seconds the two ends would otherwise be sending at different rates, and
     * the whole symmetry argument rests on them not doing that.
     *
     * <p>The guest's own fallback outranks the announcement. It is the only tier decision the guest
     * makes, and it is not really a decision — a stream wrapped in TCP on this side is at the floor
     * whatever the host believes about its own path.
     */
    private void tickCadence(long now, boolean fallbackActive) {
        if (service.role() == CoopConnectionRole.HOST) {
            CoopCadenceController.Decision decision = cadenceController.evaluate(now,
                    linkQuality.medianRttMillis(), linkQuality.lossPercent(now),
                    service.outboundBacklogged(), fallbackActive);
            if (decision.changed()) {
                applyCadenceTier(decision.tier(), decision.reason(), true, now);
                nextLinkStatusAtMillis = now;
            }
        } else if (service.role() == CoopConnectionRole.GUEST) {
            if (fallbackActive) {
                applyCadenceTier(CoopCadenceTier.FLOOR, CoopCadenceController.REASON_FALLBACK,
                        true, now);
            } else {
                applyCadenceTier(peerCadenceTier, "host set " + peerCadenceTier.hz() + " Hz",
                        true, now);
            }
        }
        applyRedundancyDepth(now);
    }

    /**
     * Phase 29 M2 redundancy-depth escape hatch. A second previous section goes on the wire only
     * while all three hold: the floor tier is in force, the loss that justifies it has actually been
     * measured, and the path is still UDP.
     *
     * <p>Loss is taken as the worse of this side's measurement and the peer's reported one, because
     * redundancy protects the <em>outbound</em> direction and only the peer measures that. A missing
     * or stale peer report leaves the local figure, which on a symmetric path is the same story.
     *
     * <p>The two exclusions are not symmetry for its own sake. On the TCP fallback the transport is
     * already reliable, so a third copy is pure duplicated bytes through a head-of-line-blocked
     * socket; and a floor tier chosen because the outbound queue is backed up would be made strictly
     * worse by sending more per datagram.
     */
    private void applyRedundancyDepth(long now) {
        int loss = linkQuality.lossPercent(now);
        if (peerLinkStatus != null && now - peerLinkStatusAtMillis <= PEER_LINK_STATUS_FRESH_MILLIS) {
            loss = Math.max(loss, peerLinkStatus.lossPercent());
        }
        boolean deep = stateStreamTier == CoopCadenceTier.FLOOR
                && !stateStreamFallbackActive
                && loss >= CoopCadenceController.DOWNSHIFT_LOSS_PERCENT;
        int depth = deep ? CoopDatagramRedundancy.MAX_DEPTH : CoopDatagramRedundancy.DEFAULT_DEPTH;
        datagramRedundancy.setDepth(depth);
        npcFleetReplicator.setRedundancyDepth(depth);
    }

    /**
     * The single point where a cadence tier becomes the intervals both state streams send at
     * (Phase 29 M2). Idempotent: the guest calls it every tick with whatever the host announced, and
     * a tier that has not moved costs one comparison.
     *
     * @param announce false on the session edges, where the change is bookkeeping rather than an
     *                 event a player wants a banner for
     */
    private void applyCadenceTier(CoopCadenceTier tier, String reason, boolean announce, long now) {
        if (tier == null || tier == stateStreamTier) {
            return;
        }
        boolean up = tier.ordinal() > stateStreamTier.ordinal();
        stateStreamTier = tier;
        fleetSnapshotCadence.setIntervalMillis(tier.intervalMillis());
        npcFleetReplicator.setMotionIntervalMillis(tier.intervalMillis());
        if (!announce) {
            return;
        }
        CoopLog.info(CoopNetPump.class, "Coop state stream cadence -> " + tier.hz() + " Hz ("
                + tier.intervalMillis() + " ms, " + tier + ") as " + service.role()
                + "; reason=" + reason
                + " rttP50=" + linkQuality.medianRttMillis()
                + " loss=" + linkQuality.lossPercent(now) + "%"
                + " backlog=" + service.outboundQueueDepth()
                + " fallback=" + stateStreamFallbackActive);
        postFeed(up ? FEED_CADENCE_UP : FEED_CADENCE_DOWN, now,
                "联机：状态同步频率已调整为 " + tier.hz() + " Hz。原因：" + displayCadenceReason(reason),
                up ? FEED_GOOD_COLOR : FEED_WARN_COLOR);
    }

    /**
     * Phase 29 M2 adaptive interpolation delay, on the same 1 s tick and on both roles. Mirror's
     * dynamic-adjustment form without its ceiling: two of the peer's send intervals — the Valve rule
     * the M1 constant came from — plus one standard deviation of measured inter-arrival jitter,
     * clamped to [{@link coop.fleet.CoopMotionTimeline#MIN_DELAY_SECONDS},
     * {@link coop.fleet.CoopMotionTimeline#MAX_DELAY_SECONDS}]. Both terms are whole milliseconds
     * already, so no rounding is involved.
     *
     * <p>The interval is the <em>peer's</em> announced tier, because the delay sizes a buffer of what
     * the peer sends. On a clean link at the default tier that is 200 ms plus whatever residual sigma
     * the estimator is reading, and at the floor tier 400 ms plus the same.
     *
     * <p><b>Why there is no ceiling.</b> The first M2 build rounded the buffer up to whole send
     * intervals. Sends happen on ~16 ms campaign frames, so even a loopback session measures 8-11 ms
     * of sigma by construction, and rounding up turned that into a third whole interval: a clean
     * session went 200 -> 300 ms within a second of starting, on both sides. Jitter is paid for in
     * milliseconds now, not in intervals.
     *
     * <p>Two hysteresis rules keep the cursor from chasing the target it is measured against: a new
     * value has to differ from the applied one by at least {@link #INTERP_DELAY_STEP_MILLIS}, and any
     * value is held {@link #INTERP_DELAY_HOLD_MILLIS}. The first value of a session is exempt from
     * both, so a session settles on its measured buffer immediately instead of sitting on the initial
     * constant until something moves a full step. With no ceiling there is no clamp-bound exception
     * either: the targets are continuous in sigma, so a delay parked on the floor tier's 400 ms is
     * one 25 ms step from moving, where whole-interval targets left it 100 ms — half an interval —
     * from the nearest reachable neighbour and pinned there.
     */
    private void tickInterpolationDelay(long now) {
        applyInterpolationDelayTarget(now, interpolationDelayTargetMillis(
                peerCadenceTier.intervalMillis(), linkQuality.jitterStdDevMillis()));
    }

    /**
     * The delay the peer's send {@code intervalMillis} and the measured {@code jitterMillis} ask for,
     * clamped. Pure, and the test seam for the formula.
     *
     * <p><b>Unit note.</b> The interval is stream (game) milliseconds and the sigma is wall
     * milliseconds, and the sum is spent on the cursor's game-time axis. Under fast-forward that
     * makes the sigma term buy proportionally less buffer than a wall-time reading of it suggests.
     * Left as it is on purpose: the certified Phase 29 M2 formula is {@code 2*interval + sigma}, the
     * conversion would need the campaign speed multiplier in force at sample time (which moves every
     * frame and is not carried on the arrival path), and the term it would scale is the small one.
     */
    static long interpolationDelayTargetMillis(long intervalMillis, long jitterMillis) {
        long minDelay = Math.round(coop.fleet.CoopMotionTimeline.MIN_DELAY_SECONDS * 1000.0);
        long maxDelay = Math.round(coop.fleet.CoopMotionTimeline.MAX_DELAY_SECONDS * 1000.0);
        long target = 2L * intervalMillis + Math.max(0L, jitterMillis);
        return Math.max(minDelay, Math.min(maxDelay, target));
    }

    /**
     * The hysteresis half: adopts {@code target} when the step and the hold both allow it. Package
     * private so the hysteresis can be driven with exact targets in tests.
     */
    void applyInterpolationDelayTarget(long now, long target) {
        if (target == interpolationDelayMillis) {
            return;
        }
        boolean firstOfSession = interpolationDelayChangedAtMillis == 0L;
        if (!firstOfSession) {
            if (Math.abs(target - interpolationDelayMillis) < INTERP_DELAY_STEP_MILLIS) {
                return;
            }
            if (now - interpolationDelayChangedAtMillis < INTERP_DELAY_HOLD_MILLIS) {
                return;
            }
        }
        interpolationDelayMillis = target;
        interpolationDelayChangedAtMillis = now;
        motionTimeline.setDelaySeconds(target / 1000.0);
        playerFleetMirrorRegistry.setDelaySeconds(target / 1000.0);
        CoopLog.info(CoopNetPump.class, "Coop interpolation delay -> " + target
                + " ms (peer " + peerCadenceTier.hz() + " Hz, jitter sigma "
                + linkQuality.jitterStdDevMillis() + " ms)");
    }

    /** The interpolation delay currently in force, in milliseconds; test/bridge read. */
    long interpolationDelayMillis() {
        return interpolationDelayMillis;
    }

    /** The tier this side's state streams are sending at; test/bridge read. */
    CoopCadenceTier stateStreamTier() {
        return stateStreamTier;
    }

    /** The tier the peer last announced; test read. */
    CoopCadenceTier peerCadenceTier() {
        return peerCadenceTier;
    }

    /** The NPC motion stream's send interval; test read that the two cadences move together. */
    long npcMotionIntervalMillis() {
        return npcFleetReplicator.motionIntervalMillis();
    }

    /** The state streams' redundancy depth; test read. */
    int stateStreamRedundancyDepth() {
        return datagramRedundancy.depth();
    }

    /** The peer's UDP reading while it is still fresh enough to mean anything, else null. */
    private Boolean peerUdpInboundOkOrNull(long now) {
        if (peerLinkStatus == null || now - peerLinkStatusAtMillis > PEER_LINK_STATUS_FRESH_MILLIS) {
            return null;
        }
        return peerLinkStatus.udpInboundOk();
    }

    /**
     * Applies a fallback transition: the transport the state streams ride on changes, the transition
     * is logged with its numbers, and the player gets one feed line.
     *
     * <p><b>What this method no longer does (Phase 29 M2): set the send intervals.</b> The reduced
     * rate on the TCP path used to be a second cadence mechanism living here, with its own pair of
     * constants and its own recovery edge. It is now the floor tier of
     * {@link CoopCadenceController}, pinned for as long as {@link #stateStreamFallbackActive} holds
     * and released through the same thirty-second clean window as any other downshift — so the
     * degraded mode has no code path of its own to develop its own bugs in. All that is left here is
     * the transport and the announcement.
     */
    private void applyStateStreamFallback(boolean active, String reason, boolean announce, long now) {
        if (active == stateStreamFallbackActive) {
            return;
        }
        stateStreamFallbackActive = active;
        if (!announce) {
            return;
        }
        CoopLog.info(CoopNetPump.class, "Coop state stream "
                + (active ? "switching to TCP fallback" : "returning to UDP")
                + " (" + reason
                + "; udpSilence=" + linkQuality.udpSilenceMillis(now)
                + " ms tcpSilence=" + linkQuality.tcpSilenceMillis(now)
                + " ms peerUdpOk=" + peerUdpInboundOkOrNull(now) + ")");
        if (active) {
            postFeed(FEED_FALLBACK, now,
                    "联机：当前连接的 UDP 不可用，伙伴状态现已改用 TCP 传输。",
                    FEED_WARN_COLOR);
        } else {
            postFeed(FEED_FALLBACK_RECOVERED, now,
                    "联机：UDP 连接已恢复，伙伴状态传输已恢复正常。", FEED_GOOD_COLOR);
        }
    }

    /** Degraded/recovered banner for the feed; the sustain windows live in {@link CoopLinkQuality}. */
    private void tickDegradedNotice(long now) {
        boolean was = linkQuality.degraded();
        boolean isDegraded = linkQuality.evaluateDegraded(now);
        if (was == isDegraded) {
            return;
        }
        if (isDegraded) {
            Integer rtt = linkQuality.rttMillis();
            postFeed(FEED_DEGRADED, now, "联机：连接质量下降（往返延迟 "
                    + (rtt == null ? "未知" : rtt + " 毫秒")
                    + "，丢包率 " + linkQuality.lossPercent(now) + "%）。", FEED_BAD_COLOR);
        } else {
            postFeed(FEED_DEGRADED_RECOVERED, now, "联机：连接质量已恢复。", FEED_GOOD_COLOR);
        }
    }

    /**
     * One INFO line per battle for the RTT samples that battle cost us (S5-A), so a smoke log can show
     * the filter working instead of only the absence of a bad number.
     *
     * <p>It waits {@link #COMBAT_SAMPLE_SETTLE_MILLIS} past the end of the fight rather than firing on
     * the edge: the PONGs for PINGs sent during the battle arrive in the seconds just after it, and
     * they are the point of the filter. Once the settle has passed no further sample can be discarded
     * for this reason, so there is nothing left to accumulate and the line cannot repeat.
     */
    private void maybeLogCombatSampleDrops(long now) {
        if (eitherSideInCombat()) {
            return;
        }
        long endedAt = battleBridge.lastCombatEndedAtMillis();
        if (endedAt <= 0L || now - endedAt < COMBAT_SAMPLE_SETTLE_MILLIS) {
            return;
        }
        int dropped = linkQuality.drainCombatDroppedSamples();
        if (dropped <= 0) {
            return;
        }
        CoopLog.info(CoopNetPump.class, "Coop RTT sample discarded: peer in combat ("
                + dropped + " dropped this battle); battle ended " + (now - endedAt)
                + " ms ago, rtt=" + linkQuality.rttMillis()
                + " p95Rtt=" + linkQuality.p95RttMillis());
    }

    /**
     * The guest's one-shot connection doctor: logged as soon as inbound UDP is observed, or after
     * {@link #GUEST_DOCTOR_DEADLINE_MILLIS} without any. A guest whose router eats UDP otherwise sees
     * nothing but a partner mirror that never moves.
     */
    private void maybeLogGuestDoctor(long now, CoopDatagramStats stats) {
        if (guestDoctorLogged || service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        boolean udpObserved = stats.lastInboundDatagramAtMillis() >= linkQuality.resetAtMillis()
                && stats.lastInboundDatagramAtMillis() > 0L;
        if (!udpObserved && now - linkQuality.resetAtMillis() < GUEST_DOCTOR_DEADLINE_MILLIS) {
            return;
        }
        guestDoctorLogged = true;
        CoopLog.infoNetworkReport(CoopNetPump.class, CoopConnectionDoctor.guestReport(
                guestConnectHost, guestConnectPort, service.isConnected(), udpObserved,
                linkQuality.snapshot(now), stats));
    }

    /**
     * Phase 20.2 link death. A half-open TCP socket after a NAT drop is not reported by the OS for one
     * to two minutes; that is a minute of a session that looks alive, sends into a black hole, and (on
     * the host) blocks the guest's reconnect with "Host already has an active connection". Declaring
     * it dead ourselves and closing it turns that into the ordinary disconnect edge: the guest's
     * 500 ms retry starts now, and the host opens its grace window while there is still a session
     * worth resuming.
     *
     * <p>The exemptions live in {@link CoopLinkQuality#evaluateLinkDeath}; what this supplies is the
     * evidence. The peer's combat state comes from the battle bridge rather than the shared combat
     * pause intent, because that intent is computed host-side only and the guest needs the same
     * answer. Runs on the 1 s supervision cadence, so the log line cannot repeat at frame rate.
     */
    private void maybeDeclareLinkDead(long now) {
        if (!service.isConnected() || !isGameplaySessionActive() || primaryRecovery.coordinator().active()) {
            return;
        }
        if (sessionState.independentGuestRecovery()) {
            for (var peer : service.provenPeerActivity()) {
                boolean inCombat = pauseCoordinator.eitherInCombat() || battleBridge.isRemotePlayerInCombat(peer.playerId());
                var verdict = linkQuality.evaluateLinkDeath(now, inCombat, lastSaveCheckpointAtMillis,
                        Math.max(0L, now - peer.lastTcp()), Math.max(0L, now - peer.lastUdp()));
                if (verdict.dead()) service.dropSilentPeer(peer, verdict.describe());
            }
            return;
        }
        boolean peerInCombat = battleBridge.isRemoteBattleActive() || pauseCoordinator.eitherInCombat();
        CoopLinkQuality.DeathVerdict verdict =
                linkQuality.evaluateLinkDeath(now, peerInCombat, lastSaveCheckpointAtMillis);
        if (!verdict.dead()) {
            return;
        }
        CoopLog.info(CoopNetPump.class,
                "Coop declaring the TCP link dead and closing it as " + service.role()
                        + "; " + verdict.describe());
        service.dropActiveConnection(verdict.describe());
    }

    private void sendLinkStatus(long now, CoopDatagramStats stats) {
        // Phase 20.6: the intel page is fed on the LINK_STATUS cadence rather than per frame, which
        // is the whole reason 20.6 was scheduled to ride 20.1 — the data source already exists at
        // exactly the rate a page wants to be refreshed at.
        intelFeed.publishSession(service.role(), hudState(false).status(), remoteDisplayName());
        intelFeed.publishLink(linkQuality.snapshot(now), linkQuality.transport(),
                stateStreamTier.hz());
        if (!service.isConnected()) {
            return;
        }
        CoopMessages.Message status = CoopMessages.linkStatus(sessionState.sessionId(),
                service.nextSeq(), now, linkQuality.snapshot(now), linkQuality.transport(),
                stateStreamTier.hz(), stats);
        service.send(status);
        log("outbound", status);
    }

    /** Converts internal reconnect reason tokens to concise Simplified Chinese for player-facing feeds. */
    static String displayReconnectReason(String reason) {
        return CoopPrimaryRecoveryFlow.displayReconnectReason(reason);
    }

    /** Converts the cadence controller's diagnostic reason into a player-facing phrase. */
    static String displayCadenceReason(String reason) {
        if (reason == null || reason.isBlank()) return "未提供原因";
        if (CoopCadenceController.REASON_BACKLOG.equals(reason)) return "发送队列积压";
        if (CoopCadenceController.REASON_INITIAL.equals(reason)) return "初始状态";
        if (CoopCadenceController.REASON_FALLBACK.equals(reason)) return "UDP 不可用，已回退到 TCP";
        if (reason.equals(CoopCadenceController.REASON_CLEAN)) {
            return "连接持续稳定 " + (CoopCadenceController.CLEAN_WINDOW_MILLIS / 1000L) + " 秒";
        }
        String lower = reason.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("loss ")) return "丢包率 " + reason.substring(5);
        if (lower.startsWith("rtt ")) return "往返延迟 " + reason.substring(4) + " 毫秒";
        return reason;
    }

    /** Posts one feed notice per kind per {@link #FEED_MIN_INTERVAL_MILLIS}; a flapping link cannot spam. */
    private void postFeed(String kind, long now, String text, java.awt.Color color) {
        noticeDelivery.post(kind, now, text, color);
    }

    private void deliverNotice(CoopNoticeDelivery.Notice<java.awt.Color> notice) {
        coop.ui.CoopFeed.post(notice.text(), notice.color());
        intelFeed.noteEvent(notice.kind(), notice.text(), notice.color());
    }

    /**
     * Inbound logging, level-gated by how much the sender has proved (red-team A4).
     *
     * <p>Before a peer is accepted, <em>anything</em> on this socket came from whoever managed to
     * connect: one INFO line per message is a log-write amplifier a stranger drives for free, on the
     * campaign thread, at whatever rate it can send frames. So the pre-acceptance default is DEBUG
     * (suppressed at Starsector's default level), with an exception for the control-plane types that
     * are the only things worth reading in that window and that arrive a handful of times per
     * connection. Once the session is live nothing changes: the existing high-frequency rule applies
     * and every INFO line the smoke tests read is still there.
     */
    private void logInbound(CoopMessages.Message message) {
        if (isGameplaySessionActive() || (peerAccepted() && isControlPlane(message.type()))) {
            log("inbound", message);
            return;
        }
        CoopLog.debug(CoopNetPump.class, "Coop net " + service.role() + " inbound "
                + message.type() + " seq=" + message.seq());
    }

    /** True once the lobby has taken this peer into the session's guest/host slot. */
    private boolean peerAccepted() {
        CoopLobbyState state = sessionState.connectionState();
        return state == CoopLobbyState.HOST_CONNECTED || state == CoopLobbyState.GUEST_CONNECTED;
    }

    /** Lobby / handshake / seed lock / resume: the pre-session control plane. */
    static boolean isControlPlane(CoopMessages.Type type) {
        return CoopMessageRoutingPolicy.isControlPlane(type);
    }

    /**
     * Whether a message that would make this side <em>answer</em> may be handled (red-team A4).
     *
     * <p>{@code PING} and {@code SESSION_RESUME_REQUEST} are the two types whose handlers reply
     * unconditionally, with no coalesce key, to whoever sent them. From a peer that has neither
     * proved itself in the lobby nor a grace window to resume into, that is a reply channel a
     * stranger opens by connecting, and every reply it earns is a permanent entry in an outbound
     * queue that never drops.
     *
     * <p>The gate is "has the lobby accepted this peer", not "is the session live": the seed-lock
     * window sits between those two, both roles legitimately ping through it, and it is precisely
     * the window where a half-open connection would otherwise stay invisible.
     */
    private boolean mayAnswerUnprovenPeer(CoopMessages.Type type) {
        if (peerAccepted() || isGameplaySessionActive() || primaryRecovery.coordinator().active()) {
            return true;
        }
        unprovenPeerAnswersRefused++;
        if (!unprovenPeerRefusalLogged) {
            unprovenPeerRefusalLogged = true;
            CoopLog.warn(CoopNetPump.class, "Coop refusing to answer " + type
                    + " from a peer with no session and no reconnect grace window"
                    + " (logged once per connection)");
        }
        return false;
    }

    /** Answers refused by {@link #mayAnswerUnprovenPeer}; test read. */
    long unprovenPeerAnswersRefused() {
        return unprovenPeerAnswersRefused;
    }

    private void log(String direction, CoopMessages.Message message) {
        String line = "Coop net " + service.role() + " " + direction + " "
                + message.type() + " seq=" + message.seq();
        // Heartbeat/state traffic (ping/pong, 5 Hz time snapshots) is high-frequency and uninteresting
        // once a session is established, so log it at DEBUG (suppressed by Starsector's default level).
        // Lobby/handshake/seed-lock/disconnect are low-frequency, one-shot, and stay at INFO.
        if (isHighFrequency(message.type())) {
            CoopLog.debug(CoopNetPump.class, line);
        } else {
            CoopLog.info(CoopNetPump.class, line);
        }
    }

    /** An inbound claim parked by the Phase 18 latency lever, with the frame stamp it is due at. */
    private record DelayedInteractionClaim(CoopMessages.Message message, long releaseAtMillis) {
    }

    static boolean isHighFrequency(CoopMessages.Type type) {
        return CoopMessageRoutingPolicy.isHighFrequency(type);
    }

    /** Native clock/stream and other owned protocol capabilities used by primary recovery. */
    private final class RecoveryPort implements CoopPrimaryRecoveryFlow.Port {
        public boolean gameplaySessionActive(){return isGameplaySessionActive();}
        public boolean guestPassedSeedLock(){
            coop.session.CoopJoinPhase phase=sessionState.remotePlayerId()==null?null:
                    lobbyFlow.reportedPhase(sessionState.remotePlayerId());
            return handshakeFlow.guestPassedSeedLock(phase);
        }
        public String remoteDisplayName(){return CoopNetPump.this.remoteDisplayName();}
        public void drainTerminalRejectsBeforeDrop(){CoopNetPump.this.drainTerminalRejectsBeforeDrop();}
        public void resetJoinRoundAfterDrop(){
            lobbyAdmission.dropResetRound();handshakeFlow.resetOutgoingRound();
            preSessionCampaignDropWarned=false;unprovenPeerRefusalLogged=false;unprovenPeerAnswersRefused=0L;
        }
        public void resetOutgoingJoinRound(){lobbyAdmission.resetHello();handshakeFlow.resetOutgoingRound();}
        public void resetConnectionMeasurements(){
            linkSupervisionArmed=false;
            applyStateStreamFallback(false,"peer disconnected",false,clockMillis.getAsLong());
            resetLinkSupervision(clockMillis.getAsLong());
        }
        public void resetInteractionState(){
            try { cancelPendingGuestTransverseJump(); }
            catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopNetPump.class, "Failed to cancel the guest's priming Transverse Jump", ex);
            }
            CoopNetPump.this.resetInteractionState();
        }
        public void clearAdmittedLobbyConnections(){lobbyAdmission.endSessionAdmission();}
        public void clearGuestSeedAck(){handshakeFlow.clearGuestSeedAck();}
        public void clearLatestTimeSnapshot(){latestTimeSnapshot=null;}
        public void processPeerDisconnectEvents(long now){CoopNetPump.this.processPeerDisconnectEvents(now);}
        public long dispatchGeneration(){return dispatchingConnectionGeneration;}
        public boolean checkResumePassword(CoopMessages.Message message){return lobbyAdmission.checkResumePassword(message);}
        public void warnIfResumePasswordEmpty(){lobbyAdmission.warnIfResumePasswordEmpty();}
        public String resumePasswordProof(String nonce){return lobbyAdmission.resumePasswordProof(nonce);}
        public void replyToInboundConnection(CoopMessages.Message request,CoopMessages.Message response){CoopNetPump.this.replyToInboundConnection(request,response);}
        public void log(String direction,CoopMessages.Message message){CoopNetPump.this.log(direction,message);}
        public String desyncCorrelationId(){return CoopNetPump.this.desyncCorrelationId();}
        public void noteDesyncMarkerOnly(String reason,coop.ui.CoopDesyncReason.Source kind,String id){CoopNetPump.this.noteDesyncMarkerOnly(reason,kind,id);}
        public void noteDesync(String reason,coop.ui.CoopDesyncReason.Source kind,String id){CoopNetPump.this.noteDesync(reason,kind,id);}
        public void postFeed(String kind,long now,String text,java.awt.Color color){CoopNetPump.this.postFeed(kind,now,text,color);}
        public void closeLobbyUi(){lobbyFlow.closeLobbyUi();}
        public void claimOwnedPauseForReconnect(){claimCoopPauseHoldForReconnect();}
        public void holdGuestClockForReconnect(){CoopNetPump.this.holdGuestClockForReconnect();}
        public void resetRosterStreamsForResume(){
            lastSentRosterHash="";pendingHostRosterRecipients.clear();rosterCache.reset();
            playerFleetMirrorRegistry.resetRosters();playerFleetMirrorRegistry.resetStreamState();
        }
        public void clearGuestTimeSnapshots(){latestTimeSnapshot=null;lastReconciledTimeSnapshot=null;}
        public void forceFullRebroadcast(String returningPlayer){CoopNetPump.this.forceFullRebroadcast(returningPlayer);}
        public boolean forgetDepartedGuestLobbyRows(String id,String why){return lobbyFlow.forgetDepartedGuestLobbyRows(id,why);}
        public void prependDeferred(CoopMessages.Message message,long generation){
            inboundSchedule.prepend(message, generation);
        }
    }
}
