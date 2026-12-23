package coop.combat;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import java.util.Set;
import java.util.Collections;
import java.util.IdentityHashMap;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.CombatAssignmentType;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopFleetSnapshotFactory;
import coop.fleet.CoopGuestMirrorHandle;
import coop.compat.CoopNexerelinCompat;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.compat.CoopStationMarketDialog;
import coop.fleet.CoopMirrorTags;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSnapshot;
import coop.net.CoopConnectionRole;
import coop.config.CoopOptionsRegistry;
import coop.config.CoopOptionsStore;
import coop.ui.CoopVideoSpectatorView;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.session.CoopSessionState;
import coop.time.CoopSharedPauseCoordinator;
import coop.util.CoopLog;
import coop.util.CoopDebug;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Phase 14 solo own-fleet combat bridge. Owns both halves of a coop battle:
 *
 * <ul>
 *   <li><b>Engaging side</b> — detects battle start/end, becomes that battle's authority, and streams
 *       {@code BATTLE_BEGIN} / {@code BATTLE_STATUS} / {@code BATTLE_END} over reliable TCP.</li>
 *   <li><b>Spectator side</b> — asserts the shared combat pause and posts campaign banners for the
 *       partner's battle beginning and ending.</li>
 * </ul>
 *
 * <h2>Spectator UX: banners, not a panel (revised 2026-08-19)</h2>
 * The original spectator was a live-refreshing {@code CoopBattleStatusPanel} interaction dialog. It
 * was cancelled by user decision: the redraw-on-change rebuild still blinked, and in practice
 * spectating happens out of band (Discord screen-share) where a full-screen dialog on the watching
 * client is in the way. The spectator now gets a {@code CampaignUIAPI.addMessage} banner on
 * {@code BATTLE_BEGIN} and another on {@code BATTLE_END}, and is held by the shared combat pause
 * exactly as before. The {@code BATTLE_STATUS} stream, codec and kill feed are deliberately kept —
 * they are cheap, they work, and they are the raw material for the Phase 22 tactical-map observer;
 * the spectator just logs them at debug level now.
 *
 * <h2>Chosen detection seams (and why)</h2>
 * <ul>
 *   <li><b>Start = the combat plugin's first frame</b> ({@link #onCombatFrame}, driven by
 *       {@link CoopBattleStatusCombatPlugin}). The campaign-side alternatives do not work: campaign
 *       {@code EveryFrameScript}s do not advance in the {@code COMBAT} state, so a
 *       {@code Global.getCurrentState()} transition is unobservable from the pump; and
 *       {@code reportPlayerEngagement} fires inside {@code processEngagementResults}, i.e. <em>after</em>
 *       the battle, which is far too late to pause the partner. The combat plugin is the only seam
 *       that runs on the first frame of combat, and it hands over the {@code CombatEngineAPI} the
 *       status capture needs anyway. It is also the seam for the host-pushed {@code ENGAGE_GUEST}
 *       handoff, which since 2026-08-19 opens the <em>vanilla encounter dialog</em> rather than a
 *       battle ({@link #drivePendingEngage}): the guest may disengage or leave instead of fighting,
 *       so nothing can be announced until combat actually starts. Only the {@code startBattle}
 *       fallback, which forces a battle, still sends {@code BATTLE_BEGIN} up front.</li>
 *   <li><b>End = the first campaign frame after combat</b> ({@link #tickCampaign}), gated on having
 *       actually seen a combat frame. This catches every exit — victory, defeat, retreat, disengage —
 *       without depending on which engagement-result callback vanilla chose to fire.
 *       {@code reportBattleOccurred} / {@code reportPlayerEngagement} are wired in as
 *       <em>enrichment</em> (the outcome string in {@code BATTLE_END}), never as the trigger, because
 *       neither fires for a battle the player disengaged from before contact.</li>
 * </ul>
 *
 * <h2>Mid-combat send: flushable, and it is done here</h2>
 * The campaign pump does not advance during combat, so nothing would drain the outbound queue until
 * the battle ended (the spike observed exactly that backlog-flush on return). {@link #onCombatFrame}
 * therefore calls {@link CoopNetService#flushOutbound()} itself. That is safe rather than a thread
 * hack: combat plugin frames run on the same game thread as the campaign pump (the two states never
 * run concurrently), and independently of that {@code CoopNetService} is written for it — the
 * outbound queue is a {@code ConcurrentLinkedQueue} and every channel mutation is inside
 * {@code lifecycleLock} on non-blocking {@code java.nio} channels, so the call can neither block the
 * combat frame nor corrupt pump state. Inbound is deliberately <em>not</em> drained mid-combat: the
 * engaging client has no use for campaign traffic while fighting, and TCP holds it until return.
 *
 * <h2>Phase 15: the campaign result is built later than the battle ends, on purpose</h2>
 * {@code BATTLE_END} goes out the instant combat is over, because the spectator's banner and the
 * shared combat pause must not wait. The {@link CoopBattleResult} cannot be built there: on return
 * from combat the vanilla encounter dialog is still on screen (recovery, salvage, "engage again"),
 * and it is the dialog's <em>LEAVE</em> path that runs
 * {@code FleetEncounterContext.applyAfterBattleEffectsIfThereWasABattle} — the point where losing
 * fleets are actually despawned and rosters finalised. Reading the mirror before that reports a dead
 * fleet as a survivor. So {@link #endLocalBattle} parks a {@link PendingResult} and
 * {@link #drivePendingResult} builds and dispatches it on the first campaign frame with no dialog
 * open. <b>An open dialog is not a timeout condition:</b> a player picking through salvage and ship
 * recovery can hold the encounter dialog open for minutes, so while one is on screen the parked
 * result's clock is renewed every frame and {@link #notifyBattleConcluded} is re-fired on a
 * {@link #FREEZE_REFRESH_INTERVAL_MILLIS} cadence — keeping the guest's mirror freeze and the host's
 * engage cooldown alive for as long as the dialog actually lasts (otherwise the ~1 s
 * {@code NPC_FLEET_SET} stream would thaw and resurrect the kill mid-dialog, and the result built
 * afterwards would report it as a full-strength survivor). The
 * {@link #PENDING_ACTION_TIMEOUT_MILLIS} escape hatch therefore only measures the genuinely wedged
 * states — no dialog but the battle flag or game state never settled, or no sector to read. The
 * partner is held by the guest's screen-pause intent for that whole window, so nothing races it.
 *
 * <h2>Disconnect mid-combat</h2>
 * Finish locally, reconcile by authority. If the session dies while a local battle is running, the
 * {@code BATTLE_END} never sends; that is safe (the host's authoritative state resurrects whatever it
 * would have changed) and is logged loudly by {@link #discardedResultMessage}. The spectator gets the
 * "connection lost" banner. No freeze, no countdown, no rollback — the cancelled protocol depended on
 * programmatic save-loading that does not exist.
 */
public final class CoopBattleBridge implements AutoCloseable {

    /** 2.5 Hz: inside the plan's 300-500 ms window, cheap on a 64 KB TCP frame budget. */
    static final long STATUS_INTERVAL_MILLIS = 400L;
    /**
     * Hard cap on ships in one {@code BATTLE_STATUS}. A 200-ship line-item body is ~14 KB, well under
     * the 64 KB frame limit; anything past this is a runaway and is truncated rather than dropped.
     */
    static final int MAX_STATUS_SHIPS = 200;
    /**
     * How long the spectator side keeps believing in a battle it has heard nothing about (red-team
     * B3). 75x {@link #STATUS_INTERVAL_MILLIS}: the engaging client sends a status every 400 ms for
     * the whole fight, so 30 s of silence is not a slow frame, it is a peer that died mid-combat.
     *
     * <p>Without this {@code remoteBattleActive} is set by {@code BATTLE_BEGIN} and cleared only by
     * {@code BATTLE_END} — which never arrives when the link dies during the fight. The flag is
     * exemption (a) of the Phase 20.2 link-death rule <em>and</em> the host's combat pause intent, so
     * a mid-combat death left the host paused in a phantom battle, unable to ever declare the link
     * dead, for as long as the process ran.
     */
    static final long REMOTE_BATTLE_SILENCE_TIMEOUT_MILLIS = 30_000L;
    /** Kill-feed depth carried in every snapshot (it is stateless — the newest snapshot must stand alone). */
    static final int KILL_FEED_DEPTH = 12;
    /**
     * Safety valve: if a local battle is "begun" but no combat frame ever arrives, something rejected
     * the state transition. Give up, release the partner, and log — never leave the shared clock stuck.
     */
    static final long BATTLE_START_TIMEOUT_MILLIS = 15000L;
    /**
     * Banners waiting for a campaign frame with a live UI. Bounded because a client that never gets a
     * UI (title screen, teardown) must not accumulate them; the oldest are dropped.
     */
    static final int MAX_PENDING_BANNERS = 8;
    /** Recently closed remote battles remembered to make lifecycle edges idempotent. */
    static final int MAX_CLOSED_REMOTE_BATTLES = 64;
    /** A queued host-pushed action that cannot be honoured for this long is dropped. */
    static final long PENDING_ACTION_TIMEOUT_MILLIS = 60000L;
    /**
     * How often the parked battle result re-fires {@link #notifyBattleConcluded} while the post-battle
     * dialog is open, keeping the mirror freeze and engage cooldown renewed (class doc, Phase 15).
     */
    static final long FREEZE_REFRESH_INTERVAL_MILLIS = 2000L;


    /**
     * The bridge the in-combat plugin talks to. Static because {@link CoopBattleStatusCombatPlugin}
     * is instantiated by the engine per battle and has no other route back to the session. Replaced
     * whenever a new pump is built ({@code CoopModPlugin.onGameLoad}), so the last game load wins.
     */
    private static volatile CoopBattleBridge activeBridge;
    /** Permanent owner disposal; an ordinary transport drop is deliberately not a close. */
    private volatile boolean closed;

    private final CoopNetService service;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final CoopSharedPauseCoordinator pauseCoordinator;
    public void reportPreBattlePublication(boolean published) { autosave.publication(published); }
    public void reportPreBattlePersonalWrite() { autosave.personalWrite(); }

    public boolean deferCombatDatagrams() {
        var decoder = combatStreams.client();
        return decoder != null && decoder.backpressured();
    }

    private final CoopPreBattleAutosave autosave;

    // ---- engaging side ----
    private boolean localBattleActive;
    private boolean sawCombatFrame;
    private boolean localBattleEndSent;
    private String localBattleId = "";
    private String localEnemySummary = "";
    private String localBattleLocationName = "";
    private CoopMessages.BattleKind localBattleKind = CoopMessages.BattleKind.PLAYER;
    /** True only when this local scene was matched to the shared transition by location + fleet identity. */
    private boolean localBattleSharesTransition;
    private long localBattleBeganAtMillis;
    private long localStatusSeq;
    private long nextStatusAtMillis;
    private String pendingOutcome = "";
    /** Ships seen in the previous capture, so a vanished ship becomes a kill-feed entry. */
    private final Map<String, String> lastSeenShips = new LinkedHashMap<>();
    private final List<String> killFeed = new ArrayList<>();
    /** Host {@code coopFleetId}s this client is fighting, captured at battle start (Phase 15). */
    private final List<String> localBattleNpcFleetIds = new ArrayList<>();
    /** The finished battle whose campaign result is waiting for the encounter dialog to close. */
    private PendingResult pendingResult;
    /** Last {@link #notifyBattleConcluded} re-fire while the post-battle dialog held the result. */
    private long lastFreezeRefreshMillis;

    /**
     * Wall clock of the last battle end on either side; see {@link #lastCombatEndedAtMillis()}. Not
     * per side: what the link measurement needs is "when did a stopped pump last start running again",
     * and the later of the two ends is that answer.
     */
    private long lastCombatEndedAtMillis;

    // ---- spectator side ----
    private record RemoteBattleState(boolean active,String id,String owner,List<String> fleets,
            CoopBattleStatus status,long signal,String digest,boolean suppressEndBanner,RemoteBattleNotice notice) { }
    private final Map<String,RemoteBattleState> remoteBattles=new LinkedHashMap<>();
    private boolean remoteBattleSuppressEndBanner;
    private record RemoteBattleNotice(String session,String lease,String location){}
    private RemoteBattleNotice remoteBattleNotice;
    private RemoteBattleState remoteState(){return new RemoteBattleState(remoteBattleActive,remoteBattleId,
        remoteBattleOwnerId,List.copyOf(remoteBattleNpcFleetIds),remoteStatus,remoteBattleSignalAtMillis,remoteStatusDigest,remoteBattleSuppressEndBanner,remoteBattleNotice);}
    private void loadRemoteState(RemoteBattleState state) {
        remoteBattleActive=state!=null && state.active();remoteBattleId=state==null?"":state.id();
        remoteBattleOwnerId=state==null?"":state.owner();remoteBattleNpcFleetIds.clear();
        if(state!=null)remoteBattleNpcFleetIds.addAll(state.fleets());
        remoteStatus=state==null?null:state.status();remoteBattleSignalAtMillis=state==null?0:state.signal();
        remoteStatusDigest=state==null?"":state.digest();
        remoteBattleSuppressEndBanner=state!=null&&state.suppressEndBanner();
        remoteBattleNotice=state==null?null:state.notice();
    }
    private void handleRemoteBattle(CoopMessages.Message message,java.util.function.Consumer<CoopMessages.Message> action) {
        if(service.role()!=CoopConnectionRole.HOST) {action.accept(message);return;}
        String sender=message.senderId();
        // The last loaded spectator is a cursor, never the identity of a survivor.
        if(remoteBattles.isEmpty()) {
            if(session.peerRegistry().snapshot().size()<=1 &&
                    (!remoteBattleActive || remoteBattleOwnerId.equals(sender))) {action.accept(message);return;}
            if(remoteBattleActive && !remoteBattleOwnerId.isBlank())
                remoteBattles.put(remoteBattleOwnerId,remoteState());
        }
        if(readyFleetCommandPeer(sender)==null)return;
        loadRemoteState(remoteBattles.get(sender));
        try{action.accept(message);}finally{remoteBattles.put(sender,remoteState());}
    }
    private java.util.Set<String> activeRemotePlayers() {
        var players=new java.util.LinkedHashSet<String>();
        for(var entry:remoteBattles.entrySet())if(entry.getValue().active())players.add(entry.getKey());
        if(remoteBattleActive && !remoteBattleOwnerId.isBlank())players.add(remoteBattleOwnerId);
        return players;
    }
    private boolean remoteBattleActive;
    private String remoteBattleId = "";
    /** Authenticated owner of {@link #remoteBattleId}; used to bind status/end edges to their sender. */
    private String remoteBattleOwnerId = "";
    /** Host {@code coopFleetId}s the partner reported fighting, from its {@code BATTLE_BEGIN}. */
    private final List<String> remoteBattleNpcFleetIds = new ArrayList<>();
    private CoopBattleStatus remoteStatus;
    /** Wall clock of the newest BATTLE_BEGIN/BATTLE_STATUS; see the silence timeout above. */
    private long remoteBattleSignalAtMillis;
    /** Last logged status digest, so the debug line is change-detected rather than per snapshot. */
    private String remoteStatusDigest = "";
    private final Deque<String> pendingBanners = new ArrayDeque<>();
    /**
     * Bounded replay guard for remote battle lifecycle messages. TCP preserves live-stream order,
     * but queued callbacks, recovery and duplicate delivery can still surface an old edge after the
     * state machine has advanced. Remembering closed (or superseded) identities prevents an old
     * STATUS from resurrecting a finished battle and prevents duplicate BEGIN/END banners.
     */
    private final LinkedHashMap<String, Boolean> closedRemoteBattles = new LinkedHashMap<>();
    private String closedRemoteBattleLedgerSessionId = "";

    // ---- Phase 34D1: optional mod interaction diagnostics ----------------------------------------
    /** Identity latch: log a campaign dialog only when it opens, changes plugin/target, or closes. */
    private Object observedInteractionDialogIdentity;
    private String observedInteractionDialogSignature = "";
    /** Candidate battle identity allocated synchronously before the native fleet plugin starts combat. */

    // ---- Phase 34C: one negotiated shared battle transition per host/guest session ---------------
    private CoopBattleTransition sharedBattleTransition;
    private String sharedTransitionEnemySummary = "";
    private String sharedTransitionLocationName = "";
    private final List<String> sharedTransitionNpcFleetIds = new ArrayList<>();
    private boolean sharedTransitionTimeoutReported;
    /** Injected by CoopNetPump: only battle-control messages may be dispatched while the pump is paused in COMBAT. */
    private Runnable combatInboundDrainer = () -> { };

    // ---- host-pushed actions queued on the guest ----
    private PendingEngage pendingEngage;
    private PendingDialog pendingDialog;
    /**
     * The {@code coopFleetId} of an {@code ENGAGE_GUEST} encounter whose vanilla dialog is on screen
     * (or about to be), empty when none. It is the handoff's "in progress" marker: it suppresses a
     * second handoff while the guest is still choosing — the host's 15 s {@code HANDOFF_GRACE} window
     * is sized for the old fire-and-fight path and lapses while a player reads an encounter — and it
     * is what tags the resulting battle {@code ENGAGE_GUEST}.
     */
    private String engageDialogFleetId = "";
    private String engageDialogFleetName = "";
    /** Set on the combat frame that the encounter produced, so its close needs no "no battle" line. */
    private boolean engageDialogBecameBattle;
    /**
     * The {@code coopFleetId} of a staged {@code DIALOG_BEGIN} encounter whose engagement shield is
     * currently down, empty when none. {@link CoopCustomsDialogStaging#stage} has to clear
     * {@code FLEET_IGNORES_OTHER_FLEETS} for the patrol-stop rules to fire, and nothing else ever
     * puts it back on a live mirror, so this is what remembers to.
     */
    private String customsDialogFleetId = "";

    private boolean sessionWasActive;

    // Phase 34D9: guest pilot input is applied only to explicitly mapped remote-owned mirror ships
    // in the authority's live CombatEngine. The model and queue are reset at every battle/session edge.
    private final CoopCombatPilotInputCollector combatInputCollector = new CoopCombatPilotInputCollector();
    private final Deque<AuthenticatedCombatInput> queuedCombatInputs = new ArrayDeque<>();
    private final CoopCombatPilotControllers combatPilots;
    private final CoopCombatParticipantDeployer participantDeployer;
    private CombatEntityMapper combatEntityMapper = ship -> null;
    private CoopCombatAuthorityModel combatAuthorityModel;
    private String combatAuthorityModelBattleId = "";
    private long combatInputSequence;
    private static final int MAX_QUEUED_COMBAT_INPUTS = 128;
    private final CoopCombatFrameCadence inputFrameCadence=new CoopCombatFrameCadence();
    private static final long COMBAT_INPUT_STALE_MILLIS = 250L;

    // Phase 34D10: the host captures resolved engine state; the guest reassembles, validates and
    // interpolates latest-wins snapshots for a render-only ghost overlay. It never applies damage.
    private final CoopCombatAuthorityCapture combatAuthorityCapture = new CoopCombatAuthorityCapture();
    private final Map<String, coop.career.CoopCommissionBattleRewards.DelegatedRewards> commissionTargets = new LinkedHashMap<>();
    private java.util.function.Function<String, Set<String>> commissionRoster = ignored -> Set.of();
    private String combatAuthorityCaptureBattleId = "";
    private long combatAuthorityTick;
    private final CoopCombatStreamLifecycle<CoopCombatEntityStream.Sender, CoopCombatEncodeWorker,
            CoopCombatSyncServer, CoopCombatSyncClient, CoopCombatEntityStream.Receiver> combatStreams =
            new CoopCombatStreamLifecycle<>(
                    sender -> new CoopCombatStreamLifecycle.AuthorityScope(sender.session, sender.battle, sender.authority),
                    client -> new CoopCombatStreamLifecycle.ReplicaScope(client.session, client.battle, client.authority, client.lease));
    private CoopCombatAuthorityFrameAssembler authorityFrameAssembler;
    private CoopCombatAuthorityReplica authorityFrameReplica;
    private String authorityFrameReplicaBattleId = "";
    private CoopCombatAuthorityFrame latestRemoteAuthorityFrame;
    private Map<String,List<CoopCombatAuthorityFrame.WeaponState>> latestRemoteCompleteLoadouts;
    private long latestRemoteAuthorityReceivedAtMillis;
    private Map<String,CoopCombatSnapshotBuffer.MotionSample> latestRemoteMotionSamples=Map.of();
    private java.util.function.Function<String,com.fs.starfarer.api.fleet.FleetMemberAPI> remoteCombatMemberResolver=ignored->null;
    @FunctionalInterface
    public interface NpcMemberResolver {
        String hostMemberId(String target, CampaignFleetAPI mirror, String engineMemberId);
    }
    private NpcMemberResolver npcMemberResolver = (target, mirror, member) -> "";

    public void setNpcMemberResolver(NpcMemberResolver resolver) {
        npcMemberResolver = Objects.requireNonNull(resolver, "resolver");
    }

    public void setRemoteCombatMemberResolver(java.util.function.Function<String,com.fs.starfarer.api.fleet.FleetMemberAPI> resolver) {
        remoteCombatMemberResolver=Objects.requireNonNull(resolver);
    }
    private String hostSoloDeclinedBattleId = "";
    private record HostSoloAdmission(String session,String logicalBattle,InteractionDialogAPI dialog,
                                     BattleAPI nativeBattle,Set<String> targets) {
        HostSoloAdmission { targets=Set.copyOf(targets); }
    }
    private HostSoloAdmission hostSoloAdmission;
    private long nextReplicaStatsAt;
    private long replicaPeakUs,replicaGapPeakMs,lastReplicaAdvanceAt,capturePeakUs,encodePeakUs;
    private long nextAuthorityDiagnosticAt;
    private int guestShieldIntent=-1;
    private String guestPilotMemberId="";
    private int guestDeploymentCursor;
    private CoopSharedDeploymentRuntime deploymentRuntime;
    private final CoopReinforcementButton reinforcementButton=new CoopReinforcementButton();
    private boolean reinforcementInputDisabled;
    private CoopSharedDeploymentRuntime deploymentRuntime(){if(deploymentRuntime==null){deploymentRuntime=new CoopSharedDeploymentRuntime(service,session);deploymentRuntime.pendingDeployment(this::ordinaryDeploymentPending);}return deploymentRuntime;}
    private boolean ordinaryDeploymentPending(String id){
        if(sharedBattleTransition==null||!isBattleAuthority())return false;
        var member=CoopBattleEntityId.fromWireKey(id);
        if(!sharedBattleTransition.isParticipant(member.playerId()))return false;
        if(participantDeployer.pendingFor(id,member.playerId()))return true;
        var peer=readyFleetCommandPeer(member.playerId());if(peer==null)return false;
        // Reliable support messages are drained before queued pilot/deployment inputs. An
        // already authenticated ordinary admission must not become top-entry reinforcement.
        for(var item:queuedCombatInputs){var command=item.command();
            if(!member.playerId().equals(item.authenticatedPlayerId())
                    ||!session.sessionId().equals(command.sessionId())
                    ||!sharedBattleTransition.battleId().equals(command.battleId())
                    ||!Objects.equals(peer.peerSessionId(),command.peerSessionId()))continue;
            if(!command.deploymentOnly()&&id.equals(command.controlledEntityId()))return true;
            if(CoopCombatEngineReplica.unpack(command.deployedMembers()).contains(member.localEntityId()))return true;
        }
        return false;
    }
    private void tickDeploymentPool(CombatEngineAPI engine,long now){
        if(engine==null||sharedBattleTransition==null||!localBattleSharesTransition||!isSessionActive()||!service.isConnected()
                ||sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED||sharedBattleTransition.phase()==CoopBattleTransition.Phase.ABORTED){if(deploymentRuntime!=null)deploymentRuntime.clear();return;}
        var players=new LinkedHashSet<>(sharedBattleTransition.acceptedParticipantPlayerIds());players.add(sharedBattleTransition.authorityPlayerId());
        if(players.size()<2||!players.contains(session.localPlayerId()))return;
        deploymentRuntime().tick(engine,sharedBattleTransition.battleId(),isBattleAuthority(),sharedBattleTransition.authorityPlayerId(),players,ship->combatEntityMapper.entityIdForRemoteOwner(ship),remoteCombatMemberResolver,now);
    }
    public void prepareDeploymentUi(CombatEngineAPI engine){
        if(closed||engine==null||sharedBattleTransition==null)return;
        if(deploymentRuntime!=null&&deploymentRuntime.activeFor(engine,sharedBattleTransition.battleId()))return;
        // Reuse the exact native-scene proof established by prepareDeploymentEntry. A render
        // callback from another engine or an unaccepted player cannot acquire this budget.
        if(!deploymentEntryAuthorized(engine))return;
        var players=new LinkedHashSet<>(sharedBattleTransition.acceptedParticipantPlayerIds());
        players.add(sharedBattleTransition.authorityPlayerId());
        if(players.size()<2||!players.contains(session.localPlayerId()))return;
        var runtime=deploymentRuntime();
        if(!runtime.prepare(engine,sharedBattleTransition.battleId(),isBattleAuthority(),
                sharedBattleTransition.authorityPlayerId(),players,
                ship->combatEntityMapper.entityIdForRemoteOwner(ship),remoteCombatMemberResolver))return;
        runtime.refreshBudget();
    }
    /** Called before vanilla's first victory-banner pass, including the deployment screen. */
    public void prepareCombatScene(CombatEngineAPI engine){
        if(closed)return;
        if(maintainCancelledDelegatedScene(engine))return;
        maintainReplicaVictoryHold(engine);
        prepareDeploymentEntry(engine,true);
        prepareDeploymentUi(engine);
    }
    private CoopCombatDeploymentEntry deploymentEntry;
    private CombatEngineAPI deploymentEntryEngine;private BattleAPI deploymentEntryNativeBattle;
    private String deploymentEntrySession="",deploymentEntryBattle="",deploymentEntryOwner="";
    private void clearDeploymentEntry(){
        var entry=deploymentEntry;deploymentEntry=null;deploymentEntryEngine=null;deploymentEntryNativeBattle=null;
        deploymentEntrySession=deploymentEntryBattle=deploymentEntryOwner="";
        if(entry!=null)try{entry.close();}catch(RuntimeException|LinkageError ex){
            CoopLog.warn(CoopBattleBridge.class,"Coop deployment entry listener cleanup failed",ex);
        }
    }
    private boolean deploymentEntryAuthorized(CombatEngineAPI engine){
        if(closed||engine!=deploymentEntryEngine||!isCampaignBattle(engine)||!isSessionActive()
                ||!service.isConnected()||sharedBattleTransition==null
                ||!deploymentEntrySession.equals(session.sessionId())
                ||!deploymentEntrySession.equals(sharedBattleTransition.sessionId())
                ||!deploymentEntryBattle.equals(sharedBattleTransition.battleId()))return false;
        var phase=sharedBattleTransition.phase();
        if(phase!=CoopBattleTransition.Phase.STARTING&&phase!=CoopBattleTransition.Phase.SCENE_READY
                &&phase!=CoopBattleTransition.Phase.ACTIVE)return false;
        String local=session.localPlayerId();return local.equals(sharedBattleTransition.authorityPlayerId())
                ?isBattleAuthority():(phase==CoopBattleTransition.Phase.ACTIVE
                    ?sharedBattleTransition.committedParticipantPlayerIds():sharedBattleTransition.acceptedParticipantPlayerIds()).contains(local);
    }
    private boolean localDeploymentMember(com.fs.starfarer.api.fleet.FleetMemberAPI member){
        if(member==null||member.isFighterWing())return false;
        var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
        if(fleet==null||fleet.getFleetData()==null)return false;
        for(var own:Objects.requireNonNullElse(fleet.getFleetData().getMembersListCopy(),List.<com.fs.starfarer.api.fleet.FleetMemberAPI>of()))
            if(own!=null&&Objects.equals(own.getId(),member.getId()))return true;
        return false;
    }
    private boolean remoteDeploymentMember(ShipAPI ship){
        if(!isBattleAuthority()||sharedBattleTransition==null||ship==null||ship.getFleetMember()==null
                ||deploymentRuntime!=null&&deploymentRuntime.isReinforcement(ship))return false;
        String key=combatEntityMapper.entityIdForRemoteOwner(ship);if(key==null||key.isBlank())return false;
        try{var id=CoopBattleEntityId.fromWireKey(key);
            if(id.playerId().equals(session.localPlayerId())||readyFleetCommandPeer(id.playerId())==null
                    ||!sharedBattleTransition.acceptedParticipantPlayerIds().contains(id.playerId()))return false;
            // The mapper resolves this exact engine member through the authenticated mirror registry.
            // The deployment resolver also repairs equipment and may temporarily return null; it is
            // not an ownership check and must not defer a native body's entry until a later frame.
            return true;
        }catch(IllegalArgumentException ex){return false;}
    }
    private void prepareDeploymentEntry(CombatEngineAPI engine,boolean initialScene){
        if(engine==null||!isCampaignBattle(engine)||sharedBattleTransition==null||!isSessionActive()
                ||!service.isConnected())return;
        // The same battle cannot transfer its native entry listener to another engine.
        if(deploymentEntry!=null&&deploymentEntrySession.equals(session.sessionId())
                &&deploymentEntryBattle.equals(sharedBattleTransition.battleId()))return;
        String location=normalizeContext(CoopBattleEngineReadings.currentLocationName());
        if(location.isBlank()||!location.equals(normalizeContext(sharedTransitionLocationName))
                ||opponentCoopFleetIds(engine,service.role()==CoopConnectionRole.HOST).stream().noneMatch(sharedTransitionNpcFleetIds::contains))return;
        clearDeploymentEntry();deploymentEntryOwner=session.localPlayerId();deploymentEntryEngine=engine;deploymentEntrySession=session.sessionId();deploymentEntryBattle=sharedBattleTransition.battleId();
        if(!deploymentEntryAuthorized(engine)){deploymentEntryEngine=null;return;}
        var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();deploymentEntryNativeBattle=fleet==null?null:coop.compat.CoopEncounterBattleIdentity.original(fleet.getBattle());
        deploymentEntry=new CoopCombatDeploymentEntry(engine,()->deploymentEntryAuthorized(engine),
                this::localDeploymentMember,this::remoteDeploymentMember,initialScene,participantDeployer.entryReservations());
    }
    private record ReplicaVictoryScene(String session,String transition,String battle,String authority,
            String local,CombatEngineAPI engine) {}
    private ReplicaVictoryScene replicaVictoryScene;
    private boolean replicaVictoryHoldWarned;
    private void maintainReplicaVictoryHold(CombatEngineAPI engine){
        if(closed||engine==null||!isCampaignBattle(engine)||sharedBattleTransition==null)return;
        var transition=sharedBattleTransition;var phase=transition.phase();
        if(phase!=CoopBattleTransition.Phase.STARTING&&phase!=CoopBattleTransition.Phase.SCENE_READY
                &&phase!=CoopBattleTransition.Phase.ACTIVE)return;
        String local=cleanPlayerId(session.localPlayerId());
        boolean committed=matchesCommittedScene(engine);
        if(local.isBlank()&&committed)local=committedScene.local();
        if(local.isBlank()&&replicaVictoryScene!=null&&replicaVictoryScene.engine()==engine)
            local=replicaVictoryScene.local();
        if(local.isBlank()||local.equals(transition.authorityPlayerId()))return;
        String currentSession=cleanPlayerId(session.sessionId());
        if(!currentSession.isBlank()&&!transition.sessionId().equals(currentSession))return;
        var admitted=phase==CoopBattleTransition.Phase.ACTIVE
                ?transition.committedParticipantPlayerIds():transition.acceptedParticipantPlayerIds();
        if(!admitted.contains(local))return;
        var scope=new ReplicaVictoryScene(transition.sessionId(),transition.transitionId(),transition.battleId(),
                transition.authorityPlayerId(),local,engine);
        if(!isSessionActive()&&!committed&&!scope.equals(replicaVictoryScene))return;
        if(!scope.equals(replicaVictoryScene)){
            // A bound live transition cannot acquire a second engine just because its target matches.
            if(replicaVictoryScene!=null&&replicaVictoryScene.session().equals(scope.session())
                    &&replicaVictoryScene.transition().equals(scope.transition()))return;
            if (!committed && !matchesReplicaVictoryEncounter(engine)) return;
            replicaVictoryScene=scope;replicaVictoryHoldWarned=false;
        }
        try{CoopCombatReplicaVictoryHold.maintain(engine);}
        catch(RuntimeException|LinkageError ex){if(!replicaVictoryHoldWarned){replicaVictoryHoldWarned=true;
            CoopLog.warn(CoopBattleBridge.class,"Coop replica victory prompt hold unavailable; combat synchronization continues",ex);}}
    }

    private boolean matchesReplicaVictoryEncounter(CombatEngineAPI engine) {
        if (!isSessionActive() || !service.isConnected()) return false;
        String location = normalizeContext(CoopBattleEngineReadings.currentLocationName());
        if (location.isBlank() || !location.equals(normalizeContext(sharedTransitionLocationName))
                || sharedTransitionNpcFleetIds.isEmpty()) return false;
        var opponents = opponentCoopFleetIds(engine, service.role() == CoopConnectionRole.HOST);
        if (opponents.stream().noneMatch(sharedTransitionNpcFleetIds::contains)) return false;
        return !localBattleActive || (localBattleSharesTransition && matchesSharedTransitionScene());
    }

    public void renderDeploymentButton(CombatEngineAPI engine){
        if(closed)return;
        prepareDeploymentUi(engine);
        if(sharedBattleTransition!=null&&deploymentEntryAuthorized(engine)&&deploymentRuntime!=null
                &&deploymentRuntime.activeFor(engine,sharedBattleTransition.battleId())){
            deploymentRuntime.renderDeployment();reinforcementButton.render(engine);
        }
    }

    private final CoopCombatParticipantJournal participantJournal=new CoopCombatParticipantJournal();
    private final java.util.Deque<com.fs.starfarer.api.campaign.BattleAPI> sharedCampaignBattles=new java.util.ArrayDeque<>();
    public boolean ownsSharedCampaignBattle(Object battle) {
        if(battle instanceof BattleAPI value)battle=coop.compat.CoopEncounterBattleIdentity.original(value);
        if(battle==null)return false;
        for(var known:sharedCampaignBattles)if(known==battle)return true;
        return false;
    }
    private CoopEncounterContinuation continuation;
    private String pendingEncounterInitiator="";
    private String initialInitiatorTarget="";
    private String initiatorGuestTarget="";
    private final CoopBattleEntryState<InteractionDialogAPI,Object> battleEntryState=new CoopBattleEntryState<>();
    private String sharedEncounterInitiator="",sharedEncounterInitiatorName="";

    private InteractionDialogAPI acceptedHostEntryDialog;
    private String acceptedHostEntryTarget="",acceptedHostEntryOwner="";
    private long acceptedHostEntryDeadline,nextAcceptedHostEntryDiagnostic;
    private CombatEngineAPI reconnectAuthorityEngine;
    private String pursuitParent="";
    private CoopHostedTransfer hostedTransfer;
    private CoopHostedParticipation participation;

    // Runs even when the last guest has dropped, before terminal and stream-hold shortcuts.
    private void finishExpiredSeats(CombatEngineAPI engine,long now) {
        var current=participation;
        if (current==null || !current.owns(sharedBattleTransition) || !current.pending()
                || !isCommittedAuthorityScene(engine)) return;
        try {
            var ships=engine.getShips();
            if (ships==null) current.unreadable();
            else for (var ship:ships) if (ship!=null) current.observed(combatEntityMapper.entityIdForRemoteOwner(ship));
            participantDeployer.recordPresence(current);
        } catch (RuntimeException|LinkageError failure) { current.unreadable(); }
        var t=sharedBattleTransition;
        for (var expired:current.tick(session,service::isPeerConnected,now).entrySet()) {
            String player=expired.getKey();
            boolean unused=expired.getValue();
            if (unused && rewards!=null && recoveryBattle!=null && recoveryRound.equals(t.battleId()))
                unused=rewards.markUnusedSeat(recoveryBattle,t.battleId(),player);
            if (!t.expireActiveParticipant(player,now,unused)) continue;
            if (service.role()==CoopConnectionRole.HOST) continuation().retireDecision(t.battleId(),player);
            queuedCombatInputs.removeIf(i->player.equals(i.authenticatedPlayerId()));
            participantDeployer.retainPlayers(t.participantPlayerIds());
            combatPilots.releaseOwner(player);
            var eligible=t.committedRound().rewardPlayers();
            if (recoveryBattle!=null && recoveryRound.equals(t.battleId())) {
                rewardParticipants.put(recoveryBattle,eligible);
                for (var d:List.copyOf(encounterDialogPlayers.keySet()))
                    if (dialogBattle(d)==recoveryBattle) rememberRewardParticipants(d,eligible);
            }
            CoopLog.info(CoopBattleBridge.class,"Coop expired seat round="+t.battleId()+" owner="+player+
                    " unused="+unused+" committed="+t.committedParticipantPlayerIds().size()+" effective="+eligible.size());
        }
    }

    private static Map<String,String> pursuitWallet() {
        try {
            var sector=Global.getSector();
            var cargo=sector.getPlayerFleet().getCargo();
            float credits=cargo.getCredits().get(),supplies=cargo.getSupplies();
            int story=sector.getPlayerStats().getStoryPoints();
            if (!Float.isFinite(credits) || !Float.isFinite(supplies) || story<0) return null;
            return Map.of("credits",Float.toHexString(credits),"supplies",Float.toHexString(supplies),
                    "storyPoints",Integer.toString(story));
        } catch(RuntimeException | LinkageError missing) { return null; }
    }
    private boolean paidRound(InteractionDialogAPI dialog) {
        return service.role()==CoopConnectionRole.HOST && sharedBattleTransition!=null
                && sharedBattleTransition.returnedVictory() && followsKnownEncounter(dialog);
    }
    private boolean forceReceipt(InteractionDialogAPI dialog) {
        var tx=hostedTransfer;
        return tx!=null && session.sessionId().equals(tx.session) && tx.owner.equals(session.localPlayerId())
                && dialog!=null && dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet
                && tx.target.equals(preEngageFleetId(fleet))
                && CoopPursuitOrders.confirmedForce(CoopPursuitOrders.read(CoopPursuitOrders.data(),tx.target,tx.parent));
    }
    private java.util.function.Function<Map<String,String>,coop.save.CoopGuestFleetImage.ForceImage> forceCapture;
    private final CoopSoloPursuit soloReturns=new CoopSoloPursuit();
    private CoopGuestForce.Scope soloOrigin;
    private BattleAPI soloBattle;
    private InteractionDialogAPI soloDialog;
    private CoopGuestForce soloCharge;
    private String soloChild="",soloMember="",soloReadyLease="";
    private boolean soloWaiting,soloDispatched,soloVictory;
    private long soloRetryAt,soloUntil,soloProbeAt;
    private void clearSoloChoice(){
        soloOrigin=null;soloBattle=null;soloDialog=null;soloCharge=null;
        soloMember=soloChild=soloReadyLease="";soloWaiting=soloDispatched=soloVictory=false;soloProbeAt=soloUntil=0;
    }
    private boolean originalSolo(InteractionDialogAPI dialog){
        if(soloOrigin==null || !soloVictory || dialog==null || soloBattle==null || dialogBattle(dialog)!=soloBattle
                || soloBattle.isDone() || !soloBattle.isPlayerInvolved() || !liveGuestEngageLink()
                || !soloOrigin.session().equals(session.sessionId()) || !soloOrigin.owner().equals(session.localPlayerId())
                || !soloOrigin.permit().equals(soloRewardPermits.get(soloBattle))
                || !rewardService().ownsRewardPermit(soloOrigin.permit()) || clock.getAsLong()>=soloUntil
                || !soloOrigin.target().equals(guestFleetInteractionTarget(dialog))
                || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI target)||!liveMobilePursuitFleet(target)
                || soloBattle.getNonPlayerSide()==null || soloBattle.getNonPlayerSide().size()!=1
                || !soloBattle.getNonPlayerSide().contains(target) || hasNativeAllies(soloBattle))return false;
        return !localBattleActive && !sharedTransitionActive();
    }
    private void recordSoloShip(CombatEngineAPI engine) {
        if(soloOrigin==null || !soloOrigin.round().equals(localBattleId) || !soloMember.isEmpty() || soloBattle==null)return;
        var player=Global.getSector().getPlayerFleet();
        for(var ship:engine.getShips()) {
            if(ship==null||ship.getOwner()!=0||ship.isFighter()||ship.isDrone()||ship.isStationModule()||ship.isShuttlePod()
                    ||ship.getParentStation()!=null)continue;
            var member=ship.getFleetMember();
            if(member!=null && member.getId()!=null && !member.getId().isBlank()
                    && member.getId().equals(ship.getFleetMemberId()) && soloBattle.getSourceFleet(member)==player){
                soloMember=member.getId();return;
            }
        }
    }
    private coop.save.CoopGuestFleetImage.ForceImage soloFrame(Map<String,String> tag) {
        var fields=new TreeMap<>(tag);
        fields.put("forceChild",soloChild);
        return forceCapture.apply(fields);
    }
    private CoopFleetInteractionDialogWrapper.DeferredEngageState soloGate(InteractionDialogAPI dialog) {
        if (clock.getAsLong()>=soloUntil || soloDispatched || dialogBattle(dialog)!=soloBattle) {
            soloWaiting=false;
            queueBanner("联机：已保留原追击扣点记录，未核实换轮，请勿再次支付。");
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        if(originalSolo(dialog) && !soloCharge.confirmed().isEmpty()) {
            if(!soloReadyLease.isEmpty() && soloReadyLease.equals(session.peerSessionId()))
                return CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
            if(clock.getAsLong()>=soloRetryAt) {
                soloRetryAt=clock.getAsLong()+2000;
                var tag=new TreeMap<>(soloOrigin.tag(soloCharge.confirmed(),true));
                tag.put("forceStage","RETRY");soloFrame(tag);
            }
        }
        return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
    }
    private void acceptSoloFrame(String sender,String lease,CoopMessages.Message msg,coop.save.CoopGuestSnapshot snapshot){
        var p=CoopMessages.payload(msg);
        var parent=p.requiredString("forceRound");
        var origin=soloReturns.origin(parent);
        String stage=p.requiredString("forceStage"),order=p.requiredString("forceId");
        String trace="Coop solo payment id="+order+" stage="+stage+" seq="+msg.seq()+" ";
        if(origin==null){CoopLog.info(getClass(),trace+"rejected=parent");return;}
        String target=origin.target(),permit=origin.permit();
        var fleet=lookUpBattleFleet(Global.getSector(),target).fleet();
        String reason=!sender.equals(origin.owner())?"actor":
                !origin.binding().equals(p.requiredString("forceBind"))?"binding":
                !liveMobilePursuitFleet(fleet)?"fleet":!fleet.isAlive()||fleet.isDespawning()?"departed":
                holdsDiktatHandoverTarget(target)?"handover":
                delegated!=null&&!delegated.otherEncounterOwner(target,sender).isEmpty()?"competition":
                encounterTargetHolds.heldByAnother(soloStockHold(permit,target),target)
                    &&encounterTargetHolds.heldByAnother("solo-stock:"+permit,target)?"locked":
                !rewardService().verifiedBattlePermit(permit,"",target,sender,Set.of(sender),true)?"permit":"";
        if(!reason.isEmpty()){CoopLog.info(getClass(),trace+"rejected="+reason);return;}
        if("BEFORE".equals(stage)){CoopLog.info(getClass(),trace+"rejected=missing-preparation");return;}
        var reply=soloReturns.frame(CoopPursuitOrders.data(),sender,lease,msg.sessionId(),parent,p.requiredString("forceBind"),
                p.requiredString("forceId"),p.requiredString("forceStage"),p.requiredString("forceChild"),
                coop.save.CoopGuestFleetImage.forceImage(snapshot),msg.seq(),clock.getAsLong(),true);
        if(reply!=null) {
            service.sendToPeerIfConnected(sender,new CoopMessages.Message(reply.type(),reply.sessionId(),service.nextSeq(),
                    reply.sentAtMillis(),reply.payloadJson()));service.flushOutbound();
            CoopLog.info(getClass(),trace+("PREPARE".equals(stage)?"prepared":"solo paid handoff authorized")
                    +" parent="+parent+" target="+target);
        }else CoopLog.info(getClass(),trace+"rejected=round-or-receipt");
    }

    private CoopGuestForce guestForce;
    private InteractionDialogAPI forceScene;
    public void setForceCapture(java.util.function.Function<Map<String,String>,coop.save.CoopGuestFleetImage.ForceImage> capture) {
        forceCapture=Objects.requireNonNull(capture);
    }
    public void observeGuestForce(String sender,String lease,CoopMessages.Message message,coop.save.CoopGuestSnapshot snapshot) {
        if (service.role()!=CoopConnectionRole.HOST || !snapshot.getPlayerId().equals(sender)
                || !session.sessionId().equals(snapshot.getSessionId())) return;
        var p=CoopMessages.payload(message);
        if(p.raw().containsKey("forceChild")) {acceptSoloFrame(sender,lease,message,snapshot);return;}
        if(delegated==null)return;
        delegated.observeForce(sender,lease,p.requiredString("forceRound"),p.requiredString("forceBind"),p.requiredString("forceId"),
                p.requiredString("forceStage"),coop.save.CoopGuestFleetImage.forceImage(snapshot),message.seq());
    }
    private String lastForceDecision="";
    private boolean originalGuestForce(InteractionDialogAPI dialog,CoopGuestForce.Scope scope) {
        String reason=forceEligibility(dialog,scope);
        String key=scope.round()+"/"+reason;
        if(!key.equals(lastForceDecision)){
            lastForceDecision=key;
            CoopLog.info(getClass(),"Coop delegated force round="+scope.round()+" gate="+reason);
        }
        return "READY".equals(reason);
    }
    private String forceEligibility(InteractionDialogAPI dialog,CoopGuestForce.Scope scope){
        if(!liveGuestEngageLink() || forceCapture==null)return "LINK_OR_RETURN";
        if(delegated==null || !delegated.authority() || !delegated.localReady() || delegated.pursuitPending()
                || guestPursuit.expired() || !scope.lease().equals(session.peerSessionId())
                || !scope.equals(CoopGuestForce.scope(session.sessionId(),delegated.binding())))return "LEASE_OR_OWNER";
        var battle=dialogBattle(dialog);
        if(!guestPursuit.matchesEncounter(dialog,battle) || !ownsSharedCampaignBattle(battle))return "ENCOUNTER";
        if(!nativeSharedReturnScene(dialog).equals(scope.round()) || !sharedBattleTransition.returnedVictory()
                || pendingNativeSeal!=null && pendingNativeSeal.dialog()==dialog)return "AWAIT_RETURN";
        if(!(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet) || !liveMobilePursuitFleet(fleet)
                || fleet.isStationMode() || !scope.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(fleet)))return "TARGET";
        if(battle==null||battle.getNonPlayerSide()==null||battle.getNonPlayerSide().size()!=1
                || !battle.getNonPlayerSide().contains(fleet))return "HOSTILE_SIDE";
        return hasNativeAllies(battle)?"NATIVE_ALLIES":"READY";
    }
    private boolean paidGuest(InteractionDialogAPI dialog) {
        return guestForce!=null && dialog==forceScene && !guestForce.confirmed().isEmpty()
                && originalGuestForce(dialog,guestForce.scope);
    }
    public coop.compat.CoopStoryConfirmation.Observer observeForceChoice(InteractionDialogAPI dialog) {
        if(service.role()==CoopConnectionRole.GUEST && soloOrigin!=null && dialogBattle(dialog)==soloBattle) {
            // The native dialog can be rebuilt inside backFromEngagement, one frame before BATTLE_END.
            if(localBattleActive && soloUntil==0)return null;
            if(soloCharge==null) {
                soloDialog=dialog;
                soloChild=CoopBattleIdentity.createId(session.sessionId(),session.localPlayerId(),service.nextSeq());
                soloCharge=new CoopGuestForce(CoopPursuitOrders.data(),soloOrigin,
                        ()->forceCapture!=null&&soloDialog==dialog&&originalSolo(dialog)
                                &&soloOrigin.lease().equals(session.peerSessionId())&&clock.getAsLong()+2500<soloUntil,this::soloFrame);
                soloCharge.requirePreparation();
            }
            if(!soloCharge.prepared() && soloCharge.allowed() && clock.getAsLong()>=soloProbeAt){
                soloProbeAt=clock.getAsLong()+2000;
                try {soloCharge.prepare();}
                catch(RuntimeException | LinkageError unavailable){CoopLog.warn(getClass(),"Coop pursuit preparation unavailable",unavailable);}
            }
            return soloCharge;
        }
        if (service.role()==CoopConnectionRole.GUEST && guestPursuit.hasReturn()
                && guestPursuit.matchesEncounter(dialog,dialogBattle(dialog))) {
            if (delegated!=null && delegated.authority() && forceCapture!=null) {
                var scope=CoopGuestForce.scope(session.sessionId(),delegated.binding());
                if (guestForce!=null && forceScene==dialog && !guestForce.confirmed().isEmpty()
                        && guestForce.scope.round().equals(delegated.parentBattle())) return guestForce;
                if (guestForce==null || !scope.equals(guestForce.scope) || forceScene!=dialog) {
                    forceScene=dialog;
                    guestForce=new CoopGuestForce(CoopPursuitOrders.data(),scope,()->originalGuestForce(dialog,scope),forceCapture);
                }
                return guestForce;
            }
            return new coop.compat.CoopStoryConfirmation.Observer() {
                public boolean allowed(){return false;}
                public String before(){return "";}
                public void after(String operation){}
            };
        }
        if (!paidRound(dialog)) return null;
        var source=sharedBattleTransition;
        var expected=dialog.getInteractionTarget();
        return new coop.compat.CoopStoryConfirmation.Observer() {
            private CoopHostedTransfer order;
            public boolean allowed() {
                return source==sharedBattleTransition && paidRound(dialog) && hostedTransfer==null
                        && service.isConnected() && source.sessionId().equals(session.sessionId())
                        && source.phase()==CoopBattleTransition.Phase.CLOSED && !localBattleActive
                        && expected==dialog.getInteractionTarget() && expected instanceof CampaignFleetAPI fleet
                        && !fleet.isStationMode() && !ownsHostPatrol(dialog,fleet)
                        && session.localPlayerId().equals(encounterInitiatorOrLocal(encounterInitiator(dialog)))
                        && !previousPursuitGuests(dialog).isEmpty()
                        && !CoopPursuitOrders.chosen(CoopPursuitOrders.data(),source.battleId());
            }
            public String before() {
                if (!allowed()) return "";
                var wallet=pursuitWallet();
                if (wallet==null || Integer.parseInt(wallet.get("storyPoints"))<1) return "";
                String child=CoopBattleIdentity.createId(source.sessionId(),session.localPlayerId(),service.nextSeq());
                long now=clock.getAsLong();
                order=new CoopHostedTransfer(session,source,child,preEngageFleetId((CampaignFleetAPI)expected),
                        session.localPlayerId(),previousPursuitGuests(dialog),"RC8_FORCE|"+source.transitionId(),
                        now,CoopHostPursuitWindow.configured());
                String op=CoopPursuitOrders.beforeForce(CoopPursuitOrders.data(),order,order.owner,now,wallet);
                if (op.isBlank()) return "";
                hostedTransfer=order;
                if(rewards!=null) order.stageParent(rewards,dialogBattle(dialog));
                CoopLog.info(CoopBattleBridge.class,"Coop force registered parent="+order.parent+" target="+order.target
                        +" child="+order.child+" beforeSP="+wallet.get("storyPoints"));
                return op;
            }
            public void after(String operation) {
                if (order==null || order!=hostedTransfer || !order.session.equals(session.sessionId())) return;
                var after=pursuitWallet();
                boolean charged=CoopPursuitOrders.afterForce(CoopPursuitOrders.data(),order,order.owner,operation,after);
                CoopLog.info(CoopBattleBridge.class,"Coop force native receipt child="+order.child+" committed="+charged
                        +" afterSP="+(after==null?"missing":after.get("storyPoints")));
            }
        };
    }
    public boolean dispatchForce(InteractionDialogAPI dialog,Runnable original) {
        if(soloCharge!=null && soloDialog==dialog) {
            if(!soloWaiting || soloGate(dialog)!=CoopFleetInteractionDialogWrapper.DeferredEngageState.READY)return false;
            soloWaiting=false;
            soloDispatched=soloCharge.dispatch(soloChild,pursuitWallet(),CoopBattleBridge::pursuitWallet,original);
            return soloDispatched;
        }
        if(service.role()==CoopConnectionRole.GUEST && soloOrigin!=null && dialogBattle(dialog)==soloBattle)return false;
        if (service.role()==CoopConnectionRole.GUEST && guestForce!=null && dialog==forceScene) {
            var charge=guestForce;
            if (delegated==null || !delegated.authority() || !delegated.inheritedScene()
                    || !charge.scope.round().equals(delegated.parentBattle())
                    || !charge.scope.session().equals(session.sessionId()) || !charge.scope.lease().equals(session.peerSessionId())
                    || !charge.scope.target().equals(delegated.binding().target()) || sharedBattleTransition==null
                    || !sharedBattleTransition.battleId().equals(delegated.binding().battleId())
                    || sharedBattleTransition.phase()!=CoopBattleTransition.Phase.STARTING
                    && sharedBattleTransition.phase()!=CoopBattleTransition.Phase.SCENE_READY) return false;
            var operation=charge.confirmed();
            if (!charge.dispatch(delegated.binding().battleId(),pursuitWallet(),CoopBattleBridge::pursuitWallet,original)) return false;
            delegated.notifyForceDispatch(operation);
            return true;
        }
        if (service.role()==CoopConnectionRole.GUEST && guestPursuit.hasReturn()) return false;
        if (hostedTransfer==null) {
            if (paidRound(dialog)) return false;
            original.run();return true;
        }
        var scene=sharedBattleTransition;
        var tx=hostedTransfer;
        if (scene==null || !tx.child.equals(scene.battleId()) || scene.phase()!=CoopBattleTransition.Phase.STARTING
                || !forceReceipt(dialog)) return false;
        return CoopPursuitOrders.dispatch(CoopPursuitOrders.data(),tx,session.localPlayerId(),clock.getAsLong(),
                CoopBattleBridge::pursuitWallet,original);
    }
    public boolean dispatchPursuit(InteractionDialogAPI dialog,Runnable original) {
        if (service.role()!=CoopConnectionRole.HOST || hostedTransfer==null) {
            original.run();
            return true;
        }
        var tx=hostedTransfer;
        var scene=sharedBattleTransition;
        if (scene==null || forceReceipt(dialog) || !tx.child.equals(scene.battleId()) || !tx.session.equals(session.sessionId())
                || scene.phase()!=CoopBattleTransition.Phase.STARTING || dialog==null
                || !coop.compat.CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(),
                    com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE)
                || !(hostEngageTarget(dialog,true) instanceof CampaignFleetAPI fleet)
                || !tx.target.equals(preEngageFleetId(fleet))) {
            tx.cancel(tx.session,tx.child,"NATIVE_OPTION_CHANGED");
            return false;
        }
        return CoopPursuitOrders.dispatch(CoopPursuitOrders.data(),tx,session.localPlayerId(),clock.getAsLong(),
                CoopBattleBridge::pursuitWallet,original);
    }
    public void verifyHostedSave(Map<String,Object> data, long now) {
        if (service.role()!=CoopConnectionRole.HOST || session.sessionId()==null) return;
        CoopPursuitOrders.reconcileExpiredHost(data,session.sessionId(),now,hostedTransfer==null ? null : hostedTransfer.child);
        if (delegated != null) delegated.retryCancelledEntriesForSave(now);
    }

    private boolean checkHostedTransfer(long now) {
        var pending=hostedTransfer;
        if (pending==null) return true;
        var status=pending.status(session,service::isPeerConnected,now);
        if (status==CoopHostedTransfer.Status.READY && pending.withdrawExpired(sharedBattleTransition,now)) {
            if (sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACCEPTED)
                releaseAcceptedParticipants(session.localPlayerId());
            else if (sharedBattleTransition.phase()==CoopBattleTransition.Phase.SCENE_READY)
                tryCommitHostSharedTransitionWhenReady("remaining pursuit scenes ready");
        }
        if (status==CoopHostedTransfer.Status.EXPIRED) {
            if (sharedBattleTransition!=null && pending.child.equals(sharedBattleTransition.battleId()))
                abortSharedTransition("pursuit preparation expired");
            pending.cancel(session.sessionId(),pending.child,"PREPARATION_EXPIRED");
            hostedTransfer=null;
            queueBanner("追击准备已结束。原目标待核，首轮战果保留。请保留最后有效存档。");
        }
        return status==CoopHostedTransfer.Status.READY;
    }
    private Function<CampaignFleetAPI, CoopNpcFleetSnapshot> captureBattleEntryFleet;
    private BiPredicate<CoopNpcFleetSetSnapshot, Long> applyBattleEntryFleets;
    private LongSupplier battleEntrySampleClock;
    private CoopBattleEntryPreparation battleEntryPreparation;
    private String inheritedPursuitEntry="";
    private final Map<BattleAPI,String> encounterInitiators=new IdentityHashMap<>();
    private final Map<InteractionDialogAPI,String> encounterDialogInitiators=new IdentityHashMap<>();
    private final CoopReturnedGuestPursuit guestPursuit = new CoopReturnedGuestPursuit();
    private InteractionDialogAPI witnessedNativeReturnDialog;private String witnessedNativeReturnScene="";
    private final Map<InteractionDialogAPI,Set<String>> encounterDialogPlayers=new IdentityHashMap<>();
    // Reward eligibility is sealed separately from pre-battle invitation/menu ownership.
    private final Map<InteractionDialogAPI,Set<String>> encounterRewardPlayers=new IdentityHashMap<>();
    private final CoopStationCampaignState stationState=new CoopStationCampaignState();
    private static final class GuestStationRound {
        final String round;
        final InteractionDialogAPI dialog;
        final BattleAPI battle;
        final CoopStationAuthorityState.Anchor station;
        final CoopStationAuthorityState.State baseline;
        EngagementResultAPI returning;
        CoopStationAuthorityState.State after;

        GuestStationRound(String round, InteractionDialogAPI dialog, BattleAPI battle,
                          CoopStationAuthorityState.Anchor station, CoopStationAuthorityState.State baseline) {
            this.round = round;
            this.dialog = dialog;
            this.battle = battle;
            this.station = station;
            this.baseline = baseline;
        }
    }
    private GuestStationRound guestStationRound;

    private final Map<String,CoopMessages.Message> pendingStationStates=new LinkedHashMap<>();
    private final Set<String> stationMarkets=new LinkedHashSet<>();
    private final Map<String,String> stationSent=new LinkedHashMap<>();
    private long nextStationStateAt,lastStationRefresh;
    private String encounterInitiator(InteractionDialogAPI dialog){
        String owner=encounterDialogInitiators.get(dialog);
        if(owner!=null)return owner;
        var battle=dialogBattle(dialog);owner=encounterInitiators.get(battle);
        if(owner!=null)return owner;
        return ownsSharedCampaignBattle(battle)?sharedEncounterInitiator:"";
    }
    private void rememberReturnedEncounter(InteractionDialogAPI dialog) {
        var round = committedRound();
        if(dialog==null || encounterDialogInitiators.containsKey(dialog)
                || !isBattleAuthority() || round == null || !round.phase().hasReturnMenu()
                || sharedEncounterInitiator.isBlank() || sharedCampaignBattles.isEmpty())return;
        var plugin=dialog.getPlugin();
        var nativePlugin=plugin instanceof CoopFleetInteractionDialogWrapper w?w.nativeDelegate():plugin instanceof coop.compat.CoopStationMarketDialog station&&station.continuationGate()!=null?station.continuationGate().nativeDelegate():plugin;
        if(!(nativePlugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl))return;
        BattleAPI battle=dialogBattle(dialog);
        if(battle==null)return;
        boolean same=ownsSharedCampaignBattle(battle);
        if(!same&&(dialog!=witnessedNativeReturnDialog||!round.id().equals(witnessedNativeReturnScene)))return;
        if(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
            same|=sharedTransitionNpcFleetIds.contains(preEngageFleetId(target));
        var enemies=battle.getNonPlayerSide();
        if(!same && enemies!=null)for(var enemy:enemies)if(enemy!=null && sharedTransitionNpcFleetIds.contains(preEngageFleetId(enemy))){same=true;break;}
        if(!same)return;
        var players = round.rewardPlayers();
        rememberEncounterDialog(dialog,sharedEncounterInitiator,players);encounterInitiators.put(battle,sharedEncounterInitiator);
        rememberRewardParticipants(dialog,players);
        if(!ownsSharedCampaignBattle(battle)){if(sharedCampaignBattles.size()>=64)sharedCampaignBattles.removeFirst();sharedCampaignBattles.addLast(battle);}
        CoopLog.info(CoopBattleBridge.class,"Coop rebound returned encounter menu initiator="+sharedEncounterInitiator+" participants="+players.size());
    }
    private void rememberEncounterDialog(InteractionDialogAPI dialog,String owner,Set<String> players){
        if(dialog==null||owner==null||owner.isBlank())return;
        if(encounterDialogInitiators.size()>=64&&!encounterDialogInitiators.containsKey(dialog)){encounterDialogInitiators.clear();encounterDialogPlayers.clear();encounterRewardPlayers.clear();}
        encounterDialogInitiators.put(dialog,owner);encounterDialogPlayers.put(dialog,Set.copyOf(players));
    }
    private void rememberRewardParticipants(InteractionDialogAPI dialog,Set<String> players){
        if(dialog==null||players.isEmpty())return;
        if(encounterRewardPlayers.size()>=64&&!encounterRewardPlayers.containsKey(dialog))encounterRewardPlayers.clear();
        var roster=Set.copyOf(players);encounterRewardPlayers.put(dialog,roster);
        var battle=dialogBattle(dialog);if(battle!=null){
            if(rewardParticipants.size()>=64&&!rewardParticipants.containsKey(battle))rewardParticipants.clear();
            rewardParticipants.put(battle,roster);
        }
    }
    private void tickStationState(SectorAPI sector,long now){
        if(service.role()==CoopConnectionRole.GUEST&&!localBattleActive){
            if(now<nextStationStateAt)return;nextStationStateAt=now+500;
            for(var iterator=pendingStationStates.entrySet().iterator();iterator.hasNext();){var entry=iterator.next();var m=entry.getValue();
                if (stationReturnOwnsGuestDisplay(entry.getKey())) continue;
                try{if(stationState.alreadyApplied(entry.getKey(),m.seq())||stationState.apply(sector,m.payloadJson(),m.seq()))iterator.remove();}
                catch(RuntimeException|LinkageError ex){iterator.remove();CoopLog.warn(CoopBattleBridge.class,"Coop station state application rejected",ex);}}
            return;
        }
        if(service.role()!=CoopConnectionRole.HOST||!isSessionActive()||!service.isConnected()||localBattleActive||now<nextStationStateAt)return;
        nextStationStateAt=now+2000;
        if(sharedBattleTransition!=null)for(String id:sharedTransitionNpcFleetIds)if(id.startsWith(CoopStationFleetIdentity.PREFIX)&&stationMarkets.size()<32)stationMarkets.add(id.substring(CoopStationFleetIdentity.PREFIX.length()));
        boolean refresh=now-lastStationRefresh>=10000;
        for(String market:stationMarkets)try{
            String state=CoopStationCampaignState.capture(sector,market);if(state==null||!refresh&&state.equals(stationSent.get(market)))continue;
            var msg=new CoopMessages.Message(CoopMessages.Type.STATION_STATE,session.sessionId(),service.nextSeq(),now,state);
            boolean all=true;for(String player:battleGuestIds())all&=service.sendToPeerIfConnected(player,msg);
            if(all)stationSent.put(market,state);
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop station campaign state deferred market="+market,ex);}
        if(refresh)lastStationRefresh=now;
    }
    private boolean stationReturnOwnsGuestDisplay(String market) {
        var round = guestStationRound;
        return round != null && market.equals(round.station.market().getId())
                && (localBattleActive || pendingResult != null && pendingResult.battleId().equals(round.round)
                || sharedBattleTransition != null && sharedBattleTransition.battleId().equals(round.round)
                && sharedBattleTransition.phase() != CoopBattleTransition.Phase.CLOSED
                && sharedBattleTransition.phase() != CoopBattleTransition.Phase.ABORTED);
    }

    private CoopEncounterContinuation continuation(){
        if(continuation==null){
            continuation=new CoopEncounterContinuation(service,session,id->pendingEncounterInitiator=id,d->ownsSharedCampaignBattle(dialogBattle(d)));
            continuation.hostClock(clock,CoopHostPursuitWindow.configured());
            continuation.settlementRound(this::confirmedContinuationSettlement);
        }
        return continuation;
    }
    private String confirmedContinuationSettlement(InteractionDialogAPI dialog){
        var committed = committedRound();
        if (committed == null || committed.phase() != CoopBattleTransition.Phase.CLOSED || !returnedNativeMenu(dialog)) return "";
        var sector=Global.getSector();
        var round=coop.career.CoopEncounterRounds.get(sector.getPersistentData(),committed.id());
        return round!=null&&round.authority().equals(committed.authority())&&round.initiator().equals(encounterInitiator(dialog))
                &&round.players().contains(round.initiator())?round.id():"";
    }
    private static boolean manualPursuit(Object option){return option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE;}
    private boolean followsKnownEncounter(InteractionDialogAPI dialog) {
        var battle=dialogBattle(dialog);String owner=battle==null?null:encounterInitiators.get(battle);
        if(owner==null||owner.isBlank()||!owner.equals(encounterInitiator(dialog)))return false;
        if(dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.impl.campaign.FleetEncounterContext context
                &&context.getLastEngagementOutcome()!=null)return true;
        // Some station and wrapper returns expose only FleetEncounterContextPlugin. Require
        // the recorded native return dialog and the exact closed battle before inheriting its roster.
        if(sharedBattleTransition!=null && sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED
                && dialog==witnessedNativeReturnDialog && sharedBattleTransition.battleId().equals(witnessedNativeReturnScene)
                && owner.equals(sharedEncounterInitiator))return true;
        // A refusal can release an unstarted native pursuit page in this exact encounter.
        return sharedBattleTransition!=null&&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ABORTED
                &&CoopBattleEntryState.explicitInvitationDecline(sharedBattleTransition.abortReason())
                &&dialog==battleEntryState.offer().dialog()&&sharedBattleTransition.battleId().equals(battleEntryState.offer().battle())
                &&sharedBattleTransition.battleId().equals(hostSoloDeclinedBattleId)
                &&hostSoloAdmission!=null&&hostSoloAdmission.dialog()==dialog
                &&hostSoloAdmission.session().equals(session.sessionId())
                &&(hostSoloAdmission.nativeBattle()==null||hostSoloAdmission.nativeBattle()==battle)
                &&CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                &&hostSoloAdmission.targets().contains(preEngageFleetId(target));
    }
    private void clearHostSoloAdmission(){hostSoloAdmission=null;hostSoloDeclinedBattleId="";}
    private void allowHostSoloEncounter(String logicalBattle,InteractionDialogAPI dialog,java.util.Collection<String> targets) {
        if(dialog==null&&(!logicalBattle.equals(localBattleId)||Collections.disjoint(targets,localBattleNpcFleetIds))){
            clearHostSoloAdmission();return;
        }
        var sector=Global.getSector();var player=sector==null?null:sector.getPlayerFleet();
        var battle=dialogBattle(dialog);
        if(battle==null&&dialog==null&&player!=null)battle=coop.compat.CoopEncounterBattleIdentity.original(player.getBattle());
        if(dialog==null&&sector!=null&&sector.getCampaignUI()!=null){
            var current=sector.getCampaignUI().getCurrentInteractionDialog();
            if(battle!=null&&dialogBattle(current)==battle)dialog=current;
        }
        hostSoloDeclinedBattleId=logicalBattle;
        hostSoloAdmission=new HostSoloAdmission(session.sessionId(),logicalBattle,dialog,battle,new LinkedHashSet<>(targets));
        boolean enteredSoloScene=localBattleActive&&logicalBattle.equals(localBattleId);
        sealHostSoloEncounter(dialog,battle,enteredSoloScene);
        if(enteredSoloScene)bindHostSoloRecoveryRound(battle);
    }
    private void bindHostSoloRecoveryRound(BattleAPI battle) {
        // Native recovery retains completed rounds across pursuit on the same Battle.
        // Switch only an existing binding, after actual entry has assigned the new scene id;
        // the old rounds and their already earned pools remain available to their owners.
        if(battle==null||rewards==null||!rewards.hasRecoveryBinding(battle))return;
        rewards.bindRecoveryEncounter(battle,localBattleId,Set.of(session.localPlayerId()),"",true);
        recoveryBattle=battle;recoveryRound=localBattleId;
    }
    private void sealHostSoloEncounter(InteractionDialogAPI dialog,BattleAPI battle,boolean enteredSoloScene) {
        if(battle!=null){
            String owner=encounterInitiator(dialog);if(owner.isBlank())owner=session.localPlayerId();
            if(encounterInitiators.size()>=64&&!encounterInitiators.containsKey(battle))encounterInitiators.clear();
            encounterInitiators.put(battle,owner);
            if(rewardParticipants.size()>=64&&!rewardParticipants.containsKey(battle))rewardParticipants.clear();
            // A pending pursuit must not rewrite the previous round's sealed rewards.
            var players=enteredSoloScene?Set.of(session.localPlayerId()):rewardParticipants.getOrDefault(battle,
                    encounterRewardPlayers.getOrDefault(dialog,Set.of(session.localPlayerId())));
            rewardParticipants.put(battle,players);
            if(dialogBattle(dialog)==battle){rememberEncounterDialog(dialog,owner,players);rememberRewardParticipants(dialog,players);}
        }
    }
    private boolean consumeHostSoloAdmission(List<String> npcFleetIds) {
        var admission=hostSoloAdmission;var sector=Global.getSector();var player=sector==null?null:sector.getPlayerFleet();
        var actual=player==null?null:coop.compat.CoopEncounterBattleIdentity.original(player.getBattle());
        var expected=admission==null?null:admission.nativeBattle()!=null?admission.nativeBattle():dialogBattle(admission.dialog());
        boolean matches=admission!=null&&admission.session().equals(session.sessionId())
                &&admission.logicalBattle().equals(hostSoloDeclinedBattleId)&&actual!=null&&actual==expected
                &&npcFleetIds!=null&&npcFleetIds.stream().anyMatch(admission.targets()::contains);
        if(matches)sealHostSoloEncounter(admission.dialog(),actual,true);
        clearHostSoloAdmission();return matches;
    }
    private BattleAPI dialogBattle(InteractionDialogAPI dialog){return dialog!=null&&dialog.getPlugin()!=null&&dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c?coop.compat.CoopEncounterBattleIdentity.original(c.getBattle()):null;}
    private Set<String> previousPursuitGuests(InteractionDialogAPI dialog){
        var players=new LinkedHashSet<>(rewardParticipants.getOrDefault(dialogBattle(dialog),encounterDialogPlayers.getOrDefault(dialog,Set.of())));
        if(rewards!=null && rewards.hasRecoveryBinding(dialogBattle(dialog)))
            players.retainAll(rewards.boundRecoveryPlayers(dialogBattle(dialog)));
        if(sharedBattleTransition!=null && sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED
                && encounterInitiator(dialog).equals(sharedEncounterInitiator)) {
            var accepted=new LinkedHashSet<>(sharedBattleTransition.participantPlayerIds());
            // RETURN_COMMIT can finish on B while A is reconnecting. Only A's validated
            // option on this exact parent (or its already bound transfer) can reclaim A.
            // Keep the reward/deployment intersection and never reopen the parent roster.
            String owner=sharedEncounterInitiator, parent=sharedBattleTransition.battleId();
            if(sharedBattleTransition.returnedVictory() && sharedBattleTransition.leftDuringReturn(owner)
                    && sharedBattleTransition.authorityPlayerId().equals(session.localPlayerId())
                    && (continuation!=null && continuation.authenticatedPursuit(dialog,parent,owner)
                        || hostedTransfer!=null && hostedTransfer.session.equals(session.sessionId())
                            && hostedTransfer.parent.equals(parent) && hostedTransfer.owner.equals(owner))) {
                accepted.add(owner);
            }
            accepted.add(sharedBattleTransition.authorityPlayerId());players.retainAll(accepted);
        }
        players.remove(session.localPlayerId());
        return players;
    }

    private Set<String> pursuitGuests(InteractionDialogAPI dialog) {
        var players = previousPursuitGuests(dialog);
        players.retainAll(battleGuestIds());
        return players;
    }

    private boolean isClosedHostPursuit(InteractionDialogAPI dialog) {
        return sharedBattleTransition != null && sharedBattleTransition.phase() == CoopBattleTransition.Phase.CLOSED
                && sharedBattleTransition.returnedVictory() && !nativeSharedReturnScene(dialog).isEmpty()
                && followsKnownEncounter(dialog);
    }

    private boolean waitingForPursuitGuests(InteractionDialogAPI dialog) {
        if (!isClosedHostPursuit(dialog)) return false;
        for (String player : previousPursuitGuests(dialog)) {
            var peer = session.peerRegistry().find(player).orElse(null);
            if (peer != null && peer.status() != coop.session.CoopPeerSessionRegistry.Status.DISCONNECTED
                    && readyFleetCommandPeer(player) == null) return true;
        }
        return false;
    }
    public boolean selectInitiatorEngage(InteractionDialogAPI dialog,Object option) {
        if (guestPursuit.expired() && guestPursuit.blocks(dialog, dialogBattle(dialog), option)) return true;
        return continuation != null && continuation.selectInitial(dialog, option);
    }
    private String remoteNativeMenuOwner(InteractionDialogAPI dialog){
        if(service.role()!=CoopConnectionRole.HOST||!isSessionActive()||dialog==null)return "";
        String owner=encounterInitiator(dialog);
        var players=encounterDialogPlayers.getOrDefault(dialog,Set.of());
        boolean known=!owner.isBlank()&&(players.contains(session.localPlayerId())&&players.contains(owner)||ownsSharedCampaignBattle(dialogBattle(dialog)));
        boolean acceptedCandidate=dialog==acceptedHostEntryDialog&&!acceptedHostEntryOwner.isBlank()&&!acceptedHostEntryTarget.isBlank();
        boolean pendingCandidate=!initialInitiatorTarget.isBlank()&&!pendingEncounterInitiator.isBlank();
        if(!known&&(acceptedCandidate||pendingCandidate)&&CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target){
            String id=preEngageFleetId(target);
            if(dialog==acceptedHostEntryDialog&&id.equals(acceptedHostEntryTarget)){owner=acceptedHostEntryOwner;known=true;}
            else if(!initialInitiatorTarget.isBlank()&&id.equals(initialInitiatorTarget)&&!pendingEncounterInitiator.isBlank()){owner=pendingEncounterInitiator;known=true;}
        }
        return known&&!owner.equals(session.localPlayerId())?owner:"";
    }
    private boolean returnedNativeMenu(InteractionDialogAPI dialog){
        String scene=nativeSharedReturnScene(dialog);
        return !scene.isBlank()&&(ownsSharedCampaignBattle(dialogBattle(dialog))
                ||dialog==witnessedNativeReturnDialog&&scene.equals(witnessedNativeReturnScene));
    }
    public void runNativeEncounterCall(InteractionDialogAPI dialog,boolean rewardResume,Runnable call){
        var controller=continuation();
        String owner=remoteNativeMenuOwner(dialog);
        controller.presentRemoteOwner(dialog,owner,returnedNativeMenu(dialog));
        Runnable update=()->runWithNativeZigguratReadback(dialog,owner,call);
        if(rewardResume&&controller.resumeAfterRewards(dialog,update)){refreshEncounterContinuation(dialog);return;}
        controller.nativeCall(dialog,update);
    }
    private void runWithNativeZigguratReadback(InteractionDialogAPI dialog,String owner,Runnable call) {
        var sector=Global.getSector();
        Runnable derelictReadback=null;
        try {derelictReadback=coop.campaign.CoopStockDerelictWake.bracket(dialog);}
        catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop native Derelict callback proof unavailable",ex);}
        coop.career.CoopZigguratVictory.NativeWreckProof proof=null;
        if(sector!=null&&!owner.isBlank()&&dialog!=null
                && dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet) {
            try {
                String scene=nativeSharedReturnScene(dialog);
                if(!scene.isBlank()&&returnedNativeMenu(dialog))
                    proof=coop.career.CoopZigguratVictory.bracketNativeCallback(sector,scene,fleet,owner);
            }catch(RuntimeException|LinkageError ex){
                CoopLog.warn(CoopBattleBridge.class,"Coop native Black Site callback proof unavailable",ex);
            }
        }
        try {call.run();}
        finally {
            if(derelictReadback!=null)try {derelictReadback.run();}
            catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop native Derelict readback pending",ex);}
            if(proof!=null)try {
                coop.career.CoopZigguratVictory.confirmNativeCallback(sector,proof,dialog.getInteractionTarget());
            }catch(RuntimeException|LinkageError ex){
                CoopLog.warn(CoopBattleBridge.class,"Coop native Black Site wreck readback pending",ex);
            }
            refreshEncounterContinuation(dialog);
        }
    }
    /** A failed resume closes only the old guest authority's actual post-victory pursuit menu. */
    public void expireGuestPursuit() {
        String round = guestPursuit.expire();
        if (round.isEmpty()) return;
        // A retired dialog can throw while the engine swaps back to the campaign. The round
        // remains fenced for subsequent input even if there is no usable option panel yet.
        try {
            var sector = Global.getSector();
            var ui = sector == null ? null : sector.getCampaignUI();
            var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
            if (guestPursuit.removeExpiredOptions(dialog, dialogBattle(dialog))) {
                queueBanner("联机：重连等待已结束，这场遭遇的追击已关闭。已归属的奖励可在待处理事项中查看。");
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not refresh the expired native pursuit menu", ex);
        }
        CoopLog.info(CoopBattleBridge.class, "Coop expired guest pursuit after its battle lease ended round=" + round);
    }

    private boolean refreshingEncounterContinuation;
    public void refreshEncounterContinuation(InteractionDialogAPI dialog){
        if(closed||refreshingEncounterContinuation)return;
        refreshingEncounterContinuation=true;
        try {
            refreshEncounterContinuationOnce(dialog);
        } finally {
            refreshingEncounterContinuation = false;
            if (!closed && guestPursuit.expired()) guestPursuit.removeExpiredOptions(dialog, dialogBattle(dialog));
        }
    }
    private void refreshEncounterContinuationOnce(InteractionDialogAPI dialog){
        if(dialog==null||dialog.getPlugin() instanceof coop.compat.CoopRewardUiGuard.ProtectedRewardDialog)return;
        var activePlugin=dialog.getPlugin();
        var gate=activePlugin instanceof CoopFleetInteractionDialogWrapper wrapper?wrapper:activePlugin instanceof CoopStationMarketDialog station?station.continuationGate():null;
        if(gate!=null&&!gate.ownsNativeDialog())return;
        if(continueApprovedNativeEntry(dialog, gate))return;
        rememberReturnedEncounter(dialog);
        // The native FID may be reattached before FORCE_ENGAGE is added. Check each
        // presentation against the actual winning round, including a later panel rebuild.
        if (gate!=null && gate==activePlugin && !localBattleActive && paidRound(dialog)
                && session.localPlayerId().equals(encounterInitiator(dialog))) {
            gate.observeReturnedForce(dialog);
        }
        String nativeOwner=remoteNativeMenuOwner(dialog);
        boolean returned=returnedNativeMenu(dialog);
        if(returned)rememberOfferedNativePursuit(dialog);
        continuation().presentRemoteOwner(dialog,nativeOwner,returned);
        if(returned&&finishWipedHostDefeat(dialog,nativeOwner))return;
        if(returned && !localBattleActive && !nativeOwner.isBlank() && sharedBattleTransition!=null
                && sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED
                && ("LOSS".equals(sharedBattleTransition.outcome())||"DISENGAGED".equals(sharedBattleTransition.outcome()))
                && sharedBattleTransition.committedParticipantPlayerIds().contains(nativeOwner)
                && continuation().releaseDefeat(dialog))return;
        if(gate!=null && gate.settlementOnly()) {gate.restrictToSettlement();return;}
        // Observe the actual returned native menu before stale initial-entry gates.
        // This adds the guest copy without rebuilding the host menu or its native context.
        if(continuation().offerCopy(dialog,encounterInitiator(dialog)))return;
        if(dialog!=null&&dialog==acceptedHostEntryDialog){retryAcceptedHostEntry(dialog);return;}
        if(isBattleAuthority()&&battleEntryState.initialStartRequired()&&sharedBattleTransition!=null&&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACCEPTED){awaitInitiatorStart();return;}
        if(service.role()==CoopConnectionRole.GUEST&&(!requestedGuestFleetId.isBlank()||!initiatorGuestTarget.isBlank())
                &&CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                &&(requestedGuestFleetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))||initiatorGuestTarget.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target)))){continuation().presentInitial(dialog);
            if(continuation.initialPresented(dialog))requestedGuestInviteAt=clock.getAsLong();}
        if(dialog!=null&&dialog.getPlugin()!=null&&dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c)
            continuation().offerCopy(dialog,encounterInitiator(dialog));
    }

    /** The actor's Join or Continue authorizes the current round's stock second page after START. */
    private boolean continueApprovedNativeEntry(InteractionDialogAPI dialog, CoopFleetInteractionDialogWrapper wrapper) {
        var transition = sharedBattleTransition;
        if (wrapper == null || localBattleActive || battleEntryState.initialStartRequired()
                || transition == null || !transition.phase().admittingNativeScene()
                || !transition.sessionId().equals(session.sessionId()) || !isSessionActive() || !service.isConnected()
                || !battleEntryState.approvedNativeDialog(dialog, transition, nativeEntryConnection())
                || !(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)) return false;
        String targetId = service.role() == CoopConnectionRole.HOST ? preEngageFleetId(target) : CoopBattleEngineReadings.mirrorCoopFleetId(target);
        if (!sharedTransitionNpcFleetIds.contains(targetId)) return false;
        if (!wrapper.hasRequestedNativeBattleEntry()
                && nativeEngageGateState(dialog) == CoopFleetInteractionDialogWrapper.DeferredEngageState.READY
                && continuation().continueApprovedInitial(dialog)) {
            CoopLog.info(CoopBattleBridge.class, "Coop finished the approved native encounter page battle="
                    + transition.battleId() + " player=" + session.localPlayerId());
        }
        // AUTORESOLVE_PURSUE may already be on this page. No native scene has returned yet.
        return true;
    }

    private boolean finishWipedHostDefeat(InteractionDialogAPI dialog,String initiator){
        var transition=sharedBattleTransition;
        if(service.role()!=CoopConnectionRole.HOST||transition==null||!"LOSS".equals(transition.outcome())
                ||!session.localPlayerId().equals(transition.authorityPlayerId())
                ||initiator.isBlank()||!initiator.equals(sharedEncounterInitiator)
                ||!transition.committedParticipantPlayerIds().contains(initiator)
                ||dialog!=witnessedNativeReturnDialog||!transition.battleId().equals(witnessedNativeReturnScene))return false;
        var sector=safeCurrentSector();var fleet=sector==null?null:sector.getPlayerFleet();
        if(fleet==null||fleet.isValidPlayerFleet())return false;
        return continuation().finishWipedHostDefeat(dialog,!localBattleActive&&transition.phase()==CoopBattleTransition.Phase.CLOSED);
    }
    private final Set<BattleAPI> settledGuestBattles=Collections.newSetFromMap(new IdentityHashMap<>());

    private BattleAPI sharedGuestDialogBattle(InteractionDialogAPI dialog) {
        if(!isBattleReplica() || !isSessionActive() || dialog==null)return null;
        try {
            var plugin=dialog.getPlugin();
            if(plugin==null || !(plugin.getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin context))return null;
            BattleAPI battle=coop.compat.CoopEncounterBattleIdentity.original(context.getBattle());
            return ownsSharedCampaignBattle(battle)?battle:null;
        }catch(RuntimeException|LinkageError ignored){return null;}
    }
    private String nativeSharedReturnScene(InteractionDialogAPI dialog){
        if(dialog==null||!isSessionActive()||!isBattleAuthority()||sharedBattleTransition==null
                ||!session.sessionId().equals(sharedBattleTransition.sessionId()))return "";
        if(!localBattleId.equals(sharedBattleTransition.battleId())
                && !(localBattleId.isEmpty() && !localBattleActive && dialog==witnessedNativeReturnDialog
                     && sharedBattleTransition.battleId().equals(witnessedNativeReturnScene)))return "";
        var phase=sharedBattleTransition.phase();
        if (!phase.hasReturnMenu()) return "";
        var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();
        return ui!=null&&ui.getCurrentInteractionDialog()==dialog?sharedBattleTransition.battleId():"";
    }
    private static final class CancelledDelegatedScene {
        final String session;
        final String battle;
        final String player;
        final CampaignFleetAPI fleet;
        final InteractionDialogAPI dialog;
        final Object context;
        CombatEngineAPI engine;
        BattleAPI nativeBattle;
        boolean submitted;
        boolean returned;
        boolean cleaned;
        boolean authorityExpired,linkEnded,parentSettlement;
        final CoopCancelledCombatExit nativeExit = new CoopCancelledCombatExit();
        long retryEndAt;
        String nativeLocalBattleId = "";

        CancelledDelegatedScene(String session, String battle, String player, CombatEngineAPI engine,
                                BattleAPI nativeBattle, CampaignFleetAPI fleet, InteractionDialogAPI dialog) {
            this.session = session;
            this.battle = battle;
            this.player = player;
            this.engine = engine;
            this.nativeBattle = nativeBattle;
            this.fleet = fleet;
            this.dialog = dialog;
            this.context = dialog == null || dialog.getPlugin() == null ? null : dialog.getPlugin().getContext();
        }

        boolean matches(String sessionId, String battleId) {
            return session.equals(sessionId) && battle.equals(battleId);
        }

        boolean hasNativeScene() {
            return engine != null || nativeBattle != null;
        }
    }

    private CancelledDelegatedScene cancelledDelegatedScene;
    private final Set<BattleAPI> cancelledNativeBattles = Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private boolean cancelUncommittedDelegatedScene(CoopDelegatedBattleCoordinator.Binding binding) {
        return leaveDelegatedScene(binding, CoopDelegatedExit.WITHDRAWAL);
    }

    private boolean leaveDelegatedScene(CoopDelegatedBattleCoordinator.Binding binding, CoopDelegatedExit cause) {
        String player = session.localPlayerId();
        if (!binding.replicas().contains(player)) return false;
        var prior = cancelledDelegatedScene;
        if (prior != null && prior.matches(session.sessionId(), binding.battleId())) {
            if (prior.returned) acknowledgeCancelledScene(prior);
            return true;
        }

        var round = sharedBattleTransition;
        if (round == null || !round.sessionId().equals(session.sessionId()) || !binding.battleId().equals(round.battleId())) return false;
        var phase = round.phase();
        boolean committed = round.committedParticipantPlayerIds().contains(player);
        if (!cause.allows(phase, committed)) return false;

        var scene = captureDelegatedScene(binding, player);
        if (committed && !scene.hasNativeScene()) return false;
        // An ACCEPTED replica can time out before the host's cancellation arrives.
        // With no START, no engine and no dialog there will be no native return
        // callback. Only acknowledge a witnessed campaign state for this seat.
        if (phase == CoopBattleTransition.Phase.ABORTED && !scene.hasNativeScene() && scene.dialog == null
                && !round.acceptedActions().containsKey(CoopBattleTransition.Action.START)) {
            if (cause != CoopDelegatedExit.WITHDRAWAL || prior != null && !prior.returned
                    || !round.acceptedParticipantPlayerIds().contains(player)
                    || round.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                    || !replicaBackBeforeStart(scene)) return false;
            scene.returned = true;
            cancelledDelegatedScene = scene;
            acknowledgeCancelledScene(scene);
            return true;
        }
        recordDepartingScene(scene, cause, committed);
        if (!committed) {
            applyTransitionAction(CoopBattleTransition.Action.ABORT, player, "room host withdrew uncommitted participation",
                    clock.getAsLong(), "uncommitted withdrawal");
        }
        if (scene.engine == null && (phase == CoopBattleTransition.Phase.OFFERED || phase == CoopBattleTransition.Phase.ACCEPTED)) {
            closeDelegatedInvitation(scene);
        } else {
            releaseDelegatedCombat(scene);
        }
        return true;
    }

    private boolean replicaBackBeforeStart(CancelledDelegatedScene scene) {
        if (localBattleActive || pendingEngage != null || acceptedHostEntryDialog != null
                || battleEntryPreparation != null || scene.fleet == null
                || deploymentEntrySession.equals(scene.session) && deploymentEntryBattle.equals(scene.battle)
                || Global.getSettings() == null || Global.getCurrentState() != GameState.CAMPAIGN) return false;
        var sector = Global.getSector();
        var ui = sector == null ? null : sector.getCampaignUI();
        return ui != null && sector.getPlayerFleet() == scene.fleet && scene.fleet.getBattle() == null
                && !ui.isShowingDialog() && ui.getCurrentInteractionDialog() == null;
    }

    private CancelledDelegatedScene captureDelegatedScene(CoopDelegatedBattleCoordinator.Binding binding, String player) {
        var engine = ownedDelegatedCombatEngine();
        var sector = Global.getSector();
        var fleet = sector == null ? null : sector.getPlayerFleet();
        var nativeBattle = deploymentEntrySession.equals(session.sessionId()) && deploymentEntryBattle.equals(binding.battleId())
                ? deploymentEntryNativeBattle : null;
        var ui = sector == null ? null : sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        InteractionDialogAPI originalDialog = null;
        if (dialog != null && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                && (binding.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(target)) || binding.target().equals(preEngageFleetId(target)))) {
            originalDialog = dialog;
            if (nativeBattle == null) nativeBattle = dialogBattle(dialog);
        }
        return new CancelledDelegatedScene(session.sessionId(), binding.battleId(), player, engine, nativeBattle, fleet, originalDialog);
    }

    private void recordDepartingScene(CancelledDelegatedScene scene, CoopDelegatedExit cause, boolean committed) {
        scene.authorityExpired = cause == CoopDelegatedExit.AUTHORITY_EXPIRED;
        if (scene.authorityExpired && committed && localBattleActive && localBattleSharesTransition
                && CoopBattleIdentity.belongsTo(localBattleId, scene.session, scene.player)) {
            // A replica's native battle can have a different id from the shared round.
            // Remember it now so a late callback cannot clear the next encounter.
            scene.nativeLocalBattleId = localBattleId;
        }
        cancelledDelegatedScene = scene;
        pendingNativeSeal = null;
        pendingResult = null;
        pendingOutcome = "";
    }

    private void closeDelegatedInvitation(CancelledDelegatedScene scene) {
        if (scene.nativeBattle != null) {
            if (scene.nativeBattle.isInvolved(scene.fleet)) scene.nativeBattle.leave(scene.fleet, false);
            scene.nativeBattle.finish(BattleAPI.BattleSide.NO_JOIN, false);
            cancelledNativeBattles.add(scene.nativeBattle);
        }
        cancelPendingSharedEngage();
        scene.returned = true;
        acknowledgeCancelledScene(scene);
    }

    private void releaseDelegatedCombat(CancelledDelegatedScene scene) {
        releaseCancelledCombatInputs();
        maintainCancelledDelegatedScene(scene.engine);
        if (scene.authorityExpired) {
            CoopLog.info(CoopBattleBridge.class, "Coop releasing delegated replica without a confirmed outcome round=" + scene.battle);
            queueBanner("联机：战场发起者未在宽限期内返回，正在退出本场战斗。");
        } else {
            queueBanner("联机：本次参战尚未完成同步，正在返回大地图。");
        }
    }

    private void releaseCancelledCombatInputs() {
        queuedCombatInputs.clear();
        participantDeployer.clearRequests();
        combatInputCollector.releaseControls();
    }
    private void captureCancelledUncommittedSharedScene(){
        var transition=sharedBattleTransition;
        if(transition==null||transition.phase()!=CoopBattleTransition.Phase.ABORTED
                ||transition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                ||!transition.sessionId().equals(session.sessionId()))return;
        if(cancelledDelegatedScene!=null){
            if(cancelledDelegatedScene.session.equals(transition.sessionId())&&cancelledDelegatedScene.battle.equals(transition.battleId()))return;
            if(!cancelledDelegatedScene.returned)return;
        }
        boolean exactEntry=deploymentEntrySession.equals(transition.sessionId())&&deploymentEntryBattle.equals(transition.battleId());
        var engine=exactEntry?deploymentEntryEngine:null;
        var nativeBattle=exactEntry?deploymentEntryNativeBattle:null;
        var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
        var ui=sector==null?null:sector.getCampaignUI();var current=ui==null?null:ui.getCurrentInteractionDialog();
        InteractionDialogAPI ownedDialog=null;
        if(current!=null&&(current==battleEntryState.offer().dialog()||current==acceptedHostEntryDialog
                ||current.getPlugin()!=null&&current.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin
                    &&CoopStationFleetIdentity.encounterTarget(current) instanceof CampaignFleetAPI target
                    &&(sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(target))||sharedTransitionNpcFleetIds.contains(preEngageFleetId(target))))){
            ownedDialog=current;if(nativeBattle==null)nativeBattle=dialogBattle(current);
        }
        if(engine==null&&ownedDialog==null)return;
        var cancelled=new CancelledDelegatedScene(transition.sessionId(),transition.battleId(),session.localPlayerId(),engine,nativeBattle,fleet,ownedDialog);
        // START permission alone does not prove native entry: a held callback must
        // still be dismissed immediately. An exact late engine can bind below.
        var wrapper=ownedDialog!=null&&ownedDialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper w?w
                :ownedDialog!=null&&ownedDialog.getPlugin() instanceof CoopStationMarketDialog station?station.continuationGate():null;
        cancelled.returned=engine==null&&(wrapper==null||!wrapper.hasRequestedNativeBattleEntry());cancelledDelegatedScene=cancelled;
        pendingNativeSeal=null;pendingResult=null;pendingOutcome="";
        releaseCancelledCombatInputs();
        if(engine!=null)maintainCancelledDelegatedScene(engine);
    }
    private void acknowledgeCancelledScene(CancelledDelegatedScene cancelled){
        if (delegated == null || delegated.binding() == null || !delegated.binding().battleId().equals(cancelled.battle)) return;
        // A native return after session teardown cannot acknowledge a lease in another session.
        if (cancelled.returned && !cancelled.linkEnded && cancelled.session.equals(session.sessionId())
                && cancelled.player.equals(session.localPlayerId())) delegated.cancelledSceneReturned(cancelled.battle);
        if (cancelled.returned) closeAbortedDelegatedAdmission();
        if (cancelled.authorityExpired && cancelled.returned && sharedBattleTransition != null
                && cancelled.session.equals(sharedBattleTransition.sessionId())
                && cancelled.battle.equals(sharedBattleTransition.battleId())) {
            delegated.localClosed();
            sharedBattleTransition = null;
            sharedTransitionNpcFleetIds.clear();
            resetCombatAuthorityState();
            CoopLog.info(CoopBattleBridge.class, "Coop returned delegated replica after authority expiry round=" + cancelled.battle);
        }
    }
    private void bindCancelledLateEngine(CombatEngineAPI engine){
        var cancelled=cancelledDelegatedScene;if(cancelled==null||engine==null||cancelled.engine!=null&&(cancelled.engine!=engine||cancelled.nativeBattle!=null)||!isCampaignBattle(engine)||sharedBattleTransition==null||!cancelled.battle.equals(sharedBattleTransition.battleId())||!cancelled.session.equals(session.sessionId()))return;
        var context=engine.getContext();if(context==null)return;
        var battle=coop.compat.CoopEncounterBattleIdentity.original(cancelled.fleet==null?null:cancelled.fleet.getBattle());
        boolean exactEngine=cancelled.engine==engine;boolean exactFleet=context.getPlayerFleet()==cancelled.fleet||battle!=null&&context.getPlayerFleet()==battle.getCombinedFor(cancelled.fleet);
        if(!exactEngine&&!exactFleet)return;
        if(battle==null){if(!cancelled.returned&&(exactEngine||opponentCoopFleetIds(engine,service.role()==CoopConnectionRole.HOST).stream().anyMatch(sharedTransitionNpcFleetIds::contains))){cancelled.engine=engine;cancelled.returned=false;}return;}
        if(cancelled.nativeBattle!=null&&battle!=cancelled.nativeBattle)return;
        if(cancelled.nativeBattle==null&&opponentCoopFleetIds(engine,service.role()==CoopConnectionRole.HOST).stream().noneMatch(sharedTransitionNpcFleetIds::contains))return;
        cancelled.nativeBattle=battle;cancelled.engine=engine;cancelled.returned=false;
    }
    /** The campaign pump sleeps in combat. A socket drop is not a cancellation.
     * After actual session teardown the exact native engine can be released without
     * granting control, fabricating a return or running a replica victory callback. */
    private void expireDetachedEngine(CombatEngineAPI engine){
        var round=sharedBattleTransition;
        if(engine==null || round==null || session.sessionId()!=null
                || cancelledDelegatedScene!=null && !cancelledDelegatedScene.returned
                || engine!=deploymentEntryEngine || deploymentEntryNativeBattle==null
                || !round.sessionId().equals(deploymentEntrySession) || !round.battleId().equals(deploymentEntryBattle)
                || deploymentEntryOwner==null || deploymentEntryOwner.isBlank()) return;
        boolean prepared=round.phase().entryPending() && !round.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT);
        boolean replica=round.phase()==CoopBattleTransition.Phase.ACTIVE && matchesCommittedScene(engine)
                && !round.authorityPlayerId().equals(deploymentEntryOwner)
                && committedScene.local().equals(deploymentEntryOwner)
                && round.committedParticipantPlayerIds().contains(deploymentEntryOwner);
        boolean expiredWriter=detachedDelegatedWriter(engine);
        if(!prepared && !replica && !expiredWriter) return;
        if(expiredWriter) {
            if (isolatedWriter==committedScene || deploymentEntry==null) return;
            try {
                if (!deploymentEntry.pristineDeployment(engine, deploymentEntryNativeBattle)) return;
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(getClass(),"Coop cannot prove a neutral deployment exit. Preserve the expired round "+round.battleId(),unavailable);
                return; // maintainCancelledDelegatedScene isolates this writer on the same frame.
            }
        }
        var sector=safeCurrentSector();var fleet=sector==null?null:sector.getPlayerFleet();
        if(fleet==null)return;
        var ui=sector.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if(dialog!=null && dialogBattle(dialog)!=deploymentEntryNativeBattle)dialog=null;
        if(prepared) {
            if(!round.authorityPlayerId().equals(deploymentEntryOwner)
                    && !round.acceptedParticipantPlayerIds().contains(deploymentEntryOwner))return;
            if(!round.apply(CoopBattleTransition.Action.ABORT,deploymentEntryOwner,"session expired before commit",clock.getAsLong()))return;
            if(hostedTransfer!=null)hostedTransfer.cancel(round.sessionId(),round.battleId(),"PREPARATION_EXPIRED");
        }
        var scene=new CancelledDelegatedScene(round.sessionId(),round.battleId(),deploymentEntryOwner,
                engine,deploymentEntryNativeBattle,fleet,dialog);
        scene.nativeLocalBattleId=localBattleId;
        scene.linkEnded=true;
        scene.authorityExpired=replica || expiredWriter;
        cancelledDelegatedScene=scene;
        releaseCancelledCombatInputs();
        CoopLog.info(getClass(),"Coop native scene exiting after lease expiry round="+round.battleId()+" replica="+replica+" delegatedWriter="+expiredWriter);
    }

    private CommittedScene isolatedWriter;
    private boolean detachedDelegatedWriter(CombatEngineAPI engine) {
        return session.sessionId()==null && sharedBattleTransition!=null && localBattleActive && localBattleSharesTransition
                && sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE
                && sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                && isCommittedAuthorityScene(engine) && committedScene.delegatedWriter()
                && (isolatedWriter==committedScene || (pendingResult==null && (pendingOutcome==null || pendingOutcome.isEmpty())
                    && !engine.isCombatOver()));
    }
    private boolean maintainCancelledDelegatedScene(CombatEngineAPI engine){
        expireDetachedEngine(engine);
        // The writer's own session ended before an authenticated result. Do not
        // let it continue a detached native fight or fabricate a neutral outcome.
        if ((cancelledDelegatedScene==null || cancelledDelegatedScene.engine!=engine)
                && detachedDelegatedWriter(engine)) {
            engine.setPaused(true);
            if (isolatedWriter!=committedScene) {
                isolatedWriter=committedScene;
                releaseCancelledCombatInputs();
                String message="委托战场已超期。战损尚待核对，原席已停止操控。请退出并载入最后有效的共同存档。";
                CoopLog.info(getClass(),"Coop quarantined expired native writer round="+committedScene.battle());
                try {
                    CoopLog.info(getClass(), "Coop expired writer evidence nativeBattle="
                            + (deploymentEntryNativeBattle != null) + " entry="
                            + (deploymentEntry == null ? "absent" : deploymentEntry.isolationEvidence(engine)));
                } catch (RuntimeException | LinkageError unavailable) {
                    CoopLog.warn(getClass(), "Coop could not read isolated writer evidence", unavailable);
                }
                queueBanner(message);
                var ui=engine.getCombatUI();
                if (ui!=null) ui.addMessage(0,message);
            }
            return true;
        }
        bindCancelledLateEngine(engine);
        var cancelled=cancelledDelegatedScene;if(cancelled==null||cancelled.returned||engine==null||engine!=cancelled.engine)return false;
        if(cancelled.nativeBattle==null){engine.setPaused(true);return true;}
        engine.setDoNotEndCombat(false);engine.setCombatNotOverFor(0f);engine.setPaused(false);
        if (!cancelled.submitted && clock.getAsLong() >= cancelled.retryEndAt) {
            cancelled.submitted = true;
            try {
                engine.endCombat(0f, null);
            } catch (RuntimeException exception) {
                if (cancelled.retryEndAt == 0) CoopLog.warn(CoopBattleBridge.class,
                        "Native engine could not close the original cancelled battle " + cancelled.battle, exception);
                cancelled.submitted = false;
                cancelled.retryEndAt = clock.getAsLong() + 1000L;
            }
        }
        if (cancelled.submitted && cancelled.nativeExit.request(engine))
            CoopLog.info(getClass(),"Coop native cancellation requested, awaiting campaign callback round="+cancelled.battle);
        return true;
    }
    private void finishCancelledDelegatedLocal(){
        var cancelled=cancelledDelegatedScene;if(cancelled==null||cancelled.cleaned)return;cancelled.cleaned=true;
        if(!cancelled.session.equals(session.sessionId()) && !(cancelled.linkEnded && session.sessionId()==null)
                ||localBattleActive&&!cancelled.battle.equals(localBattleId)
                && (cancelled.nativeLocalBattleId.isEmpty() || !cancelled.nativeLocalBattleId.equals(localBattleId)))return;
        clearDeploymentEntry();resetCombatInputState();closeEncoder();participantJournal.clear();localBattleActive=false;localBattleSharesTransition=false;sawCombatFrame=false;
        pendingOutcome="";pendingResult=null;localBattleNpcFleetIds.clear();lastSeenShips.clear();clearPendingPreEngage();
        if(service.role()==CoopConnectionRole.HOST&&pauseCoordinator!=null)pauseCoordinator.setEitherInCombat(false);
        if(!cancelled.authorityExpired&&!localBattleEndSent&&cancelled.session.equals(session.sessionId())&&isSessionActive()&&service.isConnected()&&cancelled.battle.equals(localBattleId)){
            service.send(CoopMessages.battleEnd(session.sessionId(),service.nextSeq(),clock.getAsLong(),localBattleId,session.localPlayerId(),"NOT_STARTED"));
            service.flushOutbound();localBattleEndSent=true;
        }
    }
    private boolean resumeAbortedParent(CancelledDelegatedScene scene,InteractionDialogAPI dialog,SectorAPI sector) {
        if (scene.authorityExpired || scene.linkEnded || sector==null || scene.dialog!=dialog || dialog==null
                || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || wrapper.getContext()!=scene.context || rewards==null || scene.fleet!=sector.getPlayerFleet()
                || !scene.player.equals(session.localPlayerId()) || !scene.session.equals(session.sessionId())
                || service.role()!=CoopConnectionRole.HOST || scene.nativeBattle.isDone()
                || !(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)) return false;
        String id=preEngageFleetId(target),parent=rewards.hostReturnRound(scene.nativeBattle,scene.session);
        var data=sector.getPersistentData();
        if (!CoopPursuitOrders.cancelledParent(data,scene.session,id,parent,scene.battle)) return false;
        String op=(String)CoopPursuitOrders.read(data,id,parent).get("operation");
        if (op==null || op.isBlank())return false;
        return wrapper.resumeParentSettlement(()-> sector==safeCurrentSector() && scene.session.equals(session.sessionId())
                && scene.nativeBattle==dialogBattle(dialog) && !scene.nativeBattle.isDone()
                && target==CoopStationFleetIdentity.encounterTarget(dialog)
                && id.equals(preEngageFleetId(target)) && parent.equals(rewards.hostReturnRound(scene.nativeBattle,scene.session))
                && CoopPursuitOrders.cancelledParent(data,scene.session,id,parent,scene.battle)
                && op.equals(CoopPursuitOrders.read(data,id,parent).get("operation")),()->{
            if(sector==safeCurrentSector() && scene.session.equals(session.sessionId()) && scene.nativeBattle.isDone()
                    && rewards.recoveryReleased(scene.nativeBattle))
                CoopPursuitOrders.finishCancelledParent(data,scene.session,id,parent,scene.battle,op);
        });
    }

    private boolean suppressCancelledNativeSettlement(InteractionDialogAPI dialog){
        var battle=dialogBattle(dialog);var cancelled=cancelledDelegatedScene;
        if (battle == null) {
            // The original dialog may have already dropped its BattleAPI during the fade.
            if (dialog == null || cancelled == null || dialog != cancelled.dialog || dialog.getPlugin() == null
                    || dialog.getPlugin().getContext() != cancelled.context) return false;
            if (cancelled.nativeBattle == null || cancelled.returned) return true;
            battle = cancelled.nativeBattle;
        }
        if(cancelledNativeBattles.contains(battle))return true;
        if(cancelled==null||battle!=cancelled.nativeBattle)return false;
        var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();if(ui!=null&&ui.getCurrentInteractionDialog()!=dialog)return false;
        if(cancelled.parentSettlement)return false;
        if(!cancelled.returned && resumeAbortedParent(cancelled,dialog,sector)){
            cancelled.parentSettlement=true;
            finishCancelledDelegatedLocal();
            cancelled.returned=true;
            CoopLog.info(getClass(),"Coop uncommitted pursuit dropped, original native parent settlement resumed");
            return true;
        }
        if(!cancelled.returned){
            if (rewards!=null && service.role()==CoopConnectionRole.HOST
                    && rewards.hostReturnRound(cancelled.nativeBattle,cancelled.session)!=null) {
                queueBanner("追击未入场。请在待处理事项核对首战已确认的奖励和维修。未取得原生结算凭据的部分留待核对，请保留原档。");
            }
            if(cancelled.nativeBattle.isInvolved(cancelled.fleet))cancelled.nativeBattle.leave(cancelled.fleet,false);
            cancelled.nativeBattle.finish(BattleAPI.BattleSide.NO_JOIN,false);cancelledNativeBattles.add(cancelled.nativeBattle);
            finishCancelledDelegatedLocal();cancelled.returned=true;
            if(delegatedAnchor!=null){delegatedAnchor.restore();delegatedAnchor=null;}restoreSharedJoinAnchor();
            acknowledgeCancelledScene(cancelled);dialog.dismiss();
        }
        return true;
    }
    private void detachAbandonedDelegatedMenu(CoopDelegatedBattleCoordinator.Binding binding){
        var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if(dialog==null||!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)||!binding.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))&&!binding.target().equals(preEngageFleetId(target)))return;
        var battle=dialogBattle(dialog);var fleet=sector.getPlayerFleet();if(battle==null||fleet==null||cancelledNativeBattles.contains(battle))return;
        if(battle.isInvolved(fleet))battle.leave(fleet,false);battle.finish(BattleAPI.BattleSide.NO_JOIN,false);cancelledNativeBattles.add(battle);
    }
    private void clearCancelledPeerPresence(String battle,String player){
        var remote=remoteBattles.get(player);if(remote!=null&&remote.id().equals(battle)){rememberClosedRemoteBattle(session.sessionId(),battle,player);remoteBattles.remove(player);}
        if(player.equals(remoteBattleOwnerId)&&battle.equals(remoteBattleId))loadRemoteState(null);
    }
    private record PendingNativeSeal(InteractionDialogAPI dialog,CoopFleetInteractionDialogWrapper wrapper,EngagementResultAPI result,String battle,BattleAPI nativeBattle){}
    private PendingNativeSeal pendingNativeSeal;
    private record PendingPartialPursuit(String round, InteractionDialogAPI dialog, BattleAPI battle,
                                         CampaignFleetAPI flee, Set<String> survivors, Set<String> lost) {}
    private PendingPartialPursuit pendingPartialPursuit;
    private record NativeSupportingFleet(CampaignFleetAPI fleet, Set<String> roster, Set<String> lost) {}
    private record NativeAlliedPursuit(Set<CampaignFleetAPI> side, Map<String, String> fingerprints) {}
    private record PendingPairPursuit(String round, InteractionDialogAPI dialog, BattleAPI battle,
            CampaignFleetAPI primary, Set<String> primarySurvivors, Set<String> primaryLost,
            Map<String, NativeSupportingFleet> supporting, NativeAlliedPursuit allies, Set<String> alliesWithLosses) {}
    private PendingPairPursuit pendingPairPursuit;
    private record NativeAlly(CampaignFleetAPI fleet, CoopNativeAllyLoss.Fleet baseline) {}
    private record NativeAllyRound(String round, BattleAPI battle, Map<String, NativeAlly> allies) {}
    private record NativeAllyReturn(InteractionDialogAPI dialog, EngagementResultAPI result,
                                    NativeAllyRound round, Map<String, Set<String>> losses) {}
    private NativeAllyRound nativeAllyRound;
    private NativeAllyReturn nativeAllyReturn;
    private CoopNativeAllyPreparation.Pending nativeAllyPreparation;
    private CoopNativeAllyPreparation.RestoredPending restoredNativeAllyPreparation;
    private record NativeAllyReadback(NativeAllyRound round, Map<String, String> changedAllies, Set<String> unresolved) {}
    private NativeAllyReadback nativeAllyReadback;
    private static final class HeldNativeAlly {
        final CampaignFleetAPI fleet;
        final CoopNativeAllyLoss.Fleet baseline;
        final CoopNativeAllyLoss.TerminalDespawn terminal = new CoopNativeAllyLoss.TerminalDespawn();
        boolean applying;

        HeldNativeAlly(CampaignFleetAPI fleet, CoopNativeAllyLoss.Fleet baseline) {
            this.fleet = fleet;
            this.baseline = baseline;
        }
    }
    private final Map<String, Map<String, HeldNativeAlly>> hostNativeAllies = new LinkedHashMap<>();
    private CoopBattleTransition.CommittedRound committedRound() {
        return sharedBattleTransition == null ? null : sharedBattleTransition.committedRound();
    }
    private boolean delegatedRewardSealReady(CoopBattleTransition.CommittedRound round) {
        String permit = delegated.binding().permit();
        var service = rewardService();
        return service.battleParticipantsSealed(permit) && service.permitPlayers(permit).equals(round.rewardPlayers());
    }
    private boolean deferNativeReturnForSeal(InteractionDialogAPI dialog, BattleAPI nativeBattle,
            EngagementResultAPI result, CoopBattleTransition.CommittedRound round) {
        if (delegatedRewardSealReady(round)) return false;
        var plugin=dialog.getPlugin();var wrapper=plugin instanceof CoopFleetInteractionDialogWrapper w?w:plugin instanceof CoopStationMarketDialog station?station.continuationGate():null;
        if(wrapper==null)return false;
        if(pendingNativeSeal==null){pendingNativeSeal=new PendingNativeSeal(dialog,wrapper,result,round.id(),nativeBattle);queueBanner("联机：正在确认本轮参战名单，原生战利品结算将自动继续。");}
        return true;
    }
    private void resumeNativeReturnAfterSeal(){
        var pending=pendingNativeSeal;if(pending==null||!isSessionActive()||!service.isConnected())return;
        if(delegated==null||!delegated.authority()||!pending.battle().equals(delegated.binding().battleId())||dialogBattle(pending.dialog())!=pending.nativeBattle()){pendingNativeSeal=null;return;}
        var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();if(ui==null)return;if(ui.getCurrentInteractionDialog()!=pending.dialog()){pendingNativeSeal=null;return;}
        var plugin=pending.dialog().getPlugin();boolean owned=plugin==pending.wrapper()||plugin==pending.wrapper().nativeDelegate()||plugin instanceof CoopStationMarketDialog station&&station.continuationGate()==pending.wrapper();
        var round = nativeOutcomeRound(pending.dialog(), pending.nativeBattle(), sector, pending.battle());
        if (!owned || round == null || !delegatedRewardSealReady(round)) return;
        pendingNativeSeal=null;pending.wrapper().backFromEngagement(pending.result());
    }
    /** The encounter initiator chooses; native execution remains on the tactical authority. */
    public boolean onSharedGuestSettlement(InteractionDialogAPI dialog,EngagementResultAPI result) {
        if(result!=null && cancelledDelegatedScene!=null && cancelledDelegatedScene.parentSettlement
                && cancelledDelegatedScene.dialog==dialog && dialogBattle(dialog)==cancelledDelegatedScene.nativeBattle)return true;
        if(suppressCancelledNativeSettlement(dialog))return true;
        if (result != null) {
            captureNativeReturn(dialog, result);
            if (settleDelegatedNativeReturn(dialog, result)) return true;
            if (result.didPlayerWin()) witnessSoloVictory(dialog, result);
            if (service.role() == CoopConnectionRole.HOST) settleHostReturn(dialog, result);
        }
        return detachReplicaReturn(dialog, result);
    }

    private EngagementResultAPI lastNativeRecoveryResult;
    private void captureNativeReturn(InteractionDialogAPI dialog, EngagementResultAPI result) {
        var currentBattle=dialogBattle(dialog);
        if(rewards!=null && currentBattle!=null && rewards.hasRecoveryBinding(currentBattle)
                && result.didPlayerWin() && result.getLoserResult()!=null) {
            var lost=new ArrayList<FleetMemberAPI>();
            if(result.getLoserResult().getDestroyed()!=null)lost.addAll(result.getLoserResult().getDestroyed());
            if(result.getLoserResult().getDisabled()!=null)lost.addAll(result.getLoserResult().getDisabled());
            if(rewards.secondNativeReturn(currentBattle) && !isSessionActive()
                    && lastNativeRecoveryResult!=result && service.role()==CoopConnectionRole.HOST)
                rewards.bindRecoveryEncounter(currentBattle,"native-solo-"+java.util.UUID.randomUUID(),
                        Set.of(session.localPlayerId()),"",true);
            rewards.nativeLosses(currentBattle,lost);
            lastNativeRecoveryResult=result;
        }
        // A non-terminal defeat can also precede a fresh round in this encounter.
        if (rewards != null && currentBattle != null && rewards.hasRecoveryBinding(currentBattle)) {
            var source = coop.compat.CoopEncounterBattleIdentity.original(result.getBattle());
            var returned = result.didPlayerWin() ? result.getWinnerResult() : result.getLoserResult();
            if (returned != null && (source == null || source == currentBattle)) {
                rewards.nativeFriendlyLosses(currentBattle, returned.getDestroyed());
                rewards.nativeFriendlyLosses(currentBattle, returned.getDisabled());
            }
        }
        if (hostPatrol != null && hostPatrol.dialog == dialog && hostPatrol.entered
                && hostPatrol.battle == dialogBattle(dialog) && result != hostPatrol.previousResult) {
            diktatEncounterChannel.witnessDiktatReturn(hostPatrol.round, hostPatrol.battle, result);
            hostPatrol.result = result;
        }
        if (diktatEncounterChannel != null && delegated != null && delegated.authority())
            diktatEncounterChannel.witnessDiktatReturn(delegated.binding().battleId(), dialogBattle(dialog), result);
        witnessNativeStationReturn(dialog, result);
        captureNativeAllyLosses(dialog, result);
    }

    private void witnessSoloVictory(InteractionDialogAPI dialog, EngagementResultAPI result) {
        try {
            witnessSoloMilitaryBounty(dialog, result);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Could not retain native solo military bounty proof", ex);
        }
    }

    private void settleHostReturn(InteractionDialogAPI dialog, EngagementResultAPI result) {
        var battle = dialogBattle(dialog);
        String scene = nativeSharedReturnScene(dialog);
        if (battle != null && !scene.isEmpty()) captureNativeMilestoneReturn(dialog,battle,result,scene);
        if (result.didPlayerWin() && battle != null) {
            try {
                recordNativeTargetDefeats(dialog, battle, result);
                rewardService().observeNativeBountyVictory(battle, result, rewardPlayers(dialog));
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBattleBridge.class, "Coop could not capture the host target outcome", ex);
            }
        }
        if (rewards!=null && battle!=null && recoveryBattle!=null && battle==coop.compat.CoopEncounterBattleIdentity.original(recoveryBattle)
                && !scene.isBlank() && scene.equals(recoveryRound) && rewards.hasRecoveryBinding(battle)) {
            rewards.finishRecoveryRound(battle);
            var effective=rewards.freezeHostedParticipation(battle,scene,scene.equals(pilotRound)&&!pilotMember.isEmpty());
            rewardParticipants.put(battle,effective);
        }
        if (!scene.isEmpty()) {
            witnessedNativeReturnDialog = dialog;
            witnessedNativeReturnScene = scene;
            rememberReturnedEncounter(dialog);
        }
        if (battle != null && ownsSharedCampaignBattle(battle) && !sharedEncounterInitiator.isBlank()) {
            var round = committedRound();
            var players = round != null && localBattleId.equals(round.id())
                    ? round.rewardPlayers() : rewardParticipants.getOrDefault(battle, Set.of());
            rememberEncounterDialog(dialog, sharedEncounterInitiator, players);
            rememberRewardParticipants(dialog, players);
            encounterInitiators.put(battle, sharedEncounterInitiator);
        }
        if (continuation != null || !scene.isBlank()) continuation().onBattleReturned(dialog, scene);
    }

    private void captureNativeMilestoneReturn(InteractionDialogAPI dialog,BattleAPI battle,EngagementResultAPI result,String scene) {
        try {
            var sector = Global.getSector();
            if (!coop.career.NexBattleMilestones.active(sector) || nativeOutcomeRound(dialog,battle,sector,scene) == null
                    || battle.getNonPlayerSideSnapshot() == null) return;
            var round = coop.career.CoopEncounterRounds.get(sector.getPersistentData(),scene);
            for (var enemy : battle.getNonPlayerSideSnapshot()) if (enemy != null) {
                String target = preEngageFleetId(enemy);
                coop.career.NexBattleMilestones.nativeCasualties(sector,round,target,enemy,
                        CoopRoundDefeatProof.opponentCasualties(battle,result,enemy));
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,"Could not witness the original milestone battle return",ex);
        }
    }

    private boolean detachReplicaReturn(InteractionDialogAPI dialog, EngagementResultAPI result) {
        BattleAPI battle=sharedGuestDialogBattle(dialog);if(battle==null)return false;
        rewardService();
        if(settledGuestBattles.add(battle)) {
            try {
                var sector=Global.getSector();var player=sector==null?null:sector.getPlayerFleet();
                // This is the guest process's remembered replica battle, never the host object.
                // Neutral cleanup releases both sides' mirror battle handles without native
                // engagement-result processing, salvage or XP/credit awards.
                if(player!=null && battle.isInvolved(player))battle.leave(player,false);
                battle.finish(BattleAPI.BattleSide.NO_JOIN,false);
            }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop guest return detach failed",ex);}
            if(settledGuestBattles.size()>64){settledGuestBattles.clear();settledGuestBattles.add(battle);}
            if(result!=null)onPlayerEngagement(result.isPlayerOutBeforeEnd()?"DISENGAGED":result.didPlayerWin()?"WIN":"LOSS");
            queueBanner("联机：共享战斗已结束，追击由战斗发起者选择；奖励将通过共享结算池分配，舰船战损由主机同步。");
            CoopLog.info(CoopBattleBridge.class,"Coop shared guest native pursuit/loot suppressed; encounter initiator chooses pursuit; host retains reward execution");
        }
        if(delegated!=null&&delegated.binding()!=null){refreshDelegatedAssets();if(delegatedAnchor!=null)delegatedAnchor.restore();}
        dialog.dismiss();return true;
    }

    private void witnessSoloMilitaryBounty(InteractionDialogAPI dialog, EngagementResultAPI result) {
        if (localBattleId.isBlank() || !isSessionActive() || delegated != null && delegated.active()
                || sharedBattleTransition != null && localBattleId.equals(sharedBattleTransition.battleId())
                    && sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)) return;
        var sector = Global.getSector();
        var nativeBattle = dialogBattle(dialog);
        if (sector == null || nativeBattle == null || nativeBattle.getNonPlayerSideSnapshot() == null
                || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI fleet)
                || nativeBattle.getNonPlayerSideSnapshot().stream().noneMatch(candidate -> candidate == fleet)) return;
        boolean roomHost = service.role() == CoopConnectionRole.HOST;
        String target = roomHost ? preEngageFleetId(fleet) : CoopBattleEngineReadings.mirrorCoopFleetId(fleet);
        if (target.isBlank()) return;
        String permit = roomHost ? "" : rewardPermit(dialog);
        if (roomHost ? !coop.career.CoopGuestMilitaryBounty.authoredTarget(sector, session.localPlayerId(), target)
                : permit.isBlank() || !rewardService().ownsSoloMilitaryTarget(permit, localBattleId, target)) return;
        Set<String> casualties = new LinkedHashSet<>();
        for (var casualty : CoopRoundDefeatProof.casualties(nativeBattle, result, fleet)) {
            String id = roomHost ? casualty.getId() : npcMemberResolver.hostMemberId(target, fleet, casualty.getId());
            if (id == null || id.isBlank() || !casualties.add(id)) return;
        }
        if (roomHost)
            coop.career.CoopGuestMilitaryBounty.witnessSolo(sector, session.localPlayerId(), localBattleId,
                    session.localPlayerId(), target, casualties);
        else rewardService().witnessSoloMilitaryTarget(permit, localBattleId, target, casualties);
    }
    private void recordNativeTargetDefeats(InteractionDialogAPI dialog,BattleAPI battle,EngagementResultAPI result){
        var sector=Global.getSector();
        if (sector == null || sector.getClock() == null) return;
        var committed = nativeOutcomeRound(dialog, battle, sector, localBattleId);
        if (committed == null) return;
        String scene = committed.id();
        var data=sector.getPersistentData();
        var round=coop.career.CoopEncounterRounds.get(data,scene);
        if (round == null || !round.authority().equals(committed.authority())) return;
        var opponents=battle.getNonPlayerSideSnapshot();
        if(opponents==null)return;
        long timestamp=sector.getClock().getTimestamp();
        for(var fleet:opponents){
            if(fleet==null)continue;
            String target=preEngageFleetId(fleet);
            if(!round.targets().contains(target))continue;
            var members=new LinkedHashSet<String>();
            var casualties=CoopRoundDefeatProof.casualties(battle,result,fleet);
            for(var casualty:casualties){
                String member=casualty.getId();
                if(member!=null&&!member.isBlank())members.add(member);
            }
            var confirmation = coop.career.CoopEncounterRounds.confirmCasualties(
                    data, scene, round.authority(), target, timestamp, members);
            coop.career.CoopGuestMilitaryBounty.recordWinningCasualty(sector, session.localPlayerId(), scene, round.authority(), target);
            var kills = combatAuthorityCapture.provenKills(scene, casualties);
            if (confirmation != null && !kills.isEmpty()) {
                coop.career.CoopCommissionBattleRewards.record(sector, confirmation, fleet, kills);
                coop.career.CoopCommissionBattleRewards.recordRegional(sector, confirmation, fleet, battle, kills);
            }
            if (CoopRoundDefeatProof.fleetLost(CoopRoundDefeatProof.fleetMembers(fleet), casualties)) {
                coop.career.CoopEncounterRounds.confirmDefeat(data,scene,round.authority(),target,timestamp);
                if (target.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)) {
                    coop.campaign.CoopDefenderMarker.remember(sector, scene, target, fleet);
                    coop.campaign.CoopStockDerelictWake.remember(sector, scene, target, fleet, dialog);
                }
                for(var casualty:casualties) coop.career.CoopZigguratVictory.recordNativeHostDefeat(
                        sector,scene,fleet,casualty,session.localPlayerId());
            }
            if (committed.phase() == CoopBattleTransition.Phase.CLOSED) {
                coop.career.CoopEncounterRounds.settleCasualtyReturn(data,scene,round.authority(),target);
                coop.career.CoopEncounterRounds.settleDefeatReturn(data,scene,round.authority(),target);
                coop.career.CoopGuestMilitaryBounty.confirmWinningReturn(sector, session.localPlayerId(), scene, round.authority(), target);
            }
        }
    }

    private CoopBattleTransition.CommittedRound nativeOutcomeRound(InteractionDialogAPI dialog, BattleAPI battle,
                                                                  SectorAPI sector, String expectedId) {
        var round = committedRound();
        if (round == null || !round.id().equals(expectedId) || !round.authority().equals(session.localPlayerId())
                || battle == null || !ownsSharedCampaignBattle(battle) && battle != recoveryBattle) return null;
        var ui = sector == null ? null : sector.getCampaignUI();
        return ui == null || ui.getCurrentInteractionDialog() == dialog ? round : null;
    }

    private boolean settleDelegatedNativeReturn(InteractionDialogAPI dialog, EngagementResultAPI result) {
        if (dialog == null || delegated == null || !delegated.authority()) return false;
        var binding = delegated.binding();
        var battle = dialogBattle(dialog);
        var sector = Global.getSector();
        var round = nativeOutcomeRound(dialog, battle, sector, binding.battleId());
        if (round == null) return false;
        if (result.didPlayerWin()) {
            guestPursuit.won(round.id(), dialog, battle);
            recordDelegatedTargetDefeat(dialog, battle, result, sector, binding, round);
        } else reportDelegatedEnemyLosses(battle,result,round.id());
        return deferNativeReturnForSeal(dialog, battle, result, round);
    }

    private void reportDelegatedEnemyLosses(BattleAPI battle,EngagementResultAPI result,String round) {
        try {
            var enemies=battle.getNonPlayerSideSnapshot();
            if (enemies==null) return;
            for (var enemy:enemies) {
                if (enemy==null) continue;
                String target=CoopBattleEngineReadings.mirrorCoopFleetId(enemy);
                if (!CoopEncounterTargetHolds.validId(target)) continue;
                var casualties=CoopRoundDefeatProof.opponentCasualties(battle,result,enemy);
                var losses=CoopRoundDefeatProof.mapDelegatedLosses(casualties,
                        member->npcMemberResolver.hostMemberId(target,enemy,member.getId()),Map.of());
                if (losses.exact()) delegated.reportMilestoneLosses(round,target,losses.members());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,"Could not witness enemy casualties in the delegated loss",ex);
        }
    }

    private void recordDelegatedTargetDefeat(InteractionDialogAPI dialog, BattleAPI battle, EngagementResultAPI result,
                                              SectorAPI sector, CoopDelegatedBattleCoordinator.Binding binding,
                                              CoopBattleTransition.CommittedRound round) {
        try {
            var enemies = battle.getNonPlayerSideSnapshot();
            if (enemies == null) return;
            boolean nativeAllies = hasNativeAllies(battle);
            var target = enemies.stream().filter(Objects::nonNull)
                    .filter(fleet -> binding.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(fleet))).findFirst().orElse(null);
            if (target == null) return;

            var casualties = CoopRoundDefeatProof.casualties(battle, result, target);
            boolean fleetLost = false;
            Set<String> lost = Set.of();
            boolean exact = true;
            if (!casualties.isEmpty()) {
                var data = target.getFleetData();
                if (data == null) return;
                fleetLost = CoopRoundDefeatProof.fleetLost(data.getMembersListCopy(), casualties);
                var nativeKills = combatAuthorityCapture.provenKills(round.id(), casualties);
                var losses = CoopRoundDefeatProof.mapDelegatedLosses(casualties,
                        member -> npcMemberResolver.hostMemberId(binding.target(), target, member.getId()), nativeKills);
                lost = losses.members();
                exact = losses.exact();
                if (fleetLost && exact) observeDelegatedExplorationVictory(dialog, sector, binding, round, target, casualties, lost);
                delegated.reportTargetDefeat(round.id(), binding.target(), fleetLost, lost, losses.claims());
            }
            switch (CoopRoundDefeatProof.pursuit(fleetLost, casualties.size(), exact, enemies.size(), nativeAllies)) {
                case UNCHANGED -> reportUnchangedDelegatedSurvivor(dialog, battle, result, binding, target);
                case PARTIAL -> rememberPartialPursuitBeforeNative(dialog, battle, result, target, sector, binding, casualties, lost);
                case GROUP -> rememberPairBeforeNative(dialog, battle, result, target, sector, binding, casualties, lost);
                case NONE -> { }
            }
            if (fleetLost && target.isStationMode() && sector != null) {
                coop.career.CoopGuestRemnantBounty.confirmStationLoss(sector.getPersistentData(),
                        session.remotePlayerId(), session.localPlayerId(), round.id(), binding.target(),
                        delegated.inheritedScene(), target, casualties);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not capture the delegated target outcome", ex);
        }
    }

    private void observeDelegatedExplorationVictory(InteractionDialogAPI dialog, SectorAPI sector,
            CoopDelegatedBattleCoordinator.Binding binding, CoopBattleTransition.CommittedRound round,
            CampaignFleetAPI fleet, Set<FleetMemberAPI> casualties, Set<String> memberIds) {
        if (delegated.inheritedScene() || !binding.target().startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)) return;
        try {
            var raw = new LinkedHashSet<String>();
            for (var casualty : casualties) raw.add(casualty.getId());
            if (raw.size() == casualties.size())
                coop.campaign.CoopStockDerelictWake.observeDelegatedGuest(sector, session.remotePlayerId(),
                        session.localPlayerId(), round.id(), round.rewardPlayers(), binding.target(), fleet, dialog, raw, memberIds);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not retain the guest stock Derelict callback", ex);
        }
    }

    private void reportUnchangedDelegatedSurvivor(InteractionDialogAPI dialog, BattleAPI battle, EngagementResultAPI result,
            CoopDelegatedBattleCoordinator.Binding binding, CampaignFleetAPI fleet) {
        if (!(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsOrdinaryRestoredPursuit()
                || !coop.career.NativeDiktatVictory.pursuitContext(fleet, binding.target(), binding.battleId(), false)) return;
        var survivors = CoopRoundDefeatProof.unchangedRetreat(battle, result, fleet);
        if (survivors.isEmpty()) return;
        var roster = new LinkedHashSet<String>();
        for (var member : survivors) {
            String id = npcMemberResolver.hostMemberId(binding.target(), fleet, member.getId());
            if (!CoopPursuitDamage.validId(id) || !roster.add(id)) return;
        }
        delegated.reportUnchangedSurvivor(binding.battleId(), roster);
    }

    private void rememberPartialPursuitBeforeNative(InteractionDialogAPI dialog, BattleAPI battle,
            EngagementResultAPI result, CampaignFleetAPI fleet, SectorAPI sector,
            CoopDelegatedBattleCoordinator.Binding binding,
            Set<com.fs.starfarer.api.fleet.FleetMemberAPI> casualties, Set<String> lost) {
        if (sector == null || !liveMobilePursuitFleet(fleet)
                || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsOrdinaryRestoredPursuit()
                || !CoopRoundDefeatProof.partialRetreat(battle, result, sector.getPlayerFleet(), fleet, casualties)) return;
        if (!coop.career.NativeDiktatVictory.pursuitContext(fleet, binding.target(), binding.battleId(), false)) return;
        var original = CoopPursuitDamage.roster(fleet,
                member -> npcMemberResolver.hostMemberId(binding.target(), fleet, member.getId()));
        if (original.size() <= lost.size() || !original.containsAll(lost)) return;
        var survivors = new LinkedHashSet<>(original);
        survivors.removeAll(lost);
        pendingPartialPursuit = new PendingPartialPursuit(binding.battleId(), dialog, battle, fleet,
                Set.copyOf(survivors), Set.copyOf(lost));
    }

    private void rememberPairBeforeNative(InteractionDialogAPI dialog, BattleAPI battle, EngagementResultAPI result,
                                          CampaignFleetAPI primary, SectorAPI sector,
                                          CoopDelegatedBattleCoordinator.Binding binding,
                                          Set<FleetMemberAPI> casualties, Set<String> lost) {
        if (sector == null || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsOrdinaryRestoredPursuit() || CoopStationFleetIdentity.encounterTarget(dialog) != primary) return;
        var player = sector.getPlayerFleet();
        var allies = nativeAlliedPursuit(battle, player);
        if (allies == null) return;
        boolean singleton = !allies.fingerprints().isEmpty() && exactNativeOpponent(battle, primary);
        var wings = liveNativeHostileWings(battle, primary, battle.getPlayerSide());
        if (wings.isEmpty() && !singleton || !coop.career.NativeDiktatVictory.pursuitContext(primary, binding.target(), binding.battleId(), false)) return;
        var nativeLosses = new IdentityHashMap<CampaignFleetAPI, Set<FleetMemberAPI>>();
        nativeLosses.put(primary, casualties);
        for (var wing : wings) {
            if (!CoopPursuitDamage.hasOrdinaryNativeContext(wing)) return;
            nativeLosses.put(wing, CoopRoundDefeatProof.casualties(battle, result, wing));
        }
        var verifiedAlliedLosses = Collections.newSetFromMap(new IdentityHashMap<CampaignFleetAPI, Boolean>());
        var alliesWithLosses = new LinkedHashSet<String>();
        var alliedReturn = nativeAllyReturn;
        if (alliedReturn != null && alliedReturn.result() == result && alliedReturn.dialog() == dialog
                && alliedReturn.round().battle() == battle && alliedReturn.round().round().equals(binding.battleId())) {
            for (var entry : alliedReturn.losses().entrySet()) {
                if (entry.getValue().isEmpty()) continue;
                var ally = alliedReturn.round().allies().get(entry.getKey());
                if (!allies.fingerprints().containsKey(entry.getKey())) return;
                verifiedAlliedLosses.add(ally.fleet());
                alliesWithLosses.add(entry.getKey());
            }
        }
        if (!CoopRoundDefeatProof.originalGroupRetreat(battle, result, player, allies.side(), primary, nativeLosses,
                verifiedAlliedLosses)) return;
        var original = remainingNativeRoster(binding.target(), primary, lost);
        if (original.isEmpty()) return;
        var supporting = new LinkedHashMap<String, NativeSupportingFleet>();
        for (var wing : wings) {
            String id = CoopBattleEngineReadings.mirrorCoopFleetId(wing);
            if (id.isEmpty() || id.equals(binding.target()) || supporting.containsKey(id)) return;
            var wingLost = new LinkedHashSet<String>();
            for (var casualty : nativeLosses.get(wing)) {
                String member = npcMemberResolver.hostMemberId(id, wing, casualty.getId());
                if (!CoopPursuitDamage.validId(member) || !wingLost.add(member)) return;
            }
            var remaining = remainingNativeRoster(id, wing, wingLost);
            if (remaining.isEmpty()) return;
            supporting.put(id, new NativeSupportingFleet(wing, remaining, Set.copyOf(wingLost)));
        }
        supporting.forEach((id, wing) -> {
            if (!wing.lost().isEmpty()) delegated.reportWingCasualties(binding.battleId(), id, wing.lost());
        });
        pendingPairPursuit = new PendingPairPursuit(binding.battleId(), dialog, battle, primary, original,
                Set.copyOf(lost), Map.copyOf(supporting), allies, Set.copyOf(alliesWithLosses));
    }

    private Set<String> remainingNativeRoster(String id, CampaignFleetAPI fleet, Set<String> lost) {
        var original = CoopPursuitDamage.roster(fleet,
                member -> npcMemberResolver.hostMemberId(id, fleet, member.getId()));
        if (original.size() <= lost.size() || !original.containsAll(lost)) return Set.of();
        var remaining = new LinkedHashSet<>(original);
        remaining.removeAll(lost);
        return Set.copyOf(remaining);
    }

    private NativeAlliedPursuit nativeAlliedPursuit(BattleAPI battle, CampaignFleetAPI player) {
        return nativeAlliedPursuit(battle, player, Map.of());
    }

    private NativeAlliedPursuit nativeAlliedPursuit(BattleAPI battle, CampaignFleetAPI player, Map<String, String> expected) {
        return nativeAlliedPursuit(battle, player, expected, Set.of());
    }

    private NativeAlliedPursuit nativeAlliedPursuit(BattleAPI battle, CampaignFleetAPI player, Map<String, String> expected,
                                                  Set<CampaignFleetAPI> oldEmptyAllies) {
        try {
            return readNativeAlliedPursuit(battle, player, expected, oldEmptyAllies);
        } catch (RuntimeException | LinkageError unreadable) {
            return null;
        }
    }

    private NativeAlliedPursuit readNativeAlliedPursuit(BattleAPI battle, CampaignFleetAPI player,
                                                     Map<String, String> expected, Set<CampaignFleetAPI> oldEmptyAllies) {
        var current = battle == null ? null : battle.getPlayerSide();
        if (player == null || current == null || current.isEmpty() || current.size() > CoopEncounterTargetHolds.MAX_SUPPORTING + 1)
            return null;
        var side = Collections.newSetFromMap(new IdentityHashMap<CampaignFleetAPI, Boolean>());
        var fingerprints = new LinkedHashMap<String, String>();
        for (var fleet : current) {
            if (oldEmptyAllies.contains(fleet)) {
                if (!fleet.getFleetData().getMembersListCopy().isEmpty()) return null;
                continue;
            }
            if (fleet == null || !side.add(fleet)) return null;
            if (fleet == player) continue;
            if (!fleet.isAlive() || fleet.isDespawning() || !liveMobilePursuitFleet(fleet)
                    || !CoopPursuitDamage.hasOrdinaryNativeContext(fleet)) return null;
            String id = CoopBattleEngineReadings.mirrorCoopFleetId(fleet);
            if (!CoopEncounterTargetHolds.validId(id) || fingerprints.containsKey(id)) return null;
            if (CoopNativeAllyLoss.isFingerprint(expected.get(id))) {
                var snapshot = CoopNativeAllyLoss.read(fleet,
                        member -> npcMemberResolver.hostMemberId(id, fleet, member.getId()));
                if (snapshot.members().isEmpty()) return null;
                fingerprints.put(id, snapshot.fingerprint());
            } else {
                var ships = CoopPursuitDamage.read(fleet, member -> npcMemberResolver.hostMemberId(id, fleet, member.getId()));
                if (ships.isEmpty()) return null;
                fingerprints.put(id, CoopPursuitDamage.fingerprint(ships));
            }
        }
        return side.contains(player) ? new NativeAlliedPursuit(side, Map.copyOf(fingerprints)) : null;
    }

    private static boolean hasNativeAllies(BattleAPI battle) {
        var friendly = battle.getPlayerSide();
        return friendly != null && friendly.size() > 1;
    }

    private CoopNativeAllyLoss.Fleet bindNativeAlly(CoopDelegatedBattleCoordinator.Binding binding,
                                                    String id, String fingerprint) {
        var sector = Global.getSector();
        try {
            var primary = lookUpBattleFleet(sector, binding.target()).fleet();
            var actor = CoopGuestMirrorHandle.current(binding.authority());
            var ally = lookUpBattleFleet(sector, id).fleet();
            if (actor == null || !nearNativeWing(primary, ally) || !id.equals(ally.getId())
                    || ally.getContainingLocation().getEntityById(id) != ally || ally == actor
                    || ally.isPlayerFleet() || ally == sector.getPlayerFleet()
                    || CoopGuestMirrorHandle.allCurrent().containsValue(ally)
                    || ally.isHostileTo(actor) || actor.isHostileTo(ally)
                    || !ally.isHostileTo(primary) && !primary.isHostileTo(ally)
                    || !CoopPursuitDamage.hasOrdinaryNativeContext(primary)
                    || !CoopPursuitDamage.hasOrdinaryNativeContext(ally)) return null;
            var baseline = CoopNativeAllyLoss.read(ally, FleetMemberAPI::getId);
            if (baseline.members().isEmpty() || fingerprint != null && !fingerprint.equals(baseline.fingerprint())) return null;
            var held = hostNativeAllies.getOrDefault(binding.battleId(), Map.of()).get(id);
            if (held != null) return held.fleet == ally && held.baseline.equals(baseline) ? baseline : null;
            if (!encounterTargetHolds.hold(sector, "native-ally:" + binding.battleId(), id, ally)) return null;
            hostNativeAllies.computeIfAbsent(binding.battleId(), ignored -> new LinkedHashMap<>())
                    .put(id, new HeldNativeAlly(ally, baseline));
            return baseline;
        } catch (RuntimeException | LinkageError unreadable) {
            return null;
        }
    }

    private void captureNativeAllyBaselines() {
        nativeAllyPreparation = null;
        nativeAllyRound = null;
        nativeAllyReturn = null;
        nativeAllyReadback = null;
        if (delegated == null || !delegated.authority() || !delegated.binding().battleId().equals(localBattleId)) return;
        var sector = Global.getSector();
        var player = sector == null ? null : sector.getPlayerFleet();
        var battle = player == null ? null : player.getBattle();
        var side = battle == null ? null : battle.getPlayerSide();
        if (side == null || side.size() < 2 || side.size() > CoopEncounterTargetHolds.MAX_SUPPORTING + 1
                || side.stream().noneMatch(fleet -> fleet == player)) return;
        var allies = new LinkedHashMap<String, NativeAlly>();
        for (var fleet : side) {
            if (fleet == player) continue;
            try {
                if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || !liveMobilePursuitFleet(fleet)
                        || !CoopPursuitDamage.hasOrdinaryNativeContext(fleet)) continue;
                String id = CoopBattleEngineReadings.mirrorCoopFleetId(fleet);
                if (!CoopEncounterTargetHolds.validId(id) || localBattleNpcFleetIds.contains(id) || allies.containsKey(id)) continue;
                var baseline = CoopNativeAllyLoss.read(fleet, ship -> npcMemberResolver.hostMemberId(id, fleet, ship.getId()));
                if (baseline.members().isEmpty()) continue;
                allies.put(id, new NativeAlly(fleet, baseline));
                delegated.reportNativeAlly(localBattleId, id, baseline.fingerprint());
            } catch (RuntimeException | LinkageError unreadable) {
                CoopLog.debug(CoopBattleBridge.class, "Coop could not bind stock allied personnel at scene start");
            }
        }
        if (!allies.isEmpty()) nativeAllyRound = new NativeAllyRound(localBattleId, battle, Map.copyOf(allies));
    }

    private void captureNativeAllyLosses(InteractionDialogAPI dialog, EngagementResultAPI result) {
        var round = nativeAllyRound;
        if (result == null || round == null || delegated == null || !delegated.authority()
                || !round.round().equals(delegated.binding().battleId()) || round.battle() != dialogBattle(dialog)
                || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsRestoredPursuit()) return;
        try {
            var battle = round.battle();
            var friendly = battle.getPlayerSideSnapshot();
            var player = Global.getSector().getPlayerFleet();
            if (friendly == null || friendly.stream().noneMatch(fleet -> fleet == player)) return;
            var returned = result.didPlayerWin() ? result.getWinnerResult() : result.getLoserResult();
            if (returned == null || returned.getDestroyed() == null || returned.getDisabled() == null) return;
            var casualties = Collections.newSetFromMap(new IdentityHashMap<FleetMemberAPI, Boolean>());
            casualties.addAll(returned.getDestroyed());
            casualties.addAll(returned.getDisabled());
            var losses = new LinkedHashMap<String, Set<String>>();
            for (var entry : round.allies().entrySet()) {
                String id = entry.getKey();
                var ally = entry.getValue();
                if (friendly.stream().noneMatch(fleet -> fleet == ally.fleet())) continue;
                var ids = new LinkedHashSet<String>();
                boolean exact = true;
                for (var casualty : casualties) {
                    if (casualty == null || battle.getSourceFleet(casualty) != ally.fleet()) continue;
                    String member = npcMemberResolver.hostMemberId(id, ally.fleet(), casualty.getId());
                    if (!ally.baseline().members().containsKey(member) || !ids.add(member)) exact = false;
                }
                if (exact) losses.put(id, Set.copyOf(ids));
            }
            nativeAllyReturn = new NativeAllyReturn(dialog, result, round, Map.copyOf(losses));
        } catch (RuntimeException | LinkageError unreadable) {
            CoopLog.debug(CoopBattleBridge.class, "Coop could not verify the original allied casualty sources");
        }
    }

    /** Bind the root used by stock FleetEncounterContext immediately before native Continue. */
    public boolean prepareNativeStation(InteractionDialogAPI dialog) {
        if (service.role() != CoopConnectionRole.GUEST || delegated == null || !delegated.authority()
                || delegated.localStationBaseline() == null) return true;
        var initial = delegated.localStationBaseline();
        try {
            var sector = Global.getSector();
            var station = CoopStationAuthorityState.read(sector, initial.target());
            var battle = dialogBattle(dialog);
            var player = sector == null ? null : sector.getPlayerFleet();
            if (station != null && battle != null && player != null && initial.sameLayout(station.state())
                    && CoopStationFleetIdentity.encounterTarget(dialog) == station.fleet()
                    && battle.getNonPlayerSide().stream().anyMatch(fleet -> fleet == station.fleet())
                    && battle.getPlayerSide().stream().anyMatch(fleet -> fleet == player)
                    && battle.getPlayerSide().stream().noneMatch(fleet -> fleet == station.fleet())
                    && station.write(initial)) {
                guestStationRound = new GuestStationRound(delegated.binding().battleId(), dialog, battle,
                        station, initial);
                return true;
            }
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not prepare the original market station", failure);
        }
        queueBanner("联机：原版空间站的构型或状态已变化，无法进入本轮战斗。");
        delegated.reportFault("delegated native market station did not match the host baseline");
        return false;
    }

    private void witnessNativeStationReturn(InteractionDialogAPI dialog, EngagementResultAPI result) {
        var round = guestStationRound;
        if (round == null || result == null || round.dialog != dialog || round.battle != dialogBattle(dialog)
                || delegated == null || !delegated.authority() || !round.round.equals(delegated.binding().battleId())
                || sharedBattleTransition == null
                || !sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)) return;
        round.returning = result;
    }

    /** Capture original indexed status before a periodic host station display can replace guest wear. */
    public void observeNativePatrolMenu(InteractionDialogAPI dialog) {
        if (hostPatrol != null && hostPatrol.dialog == dialog && hostPatrol.returned) {
            var contact = hostPatrol;
            var choice = diktatEncounterChannel.readDiktatVictoryMenu(contact.round, dialogBattle(dialog), dialog);
            if (!choice.isEmpty()) diktatEncounterChannel.acceptDiktatVictoryMenu(contact.fleet.getId(), contact.encounter,
                    contact.round, session.localPlayerId(), choice);
            return;
        }
        if (diktatEncounterChannel == null || delegated == null || !delegated.authority()) return;
        String round = delegated.binding().battleId();
        delegated.reportPatrolMenu(round, diktatEncounterChannel.readDiktatVictoryMenu(round, dialogBattle(dialog), dialog));
    }

    public void reportNativeStationReadback(InteractionDialogAPI dialog, EngagementResultAPI result) {
        if (result != null && hostPatrol != null && hostPatrol.dialog == dialog && hostPatrol.result == result) {
            hostPatrol.returned = diktatEncounterChannel.retainHostPatrolReturn(hostPatrol.round, hostPatrol.battle, result);
            observeNativePatrolMenu(dialog);
        }
        if (diktatEncounterChannel != null && delegated != null && delegated.authority()) {
            var round = delegated.binding().battleId();
            delegated.reportPatrolDamage(round, diktatEncounterChannel.readDiktatReturn(round, dialogBattle(dialog), result));
            observeNativePatrolMenu(dialog);
        }

        var round = guestStationRound;
        if (round == null || result == null || round.dialog != dialog || round.returning != result) return;
        round.returning = null;
        try {
            var current = CoopStationAuthorityState.read(Global.getSector(), round.baseline.target());
            if (round.station.sameOriginal(current) && round.baseline.acceptsDamage(current.state()))
                round.after = current.state();
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.debug(CoopBattleBridge.class, "Coop could not read a surviving native market station");
        }
    }

    public void reportNativeAllyReadback(InteractionDialogAPI dialog, EngagementResultAPI result) {
        var pending = nativeAllyReturn;
        if (pending == null || pending.dialog() != dialog || pending.result() != result
                || delegated == null || !delegated.authority() || !pending.round().round().equals(delegated.binding().battleId())) return;
        nativeAllyReturn = null;
        nativeAllyRound = null;
        var changedAllies = new LinkedHashMap<String, String>();
        var unresolved = new LinkedHashSet<String>();
        for (var entry : pending.losses().entrySet())
            recordAllyReadback(pending.round(), entry.getKey(), entry.getValue(), changedAllies, unresolved);
        nativeAllyReadback = new NativeAllyReadback(pending.round(), Map.copyOf(changedAllies), Set.copyOf(unresolved));
    }

    private void recordAllyReadback(NativeAllyRound round, String id, Set<String> losses,
                                    Map<String, String> changed, Set<String> unresolved) {
        var ally = round.allies().get(id);
        try {
            var after = CoopNativeAllyLoss.read(ally.fleet(),
                    ship -> npcMemberResolver.hostMemberId(id, ally.fleet(), ship.getId()));
            var outcome = new CoopNativeAllyLoss.Outcome(after, losses);
            if (!outcome.agreesWith(ally.baseline()) || !delegated.reportNativeAllyOutcome(round.round(), id, outcome)) {
                unresolved.add(id);
                return;
            }
            if (outcome.destroyed()) changed.put(id, CoopNativeAllyLoss.terminalFingerprint(after));
            else if (!after.equals(ally.baseline())) changed.put(id, after.fingerprint());
        } catch (RuntimeException | LinkageError unreadable) {
            unresolved.add(id);
            CoopLog.debug(CoopBattleBridge.class, "Coop could not verify the native allied roster after return");
        }
    }

    private static boolean exactNativeOpponent(BattleAPI battle, CampaignFleetAPI primary) {
        return CoopRoundDefeatProof.sameSide(battle.getNonPlayerSide(), Set.of(primary))
                && battle.getPlayerSide().stream().noneMatch(ally -> ally == primary);
    }

    private static List<CampaignFleetAPI> liveNativeHostileWings(BattleAPI battle, CampaignFleetAPI primary,
                                                               List<CampaignFleetAPI> friendly) {
        var enemies = battle.getNonPlayerSide();
        if (primary == null || enemies == null || enemies.size() < 2
                || enemies.size() > CoopEncounterTargetHolds.MAX_SUPPORTING + 1
                || enemies.stream().noneMatch(fleet -> fleet == primary)
                || enemies.stream().anyMatch(enemy -> friendly.stream().anyMatch(ally -> ally == enemy))) return List.of();
        var wings = enemies.stream().filter(fleet -> fleet != primary).toList();
        return wings.size() == enemies.size() - 1 && wings.stream().allMatch(CoopBattleBridge::liveMobilePursuitFleet)
                ? wings : List.of();
    }

    public boolean blockSharedGuestSettlementOption(InteractionDialogAPI dialog,Object option) {
        if (guestPursuit.expired() && guestPursuit.blocks(dialog, dialogBattle(dialog), option)) return true;
        if (option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.FORCE_ENGAGE
                && (paidRound(dialog) && !forceReceipt(dialog)
                || service.role()==CoopConnectionRole.GUEST && guestPursuit.hasReturn()
                && guestPursuit.matchesEncounter(dialog,dialogBattle(dialog)) && !paidGuest(dialog))) return true;
        if (manualPursuit(option) && service.role()==CoopConnectionRole.GUEST && delegated!=null && delegated.authority()
                && CoopGuestForce.exists(CoopPursuitOrders.data(),delegated.binding().battleId())) return true;
        if(suppressCancelledNativeSettlement(dialog))return true;
        if(pendingNativeSeal!=null&&pendingNativeSeal.dialog()==dialog)return true;
        if (dialog!=null && rewards!=null && service.role()==CoopConnectionRole.GUEST && !localBattleActive
                && option instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId
                && rewards.awaitingNativeSettlement(rewardPermit(dialog),option)) {
            queueBanner("联机：房主尚未确认本轮返回和战损，保留原战果。确认后可继续结算。");
            return true;
        }
        // Seal a remote initiator's decision before the first click, not one advance() later.
        if(service.role()==CoopConnectionRole.HOST)refreshEncounterContinuation(dialog);
        if(continuation!=null&&continuation.blocks(dialog))return true;
        if (service.role() == CoopConnectionRole.HOST && CoopEncounterContinuation.isPursuitDecision(option)
                && !(option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LET_THEM_GO
                    && dialog!=null && dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper w && w.settlementOnly())) {
            if (hostedTransfer!=null || sharedBattleTransition!=null && sharedBattleTransition.returnedVictory()
                    && followsKnownEncounter(dialog) && CoopPursuitOrders.chosen(CoopPursuitOrders.data(),sharedBattleTransition.battleId())) {
                queueBanner("追击决定已经登记，不能重复操作。");
                return true;
            }
            String owner=encounterInitiator(dialog);
            if(!owner.isBlank()&&!owner.equals(session.localPlayerId())&&(continuation==null||!continuation.executingRemoteChoice())){
                queueBanner("联机：请等待战斗发起者选择追击或结束交战。");return true;
            }
        }
        if(delegated!=null&&delegated.faulted())return true;
        if(localBattleActive || !(option instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId))return false;
        return onSharedGuestSettlement(dialog,null);
    }

    private coop.rewards.CoopSharedRewardService rewards;
    private BattleAPI recoveryBattle;
    private String pilotRound="", pilotMember="";
    private void observeNativePilot(CombatEngineAPI engine,String round) {
        if (!round.equals(pilotRound)) {pilotRound=round;pilotMember="";}
        if (!pilotMember.isEmpty() || recoveryBattle==null || !round.equals(recoveryRound)) return;
        var fleet=Global.getSector().getPlayerFleet();
        for (var ship:engine.getShips()) {
            if (ship==null || ship.getOwner()!=0 || ship.isFighter() || ship.isDrone() || ship.isShuttlePod()
                    || ship.isStationModule() || ship.getParentStation()!=null) continue;
            String foreign=combatEntityMapper.entityIdForRemoteOwner(ship);
            if (foreign!=null && !foreign.isBlank()) continue;
            var member=ship.getFleetMember();
            if (member!=null && member.getId()!=null && !member.getId().isBlank()
                    && member.getId().equals(ship.getFleetMemberId()) && recoveryBattle.getSourceFleet(member)==fleet) {
                pilotMember=member.getId();
                break;
            }
        }
    }
    private String recoveryRound="";
    private String selectionRound="";
    private List<String> selectionAudit=List.of();
    private java.util.function.Consumer<CoopMessages.Message> rewardLossHandler=message->{};
    public void setRewardLossHandler(java.util.function.Consumer<CoopMessages.Message> handler){rewardLossHandler=Objects.requireNonNull(handler);}
    private void bindAuthorityRecoveryRound(){
        if(sharedBattleTransition==null||!isBattleAuthority())return;
        String round=sharedBattleTransition.battleId();if(round.equals(recoveryRound))return;
        var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();var battle=fleet==null?null:fleet.getBattle();if(battle==null)return;
        var players=new LinkedHashSet<>(sharedBattleTransition.committedParticipantPlayerIds());players.add(sharedBattleTransition.authorityPlayerId());
        String permit=delegated!=null&&delegated.authority()?delegated.binding().permit():"";
        if (service.role() == CoopConnectionRole.HOST) {
            recordCommittedRound(round, pursuitParent, encounterInitiatorOrLocal(sharedEncounterInitiator),
                    sharedBattleTransition.authorityPlayerId(), players, sharedTransitionNpcFleetIds);
            coop.career.CoopInvasionOrbitalLink.bind(sector,battle,round,session.localPlayerId());
        }
        rewardService().bindRecoveryEncounter(battle,round,players,permit,delegated!=null&&delegated.authority()?delegated.inheritedScene():!pursuitParent.isBlank());
        recoveryBattle=battle;recoveryRound=round;
        var effective=sharedBattleTransition.committedRound().rewardPlayers();
        for (String id:players) if (!effective.contains(id)) rewardService().markUnusedSeat(battle,round,id);
    }
    public coop.career.CoopEncounterRounds.Round committedRound(String encounterId, String roundId) {
        var sector = Global.getSector();
        if (sector == null) return null;
        var round = coop.career.CoopEncounterRounds.get(sector.getPersistentData(), roundId);
        return round != null && round.encounter().equals(encounterId) ? round : null;
    }

    private void recordCommittedRound(String round, String parent, String initiator, String authority,
                                      Set<String> players, java.util.Collection<String> targets) {
        var sector = Global.getSector();
        if (sector == null || sector.getPersistentData() == null) return;
        var committed = coop.career.CoopEncounterRounds.seal(sector.getPersistentData(), round, parent, initiator,
                authority, players, targets);
        captureMilestoneRosters(sector,committed);
    }

    private void freezeMilestones(String round,Set<String> effective) {
        var sector=Global.getSector();
        if(coop.career.NexBattleMilestones.active(sector))
            coop.career.NexBattleMilestones.participation(sector.getPersistentData(),round,effective);
    }
    private void captureMilestoneRosters(SectorAPI sector,coop.career.CoopEncounterRounds.Round round) {
        try {
            coop.career.NexBattleMilestones.open(sector,round,id -> lookUpBattleFleet(sector,id).fleet());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,"Could not capture the original milestone enemy roster",ex);
        }
    }

    private void settleCampaignReturn(SectorAPI sector,String round,String authority,boolean victory) {
        try {
            if (sector != null) coop.career.CoopEncounterRounds.recordReturnOutcome(sector.getPersistentData(), round, authority, victory);
            coop.career.NexBattleMilestones.returnSettled(sector,round,authority,victory);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,"Could not settle the original campaign milestones",ex);
        }
    }

    private static BattleAPI recoveryDialogBattle(InteractionDialogAPI dialog){return dialog!=null&&dialog.getPlugin()!=null&&dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c?c.getBattle():null;}

    private boolean rewardValidationWaiting;private long nextRewardValidationNoticeAt;
    private final Map<BattleAPI,Set<String>> rewardParticipants=new IdentityHashMap<>();
    private CoopDelegatedBattleCoordinator delegated;

    public void observeDelegatedDrop(String sourceSession, String player, String lease, long until) {
        if (hostedTransfer!=null) hostedTransfer.drop(sourceSession,player,lease,until);
        if (participation!=null && participation.owns(sharedBattleTransition))
            participation.lost(sourceSession,player,lease,until);
        if (service.role()==CoopConnectionRole.HOST) continuation().observeDrop(sourceSession,player,lease,until);
        if (delegated != null) delegated.observeDrop(sourceSession, player, lease, until);
    }

    private final CoopEncounterTargetHolds encounterTargetHolds = new CoopEncounterTargetHolds();
    private record RestoredPursuitAttempt(String session,String proof,String target,
          coop.career.CoopRecoveryOnly.Stage parent,InteractionDialogAPI dialog,long opened) {}
    private RestoredPursuitAttempt restoredPursuitAttempt;
    private CoopBattleReturnAnchor delegatedAnchor;
    private CoopBattleReturnAnchor sharedJoinAnchor;
    private void restoreSharedJoinAnchor() {
        if(sharedJoinAnchor!=null){sharedJoinAnchor.restore();sharedJoinAnchor=null;}
    }
    private boolean delegatedSceneHold,delegatedPriorPause;
    private boolean delegatedDispatch;
    public boolean isBattleAuthority(){return delegated!=null&&delegated.binding()!=null?delegated.authority():service.role()==CoopConnectionRole.HOST;}
    private boolean isBattleReplica(){return delegated!=null&&delegated.binding()!=null?delegated.replica():service.role()==CoopConnectionRole.GUEST;}
    private void applyRemoteZigguratVictory(CoopDelegatedBattleCoordinator.Binding binding) {
        var sector = Global.getSector();
        if (sector == null || coop.career.CoopEncounterRounds.defeat(
                sector.getPersistentData(), binding.battleId(), binding.target()) == null) return;
        try {
            coop.career.CoopZigguratVictory.applyRemote(sector, binding.battleId(), binding.target(),
                    lookUpBattleFleet(sector, binding.target()).fleet());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop native Black Site victory readback pending", ex);
        }
    }
    private CoopDelegatedBattleCoordinator delegation(){
        if(delegated==null)delegated=new CoopDelegatedBattleCoordinator(service,session,clock,new CoopDelegatedBattleCoordinator.Hooks(){
            public boolean busy(){return localBattleActive||sharedTransitionActive()||pendingEngage!=null||cancelledDelegatedScene!=null&&!cancelledDelegatedScene.returned;}
            public String authorize(String target,String producer,Set<String> players,String battle){return rewardService().authorizeSharedBattle(target,producer,players,battle);}
            public void solo(String target,String player,long request){String permit=rewardService().authorizeBattle(target,player,Set.of(player));service.sendToPeerIfConnected(player,CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),clock.getAsLong(),true,target,request,true,permit));}
            public void activate(CoopDelegatedBattleCoordinator.Binding b){activateDelegatedBattle(b);}
            public void notice(String reason){queueBanner("联机："+reason);}
            public void participation(String permit,String battle,Map<String,String> ships) {
                rewardService().freezeParticipation(permit,battle,ships);
                CoopLog.info(getClass(),"Coop deployment SEALED battle="+battle+" permit="+permit+" ships="+ships);
                freezeMilestones(battle,ships.keySet());
            }
            public void committed(String permit,Set<String> players){rewardService().sealBattleParticipants(permit,players);}
            public void roundCommitted(CoopDelegatedBattleCoordinator.Binding b, String parent, Set<String> players, Set<String> wings) {
                var targets = new LinkedHashSet<>(wings);
                targets.add(b.target());
                recordCommittedRound(b.battleId(), parent, b.authority(), b.authority(), players, targets);
                captureCommerceRosters(b);
                try {
                    var sector=Global.getSector();
                    if (sector!=null && !b.authority().equals(session.localPlayerId())) {
                        var opponents=new LinkedHashMap<String,CampaignFleetAPI>();
                        for (String id:targets) opponents.put(id,lookUpBattleFleet(sector,id).fleet());
                        coop.career.CoopCareerIntel.pirateProtectionBattle(sector,b.battleId(),b.authority(),opponents);
                    }
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopBattleBridge.class,"Could not capture original pirate protection battle",ex);
                }
                rewardService().authorizeStockRewardWings(b.permit(), wings);
                try {
                    coop.career.CoopAcademyProbe.bindEarlyScavengerCombat(Global.getSector(), b.battleId(), b.authority(), b.target());
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopBattleBridge.class, "Coop could not snapshot the original probe scavenger at battle commitment", ex);
                }
                coop.career.CoopInvasionOrbitalLink.bindDelegated(Global.getSector(), b.battleId(), b.authority(), b.target());
                rewardService().sealDelegatedBountyTarget(b.battleId(),b.authority(),b.target());
                rememberCommissionTarget(b);
            }
            public boolean attachActivePursuitWings(CoopDelegatedBattleCoordinator.Binding binding, Set<String> wings) {
                var sector = Global.getSector();
                if (sector == null || !coop.career.CoopEncounterRounds.includePursuitWings(sector.getPersistentData(),
                        binding.battleId(), binding.authority(), binding.target(), wings)) return false;
                rewardService().authorizeStockRewardWings(binding.permit(), wings);
                captureMilestoneRosters(sector,coop.career.CoopEncounterRounds.get(sector.getPersistentData(),binding.battleId()));
                captureCommerceRosters(binding);
                return true;
            }

            public void roundPursuitWingCasualties(CoopDelegatedBattleCoordinator.Binding binding, String wing, Set<String> members) {
                var sector = Global.getSector();
                if (sector != null && sector.getClock() != null)
                    coop.career.CoopEncounterRounds.confirmCasualties(sector.getPersistentData(), binding.battleId(),
                            binding.authority(), wing, sector.getClock().getTimestamp(), members);
            }

            public void roundPursuitWingSettlement(CoopDelegatedBattleCoordinator.Binding binding, String wing) {
                var sector = Global.getSector();
                if (sector != null)
                    coop.career.CoopEncounterRounds.settleCasualtyReturn(sector.getPersistentData(), binding.battleId(),
                            binding.authority(), wing);
            }

            public Set<String> commissionRoster(String player) { return commissionRoster.apply(player); }
            public boolean killTermsReady(CoopDelegatedBattleCoordinator.Binding b) {
                var data=Global.getSector().getPersistentData();
                return !CoopWorldEvidence.known(data,b.battleId()) ||
                        coop.career.CoopDelegatedRewardBasis.ready(data,b.battleId(),b.target(),b.authority(),
                                session.localPlayerId(),b.permit());
            }
            public void roundTargetKills(CoopDelegatedBattleCoordinator.Binding b, Map<String, CoopBattleEntityId> evidence) {
                if (CoopWorldEvidence.known(Global.getSector().getPersistentData(),b.battleId())) {
                    coop.career.CoopDelegatedRewardBasis.record(Global.getSector(),b.battleId(),b.target(),b.authority(),
                            session.localPlayerId(),b.permit(),evidence);
                    return;
                }
                coop.career.CoopCommissionBattleRewards.recordDelegated(Global.getSector(), b.battleId(), b.target(),
                        commissionTargets.get(b.battleId()), session.localPlayerId(), evidence);
            }
            public void roundTargetDefeated(CoopDelegatedBattleCoordinator.Binding b){
                rewardService().recordDelegatedBountyDefeat(b.battleId(),b.authority(),b.target());
                coop.career.CoopPatherBaseBounty.witness(Global.getSector(), session.localPlayerId(),
                        b.battleId(), b.authority(), b.target());
            }
            public void roundTargetCasualties(CoopDelegatedBattleCoordinator.Binding b,Set<String> members){
                rewardService().recordDelegatedBountyCasualties(b.battleId(),b.authority(),b.target(),members);
                try {
                    if (CoopWorldEvidence.known(Global.getSector().getPersistentData(),b.battleId()))
                        coop.career.CoopDelegatedRewardBasis.witness(Global.getSector(),b.battleId(),b.target(),
                                b.authority(),session.localPlayerId(),b.permit());
                } catch (RuntimeException | LinkageError unavailable) {
                    CoopLog.warn(CoopBattleBridge.class,"Delegated kill evidence pending",unavailable);
                }
                coop.career.CoopGuestMilitaryBounty.recordWinningCasualty(Global.getSector(), session.localPlayerId(),
                        b.battleId(), b.authority(), b.target());
                coop.career.CoopVanillaRemnantBounty.witnessCasualty(Global.getSector(), session.localPlayerId(),
                        b.battleId(), b.authority(), b.target());
                applyRemoteZigguratVictory(b);
            }
            public void roundSettlementReady(CoopDelegatedBattleCoordinator.Binding b){
                rewardService().settleDelegatedBountyDefeat(b.battleId(),b.authority(),b.target());
                try {
                    coop.career.CoopCareerIntel.settlePirateProtectionBattle(Global.getSector(),b.battleId(),b.authority());
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopBattleBridge.class,"Could not settle original pirate protection battle",ex);
                }
                coop.career.NexGuestMobileBounties.reconcile(Global.getSector(), b.battleId());
                applyRemoteZigguratVictory(b);
            }
            public void roundMilestonesReady(CoopDelegatedBattleCoordinator.Binding binding,boolean victory) {
                settleCampaignReturn(Global.getSector(),binding.battleId(),binding.authority(),victory);
            }
            public void roundMilestoneLosses(String battle,String authority,String target,Set<String> members) {
                coop.career.CoopCommerceRetaliation.delegatedLosses(Global.getSector(),battle,authority,target,members);
                coop.career.NexBattleMilestones.delegatedLosses(Global.getSector(),battle,authority,target,members);
            }
            public coop.campaign.CoopStockDerelictWake.DelegatedReceipt nativeDerelictTerminal(
                    CoopDelegatedBattleCoordinator.Binding b, Set<String> casualties) {
                return coop.campaign.CoopStockDerelictWake.recordDelegatedHost(Global.getSector(), session.localPlayerId(),
                        b.authority(), b.battleId(), b.target(), casualties);
            }
            public boolean nativeDerelictProof(coop.campaign.CoopStockDerelictWake.DelegatedReceipt proof) {
                return coop.campaign.CoopStockDerelictWake.hostConfirmed(Global.getSector(), proof);
            }
            public void nativeDerelictSettled(coop.campaign.CoopStockDerelictWake.DelegatedReceipt proof) {
                coop.campaign.CoopStockDerelictWake.confirmGuest(Global.getSector(), proof);
            }
            public void roundNativeBountyWin(CoopDelegatedBattleCoordinator.Binding b) {
                coop.career.CoopGuestMilitaryBounty.confirmWinningReturn(Global.getSector(), session.localPlayerId(),
                        b.battleId(), b.authority(), b.target());
                coop.career.CoopVanillaRemnantBounty.completeWinningReturn(Global.getSector(), session.localPlayerId(),
                        b.battleId(), b.authority(), b.target(),
                        (mission, players) -> rewardService().pinRegisteredMilitaryBounty(mission, b.battleId(), players));
            }
            public boolean cancelScene(CoopDelegatedBattleCoordinator.Binding binding){return cancelUncommittedDelegatedScene(binding);}
            public boolean leaveAfterAuthorityExpiry(CoopDelegatedBattleCoordinator.Binding binding) {
                return leaveDelegatedScene(binding, CoopDelegatedExit.AUTHORITY_EXPIRED);
            }
            public void cancelledPeer(String battle,String player){clearCancelledPeerPresence(battle,player);}
            public void returningWithdrawn(Set<String> players){if(sharedBattleTransition!=null)for(String player:players)sharedBattleTransition.withdrawParticipant(player,clock.getAsLong());}
            public void leasesChanged(CoopDelegatedBattleCoordinator.Binding prior,CoopDelegatedBattleCoordinator.Binding current,Set<String> available,Set<String> withdrawn){
                if(sharedBattleTransition==null||!sharedBattleTransition.battleId().equals(current.battleId()))return;
                for(String id:withdrawn)sharedBattleTransition.withdrawParticipant(id,clock.getAsLong());
                if(sharedBattleTransition.phase()==CoopBattleTransition.Phase.ABORTED&&!localBattleActive){delegated.localClosed();detachAbandonedDelegatedMenu(current);cancelPendingSharedEngage();}
                boolean authorityRenewed=!Objects.equals(prior.leases().get(prior.authority()),current.leases().get(current.authority()));
                if(authorityRenewed){
                    pauseAcknowledged.clear();pauseRequired.addAll(current.replicas());pauseSent.clear();
                    if(combatStreams.server()!=null)combatStreams.server().requireBaselines(clock.getAsLong());
                    if(combatStreams.client()!=null){combatStreams.client().discardPausedInput();combatStreams.client().overloaded("same authority connection renewed; fresh baseline required");}
                    combatInputCollector.releaseControls();inputRedundancy.clear();
                    if(current.authority().equals(session.localPlayerId())&&sharedBattleTransition.phase().committedOpen()&&matchesCommittedScene(ownedDelegatedCombatEngine()))sendTransitionAction(CoopMessages.BattleTransitionAction.COMMIT,"same original authority native scene retained after authenticated renewal");
                    if(!current.authority().equals(session.localPlayerId())){combatPause=new CoopCombatPauseState();pendingCombatPause=null;}
                }
                if(current.authority().equals(session.localPlayerId())){
                    var leases=delegated.replicaLeases();
                    if(combatStreams.server()!=null)combatStreams.server().recipients(leases,clock.getAsLong());
                    invalidateUnavailableCombatInputs(leases);
                }
            }
            public void control(CoopMessages.Message message){boolean old=delegatedDispatch;delegatedDispatch=true;try{handle(message);}finally{delegatedDispatch=old;}}
            public boolean permitMatches(CoopDelegatedBattleCoordinator.Binding b,boolean ready) {
                return rewardService().verifiedBattlePermit(b.permit(),b.battleId(),b.target(),b.authority(),b.players(),ready);
            }
            public void settled(String permit){rewardService().commitBattleSettlement(permit);}
            public boolean conflictsWithHost(String target,Set<String> players) {
                return hostedClaim(target,players);
            }
            public String missionVersion(String kind,String target,String encounter,String battle,String actor,boolean arm) {
                var sector=Global.getSector();
                if (sector==null || encounterTargetHolds.heldByAnother(encounter,target)) return "";
                if ("DIKTAT".equals(kind)) return diktatEncounterChannel==null?""
                        :diktatEncounterChannel.delegatedPatrolVersion(target,encounter,battle,actor);
                if (!"ARCHIVE".equals(kind)) return "";
                var fleet=coop.career.CoopKallichorePatrol.originalPursuit(sector,target);
                if (fleet==null || lookUpBattleFleet(sector,target).fleet()!=fleet) return "";
                String id=coop.career.CoopKallichorePatrol.delegatedIdentity(sector,target,actor,arm);
                String version=worldVersion(target,encounter);
                return id.isBlank() || version.isBlank() ? "" : coop.handshake.CoopChecksum.sha256Text(id+version);
            }
            public boolean verifyPatrol(CoopBattleResult result,String target,String encounter,String receipt) {
                return diktatEncounterChannel!=null && holdsDiktatHandoverTarget(target)
                        && !encounterTargetHolds.heldByAnother(encounter,target)
                        && diktatEncounterChannel.verifyPatrolReceipt(result,target,encounter,receipt);
            }
            public void finishPatrol(String encounter) {
                if (diktatEncounterChannel!=null) diktatEncounterChannel.releaseDiktatEncounter(encounter);
            }
            public boolean missionJournal() {return true;}
            public boolean stationJournal() {return worldWriter!=null;}
            private String previousObservation="";
            private String observeTarget(String target,String encounter,CoopWorldEvidence.Observation view){
                String message="Coop target proof encounter="+encounter+" target="+target+" version="+view.version()+" "+view.detail();
                if(!message.equals(previousObservation)){
                    previousObservation=message;
                    CoopLog.info(CoopBattleBridge.class,message);
                }
                return view.version();
            }
            public String worldVersion(String target,String encounter) {
                var sector=Global.getSector();
                if (sector!=null && target.startsWith(CoopStationFleetIdentity.PREFIX)) {
                    if (encounterTargetHolds.heldByAnother(encounter,target)) return "";
                    return CoopStationProof.version(CoopStationAuthorityState.read(sector,target));
                }
                if(sector==null||target.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX))
                    return observeTarget(target,encounter,CoopWorldEvidence.Observation.held("NO_CONTEXT"));
                if(holdsDiktatHandoverTarget(target)||encounterTargetHolds.heldByAnother(encounter,target))
                    return observeTarget(target,encounter,CoopWorldEvidence.Observation.held("OTHER_HOLD"));
                var ref=lookUpBattleFleet(sector,target);
                if(ref.unreadable())return observeTarget(target,encounter,CoopWorldEvidence.Observation.held("LOOKUP"));
                if(ref.fleet()!=null&&!target.equals(ref.fleet().getId()))
                    return observeTarget(target,encounter,CoopWorldEvidence.Observation.held("MISMATCH"));
                var view=CoopWorldEvidence.inspect(ref.fleet());
                observeTarget(target,encounter,view);
                return encounterTargetHolds.compareHeld(encounter,target,ref.fleet(),view);
            }
            public CoopWorldEvidence.Observation pinned(String target,String encounter) {
                return encounterTargetHolds.pinned(encounter,target);
            }
            public Map<String,Runnable> witnessedEffects(CoopBattleResult result) {
                var steps=new java.util.LinkedHashMap<String,Runnable>();
                steps.put("patrol",()->patrolCallback.accept(result));
                steps.put("solo",()->rewardService().reconciledSoloStock(result));
                steps.put("scavenger",()->coop.career.CoopAcademyProbe.reconciledScavengerCombat(Global.getSector(),result));
                steps.put("orbital",()->coop.career.CoopInvasionOrbitalLink.reconciledDelegatedCampaign(Global.getSector(),result));
                steps.put("reconciled",()->rewardService().reconciledBounty(result));
                steps.put("statistics",()->statsCallback.accept(result));
                return steps;
            }
            public Map<String,Runnable> returnEffects(CoopDelegatedBattleCoordinator.Binding b,boolean win) {
                var steps=new java.util.LinkedHashMap<String,Runnable>();
                steps.put("settlement",()->rewardService().settleDelegatedBountyDefeat(b.battleId(),b.authority(),b.target()));
                steps.put("pirate",()->coop.career.CoopCareerIntel.settlePirateProtectionBattle(Global.getSector(),b.battleId(),b.authority()));
                steps.put("mobile",()->coop.career.NexGuestMobileBounties.reconcile(Global.getSector(),b.battleId()));
                steps.put("ziggurat",()->applyRemoteZigguratVictory(b));
                if (win) {
                    steps.put("military",()->coop.career.CoopGuestMilitaryBounty.confirmWinningReturn(Global.getSector(),
                            session.localPlayerId(),b.battleId(),b.authority(),b.target()));
                    steps.put("remnant",()->coop.career.CoopVanillaRemnantBounty.completeWinningReturn(Global.getSector(),
                            session.localPlayerId(),b.battleId(),b.authority(),b.target(),
                            (mission,players)->rewardService().pinRegisteredMilitaryBounty(mission,b.battleId(),players)));
                }
                return steps;
            }
            public boolean resumeOriginalPatrol(CoopBattleResult result,String target){
                return target.equals(applyWitnessedPatrol(result));
            }
            public boolean applyWitnessed(CoopBattleResult result) {
                return worldWriter!=null && worldWriter.test(result);
            }
            public boolean holdTarget(String encounter, String target) {
                var sector = Global.getSector();
                if (holdsDiktatHandoverTarget(target) && (diktatEncounterChannel == null
                        || !diktatEncounterChannel.attachedDiktatPatrol(target))) return false;
                var fleet = target.startsWith(CoopStationFleetIdentity.PREFIX)
                        ? CoopStationFleetIdentity.resolve(sector, target)
                        : lookUpBattleFleet(sector, target).fleet();
                return encounterTargetHolds.hold(sector, encounter, target, fleet);
            }
            public boolean validInitialTarget(String encounter,String target) {
                var sector=Global.getSector();
                var fleet=target.startsWith(CoopStationFleetIdentity.PREFIX)
                        ? CoopStationFleetIdentity.resolve(sector,target) : lookUpBattleFleet(sector,target).fleet();
                return encounterTargetHolds.validInitial(sector,encounter,target,fleet);
            }
            public boolean requiresPatrolOrder(String target) { return holdsDiktatHandoverTarget(target); }
            public boolean requestedSoloEncounter(String target, long request) {
                return service.role() == CoopConnectionRole.GUEST && !requestedGuestFleetId.isEmpty()
                        && requestedGuestFleetId.equals(target) && requestedGuestInviteSeq == request;
            }
            public String preparePatrol(String encounter, String round, String authority, String target) {
                if (diktatEncounterChannel == null) return holdsDiktatHandoverTarget(target) ? null : "";
                return diktatEncounterChannel.prepareDiktatEncounter(encounter, round, authority, target);
            }
            public void releasePatrol(String round) {
                if (diktatEncounterChannel != null) diktatEncounterChannel.releaseDiktatProjection(round);
            }
            public boolean installPatrol(CoopDelegatedBattleCoordinator.Binding binding, String baseline) {
                return installPatrolScene(binding.target(), binding.battleId(), binding.authority(), baseline);
            }
            public boolean acceptPatrolDamage(CoopDelegatedBattleCoordinator.Binding binding, String encounter, String damage) {
                return diktatEncounterChannel != null && diktatEncounterChannel.acceptDiktatRound(binding.target(),
                        encounter, binding.battleId(), binding.authority(), damage);
            }
            public boolean acceptPatrolMenu(CoopDelegatedBattleCoordinator.Binding binding, String encounter, String menu) {
                return diktatEncounterChannel != null && diktatEncounterChannel.acceptDiktatVictoryMenu(binding.target(),
                        encounter, binding.battleId(), binding.authority(), menu);
            }
            public boolean patrolRoundApplied(CoopDelegatedBattleCoordinator.Binding binding) {
                return diktatEncounterChannel != null && diktatEncounterChannel.diktatRoundApplied(binding.target(),binding.battleId());
            }
            public CoopStationAuthorityState.Anchor captureStationBaseline(String encounter, String target) {
                if (!target.startsWith(CoopStationFleetIdentity.PREFIX)) return null;
                var sector = Global.getSector();
                var original = CoopStationAuthorityState.read(sector, target);
                if (original != null && encounterTargetHolds.owns(sector, original.fleet())
                        && !encounterTargetHolds.heldByAnother(encounter, target)) {
                    if (!encounterTargetHolds.suspendStationRepairs(sector, encounter, original))
                        throw new IllegalStateException("could not suspend repairs on the held stock station");
                    rememberPreEngageStationMarket(original.state().target());
                    return original;
                }
                return null;
            }
            public boolean holdPursuitWings(CoopDelegatedBattleCoordinator.Binding binding, String encounter, Set<String> wingIds) {
                var sector = Global.getSector();
                var primary = lookUpBattleFleet(sector, binding.target()).fleet();
                if (primary == null || !coop.career.NativeDiktatVictory.pursuitContext(primary, binding.target(), binding.battleId(), false)) return false;
                var expected = new LinkedHashMap<String, CampaignFleetAPI>();
                for (String id : wingIds) {
                    if (holdsDiktatHandoverTarget(id)) return false;
                    var wing = lookUpBattleFleet(sector, id).fleet();
                    if (!nearNativeWing(primary, wing) || !CoopPursuitDamage.hasOrdinaryNativeContext(wing)
                            || CoopGuestMirrorHandle.allCurrent().containsValue(wing) || expected.containsValue(wing)) return false;
                    expected.put(id, wing);
                }
                return encounterTargetHolds.holdSupportingFleets(sector, encounter, expected);
            }
            public boolean holdNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id, String fingerprint) {
                return bindNativeAlly(binding, id, fingerprint) != null;
            }
            public CoopNativeAllyLoss.Fleet prepareNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id) {
                return bindNativeAlly(binding, id, null);
            }
            public void nativeAllyPrepared(CoopDelegatedBattleCoordinator.Binding binding, String id,
                                           CoopNativeAllyLoss.Fleet baseline) {
                var preparation = nativeAllyPreparation;
                if (!localBattleActive && preparation != null && preparation.round.equals(binding.battleId()))
                    preparation.accept(id, baseline);
            }
            public CoopNativeAllyLoss.Fleet readRestoredNativeAlly(String actor, CoopNativeAllyPreparation.RestoredQuery query) {
                return CoopEncounterTargetHolds.restoredNativeAllyState(Global.getSector(), session.sessionId(),
                        session.localPlayerId(), actor, query, clock.getAsLong());
            }
            public void restoredNativeAllyReceived(CoopNativeAllyPreparation.RestoredQuery query, CoopNativeAllyLoss.Fleet state) {
                var preparation = restoredNativeAllyPreparation;
                if (preparation != null) preparation.accept(query, state, clock.getAsLong());
            }
            public boolean applyNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id, CoopNativeAllyLoss.Outcome outcome) {
                var registered = hostNativeAllies.getOrDefault(binding.battleId(), Map.of()).get(id);
                if (registered == null) return false;
                try {
                    var fleet = registered.fleet;
                    if (!fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                            || fleet.getContainingLocation().getEntityById(id) != fleet
                            || !encounterTargetHolds.owns(Global.getSector(), fleet)
                            || encounterTargetHolds.heldByAnother("native-ally:" + binding.battleId(), id)
                            || !outcome.agreesWith(registered.baseline)
                            || !registered.applying && !registered.baseline.equals(CoopNativeAllyLoss.read(fleet, FleetMemberAPI::getId)))
                        return false;
                    registered.applying = true;
                    return outcome.destroyed() ? registered.terminal.apply(fleet, registered.baseline, outcome)
                            : CoopNativeAllyLoss.reconcile(fleet, registered.baseline, outcome);
                } catch (RuntimeException | LinkageError failure) {
                    CoopLog.warn(CoopBattleBridge.class, "Coop could not reconcile the held native ally", failure);
                    return false;
                }
            }
            public void releaseNativeAllies(CoopDelegatedBattleCoordinator.Binding binding) {
                hostNativeAllies.remove(binding.battleId());
                encounterTargetHolds.release("native-ally:" + binding.battleId(), clock.getAsLong());
            }
            public boolean holdRestoredTarget(CoopEncounterTargetHolds.PursuitOption option,String owner) {
                var sector=Global.getSector();
                var fleet=lookUpBattleFleet(sector,option.target()).fleet();
                var wings = encounterTargetHolds.wingsFor(sector, option);
                if (holdsDiktatHandoverTarget(option.target()) && (diktatEncounterChannel == null
                        || !diktatEncounterChannel.canResumeDiktatPatrol(option.target(), option.encounter(),
                                option.round(), owner, fleet))) return false;
                return nearRestoredTarget(CoopGuestMirrorHandle.current(owner),fleet)
                        && wings.stream().allMatch(wing -> nearNativeWing(fleet, wing) && !holdsDiktatHandoverTarget(wing.getId()))
                        &&encounterTargetHolds.adopt(sector,session.sessionId(),session.localPlayerId(),owner,
                            option,fleet,clock.getAsLong());
            }
            public void commitRestoredTarget(CoopEncounterTargetHolds.PursuitOption option){
                encounterTargetHolds.commitAdopted(option.target(),option.id());
            }
            public void releaseTargets(String encounter){
                if (diktatEncounterChannel != null) diktatEncounterChannel.releaseDiktatEncounter(encounter);
                encounterTargetHolds.release(encounter, clock.getAsLong());
                try {
                    coop.career.CoopCareerIntel.releasePirateProtectionEncounter(Global.getSector(),encounter);
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopBattleBridge.class,"Could not release original pirate protection witnesses",ex);
                }
            }
            public void recoverableSurvivor(CoopDelegatedBattleCoordinator.Binding b,String encounter,Set<String> roster,long expires){
                encounterTargetHolds.rememberSurvivor(encounter,b.target(),b.battleId(),session.sessionId(),
                        session.localPlayerId(),b.authority(),roster,clock.getAsLong(),expires);
            }
            public boolean recoverablePartialSurvivor(CoopDelegatedBattleCoordinator.Binding b,String encounter,
                                                      CoopPursuitDamage damage,long expires){
                return encounterTargetHolds.rememberPartialSurvivor(encounter,b.target(),b.battleId(),session.sessionId(),
                        session.localPlayerId(),b.authority(),damage,clock.getAsLong(),expires);
            }
            public boolean recoverablePair(CoopDelegatedBattleCoordinator.Binding b, String encounter,
                                           CoopPursuitPair pair, long expires) {
                return encounterTargetHolds.rememberPair(encounter, b.target(), b.battleId(), session.sessionId(),
                        session.localPlayerId(), b.authority(), pair, clock.getAsLong(), expires);
            }
            public void abandonSavedSurvivor(String encounter){encounterTargetHolds.forgetSurvivor(encounter);}
            public void fault(String reason){fault(delegated!=null&&delegated.binding()!=null?delegated.binding().battleId():"",reason);}
            public void fault(String battle,String reason){
                boolean same=sharedBattleTransition!=null&&battle.equals(sharedBattleTransition.battleId());
                if(sharedTransitionActive()&&!same)return;
                if(!same||!sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)){
                    if(sharedTransitionActive())abortSharedTransition("delegated preparation cancelled: "+reason);
                    else cancelPendingSharedEngage();
                    requestedGuestFleetId="";clearPendingPreEngage();delegation().localClosed();
                    queueBanner("联机：本轮战斗准备已取消，可重新邀请。原因："+reason);
                }else queueBanner("联机：战斗协调中断，已停止共享结算；请保留存档和日志。原因："+reason);
            }
        });return delegated;
    }
    private void activateDelegatedBattle(CoopDelegatedBattleCoordinator.Binding binding){
        guestStationRound = null;
        pendingNativeSeal=null;pendingPartialPursuit=null;pendingPairPursuit=null;if(cancelledDelegatedScene!=null&&cancelledDelegatedScene.returned)cancelledDelegatedScene=null;
        try{
            if(!delegation().restoredParent().isEmpty()&&delegation().authority()
                    &&!matchesRestoredAttempt(binding.target(),delegation().restoredParent())){
                delegation().reportFault("the original native pursuit choice is no longer open");
                return;
            }
            delegatedAnchor=CoopBattleReturnAnchor.capture(Global.getSector());delegation().anchor(delegatedAnchor.describe());
            sharedBattleTransition=new CoopBattleTransition(session.sessionId(),"st1."+binding.battleId(),binding.battleId(),binding.authority(),binding.replicas(),clock.getAsLong());
            sharedBattleTransition.apply(CoopBattleTransition.Action.OFFER,binding.authority(),"room-host authorized delegated battle",clock.getAsLong());
            sharedTransitionEnemySummary=binding.enemy();sharedTransitionLocationName=binding.location();sharedTransitionNpcFleetIds.clear();sharedTransitionNpcFleetIds.add(binding.target());
            consentGrantedTransitionId=sharedBattleTransition.transitionId();consentTransitionId="";requestedGuestFleetId="";
            sharedEncounterInitiator=binding.authority();sharedEncounterInitiatorName=binding.authority().equals(session.localPlayerId())?session.localName():playerName(binding.authority());
            if(binding.authority().equals(session.localPlayerId())){
                if(delegation().inheritedScene() || binding.replicas().isEmpty())battleEntryState.releaseInitialStart();
                else battleEntryState.requireInitialStart(session.localPlayerId());
            }
            var player=Global.getSector()==null?null:Global.getSector().getPlayerFleet();
            if(binding.authority().equals(session.localPlayerId())&&player!=null&&player.getBattle()!=null)
                soloRewardPermits.put(player.getBattle(),binding.permit());
            if (binding.authority().equals(session.localPlayerId()))
                battleEntryState.stageOffer(binding.battleId(), binding.target(), null, clock.getAsLong());
            else{queueSharedTransitionEngage();applyTransitionAction(CoopBattleTransition.Action.ACCEPT,session.localPlayerId(),"supporting guest explicitly accepted",clock.getAsLong(),"delegated join");sendTransitionAction(CoopMessages.BattleTransitionAction.ACCEPT,"supporting guest explicitly accepted");}
            reopenPreparedPatrol(binding.battleId());
            if(binding.replicas().isEmpty()&&binding.authority().equals(session.localPlayerId())){
                applyTransitionAction(CoopBattleTransition.Action.START,session.localPlayerId(),"only the original initiator is participating",clock.getAsLong(),"sole native authority");
                sendTransitionAction(CoopMessages.BattleTransitionAction.START,"only the original initiator is participating");
            }
            queueBanner(binding.replicas().isEmpty() ? "联机：本轮由你独自参战。" : "联机：共享战斗由发起玩家运行，正在等待参战场景确认。");
        }catch(RuntimeException|LinkageError ex){delegation().reportFault("local scene/anchor preparation failed: "+ex.getClass().getSimpleName());}
    }
    public boolean relayDelegatedControl(CoopMessages.Message message){return !closed&&delegated!=null&&service.role()==CoopConnectionRole.HOST&&delegated.relayControl(message);}
    private java.util.function.Consumer<CoopBattleResult> patrolCallback,statsCallback;
    public void setWorldCallbacks(java.util.function.Consumer<CoopBattleResult> patrol,
                                  java.util.function.Consumer<CoopBattleResult> stats) {
        patrolCallback=Objects.requireNonNull(patrol);
        statsCallback=Objects.requireNonNull(stats);
    }
    private java.util.function.Predicate<CoopBattleResult> worldWriter;
    public void setWorldWriter(java.util.function.Predicate<CoopBattleResult> writer) {
        worldWriter=Objects.requireNonNull(writer);
    }
    public boolean consumeWitnessedResult(CoopMessages.Message msg,boolean proven) {
        var sector=Global.getSector();
        if (sector==null || !CoopWorldEvidence.known(sector.getPersistentData(),CoopDelegatedReceipt.id(msg))) return false;
        return !proven || delegation().admitWorldEvidence(msg,true);
    }
    public boolean delegatedCampaignResultAllowed(CoopMessages.Message message) {
        if (delegated==null && (Global.getSector()==null || !CoopDelegatedBattleCoordinator.recorded(
                Global.getSector().getPersistentData(),CoopDelegatedReceipt.id(message)))) return true;
        return delegation().campaignResultAllowed(message);
    }
    public void confirmWorldResult(CoopMessages.Message message) {
        if (delegated!=null) delegated.worldApplied(message);
    }
    public void rememberDelegatedReport(CoopMessages.Message message) {
        if (delegated!=null) delegated.rememberReport(message);
    }

    public boolean canApplyEncounterTargets(CoopBattleResult result) {
        return canApplyEncounterTargets(result, "", false);
    }

    public boolean canApplyEncounterTargets(CoopBattleResult result, String receipt, boolean provenConnection) {
        String encounter = delegated == null ? "" : delegated.encounterFor(result.battleId());
        String patrol = delegated == null ? "" : delegated.preparedPatrolTarget(result.battleId());
        if (patrol.isEmpty() && !receipt.isEmpty() || !patrol.isEmpty() && (!provenConnection
                || !result.involvedFleetIds().contains(patrol) || !delegated.acceptsPatrolReturn(result, patrol)
                || !holdsDiktatHandoverTarget(patrol))) return false;
        for (String target : result.involvedFleetIds()) {
            var archivePursuit = coop.career.CoopKallichorePatrol.originalPursuit(Global.getSector(), target);
            if (archivePursuit != null && !coop.career.CoopKallichorePatrol.belongsTo(archivePursuit, result.engagingPlayerId())) return false;
            String soloPermit = encounter.isEmpty() && rewards != null
                    ? rewards.soloStockSourcePermit(result.engagingPlayerId(), result.battleId(), target) : "";
            String authorizedHold = soloPermit.isEmpty() ? encounter : soloStockHold(soloPermit, target);
            if (holdsDiktatHandoverTarget(target) && !target.equals(patrol)
                    || encounterTargetHolds.heldByAnother(authorizedHold, target)
                    && (soloPermit.isEmpty() || encounterTargetHolds.heldByAnother("solo-stock:" + soloPermit,target))
                    || CoopEncounterTargetHolds.restored(Global.getSector(), target, null)) return false;
        }
        if (rewards != null && !rewards.canReconcileSoloStock(result)) return false;
        return patrol.isEmpty() || diktatEncounterChannel != null
                && diktatEncounterChannel.canSettleDiktatEncounter(result, patrol, encounter, receipt);
    }

    public String preparedPatrolTarget(String round) {
        return delegated == null ? "" : delegated.preparedPatrolTarget(round);
    }

    /** The native host already owns this roster, including during the interval before its stock return callback. */
    public String localNativePatrolTarget(String round) {
        var contact = hostPatrol;
        return contact != null && contact.entered && contact.battle != null && contact.round.equals(round)
                ? contact.fleet.getId() : "";
    }

    public String stationResultReceipt(CoopBattleResult result) {
        var round = guestStationRound;
        if (round == null || round.after == null || !round.round.equals(result.battleId())
                || !result.engagingPlayerId().equals(session.localPlayerId())
                || result.destroyedFleetIds().contains(round.baseline.target())
                || result.survivingFleets().stream().noneMatch(fleet -> fleet.coopFleetId().equals(round.baseline.target())))
            return "";
        return new CoopStationAuthorityState.Receipt(round.round, session.peerSessionId(),
                round.baseline.fingerprint(), round.after).wire();
    }

    /** Authenticate and validate the entire indexed write before the ordinary result can mutate any fleets. */
    public CoopBattleResultReconciler.StationReconcile prepareStationResult(CoopBattleResult result, String raw) {
        var original = delegated == null ? null : delegated.hostStationBaseline(result.battleId());
        if (original == null) {
            if (!raw.isEmpty()) throw new IllegalArgumentException("station receipt has no delegated baseline");
            return null;
        }
        var baseline = original.state();
        String target = baseline.target();
        if (result.destroyedFleetIds().contains(target) && raw.isEmpty()) return null;
        var reported = result.survivingFleets().stream().filter(row -> target.equals(row.coopFleetId())).toList();
        var receipt = CoopStationAuthorityState.Receipt.parse(raw);
        if (!receipt.round().equals(result.battleId()) || !delegated.acceptsStationReturn(result, receipt.lease())
                || result.destroyedFleetIds().contains(target) || reported.size() != 1
                || reported.get(0).members().size() != 1
                || !baseline.hull().equals(reported.get(0).members().get(0).hullId())
                || !baseline.fingerprint().equals(receipt.baseline()) || !baseline.acceptsDamage(receipt.after()))
            throw new IllegalArgumentException("station receipt did not match the original delegated round");
        var sector = Global.getSector();
        var round = sector == null ? null : coop.career.CoopEncounterRounds.get(
                sector.getPersistentData(), result.battleId());
        if (round == null || !round.targets().contains(target)
                || !round.authority().equals(result.engagingPlayerId())
                || !stationResultBaselineStillHeld(original, delegated.encounterFor(result.battleId())))
            throw new IllegalArgumentException("original station is no longer held at its battle baseline");
        String encounter = delegated.encounterFor(result.battleId());
        return new CoopBattleResultReconciler.StationReconcile(target, () -> {
            if (!stationResultBaselineStillHeld(original, encounter) || !original.write(receipt.after())) return false;
            rememberPreEngageStationMarket(original.state().target());
            stationSent.remove(original.market().getId());
            nextStationStateAt = 0;
            return true;
        });
    }

    private boolean stationResultBaselineStillHeld(CoopStationAuthorityState.Anchor original, String encounter) {
        var sector = Global.getSector();
        var current = CoopStationAuthorityState.read(sector, original.state().target());
        return original.sameOriginal(current) && original.state().equals(current.state())
                && current.member().getRepairTracker().isSuspendRepairs()
                && current.fleet().getBattle() == null
                && encounterTargetHolds.owns(sector, current.fleet())
                && !encounterTargetHolds.heldByAnother(encounter, original.state().target());
    }

    /** Only apply after BEGIN of the exact witnessed order. Null blocks the ordinary writer. */
    public String applyWitnessedPatrol(CoopBattleResult result) {
        var row=CoopWorldEvidence.read(CoopPursuitOrders.data(),result.battleId());
        if (!"DIKTAT".equals(row.get("mission"))) return "";
        String target=(String)row.get("target"),encounter=(String)row.get("encounter");
        if (diktatEncounterChannel==null || !CoopWorldEvidence.APPLYING.equals(row.get("state"))
                || !result.engagingPlayerId().equals(row.get("actor")) || !holdsDiktatHandoverTarget(target)
                || encounterTargetHolds.heldByAnother(encounter,target)
                || !row.get("version").equals(diktatEncounterChannel.delegatedPatrolVersion(target,encounter,
                    result.battleId(),result.engagingPlayerId()))) return null;
        var original=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,(String)row.get("session"),
                Long.parseLong((String)row.get("sequence")),0,(String)row.get("payload"),result.engagingPlayerId());
        if (!result.equals(CoopWorldEvidence.result(original))) return null;
        String raw=CoopMessages.payload(original).optionalString("patrolReceiptV1","");
        return diktatEncounterChannel.settleWitnessedPatrol(result,target,encounter,raw)?target:null;
    }

    public CoopBattleResultReconciler.StationReconcile witnessedStation(CoopBattleResult result) {
        var row=CoopWorldEvidence.read(CoopPursuitOrders.data(),result.battleId());
        if (!row.containsKey("station")) return null;
        return CoopStationProof.prepare(row,result,encounterTargetHolds,target->{
            rememberPreEngageStationMarket(target);
            stationSent.remove(target.substring(CoopStationFleetIdentity.PREFIX.length()));
            nextStationStateAt=0;
        });
    }

    public void encounterResultApplied(String battleId) {
        if (delegated != null) delegated.campaignResultApplied(battleId);
    }

    public boolean holdsEncounterTarget(CampaignFleetAPI target) {
        return encounterTargetHolds.blocked(target)||CoopEncounterTargetHolds.restored(Global.getSector(),null,target)
                || target != null && (coop.career.NativeKallichorePatrolChoice.holds(Global.getSector(), target.getId())
                || coop.career.NativeZigguratPatrolChoice.holds(Global.getSector(), target.getId())
                || holdsDiktatHandoverTarget(target.getId()));
    }
    public boolean holdsCampaignTargetId(String target) {
        return holdsBattleEncounterTargetId(target)
                || coop.career.NativeKallichorePatrolChoice.holds(Global.getSector(), target)
                || coop.career.NativeZigguratPatrolChoice.holds(Global.getSector(), target)
                || holdsDiktatHandoverTarget(target);
    }
    public String otherGuestEncounterOwner(String target, String player) {
        return delegated == null ? "" : delegated.otherEncounterOwner(target, player);
    }

    public static String guestFleetInteractionTarget(InteractionDialogAPI dialog) {
        return dialog != null && dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet
                ? CoopBattleEngineReadings.mirrorCoopFleetId(fleet) : "";
    }

    public boolean holdsBattleEncounterTargetId(String target) {
        var sector=Global.getSector();
        return encounterTargetHolds.blocked(target) || CoopEncounterTargetHolds.restored(sector,target,null)
                || sector!=null && CoopWorldEvidence.blocked(sector.getPersistentData(),target);
    }

    private coop.career.CareerChannel diktatEncounterChannel;

    /** One local native dialog can own the room's combat engine. Other guest encounters keep their own holds. */
    private static final class HostPatrolContact {
        final InteractionDialogAPI dialog;
        final CampaignFleetAPI fleet;
        final String encounter;
        final long deadline;
        String round;
        String nextRound;
        long nextCheck;
        boolean locked, prepared, entered, returned;
        BattleAPI battle;
        EngagementResultAPI result;
        EngagementResultAPI previousResult;
        HostPatrolContact(InteractionDialogAPI dialog, CampaignFleetAPI fleet, String encounter, long deadline) {
            this.dialog = dialog;
            this.fleet = fleet;
            this.encounter = encounter;
            this.round = encounter;
            this.deadline = deadline;
        }
    }
    private HostPatrolContact hostPatrol;
    private String sharedGuestPatrolRound = "";
    private String reopenPatrolRound = "";

    private boolean installPatrolScene(String targetId, String round, String authority, String scene) {
        if (diktatEncounterChannel == null) return false;
        reopenPatrolRound = "";
        return diktatEncounterChannel.installDiktatScene(targetId, round, authority, scene, target -> {
            var sector = Global.getSector();
            boolean requested = targetId.equals(requestedGuestFleetId) && authority.equals(session.localPlayerId());
            boolean joined = sharedBattleTransition != null && round.equals(sharedBattleTransition.battleId())
                    && sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)
                    && sharedTransitionNpcFleetIds.contains(targetId);
            if ((!requested && !joined) || !targetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))
                    || !CoopFleetInteractionDialogWrapper.unstartedContact(sector, target)) return false;
            var dialog = sector.getCampaignUI().getCurrentInteractionDialog();
            var wrapper = (CoopFleetInteractionDialogWrapper) dialog.getPlugin();
            if (!(wrapper.hasDeferredEngage() || continuation != null && continuation.initialPresented(dialog) || joined)
                    || !dismissProvisionalGuestEncounter(dialog, target)) return false;
            if (continuation != null) continuation.clear();
            reopenPatrolRound = round;
            return true;
        });
    }

    private void reopenPreparedPatrol(String round) {
        if (round.equals(reopenPatrolRound)) {
            reopenPatrolRound = "";
            queueSharedTransitionEngage();
        }
    }

    private void releaseSharedPatrol() {
        if (!sharedGuestPatrolRound.isEmpty() && diktatEncounterChannel != null)
            diktatEncounterChannel.releaseDiktatProjection(sharedGuestPatrolRound);
        sharedGuestPatrolRound = "";
    }

    private String newHostPatrolRound() {
        return CoopBattleIdentity.createId(session.sessionId(), session.localPlayerId(), service.nextSeq());
    }

    public boolean canPrepareDiktatPatrol(CampaignFleetAPI patrol) {
        var sector = Global.getSector();
        return !closed && service.role() == CoopConnectionRole.HOST && isSessionActive() && service.isConnected()
                && diktatEncounterChannel != null && !localBattleActive && !sharedTransitionActive()
                && sector != null && patrol != null && sector.getEntityById(patrol.getId()) == patrol
                && patrol.getBattle() == null && patrol.getAI() != null
                && !holdsBattleEncounterTargetId(patrol.getId()) && diktatEncounterChannel.supportsDiktatVictory(patrol);
    }

    public CoopFleetInteractionDialogWrapper.DeferredEngageState preparePatrolContact(InteractionDialogAPI dialog) {
        var ready = CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
        var cancel = CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        if (service.role() != CoopConnectionRole.HOST || dialog == null || diktatEncounterChannel == null
                || !(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)) return ready;
        if (!holdsDiktatHandoverTarget(fleet.getId())) return hostPatrol != null && hostPatrol.dialog == dialog ? cancel : ready;
        if (closed || !isSessionActive() || !service.isConnected() || localBattleActive) return cancel;
        long now = clock.getAsLong();
        if (hostPatrol == null) {
            String id = newHostPatrolRound();
            hostPatrol = new HostPatrolContact(dialog, fleet, id, now + PENDING_ACTION_TIMEOUT_MILLIS);
        }
        var contact = hostPatrol;
        if (contact.dialog != dialog || contact.fleet != fleet || now > contact.deadline) return cancel;
        if (contact.prepared) return ready;
        if (now >= contact.nextCheck) {
            contact.nextCheck = now + 250;
            if (!diktatEncounterChannel.attachedDiktatPatrol(fleet.getId()))
                return diktatEncounterChannel.awaitingDiktatAttachment(fleet)
                        ? CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING : cancel;
            if (!contact.locked) {
                if (!encounterTargetHolds.hold(Global.getSector(), contact.encounter, fleet.getId(), fleet)) return cancel;
                contact.locked = true;
            }
            contact.prepared = diktatEncounterChannel.prepareHostPatrolRound(fleet, contact.encounter, contact.round);
        }
        return contact.prepared ? ready : CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
    }

    public void abandonPatrolContact(InteractionDialogAPI dialog) {
        if (hostPatrol == null || hostPatrol.dialog != dialog) return;
        if (hostPatrol.locked) {
            diktatEncounterChannel.releaseDiktatEncounter(hostPatrol.encounter);
            encounterTargetHolds.release(hostPatrol.encounter, clock.getAsLong());
        }
        hostPatrol = null;
    }

    private boolean ownsHostPatrol(InteractionDialogAPI dialog, CampaignFleetAPI target) {
        return hostPatrol != null && hostPatrol.dialog == dialog && hostPatrol.fleet == target && hostPatrol.prepared;
    }

    private boolean prepareHostPatrolPursuit(HostPatrolContact contact) {
        if (!contact.entered) return true;
        if (!contact.returned || !diktatEncounterChannel.diktatRoundApplied(contact.fleet.getId(), contact.round)) return false;
        if (contact.nextRound == null) contact.nextRound = newHostPatrolRound();
        if (!diktatEncounterChannel.prepareHostPatrolRound(contact.fleet, contact.encounter, contact.nextRound)) return false;
        contact.round = contact.nextRound;
        contact.nextRound = null;
        contact.previousResult = contact.result;
        contact.result = null;
        contact.entered = contact.returned = false;
        return true;
    }

    private void tickHostPatrol(SectorAPI sector) {
        var contact = hostPatrol;
        if (contact == null || sector == null || sector.getCampaignUI() == null) return;
        if (contact.result != null && !contact.returned)
            contact.returned = diktatEncounterChannel.retainHostPatrolReturn(contact.round, contact.battle, contact.result);
        if (contact.dialog == sector.getCampaignUI().getCurrentInteractionDialog() || localBattleActive
                || contact.entered && !contact.returned) return;
        abandonPatrolContact(contact.dialog);
    }

    public void setDiktatEncounterChannel(coop.career.CareerChannel channel) {
        diktatEncounterChannel = java.util.Objects.requireNonNull(channel);
    }

    private java.util.function.Predicate<String> diktatHandoverHold = target -> false;

    public void setDiktatHandoverHold(java.util.function.Predicate<String> hold) {
        diktatHandoverHold = java.util.Objects.requireNonNull(hold);
    }

    public boolean holdsDiktatHandoverTarget(String target) {
        return target != null && diktatHandoverHold.test(target);
    }
    boolean ownsAdoptedEncounterTarget(SectorAPI sector,CampaignFleetAPI fleet){
        return service.role()==CoopConnectionRole.HOST&&encounterTargetHolds.owns(sector,fleet);
    }
    public void refreshDelegatedAssets(){if(!closed&&delegated!=null&&delegated.binding()!=null){rewardService().inBattle(delegated.binding().permit(),()->{});rewardAssetSync.run();}}
    public boolean routeDelegatedDatagram(String sender,CoopMessages.Datagram datagram,long receivedAt){
        if(closed||delegated==null)return false;
        if(service.role()==CoopConnectionRole.HOST)return delegated.relayDatagram(sender,datagram);
        if(!delegated.active()||!session.remotePlayerId().equals(sender))return false;
        if(datagram.type()==CoopMessages.Type.COMBAT_INPUT&&delegated.authority()){
            for(var section:datagram.sections()){var input=CoopCombatInputCommand.decodeBody(section.body());if(delegated.binding().battleId().equals(input.battleId())&&java.util.Objects.equals(delegated.replicaLeases().get(input.playerId()),input.peerSessionId()))enqueueCombatInput(input.playerId(),input,receivedAt);}return true;
        }
        if(datagram.type()==CoopMessages.Type.COMBAT_AUTHORITY_FRAME&&delegated.replica()){
            for(var section:datagram.sections())enqueueAuthorityFrameChunk(delegated.binding().authority(),section.body(),section.chunk(),section.epoch(),receivedAt);return true;
        }
        return false;
    }
    private Runnable rewardAssetSync=()->{};
    private final Map<BattleAPI,String> soloRewardPermits=new IdentityHashMap<>();
    public void setRewardAssetSync(Runnable callback){rewardAssetSync=java.util.Objects.requireNonNull(callback);}
    private java.util.function.Predicate<String> rewardLossReady=id->false;
    private java.util.function.Function<FleetMemberAPI,coop.rewards.CoopSharedRewardService.RecoveryOwner> rewardRecoveryOwner=m->null;
    public void setRewardLossReady(java.util.function.Predicate<String> ready){rewardLossReady=java.util.Objects.requireNonNull(ready);}
    public void setRewardRecoveryOwner(java.util.function.Function<FleetMemberAPI,coop.rewards.CoopSharedRewardService.RecoveryOwner> owner){rewardRecoveryOwner=java.util.Objects.requireNonNull(owner);}
    public void observeAcceptedMission(com.fs.starfarer.api.impl.campaign.missions.hub.HubMission mission) {
        rewardService().observeAcceptedMission(mission);
        if (service.role() == CoopConnectionRole.HOST)
            coop.career.CoopVanillaRemnantBounty.accepted(Global.getSector(), session.localPlayerId(), mission);
    }
    public List<coop.rewards.CoopSharedRewardService.PendingPool> pendingCampaignRewards(){
        return closed||rewards==null?List.of():rewards.pendingPools();
    }
    public String bindHamatsuReward(com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu mission,String owner,String tx) {
        return closed ? null : rewardService().bindHamatsuReward(mission,owner,tx);
    }
    public boolean hamatsuPaid(String id,String owner,String tx,int credits) {
        return !closed && rewardService().hamatsuPaid(id,owner,tx,credits);
    }
    public boolean openPendingCampaignReward(String id){
        return !closed&&rewards!=null&&rewards.requestPendingPool(id);
    }

    private coop.rewards.CoopSharedRewardService rewardService(){if(rewards==null){rewards=new coop.rewards.CoopSharedRewardService(service,session);rewards.setAssetsChanged(()->rewardAssetSync.run());rewards.setLossReady(id->rewardLossReady.test(id));rewards.setRecoveryOwner(m->rewardRecoveryOwner.apply(m));rewards.setLossHandler(message->rewardLossHandler.accept(message));rewards.setLossRelay(message->delegated!=null&&delegated.relayControl(message));
        rewards.setSoloMilitaryTargetAvailable((target, round) -> {
            if (!holdsCampaignTargetId(target)) return true;
            String permit = rewards.soloStockSourcePermit(CoopBattleIdentity.parseId(round).playerId(), round, target);
            return !permit.isEmpty() && !holdsDiktatHandoverTarget(target)
                    && (!encounterTargetHolds.heldByAnother(soloStockHold(permit,target), target)
                    || !encounterTargetHolds.heldByAnother("solo-stock:" + permit,target));
        });
        rewards.setSoloStockFleetHolds((permit,target) -> {
            var sector=Global.getSector();
            return !holdsCampaignTargetId(target) && encounterTargetHolds.hold(sector, soloStockHold(permit,target),
                    target, lookUpBattleFleet(sector,target).fleet());
        }, (permit,target) -> {
            encounterTargetHolds.release(soloStockHold(permit,target), clock.getAsLong());
            encounterTargetHolds.release("solo-stock:" + permit, clock.getAsLong()); // Existing primary reservation.
        }, clock);
    }return rewards;}
    private static String soloStockHold(String permit, String target) {
        return "solo-stock:" + permit + ":" + target;
    }

    private boolean eligibleSoloStockWing(String primaryId, String wingId) {
        var sector = Global.getSector();
        var primary = lookUpBattleFleet(sector,primaryId).fleet();
        var wing = lookUpBattleFleet(sector,wingId).fleet();
        if (!nearNativeWing(primary,wing) || wing.isPlayerFleet() || wing.isStationMode()
                || holdsCampaignTargetId(wingId) || CoopGuestMirrorHandle.allCurrent().containsValue(wing)
                || primary.getFaction() == null || wing.getFaction() == null
                || primary.getContainingLocation().getEntityById(wing.getId()) != wing) return false;
        return primary.getFaction().getId().equals(wing.getFaction().getId())
                || primary.getFaction().isAtWorst(wing.getFaction(), com.fs.starfarer.api.campaign.RepLevel.NEUTRAL)
                && !primary.getFaction().isHostileTo(wing.getFaction());
    }
    public String rewardPermit(InteractionDialogAPI dialog){
        if(rewards!=null&&rewards.hasRecoveryBinding(recoveryDialogBattle(dialog))){var permit=rewards.boundRecoveryPermit(recoveryDialogBattle(dialog));return permit==null?"":permit;}
        if(service.role()!=CoopConnectionRole.GUEST||!isSessionActive()||dialog==null)return "";
        BattleAPI battle=null;if(dialog.getPlugin()!=null&&dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c)battle=coop.compat.CoopEncounterBattleIdentity.original(c.getBattle());
        if(delegated!=null&&delegated.authority()&&CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target&&delegated.binding().target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))&&rewardService().ownsRewardPermit(delegated.binding().permit())){if(battle!=null)soloRewardPermits.put(battle,delegated.binding().permit());return delegated.binding().permit();}
        if(battle!=null&&soloRewardPermits.containsKey(battle))return soloRewardPermits.get(battle);
        if(clock.getAsLong()>permittedGuestSoloUntil||!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)||!permittedGuestSoloFleetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target)))return "";
        String permit=permittedGuestSoloPermit;
        if(permit.isEmpty()||!rewardService().ownsRewardPermit(permit))return "";if(!permit.isEmpty()&&battle!=null){if(soloRewardPermits.size()>=64)soloRewardPermits.clear();soloRewardPermits.put(battle,permit);}return permit;
    }
    /** Guest-only encounters keep their native return/reward pages without holding the room host's world. */
    public boolean continuesWorldForGuestEncounter(InteractionDialogAPI dialog) {
        if(service.role()!=CoopConnectionRole.GUEST||!isSessionActive()||dialog==null)return false;
        if (rewards != null) {
            Set<String> poolPlayers = rewards.displayedPoolPlayers(dialog);
            if (!poolPlayers.isEmpty()) {
                return poolPlayers.contains(session.localPlayerId()) && !poolPlayers.contains(session.remotePlayerId());
            }
        }
        var players=rewardPlayers(dialog);
        if(players.contains(session.localPlayerId())&&!players.contains(session.remotePlayerId()))return true;
        // Supporting guests have no native reward producer permit of their own. The existing
        // authenticated delegated binding and exact native encounter gate establish their scope.
        return delegated!=null&&delegated.active()&&isSharedEncounterDialog(dialog);
    }
    public Set<String> rewardPlayers(InteractionDialogAPI dialog){
        if(rewards!=null&&rewards.hasRecoveryBinding(recoveryDialogBattle(dialog)))return rewards.boundRecoveryPlayers(recoveryDialogBattle(dialog));
        if(!isSessionActive()||dialog==null)return Set.of();
        if(service.role()==CoopConnectionRole.GUEST){String permit=rewardPermit(dialog);return permit.isEmpty()?Set.of():rewardService().permitPlayers(permit);}
        if(service.role()!=CoopConnectionRole.HOST||dialog.getPlugin()==null)return Set.of();
        if(!(dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin c))return Set.of();
        var battle=coop.compat.CoopEncounterBattleIdentity.original(c.getBattle());if(battle==null)return Set.of();
        var roster=rewardParticipants.get(battle);if(roster!=null)return roster;
        roster=encounterRewardPlayers.get(dialog);
        if(roster==null){
            var plugin=dialog.getPlugin();var nativePlugin=plugin instanceof CoopFleetInteractionDialogWrapper w?w.nativeDelegate()
                    :plugin instanceof CoopStationMarketDialog station&&station.continuationGate()!=null?station.continuationGate().nativeDelegate():plugin;
            var sector=Global.getSector();var player=sector==null?null:sector.getPlayerFleet();
            if(!(nativePlugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl)
                    &&!encounterDialogInitiators.containsKey(dialog)&&(player==null||player.getBattle()!=battle))return Set.of();
            roster=Set.of(session.localPlayerId());
        }
        rememberRewardParticipants(dialog,roster);return roster;
    }
    public void reconciledBounty(CoopBattleResult result){
        var sector=Global.getSector();if(sector==null||sector.getPersistentData()==null)return;
        if (service.role() == CoopConnectionRole.HOST) {
            try {
                soloReturns.reconciled(sector.getPersistentData(),result.engagingPlayerId(),result.battleId(),Set.copyOf(result.involvedFleetIds()));
                rewardService().reconciledSoloStock(result);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBattleBridge.class, "Coop original solo loot reconciliation deferred", ex);
            }
            try {
                coop.career.CoopAcademyProbe.reconciledScavengerCombat(sector, result);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBattleBridge.class, "Coop could not confirm the original probe scavenger's campaign losses", ex);
            }
            coop.career.CoopInvasionOrbitalLink.reconciledDelegatedCampaign(sector, result);
        }
        try{rewardService().reconciledBounty(result);}catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop bounty reconciliation deferred; retain campaign result log",ex);}
    }
    public coop.rewards.CoopSharedRewardService sharedRewards(InteractionDialogAPI dialog){return rewardPlayers(dialog).isEmpty()?null:rewardService();}
    private void rememberSharedCampaignBattle() {
        try {
            var sector=Global.getSector();if(sector==null || sector.getPlayerFleet()==null)return;
            var battle=sector.getPlayerFleet().getBattle();if(battle==null)return;
            if(!ownsSharedCampaignBattle(battle)){
                if(sharedCampaignBattles.size()>=64)sharedCampaignBattles.removeFirst();
                sharedCampaignBattles.addLast(battle);
            }
            if(!sharedEncounterInitiator.isBlank())encounterInitiators.put(battle,sharedEncounterInitiator);
            if(encounterInitiators.size()>=64)encounterInitiators.clear();
            encounterInitiators.putIfAbsent(battle,pendingEncounterInitiator.isBlank()?(sharedEncounterInitiator.isBlank()?session.localPlayerId():sharedEncounterInitiator):pendingEncounterInitiator);
            pendingEncounterInitiator="";
            if(service.role()==CoopConnectionRole.HOST&&sharedBattleTransition!=null
                    &&sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)){
                if(rewardParticipants.size()>=64&&!rewardParticipants.containsKey(battle))rewardParticipants.clear();
                var eligible=sharedBattleTransition.committedRound().rewardPlayers();
                rewardParticipants.put(battle,Set.copyOf(eligible));
                for(var dialog:List.copyOf(encounterDialogInitiators.keySet()))if(dialogBattle(dialog)==battle)rememberRewardParticipants(dialog,eligible);
            }
        } catch(RuntimeException|LinkageError ignored) { }
    }
    private String requestedGuestFleetId = "";
    private String permittedGuestSoloFleetId="";
    private String permittedGuestSoloPermit="";
    private long permittedGuestSoloUntil;
    private long requestedGuestInviteSeq;
    private long requestedGuestInviteAt;
    // The request number belongs to one socket. Two guests may legitimately send the same number.
    private record HostRequest(String session,String owner,String lease,String target,long number) {}
    private final Map<String,HostRequest> lastRequests=new LinkedHashMap<>();
    private HostRequest queuedRequest;
    private CampaignFleetAPI queuedFleet;
    private List<String> queuedMembers;
    private boolean originalPeer(HostRequest key) {
        if (key==null || !key.session.equals(session.sessionId())) return false;
        var peer=readyFleetCommandPeer(key.owner);
        return peer!=null && key.lease.equals(peer.peerSessionId());
    }
    private boolean currentRequest(HostRequest key) {
        if (key==null || queuedRequest!=key || !key.target.equals(requestedHostFleetId)
                || !originalPeer(key) || localBattleActive || sharedTransitionActive()
                || clock.getAsLong()-requestedHostInviteAt>=PENDING_ACTION_TIMEOUT_MILLIS
                || delegated!=null && delegated.engaged(key.owner)) return false;
        if (queuedFleet==null) return true; // The bounded lookup may still be resolving the reported id.
        var fleet=invitedFleet(Global.getSector(),key.target);
        return fleet==queuedFleet && fleet.isAlive() && !fleet.isDespawning()
                && !fleet.isPlayerFleet() && queuedMembers!=null && !queuedMembers.isEmpty()
                && queuedMembers.equals(CoopEncounterTargetHolds.rosterVersion(fleet));
    }
    private static CampaignFleetAPI invitedFleet(SectorAPI sector,String target) {
        if (target.startsWith(CoopStationFleetIdentity.PREFIX))
            return CoopStationFleetIdentity.resolve(sector,target);
        return lookUpBattleFleet(sector,target).fleet();
    }
    private void captureInviteFleet(CampaignFleetAPI fleet) {
        queuedFleet=fleet;
        queuedMembers=fleet==null?null:CoopEncounterTargetHolds.rosterVersion(fleet);
    }
    private void releasePrompt() {
        requestedHostFleetId="";
        queuedFleet=null;
        queuedMembers=null;
        hostInvitePromptVisible=false;
    }
    private String requestedHostFleetId = "";
    private String requestedHostInvitePlayerId="";
    private long requestedHostInviteSeq;
    private long requestedHostInviteAt;
    private boolean hostInvitePromptVisible;
    private String consentTransitionId = "";
    private String consentGrantedTransitionId = "";
    private boolean consentDialogVisible;
    private CoopCombatEngineReplica authorityEngineReplica;
    private CombatEngineAPI authorityReplicaEngine;
    private String authorityEngineReplicaBattle = "";
    private CoopCombatAuthorityGhostRenderer authorityGhostRenderer;
    private CombatEngineAPI authorityGhostEngine;
    private CombatEntityAPI authorityGhostRenderEntity;
    private String authorityGhostBattleId = "";
    private final CoopCombatFrameCadence authorityFrameCadence=new CoopCombatFrameCadence(1,33);

    // Phase 34D11-H: versioned AI/fleet command acknowledgements and optional video fallback.
    private final CoopFleetCommandChannel fleetCommandChannel = new CoopFleetCommandChannel();
    private final CoopFleetTacticalInput tacticalInput = new CoopFleetTacticalInput();
    private boolean pendingTacticalSubmission;
    private String fleetCommandLedgerBattleId = "";
    /** Accepted connection lease for each queued command; bounded by the command channel. */
    private final Map<CoopFleetCommand.Request, String> fleetCommandPeerLeases = new LinkedHashMap<>();
    private final CoopFleetCommandExecutor fleetExecutor;
    private boolean pendingFleetCommandAcknowledged;
    private CombatEngineAPI fleetCommandEngine;
    private String fleetCommandEngineBattleId = "";
    private final Map<CoopFleetCommand.Request, List<CoopFleetCommandScope.Binding>> fleetCommandBindings = new LinkedHashMap<>();
    private long fleetCommandSequence;
    private long fleetCommandClientRevision;
    private CoopFleetCommand.Request pendingFleetCommand;
    private long nextFleetCommandRetryAtMillis;
    private int pendingFleetCommandRetries;
    private CoopFleetCommand.Result lastFleetCommandResult;
    private final CoopCombatVideoSession<SectorAPI> videoSession;
    private static final long FLEET_COMMAND_RETRY_INTERVAL_MILLIS = 900L;
    private static final int MAX_FLEET_COMMAND_RETRIES = 3;

    /**
     * Where a finished local battle's {@link CoopBattleResult} goes. Wired by the pump: the guest
     * sends it as {@code BATTLE_RESULT}, the host hands it straight to
     * {@link CoopBattleResultReconciler} (never a message to itself).
     */
    private Consumer<CoopBattleResult> battleResultSink;
    /** The battle-lifecycle listener the mirror layer and the threat watcher hang off. */
    private BattleFleetListener battleFleetSink;

    /**
     * Lifecycle of the host {@code coopFleetId}s a battle involves, so the rest of the mod can act on
     * them without knowing anything about battles.
     */
    public interface BattleFleetListener {

        /**
         * A battle this client is piloting has just started against these host fleets.
         *
         * <p><b>Start, not end, and that ordering is load-bearing on the guest.</b> The campaign pump
         * does not advance during combat, so TCP piles up a backlog of {@code NPC_FLEET_SET} messages
         * that {@code CoopNetPump.drainInbound} flushes on the first frame back — <em>before</em>
         * {@code tickBattleBridge} runs. Freezing the mirrors only at battle end would therefore let
         * that backlog recreate the fleet the guest just killed, at full roster, and the result built
         * moments later would read the resurrected mirror and report the kill as a survivor. The
         * freeze has to be in place before the client ever returns to the campaign.
         */
        void onLocalBattleBegun(List<String> coopFleetIds);

        /**
         * A battle has ended — {@code localBattle} distinguishes this client's from the partner's.
         * The host restarts those fleets' engage cooldowns whichever side fought; the guest refreshes
         * the freeze on its own battles so a long fight cannot outlive it.
         */
        void onBattleConcluded(List<String> coopFleetIds, boolean localBattle);
    }

    public CoopBattleBridge(CoopNetService service, CoopSessionState session, LongSupplier clock,
                            CoopSharedPauseCoordinator pauseCoordinator) {
        this(service, session, clock, pauseCoordinator, null);
    }

    /** Package-level assembly seam keeps video I/O replaceable without changing the public API. */
    CoopBattleBridge(CoopNetService service, CoopSessionState session, LongSupplier clock,
                     CoopSharedPauseCoordinator pauseCoordinator, CoopCombatVideoSession<SectorAPI> video) {
        this.service = Objects.requireNonNull(service, "service");
        this.autosave = new CoopPreBattleAutosave(service::role);
        this.session = Objects.requireNonNull(session, "session");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.pauseCoordinator = Objects.requireNonNull(pauseCoordinator, "pauseCoordinator");
        this.combatPilots = new CoopCombatPilotControllers(combatAuthorityCapture::knownShip, COMBAT_INPUT_STALE_MILLIS);
        this.participantDeployer = new CoopCombatParticipantDeployer(
                entityId -> remoteCombatMemberResolver.apply(entityId));
        this.videoSession = video == null ? createVideoSession() : video;
        this.fleetExecutor = new CoopFleetCommandExecutor(ship -> combatEntityMapper.entityIdForRemoteOwner(ship),
                session::localPlayerId, fleetCommandChannel::revision);
        fleetExecutor.tacticalControllers(combatPilots::isPlayerShip, combatPilots::tacticalAI);
        fleetExecutor.pilotLookup(combatPilots::installedPilot);
        synchronized (CoopBattleBridge.class) {
            activeBridge = this;
        }
    }

    private CoopCombatVideoSession<SectorAPI> createVideoSession() {
        return new CoopCombatVideoSession<>(this::isLocalVideoOptionEnabled, clock,
                new VideoTransportAdapter(), new VideoCaptureAdapter(), new VideoPresentationAdapter(),
                message -> CoopLog.debug(CoopBattleBridge.class, message));
    }

    // Named adapters preserve the binary names of the bridge's pre-existing anonymous classes.
    private final class VideoTransportAdapter implements CoopCombatVideoSession.Transport {
        public boolean connected() { return service.isConnected(); }
        public void control(String sessionId, long now, boolean enabled) {
            service.send(CoopMessages.combatVideoControl(sessionId, service.nextSeq(), now, enabled));
            service.flushOutbound();
        }
        public void frame(String sessionId, long now, CoopCombatVideoFrame frame) {
            service.send(CoopMessages.combatVideoFrame(sessionId, service.nextSeq(), now, frame));
            service.flushOutbound();
        }
    }

    private static final class VideoCaptureAdapter implements CoopCombatVideoSession.Capture {
        private final CoopNativeVideoCapture capture = new CoopNativeVideoCapture();
        public boolean capture(String sessionId, String battleId, String playerId, long now) {
            return capture.capture(sessionId, battleId, playerId, now);
        }
        public CoopCombatVideoFrame pollEncoded() { return capture.pollEncoded(); }
        public void reset() { capture.reset(); }
        public void close() { capture.close(); }
    }

    private static final class VideoPresentationAdapter implements CoopCombatVideoSession.Presentation<SectorAPI> {
        public SectorAPI currentScope() { return Global.getSector(); }
        public void install(SectorAPI sector) { CoopVideoSpectatorView.install(sector); }
        public void showBattle(String battleId) { CoopVideoSpectatorView.showBattle(battleId); }
        public void offer(CoopCombatVideoFrame frame, long at) { CoopVideoSpectatorView.offer(frame, at); }
        public void clear() { CoopVideoSpectatorView.clear(); }
    }

    private CoopCombatVideoSession.Context videoContext() {
        return new CoopCombatVideoSession.Context(isSessionActive(), session.sessionId(),
                session.localPlayerId(), session.remotePlayerId(), localBattleActive, localBattleId,
                sawCombatFrame, remoteBattleActive, remoteBattleId);
    }

    /** The bridge the in-combat plugin reports to, or null when no coop pump exists. */
    public static CoopBattleBridge active() {
        CoopBattleBridge bridge = activeBridge;
        return bridge == null || bridge.closed ? null : bridge;
    }

    private boolean unbindActiveSession() {
        synchronized (CoopBattleBridge.class) {
            if (activeBridge != this) return false;
            activeBridge = null;
            return true;
        }
    }

    /**
     * Releases resources owned by the outgoing game. This is not a battle result or a session-loss
     * transition: loading a save has already replaced Global's sector, so cleanup must only use
     * the engine objects captured by this instance and must never settle into the new campaign.
     */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        hostPatrol = null;
        postBattleOverlap.clear();
        battleEntryState.close();
        cleanupOwned("encounter target holds", encounterTargetHolds::clear);
        guestPursuit.clear();guestForce=null;forceScene=null;clearSoloChoice();soloReturns.clear();
        battleEntryPreparation = null;
        combatStreams.retire();
        clearHostSoloAdmission();
        witnessedNativeReturnDialog=null;witnessedNativeReturnScene="";pendingNativeSeal=null;pendingPartialPursuit=null;pendingPairPursuit=null;
        rewardValidationWaiting=false;repairEvidenceNotice=false;nextRewardValidationNoticeAt=0;
        boolean ownedActiveSlot = unbindActiveSession();
        // Codec work can outlive a game-thread callback. Block its outgoing control callback before
        // releasing workers, and do so even if a later native-adapter cleanup fails.
        cleanupOwned("combat encoder", this::closeEncoder);
        CoopCombatSyncClient outgoingClient = combatStreams.detachClient();
        if (outgoingClient != null) cleanupOwned("combat decoder", outgoingClient::close);
        java.util.Set<CombatEngineAPI> oldEngines = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        if (authorityReplicaEngine != null) oldEngines.add(authorityReplicaEngine);
        if (authorityGhostEngine != null) oldEngines.add(authorityGhostEngine);
        if (fleetCommandEngine != null) oldEngines.add(fleetCommandEngine);
        if (reconnectAuthorityEngine != null) oldEngines.add(reconnectAuthorityEngine);
        if (ownedActiveSlot) {
            cleanupOwned("reconnect hold", this::releaseAuthorityReconnectHold);
            cleanupOwned("pilot adapters", this::restoreCombatPilotAis);
            cleanupOwned("fleet command targets", () -> fleetExecutor.close(true));
            for (CombatEngineAPI engine : oldEngines) {
                cleanupOwned("combat clock", () -> CoopCombatClock.clear(engine));
            }
        } else {
            // A newer runtime may already use the same engine or ships. Releasing an old owner
            // cannot restore its AI, pause or clock over the new owner's choices.
            reconnectAuthorityEngine = null;
            combatPilots.discard();
            fleetExecutor.close(false);
        }
        if(rewards!=null)rewards.closeRecovery();recoveryBattle=null;recoveryRound="";
        cleanupOwned("authority adapters", () -> resetCombatAuthorityState(ownedActiveSlot));
        cleanupOwned("combat kill evidence", combatAuthorityCapture::closeKillTracking);
        cleanupOwned("commission target snapshots", commissionTargets::clear);
        replicaVictoryScene=null;
        cleanupOwned("deployment entry",this::clearDeploymentEntry);
        if (deploymentRuntime != null) cleanupOwned("deployment state", deploymentRuntime::clear);
        if (ownedActiveSlot && continuation != null) cleanupOwned("encounter continuation", continuation::clear);
        hostedTransfer = null;
        continuation = null;
        if (delegated != null) cleanupOwned("delegated battle", delegated::clear);
        terminalExit.clear();
        spectatorExit.clear();
        wipeExit.clear();
        autosave.cancel();
        combatInputCollector.reset();
        inputRedundancy.clear();
        queuedCombatInputs.clear();
        combatPilots.close();
        participantDeployer.close();
        remoteBattles.clear();
        sharedCampaignBattles.clear();
        settledGuestBattles.clear();
        soloRewardPermits.clear();
        returnJournal.clear();
        localBattleNpcFleetIds.clear();
        remoteBattleNpcFleetIds.clear();
        sharedTransitionNpcFleetIds.clear();
        clearPendingPreEngage();
        localBattleActive = remoteBattleActive = sessionWasActive = false;
        pendingEngage = null;
        pendingDialog = null;
        pendingResult = null;
        sharedBattleTransition = null;
        fleetCommandEngine = null;
        combatAuthorityModel = null;
        battleResultSink = null;
        battleFleetSink = null;
        combatInboundDrainer = () -> { };
        combatEntityMapper = ship -> null;
        remoteCombatMemberResolver = ignored -> null;
        rewardAssetSync = () -> { };
        rewardLossReady = ignored -> false;
        rewardRecoveryOwner = ignored -> null;
        // This view is process-wide. An old instance disposed after a new one has been installed
        // must not clear the new instance's presentation. Engine-local cleanup above stays owned.
        cleanupOwned("optional video", () -> videoSession.close(ownedActiveSlot));
        if (ownedActiveSlot) pauseCoordinator.setEitherInCombat(false);
    }

    private static void cleanupOwned(String resource, Runnable cleanup) {
        try { cleanup.run(); }
        catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not release outgoing " + resource, ex);
        }
    }

    /** Submits a replica's fleet command to the current battle authority. */
    public synchronized boolean submitFleetCommand(CoopFleetCommand.Action action,
                                                   String controlledEntityId, String targetEntityId,
                                                   long nowMillis) {
        return submitFleetCommand(action, controlledEntityId, targetEntityId, null, nowMillis, false);
    }

    private synchronized boolean submitFleetCommand(CoopFleetCommand.Action action, String controlledEntityId,
                                                     String targetEntityId, CoopNativeTacticalCommand nativeOrder, long nowMillis, boolean fromMap) {
        if (closed || service.role() != CoopConnectionRole.GUEST || pendingFleetCommand != null
                || !isSessionActive() || !service.isConnected()) return false;
        String sharedBattleId = fleetCommandReplicaBattle();
        if (sharedBattleId.isEmpty()) return false;
        try {
            CoopFleetCommand.Request request = new CoopFleetCommand.Request(session.sessionId(), sharedBattleId,
                    session.localPlayerId(), ++fleetCommandSequence, fleetCommandClientRevision, action,
                    controlledEntityId, targetEntityId, nativeOrder);
            pendingFleetCommandAcknowledged = false;
            pendingFleetCommand = request;
            pendingTacticalSubmission = fromMap;
            pendingFleetCommandRetries = 0;
            nextFleetCommandRetryAtMillis = Math.max(0L, nowMillis) + FLEET_COMMAND_RETRY_INTERVAL_MILLIS;
            sendFleetCommandRequest(request, Math.max(0L, nowMillis));
            service.flushOutbound();
            return true;
        } catch (RuntimeException | LinkageError ex) {
            pendingFleetCommand = null;
            pendingFleetCommandAcknowledged = false;
            CoopLog.warn(CoopBattleBridge.class, "Could not send fleet command request", ex);
            return false;
        }
    }

    private String fleetCommandReplicaBattle() {
        if (isBattleReplica() && sharedCombatInputReady() && sharedBattleTransition.isParticipant(session.localPlayerId()))
            return sharedBattleTransition.battleId();
        return remoteBattleActive && !localBattleActive ? remoteBattleId : "";
    }

    private void sendFleetCommandRequest(CoopFleetCommand.Request request, long when) {
        var binding = delegated == null ? null : delegated.binding();
        if (binding != null && binding.battleId().equals(request.battleId())) {
            service.send(CoopMessages.fleetCommandRequest(session.sessionId(), service.nextSeq(), when,
                    request, binding.authority(), session.peerSessionId()));
        } else service.send(CoopMessages.fleetCommandRequest(session.sessionId(), service.nextSeq(), when, request));
    }

    private String tacticalId(ShipAPI ship) {
        return authorityEngineReplica == null ? "" : authorityEngineReplica.entityId(ship);
    }

    /** Last ACK/rejection received from the authoritative host; intended for a future AI-command HUD. */
    public synchronized CoopFleetCommand.Result lastFleetCommandResult() { return lastFleetCommandResult; }
    /** Current revision acknowledged by the host; later requests use it as their compare-and-set base. */
    public synchronized long fleetCommandClientRevision() { return fleetCommandClientRevision; }

    public void setBattleResultSink(Consumer<CoopBattleResult> sink) {
        this.battleResultSink = sink;
    }

    public void setBattleFleetSink(BattleFleetListener sink) {
        this.battleFleetSink = sink;
    }

    /** Maps an authority-engine ship to a stable ID only when it is a validated remote player mirror. */
    public void setCombatEntityMapper(CombatEntityMapper mapper) {
        this.combatEntityMapper = mapper == null ? ship -> null : mapper;
    }

    /** Invoked before vanilla consumes combat controls, so the guest can forward its current pilot intent. */
    private final CoopCombatInputRedundancy inputRedundancy=new CoopCombatInputRedundancy();
    private long capturedInputCalls,capturedInputEvents,consumedInputEvents,nextInputDiagnosticAt;
    private String inputBlockReason="not-captured";
    private boolean replicaStagingPauseReleased;
    private static void consumeRevokedInputs(List<InputEventAPI> events,boolean allowExit){
        consumeRevokedInputs(events,allowExit,null,null);
    }
    private static void consumeRevokedInputs(List<InputEventAPI> events,boolean allowExit,
                                               CombatEngineAPI engine,CoopCancelledCombatExit exit){
        if(events==null)return;
        for(var event:events)if(event!=null&&!event.isConsumed()){
            if(exit!=null && !event.isRepeat() && event.isUnmodified()
                    && (event.isKeyDownEvent() || event.isKeyUpEvent())
                    && exit.permits(engine,event.getEventValue()))continue;
            if(allowExit && (event.isKeyDownEvent() || event.isKeyUpEvent())
                    && event.getEventValue()==org.lwjgl.input.Keyboard.KEY_ESCAPE)continue;
            event.consume();
        }
    }
    public void captureCombatInputEvents(List<InputEventAPI> events) {if(!closed)captureCombatInputEvents(Global.getCombatEngine(),events);}
    public void captureCombatInputEvents(CombatEngineAPI engine,List<InputEventAPI> events) {
        if (closed||foreignDelegatedCombatEngine(engine)) return;
        if(maintainCancelledDelegatedScene(engine)){
            boolean isolated=isolatedWriter!=null && isolatedWriter==committedScene && isolatedWriter.engine()==engine;
            var scene=cancelledDelegatedScene;
            consumeRevokedInputs(events,isolated,engine,
                    scene!=null && !scene.returned && scene.engine==engine && scene.nativeBattle!=null
                    && scene.submitted ? scene.nativeExit : null);
            return;
        }
        // A confirmed return clears the lease before any input/pause path can renew it.
        if(engine!=null&&isCampaignBattle(engine)&&finishConfirmedReplicaScene(engine))return;
        maintainReplicaVictoryHold(engine);
        if(maintainDelegatedReconnectHold(engine)){
            consumeCombatPauseKeys(events,()->{if(delegated.authority()&&!combatPauseUiOpen(engine))manualCombatPause=!manualCombatPause;});
            // RC8 accepts deployment-panel clicks even while the simulation is paused.
            var ui=engine.getCombatUI();
            if (ui!=null && ui.isShowingDeploymentDialog()) consumeRevokedInputs(events,true);
            return;
        }
        if(!reinforcementInputDisabled&&isSessionActive()&&service.isConnected()&&sharedBattleTransition!=null&&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE&&deploymentRuntime!=null&&deploymentRuntime.active()){
            try{reinforcementButton.capture(engine,events,()->deploymentRuntime.request(clock.getAsLong()));}
            catch(RuntimeException|LinkageError ex){reinforcementInputDisabled=true;CoopLog.warn(CoopBattleBridge.class,"Coop reinforcement input disabled after error; normal pilot capture continues",ex);}
        }
        if(isSessionActive() && localBattleActive && (isBattleAuthority()
                || sharedBattleTransition!=null&&session.localPlayerId().equals(sharedBattleTransition.authorityPlayerId())))
            terminalExit.capture(engine,events);
        captureCombatPause(engine,events);
        releaseReplicaUiPause(engine);
        if(engine!=null&&sharedCombatInputReady())CoopCombatClock.maintain(engine);
        if (!isSessionActive() || !service.isConnected() || !isBattleReplica())return;
        tacticalInput.replicaScope(fleetCommandReplicaBattle(),session.peerSessionId());
        if (authorityEngineReplica != null && sharedCombatInputReady())
            tacticalInput.before(engine, events, session.localPlayerId(), this::tacticalId);
        capturedInputCalls++;
        if(events!=null)for(var event:events)if(event!=null){capturedInputEvents++;if(event.isConsumed())consumedInputEvents++;}
        inputBlockReason=inputBlockReason(engine);
        if (inputBlockReason.equals("ready")) {
            combatInputCollector.capture(events);
        } else {
            combatInputCollector.releaseControls();
            // RC8 toggles the owner's pilot mode during a manual pause as well.
            // Preserve only that edge. Never retain movement, fire or a deploy input.
            if (inputBlockReason.equals("command-ui")
                    || inputBlockReason.equals("native-paused") && sharedCombatInputReady()
                        && livePilot(engine)) {
                combatInputCollector.captureAutopilot(events);
            }
        }
        if(authorityEngineReplica!=null){authorityEngineReplica.localPilotReady(sharedCombatInputReady()&&inputBlockReason.equals("ready"),combatInputCollector.autopilot());authorityEngineReplica.localFireMask(combatInputCollector.state().weaponGroupMask());}
    }
    private static boolean livePilot(CombatEngineAPI engine) {
        var player=engine.getPlayerShip();
        return player!=null && !player.isShuttlePod() && player.isAlive() && !player.isHulk();
    }
    private static String inputBlockReason(CombatEngineAPI engine){
        if(engine==null)return "no-engine";
        if(engine.isUIShowingDialog())return "dialog";
        var ui=engine.getCombatUI();
        if(ui!=null&&ui.isShowingDeploymentDialog())return "deployment";
        if(ui!=null&&ui.isShowingCommandUI())return "command-ui";
        if(engine.isPaused())return "native-paused";
        return livePilot(engine)?"ready":"spectator";
    }
    private final CoopCombatTerminalExit terminalExit=new CoopCombatTerminalExit();
    private final CoopCombatSpectatorExit spectatorExit=new CoopCombatSpectatorExit();
    private final CoopCombatWipeExit wipeExit=new CoopCombatWipeExit();
    private CoopCombatPauseState combatPause=new CoopCombatPauseState();
    private record PauseScope(String session,String battle,String authority){}
    private record PauseSnapshot(String epoch,String lease,long revision,boolean paused){}
    private record PauseSent(String epoch,String lease,long revision,long nextAt){}
    private PauseScope combatPauseScope;private String combatPauseEpoch="";
    private boolean manualCombatPause;private PauseSnapshot pendingCombatPause;
    private final Map<String,PauseSent> pauseSent=new LinkedHashMap<>();
    private record PauseAcknowledged(String epoch,String lease,long revision,String authorityLease){}
    private final Map<String,PauseAcknowledged> pauseAcknowledged=new LinkedHashMap<>();
    private final Set<String> pauseRequired=new LinkedHashSet<>();
    private String pauseAuthorityLease(){return delegated!=null&&delegated.binding()!=null?delegated.binding().leases().getOrDefault(delegated.binding().authority(),""):"";}
    private boolean currentReplicaPauseKnown(){return combatStreams.client()!=null&&combatPause.known()&&combatPauseEpoch.equals(combatStreams.client().epoch())&&combatStreams.client().belongs(session.sessionId(),sharedBattleTransition.battleId(),sharedBattleTransition.authorityPlayerId(),session.peerSessionId());}
    private boolean combatPeerInputReady(String player,String lease){
        if(lease==null||lease.isBlank())return false;var peer=readyFleetCommandPeer(player);if(peer==null||!lease.equals(peer.peerSessionId()))return false;
        if(combatStreams.server()!=null&&!combatStreams.server().readyForInput(player,lease)){pauseRequired.add(player);pauseAcknowledged.remove(player);return false;}
        if(!pauseRequired.contains(player))return true;var ack=pauseAcknowledged.get(player);
        return ack!=null&&combatStreams.sender()!=null&&ack.epoch().equals(combatStreams.sender().epoch)&&ack.lease().equals(lease)&&ack.revision()==combatPause.revision()&&ack.authorityLease().equals(pauseAuthorityLease());
    }
    private void invalidateUnavailableCombatInputs(Map<String,String> leases){
        var ready=new LinkedHashMap<>(leases);ready.entrySet().removeIf(e->!combatPeerInputReady(e.getKey(),e.getValue()));
        if(combatAuthorityModel!=null)combatAuthorityModel.syncPeerSessionBindings(ready);
        queuedCombatInputs.removeIf(i->!Objects.equals(ready.get(i.authenticatedPlayerId()),i.command().peerSessionId()));
        participantDeployer.retainPlayers(ready.keySet());
        combatPilots.retainPlayers(ready.keySet());
    }
    private void ensureCombatPause(){
        var scope=sharedBattleTransition==null?null:new PauseScope(session.sessionId(),sharedBattleTransition.battleId(),sharedBattleTransition.authorityPlayerId());
        if(!Objects.equals(scope,combatPauseScope)){combatPauseScope=scope;combatPause=new CoopCombatPauseState();combatPauseEpoch="";manualCombatPause=false;pendingCombatPause=null;pauseSent.clear();pauseRequired.clear();pauseAcknowledged.clear();}
    }
    private boolean sharedCombatPauseReady(){return sharedCombatInputReady()&&sharedBattleTransition.sessionId().equals(session.sessionId());}
    private boolean combatPauseInputReady(){return sharedCombatPauseReady()||service.role()==CoopConnectionRole.HOST&&localBattleActive&&sawCombatFrame&&localBattleSharesTransition
            &&sharedBattleTransition!=null&&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE
            &&Objects.equals(session.sessionId(),sharedBattleTransition.sessionId())&&localPauseAuthority();}
    private boolean localPauseAuthority(){return isBattleAuthority()&&sharedBattleTransition!=null&&session.localPlayerId().equals(sharedBattleTransition.authorityPlayerId());}
    private boolean combatPauseUiOpen(CombatEngineAPI engine){
        var ui=engine.getCombatUI();return engine.isUIShowingDialog()||ui!=null&&(ui.isShowingCommandUI()||ui.isShowingDeploymentDialog());
    }
    private boolean combatPauseHeld(){
        return replicaStreamPaused||delegatedSceneHold||delegatedReconnectEngine!=null||delegated!=null&&delegated.faulted()
                ||combatPause.known()&&combatPause.paused()
                ||isBattleReplica()&&sharedCombatPauseReady()&&(!combatPause.known()||combatStreams.client()==null
                    ||!combatStreams.client().belongs(session.sessionId(),sharedBattleTransition.battleId(),sharedBattleTransition.authorityPlayerId(),session.peerSessionId())||!combatPauseEpoch.equals(combatStreams.client().epoch()));
    }
    private void pausePilotInputs(boolean paused){
        if(combatAuthorityModel!=null){
            // Before releasing a short pause, consume already queued commands while
            // still suspended, so retries cannot resurrect their old sequence.
            if(paused||combatAuthorityModel.inputsPaused()){
                combatAuthorityModel.pauseInputs(true);
                for(AuthenticatedCombatInput item; (item=queuedCombatInputs.pollFirst())!=null;)
                    combatAuthorityModel.submitInput(item.command(),item.authenticatedPlayerId(),item.receivedAtMillis());
            }
            combatAuthorityModel.pauseInputs(paused);
        }
        if(paused){combatInputCollector.releaseControls();inputRedundancy.clear();if(combatStreams.client()!=null)combatStreams.client().discardPausedInput();combatPilots.clearInputs();}
    }
    /** A normal frame merges presses; reconnect handling supplies its per-press action. */
    private static boolean consumeCombatPauseKeys(List<InputEventAPI> events,Runnable pressed){
        if(events==null)return false;
        boolean toggle=false;
        for(var event:events){
            if(event==null||event.isConsumed()||!event.isControlDownEvent("GENERAL_PAUSE"))continue;
            boolean repeat=event.isRepeat();event.consume();
            if(repeat)continue;
            toggle=true;if(pressed!=null)pressed.run();
        }
        return toggle;
    }
    private void captureCombatPause(CombatEngineAPI engine,List<InputEventAPI> events){
        if(!combatPauseInputReady()||engine==null||!isCampaignBattle(engine))return;
        ensureCombatPause();
        if(consumeCombatPauseKeys(events,null)&&localPauseAuthority()&&!combatPauseUiOpen(engine))manualCombatPause=!manualCombatPause;
        driveCombatPause(engine);
    }
    private void handleCombatPause(CoopMessages.Message message){
        if(delegated!=null&&delegated.binding()!=null&&!delegatedDispatch)return;
        if(message!=null&&isBattleAuthority()&&sharedCombatPauseReady()&&combatStreams.sender()!=null&&session.sessionId().equals(message.sessionId())){
            try{var p=CoopMessages.payload(message);var peer=readyFleetCommandPeer(message.senderId());
                if("ACK".equals(p.requiredString("action"))&&peer!=null&&sharedBattleTransition.isParticipant(message.senderId())
                        &&sharedBattleTransition.battleId().equals(p.requiredString("battleId"))&&session.localPlayerId().equals(p.requiredString("target"))
                        &&combatStreams.sender().epoch.equals(p.requiredString("epoch"))&&peer.peerSessionId().equals(p.requiredString("lease"))
                        &&p.requiredLong("revision")==combatPause.revision()&&pauseAuthorityLease().equals(p.optionalString("authorityLease","")))
                    pauseAcknowledged.put(message.senderId(),new PauseAcknowledged(combatStreams.sender().epoch,peer.peerSessionId(),combatPause.revision(),pauseAuthorityLease()));
            }catch(RuntimeException ignored){}return;
        }
        if(message==null||!sharedCombatPauseReady()||!isBattleReplica()||!session.sessionId().equals(message.sessionId())
                ||!sharedBattleTransition.authorityPlayerId().equals(message.senderId()))return;
        if(delegated!=null&&delegated.binding()!=null){if(!delegatedDispatch||delegated.faulted()||!delegated.trustedActor(message.senderId())||!delegated.binding().battleId().equals(sharedBattleTransition.battleId()))return;}
        else if(!session.remotePlayerId().equals(message.senderId()))return;
        try{
            var p=CoopMessages.payload(message);if(!"STATE".equals(p.requiredString("action"))||!sharedBattleTransition.battleId().equals(p.requiredString("battleId"))
                    ||!session.localPlayerId().equals(p.requiredString("target"))||!Objects.equals(session.peerSessionId(),p.requiredString("lease"))||!pauseAuthorityLease().equals(p.optionalString("authorityLease","")))return;
            String epoch=p.requiredString("epoch");long revision=p.requiredLong("revision"),value=p.requiredLong("paused");
            if(epoch.isBlank()||epoch.length()>128||revision<0||(value!=0&&value!=1))return;
            ensureCombatPause();ensureSyncClient(message.senderId(),sharedBattleTransition.battleId());
            if(combatStreams.client().retiredEpoch(epoch))return;
            var snapshot=new PauseSnapshot(epoch,p.requiredString("lease"),revision,value==1);
            if(epoch.equals(combatStreams.client().epoch())){refreshCombatPause();acceptCombatPause(snapshot);}
            else if(pendingCombatPause==null||!pendingCombatPause.epoch().equals(epoch)||revision>pendingCombatPause.revision())pendingCombatPause=snapshot;
        }catch(RuntimeException ex){CoopLog.warn(CoopBattleBridge.class,"Coop invalid combat pause ignored");}
    }
    private void acceptCombatPause(PauseSnapshot snapshot){
        if(combatStreams.client()==null||!snapshot.epoch().equals(combatStreams.client().epoch())||!Objects.equals(snapshot.lease(),session.peerSessionId()))return;
        if(combatPause.accept(snapshot.revision(),snapshot.paused())){
            if(authorityEngineReplica!=null)authorityEngineReplica.sourcePauseChanged(snapshot.paused(),clock.getAsLong());
            pausePilotInputs(snapshot.paused());
            CoopLog.info(CoopBattleBridge.class,"Coop combat pause received battle="+sharedBattleTransition.battleId()+" authority="+sharedBattleTransition.authorityPlayerId()+" paused="+snapshot.paused()+" revision="+snapshot.revision());
        }
        if(combatPause.known()&&snapshot.revision()==combatPause.revision()){
            var data=new CoopCombatSyncJson().put("action","ACK").put("battleId",sharedBattleTransition.battleId()).put("target",sharedBattleTransition.authorityPlayerId()).put("epoch",snapshot.epoch()).put("lease",snapshot.lease()).put("revision",snapshot.revision()).put("authorityLease",pauseAuthorityLease());
            var ack=new CoopMessages.Message(CoopMessages.Type.COMBAT_PAUSE,session.sessionId(),service.nextSeq(),clock.getAsLong(),data.toString());
            if(delegated!=null&&delegated.replica())service.send(ack);else service.sendToPeerIfConnected(sharedBattleTransition.authorityPlayerId(),ack);
        }
    }
    /** Decoder HELLO may become visible after PAUSE on the combat thread. One candidate is enough. */
    private void refreshCombatPause(){
        if(combatStreams.client()==null||!isBattleReplica())return;String epoch=combatStreams.client().epoch();
        if(!combatPauseEpoch.equals(epoch)){combatPauseEpoch=epoch;combatPause=new CoopCombatPauseState();}
        var pending=pendingCombatPause;if(pending!=null){if(combatStreams.client().retiredEpoch(pending.epoch()))pendingCombatPause=null;else if(epoch.equals(pending.epoch())){pendingCombatPause=null;acceptCombatPause(pending);}}
    }
    private void broadcastCombatPause(long now){
        if(!localPauseAuthority()||!sharedCombatPauseReady()||combatStreams.sender()==null||!combatStreams.sender().belongs(session.sessionId(),sharedBattleTransition.battleId(),session.localPlayerId()))return;
        var leases=new LinkedHashMap<String,String>();
        if(delegated!=null&&delegated.authority())leases.putAll(delegated.replicaLeases());
        else for(var peer:CoopCombatFrameRecipientPolicy.readyRecipients(session.peerRegistry(),session.sessionId()))if(sharedBattleTransition.acceptedParticipantPlayerIds().contains(peer.playerId()))leases.put(peer.playerId(),peer.peerSessionId());
        pauseSent.keySet().retainAll(leases.keySet());String epoch=combatStreams.sender().epoch;
        for(var entry:leases.entrySet()){
            String target=entry.getKey(),lease=entry.getValue();var prior=pauseSent.get(target);
            if(prior!=null&&prior.epoch().equals(epoch)&&prior.lease().equals(lease)&&prior.revision()==combatPause.revision()&&now<prior.nextAt())continue;
            // A slow recipient never becomes an ACK barrier for the authority or another peer.
            pauseSent.put(target,new PauseSent(epoch,lease,combatPause.revision(),now+1000));
            var raw=CoopMessages.combatPause(session.sessionId(),service.nextSeq(),now,sharedBattleTransition.battleId(),combatPause.paused(),combatPause.revision(),epoch,target,lease);
            var message=new CoopMessages.Message(raw.type(),raw.sessionId(),raw.seq(),raw.sentAtMillis(),new CoopCombatSyncJson(raw.payloadJson()).put("authorityLease",pauseAuthorityLease()).toString());
            try{if(delegated!=null&&delegated.authority())service.send(message);else service.sendToPeerIfConnected(target,message);}
            catch(RuntimeException ex){CoopLog.warn(CoopBattleBridge.class,"Coop combat pause delivery will retry target="+target);}
        }
    }
    private final CombatResumeNotice resumeNotice = new CombatResumeNotice();

    private void driveCombatPause(CombatEngineAPI engine){
        if(engine==null||!combatPauseInputReady()||!isCampaignBattle(engine))return;
        if(terminalExit.maintain(engine)||spectatorExit.maintain(engine)||replicaReturnExit.maintain(engine))return;
        ensureCombatPause();refreshCombatPause();
        if(localPauseAuthority()){
            boolean effective=manualCombatPause||combatPauseUiOpen(engine)&&engine.isPaused()||delegatedSceneHold||delegated!=null&&delegated.faulted();
            if(combatPause.set(effective))CoopLog.info(CoopBattleBridge.class,"Coop combat pause authority battle="+sharedBattleTransition.battleId()+" paused="+effective+" manual="+manualCombatPause+" revision="+combatPause.revision());
        }
        if(sharedCombatPauseReady())CoopCombatClock.maintain(engine);boolean held=combatPauseHeld();pausePilotInputs(held);
        if(held){if(!engine.isPaused())engine.setPaused(true);}
        else if(!combatPauseUiOpen(engine)&&engine.isPaused())engine.setPaused(false);
        releaseReplicaUiPause(engine);
        var hud = engine.getCombatUI();
        float elapsed=engine.getTotalElapsedTime(false);
        if (resumeNotice.observe(combatPauseScope, held || engine.isPaused() || combatPauseUiOpen(engine) || replicaStreamPaused,
                hud != null && combatPause.known() && !combatPause.paused(), elapsed,combatPause.revision())) {
            hud.addMessage(0, "联机战斗已继续。上方 Paused 是之前的暂停记录，无需再按空格。");
            CoopLog.info(getClass(), "Coop native resume notice revision=" + combatPause.revision());
        }
        if (hud!=null && resumeNotice.recent(elapsed))
            engine.maintainStatusForPlayerShip("coop.stream.pause",null,"联机战斗","已继续",false);
        broadcastCombatPause(clock.getAsLong());
    }

    private long replicaUiPauseReleases;
    private void releaseReplicaUiPause(CombatEngineAPI engine){
        if(engine==null||!isCampaignBattle(engine)||!isBattleReplica()||!sharedCombatInputReady()||combatPauseHeld()
                ||delegated!=null&&delegated.faulted()||latestRemoteAuthorityFrame==null
                ||latestRemoteAuthorityFrame.simulationMillis()<=0)return;
        long now=clock.getAsLong();
        if(latestRemoteAuthorityReceivedAtMillis<=0||now<latestRemoteAuthorityReceivedAtMillis
                ||now-latestRemoteAuthorityReceivedAtMillis>CoopCombatStreamHealth.STALL_MILLIS)return;
        boolean paused=engine.isPaused();
        if(CoopCombatReplicaUiClock.release(engine)&&paused)replicaUiPauseReleases++;
    }

    private void releaseReplicaStagingPause(CombatEngineAPI engine){
        if(engine==null||!isCampaignBattle(engine)||replicaStagingPauseReleased||!isBattleReplica()||!sharedCombatInputReady()||combatPauseHeld()||latestRemoteAuthorityFrame==null
                ||latestRemoteAuthorityFrame.simulationMillis()<=0)return;
        var ui=engine.getCombatUI();
        if(engine.isUIShowingDialog()||ui!=null&&(ui.isShowingDeploymentDialog()||ui.isShowingCommandUI()))return;
        replicaStagingPauseReleased=true;
        if(engine.isPaused()){engine.setPaused(false);CoopLog.info(CoopBattleBridge.class,"Coop replica released native staging pause after progressing authority frame; authority pause state retained");}
    }

    /** Queues a packet only after CoopNetPump authenticates its outer sender token. */
    public void enqueueCombatInput(String authenticatedSenderId, CoopCombatInputCommand command,
                                   long receivedAtMillis) {
        if (closed || !isBattleAuthority() || !service.isConnected()
                || !sharedCombatInputReady() || authenticatedSenderId == null || command == null
                || receivedAtMillis < 0 || !authenticatedSenderId.equals(command.playerId())
                || !session.sessionId().equals(command.sessionId())
                || !sharedBattleTransition.battleId().equals(command.battleId())
                || !sharedBattleTransition.isParticipant(authenticatedSenderId)) {
            return;
        }
        coop.session.CoopPeerSessionRegistry.PeerSnapshot senderPeer =
                readyFleetCommandPeer(authenticatedSenderId);
        if (senderPeer == null || senderPeer.status() != coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                || !senderPeer.handshakeValidated() || !senderPeer.seedLocked()
                || senderPeer.peerSessionId() == null
                || !senderPeer.peerSessionId().equals(command.peerSessionId())
                || !combatPeerInputReady(authenticatedSenderId,command.peerSessionId())) {
            // The outer sender token authenticates the player id; this second lease check scopes
            // queued pilot input to that player's current accepted connection and rejects stale
            // datagrams after reconnect. It deliberately fails closed when the peer is not ready.
            return;
        }
        if (queuedCombatInputs.size() >= MAX_QUEUED_COMBAT_INPUTS) {
            // Keep newer pilot state; input is a latest-wins stream, not a reliable action queue.
            queuedCombatInputs.pollFirst();
        }
        queuedCombatInputs.addLast(new AuthenticatedCombatInput(authenticatedSenderId, command, receivedAtMillis));
    }

    @FunctionalInterface
    public interface CombatEntityMapper {
        /** Returns an authenticated stable entity ID, or null when the ship is not a remote player-owned mirror. */
        String entityIdForRemoteOwner(ShipAPI ship);
    }

    private record AuthenticatedCombatInput(String authenticatedPlayerId, CoopCombatInputCommand command,
                                            long receivedAtMillis) { }

    /**
     * Gives the bridge a bounded path to dispatch combat-safe TCP control messages while Starsector
     * is in COMBAT (the EveryFrameScript campaign pump is not advanced in that state).
     */
    public void setCombatInboundDrainer(Runnable drainer) {
        this.combatInboundDrainer = drainer == null ? () -> { } : drainer;
    }

    /** Exposed for diagnostics/tests; does not imply that an engine scene has been replicated. */
    public CoopBattleTransition.Phase sharedTransitionPhase() {
        return sharedBattleTransition == null ? CoopBattleTransition.Phase.CAMPAIGN
                : sharedBattleTransition.phase();
    }

    // ---- pure decision helpers (unit-tested) -----------------------------------------------------

    /** The shared-pause combat intent: either side fighting holds both clocks. */
    public static boolean combatPauseIntent(boolean localBattleActive, boolean remoteBattleActive) {
        return localBattleActive || remoteBattleActive;
    }

    /** The loud log line for a battle result that can never be sent because the session died. */
    public static String discardedResultMessage(String battleId, String enemySummary) {
        return "Coop DISCARDED battle result: connection lost while battle " + battleId
                + " (" + (enemySummary == null || enemySummary.isEmpty() ? "unknown enemy" : enemySummary)
                + ") was still running. BATTLE_END was never sent; the battle finishes locally and the"
                + " host's authoritative state reconciles it on the next session (Phase 15).";
    }

    /** A local battle that never reached a combat frame within the timeout was rejected by the engine. */
    public static boolean isStartTimedOut(boolean sawCombatFrame, long ageMillis) {
        return !sawCombatFrame && ageMillis > BATTLE_START_TIMEOUT_MILLIS;
    }

    /**
     * The engaging client's battle ends on the first campaign frame after combat — but only once a
     * real combat frame has been seen, because {@code startBattle} queues the state transition and the
     * campaign pump can run one more frame first (observed in the Phase 14 spike).
     */
    public static boolean isLocalBattleOver(boolean localBattleActive, boolean sawCombatFrame,
                                            boolean inCampaignState) {
        return localBattleActive && sawCombatFrame && inCampaignState;
    }

    /** What {@code drivePendingResult} does with the parked result this frame (Phase 15). */
    enum PendingResultAction { HOLD_AND_RENEW, WAIT, BUILD, BUILD_TIMED_OUT }

    /**
     * Pure wait/build decision for the parked battle result, split out for tests. An open dialog
     * always holds-and-renews — it is never a timeout condition (class doc); the timeout only expires
     * against the genuinely wedged states (battle flag stuck, game state never back to campaign).
     */
    static PendingResultAction pendingResultAction(boolean dialogOpen, boolean battleActive,
                                                   boolean inCampaign, long queuedAtMillis,
                                                   long nowMillis) {
        if (dialogOpen) {
            return PendingResultAction.HOLD_AND_RENEW;
        }
        boolean timedOut = nowMillis - queuedAtMillis > PENDING_ACTION_TIMEOUT_MILLIS;
        if (!timedOut && (battleActive || !inCampaign)) {
            return PendingResultAction.WAIT;
        }
        return timedOut ? PendingResultAction.BUILD_TIMED_OUT : PendingResultAction.BUILD;
    }

    // ---- combat-thread entry point ---------------------------------------------------------------

    /**
     * One combat frame on the engaging client. Begins the coop battle on the first frame and then
     * captures/sends {@code BATTLE_STATUS} on the throttle. Never throws.
     */
    private final CoopCombatStreamHealth replicaStreamHealth=new CoopCombatStreamHealth();
    private boolean replicaStreamPaused,replicaStreamPriorPause;
    private boolean holdReplicaForStream(CombatEngineAPI engine,long now){
        boolean active=authorityEngineReplica!=null&&localBattleActive&&localBattleSharesTransition
                &&sharedBattleTransition!=null&&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE;
        boolean hold=replicaStreamHealth.update(active,isSessionActive()&&service.isConnected(),
                latestRemoteAuthorityReceivedAtMillis,now)||(active&&combatStreams.client()!=null&&combatStreams.client().holding());
        if(hold){
            boolean deliberate=isSessionActive() && service.isConnected() && combatPause.known() && combatPause.paused();
            if(engine.getCombatUI()!=null)
                engine.maintainStatusForPlayerShip("coop.stream.pause",null,"联机战斗",
                        deliberate?"已暂停，等待权威端继续":"更新中断，等待重新同步",true);
            if(!replicaStreamPaused){
                replicaStreamPriorPause=engine.isPaused();replicaStreamPaused=true;combatInputCollector.releaseControls();
                if(resumeNotice.announceWait(combatPauseScope,combatPause.revision(),engine.getTotalElapsedTime(false),deliberate)) {
                    if(deliberate) queueBanner("联机：战斗已暂停，等待权威端同步后继续。");
                    else queueBanner("联机：战场更新中断，已暂停等待同步。请勿继续结算；若连接无法恢复，请退出至主菜单并保留双方日志。");
                }
                CoopLog.warn(CoopBattleBridge.class,"Coop replica stream stalled; holding combat reason="+(combatStreams.client()==null?"missing stream":combatStreams.client().failure())+" ageMs="+(latestRemoteAuthorityReceivedAtMillis<=0?-1:Math.max(0,now-latestRemoteAuthorityReceivedAtMillis)));
            }
            engine.setPaused(true);flushCombatBanners(engine);return true;
        }
        if(replicaStreamPaused){replicaStreamPaused=false;engine.setPaused(combatPauseHeld()||engine.isUIShowingDialog());
            CoopLog.info(CoopBattleBridge.class,"Coop replica stream resumed or entered return transition");}
        return false;
    }

    private void releaseAuthorityReconnectHold(){
        // This marker owns retained stream state only; native pause belongs to the host.
        reconnectAuthorityEngine=null;
    }
    boolean maintainAuthorityReconnectHold(CombatEngineAPI engine){
        boolean activeBattleSession=isSessionActive()&&sharedBattleTransition!=null
                &&sharedBattleTransition.sessionId().equals(session.sessionId());
        boolean connectedSession=activeBattleSession&&service.isConnected();
        boolean eligible=engine!=null&&isCampaignBattle(engine)&&service.role()==CoopConnectionRole.HOST
                &&(activeBattleSession||isCommittedAuthorityScene(engine))&&localBattleActive&&localBattleSharesTransition
                &&sharedBattleTransition!=null
                &&sharedBattleTransition.phase().committedOpen()
                &&(combatAuthorityCaptureBattleId.isBlank()||combatAuthorityCaptureBattleId.equals(sharedBattleTransition.battleId()));
        if(!eligible||connectedSession||reconnectAuthorityEngine!=null&&reconnectAuthorityEngine!=engine){
            releaseAuthorityReconnectHold();
        }
        if(!eligible||connectedSession)return false;
        if(reconnectAuthorityEngine==null){
            reconnectAuthorityEngine=engine;
            CoopLog.info(CoopBattleBridge.class,"Coop authority stream retained during reconnect tick="+combatAuthorityTick);
        }
        // A disconnected guest cannot hold the authority's native simulation or leave its
        // last input pressed. Keep stream/journal state for authenticated recovery and final loss.
        queuedCombatInputs.clear();restoreCombatPilotAis();return true;
    }

    private CombatEngineAPI delegatedReconnectEngine;private boolean delegatedReconnectPriorPause;
    private CombatEngineAPI ownedDelegatedCombatEngine(){
        if(delegated==null||delegated.binding()==null||sharedBattleTransition==null)return null;
        String battle=sharedBattleTransition.battleId(),sid=sharedBattleTransition.sessionId();
        if(committedScene!=null&&committedScene.battle().equals(battle)&&committedScene.session().equals(sid)&&committedScene.transition().equals(sharedBattleTransition.transitionId()))return committedScene.engine();
        if(deploymentEntryEngine!=null&&deploymentEntryBattle.equals(battle)&&deploymentEntrySession.equals(sid))return deploymentEntryEngine;
        return null;
    }
    private boolean foreignDelegatedCombatEngine(CombatEngineAPI engine){var owned=ownedDelegatedCombatEngine();return engine!=null&&owned!=null&&engine!=owned;}
    private boolean maintainDelegatedReconnectHold(CombatEngineAPI engine){
        if(delegated==null||delegated.binding()==null||engine==null||ownedDelegatedCombatEngine()!=engine)return false;
        boolean sameScene=sharedBattleTransition!=null&&sharedBattleTransition.battleId().equals(delegated.binding().battleId())
                &&sharedBattleTransition.sessionId().equals(session.sessionId())&&isCampaignBattle(engine);
        if(!sameScene){delegatedReconnectEngine=null;return false;}
        if(delegatedReconnectEngine!=null&&delegatedReconnectEngine!=engine)delegatedReconnectEngine=null;
        boolean hold=!isSessionActive()||!service.isConnected()||!delegated.localReady()||delegated.faulted();
        if(hold){
            if(delegatedReconnectEngine==null){delegatedReconnectEngine=engine;delegatedReconnectPriorPause=engine.isPaused()&&!manualCombatPause;}
            queuedCombatInputs.clear();participantDeployer.clearRequests();restoreCombatPilotAis();
            if(combatAuthorityModel!=null){combatAuthorityModel.syncPeerSessionBindings(Map.of());combatAuthorityModel.pauseInputs(true);}
            combatInputCollector.releaseControls();inputRedundancy.clear();if(combatStreams.client()!=null)combatStreams.client().discardPausedInput();
            engine.setPaused(true);return true;
        }
        if(delegatedReconnectEngine==engine){delegatedReconnectEngine=null;engine.setPaused(delegatedReconnectPriorPause||manualCombatPause||combatPauseUiOpen(engine));}
        return false;
    }

    private final CoopCombatFrameProfiler frameProfiler=new CoopCombatFrameProfiler();
    public void onCombatFrame(CombatEngineAPI engine,long nowMillis){if(closed||foreignDelegatedCombatEngine(engine)||maintainCancelledDelegatedScene(engine))return;long wall=frameProfiler.begin(),cpu=CoopCombatFrameProfiler.cpu();try{coop.util.CoopPerformanceDiagnostics.context(service.role().name(),isBattleAuthority()?"authority":isBattleReplica()?"replica":"inactive");advanceCombatFrame(engine,nowMillis);}finally{frameProfiler.end(wall,cpu);}}
    /** Fixed frame order; each phase rechecks live state at the same effect boundary as before. */
    private void advanceCombatFrame(CombatEngineAPI engine, long nowMillis) {
        drainCombatConnectionControl(engine);
        if(maintainCancelledDelegatedScene(engine))return;
        if(hostedTransfer!=null && engine==deploymentEntryEngine && sharedBattleTransition!=null
                && sharedBattleTransition.phase().entryPending() && hostedTransfer.child.equals(sharedBattleTransition.battleId())
                && isSessionActive() && !checkHostedTransfer(clock.getAsLong())) {
            if (!maintainCancelledDelegatedScene(engine)) engine.setPaused(true);
            return;
        }
        if (rejectChangedCombatSession()) return;
        if (finishTerminalCombatFrame(engine)) return;
        maintainReplicaVictoryHold(engine);
        publishAuthorityTerminalBeforeHolds(engine, nowMillis);
        if (holdOrResetCombatConnection(engine, nowMillis)) return;
        try {
            if (!isCampaignBattle(engine)) return;
            if (!prepareCombatSceneFrame(engine, nowMillis)) return;
            if(isBattleReplica() && authorityEngineReplica!=null && sharedCombatInputReady() && livePilot(engine)
                    && engine.getCombatUI()!=null && !engine.getCombatUI().isShowingDeploymentDialog())
                combatInputCollector.afterNativeUi(engine);
            driveCombatPilotInput(engine, nowMillis);
            publishAuthorityCombatTerminal(engine,nowMillis);
            updateVideoFallbackControl(nowMillis);
            retryPendingFleetCommand(nowMillis);
            applyPendingFleetCommands(engine, nowMillis);
            if (isBattleReplica() && authorityEngineReplica != null && sharedCombatInputReady()) {
                tacticalInput.replicaScope(fleetCommandReplicaBattle(),session.peerSessionId());
                tacticalInput.after(engine, session.localPlayerId(), this::tacticalId);
                var command = tacticalInput.nextReplicaOrder(latestRemoteAuthorityFrame);
                if (command != null && submitFleetCommand(command.action(), command.member(), command.target(), command.nativeOrder(), nowMillis, true)) tacticalInput.sent();
            }
            driveOptionalNativeVideo(nowMillis);
            publishCombatFrameStatus(engine, nowMillis);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop battle status capture failed", ex);
        }
    }

    private void drainCombatConnectionControl(CombatEngineAPI engine) {
        // Run connection control even while the replica is frozen or its socket is down.
        if(engine!=null&&isCampaignBattle(engine)){
            fleetCommandEngine=isBattleAuthority()?engine:null;
            fleetCommandEngineBattleId=sharedBattleTransition==null?"":sharedBattleTransition.battleId();
            long inboundStarted=coop.util.CoopPerformanceDiagnostics.start();
            try{combatInboundDrainer.run();}
            finally{coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.COMBAT_INBOUND,inboundStarted);}
        }
    }

    private boolean rejectChangedCombatSession() {
        if(localBattleActive&&sharedBattleTransition!=null&&isSessionActive()
                &&!sharedBattleTransition.sessionId().equals(session.sessionId())){
            // A new canonical session cannot acquire the prior native scene's controls,
            // deployment or result stream. The host may still finish that scene locally.
            resetCombatInputState();
            return true;
        }
        return false;
    }

    private boolean finishTerminalCombatFrame(CombatEngineAPI engine) {
        // A terminal result already authenticated before a link failure may release the local UI.
        // Do this before fault/stream pause guards; it does not authorize settlement or a new winner.
        try {
            if(engine!=null && isCampaignBattle(engine)
                    && (finishConfirmedReplicaScene(engine)||terminalExit.maintain(engine)||spectatorExit.maintain(engine)))return true;
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop confirmed local return will retry",ex);}
        return false;
    }

    private void publishAuthorityTerminalBeforeHolds(CombatEngineAPI engine, long nowMillis) {
        // Native victory remains authoritative while every guest is offline. Publish it
        // before the disconnected-scene retention path, which deliberately skips stream work.
        try {
            if(engine!=null&&isCampaignBattle(engine)&&(isSessionActive()||isCommittedAuthorityScene(engine))){
                finishExpiredSeats(engine,nowMillis);
                publishAuthorityCombatTerminal(engine,nowMillis);
                if(sharedBattleTransition!=null
                        &&(sharedBattleTransition.phase()==CoopBattleTransition.Phase.RETURNING
                            ||sharedBattleTransition.phase()==CoopBattleTransition.Phase.RETURN_READY))
                    pruneDisconnectedBattleGuests(nowMillis);
            }
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop authority terminal will retry",ex);}
    }

    private boolean holdOrResetCombatConnection(CombatEngineAPI engine, long nowMillis) {
        if(maintainAuthorityReconnectHold(engine))return true;
        if(maintainDelegatedReconnectHold(engine))return true;
        if(engine!=null&&authorityEngineReplica!=null&&(!isSessionActive()||!service.isConnected())
                &&holdReplicaForStream(engine,nowMillis))return true;
        if (engine == null || !isSessionActive() || !service.isConnected()) {
            // The campaign pump stops advancing during tactical combat. If the link dies here,
            // returning early would leave the host's remote-mirror ShipAIPlugin installed with its
            // last accepted input for the rest of the battle. Fail closed on the combat thread:
            // neutralize held controls, restore every captured pre-Coop AI, and expire any guest
            // presentation state even though normal campaign cleanup cannot run until combat ends.
            try {
                resetCombatInputState();
                resetOptionalCombatFeatures();
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBattleBridge.class,
                        "Coop could not clean up combat controls after session loss", ex);
            }
            return true;
        }
        return false;
    }

    private boolean prepareCombatSceneFrame(CombatEngineAPI engine, long nowMillis) {
        // The campaign EveryFrameScript is stopped in COMBAT. Pull only battle-control messages
        // here; CoopNetPump defers all campaign mutations until the first campaign frame again.
        // Capture the live engine before draining requests. Admission and execution both rebuild
        // the host-derived allowlist; clients cannot supply membership or tactical-side rights.
        fleetCommandEngine = isBattleAuthority() ? engine : null;
        fleetCommandEngineBattleId = sharedBattleTransition == null ? "" : sharedBattleTransition.battleId();
        // Connection/battle messages were drained above, including during a stream hold.
        // An already authenticated terminal result may release this replica's UI even if
        // another participant disconnected. Settlement remains blocked by the existing journal.
        if(finishConfirmedReplicaScene(engine)||terminalExit.maintain(engine)||spectatorExit.maintain(engine))return false;
        if(delegated!=null)delegated.tick(null);
        if(delegated!=null&&delegated.faulted()){engine.setPaused(true);return false;}
        flushCombatBanners(engine);
        pruneDisconnectedBattleGuests(nowMillis);
        driveSharedTransitionInCombat(nowMillis);
        beginLocalBattleFromFrame(engine);
        recordSoloShip(engine);
        deployFragmentsSupport(engine);
        sawCombatFrame = true;
        maintainReplicaVictoryHold(engine);
        prepareDeploymentEntry(engine,false);
        maintainDelegatedScenePause(engine);
        if (isBattleReplica()) tryCompleteGuestTransitionScene(nowMillis);
        if(isBattleAuthority() && sharedCombatInputReady())combatAuthorityCapture.observeProjectiles(engine);
        releaseReplicaStagingPause(engine);
        tickDeploymentPool(engine,nowMillis);
        return true;
    }

    private void deployFragmentsSupport(CombatEngineAPI engine) {
        if (delegated == null || !delegated.authority() || !isBattleAuthority() || !matchesCommittedScene(engine)
                || !delegated.binding().battleId().equals(localBattleId) || !localBattleNpcFleetIds.contains(delegated.binding().target())
                || engine.getCustomData().putIfAbsent("coop.checkedFragmentsSupport", Boolean.TRUE) != null) return;
        try {
            coop.career.NexFragmentsSupport.deploy(Global.getSector(), engine, delegated.binding().target(), session.localPlayerId(), localBattleId);
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopBattleBridge.class, "Could not join the licensed Fragments combat support", failure);
        }
    }

    private void beginLocalBattleFromFrame(CombatEngineAPI engine) {
        if (localBattleActive) return;
        // The kind cannot be read off the engine — a handoff battle and a right-click battle
        // enter combat through the identical dialog seam — so it is carried in from the
        // encounter this client was pushed into, if any.
        boolean fromHandoff = !engageDialogFleetId.isEmpty();
        String enemy = CoopBattleEngineReadings.describeEnemy(engine);
        // Phase 15: the opposing host-owned fleets have to be identified now, while the
        // battle still exists. After it, a destroyed fleet is simply gone and there is
        // nothing left to name.
        List<String> opponents = opponentCoopFleetIds(engine,
                service.role() == CoopConnectionRole.HOST);
        if (opponents.isEmpty() && fromHandoff) {
            opponents = List.of(engageDialogFleetId);
        }
        beginLocalBattle(engine,
                fromHandoff ? CoopMessages.BattleKind.ENGAGE_GUEST : CoopMessages.BattleKind.PLAYER,
                enemy.isEmpty() ? engageDialogFleetName : enemy,
                opponents);
        engageDialogBecameBattle |= fromHandoff;
    }

    private void maintainDelegatedScenePause(CombatEngineAPI engine) {
        if (delegated == null || !delegated.authority()) return;
        boolean wait = sharedBattleTransition != null && preparingBattleScene(sharedBattleTransition.phase());
        if (wait) {
            if (!delegatedSceneHold) {
                delegatedPriorPause = engine.isPaused();
                delegatedSceneHold = true;
            }
            engine.setPaused(true);
            return;
        }
        if (!delegatedSceneHold) return;
        delegatedSceneHold = false;
        engine.setPaused(combatPauseHeld() || combatPauseUiOpen(engine) && delegatedPriorPause);
    }

    private static boolean preparingBattleScene(CoopBattleTransition.Phase phase) {
        return phase == CoopBattleTransition.Phase.STARTING || phase == CoopBattleTransition.Phase.SCENE_READY;
    }

    private void publishCombatFrameStatus(CombatEngineAPI engine, long nowMillis) {
        if (nowMillis < nextStatusAtMillis) {
            return;
        }
        nextStatusAtMillis = nowMillis + STATUS_INTERVAL_MILLIS;
        sendStatus(engine);
        // Keep the guest's mirror freeze alive for the whole fight. Its timeout is wall-clock and
        // the campaign pump is not running to refresh it, so a battle longer than the timeout
        // would come back to an already-thawed mirror and the inbound set backlog would resurrect
        // the fleet before the result could be built. Re-marking is an idempotent map write.
        // Only the ids need re-marking here — the begin edge itself already fired from
        // beginLocalBattle, empty list included.
        if (!localBattleNpcFleetIds.isEmpty()) {
            notifyBattleBegun(localBattleNpcFleetIds);
        }
    }

    private boolean sharedCombatInputReady() {
        return localBattleActive && sawCombatFrame && localBattleSharesTransition
                && isSessionActive() && service.isConnected() && sharedBattleTransition != null
                && sharedBattleTransition.phase() == CoopBattleTransition.Phase.ACTIVE
                && !sharedBattleTransition.battleId().isBlank();
    }

    /**
     * D9 minimal control loop. Guests send intent; only the host consumes it and installs a pilot-AI
     * adapter on mirror ships it can resolve through the owner/member registry. Shield toggle state,
     * target aim and authoritative scene replication remain out of scope.
     */
    private final CoopCombatAllySurvival allySurvival=new CoopCombatAllySurvival();
    private void driveCombatPilotInput(CombatEngineAPI engine, long nowMillis) {
        if(finishConfirmedReplicaScene(engine))return;
        pruneUnacceptedStagingShips(engine);
        if(sharedCombatInputReady()){
            var replica=isBattleReplica()?authorityEngineReplica:null;
            Set<String> ledger=replica!=null&&deploymentRuntime!=null
                    ?deploymentRuntime.replicaLedgerPlayers(engine,sharedBattleTransition.battleId()):Set.of();
            allySurvival.advance(engine,session.localPlayerId(),sharedBattleTransition,ledger,ship->{
                String id=replica!=null?replica.entityId(ship):combatEntityMapper.entityIdForRemoteOwner(ship);
                return id==null||id.isBlank()?"":CoopBattleEntityId.fromWireKey(id).playerId();
            });
        }
        if(replicaStreamPaused&&sharedBattleTransition!=null&&sharedBattleTransition.phase()!=CoopBattleTransition.Phase.ACTIVE)
            holdReplicaForStream(engine,nowMillis);
        driveCombatPause(engine);
        if (engine == null || !sharedCombatInputReady()) {
            maintainUnreadyCombatInput(engine, nowMillis);
            return;
        }
        String sharedBattleId = sharedBattleTransition.battleId();
        if (isBattleReplica()) {
            driveReplicaCombatInput(engine, nowMillis, sharedBattleId);
            return;
        }
        if (isBattleAuthority()) {
            applyQueuedCombatInputs(engine, nowMillis, sharedBattleId);
            bindAuthorityRecoveryRound();
            observeNativePilot(engine,sharedBattleId);
            participantJournal.observe(engine.getShips(),ship->combatEntityMapper.entityIdForRemoteOwner(ship),(id,ship)->{
                if(!participantJournal.has(id)){
                    CoopLog.info(getClass(),"Coop deployment OBSERVED battle="+sharedBattleId+" entity="+id
                            +" inPlay="+engine.isEntityInPlay(ship)+" time="+nowMillis);
                    if (participation!=null && participation.owns(sharedBattleTransition)) participation.observed(id);
                }else CoopLog.info(getClass(),"Coop deployment evidence changed battle="+sharedBattleId+" entity="+id);
                if(recoveryBattle!=null)rewardService().observeRecoveryParticipant(recoveryBattle,recoveryRound,id,ship);
            });
            sendAuthorityStateFrame(engine, nowMillis, sharedBattleId);
        }
    }

    private void maintainUnreadyCombatInput(CombatEngineAPI engine, long nowMillis) {
        if(isBattleAuthority()&&localBattleActive&&sharedBattleTransition!=null
                &&sharedBattleTransition.phase().returnPending())return;
        // RETURN_BEGIN has already asked the engine to end. Do not tear down the replica
        // or restore native AI before that deferred engine transition actually completes.
        if (engine != null && isBattleReplica() && localBattleActive
                && authorityEngineReplica != null
                && sharedBattleTransition.phase().returnPending()) {
            finishConfirmedReplicaScene(engine);
            return;
        }
        if (engine!=null && isBattleReplica() && localBattleActive
                && sharedTransitionActive() && localBattleSharesTransition
                && preparingBattleScene(sharedBattleTransition.phase())) {
            ensureAuthorityEngineReplica(engine,sharedBattleTransition.battleId());
            authorityEngineReplica.localPilotReady(false,false);
            authorityEngineReplica.advance(nowMillis);
            return;
        }
        if (combatAuthorityModel != null || !queuedCombatInputs.isEmpty()) {
            queuedCombatInputs.clear();
            combatAuthorityModel = null;
            combatAuthorityModelBattleId = "";
            restoreCombatPilotAis();
        }
        if (!combatAuthorityCaptureBattleId.isBlank() || authorityGhostRenderer != null
                || authorityFrameAssembler != null || authorityFrameReplica != null) {
            resetCombatAuthorityState();
        }
        if (!localBattleActive) combatInputCollector.reset();
    }

    private void driveReplicaCombatInput(CombatEngineAPI engine, long nowMillis, String sharedBattleId) {
        ensureAuthorityEngineReplica(engine, sharedBattleId);
        var ownFleet=Global.getSector()==null?null:Global.getSector().getPlayerFleet();
        var selection=CoopCombatDeploymentSelection.members(engine,ownFleet);
        var pilot=CoopCombatDeploymentSelection.pilot(engine,selection);
        authorityEngineReplica.preferControlMember(pilot==null?"":pilot.getFleetMemberId());
        long flushStarted=coop.util.CoopPerformanceDiagnostics.start();
        try{flushEntityStream(nowMillis);}
        finally{coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.REPLICA_FLUSH,flushStarted);}
        driveCombatPause(engine);
        if(holdReplicaForStream(engine,nowMillis))return;
        ensureAuthorityGhostRenderer(engine,sharedBattleId);
        if(lastReplicaAdvanceAt>0)replicaGapPeakMs=Math.max(replicaGapPeakMs,Math.max(0,nowMillis-lastReplicaAdvanceAt));
        lastReplicaAdvanceAt=nowMillis;
        long replicaStarted=System.nanoTime();
        boolean pilotReady = inputBlockReason.equals("ready");
        authorityEngineReplica.localPilotReady(pilotReady,combatInputCollector.autopilot());
        authorityEngineReplica.localFireMask(pilotReady?combatInputCollector.state().weaponGroupMask():0);
        authorityEngineReplica.advance(nowMillis);
        long replicaAdvanceUs=(System.nanoTime()-replicaStarted)/1000;
        if(combatStreams.client()!=null)combatStreams.client().applicationCost(replicaAdvanceUs);
        coop.util.CoopPerformanceDiagnostics.sample(coop.util.CoopPerformanceDiagnostics.Stage.REPLICA_ADVANCE,replicaAdvanceUs*1000);
        replicaPeakUs=Math.max(replicaPeakUs,replicaAdvanceUs);
        publishReplicaInputDiagnostics(engine, nowMillis, sharedBattleId, replicaAdvanceUs);
        sendLocalCombatInput(engine, nowMillis, sharedBattleId);
    }

    private void publishReplicaInputDiagnostics(CombatEngineAPI engine, long nowMillis,
                                                String sharedBattleId, long replicaAdvanceUs) {
        if (nowMillis>=nextReplicaStatsAt) {
            nextReplicaStatsAt=nowMillis+10000;
            String detail="Coop real ship replica observedAtMillis="+nowMillis+" battle="+sharedBattleId+" localPlayer="+session.localPlayerId()+" role="+service.role()+" combatRole=replica "+authorityEngineReplica.statistics()+" replicaUiPauseReleases="+replicaUiPauseReleases
                +" nativePaused="+engine.isPaused()+" nativeFrameSeconds="+engine.getElapsedInLastFrame()
                +" deploymentPanel="+(engine.getCombatUI()!=null&&engine.getCombatUI().isShowingDeploymentDialog())
                +" commandPanel="+(engine.getCombatUI()!=null&&engine.getCombatUI().isShowingCommandUI())
                +" playerMember="+(engine.getPlayerShip()==null?"none":engine.getPlayerShip().getFleetMemberId())+" replicaAdvanceUs="+replicaAdvanceUs
                +" replicaPeakUs="+replicaPeakUs+" replicaGapPeakMs="+replicaGapPeakMs
                +" "+(combatStreams.client()==null?"":combatStreams.client().statistics())
                +" frames="+(authorityFrameAssembler==null?0:authorityFrameAssembler.completedFrameCount())
                +" rejectedChunks="+(authorityFrameAssembler==null?0:authorityFrameAssembler.rejectedChunkCount())
                +" pendingFrames="+(authorityFrameAssembler==null?0:authorityFrameAssembler.pendingFrameCount())
                +" "+(combatStreams.receiver()==null?"":combatStreams.receiver().statistics())
                +" "+(authorityFrameAssembler==null?"":authorityFrameAssembler.decodeStatistics())
                +" localFrameAgeMs="+(latestRemoteAuthorityReceivedAtMillis<=0?-1:Math.max(0,nowMillis-latestRemoteAuthorityReceivedAtMillis));
            CoopLog.info(CoopBattleBridge.class,detail);
            coop.util.CoopPerformanceDiagnostics.battleDetail(coop.util.CoopPerformanceDiagnostics.DetailKind.REPLICA,detail);
        }
    }

    /** The all-declined solo path never enters applyQueuedCombatInputs. Guard it too. */
    private void pruneUnacceptedStagingShips(CombatEngineAPI engine){
        if(engine==null||!localBattleActive||!isBattleAuthority()||!isSessionActive()||!service.isConnected()
                ||sharedBattleTransition==null||sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE
                ||localBattleNpcFleetIds.stream().noneMatch(sharedTransitionNpcFleetIds::contains))return;
        var owners=sharedBattleTransition.phase()==CoopBattleTransition.Phase.ABORTED?Set.<String>of():sharedBattleTransition.acceptedParticipantPlayerIds();
        try{var ships=engine.getShips();if(ships==null)return;
            for(var ship:new ArrayList<>(ships))if(ship!=null&&!ship.isHulk()){
                var id=combatEntityMapper.entityIdForRemoteOwner(ship);if(id==null||id.isBlank())continue;
                var owner=CoopBattleEntityId.fromWireKey(id).playerId();
                if(!owner.equals(session.localPlayerId())&&!owners.contains(owner))engine.removeEntity(ship);
            }
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop staging participant admission check incomplete",ex);}
    }

    private void sendLocalCombatInput(CombatEngineAPI engine, long nowMillis, String sharedBattleId) {
        if(!currentReplicaPauseKnown()||combatStreams.client()!=null&&combatStreams.client().holding())return;
        if (!inputFrameCadence.due(nowMillis,engine.isPaused(),false)){if(combatStreams.server()!=null)combatStreams.server().tick(nowMillis);return;}
        ShipAPI ship;
        try {
            ship = engine.getPlayerShip();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        var fleet=Global.getSector()==null?null:Global.getSector().getPlayerFleet();
        var selected=CoopCombatDeploymentSelection.members(engine,fleet);
        // A lost UDP deployment must not turn a pilot into a permanent spectator.
        // Only forward this player's current native selection, never a reserve or an input.
        var stream=combatStreams.client();
        if(stream!=null && delegated!=null && delegated.replica() && !combatPauseHeld()
                && stream.belongs(session.sessionId(),sharedBattleId,sharedBattleTransition.authorityPlayerId(),session.peerSessionId())){
            var ids=selected.stream().map(com.fs.starfarer.api.fleet.FleetMemberAPI::getId)
                    .filter(java.util.Objects::nonNull).toList();
            if(!sharedBattleId.equals(selectionRound)||!selectionAudit.equals(ids)){
                selectionRound=sharedBattleId;selectionAudit=ids;
                CoopLog.info(getClass(),"Coop deployment SELECTED battle="+sharedBattleId+" owner="+session.localPlayerId()
                        +" members="+ids+" time="+nowMillis);
            }
            stream.sampleDeployment(ids,nowMillis);
        }
        ShipAPI chosen=CoopCombatDeploymentSelection.pilot(engine,selected);
        if(chosen==null){sendSpectatorCombatInput(engine,nowMillis,sharedBattleId,selected.size());return;}
        sendPilotedCombatInput(engine,nowMillis,sharedBattleId,ship,selected.size());
    }

    private void sendSpectatorCombatInput(CombatEngineAPI engine,long nowMillis,String sharedBattleId,int selectedCount){
        // A deployment request must not depend on a flagship already having an authority replica.
        combatInputCollector.releaseControls();
        if(!guestPilotMemberId.isEmpty()){
            CoopLog.info(CoopBattleBridge.class,"Coop local control returned to native spectator previous="+guestPilotMemberId+" deployed="+selectedCount);
            guestPilotMemberId="";guestShieldIntent=-1;
        }
        if(authorityEngineReplica!=null)authorityEngineReplica.preferControlMember("");
        String lease=session.peerSessionId();if(lease==null||lease.isBlank())return;
        var manifest=new CoopCombatInputCommand(session.sessionId(),sharedBattleId,session.localPlayerId(),lease,
            ++combatInputSequence,Math.max(0,nowMillis),
            CoopCombatInputCommand.deploymentIdentity(session.localPlayerId()),
            0,0,0,0,-1,false,false,"").withAutopilot(true).withDeployment(deploymentPage(engine));
        service.sendDatagram(inputRedundancy.encode(manifest,nowMillis));service.flushOutbound();
    }

    private void sendPilotedCombatInput(CombatEngineAPI engine,long nowMillis,String sharedBattleId,
                                       ShipAPI ship,int selectedCount){
        if(authorityEngineReplica!=null)authorityEngineReplica.preferControlMember(ship.getFleetMemberId());
        String memberId;
        try {
            memberId = ship.getFleetMemberId();
        } catch (RuntimeException | LinkageError ex) {
            memberId = null;
        }
        if (memberId == null || memberId.isBlank()) {
            CoopLog.debug(CoopBattleBridge.class, "Coop combat input not sent: player ship has no stable fleet-member ID");
            return;
        }
        if(!memberId.equals(guestPilotMemberId)){
            CoopLog.info(CoopBattleBridge.class,"Coop local native pilot selected member="+memberId+" deployed="+selectedCount);
            guestPilotMemberId=memberId;guestShieldIntent=-1;
        }
        if(combatInputCollector.takeTargetRequest())CoopCombatTargeting.select(engine,ship,target->authorityEngineReplica==null||!authorityEngineReplica.entityId(target).isEmpty()&&authorityEngineReplica.present(target));
        syncSelectedWeaponGroup(ship);
        combatInputCollector.sampleWeaponGroups(ship);
        if(inputBlockReason.equals("ready"))combatInputCollector.sampleMouse();
        CoopCombatPilotInputCollector.State input = combatInputCollector.snapshotAndClearTransientRequests();
        if (input.shieldToggleRequested()) {
            boolean active=guestShieldIntent>=0 ? guestShieldIntent==1
                    : (ship.getShield()!=null ? ship.getShield().isOn() : ship.isPhased());
            guestShieldIntent=active?0:1;
        }
        String peerSessionId = session.peerSessionId();
        if (peerSessionId == null || peerSessionId.isBlank()) {
            CoopLog.debug(CoopBattleBridge.class, "Coop pilot input not sent: host-issued peer session lease is unavailable");
            return;
        }
        CoopCombatInputCommand command = new CoopCombatInputCommand(session.sessionId(), sharedBattleId,
                session.localPlayerId(), peerSessionId, ++combatInputSequence, Math.max(0L, nowMillis),
                new CoopBattleEntityId(session.localPlayerId(), memberId).wireKey(),
                input.throttle(), input.strafe(), input.turn(), input.weaponGroupMask(), guestShieldIntent,
                input.ventRequested(), input.systemActivationRequested()||combatInputCollector.heldGuidance(ship), authorityEngineReplica==null?"":authorityEngineReplica.entityId(ship.getShipTarget())).withAim(ship.getMouseTarget()).withDeployment(deploymentPage(engine)).withTurnToCursor(input.turnToCursor()).withAutopilot(combatInputCollector.autopilot()).withWeaponControl(combatInputCollector.autofireMask(),combatInputCollector.selectedGroup());
        publishLocalCombatInput(engine,nowMillis,ship,memberId,input,command);
    }

    private void publishLocalCombatInput(CombatEngineAPI engine,long nowMillis,ShipAPI ship,String memberId,
                                        CoopCombatPilotInputCollector.State input,CoopCombatInputCommand command){
        var client=combatStreams.client();
        if(client!=null){
            if(input.ventRequested()||input.systemActivationRequested())client.important(command);
            client.prefer(command.controlledEntityId());
        }
        String packet = inputRedundancy.encode(command,nowMillis);
        if (CoopMessages.utf8Length(packet) > CoopNetService.MAX_DATAGRAM_BYTES) {
            CoopLog.warn(CoopBattleBridge.class, "Coop pilot input packet exceeded UDP payload cap; dropped");
            return;
        }
        service.sendDatagram(packet);
        if(nowMillis>=nextInputDiagnosticAt){nextInputDiagnosticAt=nowMillis+5000;
            CoopLog.info(CoopBattleBridge.class,"Coop pilot input sent seq="+command.inputSequence()+" captureCalls="+capturedInputCalls
                +" events="+capturedInputEvents+" consumed="+consumedInputEvents+" gate="+inputBlockReason
                +" paused="+engine.isPaused()+" autopilot="+command.autopilot()+" throttle="+input.throttle()+" strafe="+input.strafe()+" turn="+input.turn()
                +" redundancy="+inputRedundancy.redundantPackets()+" redundancyOmitted="+inputRedundancy.omittedPackets()+" fireMask="+input.weaponGroupMask()+" autofireMask="+command.autofireGroupMask()+" holdFire="+ship.isHoldFire()+" selectedGroup="+command.selectedWeaponGroup()+" shield="+guestShieldIntent+" member="+memberId);
        }
        service.flushOutbound();
    }

    private String commissionKillSource(ShipAPI ship) {
        if (!isBattleAuthority() || sharedBattleTransition == null
                || !sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)) return null;
        String entity = combatEntityMapper.entityIdForRemoteOwner(ship);
        if (entity != null && !entity.isBlank()) return participantJournal.witnessed(entity, ship) ? entity : null;
        if (delegated == null || !delegated.authority() || recoveryBattle == null || ship.getOwner() != 0
                || !sharedBattleTransition.battleId().equals(recoveryRound)) return null;
        var sector = Global.getSector();
        var playerFleet = sector == null ? null : sector.getPlayerFleet();
        var member = ship.getFleetMember();
        if (playerFleet == null || member == null || member.getId() == null || !member.getId().equals(ship.getFleetMemberId())
                || recoveryBattle.getSourceFleet(member) != playerFleet) return null;
        return new CoopBattleEntityId(session.localPlayerId(), member.getId()).wireKey();
    }

    public void setCommissionRoster(java.util.function.Function<String, Set<String>> roster) {
        commissionRoster = Objects.requireNonNull(roster);
    }

    private void captureCommerceRosters(CoopDelegatedBattleCoordinator.Binding binding) {
        var sector = Global.getSector();
        if (sector == null || binding.authority().equals(session.localPlayerId())) return;
        try {
            var round = coop.career.CoopEncounterRounds.get(sector.getPersistentData(), binding.battleId());
            coop.career.CoopCommerceRetaliation.open(sector, round, id -> lookUpBattleFleet(sector, id).fleet());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not freeze the original commerce fleets", ex);
        }
    }

    private void rememberCommissionTarget(CoopDelegatedBattleCoordinator.Binding binding) {
        try {
            if (commissionTargets.containsKey(binding.battleId())) return;
            var sector = Global.getSector();
            var fleet = binding.target().startsWith(CoopStationFleetIdentity.PREFIX)
                    ? CoopStationFleetIdentity.resolve(sector, binding.target()) : lookUpBattleFleet(sector, binding.target()).fleet();
            if (fleet != null && fleet.isStationMode()) {
                coop.career.CoopPatherBaseBounty.bind(sector, session.localPlayerId(), binding.battleId(),
                        binding.authority(), binding.target(), fleet);
            }
            var target = coop.career.CoopCommissionBattleRewards.snapshot(sector,
                    fleet, coop.fleet.CoopGuestMirrorHandle.current(binding.authority()));
            if (target == null) return;
            if (CoopWorldEvidence.known(sector.getPersistentData(),binding.battleId())) {
                coop.career.CoopDelegatedRewardBasis.freeze(sector.getPersistentData(),binding.battleId(),binding.target(),
                        binding.authority(),session.localPlayerId(),binding.permit(),target,
                        Global.getSettings().getFloat("factionCommissionBounty"));
                return;
            }
            if (commissionTargets.size() >= 64) commissionTargets.remove(commissionTargets.keySet().iterator().next());
            commissionTargets.put(binding.battleId(), target);
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not freeze delegated commission target identity", unavailable);
        }
    }

    private List<String> deploymentPage(CombatEngineAPI engine) {
        List<String> ids=new ArrayList<>();
        try {
            var fleet=Global.getSector()==null?null:Global.getSector().getPlayerFleet();
            if(fleet==null)return ids;
            for(var member:CoopCombatDeploymentSelection.members(engine,fleet))ids.add(member.getId());
        } catch(RuntimeException|LinkageError ex) { return List.of(); }
        java.util.Collections.sort(ids);
        if(ids.isEmpty())return ids;
        List<String> page=new ArrayList<>();int length=0;
        for(int i=0;i<Math.min(12,ids.size());i++) {
            String id=ids.get((guestDeploymentCursor+i)%ids.size());
            int n=CoopCombatEngineReplica.pack(List.of(id)).length()+1;
            if(length+n>512)break;page.add(id);length+=n;
        }
        guestDeploymentCursor=(guestDeploymentCursor+Math.max(1,page.size()))%ids.size();
        return page;
    }

    /**
     * Phase 34D10 host send loop. The snapshot is copied from the actual CombatEngine only while
     * the session's shared battle is ACTIVE; compression/chunking keeps each UDP datagram MTU-safe.
     */
    private void closeEncoder() { combatStreams.closeEncoder(); }
    private void flushCompletedCombatFrames(String battleId, long nowMillis) {
        var encoder = combatStreams.encoder();
        if (encoder == null) return;
        for (var output = encoder.poll(); output != null; output = encoder.poll()) {
            if (!output.frame().belongsTo(session.sessionId(), battleId, session.localPlayerId())) continue;
            if (output.error() != null) {
                CoopLog.warn(CoopBattleBridge.class, "Coop background combat encoding failed", output.error());
                continue;
            }
            int bytes = output.packets().stream().mapToInt(CoopMessages::utf8Length).sum();
            combatStreams.encoded(output.statistics(), output.packets().size(), bytes, output.micros());
            encodePeakUs = Math.max(encodePeakUs, output.micros());
            if (combatStreams.server() != null) combatStreams.server().normal(output, nowMillis);
        }
    }

    private void sendAuthorityStateFrame(CombatEngineAPI engine, long nowMillis, String sharedBattleId) {
        flushCompletedCombatFrames(sharedBattleId, nowMillis);
        if (!isBattleAuthority() || !authorityFrameCadence.due(nowMillis,engine.isPaused(),false)){if(combatStreams.server()!=null)combatStreams.server().tick(nowMillis);return;}
        if (!sharedBattleId.equals(combatAuthorityCaptureBattleId)) {
            combatAuthorityCapture.cleanup(engine);
            combatAuthorityCapture.trackKillSources(service.role() == CoopConnectionRole.HOST
                    || delegated != null && delegated.authority() ? this::commissionKillSource : null);
            combatAuthorityCaptureBattleId = sharedBattleId;
            combatAuthorityTick = 0L;capturePeakUs=encodePeakUs=0;
        }
        try {
            long captureStarted=System.nanoTime();
            CoopCombatAuthorityFrame frame = combatAuthorityCapture.capture(engine, session.sessionId(),
                    sharedBattleId, session.localPlayerId(), ++combatAuthorityTick,
                    ship -> combatEntityMapper.entityIdForRemoteOwner(ship),nowMillis).withAuthorityMillis(nowMillis);
            long captureUs=(System.nanoTime()-captureStarted)/1000;
            coop.util.CoopPerformanceDiagnostics.sample(coop.util.CoopPerformanceDiagnostics.Stage.CAPTURE,captureUs*1000);
            if (!combatStreams.ensureAuthority(
                    new CoopCombatStreamLifecycle.AuthorityScope(session.sessionId(), sharedBattleId, session.localPlayerId()),
                    () -> new CoopCombatEntityStream.Sender(session.sessionId(), sharedBattleId,
                            session.localPlayerId(), CoopCombatSyncDetail.configured()),
                    CoopCombatEncodeWorker::new,
                    sender -> new CoopCombatSyncServer(session.sessionId(),sharedBattleId,session.localPlayerId(),sender,new CoopCombatSyncServer.Port(){
                    public void control(String target,CoopCombatSyncJson data){sendSyncControl(target,data);}
                    public boolean datagram(String target,String packet){if(delegated!=null&&delegated.authority()){service.sendDatagram(CoopCombatStreamWire.targetPacket(packet,target));return true;}return service.sendDatagramToPeerIfConnected(target,packet);}
                    public CoopNetService.PeerPressure pressure(String target){return service.peerPressure(target);}
                    public void deployment(String owner,String lease,List<String> page){
                        if(delegated==null||!delegated.authority()||!sharedCombatInputReady()||combatPauseHeld()
                                ||!sharedBattleId.equals(sharedBattleTransition.battleId())
                                ||!sharedBattleTransition.committedParticipantPlayerIds().contains(owner)
                                ||!combatPeerInputReady(owner,lease))return;
                        participantDeployer.requestManifest(owner,page);
                    }
                    public boolean input(CoopCombatInputCommand command,long now){return combatPeerInputReady(command.playerId(),command.peerSessionId())&&combatAuthorityModel!=null&&combatAuthorityModel.submitReliableAction(command,command.playerId(),now).accepted();}
                    public List<CoopCombatEncodeWorker.Input> recovery(long now){return combatAuthorityCapture.recoveryPages(engine,session.sessionId(),sharedBattleId,session.localPlayerId(),++combatAuthorityTick,now,ship->combatEntityMapper.entityIdForRemoteOwner(ship));}
                }))) return;
            var leases=new java.util.LinkedHashMap<String,String>();
            if(delegated!=null&&delegated.authority())leases.putAll(delegated.replicaLeases());
            else for(var peer:CoopCombatFrameRecipientPolicy.readyRecipients(session.peerRegistry(),session.sessionId()))if(sharedBattleTransition.isParticipant(peer.playerId()))leases.put(peer.playerId(),peer.peerSessionId());
            combatStreams.server().recipients(leases,nowMillis);for(var events:combatAuthorityCapture.reliablePages(frame))combatStreams.server().capture(events,nowMillis);combatStreams.server().capture(frame,nowMillis);combatAuthorityCapture.reliableCommitted();
            combatStreams.encoder().offer(new CoopCombatEncodeWorker.Input(frame,combatAuthorityCapture.nativeStates(),nowMillis));
            combatStreams.server().tick(nowMillis);broadcastCombatPause(nowMillis);
            long encodeUs=combatStreams.encodedMicros();capturePeakUs=Math.max(capturePeakUs,captureUs);
            List<coop.session.CoopPeerSessionRegistry.PeerSnapshot> recipients =
                    CoopCombatFrameRecipientPolicy.readyRecipients(session.peerRegistry(), session.sessionId()).stream()
                        .filter(p->sharedBattleTransition!=null && sharedBattleTransition.isParticipant(p.playerId())).toList();
            combatAuthorityCapture.setRemovalRecipients(recipients.stream()
                    .map(coop.session.CoopPeerSessionRegistry.PeerSnapshot::playerId).collect(java.util.stream.Collectors.toSet()));
            if(delegated!=null&&delegated.authority())combatAuthorityCapture.setRemovalRecipients(delegated.binding().replicas());
            if (nowMillis>=nextAuthorityDiagnosticAt) {
                nextAuthorityDiagnosticAt=nowMillis+10000;
                CoopLog.info(CoopBattleBridge.class,"Coop authority transport tick="+combatAuthorityTick
                    +" ships="+frame.shipStates().size()+" chunks="+combatStreams.encodedChunks()
                    +" wireFormat=CEF3 "+combatStreams.encoderStatistics()+" encodedSnapshotsSuperseded="+(combatStreams.encoder()==null?0:combatStreams.encoder().superseded())+" wireBytes="+combatStreams.encodedBytes()
                    +" "+authorityFrameCadence.statistics()+" recipients="+recipients.size()+" queued=0 captureUs="+captureUs+" encodeUs="+encodeUs+" capturePeakUs="+capturePeakUs+" "+combatAuthorityCapture.armorStatistics()+" encodePeakUs="+encodePeakUs+" weapons="+frame.weapons().size()+" firingWeapons="+frame.weapons().stream().filter(CoopCombatAuthorityFrame.WeaponState::firing).count()+" capturedBeams="+frame.beams().size()+" discardedDiscreteActions="+(combatAuthorityModel==null?0:combatAuthorityModel.droppedActionCount())+" phasedShips="+frame.shipStates().stream().filter(CoopCombatAuthorityFrame.ShipState::phased).count()
                    +" missileStates="+frame.entities().stream().filter(e->e.propulsion()!=null).count()
                    +" acceptedPilotPackets="+acceptedPilotPackets+" acceptedFirePackets="+acceptedFirePackets+" rejectedFirePackets="+rejectedFirePackets
                    +" thrustMissiles="+frame.entities().stream().filter(e->e.propulsion()!=null&&(e.propulsion().commands()&1)!=0&&!e.propulsion().flamedOut()&&!e.propulsion().fizzling()).count());
                combatPilots.diagnostics((entity,diagnostics)->CoopLog.info(CoopBattleBridge.class,
                    "Coop authority pilot entity="+entity+" "+diagnostics));
            }
            service.flushOutbound();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop authoritative combat snapshot skipped tick="
                    + combatAuthorityTick + " battleId=" + sharedBattleId, ex);
        }
    }

    /** Authenticated by the UDP session/sender-token gate before this method is called. */
    public void enqueueAuthorityFrameChunk(String authenticatedSenderId, String body, int envelopeChunk,
                                           long envelopeEpoch, long receivedAtMillis) {
        if (closed || !isBattleReplica() || !service.isConnected()
                || !sharedCombatInputReady() || authenticatedSenderId == null
                || !authenticatedSenderId.equals(delegated!=null&&delegated.binding()!=null?delegated.binding().authority():session.remotePlayerId()) || body == null) return;
        String sharedBattleId = sharedBattleTransition.battleId();
        if (authorityFrameAssembler == null || !sharedBattleId.equals(authorityFrameReplicaBattleId)) {
            authorityFrameAssembler = new CoopCombatAuthorityFrameAssembler(session.sessionId(), sharedBattleId,
                    authenticatedSenderId);
            authorityFrameReplica = new CoopCombatAuthorityReplica(session.sessionId(), sharedBattleId,
                    authenticatedSenderId, true);
            authorityFrameReplicaBattleId = sharedBattleId;
            latestRemoteAuthorityFrame = null;
            latestRemoteCompleteLoadouts = null;
            latestRemoteMotionSamples=Map.of();
            latestRemoteAuthorityReceivedAtMillis = 0L;
        }
        try {
            if(CoopCombatStreamWire.matches(body)){
                ensureSyncClient(authenticatedSenderId,sharedBattleId);
                combatStreams.client().accept(body,envelopeChunk,envelopeEpoch,receivedAtMillis);return;
            }
            if(combatStreams.receiver()!=null)return;
            java.util.Optional<CoopCombatAuthorityFrame> complete = authorityFrameAssembler.accept(
                    authenticatedSenderId, body, envelopeChunk, envelopeEpoch, receivedAtMillis);
            if (complete.isEmpty()) return;
            CoopCombatAuthorityFrame frame = complete.get();
            publishAuthorityFrame(frame,authenticatedSenderId,receivedAtMillis);
        } catch (RuntimeException | LinkageError ex) {
            if (receivedAtMillis>=nextAuthorityDiagnosticAt) {
                nextAuthorityDiagnosticAt=receivedAtMillis+10000;
                CoopLog.warn(CoopBattleBridge.class, "Coop discarded invalid authoritative combat chunk tick="
                        + envelopeChunk + " sender=" + authenticatedSenderId + ": " + ex.getMessage());
            }
        }
    }

    private void publishAuthorityFrame(CoopCombatAuthorityFrame frame,String authenticatedSenderId,long receivedAtMillis){
        publishAuthorityFrame(frame,authenticatedSenderId,receivedAtMillis,Map.of());
    }
    private void publishAuthorityFrame(CoopCombatAuthorityFrame frame,String authenticatedSenderId,long receivedAtMillis,
                                       Map<String,CoopCombatSnapshotBuffer.MotionSample> samples){
        publishAuthorityFrame(frame,authenticatedSenderId,receivedAtMillis,samples,null);
    }
    private void publishAuthorityFrame(CoopCombatAuthorityFrame frame,String authenticatedSenderId,long receivedAtMillis,
                                       Map<String,CoopCombatSnapshotBuffer.MotionSample> samples,
                                       Map<String,List<CoopCombatAuthorityFrame.WeaponState>> loadouts){
        String sharedBattleId=sharedBattleTransition.battleId();
            long diagnosticApply=coop.util.CoopPerformanceDiagnostics.start();
            CoopCombatAuthorityReplica.ApplyResult applied;
            try{applied=authorityFrameReplica.apply(frame, authenticatedSenderId);}
            finally{coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.REPLICA_APPLY,diagnosticApply);}
            if (!applied.applied()) {
                if (receivedAtMillis>=nextAuthorityDiagnosticAt) {
                    nextAuthorityDiagnosticAt=receivedAtMillis+10000;
                    CoopLog.warn(CoopBattleBridge.class, "Coop rejected authority frame tick="+frame.authorityTick()+" reason="+applied.status());
                }
                return;
            }
            coop.util.CoopPerformanceDiagnostics.receivedState(0,sharedBattleId,frame.authorityMillis()>=0?frame.authorityMillis():frame.simulationMillis(),receivedAtMillis);
            latestRemoteAuthorityFrame = frame;
            latestRemoteCompleteLoadouts = loadouts;
            latestRemoteAuthorityReceivedAtMillis = receivedAtMillis;
            latestRemoteMotionSamples=samples;
            if (authorityEngineReplica != null && sharedBattleId.equals(authorityEngineReplicaBattle)) {
                if(loadouts!=null)authorityEngineReplica.completeLoadouts(loadouts);
                authorityEngineReplica.offer(frame,receivedAtMillis,samples);
            }
            if (authorityGhostRenderer != null && sharedBattleId.equals(authorityGhostBattleId)) {
                // The replica has already authenticated and deduplicated these hit events. Forward
                // only newly accepted events to the presentation adapter; it must never apply damage.
                authorityGhostRenderer.offer(frame, authenticatedSenderId, receivedAtMillis,
                        applied.newHitEvents());
            }
    }
    private void sendSyncControl(String target,CoopCombatSyncJson data){
        if (closed) return;
        var message=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,session.sessionId(),service.nextSeq(),clock.getAsLong(),data.toString(),session.localPlayerId());
        if(service.role()==CoopConnectionRole.HOST)service.sendToPeerIfConnected(target,message);else service.send(message);
    }
    private void ensureSyncClient(String authority, String battle) {
        String lease = session.peerSessionId();
        combatStreams.ensureReplica(
                new CoopCombatStreamLifecycle.ReplicaScope(session.sessionId(), battle, authority, lease),
                () -> { combatPauseEpoch = ""; combatPause = new CoopCombatPauseState(); pendingCombatPause = null; },
                () -> new CoopCombatSyncClient(session.sessionId(), battle, authority, session.localPlayerId(), lease,
                        data -> sendSyncControl(authority, data)),
                client -> client.overloaded("replica connection recreated: authenticated baseline required"));
    }
    private void handleSyncControl(CoopMessages.Message message){
        if(!isSessionActive()||!sharedCombatInputReady()||!session.sessionId().equals(message.sessionId()))return;
        if(isBattleAuthority()){if(combatStreams.server()!=null)combatStreams.server().handle(message,clock.getAsLong());return;}
        if(!isBattleReplica())return;String authority=delegated!=null&&delegated.binding()!=null?delegated.binding().authority():session.remotePlayerId();
        if(!authority.equals(message.senderId()))return;ensureSyncClient(authority,sharedBattleTransition.battleId());combatStreams.client().control(message,clock.getAsLong());
    }
    private void flushEntityStream(long now){
        if(combatStreams.client()!=null){
            long overflows=service.inboundDatagramOverflows();if(combatStreams.observeInboundOverflows(overflows)){combatStreams.client().overloaded("bounded transport lane overflow");}
            var publication=combatStreams.client().poll();refreshCombatPause();
            if(publication!=null){long started=System.nanoTime();
                if(authorityFrameReplica==null||publication.baseline())authorityFrameReplica=new CoopCombatAuthorityReplica(session.sessionId(),publication.frame().battleId(),combatStreams.client().authority,true);
                if(authorityEngineReplica!=null){if(publication.baseline())authorityEngineReplica.baseline(now,publication.frame().simulationMillis());authorityEngineReplica.nativeStates(publication.runtime());authorityEngineReplica.reliableRemovals(publication.removals());}
                publishAuthorityFrame(publication.frame(),combatStreams.client().authority,publication.received(),publication.motion(),publication.completeLoadouts());
                combatStreams.client().applied(publication,(System.nanoTime()-started)/1000,now);
                if(!publication.requests().isEmpty())service.send(CoopMessages.combatEntityRequest(session.sessionId(),service.nextSeq(),now,combatStreams.client().battle,publication.requests(),session.peerSessionId()));
            }
            combatStreams.client().tick(now);return;
        }
        if(combatStreams.receiver()==null)return;
        var frame=combatStreams.receiver().flush(now);
        if(frame!=null)publishAuthorityFrame(frame,combatStreams.receiver().authority,combatStreams.receiver().receivedAt(),combatStreams.receiver().motionSamples(),combatStreams.receiver().completeLoadouts());
        if(authorityEngineReplica!=null){
            authorityEngineReplica.nativeStates(combatStreams.receiver().nativeStates());
            for(String id:authorityEngineReplica.missingEntityIds())combatStreams.receiver().requestEntity(id);
        }
        String ids=combatStreams.receiver().requests(now);
        if(!ids.isEmpty())service.send(CoopMessages.combatEntityRequest(session.sessionId(),service.nextSeq(),now,combatStreams.receiver().battle,ids,session.peerSessionId()));
    }
    private void handleEntityRebuildRequest(CoopMessages.Message message){
        if(!isSessionActive()||!service.isConnected()||!isBattleAuthority()||!sharedCombatInputReady()||combatStreams.sender()==null||!session.sessionId().equals(message.sessionId()))return;
        try{
            var p=CoopMessages.payload(message);if(!combatStreams.sender().battle.equals(p.requiredString("battleId")))return;
            String expected;
            if(delegated!=null&&delegated.authority())expected=delegated.replicaLeases().get(message.senderId());
            else{var peer=readyFleetCommandPeer(message.senderId());expected=peer==null?null:peer.peerSessionId();}
            if(expected==null||!expected.equals(p.requiredString("lease"))||!sharedBattleTransition.isParticipant(message.senderId()))return;
            if(combatStreams.server()!=null)combatStreams.server().rebuild(message.senderId(),p.requiredString("ids"),clock.getAsLong());else if(combatStreams.encoder()!=null)combatStreams.encoder().request(message.senderId(),p.requiredString("ids"),clock.getAsLong());else combatStreams.sender().request(message.senderId(),p.requiredString("ids"),clock.getAsLong());
        }catch(RuntimeException ex){CoopLog.warn(CoopBattleBridge.class,"Coop entity rebuild request rejected: "+ex.getMessage());}
    }

    private void ensureAuthorityEngineReplica(CombatEngineAPI engine, String battleId) {
        if (authorityEngineReplica != null && authorityReplicaEngine == engine
                && authorityEngineReplicaBattle.equals(battleId)) return;
        if (authorityEngineReplica != null) authorityEngineReplica.cleanup();
        authorityReplicaEngine = engine; authorityEngineReplicaBattle = battleId;
        replicaPeakUs=replicaGapPeakMs=lastReplicaAdvanceAt=0;
        replicaStreamHealth.reset();replicaStreamPaused=false;
        authorityEngineReplica = new CoopCombatEngineReplica(engine,session.localPlayerId(), removal -> {
            if (!sharedCombatInputReady() || !battleId.equals(sharedBattleTransition.battleId())) return;
            service.send(CoopMessages.combatEntityAck(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                    battleId,removal.entityId(),removal.tick()));
        },combatEntityMapper::entityIdForRemoteOwner,
                service.matchesSakuraGuestRoute(System.getenv(coop.config.CoopSakuraGuestRoute.ENV)));
        // Any local killing blow rerolls the disabled/destroyed choice in RC8.
        // Delegated rounds use HULL_NOTICE, host rounds the authenticated status feed.
        authorityEngineReplica.useAuthorityNotices();
        if(combatPause.known())authorityEngineReplica.sourcePauseChanged(combatPause.paused(),clock.getAsLong());
        if (latestRemoteAuthorityFrame != null) {
            if(latestRemoteCompleteLoadouts!=null)authorityEngineReplica.completeLoadouts(latestRemoteCompleteLoadouts);
            authorityEngineReplica.offer(latestRemoteAuthorityFrame,latestRemoteAuthorityReceivedAtMillis,latestRemoteMotionSamples);
        }
    }

    private void handleEntityRemovalAck(CoopMessages.Message message) {
        if (!isBattleAuthority() || !sharedCombatInputReady()
                || !session.sessionId().equals(message.sessionId()) || readyFleetCommandPeer(message.senderId()) == null) return;
        try {
            var payload = CoopMessages.payload(message);
            if (!sharedBattleTransition.battleId().equals(payload.requiredString("battleId"))) return;
            combatAuthorityCapture.acknowledgeRemoval(payload.requiredString("entityId"),
                    payload.requiredLong("removalTick"), message.senderId());
        } catch (RuntimeException ex) { CoopLog.warn(CoopBattleBridge.class,"Rejected malformed entity removal ACK"); }
    }

    private void ensureAuthorityGhostRenderer(CombatEngineAPI engine, String sharedBattleId) {
        if (service.role() != CoopConnectionRole.GUEST || engine == null) return;
        if (authorityGhostRenderer != null && authorityGhostEngine == engine
                && sharedBattleId.equals(authorityGhostBattleId)) return;
        expireAuthorityGhostRenderer();
        String authorityId = sharedBattleTransition==null?session.remotePlayerId():sharedBattleTransition.authorityPlayerId();
        if (authorityId == null || authorityId.isBlank()) return;
        try {
            authorityGhostRenderer = new CoopCombatAuthorityGhostRenderer(session.sessionId(), sharedBattleId,
                    authorityId, session.localPlayerId(),false);
            authorityGhostRenderEntity = engine.addLayeredRenderingPlugin(authorityGhostRenderer);
            authorityGhostEngine = engine;
            authorityGhostBattleId = sharedBattleId;
            if (latestRemoteAuthorityFrame != null && latestRemoteAuthorityFrame.belongsTo(
                    session.sessionId(), sharedBattleId, authorityId)) {
                // On a late renderer attach, replay the frame's short recent-hit window once.
                // The renderer de-duplicates IDs and expires flashes, so this is safe after delay.
                authorityGhostRenderer.offer(latestRemoteAuthorityFrame, authorityId,
                        latestRemoteAuthorityReceivedAtMillis, latestRemoteAuthorityFrame.hitEvents());
            }
        } catch (RuntimeException | LinkageError ex) {
            expireAuthorityGhostRenderer();
            CoopLog.warn(CoopBattleBridge.class, "Coop could not attach authoritative combat ghost renderer", ex);
        }
    }

    private void expireAuthorityGhostRenderer() {
        CoopCombatAuthorityGhostRenderer renderer = authorityGhostRenderer;
        CombatEngineAPI engine = authorityGhostEngine;
        CombatEntityAPI handle = authorityGhostRenderEntity;
        authorityGhostRenderer = null;
        authorityGhostEngine = null;
        authorityGhostRenderEntity = null;
        authorityGhostBattleId = "";
        if (renderer != null) renderer.expire();
        if (engine != null && handle != null) {
            try { engine.removeObject(handle); } catch (RuntimeException | LinkageError ignored) { }
        }
    }

    private void resetCombatAuthorityState() {
        resetCombatAuthorityState(true);
    }

    private void resetCombatAuthorityState(boolean restoreEngineState) {
        combatStreams.reset();
        if (restoreEngineState && authorityEngineReplica != null) authorityEngineReplica.cleanup();
        authorityEngineReplica = null; authorityReplicaEngine = null; authorityEngineReplicaBattle = "";
        committedScene=null;isolatedWriter=null;
        participantDeployer.resetAuthorityState();participantJournal.clear();
        combatAuthorityCapture.cleanup(null);
        combatAuthorityCaptureBattleId = "";
        combatAuthorityTick = 0L;
        authorityFrameCadence.reset();
        if (authorityFrameAssembler != null) authorityFrameAssembler.clear();
        authorityFrameAssembler = null;
        authorityFrameReplica = null;
        authorityFrameReplicaBattleId = "";
        latestRemoteAuthorityFrame = null;
        latestRemoteCompleteLoadouts = null;
        latestRemoteAuthorityReceivedAtMillis = 0L;
        latestRemoteMotionSamples=Map.of();
        expireAuthorityGhostRenderer();
    }

    private void syncSelectedWeaponGroup(ShipAPI ship) {
        try {
            List<com.fs.starfarer.api.combat.WeaponGroupAPI> groups = ship.getWeaponGroupsCopy();
            com.fs.starfarer.api.combat.WeaponGroupAPI selected = ship.getSelectedGroupAPI();
            if (groups == null || selected == null) return;
            for (int i = 0; i < Math.min(7, groups.size()); i++) {
                if (groups.get(i) == selected) {
                    combatInputCollector.observeSelectedGroup(i);
                    return;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Keep the last group observed from control events if this ship variant exposes no selection.
        }
    }

    private long acceptedPilotPackets,acceptedFirePackets,rejectedFirePackets;
    /** Game-thread order: authorization, mapping, queued input, remaining deployments, native AI. */
    private void applyQueuedCombatInputs(CombatEngineAPI engine, long nowMillis, String sharedBattleId) {
        ensureCombatAuthorityModel(sharedBattleId);
        Map<String, String> activePeerSessions = readyCombatInputPeers();
        invalidateUnavailableCombatInputs(activePeerSessions);
        combatAuthorityModel.syncPeerSessionBindings(activePeerSessions);
        combatAuthorityModel.pauseInputs(combatPauseHeld());
        combatPilots.clearInputs();

        Map<String, ShipAPI> remoteShips = collectRemoteCombatShips(engine);
        if (remoteShips == null) return; // Keep queued input if the native ship list is unavailable.
        markRemoteCombatShipsDeployed(remoteShips);
        if (combatStreams.server() != null) combatAuthorityModel.reliableActions();

        int remainingDeployments = drainQueuedCombatInputs(engine, nowMillis, sharedBattleId,
                activePeerSessions, remoteShips);
        deployRequestedCombatMembers(engine, nowMillis, activePeerSessions, remoteShips, remainingDeployments);
        combatPilots.apply(engine, remoteShips, combatAuthorityModel, nowMillis, combatStreams.server() != null);
    }

    private void ensureCombatAuthorityModel(String sharedBattleId) {
        if (combatAuthorityModel == null || !sharedBattleId.equals(combatAuthorityModelBattleId)) {
            combatAuthorityModel = new CoopCombatAuthorityModel(session.sessionId(), sharedBattleId,
                    session.localPlayerId(), Map.of());
            combatAuthorityModel.requirePeerSessionAuthorization();
            combatAuthorityModel.requireNamespacedPlayerEntities();
            combatAuthorityModelBattleId = sharedBattleId;
        }
    }

    private Map<String, String> readyCombatInputPeers() {
        Map<String, String> active = new LinkedHashMap<>();
        for (coop.session.CoopPeerSessionRegistry.PeerSnapshot peer : session.peerRegistry().snapshot()) {
            if (peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                    && (sharedBattleTransition == null || sharedBattleTransition.isParticipant(peer.playerId()))
                    && peer.handshakeValidated() && peer.seedLocked()
                    && session.sessionId().equals(peer.sessionId())
                    && peer.peerSessionId() != null && !peer.peerSessionId().isBlank()) {
                active.put(peer.playerId(), peer.peerSessionId());
            }
        }
        if (delegated != null && delegated.authority()) {
            active.clear();
            active.putAll(delegated.replicaLeases());
        }
        active.entrySet().removeIf(e -> !combatPeerInputReady(e.getKey(), e.getValue()));
        return active;
    }

    private Map<String, ShipAPI> collectRemoteCombatShips(CombatEngineAPI engine) {
        Map<String, ShipAPI> remoteShips = new LinkedHashMap<>();
        Set<String> ambiguousIds = new java.util.HashSet<>();
        List<ShipAPI> ships;
        try { ships = engine.getShips(); }
        catch (RuntimeException | LinkageError ex) { return null; }
        Set<String> consentOwners = sharedBattleTransition == null ? null
                : sharedBattleTransition.phase() == CoopBattleTransition.Phase.ABORTED
                ? Set.of() : sharedBattleTransition.acceptedParticipantPlayerIds();
        if (ships != null) {
            for (ShipAPI ship : new ArrayList<>(ships)) {
                collectRemoteCombatShip(engine, ship, consentOwners, remoteShips, ambiguousIds);
            }
        }
        return remoteShips;
    }

    private void collectRemoteCombatShip(CombatEngineAPI engine, ShipAPI ship, Set<String> consentOwners,
                                         Map<String, ShipAPI> remoteShips, Set<String> ambiguousIds) {
        if (ship == null || ship.isHulk()) return;
        String entityId;
        try { entityId = combatEntityMapper.entityIdForRemoteOwner(ship); }
        catch (RuntimeException | LinkageError ex) { entityId = null; }
        if (entityId == null || entityId.isBlank()) return;
        try {
            CoopBattleEntityId identity = CoopBattleEntityId.fromWireKey(entityId);
            if (identity.playerId().equals(session.localPlayerId())) return;
            // Native/Nex ally pull-in cannot bypass player consent or the delegated battle roster.
            boolean outsideDelegation = delegated != null && delegated.authority()
                    && !delegated.binding().players().contains(identity.playerId());
            boolean outsideConsent = consentOwners != null && !consentOwners.contains(identity.playerId());
            if (outsideDelegation || outsideConsent) {
                engine.removeEntity(ship);
                return;
            }
            combatAuthorityModel.registerControlledEntity(entityId, identity.playerId());
            if (!ambiguousIds.contains(entityId) && remoteShips.putIfAbsent(entityId, ship) != null) {
                remoteShips.remove(entityId);
                ambiguousIds.add(entityId);
                CoopLog.warn(CoopBattleBridge.class,
                        "Coop duplicate remote combat entity mapping; inputs blocked for " + entityId);
            }
        } catch (IllegalArgumentException ex) {
            // Mapper contract is fail-closed: malformed IDs never become controllable entities.
        }
    }

    private void markRemoteCombatShipsDeployed(Map<String, ShipAPI> remoteShips) {
        participantDeployer.markObserved(remoteShips);
    }

    private int drainQueuedCombatInputs(CombatEngineAPI engine, long nowMillis, String sharedBattleId,
                                        Map<String, String> activePeerSessions, Map<String, ShipAPI> remoteShips) {
        int deployBudget = 2;
        int drained = 0;
        while (!queuedCombatInputs.isEmpty() && drained++ < MAX_QUEUED_COMBAT_INPUTS) {
            AuthenticatedCombatInput item = queuedCombatInputs.pollFirst();
            if (item == null) break;
            if (nowMillis < item.receivedAtMillis() || nowMillis - item.receivedAtMillis() > 1_000L) continue;
            var deploymentPeer = readyFleetCommandPeer(item.authenticatedPlayerId());
            var command = item.command();
            if (!Objects.equals(activePeerSessions.get(item.authenticatedPlayerId()), command.peerSessionId())
                    || !combatPeerInputReady(item.authenticatedPlayerId(), command.peerSessionId())) continue;
            collectCombatDeploymentManifest(item, deploymentPeer, sharedBattleId);
            CoopCombatAuthorityModel.InputResult result = combatAuthorityModel.submitInput(
                    command, item.authenticatedPlayerId(), item.receivedAtMillis());
            if (result.status() == CoopCombatAuthorityModel.InputStatus.UNKNOWN_ENTITY && deployBudget > 0
                    && participantDeployer.beginInputAttempt(command.controlledEntityId(), nowMillis)) {
                String entityId = command.controlledEntityId();
                deployBudget--;
                try {
                    var deployed = participantDeployer.forInput(engine, entityId);
                    if (deployed.noSafeSlot()) continue; // Retain the original retry/counter semantics.
                    if (deployed.ship() != null) {
                        registerDeployedCombatShip(entityId, item.authenticatedPlayerId(), deployed.ship(), remoteShips);
                        result = combatAuthorityModel.submitInput(command, item.authenticatedPlayerId(), item.receivedAtMillis());
                        CoopLog.info(CoopBattleBridge.class, "Coop authority deployed accepted participant ship entityId=" + entityId);
                    }
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopBattleBridge.class, "Coop remote participant deployment will retry entityId=" + entityId, ex);
                }
            }
            recordCombatInputResult(item, result);
        }
        return deployBudget;
    }

    private void collectCombatDeploymentManifest(AuthenticatedCombatInput item,
            coop.session.CoopPeerSessionRegistry.PeerSnapshot peer, String sharedBattleId) {
        CoopCombatInputCommand command = item.command();
        if (peer == null || !session.sessionId().equals(command.sessionId())
                || !sharedBattleId.equals(command.battleId())
                || !item.authenticatedPlayerId().equals(command.playerId())
                || !peer.peerSessionId().equals(command.peerSessionId())) return;
        participantDeployer.requestManifest(item.authenticatedPlayerId(),
                CoopCombatStringListCodec.unpack(command.deployedMembers()));
    }

    private void registerDeployedCombatShip(String entityId, String playerId, ShipAPI ship,
                                           Map<String, ShipAPI> remoteShips) {
        participantDeployer.recordDeployed(entityId);
        if (participation!=null && participation.owns(sharedBattleTransition)) participation.observed(entityId);
        remoteShips.put(entityId, ship);
        combatAuthorityModel.registerControlledEntity(entityId, playerId);
    }

    private void recordCombatInputResult(AuthenticatedCombatInput item, CoopCombatAuthorityModel.InputResult result) {
        if (!result.accepted()) {
            if (item.command().weaponGroupMask() != 0) rejectedFirePackets++;
            if (CoopDebug.diagnosticsEnabled()) {
                CoopLog.debug(CoopBattleBridge.class, "Coop combat input rejected status=" + result.status()
                        + " sender=" + item.authenticatedPlayerId());
            }
            return;
        }
        acceptedPilotPackets++;
        if (item.command().weaponGroupMask() != 0) acceptedFirePackets++;
        combatPilots.accepted(item.command());
    }

    private void deployRequestedCombatMembers(CombatEngineAPI engine, long nowMillis,
            Map<String, String> activePeerSessions, Map<String, ShipAPI> remoteShips, int deployBudget) {
        participantDeployer.deployRequested(engine, nowMillis, activePeerSessions.keySet(), deployBudget,
                deployed -> registerDeployedCombatShip(deployed.entityId(), deployed.playerId(), deployed.ship(), remoteShips));
    }

    private void restoreCombatPilotAis() {
        combatPilots.restore();
    }

    private void resetCombatInputState() {resetCombatInputState(false);}
    private void resetCombatInputState(boolean preserveCapturedInput) {
        releaseAuthorityReconnectHold();delegatedReconnectEngine=null;
        try{CoopCombatClock.clear(Global.getCombatEngine());}catch(RuntimeException|LinkageError ignored){}
        if(!preserveCapturedInput)combatInputCollector.reset();
        replicaStagingPauseReleased=false;
        inputRedundancy.clear();
        nextInputDiagnosticAt=0;
        acceptedPilotPackets=acceptedFirePackets=rejectedFirePackets=0;
        guestShieldIntent=-1;guestPilotMemberId="";combatPilots.clearPlayers();participantDeployer.resetInputState();guestDeploymentCursor=0;
        queuedCombatInputs.clear();
        restoreCombatPilotAis();
        combatAuthorityModel = null;
        combatAuthorityModelBattleId = "";
        combatInputSequence = 0L;
        inputFrameCadence.reset();
        resetCombatAuthorityState();
    }

    /** Real campaign engagement only: never the refit simulator, mission sim, or title screen. */
    private static boolean isCampaignBattle(CombatEngineAPI engine) {
        try {
            return engine.isInCampaign() && !engine.isInCampaignSim() && !engine.isSimulation();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    // ---- campaign-thread entry point -------------------------------------------------------------

    /**
     * Used by the optional CampaignPlugin adapter to keep interception away from guests, friendly
     * fleets, disconnected sessions, and ordinary single-player play.
     */
    public boolean shouldInterceptHostFleetInteraction(CampaignFleetAPI target) {
        if (!closed && service.role() == CoopConnectionRole.HOST && holdsEncounterTarget(target)) return true;
        if (target == null || service.role() != CoopConnectionRole.HOST
                || !isSessionActive() || !service.isConnected() || localBattleActive
                || sharedTransitionActive()) {
            return false;
        }
        try {
            CampaignFleetAPI player = Global.getSector() == null ? null : Global.getSector().getPlayerFleet();
            if (player == null || player == target) return false;
            // An NPC-vs-NPC fight needs the engine's ongoing-battle picker and explicit
            // JOIN choice. A generic highest-priority fleet plugin must not replace it.
            BattleAPI existing=target.getBattle();
            if(existing!=null&&!existing.isInvolved(player))return false;
            return !coop.campaign.CoopExplorationDefenders.id(target).isBlank()
                    || player.isHostileTo(target) || target.isHostileTo(player);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private final CoopPostBattleOverlapGuard postBattleOverlap = new CoopPostBattleOverlapGuard();

    /** Native picker calls this before initializing a fleet encounter or pulling in nearby fleets. */
    public boolean blocksPostBattleOverlap(CampaignFleetAPI target) {
        if (target == null || closed || !isSessionActive() || !postBattleOverlap.hasPairs()) return false;
        var sector = Global.getSector();
        return sector != null && postBattleOverlap.blocks(session.sessionId(), session.localPlayerId(),
                sector.getPlayerFleet(), target, coop.fleet.CoopGuestMirrorHandle::current, clock.getAsLong());
    }

    /**
     * Role-aware interaction selection: host hostile encounters stage an OFFER; the guest's matching
     * mirror encounter is wrapped only while the corresponding transition is awaiting a player choice.
     */
    public boolean shouldInterceptFleetInteraction(CampaignFleetAPI target) {
        if (service.role() == CoopConnectionRole.HOST) {
            return shouldInterceptHostFleetInteraction(target);
        }
        if (target == null || service.role() != CoopConnectionRole.GUEST
                || !isSessionActive() || !service.isConnected() || localBattleActive) return false;
        String targetId = CoopBattleEngineReadings.mirrorCoopFleetId(target);
        if (targetId.isBlank()) return false;
        // A host-authenticated pursuit handoff is already an encounter authorization. Its native
        // AI hostility flags can be staged before isHostileTo() reflects them; do not lose the gate.
        if (targetId.equals(engageDialogFleetId)) return true;
        // Keep a consent wrapper even while a previous return is awaiting its final replay.
        // The option guard below must block, rather than silently forward an unrelated Engage.
        if (sharedTransitionActive()) return true;
        // A neutral mirror may become hostile only after the explicit Engage click.
        // Consent must guard that click too; the wrapper forwards every non-combat option.
        return true;
    }

    /** The wrapper holds only the host's original Engage option, never the guest's encounter option. */
    public boolean shouldDeferHostNativeEngage(InteractionDialogAPI dialog) {
        if(battleEntryState.holdsPursuit(dialog))return true;
        if (dialog == null || service.role() != CoopConnectionRole.HOST
                || !isSessionActive() || !service.isConnected() || localBattleActive
                || battleEntryState.offer().battle().isBlank() || sharedBattleTransition == null
                || sharedBattleTransition.phase() != CoopBattleTransition.Phase.OFFERED) {
            return false;
        }
        SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
        return (dialog==battleEntryState.offer().dialog() || target instanceof CampaignFleetAPI fleet
                && battleEntryState.offer().target().equals(preEngageFleetId(fleet)))
                && battleEntryState.offer().battle().equals(sharedBattleTransition.battleId());
    }

    /**
     * Both clients now hold their native Engage option until the authority sends START. The host
     * has a staged candidate before the dialog click; the guest's ACCEPT is staged by the click hook.
     */
    public boolean shouldDeferNativeEngage(InteractionDialogAPI dialog) {
        if(soloWaiting&&soloDialog==dialog)return true;
        if(delegated!=null&&delegated.pursuitPending())return true;
        if(delegated!=null&&delegated.authority()&&dialog!=null&&sharedTransitionActive()
                &&dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet
                &&delegated.binding().target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(fleet)))return true;
        if (service.role() == CoopConnectionRole.HOST) {
            return shouldDeferHostNativeEngage(dialog);
        }
        if (service.role() == CoopConnectionRole.GUEST && dialog != null
                && !requestedGuestFleetId.isBlank() && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                && requestedGuestFleetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))) return true;
        if (dialog == null || service.role() != CoopConnectionRole.GUEST || !isSessionActive()
                || !service.isConnected() || localBattleActive || !sharedTransitionActive()
                || sharedBattleTransition.phase() != CoopBattleTransition.Phase.ACCEPTED
                    && sharedBattleTransition.phase() != CoopBattleTransition.Phase.STARTING) {
            return false;
        }
        SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
        return target instanceof CampaignFleetAPI fleet
                && !CoopBattleEngineReadings.mirrorCoopFleetId(fleet).isBlank()
                && sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(fleet));
    }

    /** Resolves the held host option without blocking the game's UI thread on network I/O. */
    public CoopFleetInteractionDialogWrapper.DeferredEngageState hostNativeEngageGateState(
            InteractionDialogAPI dialog) {
        // A UI wrapper may be reused while a participant's old lease is still reserved.
        // Validate the native scene before polling status, which can release the next scene.
        var held = battleEntryState.heldPursuit(dialog);
        if (held != null && held.nativeBattle() != dialogBattle(dialog)) {
            battleEntryState.takePursuit(dialog);
            var pending = hostedTransfer;
            if (pending != null && sharedBattleTransition != null
                    && pending.parent.equals(sharedBattleTransition.battleId())
                    && pending.session.equals(session.sessionId())) {
                pending.cancel(session.sessionId(), pending.child, "NATIVE_SCENE_CHANGED");
                hostedTransfer = null;
                queueBanner("追击原场次已变化。已保留首轮记录，请核对原目标和费用。");
            }
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        if (hostedTransfer!=null && !checkHostedTransfer(clock.getAsLong())) {
            if (hostedTransfer!=null) return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
            battleEntryState.takePursuit(dialog);
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        if (held != null) {
            if (sharedTransitionActive() || waitingForPursuitGuests(dialog))
                return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
            battleEntryState.takePursuit(dialog);
            // A guest can still be waiting for the completed parent's COMMIT on its new link.
            if (isClosedHostPursuit(dialog)) sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_COMMIT,
                    "completed return before inherited pursuit");
            if (!onHostFleetEngageSelected(dialog,"追击",held.option(),"continuation barrier"))
                return CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
        }
        if (!isBattleAuthority() || !isSessionActive() || !service.isConnected()
                || dialog == null || sharedBattleTransition == null
                || battleEntryState.offer().battle().isBlank()
                || !battleEntryState.offer().battle().equals(sharedBattleTransition.battleId())) {
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
        if (dialog!=battleEntryState.offer().dialog() && (!(target instanceof CampaignFleetAPI fleet)
                || !battleEntryState.offer().target().equals(preEngageFleetId(fleet)))) {
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        return switch (sharedBattleTransition.phase()) {
            case OFFERED, ACCEPTED -> CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
            case STARTING, SCENE_READY, ACTIVE -> CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
            case ABORTED -> hostSoloDeclinedBattleId.equals(sharedBattleTransition.battleId())
                    ? CoopFleetInteractionDialogWrapper.DeferredEngageState.READY
                    : CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
            default -> CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        };
    }

    /** Guest Engage is held after ACCEPT until a matching authority START is received. */
    public CoopFleetInteractionDialogWrapper.DeferredEngageState guestNativeEngageGateState(
            InteractionDialogAPI dialog) {
        if(soloWaiting&&soloDialog==dialog)return soloGate(dialog);
        if(delegated!=null&&delegated.authority())return rewardPermit(dialog).isEmpty()?CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING:hostNativeEngageGateState(dialog);
        if(service.role()==CoopConnectionRole.GUEST && isSessionActive() && service.isConnected()
                && !localBattleActive && !permittedGuestSoloFleetId.isBlank()
                && clock.getAsLong()<=permittedGuestSoloUntil && dialog!=null
                && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI soloTarget
                && permittedGuestSoloFleetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(soloTarget)))
            return rewardPermit(dialog).isEmpty()?CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING:CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
        if (!requestedGuestFleetId.isBlank() && service.isConnected() && isSessionActive()
                && clock.getAsLong()-requestedGuestInviteAt < PENDING_ACTION_TIMEOUT_MILLIS
                && dialog != null && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                && requestedGuestFleetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target)))
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
        if (service.role() != CoopConnectionRole.GUEST || !isSessionActive() || !service.isConnected()
                || dialog == null || sharedBattleTransition == null || !sharedTransitionActive()) {
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
        if (!(target instanceof CampaignFleetAPI fleet)
                || !sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(fleet))) {
            return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        }
        return switch (sharedBattleTransition.phase()) {
            case ACCEPTED -> CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
            case STARTING, SCENE_READY, ACTIVE -> CoopFleetInteractionDialogWrapper.DeferredEngageState.READY;
            default -> CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        };
    }

    public CoopFleetInteractionDialogWrapper.DeferredEngageState nativeEngageGateState(
            InteractionDialogAPI dialog) {
        if(delegated!=null&&delegated.faulted())return CoopFleetInteractionDialogWrapper.DeferredEngageState.CANCELLED;
        if(delegated!=null&&delegated.pursuitPending())return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
        if(delegated!=null&&delegated.authority()&&!rewardService().ownsRewardPermit(delegated.binding().permit()))return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
        var state = isBattleAuthority() ? hostNativeEngageGateState(dialog) : guestNativeEngageGateState(dialog);
        try {
            if (state == CoopFleetInteractionDialogWrapper.DeferredEngageState.READY && !nativeAllyPreparationReady(dialog))
                return CoopFleetInteractionDialogWrapper.DeferredEngageState.WAITING;
        } catch (RuntimeException | LinkageError unreadable) {
            CoopLog.debug(CoopBattleBridge.class, "Coop could not read the stock allied side before combat");
        }
        return state;
    }

    private boolean nativeAllyPreparationReady(InteractionDialogAPI dialog) {
        if (localBattleActive || service.role() != CoopConnectionRole.GUEST || delegated == null
                || !delegated.authority() || dialog == null
                || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsRestoredPursuit()
                || !(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
                || !delegated.binding().target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))
                || !coop.career.NativeDiktatVictory.pursuitContext(target, delegated.binding().target(), delegated.binding().battleId(), false)) return true;
        var battle = dialogBattle(dialog);
        var player = Global.getSector().getPlayerFleet();
        var side = battle == null ? null : battle.getPlayerSide();
        if (player == null || side == null || side.size() < 2 || side.size() > CoopEncounterTargetHolds.MAX_SUPPORTING + 1
                || side.stream().noneMatch(fleet -> fleet == player)) return true;
        String round = delegated.binding().battleId();
        long now = clock.getAsLong();
        if (nativeAllyPreparation == null || !nativeAllyPreparation.matches(round, dialog, battle)) {
            var allies = new LinkedHashMap<String, CampaignFleetAPI>();
            for (var fleet : side) {
                if (fleet == player || fleet == target || !liveMobilePursuitFleet(fleet)
                        || fleet.isPlayerFleet() || !fleet.isAlive() || fleet.isDespawning()
                        || !CoopPursuitDamage.hasOrdinaryNativeContext(fleet)) continue;
                String id = CoopBattleEngineReadings.mirrorCoopFleetId(fleet);
                if (CoopEncounterTargetHolds.validId(id) && allies.putIfAbsent(id, fleet) != null) return true;
            }
            if (allies.isEmpty()) return true;
            nativeAllyPreparation = new CoopNativeAllyPreparation.Pending(round, dialog, battle, allies, now);
            allies.keySet().forEach(id -> delegated.requestNativeAlly(round, id));
        }
        if (!nativeAllyPreparation.ready(now)) return false;
        applyPreparedNativeAllies(dialog);
        return true;
    }

    /** Stock Continue can follow Engage on a separate page while authoritative mirror updates still arrive. */
    public void applyPreparedNativeAllies(InteractionDialogAPI dialog) {
        var preparation = nativeAllyPreparation;
        if (localBattleActive || preparation == null || delegated == null || !delegated.authority()
                || !preparation.matches(delegated.binding().battleId(), dialog, dialogBattle(dialog))) return;
        var side = preparation.battle.getPlayerSide();
        if (side == null) return;
        for (var entry : preparation.replies.entrySet()) {
            String id = entry.getKey();
            var fleet = preparation.allies.get(id);
            if (entry.getValue() == null || side.stream().noneMatch(current -> current == fleet)
                    || !id.equals(CoopBattleEngineReadings.mirrorCoopFleetId(fleet)) || !fleet.isAlive() || fleet.isDespawning()) continue;
            try {
                if (!CoopNativeAllyPreparation.apply(fleet,
                        member -> npcMemberResolver.hostMemberId(id, fleet, member.getId()), entry.getValue()))
                    CoopLog.debug(CoopBattleBridge.class, "Coop could not match the stock allied roster before combat");
            } catch (RuntimeException | LinkageError failure) {
                CoopLog.debug(CoopBattleBridge.class, "Coop could not prepare stock allied personnel before combat");
            }
        }
    }

    /** Live co-op failures retain the campaign menu rather than creating an uncoordinated battle. */
    public boolean requiresBattleCoordination(InteractionDialogAPI dialog) {
        return !closed && dialog != null && !localBattleActive && (isSessionActive() && service.isConnected()
                || sharedTransitionActive() || !battleEntryState.offer().battle().isBlank() || !requestedGuestFleetId.isBlank());
    }

    /** Guest's explicit Engage click sends ACCEPT, then waits for authority START before local scene creation. */
    public boolean onGuestFleetEngageSelected(InteractionDialogAPI dialog, String optionId,
                                              Object optionData, String nativePluginClassName) {
        try {
            var restored=restoredPursuitAttempt;
            if(restored!=null&&restored.dialog()==dialog
                    &&(!manualPursuit(optionData)||!matchesRestoredAttempt(restored.target(),restored.parent().scene())))
                return false;
            if(optionData==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.FORCE_ENGAGE
                    && soloOrigin!=null && dialogBattle(dialog)==soloBattle) {
                if(soloDialog!=dialog || soloCharge==null || soloCharge.confirmed().isEmpty() || soloDispatched)return false;
                soloWaiting=true;soloRetryAt=clock.getAsLong()+2000;return true;
            }
            if (optionData==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.FORCE_ENGAGE
                    && paidGuest(dialog)) {
                boolean sent=delegated.requestPursuit(guestForce.scope.target(),()->{},guestForce.confirmed());
                if (sent) battleEntryState.bindOfferDialog(dialog);
                return sent;
            }
            if(manualPursuit(optionData)&&delegated!=null&&delegated.authority()&&!localBattleActive
                    &&ownsSharedCampaignBattle(dialogBattle(dialog))){
                return requestGuestDelegatedPursuit(dialog);
            }
            if(service.role()==CoopConnectionRole.GUEST&&guestNativeEngageGateState(dialog)==CoopFleetInteractionDialogWrapper.DeferredEngageState.READY
                    && !sharedTransitionActive())return false;
            // Joining the consent dialog already sent ACCEPT; the native menu must only wait
            // for START, never create another request or require a second network consent click.
            if (dialog!=null && liveGuestEngageLink() && sharedTransitionActive()
                    && sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)
                    && (sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACCEPTED
                        || sharedBattleTransition.phase()==CoopBattleTransition.Phase.STARTING)
                    && CoopNexerelinCompat.isBattleStartOption(optionData)
                    && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI acceptedTarget
                    && sharedGuestEngageTarget(acceptedTarget)) return true;
            if (dialog != null && liveGuestEngageLink() && !sharedTransitionActive()
                    && CoopNexerelinCompat.isBattleStartOption(optionData)
                    && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                    && shouldInterceptFleetInteraction(target)) {
                var attempt=restoredPursuitAttempt;
                if(attempt!=null&&attempt.dialog()==dialog&&manualPursuit(optionData)
                        &&matchesRestoredAttempt(CoopBattleEngineReadings.mirrorCoopFleetId(target),attempt.parent().scene()))
                    requestGuestBattleConsent(target,attempt.proof());
                else requestGuestBattleConsent(target);
                return true;
            }

            if (dialog == null || !CoopNexerelinCompat.isBattleStartOption(optionData)
                    || !liveGuestEngageLink() || sharedBattleTransition == null
                    || sharedBattleTransition.phase() != CoopBattleTransition.Phase.OFFERED
                    || !sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)) {
                return false;
            }
            SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
            if (!(target instanceof CampaignFleetAPI fleet)
                    || !sharedGuestEngageTarget(fleet)) {
                return false;
            }
            return commitGuestEngageAcceptance(fleet,nativePluginClassName);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop guest pre-battle ACCEPT failed", ex);
            if (requiresBattleCoordination(dialog)) throw new IllegalStateException("Coop guest battle coordination failed; retry before entering combat", ex);
            return false;
        }
    }

    private boolean commitGuestEngageAcceptance(CampaignFleetAPI fleet,String nativePluginClassName) {
        if (!applyTransitionAction(CoopBattleTransition.Action.ACCEPT, session.localPlayerId(),
                "guest explicitly selected Engage before native dialog starts its local scene",
                clock.getAsLong(), "guest pre-battle Engage hook")) {
            return false;
        }
        sendTransitionAction(CoopMessages.BattleTransitionAction.ACCEPT, "guest selected Engage");
        // The native option is held by the wrapper until authority START. Flush ACCEPT first so
        // the host can advance the transaction and send START without a local-scene race.
        service.flushOutbound();
        CoopLog.info(CoopBattleBridge.class, "Coop guest accepted pre-battle OFFER before native Engage"
                + " transitionId=" + sharedBattleTransition.transitionId()
                + " battleId=" + sharedBattleTransition.battleId()
                + " targetFleetId=" + safeId(fleet)
                + " plugin=" + safeLogToken(nativePluginClassName)
                + "; native Engage remains held until authority START arrives");
        return true;
    }

    /** Re-evaluated at each original poll point; no readiness is cached across native callbacks. */
    private boolean liveGuestEngageLink() {
        return service.role()==CoopConnectionRole.GUEST && isSessionActive()
                && service.isConnected() && !localBattleActive;
    }

    private boolean sharedGuestEngageTarget(CampaignFleetAPI fleet) {
        return sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(fleet));
    }

    private boolean requestGuestDelegatedPursuit(InteractionDialogAPI dialog) {
        var original=delegated.binding();
        String target=original.target();
        var battle=dialogBattle(dialog);
        var side=battle==null?null:battle.getNonPlayerSide();
        CampaignFleetAPI selectedFleet=null;
        if(side!=null) for(var enemy:side) {
            if(!liveMobilePursuitFleet(enemy)) continue;
            String id=CoopBattleEngineReadings.mirrorCoopFleetId(enemy);
            if(id.isBlank()) id=preEngageFleetId(enemy);
            if(sharedTransitionNpcFleetIds.contains(id)) { target=id;selectedFleet=enemy;break; }
        }
        delegated.rememberEncounterTargets(original.authority(),original.battleId(),sharedTransitionNpcFleetIds);
        String selectedTarget=target;
        boolean witnessed=selectedFleet!=null&&selectedFleet.isAlive()&&!selectedFleet.isDespawning()
                && nativePursuitOffered(dialog, original.battleId());
        boolean staged=delegated.requestPursuit(target,()->{
            var sector=Global.getSector();
            if(witnessed&&sector!=null)coop.career.CoopRecoveryOnly.selectNativePursuit(sector.getPersistentData(),
                    recoveryOnlyStage(original.battleId()),selectedTarget);
        });
        if (staged) battleEntryState.bindOfferDialog(dialog);
        return staged;
    }

    private boolean nativePursuitOffered(InteractionDialogAPI dialog, String expectedRound) {
        return nativeSharedReturnScene(dialog).equals(expectedRound)
                && sharedBattleTransition.returnedVictory()
                && dialog.getOptionPanel() != null
                && dialog.getOptionPanel().hasOption(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE)
                && dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.impl.campaign.FleetEncounterContext context
                && context.didPlayerWinLastEngagement();
    }

    private void rememberOfferedNativePursuit(InteractionDialogAPI dialog){
        if (service.role() != CoopConnectionRole.GUEST || delegated == null || !delegated.authority()) return;
        var binding = delegated.binding();
        if (!nativePursuitOffered(dialog, binding.battleId())) return;
        var battle=dialogBattle(dialog);
        var side=battle==null?null:battle.getNonPlayerSide();
        guestPursuit.won(binding.battleId(), dialog, battle);
        if (side == null) return;
        if (side.size() != 1 || hasNativeAllies(battle)
                || pendingPairPursuit != null && pendingPairPursuit.round().equals(binding.battleId())) {
            rememberOfferedPair(dialog, battle, binding);
            return;
        }
        var target=side.get(0);
        var sector=Global.getSector();
        if(sector!=null&&liveMobilePursuitFleet(target)&&target.isAlive()&&!target.isDespawning()
                &&binding.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))
                && matchesPursuitDamage(target, binding.target(), binding.battleId(), "")
                && dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper
                && wrapper.supportsOrdinaryRestoredPursuit()
                && wrapper.canRelayContinuationOption(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE)){
            var pending = pendingPartialPursuit;
            if (pending != null && binding.battleId().equals(pending.round())) {
                if (pending.dialog() != dialog || pending.battle() != battle || pending.flee() != target) return;
                try {
                    var survivors = CoopPursuitDamage.read(target,
                            member -> npcMemberResolver.hostMemberId(binding.target(), target, member.getId()));
                    if (!pending.survivors().equals(survivors.keySet())) return;
                    var damage = new CoopPursuitDamage(pending.lost(), survivors);
                    delegated.reportPartialSurvivor(binding.battleId(), damage);
                    coop.career.CoopRecoveryOnly.offerNativePursuit(sector.getPersistentData(),
                            recoveryOnlyStage(binding.battleId()),binding.target(), CoopPursuitDamage.fingerprint(survivors));
                    pendingPartialPursuit = null;
                } catch (RuntimeException | LinkageError ex) {
                    CoopLog.warn(CoopBattleBridge.class, "Coop could not read the native pursuit survivors", ex);
                }
                return;
            }
            coop.career.CoopRecoveryOnly.offerNativePursuit(sector.getPersistentData(),
                    recoveryOnlyStage(binding.battleId()),binding.target());
        }
    }

    private void rememberOfferedPair(InteractionDialogAPI dialog, BattleAPI battle,
                                     CoopDelegatedBattleCoordinator.Binding binding) {
        var pending = pendingPairPursuit;
        if (pending == null || pending.dialog() != dialog || pending.battle() != battle
                || !pending.round().equals(binding.battleId())
                || !(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsOrdinaryRestoredPursuit()
                || !wrapper.canRelayContinuationOption(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE))
            return;
        var sector = Global.getSector();
        if (sector == null) return;
        try {
            var expected = new LinkedHashMap<>(pending.allies().fingerprints());
            var witnessed = nativeAllyReadback;
            var changed = Map.<String, String>of();
            var oldEmptyAllies = Collections.newSetFromMap(new IdentityHashMap<CampaignFleetAPI, Boolean>());
            if (witnessed != null && witnessed.round().round().equals(binding.battleId())
                    && witnessed.round().battle() == battle) {
                if (!Collections.disjoint(expected.keySet(), witnessed.unresolved())) return;
                changed = witnessed.changedAllies();
                for (String id : CoopNativeAllyLoss.terminalAllyIds(changed)) {
                    var originalAlly = witnessed.round().allies().get(id);
                    if (originalAlly == null || !pending.allies().side().contains(originalAlly.fleet())) return;
                    oldEmptyAllies.add(originalAlly.fleet());
                }
            }
            if (!changed.keySet().containsAll(pending.alliesWithLosses()) || !expected.keySet().containsAll(changed.keySet()))
                return;
            expected.putAll(changed);
            var remainingSide = Collections.newSetFromMap(new IdentityHashMap<CampaignFleetAPI, Boolean>());
            remainingSide.addAll(pending.allies().side());
            remainingSide.removeAll(oldEmptyAllies);
            var allySurvivors = CoopNativeAllyLoss.survivingAllyStates(expected);
            var allies = nativeAlliedPursuit(battle, sector.getPlayerFleet(), allySurvivors, oldEmptyAllies);
            if (allies == null || !remainingSide.equals(allies.side()) || !allySurvivors.equals(allies.fingerprints())) return;
            var originals = liveNativeHostileWings(battle, pending.primary(), battle.getPlayerSide());
            if (originals.size() != pending.supporting().size() || pending.supporting().values().stream().anyMatch(
                    support -> originals.stream().noneMatch(nativeFleet -> nativeFleet == support.fleet()))) return;
            if (originals.isEmpty() && (expected.isEmpty() || !exactNativeOpponent(battle, pending.primary())))
                return;
            var first = CoopPursuitDamage.read(pending.primary(),
                    member -> npcMemberResolver.hostMemberId(binding.target(), pending.primary(), member.getId()));
            if (!first.keySet().equals(pending.primarySurvivors())) return;
            String primaryState = CoopPursuitDamage.fingerprint(first);
            var wings = new ArrayList<CoopEncounterTargetHolds.PursuitWing>();
            var wingDamage = new LinkedHashMap<String, CoopPursuitDamage>();
            for (var entry : pending.supporting().entrySet()) {
                String id = entry.getKey();
                var wing = entry.getValue();
                var second = CoopPursuitDamage.read(wing.fleet(),
                        member -> npcMemberResolver.hostMemberId(id, wing.fleet(), member.getId()));
                if (!second.keySet().equals(wing.roster())) return;
                wings.add(new CoopEncounterTargetHolds.PursuitWing(id, primaryState, CoopPursuitDamage.fingerprint(second)));
                if (!wing.lost().isEmpty()) wingDamage.put(id, new CoopPursuitDamage(wing.lost(), second));
            }
            var damage = pending.primaryLost().isEmpty() ? null : new CoopPursuitDamage(pending.primaryLost(), first);
            String singletonState = wings.isEmpty() ? primaryState : "";
            delegated.reportPursuitPair(binding.battleId(), new CoopPursuitPair(wings, first.keySet(), damage, wingDamage,
                    expected, singletonState));
            coop.career.CoopRecoveryOnly.offerNativeGroup(sector.getPersistentData(),
                    recoveryOnlyStage(binding.battleId()), binding.target(),
                    CoopEncounterTargetHolds.groupFingerprint(wings, expected, singletonState),
                    wings, expected, singletonState);
            pendingPairPursuit = null;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not read the original native pursuit group", ex);
        }
    }

    private static boolean liveMobilePursuitFleet(CampaignFleetAPI enemy) {
        return enemy!=null && enemy.getFleetData()!=null && enemy.getFleetData().getNumMembers()>0
                && !enemy.isStationMode();
    }

    private void requestGuestBattleConsent(CampaignFleetAPI target) {
        requestGuestBattleConsent(target,"");
    }

    private void requestGuestBattleConsent(CampaignFleetAPI target,String recovered) {
        if (requestedGuestFleetId.isBlank()) {
            if(delegated!=null)delegated.retireLocal();delegatedAnchor=null;
            requestedGuestFleetId=CoopBattleEngineReadings.mirrorCoopFleetId(target); requestedGuestInviteSeq=service.nextSeq();
            requestedGuestInviteAt=clock.getAsLong();
            var offer=CoopMessages.battleInvite(session.sessionId(),requestedGuestInviteSeq,
                    requestedGuestInviteAt,false,requestedGuestFleetId,requestedGuestInviteSeq);
            if(!recovered.isEmpty()){
                String payload=coop.compat.CoopNexCommandLedger.json(Map.of(
                        "fleetId",requestedGuestFleetId,"requestSeq",requestedGuestInviteSeq,"restoredPursuit",recovered));
                offer=new CoopMessages.Message(offer.type(),offer.sessionId(),offer.seq(),offer.sentAtMillis(),payload);
            }
            service.send(offer);
            service.flushOutbound();
            CoopLog.info(CoopBattleBridge.class,"Coop guest requested host battle consent fleetId="+requestedGuestFleetId);
        }
    }

    private boolean matchesRestoredAttempt(String target,String parent){
        var attempt=restoredPursuitAttempt;
        var sector=Global.getSector();
        var ui=sector==null?null:sector.getCampaignUI();
        if (attempt == null || ui == null || attempt.dialog() != ui.getCurrentInteractionDialog()
                || !session.sessionId().equals(attempt.session()) || !target.equals(attempt.target())
                || !parent.equals(attempt.parent().scene()) || clock.getAsLong() < attempt.opened()
                || clock.getAsLong() - attempt.opened() > 120_000L) return false;
        var data = sector.getPersistentData();
        String damage = coop.career.CoopRecoveryOnly.pursuitDamage(data, attempt.parent(), target);
        if (!attempt.proof().equals(CoopEncounterTargetHolds.pursuitId(parent, target, damage))) return false;
        if (!(attempt.dialog().getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                || !wrapper.supportsOrdinaryRestoredPursuit()) return false;
        var battle = dialogBattle(attempt.dialog());
        var savedAllies = coop.career.CoopRecoveryOnly.pursuitAllies(data, attempt.parent(), target);
        if (!CoopEncounterTargetHolds.terminalAlliesAbsent(sector, CoopNativeAllyLoss.terminalAllyIds(savedAllies),
                CoopBattleEngineReadings::mirrorCoopFleetId)) return false;
        var survivors = CoopNativeAllyLoss.survivingAllyStates(savedAllies);
        var prepared = restoredNativeAllyPreparation;
        if (!localBattleActive && prepared != null && prepared.opened == attempt.dialog()
                && prepared.matches(parent, attempt.proof(), target) && prepared.expected.equals(survivors)
                && (battle == null || !applyRestoredNativeAllies(prepared, battle.getPlayerSide(), null))) return false;
        var allies = nativeAlliedPursuit(battle, sector.getPlayerFleet(), survivors);
        if (allies == null || !allies.fingerprints().equals(survivors))
            return false;
        if (!(CoopStationFleetIdentity.encounterTarget(attempt.dialog()) instanceof CampaignFleetAPI mirror)
                || !target.equals(CoopBattleEngineReadings.mirrorCoopFleetId(mirror))) return false;
        var wings = coop.career.CoopRecoveryOnly.pursuitWings(data, attempt.parent(), target);
        if (wings.isEmpty()) return exactNativeOpponent(battle, mirror) && matchesPursuitDamage(mirror, target, parent,
                coop.career.CoopRecoveryOnly.pursuitPrimaryState(data, attempt.parent(), target));
        var secondary = liveNativeHostileWings(battle, mirror, battle.getPlayerSide());
        return secondary.size() == wings.size() && matchesPursuitDamage(mirror, target, parent, wings.get(0).primaryState())
                && wings.stream().allMatch(wing -> secondary.stream().anyMatch(candidate ->
                    wing.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(candidate))
                        && matchesPursuitDamage(candidate, wing.target(), parent, wing.state())));
    }

    private boolean matchesPursuitDamage(CampaignFleetAPI mirror, String target, String round, String damage) {
        try {
            if (!coop.career.NativeDiktatVictory.pursuitContext(mirror, target, round, true)) return false;
            if (damage.isEmpty()) return true;
            var current = CoopPursuitDamage.read(mirror,
                    member -> npcMemberResolver.hostMemberId(target, mirror, member.getId()));
            return !current.isEmpty() && damage.equals(CoopPursuitDamage.fingerprint(current));
        } catch (RuntimeException | LinkageError unreadable) {
            return false;
        }
    }

    public String openRestoredPursuit(SectorAPI sector,String proof,String target){
        if(sector==null||sector!=Global.getSector()||!liveGuestEngageLink()||sharedTransitionActive()
                ||!requestedGuestFleetId.isEmpty())return "现在无法接回原战斗";
        var ui=sector.getCampaignUI();
        if(ui==null||ui.getCurrentCoreTab()!=null||ui.getCurrentInteractionDialog()!=null)return null;
        var parent=coop.career.CoopRecoveryOnly.restoredPursuit(sector.getPersistentData(),session.sessionId(),
                session.remotePlayerId(),session.localPlayerId(),proof,target);
        if(parent==null)return "本地存档没有匹配的原生追击选项";
        var player=sector.getPlayerFleet();
        if(player==null||player.getContainingLocation()==null)return "找不到你的现役舰队";
        var primary = uniquePursuitFleet(player.getContainingLocation().getFleets(), candidate ->
                nearRestoredTarget(player, candidate) && candidate.isVisibleToPlayerFleet()
                        && target.equals(CoopBattleEngineReadings.mirrorCoopFleetId(candidate)));
        if (primary.ambiguous()) return "原舰队镜像不再唯一";
        var found = primary.fleet();
        if (found == null) return "请靠近仍可追击的原舰队";
        var data = sector.getPersistentData();
        var wings = coop.career.CoopRecoveryOnly.pursuitWings(data, parent, target);
        var savedAllies = coop.career.CoopRecoveryOnly.pursuitAllies(data, parent, target);
        if (!CoopEncounterTargetHolds.terminalAlliesAbsent(sector, CoopNativeAllyLoss.terminalAllyIds(savedAllies),
                CoopBattleEngineReadings::mirrorCoopFleetId)) return "原战斗已结束的友军状态尚未同步";
        var allySurvivors = CoopNativeAllyLoss.survivingAllyStates(savedAllies);
        var support = new ArrayList<CampaignFleetAPI>();
        String wingFailure = collectRestoredWings(player, found, parent.scene(), wings, support);
        if (wingFailure != null) return wingFailure;
        if (!matchesPursuitDamage(found, target, parent.scene(), coop.career.CoopRecoveryOnly.pursuitPrimaryState(data, parent, target)))
            return "原舰队的战损尚未同步";
        String allyPreparation = prepareRestoredNativeAllies(parent.scene(), proof, target, player, found, allySurvivors);
        if (allyPreparation == null || !allyPreparation.isEmpty()) return allyPreparation;
        if (!ui.showInteractionDialog(found)) return "请靠近仍可追击的原舰队";
        ensureGuestEncounterWrapped(sector);
        var dialog=ui.getCurrentInteractionDialog();
        boolean prepared = false;
        try {
            var allies = nativeAlliedPursuit(dialogBattle(dialog), player, allySurvivors);
            prepared = dialog != null && dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper
                    && CoopStationFleetIdentity.encounterTarget(dialog) == found
                    && allies != null && allies.fingerprints().equals(allySurvivors)
                    && wrapper.prepareRestoredGroupPursuit(player, found, support,
                        allies.side().stream().filter(fleet -> fleet != player).toList());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not stage the original native pursuit", ex);
        }
        if (!prepared) {
            restoredNativeAllyPreparation = null;
            if(dialog!=null&&CoopStationFleetIdentity.encounterTarget(dialog)==found)dialog.dismiss();
            return "这支舰队当前没有原生追击选项";
        }
        restoredPursuitAttempt=new RestoredPursuitAttempt(session.sessionId(),proof,target,parent,dialog,clock.getAsLong());
        if (restoredNativeAllyPreparation != null) restoredNativeAllyPreparation.opened = dialog;
        return "已找到原舰队，请确认原生追击";
    }

    private record PursuitMatch(CampaignFleetAPI fleet, boolean ambiguous) { }

    private static PursuitMatch uniquePursuitFleet(Iterable<CampaignFleetAPI> fleets,
            java.util.function.Predicate<CampaignFleetAPI> eligible) {
        CampaignFleetAPI found = null;
        for (var fleet : fleets) {
            if (!eligible.test(fleet)) continue;
            if (found != null) return new PursuitMatch(null, true);
            found = fleet;
        }
        return new PursuitMatch(found, false);
    }

    private String collectRestoredWings(CampaignFleetAPI player, CampaignFleetAPI primary, String scene,
            List<CoopEncounterTargetHolds.PursuitWing> wings, List<CampaignFleetAPI> support) {
        for (var wing : wings) {
            var match = uniquePursuitFleet(player.getContainingLocation().getFleets(), candidate ->
                    wing.target().equals(CoopBattleEngineReadings.mirrorCoopFleetId(candidate)) && candidate.isVisibleToPlayerFleet()
                            && nearNativeWing(primary, candidate));
            if (match.ambiguous()) return "原支援舰队镜像不再唯一";
            var fleet = match.fleet();
            if (fleet == null || support.contains(fleet) || !matchesPursuitDamage(fleet, wing.target(), scene, wing.state()))
                return "原支援舰队尚未就绪";
            support.add(fleet);
        }
        return null;
    }

    private String prepareRestoredNativeAllies(String round, String proof, String target, CampaignFleetAPI player,
            CampaignFleetAPI primary, Map<String, String> expected) {
        final String unavailable = "原友军舰队的船员与战损尚未同步";
        var fleets = player.getContainingLocation().getFleets();
        var pending = restoredNativeAllyPreparation;
        long now = clock.getAsLong();
        if (pending != null && pending.opened == null && pending.matches(round, proof, target) && pending.expected.equals(expected)) {
            if (pending.replies.size() == pending.candidates.size()) {
                if (applyRestoredNativeAllies(pending, fleets, primary)) return "";
            } else if (now < pending.deadline) {
                return null;
            }
            restoredNativeAllyPreparation = null;
            return unavailable;
        }
        restoredNativeAllyPreparation = null;
        var needsState = new LinkedHashMap<String, CampaignFleetAPI>();
        for (var entry : expected.entrySet()) {
            String id = entry.getKey();
            if (!CoopNativeAllyLoss.isFingerprint(entry.getValue())) continue;
            var matching = fleets.stream().filter(fleet -> fleet != player && fleet != primary
                    && id.equals(CoopBattleEngineReadings.mirrorCoopFleetId(fleet))).toList();
            if (matching.size() != 1) return unavailable;
            var ally = matching.get(0);
            if (!nearNativeWing(primary, ally) || ally.isPlayerFleet() || !CoopPursuitDamage.hasOrdinaryNativeContext(ally))
                return unavailable;
            try {
                var actual = CoopNativeAllyLoss.read(ally, member -> npcMemberResolver.hostMemberId(id, ally, member.getId()));
                if (entry.getValue().equals(actual.fingerprint())) continue;
            } catch (RuntimeException | LinkageError unreadable) {
                // The canonical roster is checked before any write.
            }
            needsState.put(id, ally);
        }
        if (needsState.isEmpty()) return "";
        restoredNativeAllyPreparation = new CoopNativeAllyPreparation.RestoredPending(round, proof, target, expected, needsState, now);
        for (String id : needsState.keySet())
            delegation().requestRestoredNativeAlly(new CoopNativeAllyPreparation.RestoredQuery(
                    round, proof, target, id, restoredNativeAllyPreparation.nonce));
        return null;
    }

    private boolean applyRestoredNativeAllies(CoopNativeAllyPreparation.RestoredPending pending, List<CampaignFleetAPI> current,
                                             CampaignFleetAPI primary) {
        if (current == null) return false;
        try {
            for (var entry : pending.candidates.entrySet()) {
                String id = entry.getKey();
                var ally = entry.getValue();
                var state = pending.replies.get(id);
                var visible = current.stream().filter(fleet -> id.equals(CoopBattleEngineReadings.mirrorCoopFleetId(fleet))).toList();
                if (state == null || visible.size() != 1 || visible.get(0) != ally || !ally.isAlive() || ally.isDespawning()
                        || primary != null && !nearNativeWing(primary, ally)
                        || ally.isPlayerFleet()
                        || !CoopPursuitDamage.hasOrdinaryNativeContext(ally)
                        || !CoopNativeAllyPreparation.apply(ally,
                                member -> npcMemberResolver.hostMemberId(id, ally, member.getId()), state)) return false;
            }
            return true;
        } catch (RuntimeException | LinkageError unreadable) {
            return false;
        }
    }

    private static boolean nearRestoredTarget(CampaignFleetAPI actor,CampaignFleetAPI target){
        if(actor==null||target==null||actor==target||actor.getContainingLocation()==null
                ||actor.getContainingLocation()!=target.getContainingLocation()
                ||!actor.isAlive()||actor.isDespawning()||actor.isInHyperspaceTransition()||actor.getBattle()!=null
                ||!target.isAlive()||target.isDespawning()||target.isStationMode()||target.isInHyperspaceTransition()
                ||actor.getLocation()==null||target.getLocation()==null)return false;
        float dx=actor.getLocation().x-target.getLocation().x,dy=actor.getLocation().y-target.getLocation().y;
        float radius=Math.max(250f,actor.getRadius()+target.getRadius()+100f);
        return dx*dx+dy*dy<=radius*radius;
    }

    private static boolean nearNativeWing(CampaignFleetAPI primary, CampaignFleetAPI wing) {
        if (primary == null || wing == null || primary == wing || primary.getContainingLocation() == null
                || primary.getContainingLocation() != wing.getContainingLocation()
                || !liveMobilePursuitFleet(primary) || !liveMobilePursuitFleet(wing)
                || !primary.isAlive() || !wing.isAlive() || primary.isDespawning() || wing.isDespawning()
                || primary.isInHyperspaceTransition() || wing.isInHyperspaceTransition()
                || primary.getBattle() != null || wing.getBattle() != null
                || primary.getLocation() == null || wing.getLocation() == null) return false;
        float range = com.fs.starfarer.api.util.Misc.getBattleJoinRange() + primary.getRadius() + wing.getRadius();
        float dx = primary.getLocation().x - wing.getLocation().x;
        float dy = primary.getLocation().y - wing.getLocation().y;
        return dx * dx + dy * dy < range * range;
    }

    /**
     * If an OFFER is aborted while the guest's matching encounter dialog is still open, do not let a
     * stale click start a one-sided local battle after the host has cancelled its held Engage.
     */
    public boolean shouldBlockStaleGuestEngage(InteractionDialogAPI dialog, Object optionData) {
        var restored=restoredPursuitAttempt;
        if(restored!=null&&restored.dialog()==dialog&&CoopNexerelinCompat.isBattleStartOption(optionData)
                &&(!manualPursuit(optionData)||!matchesRestoredAttempt(restored.target(),restored.parent().scene()))){
            queueBanner("联机：原追击选项已失效，请关闭遭遇后重新核对。");
            return true;
        }
        if (service.role()==CoopConnectionRole.HOST && !requestedHostFleetId.isBlank()
                && dialog!=null && CoopNexerelinCompat.isBattleStartOption(optionData)
                && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI pending
                && (pending==queuedFleet || requestedHostFleetId.equals(preEngageFleetId(pending)))) {
            if (currentRequest(queuedRequest)) {
                queueBanner("联机：该目标已有邀请，请先答复邀请。");
                return true;
            }
            declineHostInvitation(false);
        }
        if (service.role() == CoopConnectionRole.HOST && dialog != null
                && CoopNexerelinCompat.isBattleStartOption(optionData)
                && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI fleet
                && (holdsEncounterTarget(fleet) || blockedByDelegation(preEngageFleetId(fleet),Set.of()))
                && (!ownsHostPatrol(dialog, fleet) || hostPatrol.entered)) {
            queueBanner("联机：该目标正在其他玩家的遭遇中，请等结算完成。");
            return true;
        }
        if (dialog != null && CoopNexerelinCompat.isBattleStartOption(optionData) && !localBattleActive
                && requiresBattleCoordination(dialog) && (!isSessionActive() || !service.isConnected())) {
            queueBanner("联机：参战连接尚未恢复，请等待重连或退出本次交战菜单后重试。");
            return true;
        }
        if (dialog==null || !CoopNexerelinCompat.isBattleStartOption(optionData)
                || service.role()!=CoopConnectionRole.GUEST || localBattleActive || sharedBattleTransition==null) return false;
        if (!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI fleet)) return false;
        String targetId=CoopBattleEngineReadings.mirrorCoopFleetId(fleet);
        var phase=sharedBattleTransition.phase();
        if (sharedTransitionActive() && (!sharedTransitionNpcFleetIds.contains(targetId)
                || phase.returnPending())) {
            queueBanner("联机：上一场战斗仍在确认返回，请稍候再交战。");
            return true;
        }
        if (phase==CoopBattleTransition.Phase.OFFERED && sharedTransitionNpcFleetIds.contains(targetId)
                && !sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)) return true;
        return !engageDialogFleetId.isBlank() && engageDialogFleetId.equals(targetId)
                && (phase==CoopBattleTransition.Phase.ABORTED || phase==CoopBattleTransition.Phase.CLOSED);
    }

    /** Guest cancellation is an explicit decline of the outstanding paired encounter. */
    public void onGuestPreBattleCancellationSelected(InteractionDialogAPI dialog, String optionId,
                                                      Object optionData, String nativePluginClassName) {
        try {
            if (service.role()==CoopConnectionRole.GUEST && !requestedGuestFleetId.isBlank()
                    && CoopNexerelinCompat.isPreBattleCancellationOption(optionData) && dialog!=null
                    && CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target
                    && requestedGuestFleetId.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target))) {
                service.send(CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                        true,requestedGuestFleetId,requestedGuestInviteSeq));
                requestedGuestFleetId=""; service.flushOutbound();
            }

            if (!CoopNexerelinCompat.isPreBattleCancellationOption(optionData)
                    || service.role() != CoopConnectionRole.GUEST || !isSessionActive()
                    || !service.isConnected() || localBattleActive || !sharedTransitionActive()
                    || (sharedBattleTransition.phase() != CoopBattleTransition.Phase.OFFERED
                        && sharedBattleTransition.phase() != CoopBattleTransition.Phase.ACCEPTED)) {
                return;
            }
            SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
            if (!(target instanceof CampaignFleetAPI fleet)
                    || !sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(fleet))) {
                return;
            }
            abortSharedTransition("guest selected " + optionName(optionData)
                    + " before the paired battle was committed");
            CoopLog.info(CoopBattleBridge.class, "Coop guest declined pre-battle transition option="
                    + optionName(optionData) + " transitionId=" + sharedBattleTransition.transitionId()
                    + " plugin=" + safeLogToken(nativePluginClassName));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop could not record guest's pre-battle decline; native choice remains unchanged", ex);
        }
    }

    /**
     * Called immediately before the native fleet dialog processes its explicit Engage choice. It
     * allocates the eventual battle identity and sends OFFER before the native plugin can call
     * InteractionDialogAPI.startBattle(). The wrapper then holds the native Engage callback until the guest explicitly accepts and authority START
     * releases it; if staging fails, the ordinary native/late-offer path remains available.
     */
    public boolean onHostFleetEngageSelected(InteractionDialogAPI dialog, String optionId,
                                             Object optionData, String nativePluginClassName) {
        try {
            if(service.role()!=CoopConnectionRole.HOST)return false;
            if (dialog == null || !CoopNexerelinCompat.isBattleStartOption(optionData)) return false;
            boolean forced=optionData==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.FORCE_ENGAGE;
            if (forced && paidRound(dialog) && !forceReceipt(dialog)) return false;
            boolean selectedPursuit=manualPursuit(optionData) || forced && forceReceipt(dialog);
            initialInitiatorTarget="";
            if (selectedPursuit && followsKnownEncounter(dialog) && sharedBattleTransition!=null
                    && sharedBattleTransition.returnedVictory() && hostedTransfer==null) {
                var inherited=previousPursuitGuests(dialog);
                if (!inherited.isEmpty() && hostEngageTarget(dialog,true) instanceof CampaignFleetAPI target) {
                    String owner=encounterInitiatorOrLocal(encounterInitiator(dialog));
                    String version=owner.equals(session.localPlayerId())?"H|"+sharedBattleTransition.transitionId()
                            :continuation().dispatchVersion();
                    var panel=dialog.getOptionPanel();
                    if (version.isBlank() || !coop.compat.CoopNativeOptionConfirmation.canRelay(panel,optionData))
                        throw new IllegalStateException("pursuit requires current authenticated plain option");
                    if (ownsHostPatrol(dialog,target) && !prepareHostPatrolPursuit(hostPatrol))
                        throw new IllegalStateException("awaiting patrol receipt");
                    String child=ownsHostPatrol(dialog,target)?hostPatrol.round:
                            CoopBattleIdentity.createId(session.sessionId(),session.localPlayerId(),service.nextSeq());
                    hostedTransfer=new CoopHostedTransfer(session,sharedBattleTransition,child,preEngageFleetId(target),
                            owner,inherited,version,clock.getAsLong(),CoopHostPursuitWindow.configured());
                    if(rewards!=null) hostedTransfer.stageParent(rewards,dialogBattle(dialog));
                }
            }
            if (selectedPursuit && !localBattleActive
                    && (sharedTransitionActive() || waitingForPursuitGuests(dialog)
                            || hostedTransfer!=null && !checkHostedTransfer(clock.getAsLong()))) {
                battleEntryState.holdPursuit(dialog, optionData, dialogBattle(dialog));
                return true;
            }
            boolean pursuit=selectedPursuit&&followsKnownEncounter(dialog);
            SectorEntityToken target = hostEngageTarget(dialog,pursuit);
            if (!(target instanceof CampaignFleetAPI fleet))return false;
            if (holdsDiktatHandoverTarget(fleet.getId())) {
                if (!ownsHostPatrol(dialog, fleet)) return false;
                if (hostPatrol.entered && (!pursuit || !prepareHostPatrolPursuit(hostPatrol))) {
                    queueBanner("联机：等待舰主确认本轮战损，确认后可再次选择原生追击。");
                    return false;
                }
            }
            HostEngageEntry entry=admitHostEngage(dialog,optionData,pursuit,fleet);
            boolean staged=entry!=null&&createHostEngageInvitation(dialog,entry,nativePluginClassName);
            if (!staged && hostedTransfer!=null) throw new IllegalStateException("pursuit must remain protected");
            return staged;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop could not stage a pre-battle offer", ex);
            if (hostedTransfer!=null) {
                hostedTransfer.cancel(session.sessionId(),hostedTransfer.child,"STAGING_FAILED");
                hostedTransfer=null;
                queueBanner("追击未入场，保留首轮记录。请返回最后有效存档核对目标。");
                throw new IllegalStateException("protected pursuit",ex);
            }
            if (requiresBattleCoordination(dialog)) throw new IllegalStateException("Coop host battle coordination failed; retry before entering combat", ex);
            return false;
        }
    }

    private record HostEngageEntry(CampaignFleetAPI fleet,String targetId,boolean pursuit,
                                   Set<String> knownPursuitGuests) {}

    /** A station's destroyed UI body may be replaced only by this encounter's surviving defenders. */
    private SectorEntityToken hostEngageTarget(InteractionDialogAPI dialog,boolean pursuit) {
        SectorEntityToken target=CoopStationFleetIdentity.encounterTarget(dialog);
        if(!pursuit||encounterInitiator(dialog).isBlank())return target;
        BattleAPI prior=dialogBattle(dialog);
        var side=prior==null?null:prior.getNonPlayerSide();
        if(side==null)return target;
        for(var enemy:side) {
            if(!liveMobilePursuitFleet(enemy))continue;
            return enemy;
        }
        return target;
    }

    private HostEngageEntry admitHostEngage(InteractionDialogAPI dialog,Object optionData,
                                           boolean pursuit,CampaignFleetAPI fleet) {
        boolean marketAttack="mktEngage".equals(optionData) && fleet.isStationMode()
                && isSessionActive() && service.isConnected() && !localBattleActive
                && !sharedTransitionActive() && fleet.getBattle()==null;
        boolean acceptedSupport=dialog==acceptedHostEntryDialog&&!acceptedHostEntryOwner.isBlank()
                &&acceptedHostEntryTarget.equals(preEngageFleetId(fleet));
        Set<String> knownRoster=null;
        if(pursuit&&!encounterInitiator(dialog).isBlank()&&dialogBattle(dialog)!=null) {
            var inherited=pursuitGuests(dialog);
            if(!inherited.isEmpty())knownRoster=inherited;
        }
        if(!marketAttack&&!acceptedSupport&&knownRoster==null&&!shouldInterceptHostFleetInteraction(fleet))return null;
        String targetId=preEngageFleetId(fleet);
        if(targetId.isBlank()||sharedTransitionActive())return null;
        return new HostEngageEntry(fleet,targetId,pursuit,knownRoster);
    }

    private String encounterInitiatorOrLocal(String candidate) {
        return candidate.isBlank()?session.localPlayerId():candidate;
    }

    private void rememberPreEngageStationMarket(String targetId) {
        if(!targetId.startsWith(CoopStationFleetIdentity.PREFIX))return;
        String market = targetId.substring(CoopStationFleetIdentity.PREFIX.length());
        if (stationMarkets.contains(market)) return;
        if (stationMarkets.size() >= 32) {
            String oldest = stationMarkets.iterator().next();
            stationMarkets.remove(oldest);
            stationSent.remove(oldest);
        }
        stationMarkets.add(market);
    }

    private boolean createHostEngageInvitation(InteractionDialogAPI dialog,HostEngageEntry entry,
                                              String nativePluginClassName) {
        boolean pursuit=entry.pursuit();String targetId=entry.targetId();CampaignFleetAPI fleet=entry.fleet();
        if(pursuit||pendingEncounterInitiator.isBlank()||pendingEncounterInitiator.equals(session.localPlayerId())){battleEntryState.releaseInitialStart();}
        if (hostedTransfer!=null && (!pursuit || !targetId.equals(hostedTransfer.target)
                || sharedBattleTransition==null || !sharedBattleTransition.battleId().equals(hostedTransfer.parent)))
            throw new IllegalStateException("unrelated encounter cannot consume a pursuit reservation");
        String candidateBattleId=hostedTransfer!=null?hostedTransfer.child:ownsHostPatrol(dialog, fleet) ? hostPatrol.round
                : CoopBattleIdentity.createId(session.sessionId(),session.localPlayerId(),service.nextSeq());
        String transitionId="st1."+candidateBattleId;
        long now=nowMillisSafe();
        if(!pursuit&&dialogBattle(dialog)!=null) {
            String initiator=encounterInitiatorOrLocal(pendingEncounterInitiator);
            if(encounterInitiators.size()>=64)encounterInitiators.clear();
            encounterInitiators.put(dialogBattle(dialog),initiator);
            CoopLog.info(CoopBattleBridge.class,"Coop encounter initiator sealed before native Engage player="+initiator+" fleet="+targetId);
        }
        // Only a nonempty proven roster skips interception; otherwise preserve the post-poll read.
        Set<String> guests=pursuit
                ?(entry.knownPursuitGuests()!=null?entry.knownPursuitGuests():pursuitGuests(dialog)):availableBattleGuests();
        var staged=hostedFleets(dialog,targetId);
        Set<String> requested=guests;
        if (staged.stream().anyMatch(id->blockedByDelegation(id,requested)))
            throw new IllegalStateException("目标或参战舰队已由委托场次占用");
        if (hostedTransfer!=null) {
            guests=new LinkedHashSet<>(guests);
            if (!hostedTransfer.restrict(guests)) throw new IllegalStateException("changed pursuit roster");
        }
        pursuitParent=pursuit&&sharedBattleTransition!=null?sharedBattleTransition.battleId():"";
        if(pursuit) pendingEncounterInitiator=encounterInitiatorOrLocal(encounterInitiator(dialog));
        if (guests.isEmpty()) {
            allowHostSoloEncounter(candidateBattleId, dialog, Set.of(targetId));
            return false;
        }
        if (!pursuit) clearHostSoloAdmission();
        sharedEncounterInitiator=encounterInitiatorOrLocal(pendingEncounterInitiator);
        boolean localInitiator=sharedEncounterInitiator.equals(session.localPlayerId());
        sharedEncounterInitiatorName=localInitiator?session.localName():playerName(sharedEncounterInitiator);
        if(!pursuit&&localInitiator) {
            if (!requestedHostFleetId.isEmpty()) declineHostInvitation(false);
            else retireUnacceptedHostInvitation();
        }
        sharedBattleTransition=new CoopBattleTransition(session.sessionId(),transitionId,
                candidateBattleId,cleanPlayerId(session.localPlayerId()),guests,now);
        sharedTransitionTimeoutReported=false;
        sharedTransitionEnemySummary=CoopBattleEngineReadings.safeName(fleet);
        sharedTransitionLocationName=CoopBattleEngineReadings.currentLocationName();
        sharedTransitionNpcFleetIds.clear();
        stagedEncounterId=candidateBattleId;
        stagedNpcFleets=staged;
        sharedTransitionNpcFleetIds.add(targetId);
        rememberPreEngageStationMarket(targetId);
        var encounterPlayers=new LinkedHashSet<>(guests);encounterPlayers.add(session.localPlayerId());rememberEncounterDialog(dialog,sharedEncounterInitiator,encounterPlayers);
        rememberRewardParticipants(dialog,Set.of(session.localPlayerId()));
        battleEntryState.stageOffer(candidateBattleId, targetId, dialog, now);
        if(!applyTransitionAction(CoopBattleTransition.Action.OFFER,session.localPlayerId(),
                "host explicitly selected Engage before native fleet dialog starts battle",now,"pre-battle Engage hook")) {
            clearPendingPreEngage();sharedBattleTransition=null;return false;
        }
        sendTransitionAction(CoopMessages.BattleTransitionAction.OFFER,
                pursuit?"pursuit:"+pursuitParent:"host selected Engage; native "+safeLogToken(nativePluginClassName));
        CoopLog.info(CoopBattleBridge.class,"Coop pre-battle OFFER sent before native Engage action"
                +" transitionId="+transitionId+" battleId="+candidateBattleId
                +" targetFleetId="+targetId+" target="+CoopBattleEngineReadings.safeName(fleet)
                +" plugin="+safeLogToken(nativePluginClassName)
                +"; the wrapper will hold the original native option until the guest accepts and authority START arrives");
        return true;
    }

    /**
     * Retires a pre-engagement offer when the host explicitly leaves/disengages from the same
     * encounter before its local combat scene begins. Escape/implicit dialog closure has no reliable
     * callback in the InteractionDialogPlugin API and remains covered by the existing timeout.
     */
    public void onHostPreBattleCancellationSelected(InteractionDialogAPI dialog, String optionId,
                                                    Object optionData, String nativePluginClassName) {
        if(service.role()==CoopConnectionRole.HOST&&!initialInitiatorTarget.isBlank()
                &&CoopNexerelinCompat.isPreBattleCancellationOption(optionData)
                &&CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI initialTarget
                &&initialInitiatorTarget.equals(preEngageFleetId(initialTarget))){
            initialInitiatorTarget="";pendingEncounterInitiator="";
        }
        try {
            if (!CoopNexerelinCompat.isPreBattleCancellationOption(optionData)
                    || service.role() != CoopConnectionRole.HOST
                    || !isSessionActive() || !service.isConnected()
                    || localBattleActive || battleEntryState.offer().battle().isBlank()
                    || sharedBattleTransition == null
                    || sharedBattleTransition.phase() != CoopBattleTransition.Phase.OFFERED) {
                return;
            }
            SectorEntityToken target = CoopStationFleetIdentity.encounterTarget(dialog);
            if (!(target instanceof CampaignFleetAPI fleet)
                    || !battleEntryState.offer().target().equals(preEngageFleetId(fleet))) {
                return;
            }
            String battleId = battleEntryState.offer().battle();
            String targetFleetId = battleEntryState.offer().target();
            String transitionId = sharedBattleTransition.transitionId();
            try {
                abortSharedTransition("host selected " + optionName(optionData)
                        + " before its native combat scene began");
            } finally {
                // A failed socket write must not keep the campaign interaction locked for the full timeout.
                clearPendingPreEngage();
            }
            CoopLog.info(CoopBattleBridge.class, "Coop pre-battle OFFER cancelled by explicit host choice"
                    + " option=" + optionName(optionData) + " transitionId=" + transitionId
                    + " battleId=" + battleId + " targetFleetId=" + targetFleetId
                    + " plugin=" + safeLogToken(nativePluginClassName)
                    + "; native cancellation option will still be forwarded unchanged");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop could not clean up the cancelled pre-battle offer; native choice remains unchanged", ex);
        }
    }

    private String preEngageFleetId(CampaignFleetAPI fleet) {
        String defender=coop.campaign.CoopExplorationDefenders.id(fleet);if(!defender.isBlank())return defender;
        String station=CoopStationFleetIdentity.id(fleet);
        if(!station.isBlank())return station;
        return delegated!=null&&delegated.binding()!=null?CoopBattleEngineReadings.mirrorCoopFleetId(fleet):safeId(fleet);
    }

    private static String optionName(Object optionData) {
        return optionData instanceof Enum<?> option ? option.name() : String.valueOf(optionData);
    }

    private static String safeLogToken(String value) {
        if (value == null || value.isBlank()) return "unknown";
        return value.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private void clearPendingPreEngage() {
        nativeAllyPreparation = null;
        battleEntryState.clearOffer();
    }

    private void expirePendingPreEngageIfNeeded(long nowMillis) {
        if(resolveUnansweredBattleInvitations(nowMillis))return;
        if (expireBattleEntryPreparation(nowMillis)) return;
        var offer = battleEntryState.offer();
        if (offer.battle().isBlank() || localBattleActive
                || nowMillis - offer.renewedAt() < offer.window(sharedBattleTransition)) {
            return;
        }
        String id = offer.battle();
        if (sharedBattleTransition != null && id.equals(sharedBattleTransition.battleId()))
            abortSharedTransition("battle invitation or scene preparation timed out");
        clearPendingPreEngage();
        CoopLog.warn(CoopBattleBridge.class, "Coop pre-battle offer expired without local combat scene battleId="
                + id + "; matching encounter cancelled on all participants");
    }

    /** Silence cannot authorize a different roster or an independent native battle. */
    private boolean resolveUnansweredBattleInvitations(long now){
        if(service.role()!=CoopConnectionRole.HOST||!isBattleAuthority()||sharedBattleTransition==null
                ||sharedBattleTransition.phase()!=CoopBattleTransition.Phase.OFFERED
                ||now-sharedBattleTransition.createdAtMillis()<CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS)return false;
        var unanswered=new LinkedHashSet<>(sharedBattleTransition.participantPlayerIds());
        unanswered.removeAll(sharedBattleTransition.acceptedParticipantPlayerIds());
        if(unanswered.isEmpty())return false;
        abortSharedTransition("battle invitation timed out without an explicit response");
        clearPendingPreEngage();
        queueBanner("联机：有人尚未明确答复，本轮参战邀请已取消；可重新邀请。");
        return true;
    }

    private boolean repairEvidenceNotice;
    void updateRewardValidationNotice(boolean sessionActive,long now){
        if(closed||!sessionActive||!service.isConnected()){rewardValidationWaiting=false;repairEvidenceNotice=false;nextRewardValidationNoticeAt=0;return;}
        if(now<nextRewardValidationNoticeAt||CoopBattleEngineReadings.currentGameState()!=GameState.CAMPAIGN)return;
        nextRewardValidationNoticeAt=now+1000;
        boolean waiting=rewards!=null&&rewards.awaitingAuthorityValidation();
        boolean held=waiting && Global.getSector()!=null && coop.rewards.CoopSharedRewardService.heldRepair(
                Global.getSector().getPersistentData(),session.remotePlayerId(),session.localPlayerId());
        if(held&&!repairEvidenceNotice)queueBanner("部分原舰维修缺少参战凭据，已保留待核。共同存档暂不可用，其他已核订单可继续处理。");
        repairEvidenceNotice=held;
        if(!held&&waiting&&!rewardValidationWaiting)queueBanner("联机：等待主机校验结算，可继续当前操作；主机购物时会在后台处理。");
        rewardValidationWaiting=waiting;
    }
    private long nextNativeDerelictQuery;
    private int nativeDerelictQueryIndex;

    private void tickGuestNativeDerelict(SectorAPI sector, long now) {
        if (service.role() != CoopConnectionRole.GUEST || sector == null || !service.isConnected()
                || CoopBattleEngineReadings.currentGameState() != GameState.CAMPAIGN) return;
        coop.campaign.CoopStockDerelictWake.resumeGuest(sector, this::holdsCampaignTargetId, session.remotePlayerId(), session.localPlayerId());
        if (now < nextNativeDerelictQuery) return;
        nextNativeDerelictQuery = now + 2000;
        var pending = coop.campaign.CoopStockDerelictWake.pendingGuest(sector, session.remotePlayerId(), session.localPlayerId());
        if (!pending.isEmpty()) {
            for (int i = 0; i < Math.min(8, pending.size()); i++) {
                var proof = pending.get(nativeDerelictQueryIndex % pending.size());
                delegation().requestNativeDerelictTerminal(proof);
                nativeDerelictQueryIndex = (nativeDerelictQueryIndex + 1) % pending.size();
            }
        }
    }

    /** Called once per pump frame (including while paused). Never throws. */
    public void tickCampaign(SectorAPI sector, boolean sessionActive, long nowMillis) {
        if (closed) return;
        try {
            try{if(sessionActive && service.isConnected() && CoopBattleEngineReadings.currentGameState()==GameState.CAMPAIGN && (service.role()==CoopConnectionRole.HOST || rewards!=null || sector!=null&&sector.getPersistentData()!=null&&sector.getPersistentData().containsKey("coop.sharedRewardPools.v1")))rewardService().tick();}
            catch(RuntimeException|LinkageError ex){CoopLog.debug(CoopBattleBridge.class,"Coop shared reward update deferred: "+ex.getClass().getSimpleName());}
            resumeNativeReturnAfterSeal();
            var cancelled=cancelledDelegatedScene;if(cancelled!=null&&!cancelled.returned&&cancelled.nativeBattle!=null&&cancelled.dialog!=null&&CoopBattleEngineReadings.currentGameState()==GameState.CAMPAIGN)suppressCancelledNativeSettlement(cancelled.dialog);
            updateRewardValidationNotice(sessionActive,nowMillis);
            if (!sessionActive) {
                postBattleOverlap.clear();
                var proof=committedScene;
                if(localBattleActive&&localBattleSharesTransition&&proof!=null&&isCommittedAuthorityScene(proof.engine())){
                    if(CoopBattleEngineReadings.currentGameState()!=GameState.CAMPAIGN)return; // native host combat still owns this journal
                    finishRetainedAuthorityCampaignReturn(nowMillis);
                }
                // Not a pure edge: a battle can be opened from the combat frame without this method
                // ever having seen an active session, and that battle still has to be released.
                if (sessionWasActive || localBattleActive || remoteBattleActive || hostedTransfer!=null
                        || pendingEngage != null || pendingDialog != null || pendingResult != null
                        || !engageDialogFleetId.isEmpty() || !customsDialogFleetId.isEmpty()) {
                    onSessionEnded(sector);
                    sessionWasActive = false;
                }
                flushBanners(sector);
                return;
            }
            sessionWasActive = true;
            if (hostedTransfer!=null) checkHostedTransfer(clock.getAsLong());
            if(delegated!=null)delegated.tick(sector);
            if (service.role()==CoopConnectionRole.GUEST && sector!=null && sector.getPersistentData()!=null
                    && sector.getPersistentData().containsKey(CoopDelegatedReceipt.WAIT))
                delegation().queryWorldReceipts(nowMillis);
            if (service.role()==CoopConnectionRole.HOST && sector!=null && sector.getPersistentData()!=null
                    && sector.getPersistentData().get(CoopWorldEvidence.WAITING) instanceof Map<?,?> pending
                    && !pending.isEmpty()) delegation().resumeMissingSources(nowMillis);
            encounterTargetHolds.refresh(nowMillis);
            videoSession.ensureViewInstalled(sector);
            updateVideoFallbackControl(nowMillis);
            retryPendingFleetCommand(nowMillis);
            videoSession.updateView(videoContext());
            observeCampaignInteractionDialog(sector);
            expirePendingPreEngageIfNeeded(nowMillis);
            autosave.tick(sector);
            // Before the combat-intent write below, so a battle that timed out this frame releases
            // the shared pause on the same frame rather than one later.
            if(service.role()==CoopConnectionRole.HOST && !remoteBattles.isEmpty()) {
                for(String player:new ArrayList<>(remoteBattles.keySet())) {
                    loadRemoteState(remoteBattles.get(player));maybeExpireRemoteBattle(nowMillis);
                    remoteBattles.put(player,remoteState());
                }
            } else maybeExpireRemoteBattle(nowMillis);
            maybeEndLocalBattle(nowMillis);
            if (sector != null && postBattleOverlap.hasPairs()) postBattleOverlap.advance(session.sessionId(), session.localPlayerId(),
                    sector.getPlayerFleet(), coop.fleet.CoopGuestMirrorHandle::current, nowMillis);
            pruneDisconnectedBattleGuests(nowMillis);
            driveSharedTransitionInCombat(nowMillis);
            drivePendingResult(sector, nowMillis);
            tickHostPatrol(sector);
            if (!sharedGuestPatrolRound.isEmpty() && (!sharedTransitionActive()
                    || !sharedGuestPatrolRound.equals(sharedBattleTransition.battleId()))) releaseSharedPatrol();
            try { tickGuestNativeDerelict(sector, nowMillis); }
            catch (RuntimeException | LinkageError unreadable) {
                CoopLog.debug(CoopBattleBridge.class, "Coop guest Derelict continuation pending: " + unreadable.getClass().getSimpleName());
            }
            tickStationState(sector,nowMillis);
            observeReturnedPursuit(sector);
            ensureGuestEncounterWrapped(sector);
            driveEngageDialog(sector);
            driveCustomsDialog(sector);
            continuation().tick(sector);
            driveJoinConsent(sector);
            drivePendingEngage(sector, nowMillis);
            driveBattleEntryReady(sector, nowMillis);
            drivePendingDialog(sector, nowMillis);
            flushBanners(sector);
            if (service.role() == CoopConnectionRole.HOST) {
                pauseCoordinator.setEitherInCombat(localBattleActive);
                pauseCoordinator.setGuestsInCombat(activeRemotePlayers());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop battle bridge tick failed", ex);
        }
    }

    /**
     * Phase 34D1: record the actual campaign interaction plugin used for an encounter. Nexerelin
     * replaces the vanilla fleet interaction plugin, so a generic "dialog opened" log is not enough
     * to diagnose when its pull-in path runs. This observer is intentionally read-only: it does not
     * replace the plugin, force an encounter choice, or treat a BattleAPI membership edge as proof
     * that the remote player entered tactical combat.
     */
    private void observeCampaignInteractionDialog(SectorAPI sector) {
        if (sector == null) {
            clearObservedInteractionDialog("no sector");
            return;
        }
        CampaignUIAPI ui;
        InteractionDialogAPI dialog;
        try {
            ui = sector.getCampaignUI();
            dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (dialog == null) {
            clearObservedInteractionDialog("dialog closed");
            return;
        }
        String pluginName = CoopNexerelinCompat.pluginClassName(dialog);
        CoopNexerelinCompat.DialogKind kind = CoopNexerelinCompat.classifyDialogPluginName(pluginName);
        String targetId = "";
        String targetName = "";
        SectorEntityToken target = null;
        try {
            target = dialog.getInteractionTarget();
            if (target != null) {
                targetId = safeText(target.getId());
                targetName = safeText(target.getName());
            }
        } catch (RuntimeException | LinkageError ignored) {
            targetId = "unreadable";
        }
        CampaignFleetAPI targetFleet = target instanceof CampaignFleetAPI fleet ? fleet : null;
        CampaignFleetAPI localPlayerFleet = null;
        CampaignFleetAPI partnerMirror = null;
        try {
            localPlayerFleet = sector.getPlayerFleet();
        } catch (RuntimeException | LinkageError ignored) {
            // Battle telemetry below will explicitly label unreadable player state.
        }
        try {
            partnerMirror = CoopGuestMirrorHandle.current(session.remotePlayerId());
        } catch (RuntimeException | LinkageError ignored) {
            // The mirror handle can legitimately be absent during a session transition.
        }
        String state = safeGameStateName();
        String targetBattle = fleetBattleTrace(targetFleet, localPlayerFleet, partnerMirror);
        String playerBattle = fleetBattleTrace(localPlayerFleet, localPlayerFleet, partnerMirror);
        String partnerBattle = fleetBattleTrace(partnerMirror, localPlayerFleet, partnerMirror);
        String signature = kind + "|" + pluginName + "|" + targetId + "|" + targetName
                + "|state=" + state + "|targetBattle=" + targetBattle
                + "|playerBattle=" + playerBattle + "|partnerBattle=" + partnerBattle;
        if (dialog == observedInteractionDialogIdentity && signature.equals(observedInteractionDialogSignature)) {
            return;
        }
        observedInteractionDialogIdentity = dialog;
        observedInteractionDialogSignature = signature;
        CoopLog.info(CoopBattleBridge.class, "Coop campaign interaction observed kind=" + kind
                + " plugin=" + pluginName + " targetId=" + targetId + " target='" + targetName
                + "' gameState=" + state + " targetBattle={" + targetBattle + "}"
                + " localPlayerBattle={" + playerBattle + "} partnerMirrorBattle={" + partnerBattle + "}"
                + "; BattleAPI membership/snapshots may be provisional dialog setup, not proof the player"
                + " chose Engage and not evidence of shared tactical combat");
    }

    private static String fleetBattleTrace(CampaignFleetAPI fleet, CampaignFleetAPI playerFleet,
                                           CampaignFleetAPI partnerMirror) {
        if (fleet == null) {
            return "fleet=none";
        }
        BattleAPI battle;
        try {
            battle = fleet.getBattle();
        } catch (RuntimeException | LinkageError ex) {
            return "fleet=" + safeId(fleet) + ",battle=unreadable";
        }
        if (battle == null) {
            return "fleet=" + safeId(fleet) + ",battle=none";
        }
        try {
            return "fleet=" + safeId(fleet)
                    + ",battleRef=" + Integer.toHexString(System.identityHashCode(battle))
                    + ",snapshots=" + battle.hasSnapshots()
                    + ",done=" + battle.isDone()
                    + ",playerInvolved=" + battle.isPlayerInvolved()
                    + ",localPlayerInvolved=" + (playerFleet != null && battle.isInvolved(playerFleet))
                    + ",partnerMirrorInvolved=" + (partnerMirror != null && battle.isInvolved(partnerMirror))
                    + ",side1=" + fleetSideTrace(battle.getSideOne())
                    + ",side2=" + fleetSideTrace(battle.getSideTwo());
        } catch (RuntimeException | LinkageError ex) {
            return "fleet=" + safeId(fleet) + ",battleRef="
                    + Integer.toHexString(System.identityHashCode(battle)) + ",state=partially-unreadable";
        }
    }

    private static String fleetSideTrace(List<CampaignFleetAPI> side) {
        if (side == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder().append(side.size()).append('[');
        int limit = Math.min(side.size(), 6);
        for (int i = 0; i < limit; i++) {
            CampaignFleetAPI fleet = side.get(i);
            if (i > 0) out.append(',');
            out.append(safeId(fleet)).append(':').append(CoopBattleEngineReadings.safeName(fleet));
        }
        if (side.size() > limit) out.append(",+").append(side.size() - limit);
        return out.append(']').toString();
    }

    private static String safeGameStateName() {
        try {
            return String.valueOf(Global.getCurrentState());
        } catch (RuntimeException | LinkageError ex) {
            return "unknown";
        }
    }

    private void clearObservedInteractionDialog(String reason) {
        if (observedInteractionDialogIdentity == null) {
            return;
        }
        observedInteractionDialogIdentity = null;
        observedInteractionDialogSignature = "";
        CoopLog.debug(CoopBattleBridge.class, "Coop campaign interaction closed reason=" + reason);
    }

    private static String safeText(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').trim();
    }

    /**
     * Red-team B3: drops a remote battle nobody has said anything about for
     * {@link #REMOTE_BATTLE_SILENCE_TIMEOUT_MILLIS}. Clearing the flag clears both things it feeds —
     * the link-death exemption and (via the caller, one statement later) the shared combat pause
     * intent — so the link is free to be declared dead and the world free to run.
     */
    private void maybeExpireRemoteBattle(long nowMillis) {
        if (!remoteBattleActive) {
            return;
        }
        long silence = nowMillis - remoteBattleSignalAtMillis;
        if (silence < REMOTE_BATTLE_SILENCE_TIMEOUT_MILLIS) {
            return;
        }
        String battleId = remoteBattleId;
        // D20: a status timeout is not a terminal result. Grace expiry is owned by the
        // delegated coordinator, which still validates session, sender and lease on return.
        if(delegated!=null && delegated.holdsAuthorityEnd(battleId,remoteBattleOwnerId,nowMillis))return;
        rememberClosedRemoteBattle(session.sessionId(), battleId, remoteBattleOwnerId);
        remoteBattleActive = false;
        remoteBattleSuppressEndBanner=false;remoteBattleNotice=null;
        lastCombatEndedAtMillis = nowMillis;
        remoteBattleSignalAtMillis = 0L;
        remoteStatus = null;
        remoteStatusDigest = "";
        remoteBattleId = "";
        remoteBattleOwnerId = "";
        List<String> concluded = List.copyOf(remoteBattleNpcFleetIds);
        remoteBattleNpcFleetIds.clear();
        notifyBattleConcluded(concluded, false);
        CoopLog.warn(CoopBattleBridge.class, "Coop no BATTLE_STATUS for " + silence
                + " ms on battleId=" + battleId + "; treating the partner's battle as over."
                + " The link-death exemption and the shared combat pause are released;"
                + " the host's authoritative state reconciles the fight itself.");
    }

    /** True while this client is piloting a coop battle (used by the threat watcher's gate). */
    /** A remote encounter claim reserves its target, but must not lock unrelated campaign UI. */
    public boolean isRemotePlayerInCombat(String playerId) {
        if(playerId==null)return false;
        var state=remoteBattles.get(playerId);
        return remoteBattleActive&&playerId.equals(remoteBattleOwnerId) || state!=null&&state.active();
    }

    /** Ordinary saves cannot manufacture a resumable tactical scene or abandon a pending choice. */
    public boolean needsOriginalSceneForSave() { return !saveHold("","").isEmpty(); }
    public String appliedReturnProof(String player,String binding) {
        return delegated==null?"":delegated.saveProof(player,binding);
    }
    public String saveHold(String binding,String proof) {
        if (isAnyCoopBattleActive())return "ACTIVE";
        if (hostedTransfer!=null || sharedTransitionActive())return "TRANSITION";
        if (soloReturns.pending(clock.getAsLong()) || (soloWaiting || soloDispatched) && clock.getAsLong()<soloUntil)
            return "SOLO";
        if (continuation!=null && continuation.needsOriginalMenu())return "MENU";
        if (delegated!=null && delegated.needsOriginalScene(binding,proof))return "DELEGATED";
        return "";
    }

    public boolean isAnyCoopBattleActive() {
        return localBattleActive || remoteBattleActive || !activeRemotePlayers().isEmpty();
    }

    /**
     * Wall clock the most recent battle on either side ended at, or 0 when none has since this
     * process started. Read by the link measurement (S5-A): a PING sent at or before this stamp was
     * answered by a pump that had been stopped, so its round trip describes the battle rather than the
     * network and cannot become an RTT sample.
     */
    public long lastCombatEndedAtMillis() {
        return lastCombatEndedAtMillis;
    }

    /**
     * True while the <em>remote</em> player is in a battle, as last reported by
     * {@code BATTLE_BEGIN}/{@code BATTLE_END}. This is the truth source for "the peer's campaign pump
     * is legitimately stopped", which is exemption (a) of the Phase 20.2 link-death rule — the shared
     * combat pause intent is host-only and so cannot answer the same question on the guest.
     *
     * <p>Deliberately sticky across a dead link: the last thing a peer says before it goes quiet for a
     * battle is {@code BATTLE_BEGIN}, and that is exactly the state that must survive the silence it
     * explains.
     */
    public boolean isRemoteBattleActive() {
        return remoteBattleActive || !activeRemotePlayers().isEmpty();
    }

    // ---- inbound -------------------------------------------------------------------------------

    private record InboundHandler(Consumer<CoopMessages.Message> handle, boolean requiresProof) { }

    private final Map<CoopMessages.Type, InboundHandler> inboundHandlers = createInboundHandlers();

    public Set<CoopMessages.Type> inboundTypes() {
        return inboundHandlers.keySet();
    }

    public boolean inboundRequiresProvenSocket(CoopMessages.Type type) {
        var handler = inboundHandlers.get(type);
        return handler != null && handler.requiresProof();
    }

    /** Dispatches one battle message after the network pump admits its session and socket. */
    public void handle(CoopMessages.Message message) {
        if (closed || relayDelegatedControl(message)) return;
        var handler = inboundHandlers.get(message.type());
        if (handler != null) handler.handle().accept(message);
    }

    private Map<CoopMessages.Type, InboundHandler> createInboundHandlers() {
        var routes = new EnumMap<CoopMessages.Type, InboundHandler>(CoopMessages.Type.class);
        routes.put(CoopMessages.Type.BATTLE_BEGIN, new InboundHandler(this::handleInboundBattleBegin, false));
        routes.put(CoopMessages.Type.BATTLE_STATUS, new InboundHandler(message -> handleRemoteBattle(message, this::handleBattleStatus), false));
        routes.put(CoopMessages.Type.BATTLE_END, new InboundHandler(message -> handleRemoteBattle(message, this::handleBattleEnd), false));
        routes.put(CoopMessages.Type.DEPLOYMENT_POOL, new InboundHandler(this::handleInboundDeployment, false));
        routes.put(CoopMessages.Type.ENCOUNTER_CONTINUATION, new InboundHandler(this::handleInboundContinuation, false));
        routes.put(CoopMessages.Type.DELEGATED_BATTLE, new InboundHandler(this::handleInboundDelegation, true));
        routes.put(CoopMessages.Type.STATION_STATE, new InboundHandler(this::handleInboundStation, false));
        routes.put(CoopMessages.Type.BATTLE_TRANSITION, new InboundHandler(this::handleSharedBattleTransition, false));
        routes.put(CoopMessages.Type.BATTLE_ENTRY, new InboundHandler(this::handleBattleEntry, true));
        routes.put(CoopMessages.Type.ENGAGE_GUEST, new InboundHandler(this::handleEngageGuest, false));
        routes.put(CoopMessages.Type.DIALOG_BEGIN, new InboundHandler(this::handleDialogBegin, false));
        routes.put(CoopMessages.Type.FLEET_COMMAND_REQUEST, new InboundHandler(this::handleFleetCommandRequest, false));
        routes.put(CoopMessages.Type.FLEET_COMMAND_RESULT, new InboundHandler(this::handleFleetCommandResult, false));
        routes.put(CoopMessages.Type.BATTLE_INVITE_REQUEST, new InboundHandler(this::handleBattleInvite, true));
        routes.put(CoopMessages.Type.BATTLE_INVITE_DECLINE, new InboundHandler(this::handleBattleInvite, true));
        routes.put(CoopMessages.Type.REWARD_POOL, new InboundHandler(this::handleInboundReward, false));
        routes.put(CoopMessages.Type.COMBAT_ENTITY_REQUEST, new InboundHandler(this::handleEntityRebuildRequest, false));
        routes.put(CoopMessages.Type.COMBAT_SYNC, new InboundHandler(this::handleSyncControl, true));
        routes.put(CoopMessages.Type.COMBAT_ENTITY_ACK, new InboundHandler(this::handleEntityRemovalAck, false));
        routes.put(CoopMessages.Type.COMBAT_PAUSE, new InboundHandler(this::handleCombatPause, true));
        routes.put(CoopMessages.Type.COMBAT_VIDEO_CONTROL, new InboundHandler(this::handleVideoControl, false));
        routes.put(CoopMessages.Type.COMBAT_VIDEO_FRAME, new InboundHandler(this::handleVideoFrame, false));
        return Map.copyOf(routes);
    }

    private void handleInboundBattleBegin(CoopMessages.Message message) {
        boolean replicaNotice = sharedReplicaBattleNotice(message);
        handleRemoteBattle(delegated == null ? message : delegated.presence(message),
                envelope -> handleBattleBegin(envelope, replicaNotice));
    }

    private void handleInboundDeployment(CoopMessages.Message message) {
        if (!isSessionActive() || sharedBattleTransition == null
                || sharedBattleTransition.phase().terminal() || deploymentRuntime == null) return;
        try {
            String action = CoopMessages.payload(message).requiredString("action");
            if (isBattleAuthority() && ("PLAN".equals(action) || "REQUEST".equals(action))) {
                String sender = message.senderId();
                var peer = session.localPlayerId().equals(sender) ? null : readyFleetCommandPeer(sender);
                if (peer == null || !combatPeerInputReady(sender, peer.peerSessionId())) return;
            }
            deploymentRuntime.handle(message, clock.getAsLong());
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop deployment pool message rejected", ex);
        }
    }

    private void handleInboundContinuation(CoopMessages.Message message) {
        if (!isSessionActive()) return;
        try {
            continuation().handle(message);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop invalid pursuit continuation ignored", ex);
        }
    }

    private void handleInboundDelegation(CoopMessages.Message message) {
        if (!isSessionActive()) return;
        try {
            delegation().handle(message);
            if (!requestedGuestFleetId.isBlank() && "PENDING".equals(CoopMessages.payload(message).optionalString("action", ""))) {
                requestedGuestInviteAt = clock.getAsLong();
            }
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop delegated control rejected", ex);
        }
    }

    private void handleInboundStation(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || !isSessionActive()
                || !session.sessionId().equals(message.sessionId()) || !session.remotePlayerId().equals(message.senderId())) return;
        try {
            String market = CoopStationCampaignState.marketId(message.payloadJson());
            var previous = pendingStationStates.get(market);
            if (!stationState.alreadyApplied(market, message.seq()) && (previous == null || message.seq() > previous.seq())) {
                pendingStationStates.put(market, message);
            }
            while (pendingStationStates.size() > 32) pendingStationStates.remove(pendingStationStates.keySet().iterator().next());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected station state", ex);
        }
    }

    private void handleInboundReward(CoopMessages.Message message) {
        if (!isSessionActive() || !session.sessionId().equals(message.sessionId())
                || (service.role() == CoopConnectionRole.HOST && readyFleetCommandPeer(message.senderId()) == null)) return;
        try {
            rewardService().handle(message);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop reward message rejected", ex);
        }
    }

    private void handleFleetCommandRequest(CoopMessages.Message message) {
        if (!isBattleAuthority() || message == null || !isSessionActive()
                || !session.sessionId().equals(message.sessionId())) return;
        CoopFleetCommand.Request request;
        try { request = CoopMessages.parseFleetCommandRequest(message); }
        catch (RuntimeException ex) { CoopLog.warn(CoopBattleBridge.class, "Rejected malformed fleet command request", ex); return; }
        String sender = cleanPlayerId(message.senderId());
        coop.session.CoopPeerSessionRegistry.PeerSnapshot peer = readyFleetCommandPeer(sender);
        // Check identity before looking in the idempotence cache or constructing a response.
        // A forged body must never retrieve another player's result or choose its recipient.
        if (peer == null || !sender.equals(request.playerId())) return;
        if (service.role() == CoopConnectionRole.GUEST && (!delegatedDispatch
                || !peer.peerSessionId().equals(CoopMessages.payload(message).optionalString("lease", "")))) return;
        String expectedBattle = sharedBattleTransition == null ? "" : sharedBattleTransition.battleId();
        if (!sharedCombatInputReady() || expectedBattle.isBlank()
                || !expectedBattle.equals(request.battleId())) {
            sendFleetCommandRejection(request, CoopFleetCommand.Code.WRONG_BATTLE, "no matching active shared battle");
            return;
        }
        if (!isFleetCommandParticipant(sender)) {
            sendFleetCommandRejection(request, CoopFleetCommand.Code.UNAUTHORIZED, "peer is not this battle participant");
            return;
        }
        if (!expectedBattle.equals(fleetCommandLedgerBattleId)) {
            clearFleetCommandTargets();
            fleetCommandChannel.reset(session.sessionId(), expectedBattle);
            fleetCommandPeerLeases.clear();
            fleetCommandBindings.clear();
            fleetExecutor.resetScope();
            fleetCommandLedgerBattleId = expectedBattle;
        }
        CoopFleetCommand.Result cached = fleetCommandChannel.cached(sender, request.sequence());
        if (cached != null) { sendFleetCommandResult(cached); return; }
        if (fleetCommandChannel.isPending(sender, request.sequence())) {
            sendFleetCommandQueued(request); return;
        }
        refreshFleetCommandScope(expectedBattle.equals(fleetCommandEngineBattleId) ? fleetCommandEngine : null);
        List<CoopFleetCommandScope.Binding> selected = fleetExecutor.select(request);
        if (request.action()==CoopFleetCommand.Action.FULL_RETREAT) {
            var member=request.controlledEntityId();
            boolean mine=!member.isEmpty() && CoopBattleEntityId.belongsToPlayer(member,sender);
            CoopLog.info(CoopBattleBridge.class,"Coop retreat admission battle="+expectedBattle
                    +" seat="+sender+" seq="+request.sequence()+" revision="+request.baseRevision()
                    +" member="+(member.isEmpty()?"GROUP":mine?member:"OUT_OF_SCOPE")
                    +" piloted="+(mine && combatPilots.isPlayerShip(member))
                    +" pilotPending="+(mine && combatPilots.pilotNotAutomatic(member))
                    +" admitted="+selected.stream().map(CoopFleetCommandScope.Binding::entityId).toList());
        }
        if (selected.isEmpty()) {
            String member=request.controlledEntityId();
            boolean pending=request.action()==CoopFleetCommand.Action.FULL_RETREAT && !member.isEmpty()
                    && CoopBattleEntityId.belongsToPlayer(member,sender) && combatPilots.pilotNotAutomatic(member);
            sendFleetCommandRejection(request, CoopFleetCommand.Code.UNAUTHORIZED,
                    pending ? CoopFleetTacticalInput.PILOT_BUSY : CoopFleetTacticalInput.NO_DEPLOYED_AI);
            return;
        }
        if (selected.size() > 64) {
            sendFleetCommandRejection(request, CoopFleetCommand.Code.BUSY, "batch exceeds 64 player-owned ships");
            return;
        }
        if (request.action() == CoopFleetCommand.Action.FULL_ASSAULT) {
            // The public API exposes only a side-wide assault flag; never approximate it by
            // changing all host/allied ships or silently substituting a different order.
            sendFleetCommandRejection(request, CoopFleetCommand.Code.ENGINE_REJECTED,
                    "FULL_ASSAULT has no player-scoped native API; use SEARCH_AND_DESTROY or ENGAGE_TARGET");
            return;
        }
        if (request.action() == CoopFleetCommand.Action.FULL_RETREAT
                && selected.stream().anyMatch(b -> !b.deployed().canBeGivenRetreatOrders())) {
            sendFleetCommandRejection(request, CoopFleetCommand.Code.ENGINE_REJECTED,
                    "a selected ship cannot accept retreat orders");
            return;
        }
        CoopFleetCommand.Result admission = fleetCommandChannel.admit(request, sender,
                session.sessionId(), expectedBattle);
        if (admission != null) sendFleetCommandResult(admission);
        else {
            fleetCommandPeerLeases.put(request, peer.peerSessionId());
            fleetCommandBindings.put(request, selected);
            sendFleetCommandQueued(request);
        }
    }

    private void sendFleetCommandQueued(CoopFleetCommand.Request request) {
        int total = fleetCommandBindings.entrySet().stream()
                .filter(e -> e.getKey().playerId().equals(request.playerId()) && e.getKey().sequence() == request.sequence())
                .mapToInt(e -> e.getValue().size()).findFirst().orElse(0);
        sendFleetCommandResult(new CoopFleetCommand.Result(request.sessionId(), request.battleId(), request.playerId(),
                request.sequence(), fleetCommandChannel.revision(), CoopFleetCommand.Code.QUEUED,
                "accepted; awaiting unpaused combat execution", total, 0, 0, List.of()));
    }

    /** The battle's explicit participant is the delegate; remotePlayerId is only a lobby shortcut. */
    private java.util.Set<String> battleGuestIds() {
        var ids=new java.util.LinkedHashSet<String>();
        for(var peer:CoopCombatFrameRecipientPolicy.readyRecipients(session.peerRegistry(),session.sessionId()))
            ids.add(peer.playerId());
        if(ids.isEmpty() && !cleanPlayerId(session.remotePlayerId()).isBlank())ids.add(session.remotePlayerId());
        return ids;
    }
    private String stagedEncounterId="";
    private Set<String> stagedNpcFleets=Set.of();
    private Set<String> hostedFleets(InteractionDialogAPI dialog,String target) {
        var ids=new LinkedHashSet<String>();ids.add(target);
        var battle=dialogBattle(dialog);
        if (battle!=null) {
            var group=new ArrayList<CampaignFleetAPI>();
            if (battle.getPlayerSide()!=null) group.addAll(battle.getPlayerSide());
            if (battle.getNonPlayerSide()!=null) group.addAll(battle.getNonPlayerSide());
            for (var fleet:group) {
                if (fleet==null || fleet.isPlayerFleet()) continue;
                String engine=safeId(fleet),id=preEngageFleetId(fleet);
                if (!engine.isBlank()) ids.add(engine);
                if (!id.isBlank()) ids.add(id);
            }
        }
        return Set.copyOf(ids);
    }
    private boolean hostedSetConflicts() {
        var ids=new LinkedHashSet<>(sharedTransitionNpcFleetIds);
        if (stagedEncounterId.equals(sharedBattleTransition.battleId())) ids.addAll(stagedNpcFleets);
        return ids.stream().anyMatch(target->blockedByDelegation(target,sharedBattleTransition.participantPlayerIds()));
    }

    boolean hostedClaim(String target,Set<String> players) {
        if (service.role()!=CoopConnectionRole.HOST) return false;
        if (sharedTransitionActive() && sharedBattleTransition.authorityPlayerId().equals(session.localPlayerId())) {
            if (sharedTransitionNpcFleetIds.contains(target)
                    || stagedEncounterId.equals(sharedBattleTransition.battleId()) && stagedNpcFleets.contains(target)) return true;
            if (players.stream().anyMatch(sharedBattleTransition::isParticipant)) return true;
        }
        if (!initialInitiatorTarget.isBlank() && (initialInitiatorTarget.equals(target)
                || players.contains(pendingEncounterInitiator))) return true;
        return hostedTransfer!=null && (hostedTransfer.target.equals(target) || players.contains(hostedTransfer.owner));
    }

    private boolean blockedByDelegation(String target,Set<String> seats) {
        return service.role()==CoopConnectionRole.HOST && delegated!=null
                && delegated.conflictsWithDelegation(target,seats);
    }
    private Set<String> availableBattleGuests() {
        var guests = battleGuestIds();
        if (delegated != null) guests.removeIf(delegated::engaged);
        return guests;
    }

    private boolean authenticatedPartner(String id) {
        return service.role()==CoopConnectionRole.HOST ? readyFleetCommandPeer(id)!=null
            : cleanPlayerId(session.remotePlayerId()).equals(id);
    }
    private boolean isFleetCommandParticipant(String playerId) {
        return sharedBattleTransition != null
                && session.sessionId().equals(sharedBattleTransition.sessionId())
                && cleanPlayerId(session.localPlayerId()).equals(sharedBattleTransition.authorityPlayerId())
                && sharedBattleTransition.isParticipant(playerId);
    }

    private coop.session.CoopPeerSessionRegistry.PeerSnapshot readyFleetCommandPeer(String playerId) {
        if(delegated!=null&&delegated.authority()&&service.isConnected()&&delegated.replicaLeases().containsKey(playerId))return new coop.session.CoopPeerSessionRegistry.PeerSnapshot(playerId,playerId,coop.session.CoopPeerSessionRegistry.Status.CONNECTED,true,session.sessionId(),delegated.replicaLeases().get(playerId),session.seedLong(),session.seedString(),session.sectorFingerprint(),true);
        if (service.role() != CoopConnectionRole.HOST || !service.isConnected()
                || session.sessionId() == null || playerId == null || playerId.isBlank()) return null;
        return session.peerRegistry().find(playerId)
                .filter(peer -> peer.status() == coop.session.CoopPeerSessionRegistry.Status.CONNECTED
                        && peer.handshakeValidated() && peer.seedLocked()
                        && session.sessionId().equals(peer.sessionId())
                        && peer.peerSessionId() != null && !peer.peerSessionId().isBlank()&&service.isPeerConnected(playerId))
                .orElse(null);
    }

    private void sendFleetCommandRejection(CoopFleetCommand.Request request, CoopFleetCommand.Code code,
                                           String reason) {
        sendFleetCommandResult(new CoopFleetCommand.Result(session.sessionId(), request.battleId(),
                request.playerId(), request.sequence(), fleetCommandChannel.revision(), code, reason));
    }

    private void handleFleetCommandResult(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST || message == null || !isSessionActive()
                || !session.sessionId().equals(message.sessionId())) return;
        try {
            String sender = cleanPlayerId(message.senderId());
            var binding = delegated == null ? null : delegated.binding();
            if (!service.isConnected() || !(binding == null ? sender.equals(cleanPlayerId(session.remotePlayerId()))
                    : delegatedDispatch && sender.equals(binding.authority())
                            && session.peerSessionId().equals(CoopMessages.payload(message).optionalString("lease", "")))) return;
            CoopFleetCommand.Result result = CoopMessages.parseFleetCommandResult(message);
            if (!session.sessionId().equals(result.sessionId())
                    || !result.playerId().equals(cleanPlayerId(session.localPlayerId()))) return;
            synchronized (this) {
                boolean matchesPending = pendingFleetCommand != null
                        && result.sequence() == pendingFleetCommand.sequence()
                        && result.battleId().equals(pendingFleetCommand.battleId());
                // Ignore late results from a prior battle. A matching pending command can still
                // receive an explicit WRONG_BATTLE rejection if the authority changed mid-flight.
                String currentBattle = fleetCommandReplicaBattle();
                if (!matchesPending && !result.battleId().equals(currentBattle)) return;
                if (!result.terminal() && !matchesPending) return;
                if (matchesPending) {
                    if (result.terminal()) {
                        if (pendingTacticalSubmission) {
                            if (!tacticalInput.result(pendingFleetCommand, result)) showTacticalResult(pendingFleetCommand,result);
                        }
                        pendingFleetCommand = null;
                        pendingTacticalSubmission = false;
                        pendingFleetCommandAcknowledged = false;
                    } else {
                        pendingFleetCommandAcknowledged = true;
                        pendingFleetCommandRetries = 0;
                    }
                }
                if (result.battleId().equals(currentBattle)) {
                    fleetCommandClientRevision = Math.max(fleetCommandClientRevision, result.revision());
                }
                lastFleetCommandResult = result;
            }
            CoopLog.info(CoopBattleBridge.class, "Fleet command result seq=" + result.sequence()
                    + " revision=" + result.revision() + " code=" + result.code() + " reason=" + result.reason());
        } catch (RuntimeException ex) { CoopLog.warn(CoopBattleBridge.class, "Rejected malformed fleet command result", ex); }
    }

    private void showTacticalResult(CoopFleetCommand.Request request,CoopFleetCommand.Result result) {
        var engine = Global.getCombatEngine();
        var ui = engine == null ? null : engine.getCombatUI();
        if (ui == null) return;
        if (request.action()==CoopFleetCommand.Action.FULL_RETREAT && CoopFleetTacticalInput.emptyDeployment(result))
            ui.addMessage(0,CoopFleetTacticalInput.emptyRetreatNotice(request));
        else if (result.applied()) ui.addMessage(0, "已向本人舰船下令 · ", Integer.toString(result.appliedCount()) + " 艘");
        else if (result.code() == CoopFleetCommand.Code.PARTIAL_APPLIED)
            ui.addMessage(0, "本人舰队指令 · 已执行 ", Integer.toString(result.appliedCount()), " 艘，失败 ", Integer.toString(result.failedCount()), " 艘");
        else if (result.code()==CoopFleetCommand.Code.STALE_REVISION)
            ui.addMessage(0,"战术状态持续变化，指令未执行。可在战术地图重新下令。");
        else if (result.code()==CoopFleetCommand.Code.NO_COMMAND_POINTS)
            ui.addMessage(0, "权威战场指挥点不足，本人舰队指令未执行。");
        else ui.addMessage(0, "本人舰队指令未执行 · ", result.code().name());
    }

    private void applyPendingFleetCommands(CombatEngineAPI engine, long nowMillis) {
        if (!isBattleAuthority() || engine == null || !sharedCombatInputReady()) return;
        try { if (engine.isPaused()) return; }
        catch (RuntimeException | LinkageError ex) { return; }
        for (int n = 0; n < 4; n++) {
            if (engine.isPaused()) break;
            CoopFleetCommand.Request request = fleetCommandChannel.poll();
            if (request == null) break;
            String acceptedLease = fleetCommandPeerLeases.remove(request);
            List<CoopFleetCommandScope.Binding> acceptedShips = fleetCommandBindings.remove(request);
            var outcome = queuedFleetCommandOutcome(engine, request, acceptedLease, acceptedShips);
            sendFleetCommandResult(fleetCommandChannel.complete(request, outcome), acceptedLease);
        }
    }

    private CoopFleetCommand.Result queuedFleetCommandOutcome(CombatEngineAPI engine, CoopFleetCommand.Request request,
            String lease, List<CoopFleetCommandScope.Binding> ships) {
        CoopFleetCommand.Code code = CoopFleetCommand.Code.INTERNAL_ERROR;
        String reason = "engine command failed";
        try {
            var refusal = queuedFleetCommandRefusal(request, lease);
            if (refusal == null) {
                var applied = applyFleetCommandToEngine(engine, request, ships);
                if (applied != null) return applied;
            } else {
                code = refusal.code;
                reason = refusal.reason;
            }
        } catch (RuntimeException | LinkageError ex) {
            code = CoopFleetCommand.Code.INTERNAL_ERROR;
            reason = ex.getClass().getSimpleName();
            CoopLog.warn(CoopBattleBridge.class, "Fleet command application failed", ex);
        }
        return fleetCommandRejected(request, code, reason, ships);
    }

    private FleetCommandRefusal queuedFleetCommandRefusal(CoopFleetCommand.Request request, String lease) {
        var peer = readyFleetCommandPeer(request.playerId());
        if (!request.sessionId().equals(session.sessionId()) || sharedBattleTransition == null
                || !request.battleId().equals(sharedBattleTransition.battleId())) return FleetCommandRefusal.BATTLE;
        if (!isFleetCommandParticipant(request.playerId()) || peer == null || lease == null
                || !lease.equals(peer.peerSessionId())) return FleetCommandRefusal.PARTICIPANT;
        if (!fleetCommandChannel.isCurrentRevision(request)) return FleetCommandRefusal.REVISION;
        return null;
    }

    private enum FleetCommandRefusal {
        BATTLE(CoopFleetCommand.Code.WRONG_BATTLE, "battle changed before apply"),
        PARTICIPANT(CoopFleetCommand.Code.UNAUTHORIZED, "participant connection authorization changed while queued"),
        REVISION(CoopFleetCommand.Code.STALE_REVISION, "authoritative revision advanced while command was queued");

        final CoopFleetCommand.Code code;
        final String reason;

        FleetCommandRefusal(CoopFleetCommand.Code code, String reason) {
            this.code = code;
            this.reason = reason;
        }
    }

    private void refreshFleetCommandScope(CombatEngineAPI engine) {
        fleetExecutor.refreshScope(engine, this::sharedCombatInputReady);
    }

    private CoopFleetCommand.Result applyFleetCommandToEngine(CombatEngineAPI engine, CoopFleetCommand.Request request,
            List<CoopFleetCommandScope.Binding> acceptedShips) {
        return fleetExecutor.apply(engine, request, acceptedShips, this::sharedCombatInputReady);
    }

    private CoopFleetCommand.Result fleetCommandRejected(CoopFleetCommand.Request request, CoopFleetCommand.Code code,
            String reason, List<CoopFleetCommandScope.Binding> ships) {
        return fleetExecutor.rejected(request, code, reason, ships);
    }

    private void clearFleetCommandTargets() { fleetExecutor.clearTargets(); }

    private void sendFleetCommandResult(CoopFleetCommand.Result result) {
        sendFleetCommandResult(result, null);
    }

    private void sendFleetCommandResult(CoopFleetCommand.Result result, String acceptedLease) {
        if (result == null || session.sessionId() == null
                || !session.sessionId().equals(result.sessionId())) return;
        coop.session.CoopPeerSessionRegistry.PeerSnapshot recipient = readyFleetCommandPeer(result.playerId());
        if (recipient == null || (acceptedLease != null && !acceptedLease.equals(recipient.peerSessionId()))) return;
        try {
            // A disappeared peer must never turn a private command result into a broadcast.
            if (service.role() == CoopConnectionRole.GUEST && isBattleAuthority()) {
                service.send(CoopMessages.fleetCommandResult(session.sessionId(), service.nextSeq(), clock.getAsLong(),
                        result, result.playerId(), recipient.peerSessionId()));
                service.flushOutbound();
            } else if (service.sendToPeerIfConnected(result.playerId(),
                    CoopMessages.fleetCommandResult(session.sessionId(), service.nextSeq(), clock.getAsLong(), result))) {
                service.flushOutbound();
            }
        } catch (RuntimeException | LinkageError ex) { CoopLog.warn(CoopBattleBridge.class, "Could not send fleet command result", ex); }
    }

    private void retryPendingFleetCommand(long nowMillis) {
        if (service.role() != CoopConnectionRole.GUEST || !service.isConnected()) return;
        synchronized (this) {
            if (pendingFleetCommand == null) return;
            if (!pendingFleetCommand.battleId().equals(fleetCommandReplicaBattle())) {
                lastFleetCommandResult = new CoopFleetCommand.Result(pendingFleetCommand.sessionId(),
                        pendingFleetCommand.battleId(), pendingFleetCommand.playerId(), pendingFleetCommand.sequence(),
                        fleetCommandClientRevision, CoopFleetCommand.Code.WRONG_BATTLE,
                        "shared battle ended before ACK arrived");
                pendingFleetCommand = null;
                pendingFleetCommandAcknowledged = false;
                return;
            }
            if (nowMillis < nextFleetCommandRetryAtMillis) return;
            if (!pendingFleetCommandAcknowledged && pendingFleetCommandRetries >= MAX_FLEET_COMMAND_RETRIES) {
                lastFleetCommandResult = new CoopFleetCommand.Result(pendingFleetCommand.sessionId(),
                        pendingFleetCommand.battleId(), pendingFleetCommand.playerId(), pendingFleetCommand.sequence(),
                        fleetCommandClientRevision, CoopFleetCommand.Code.INTERNAL_ERROR,
                        "host ACK timed out after bounded retries");
                pendingFleetCommand = null;
                pendingFleetCommandAcknowledged = false;
                return;
            }
            sendFleetCommandRequest(pendingFleetCommand, nowMillis);
            service.flushOutbound();
            pendingFleetCommandRetries++;
            nextFleetCommandRetryAtMillis = nowMillis + FLEET_COMMAND_RETRY_INTERVAL_MILLIS;
        }
    }

    private void updateVideoFallbackControl(long nowMillis) {
        videoSession.updateControl(videoContext(), nowMillis);
    }

    private boolean isLocalVideoOptionEnabled() {
        try { return CoopOptionsStore.system().bool(CoopOptionsRegistry.VIDEO_FALLBACK_ENABLED); }
        catch (RuntimeException | LinkageError ex) { return false; }
    }

    private void handleVideoControl(CoopMessages.Message message) {
        if (message != null) videoSession.handleControl(videoContext(), message.sessionId(), message.senderId(),
                () -> CoopMessages.parseCombatVideoControl(message));
    }

    private void handleVideoFrame(CoopMessages.Message message) {
        if (message != null) videoSession.handleFrame(videoContext(), message.sessionId(), message.senderId(),
                () -> CoopMessages.parseCombatVideoFrame(message));
    }

    private void driveOptionalNativeVideo(long nowMillis) {
        videoSession.driveCapture(videoContext(), nowMillis);
    }

    private void resetOptionalCombatFeatures() {
        clearFleetCommandTargets();
        fleetCommandEngine = null;
        fleetCommandEngineBattleId = "";
        synchronized (this) {
            pendingFleetCommand = null;
            pendingFleetCommandAcknowledged = false;
            lastFleetCommandResult = null;
            fleetCommandClientRevision = 0L;
            fleetCommandSequence = 0L;
        }
        videoSession.reset();
        fleetCommandChannel.reset("", "");
        fleetCommandPeerLeases.clear();
        fleetCommandBindings.clear();
        fleetExecutor.resetScope();
        fleetCommandLedgerBattleId = "";
        videoSession.clearView();
    }

    /** Connects the pre-battle handshake to the campaign's authoritative NPC mirror pipeline. */
    public void setBattleEntryFleetSync(Function<CampaignFleetAPI, CoopNpcFleetSnapshot> capture,
                                        BiPredicate<CoopNpcFleetSetSnapshot, Long> apply,
                                        LongSupplier sampleClock) {
        captureBattleEntryFleet = Objects.requireNonNull(capture, "capture");
        applyBattleEntryFleets = Objects.requireNonNull(apply, "apply");
        battleEntrySampleClock = Objects.requireNonNull(sampleClock, "sampleClock");
    }

    private boolean battleEntryPreparationRequired() {
        if (battleEntrySampleClock == null || !sharedTransitionActive()) {
            return false;
        }
        String hostId = service.role() == CoopConnectionRole.HOST ? session.localPlayerId() : session.remotePlayerId();
        return sharedBattleTransition.authorityPlayerId().equals(hostId);
    }

    private CoopBattleEntryPreparation entryPreparation() {
        if (!battleEntryPreparationRequired()) {
            return null;
        }
        var phase = sharedBattleTransition.phase();
        if (phase != CoopBattleTransition.Phase.OFFERED && phase != CoopBattleTransition.Phase.ACCEPTED) {
            return null;
        }
        if (battleEntryPreparation == null || !battleEntryPreparation.belongsTo(sharedBattleTransition)) {
            battleEntryPreparation = new CoopBattleEntryPreparation(sharedBattleTransition, service);
        }
        return battleEntryPreparation;
    }

    private void sendBattleEntryPreparation(String guest) {
        var entry = entryPreparation();
        if (entry == null) return;
        var contact = hostPatrol;
        String target = "", scene = "";
        if (contact != null && contact.prepared && contact.round.equals(sharedBattleTransition.battleId())) {
            target = contact.fleet.getId();
            scene = diktatEncounterChannel.sharedHostPatrolScene(contact.round);
            if (scene == null || !sharedTransitionNpcFleetIds.contains(target)) {
                abortSharedTransition("native patrol roster no longer belongs to this encounter");
                return;
            }
        }
        if (entry.sendRoster(guest, clock.getAsLong(), battleEntrySampleClock.getAsLong(),
                this::captureBattleEntryTargets, target, scene)) {
            CoopLog.info(CoopBattleBridge.class, "Coop sent battle entry fleet preparation to " + guest
                    + " battle=" + sharedBattleTransition.battleId() + " targets=" + sharedTransitionNpcFleetIds);
        }
    }

    private CoopNpcFleetSetSnapshot captureBattleEntryTargets() {
        var sector = safeCurrentSector();
        var targets = new ArrayList<CoopNpcFleetSnapshot>();
        for (String id : sharedTransitionNpcFleetIds) {
            // Stations use the existing native station state path and are never NPC mirrors.
            if (id.startsWith(CoopStationFleetIdentity.PREFIX)) {
                continue;
            }
            try {
                CampaignFleetAPI fleet;
                if (battleEntryState.offer().dialog() != null
                        && CoopStationFleetIdentity.encounterTarget(battleEntryState.offer().dialog()) instanceof CampaignFleetAPI target
                        && id.equals(preEngageFleetId(target))) {
                    fleet = target;
                } else {
                    fleet = lookUpBattleFleet(sector, id).fleet();
                }
                if (fleet != null) {
                    var snapshot = captureBattleEntryFleet.apply(fleet);
                    if (snapshot != null && id.equals(snapshot.coopFleetId())
                            && !snapshot.locationId().isBlank() && !snapshot.members().isEmpty()) {
                        targets.add(snapshot);
                        continue;
                    }
                }
                CoopLog.warn(CoopBattleBridge.class, "Coop could not capture battle entry target fleet=" + id);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBattleBridge.class, "Coop could not capture battle entry target fleet=" + id, ex);
            }
        }
        return CoopNpcFleetSetSnapshot.create(targets);
    }

    private void handleBattleEntry(CoopMessages.Message message) {
        if (!isSessionActive() || !service.isConnected()) {
            return;
        }
        var entry = entryPreparation();
        if (entry == null) {
            return;
        }
        try {
            var payload = CoopMessages.payload(message);
            if (!entry.matches(message, payload)) {
                return;
            }
            String sender = message.senderId();
            String action = payload.requiredString("action");
            if (service.role() == CoopConnectionRole.HOST && "READY".equals(action)) {
                if (readyFleetCommandPeer(sender) == null || !sharedBattleTransition.isParticipant(sender)
                        || !sharedTransitionNpcFleetIds.contains(payload.requiredString("target"))
                        || !entry.confirmGuest(sender, clock.getAsLong(), payload.optionalString("patrolReceipt", ""))) {
                    return;
                }
                CoopLog.info(CoopBattleBridge.class, "Coop confirmed native encounter ready player=" + sender
                        + " battle=" + sharedBattleTransition.battleId());
                if (sharedBattleTransition.phase() == CoopBattleTransition.Phase.ACCEPTED && entry.allGuestsReady()) {
                    releaseAcceptedParticipants(session.localPlayerId());
                }
            } else if (service.role() == CoopConnectionRole.GUEST && "PREPARE".equals(action)
                    && sharedBattleTransition.authorityPlayerId().equals(sender) && !entry.receivedRoster()
                    && sharedBattleTransition.phase() == CoopBattleTransition.Phase.ACCEPTED) {
                receiveBattleEntryRoster(entry, payload);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop failed to process battle entry preparation", ex);
        }
    }

    private void receiveBattleEntryRoster(CoopBattleEntryPreparation entry, CoopMessages.Payload payload) {
        var targets = CoopNpcFleetSetSnapshot.decode(payload.requiredString("set"));
        String patrol = payload.optionalString("patrolTarget", "");
        String scene = payload.optionalString("patrolBaselineV1", "");
        var seen = new LinkedHashSet<String>();
        for (var fleet : targets.fleets()) {
            String id = fleet.coopFleetId();
            if (!sharedTransitionNpcFleetIds.contains(id) || !seen.add(id)
                    || id.startsWith(CoopStationFleetIdentity.PREFIX)) {
                throw new IllegalArgumentException("Battle entry roster contains a non-matching mirror");
            }
        }
        if (patrol.isEmpty() != scene.isEmpty() || !patrol.isEmpty() && !seen.contains(patrol)) return;
        if (applyBattleEntryFleets.test(targets, payload.requiredLong("gameTimeMillis"))) {
            if (!scene.isEmpty()) {
                String round = sharedBattleTransition.battleId();
                if (!installPatrolScene(patrol, round, sharedBattleTransition.authorityPlayerId(), scene)) {
                    abortSharedTransition("native patrol members or captain do not match the authority");
                    return;
                }
                sharedGuestPatrolRound = round;
                reopenPreparedPatrol(round);
            }
            entry.rosterReceived(scene);
            CoopLog.info(CoopBattleBridge.class, "Coop applied battle entry target fleets=" + seen
                    + " battle=" + sharedBattleTransition.battleId());
        }
    }

    private boolean expireBattleEntryPreparation(long now) {
        if (service.role() != CoopConnectionRole.HOST || battleEntryPreparation == null
                || !battleEntryPreparation.belongsTo(sharedBattleTransition) || !sharedTransitionActive()
                || (sharedBattleTransition.phase() != CoopBattleTransition.Phase.OFFERED
                    && sharedBattleTransition.phase() != CoopBattleTransition.Phase.ACCEPTED)) {
            return false;
        }
        String guest = battleEntryPreparation.unavailableGuest(now);
        if (guest.isEmpty()) {
            return false;
        }
        abortSharedTransition("native encounter preparation timed out or connection changed for " + guest);
        clearPendingPreEngage();
        queueBanner("联机：" + playerName(guest) + " 未能准备遭遇界面，本次战斗已取消，可重新邀请。");
        return true;
    }

    private void driveBattleEntryReady(SectorAPI sector, long now) {
        if (service.role() != CoopConnectionRole.GUEST || localBattleActive || sector == null
                || sharedBattleTransition == null || sharedBattleTransition.phase() != CoopBattleTransition.Phase.ACCEPTED) {
            return;
        }
        var entry = entryPreparation();
        if (entry == null || !entry.receivedRoster()) {
            return;
        }
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        String target = battleEntryDialogTarget(dialog);
        if (entry.locallyReady()) {
            if (!entry.stillPrepared(dialog, target)) {
                abortSharedTransition("prepared encounter was closed before authority START");
            }
            return;
        }
        if (target.isBlank()) {
            return;
        }
        var wrapper = battleEntryWrapper(dialog);
        boolean initiatorMenu = session.localPlayerId().equals(sharedEncounterInitiator)
                && continuation().initialPresented(dialog);
        if ((wrapper.hasDeferredEngage() || wrapper.acceptedFleetEntryOption() != null || initiatorMenu)
                && entry.sendReady(dialog, target, now)) {
            CoopLog.info(CoopBattleBridge.class, "Coop native encounter ready target=" + target
                    + " battle=" + sharedBattleTransition.battleId());
        }
    }

    private boolean acceptPreparedBattleStart() {
        var entry = battleEntryPreparation;
        if (entry == null || !entry.belongsTo(sharedBattleTransition)) {
            return false;
        }
        var sector = safeCurrentSector();
        var ui = sector == null ? null : sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        return entry.stillPrepared(dialog, battleEntryDialogTarget(dialog));
    }

    private String battleEntryDialogTarget(InteractionDialogAPI dialog) {
        var wrapper = battleEntryWrapper(dialog);
        if (wrapper == null || !wrapper.ownsNativeDialog()
                || !(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
                || coop.campaign.CoopExplorationDefenders.location(safeCurrentSector(), target) == null) {
            return "";
        }
        String id = CoopBattleEngineReadings.mirrorCoopFleetId(target);
        return sharedTransitionNpcFleetIds.contains(id) ? id : "";
    }

    private static CoopFleetInteractionDialogWrapper battleEntryWrapper(InteractionDialogAPI dialog) {
        var plugin = dialog == null ? null : dialog.getPlugin();
        if (plugin instanceof CoopFleetInteractionDialogWrapper wrapper) {
            return wrapper;
        }
        return plugin instanceof CoopStationMarketDialog station ? station.continuationGate() : null;
    }

    private void handleSharedBattleTransition(CoopMessages.Message message) {
        if (!isSessionActive() || message == null
                || !session.sessionId().equals(message.sessionId())) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored BATTLE_TRANSITION outside its active session");
            return;
        }
        CoopMessages.BattleTransitionData data;
        try {
            data = CoopMessages.parseBattleTransition(message);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected malformed BATTLE_TRANSITION", ex);
            return;
        }
        String sender = cleanPlayerId(message.senderId());
        if (completeSealedReturn(sender, data)) return;
        String localPlayer = cleanPlayerId(session.localPlayerId());
        String remotePlayer = cleanPlayerId(session.remotePlayerId());
        if (!authenticatedTransitionPartner(sender, remotePlayer)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected BATTLE_TRANSITION from unauthenticated partner"
                    + " sender=" + sender + " expected=" + remotePlayer + " action=" + data.action());
            return;
        }
        if (data.action() == CoopMessages.BattleTransitionAction.OFFER) {
            receiveAuthenticatedTransitionOffer(message, data, sender, localPlayer);
            return;
        }
        if (isClosedReplicaReturnReplay(data, sender)) {
            sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_READY, "completed scene return replay");
            return;
        }
        if (!sharedTransitionActive() || !matchesTransitionIds(data)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored stale/mismatched BATTLE_TRANSITION action="
                    + data.action() + " transitionId=" + data.transitionId() + " battleId=" + data.battleId());
            return;
        }
        receiveCurrentTransitionAction(data, sender, localPlayer);
    }

    private boolean authenticatedTransitionPartner(String sender, String remotePlayer) {
        if (sender.isEmpty()) return false;
        if (delegatedDispatch && delegated != null && delegated.trustedActor(sender)) return true;
        if (service.role() != CoopConnectionRole.HOST) return sender.equals(remotePlayer);
        return sharedBattleTransition != null && sharedBattleTransition.isParticipant(sender)
                && (readyFleetCommandPeer(sender) != null || sender.equals(remotePlayer));
    }

    private boolean matchesTransitionIds(CoopMessages.BattleTransitionData data) {
        return sharedBattleTransition.transitionId().equals(data.transitionId())
                && sharedBattleTransition.battleId().equals(data.battleId());
    }

    private boolean isClosedReplicaReturnReplay(CoopMessages.BattleTransitionData data, String sender) {
        return isBattleReplica() && sharedBattleTransition != null
                && sharedBattleTransition.phase() == CoopBattleTransition.Phase.CLOSED
                && data.action() == CoopMessages.BattleTransitionAction.RETURN_BEGIN
                && matchesTransitionIds(data) && sender.equals(sharedBattleTransition.authorityPlayerId());
    }

    private void receiveCurrentTransitionAction(CoopMessages.BattleTransitionData data, String sender, String localPlayer) {
        boolean authority = isBattleAuthority();
        if (authority && !sharedBattleTransition.isParticipant(sender)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected transition reply from non-participant=" + sender);
            return;
        }
        if (!authority && !sender.equals(sharedBattleTransition.authorityPlayerId()) && !delegatedDispatch) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected transition authority action from=" + sender);
            return;
        }
        if (!authority && data.action() == CoopMessages.BattleTransitionAction.COMMIT
                && !(localBattleActive && sawCombatFrame && localBattleSharesTransition && matchesSharedTransitionScene())) {
            abortSharedTransition("host commit arrived after the guest scene left or changed");
            return;
        }
        boolean explicitDecline = CoopBattleEntryState.explicitInvitationDecline(data.reason());
        // A support pilot may decline. The encounter's initiator cancelling ends preparation for everyone.
        if (authority && data.action() == CoopMessages.BattleTransitionAction.ABORT
                && (hostedTransfer!=null || sender.equals(sharedEncounterInitiator) || !explicitDecline)) {
            abortSharedTransition("encounter preparation cancelled by participant: " + data.reason());
            clearPendingPreEngage();
            return;
        }
        applyReceivedTransition(data, sender, localPlayer, authority, explicitDecline);
    }

    private void applyReceivedTransition(CoopMessages.BattleTransitionData data, String sender, String localPlayer,
                                         boolean authority, boolean explicitDecline) {
        try {
            var action = CoopBattleTransition.Action.valueOf(data.action().name());
            boolean changed = authority && hostedTransfer!=null && hostedTransfer.child.equals(sharedBattleTransition.battleId())
                    ? hostedTransfer.apply(session,service::isPeerConnected,sharedBattleTransition,action,sender,data.reason(),clock.getAsLong())
                    : sharedBattleTransition.apply(action, sender, data.reason(), clock.getAsLong());
            if (changed && action == CoopBattleTransition.Action.COMMIT) upgradeSharedReplicaNotices();
            CoopLog.info(CoopBattleBridge.class, "Coop shared transition received action=" + data.action()
                    + " changed=" + changed + " phase=" + sharedBattleTransition.phase()
                    + " transitionId=" + data.transitionId() + " battleId=" + data.battleId());
            if (!changed) {
                if (!authority && action == CoopBattleTransition.Action.RETURN_BEGIN)
                    receiveReplicaReturnBegin("terminal replay after campaign return");
                return;
            }
            if (authority) receiveAuthorityTransitionAction(action, data, sender, localPlayer, explicitDecline);
            else receiveReplicaTransitionAction(action, data, localPlayer);
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected out-of-order BATTLE_TRANSITION action="
                    + data.action() + " phase=" + sharedBattleTransition.phase(), ex);
        }
    }

    private void receiveAuthenticatedTransitionOffer(CoopMessages.Message message,
            CoopMessages.BattleTransitionData data, String sender, String localPlayer) {
        if (service.role() != CoopConnectionRole.GUEST
                || !CoopBattleIdentity.belongsTo(data.battleId(), message.sessionId(), sender)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected BATTLE_TRANSITION OFFER owner/session mismatch"
                    + " sender=" + sender + " battleId=" + data.battleId());
            return;
        }
        receiveSharedTransitionOffer(CoopBattleInvitation.from(data, CoopMessages.payload(message), sender, localPlayer,
                splitIds(data.npcFleetIds())));
    }

    /** The already-authenticated authority route; partial participant barriers stay pending. */
    private void receiveAuthorityTransitionAction(CoopBattleTransition.Action action,
            CoopMessages.BattleTransitionData data,String sender,String localId,boolean explicitDecline) {
        switch(action) {
            case ACCEPT, ABORT -> {
                if(action==CoopBattleTransition.Action.ACCEPT) {
                    queueBanner("联机："+CoopBattlePlayerLabels.confirmed(session,sender)+"。");
                    sendBattleEntryPreparation(sender);
                }
                if(sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACCEPTED) {
                    releaseAcceptedParticipants(localId);
                } else if(action==CoopBattleTransition.Action.ABORT
                        &&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ABORTED) {
                    finishTransitionAbort(data,explicitDecline);
                }
            }
            case SCENE_READY -> {
                if(sharedBattleTransition.phase()==CoopBattleTransition.Phase.SCENE_READY)
                    tryCommitHostSharedTransitionWhenReady("guest scene ready");
            }
            case RETURN_READY -> {
                if(sharedBattleTransition.phase()!=CoopBattleTransition.Phase.RETURN_READY||localBattleActive)return;
                commitAuthorityReturn(localId,"guest returned",clock.getAsLong(),"host return commit");
                localBattleSharesTransition=false;
                CoopLog.info(CoopBattleBridge.class,"Coop shared battle return committed battleId="+data.battleId());
            }
            default -> { }
        }
    }

    private void releaseAcceptedParticipants(String localId) {
        battleEntryState.renewOffer(sharedBattleTransition, clock.getAsLong());
        var entry = entryPreparation();
        if (entry != null && !entry.allGuestsReady()) {
            queueBanner("联机：参战玩家已确认，正在等待客机准备遭遇界面。");
            return;
        }
        // Stage and flush START before the wrapper can invoke either held native Engage.
        if(awaitInitiatorStart()){queueBanner("联机：参战者已就绪，等待战斗发起者继续交战。");return;}
        queueBanner("联机：参战玩家已确认加入，正在进入战斗。");
        if(applyTransitionAction(CoopBattleTransition.Action.START,localId,
                "participant accepted; authority releases both native Engage callbacks",
                clock.getAsLong(),"host release after guest consent")) {
            sendTransitionAction(CoopMessages.BattleTransitionAction.START,"guest accepted; authority start gate released");
            service.flushOutbound();
            battleEntryPreparation = null;
            CoopLog.info(CoopBattleBridge.class,"Coop shared battle START released after guest preparation"
                    +" transitionId="+sharedBattleTransition.transitionId()+" battleId="+sharedBattleTransition.battleId());
        }
    }

    /** This is the original !host route, including delegated forwarding. */
    private void receiveReplicaTransitionAction(CoopBattleTransition.Action action,
            CoopMessages.BattleTransitionData data,String localId) {
        switch(action) {
            case START -> {
                if (battleEntryPreparationRequired() && !acceptPreparedBattleStart()) {
                    abortSharedTransition("prepared encounter is no longer open on the participant");
                    return;
                }
                battleEntryPreparation = null;
                if (localId.equals(sharedEncounterInitiator) && !initiatorGuestTarget.isEmpty()
                        && sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)) {
                    var sector = safeCurrentSector();
                    var ui = sector == null ? null : sector.getCampaignUI();
                    var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
                    if (initiatorGuestTarget.equals(battleEntryDialogTarget(dialog)))
                        approveNativeEntry(dialog);
                }
                initiatorGuestTarget="";
                CoopLog.info(CoopBattleBridge.class,"Coop guest received authority START; held native Engage"
                        +" may now proceed transitionId="+data.transitionId()+" battleId="+data.battleId());
            }
            case COMMIT -> {
                rememberCommittedScene(authorityReplicaEngine,localId);
                localBattleSharesTransition=localBattleActive;
                rememberSharedCampaignBattle();
                CoopLog.info(CoopBattleBridge.class,"Coop shared battle committed; this confirms the"
                        +" transition only; real ship replica validation is required battleId="+data.battleId());
            }
            case RETURN_BEGIN -> receiveReplicaReturnBegin("guest already back in campaign");
            case RETURN_COMMIT -> {
                localBattleSharesTransition=false;
                if(delegated!=null&&delegated.binding()!=null)delegated.localClosed();
                CoopLog.info(CoopBattleBridge.class,"Coop shared battle return committed on guest battleId="+data.battleId());
            }
            case ABORT -> finishTransitionAbort(data,false);
            default -> { }
        }
    }

    private void receiveReplicaReturnBegin(String reason) {
        finishConfirmedReplicaScene(null);
        if(!localBattleActive&&CoopBattleEngineReadings.currentGameState()==GameState.CAMPAIGN)sendReturnReady(reason);
    }

    private void finishTransitionAbort(CoopMessages.BattleTransitionData data,boolean explicitDecline) {
        // Only an explicit refusal leaves the initiator's native solo menu available.
        if(explicitDecline)allowHostSoloEncounter(data.battleId(),battleEntryState.offer().dialog(),sharedTransitionNpcFleetIds);
        cancelPendingSharedEngage(!explicitDecline);
        if(!explicitDecline&&data.battleId().equals(battleEntryState.offer().battle()))clearPendingPreEngage();
        localBattleSharesTransition=false;
        CoopLog.warn(CoopBattleBridge.class,"Coop shared transition aborted reason="
                +sharedBattleTransition.abortReason()+" battleId="+data.battleId());
    }

    private void commitAuthorityReturn(String actor,String reason,long now,String context) {
        applyTransitionAction(CoopBattleTransition.Action.RETURN_COMMIT,actor,reason,now,context);
        sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_COMMIT,reason);
        var sector=Global.getSector();
        if(service.role()==CoopConnectionRole.HOST&&sector!=null&&sharedBattleTransition!=null
                &&sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED){
            var data=sector.getPersistentData();
            var round=coop.career.CoopEncounterRounds.get(data,sharedBattleTransition.battleId());
            if(round!=null&&round.authority().equals(actor)){
                boolean victory = "WIN".equals(sharedBattleTransition.outcome());
                for(String target:round.targets()) {
                    coop.career.CoopEncounterRounds.settleCasualtyReturn(data,round.id(),actor,target);
                    coop.career.CoopEncounterRounds.settleDefeatReturn(data,round.id(),actor,target);
                    if (victory) coop.career.CoopGuestMilitaryBounty.confirmWinningReturn(sector,session.localPlayerId(),round.id(),actor,target);
                }
                if (victory || "LOSS".equals(sharedBattleTransition.outcome())) {
                    settleCampaignReturn(sector,round.id(),actor,victory);
                    if (!round.parent().isBlank() && coop.career.CoopEncounterRounds.confirmedReturn(data,round.id(),actor,victory))
                        for (String target:round.targets())
                        CoopPursuitOrders.settled(data,session.sessionId(),target,round.parent(),round.id());
                }
            }
        }
    }

    private void receiveSharedTransitionOffer(CoopBattleInvitation offer) {
        var origin = offer.origin(sharedBattleTransition, sharedTransitionNpcFleetIds);
        if (origin == CoopBattleInvitation.Origin.INVALID_PURSUIT) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected pursuit without completed participant encounter battleId="
                    + offer.data().battleId());
            return;
        }
        if (sharedTransitionActive()) {
            logOverlappingOffer(offer.data());
            return;
        }

        installGuestOffer(offer);
        if (offer.targets().isEmpty()) {
            abortSharedTransition("host offered a battle without a resolvable NPC fleet id");
            return;
        }
        if (localBattleActive) {
            abortSharedTransition("participant is already in another local battle; no implicit consent");
            return;
        }
        resolveGuestInvitationConsent(offer, origin);
    }

    private void logOverlappingOffer(CoopMessages.BattleTransitionData offer) {
        if (matchesTransitionIds(offer)) {
            CoopLog.debug(CoopBattleBridge.class, "Coop ignored duplicate shared battle OFFER transitionId=" + offer.transitionId());
        } else {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored overlapping shared battle OFFER transitionId="
                    + offer.transitionId() + " current=" + sharedBattleTransition.transitionId());
        }
    }

    private void installGuestOffer(CoopBattleInvitation offer) {
        var data = offer.data();
        sharedEncounterInitiator = offer.initiator();
        sharedEncounterInitiatorName = offer.initiatorName();
        sharedBattleTransition = new CoopBattleTransition(messageSessionId(), data.transitionId(), data.battleId(),
                offer.authority(), offer.participant(), clock.getAsLong());
        sharedTransitionTimeoutReported = false;
        sharedTransitionEnemySummary = data.enemySummary();
        sharedTransitionLocationName = data.locationName();
        sharedTransitionNpcFleetIds.clear();
        sharedTransitionNpcFleetIds.addAll(offer.targets());
        applyTransitionAction(CoopBattleTransition.Action.OFFER, offer.authority(), data.reason(),
                clock.getAsLong(), "guest receive offer");
        CoopLog.info(CoopBattleBridge.class, "Coop shared battle OFFER received transitionId="
                + data.transitionId() + " battleId=" + data.battleId()
                + " enemy=" + sharedTransitionEnemySummary + " location=" + sharedTransitionLocationName
                + " npcFleetIds=" + joinIds(sharedTransitionNpcFleetIds));
    }

    private void resolveGuestInvitationConsent(CoopBattleInvitation offer, CoopBattleInvitation.Origin origin) {
        boolean ownAttack = offer.answersLocalAttack(requestedGuestFleetId, clock.getAsLong() - requestedGuestInviteAt,
                PENDING_ACTION_TIMEOUT_MILLIS);
        boolean inherited = origin == CoopBattleInvitation.Origin.INHERITED_PURSUIT;
        boolean retiredAttack = !ownAttack && retireSupersededGuestAttack();
        if (!ownAttack && !inherited && pendingEngage != null && offer.targets().contains(pendingEngage.coopFleetId())) {
            pendingEngage = null;
            autosave.cancel();
        }
        if (!ownAttack && !retiredAttack && coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) {
            abortSharedTransition("participant trading at market; automatic decline");
            CoopLog.info(CoopBattleBridge.class, "Coop market auto-declined shared battle offer transitionId="
                    + offer.data().transitionId());
            return;
        }
        String transitionId = offer.data().transitionId();
        if (inherited) {
            acceptInheritedPursuit(transitionId);
        } else if (ownAttack) {
            acceptRequestedAttack(transitionId);
        } else {
            consentTransitionId = transitionId;
            consentGrantedTransitionId = "";
            consentDialogVisible = false;
            CoopLog.info(CoopBattleBridge.class, "Coop invitation requires explicit Join/Decline transitionId="
                    + transitionId + " initiator=" + sharedEncounterInitiator + " priorAttackRetired=" + retiredAttack);
        }
    }

    private void acceptInheritedPursuit(String transitionId) {
        consentGrantedTransitionId = transitionId;
        consentTransitionId = "";
        consentDialogVisible = false;
        inheritedPursuitEntry = transitionId;
        queueSharedTransitionEngage();
        if (!sharedTransitionActive() || !transitionId.equals(sharedBattleTransition.transitionId())) return;
        applyTransitionAction(CoopBattleTransition.Action.ACCEPT, session.localPlayerId(),
                "same encounter participant follows pursuit", clock.getAsLong(), "inherited pursuit consent");
        sendTransitionAction(CoopMessages.BattleTransitionAction.ACCEPT, "same encounter participant follows pursuit");
        service.flushOutbound();
        queueBanner("联机：正在跟随本次交战的发起者进入追击。");
    }

    private void acceptRequestedAttack(String transitionId) {
        initiatorGuestTarget = requestedGuestFleetId;
        requestedGuestFleetId = "";
        consentGrantedTransitionId = transitionId;
        applyTransitionAction(CoopBattleTransition.Action.ACCEPT, session.localPlayerId(),
                "inviting guest already explicitly selected Engage", clock.getAsLong(), "guest initiated consent");
        sendTransitionAction(CoopMessages.BattleTransitionAction.ACCEPT, "guest initiated encounter; host accepted invitation");
        service.flushOutbound();
    }

    /** Retire this guest's old held attack without sending a refusal for the new offer. */
    private boolean retireSupersededGuestAttack(){
        String oldTarget=requestedGuestFleetId;
        requestedGuestFleetId="";requestedGuestInviteAt=0;initiatorGuestTarget="";
        if(oldTarget.isBlank())return false;
        var sector=Global.getSector();var ui=sector==null?null:sector.getCampaignUI();
        var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if(dialog==null)return false;
        var wrapper=dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper w?w
                :dialog.getPlugin() instanceof CoopStationMarketDialog station?station.continuationGate():null;
        boolean held=wrapper!=null&&(wrapper.hasDeferredEngage()||continuation!=null&&continuation.initialPresented(dialog));
        if(!held||!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
                ||!oldTarget.equals(CoopBattleEngineReadings.mirrorCoopFleetId(target)))return false;
        if(!dismissProvisionalGuestEncounter(dialog,target))return false;
        if(continuation!=null)continuation.clear();
        if(pendingEngage!=null&&oldTarget.equals(pendingEngage.coopFleetId())){pendingEngage=null;autosave.cancel();}
        return true;
    }

    /** Native contact init can allocate a Battle before the player chooses to fight. */
    private boolean dismissProvisionalGuestEncounter(InteractionDialogAPI dialog,CampaignFleetAPI target){
        if(localBattleActive||coop.compat.CoopRewardUiGuard.active(dialog))return false;
        var wrapper=dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper w?w
                :dialog.getPlugin() instanceof CoopStationMarketDialog station?station.continuationGate():null;
        if(wrapper==null||wrapper.hasRequestedNativeBattleEntry())return false;
        var battle=dialogBattle(dialog);
        if(battle!=null&&(battle.isDone()||ownsSharedCampaignBattle(battle)||soloRewardPermits.containsKey(battle)))return false;
        if(wrapper.getContext() instanceof com.fs.starfarer.api.impl.campaign.FleetEncounterContext nativeContext
                &&nativeContext.getLastEngagementOutcome()!=null)return false;
        var sector=Global.getSector();var player=sector==null?null:sector.getPlayerFleet();
        try{
            if(battle!=null&&player!=null&&battle.isInvolved(player)&&!cancelledNativeBattles.contains(battle)){
                battle.leave(player,false);battle.finish(BattleAPI.BattleSide.NO_JOIN,false);cancelledNativeBattles.add(battle);
            }
        }finally{dialog.dismiss();}
        CoopEngageDialogStaging.clear(target);
        engageDialogFleetId="";engageDialogFleetName="";engageDialogBecameBattle=false;
        return true;
    }

    private void handleBattleInvite(CoopMessages.Message message) {
        if (!isSessionActive() || !service.isConnected() || !session.sessionId().equals(message.sessionId())
                || !(service.role()==CoopConnectionRole.HOST ? readyFleetCommandPeer(message.senderId())!=null
                    : session.remotePlayerId().equals(message.senderId()))) return;
        try {
            var payload=CoopMessages.payload(message);
            String fleetId=payload.requiredString("fleetId"); long request=payload.requiredLong("requestSeq");
            if (fleetId.isBlank() || fleetId.length()>512 || request<0) return;
            if(payload.raw().containsKey("soloForce")) {
                if(payload.raw().containsKey("prepared")){
                    if(service.role()==CoopConnectionRole.GUEST && soloCharge!=null && !soloDispatched
                            && CoopSoloPursuit.matches(message,soloOrigin,soloCharge.probe(),soloChild,session.peerSessionId()))
                        soloCharge.acknowledge(payload.requiredString("prepared"));
                    return;
                }
                if(service.role()==CoopConnectionRole.GUEST&&soloCharge!=null&&!soloDispatched
                        && CoopSoloPursuit.matches(message,soloOrigin,soloCharge.confirmed(),soloChild,session.peerSessionId()))
                    soloReadyLease=session.peerSessionId();
                return;
            }
            if (message.type()==CoopMessages.Type.BATTLE_INVITE_DECLINE) {
                receiveBattleInvitationDecline(message,payload,fleetId,request);
                return;
            }
            String recovered=payload.optionalString("restoredPursuit","");
            if(!recovered.isEmpty()){
                receiveRestoredPursuit(message.senderId(),fleetId,request,recovered);
                return;
            }
            receiveHostBattleInvitation(message,fleetId,request);
        } catch (RuntimeException ex) { CoopLog.warn(CoopBattleBridge.class,"Rejected malformed battle invitation"); }
    }

    private void receiveRestoredPursuit(String actor,String target,long request,String recovered){
        if(service.role()!=CoopConnectionRole.HOST)return;
        var sector=Global.getSector();
        if(recovered.length()==36&&sector!=null){
            for(var option:CoopEncounterTargetHolds.pursuits(sector,session.sessionId(),session.localPlayerId(),actor,clock.getAsLong())){
                if(!option.id().equals(recovered)||!option.target().equals(target))continue;
                var fleet=lookUpBattleFleet(sector,target).fleet();
                if(nearRestoredTarget(CoopGuestMirrorHandle.current(actor),fleet)
                        &&delegation().offerRestored(option,actor,request,
                            Objects.toString(fleet.getContainingLocation().getName(),"原舰队所在地")))return;
            }
        }
        service.sendToPeerIfConnected(actor,CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),
                clock.getAsLong(),true,target,request));
    }

    private void receiveBattleInvitationDecline(CoopMessages.Message message,CoopMessages.Payload payload,
                                                String fleetId,long request) {
        if(service.role()==CoopConnectionRole.HOST&&delegated!=null
                &&delegated.cancelInvitationRequest(message.senderId(),fleetId,request))return;
        if (service.role()==CoopConnectionRole.HOST && sameHostInviteRequest(message.senderId(),fleetId,request)
                && (fleetId.equals(requestedHostFleetId)
                    || message.senderId().equals(pendingEncounterInitiator)&&fleetId.equals(initialInitiatorTarget)
                    || message.senderId().equals(sharedEncounterInitiator)&&fleetId.equals(battleEntryState.offer().target())
                    || message.senderId().equals(acceptedHostEntryOwner)&&fleetId.equals(acceptedHostEntryTarget))) {
            if (!requestedHostFleetId.isBlank()) {
                // No scene was staged yet. A cancellation cannot close an unrelated native dialog.
                retireUnacceptedHostInvitation();
                return;
            }
            if (sharedBattleTransition!=null && (sharedBattleTransition.phase().committedOpen()
                    || sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED
                    && initialInitiatorTarget.isBlank() && acceptedHostEntryTarget.isBlank())) return;
            if(sharedTransitionActive())abortSharedTransition("encounter initiator cancelled its invitation");
            else cancelPendingSharedEngage();
            retireUnacceptedHostInvitation();
        }
        if (service.role()==CoopConnectionRole.GUEST && request==requestedGuestInviteSeq
                && fleetId.equals(requestedGuestFleetId)) {
            boolean allowSolo=payload.optionalLong("allowSolo",0)==1;
            if(allowSolo) {
                permittedGuestSoloFleetId=requestedGuestFleetId;
                permittedGuestSoloPermit=payload.optionalString("rewardPermit","");
            } else {
                permittedGuestSoloFleetId="";
                permittedGuestSoloPermit="";
            }
            permittedGuestSoloUntil=clock.getAsLong()+PENDING_ACTION_TIMEOUT_MILLIS;
            if(!allowSolo)cancelPendingSharedEngage();
            requestedGuestFleetId="";
            queueBanner(allowSolo?"联机：主机不加入本次战斗，你继续独立参战；主机可留在大地图行动。"
                :"联机：主机忙或邀请已取消，本次开战已取消。");
        }
    }

    private void receiveHostBattleInvitation(CoopMessages.Message message,String fleetId,long request) {
        if (service.role()!=CoopConnectionRole.HOST) return;
        String requester = message.senderId();
        var peer = readyFleetCommandPeer(requester);
        if (peer == null) return;
        var key=new HostRequest(session.sessionId(),requester,peer.peerSessionId(),fleetId,request);
        if (key.lease==null || key.lease.isBlank()) return;
        if (!requestedHostFleetId.isBlank() && !currentRequest(queuedRequest)) declineHostInvitation(false);
        var prior=lastRequests.get(requester);
        if (prior!=null && key.session.equals(prior.session) && key.lease.equals(prior.lease)
                && request<=prior.number) return;
        lastRequests.put(requester,key);
        var archivePursuit = coop.career.CoopKallichorePatrol.originalPursuit(Global.getSector(), fleetId);
        if (archivePursuit != null && delegated != null && delegated.hasPersonalOffer(fleetId, requester, request)) return;
        boolean occupied = holdsCampaignTargetId(fleetId) || soloReturns.held(fleetId,clock.getAsLong());
        if (occupied && diktatEncounterChannel != null && diktatEncounterChannel.attachedDiktatPatrol(fleetId)) {
            var sector = Global.getSector();
            occupied = holdsBattleEncounterTargetId(fleetId) || coop.career.NativeKallichorePatrolChoice.holds(sector, fleetId)
                    || coop.career.NativeZigguratPatrolChoice.holds(sector, fleetId)
                    || !nearRestoredTarget(CoopGuestMirrorHandle.current(message.senderId()), lookUpBattleFleet(sector,fleetId).fleet());
        }
        boolean stagingHostJoin = !initialInitiatorTarget.isBlank() && !pendingEncounterInitiator.isBlank();
        if (occupied || localBattleActive || stagingHostJoin || delegated!=null && delegated.engaged(requester)
                || sharedTransitionActive() || !requestedHostFleetId.isBlank()) {
            if (sameHostInviteRequest(message.senderId(), fleetId, request)
                    && (fleetId.equals(requestedHostFleetId) || stagingHostJoin
                    && fleetId.equals(initialInitiatorTarget) && message.senderId().equals(pendingEncounterInitiator))) return;
            service.sendToPeerIfConnected(message.senderId(),CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),clock.getAsLong(),true,fleetId,request));
            return;
        }
        if (archivePursuit != null) {
            var carrier = CoopGuestMirrorHandle.current(requester);
            String location = CoopBattleEngineReadings.fleetLocationName(archivePursuit);
            if (!location.isBlank() && coop.career.CoopKallichorePatrol.belongsTo(archivePursuit, requester)
                    && nearRestoredTarget(carrier, archivePursuit)
                    && delegation().offerPersonalEncounter(fleetId, requester, request,
                            CoopBattleEngineReadings.safeName(archivePursuit), location)) return;
            service.sendToPeerIfConnected(requester, CoopMessages.battleInvite(session.sessionId(), service.nextSeq(),
                    clock.getAsLong(), true, fleetId, request));
            return;
        }
        if (!coop.career.CoopZigguratEncounter.admitGuestEngage(Global.getSector(), fleetId,
                message.senderId(), peer.peerSessionId() + "|" + request)) {
            service.sendToPeerIfConnected(message.senderId(), CoopMessages.battleInvite(
                    session.sessionId(), service.nextSeq(), clock.getAsLong(), true, fleetId, request));
            return;
        }
        if(fleetId.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX))
            coop.campaign.CoopExplorationDefenders.requested(Global.getSector(),fleetId);
        queuedRequest=key;
        captureInviteFleet(invitedFleet(Global.getSector(),fleetId));
        requestedHostFleetId=fleetId; requestedHostInviteSeq=request;requestedHostInvitePlayerId=message.senderId();
        requestedHostInviteAt=clock.getAsLong(); hostInvitePromptVisible=false;
        if(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) {
            CoopLog.info(CoopBattleBridge.class,"Coop host market auto-declined invitation from="+requestedHostInvitePlayerId);
            declineHostInvitation(true);return;
        }
        queueBanner("联机："+playerName(requestedHostInvitePlayerId)+" 请求你加入战斗，请选择加入或留在大地图。");
        CoopLog.info(CoopBattleBridge.class,"Coop host battle invitation queued player="+requestedHostInvitePlayerId+" request="+request+" fleetId="+fleetId);
    }

    private boolean sameHostInviteRequest(String sender,String fleetId,long request) {
        return sender.equals(requestedHostInvitePlayerId) && request==requestedHostInviteSeq
                && queuedRequest!=null && queuedRequest.number==request && sender.equals(queuedRequest.owner)
                && fleetId.equals(queuedRequest.target) && originalPeer(queuedRequest);
    }

    private void retireUnacceptedHostInvitation(){
        releasePrompt();
        queuedRequest=null;
        requestedHostInvitePlayerId="";requestedHostInviteSeq=0;requestedHostInviteAt=0;
    }

    private void driveHostJoinConsent(SectorAPI sector) {
        if (service.role()!=CoopConnectionRole.HOST || requestedHostFleetId.isBlank()) return;
        if(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) {declineHostInvitation(true);return;}
        if (localBattleActive) {declineHostInvitation(false);return;}
        if (!currentRequest(queuedRequest)) {
            // Only an explicit Stay decision may release an independent encounter.
            declineHostInvitation(false);return;
        }
        if (hostInvitePromptVisible || sector==null || sector.getCampaignUI()==null
                || sector.getCampaignUI().isShowingDialog() || CoopBattleEngineReadings.currentGameState()!=GameState.CAMPAIGN) return;
        String fleetId=requestedHostFleetId; long request=requestedHostInviteSeq;
        CampaignFleetAPI target=invitedFleet(sector,fleetId);
        if (target==null) return; // bounded retries while authoritative lookup catches up
        if (queuedFleet==null) captureInviteFleet(target);
        HostRequest key=queuedRequest;
        if (!currentRequest(key)) { declineHostInvitation(false);return; }
        CoopBattleJoinDialog prompt=new CoopBattleJoinDialog(playerName(requestedHostInvitePlayerId),CoopBattleEngineReadings.safeName(target), () -> {
            if (!currentRequest(key)) return;
            queueBanner("联机：你已选择加入 "+playerName(requestedHostInvitePlayerId)+" 的战斗，正在准备共享场景。");
            CoopLog.info(CoopBattleBridge.class,"Coop host battle invitation decision=JOIN player="+requestedHostInvitePlayerId+" request="+request+" fleetId="+fleetId);
            pendingEncounterInitiator=requestedHostInvitePlayerId;
            initialInitiatorTarget=fleetId;
            releasePrompt();
            pendingEngage=new PendingEngage(fleetId,CoopBattleEngineReadings.safeName(target),clock.getAsLong(),true,true);
            autosave.request("host accepted guest battle invitation");
        },()->{if (currentRequest(key)) declineHostInvitation(true);},
                ()->isSessionActive() && service.isConnected() && currentRequest(key));
        hostInvitePromptVisible=sector.getCampaignUI().showInteractionDialog(prompt,target);
    }

    private void declineHostInvitation(){declineHostInvitation(true);}
    private void declineHostInvitation(boolean allowSolo) {
        if (!originalPeer(queuedRequest)) { retireUnacceptedHostInvitation();return; }
        allowSolo=allowSolo && currentRequest(queuedRequest);
        if(!requestedHostFleetId.isBlank()){
            queueBanner(allowSolo?"联机：你选择留在大地图，对方将独立参战。":"联机：参战邀请已取消，本次不允许自动独立开战。");
            CoopLog.info(CoopBattleBridge.class,"Coop host battle invitation decision="+(allowSolo?"STAY_CAMPAIGN":"CANCEL")
                +" player="+requestedHostInvitePlayerId+" request="+requestedHostInviteSeq+" fleetId="+requestedHostFleetId);
        }
        if(allowSolo&&!requestedHostFleetId.isBlank()&&service.isConnected()){
            CampaignFleetAPI target=invitedFleet(Global.getSector(),requestedHostFleetId);
            // The host remains in its own star system. The invitation describes the remote encounter.
            String location = CoopBattleEngineReadings.fleetLocationName(target);
            if (location.isBlank()) location = CoopBattleEngineReadings.fleetLocationName(CoopGuestMirrorHandle.current(requestedHostInvitePlayerId));
            if (location.isBlank() && target == null) location = CoopBattleEngineReadings.currentLocationName();
            if (target != null && location.isBlank()) {
                allowSolo = false;
            } else if (delegation().offer(requestedHostFleetId, requestedHostInvitePlayerId, requestedHostInviteSeq,
                    target == null ? "敌方舰队" : CoopBattleEngineReadings.safeName(target), location)) {
                releasePrompt();
                return;
            }
            if (holdsCampaignTargetId(requestedHostFleetId) || delegated!=null
                    && delegated.engaged(requestedHostInvitePlayerId)) allowSolo = false;
        }
        String rewardPermit="";
        if(!requestedHostFleetId.isBlank()&&service.isConnected()&&allowSolo){
            try{rewardPermit=rewardService().authorizeBattle(requestedHostFleetId,requestedHostInvitePlayerId,Set.of(requestedHostInvitePlayerId));}
            catch(RuntimeException ex){allowSolo=false;CoopLog.warn(CoopBattleBridge.class,"Coop solo reward authorization failed; solo release cancelled",ex);}
        }
        if (!requestedHostFleetId.isBlank() && service.isConnected())
            service.sendToPeerIfConnected(requestedHostInvitePlayerId,CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                    true,requestedHostFleetId,requestedHostInviteSeq,allowSolo,rewardPermit));
        retireUnacceptedHostInvitation();
    }

    boolean declineBattleInvitation(String offered) {
        if (!sharedTransitionActive() || !offered.equals(sharedBattleTransition.transitionId())
                || !offered.equals(consentTransitionId)) return false;
        consentTransitionId=""; consentDialogVisible=false;
        abortSharedTransition("participant declined battle invitation");
        return true;
    }

    boolean acceptBattleInvitation(String offered) {
        if (!isSessionActive() || !service.isConnected() || !sharedTransitionActive()
                || !offered.equals(consentTransitionId) || !offered.equals(sharedBattleTransition.transitionId())) return false;
        if(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()){
            declineBattleInvitation(offered);return false;
        }
        consentGrantedTransitionId=offered; consentTransitionId=""; consentDialogVisible=false;
        if(session.localPlayerId().equals(sharedEncounterInitiator)&&!sharedTransitionNpcFleetIds.isEmpty())
            initiatorGuestTarget=sharedTransitionNpcFleetIds.get(0);
        queueSharedTransitionEngage();
        if (!sharedTransitionActive() || !offered.equals(sharedBattleTransition.transitionId())) return false;
        if (!applyTransitionAction(CoopBattleTransition.Action.ACCEPT,session.localPlayerId(),
                "guest clicked Join in invitation",clock.getAsLong(),"explicit invitation Join")) return false;
        sendTransitionAction(CoopMessages.BattleTransitionAction.ACCEPT,"guest clicked Join in invitation");
        service.flushOutbound();
        queueBanner("联机：已发送参战同意，正在准备遭遇界面；请选择出战舰船并进入战斗。");
        CoopLog.info(CoopBattleBridge.class,"Coop battle invite explicitly accepted and ACCEPT flushed transitionId="+offered);
        return true;
    }

    private void driveJoinConsent(SectorAPI sector) {
        driveHostJoinConsent(sector);
        if (!requestedGuestFleetId.isBlank() && clock.getAsLong()-requestedGuestInviteAt>PENDING_ACTION_TIMEOUT_MILLIS) {
            String target=requestedGuestFleetId;
            service.sendToPeerIfConnected(session.remotePlayerId(),CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                    true,target,requestedGuestInviteSeq,false,""));
            cancelPendingSharedEngage();
            requestedGuestFleetId=""; queueBanner("联机：战斗邀请等待超时，本次开战已取消。");
        }
        if (sector == null || consentTransitionId.isBlank() || consentDialogVisible
                || !sharedTransitionActive() || localBattleActive) return;
        if (!consentTransitionId.equals(sharedBattleTransition.transitionId())) return;
        if(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation()) {
            declineBattleInvitation(consentTransitionId);return;
        }
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui == null || CoopBattleEngineReadings.currentGameState() != GameState.CAMPAIGN) return;
        if (ui.isShowingDialog()) {
            InteractionDialogAPI existing=ui.getCurrentInteractionDialog();
            if (existing!=null && CoopStationFleetIdentity.encounterTarget(existing) instanceof CampaignFleetAPI target
                    && sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(target))) {
                // Replace only an unstarted native contact; never consume old rewards.
                dismissProvisionalGuestEncounter(existing,target);
            }
            return;
        }
        String offered = consentTransitionId;
        CoopBattleJoinDialog prompt = new CoopBattleJoinDialog(sharedEncounterInitiatorName.isBlank()?playerName(sharedEncounterInitiator.isBlank()?session.remotePlayerId():sharedEncounterInitiator):sharedEncounterInitiatorName,
                sharedTransitionEnemySummary, () -> {
                    acceptBattleInvitation(offered);
                }, () -> {
                    declineBattleInvitation(offered);
                }, () -> isSessionActive() && service.isConnected() && sharedTransitionActive()
                        && offered.equals(sharedBattleTransition.transitionId()));
        consentDialogVisible = ui.showInteractionDialog(prompt, null);
        if(consentDialogVisible)CoopLog.info(CoopBattleBridge.class,"Coop explicit battle invitation displayed transitionId="+offered
                +" initiator="+sharedEncounterInitiator);
    }

    private void offerSharedTransitionForLocalBattle() {
        if (service.role() != CoopConnectionRole.HOST || !isSessionActive() || !service.isConnected()) {
            return;
        }
        String participantId = cleanPlayerId(session.remotePlayerId());
        if (participantId.isEmpty() || localBattleNpcFleetIds.isEmpty()) {
            CoopLog.warn(CoopBattleBridge.class, "Coop shared battle OFFER unavailable: participant="
                    + participantId + " resolvableNpcFleetIds=" + localBattleNpcFleetIds.size()
                    + "; local battle continues without shared-scene transition");
            return;
        }
        if (sharedTransitionActive()) {
            CoopLog.warn(CoopBattleBridge.class, "Coop did not open another shared transition while one is active"
                    + " currentTransitionId=" + sharedBattleTransition.transitionId());
            return;
        }
        var guests = availableBattleGuests();
        if (guests.isEmpty()) {
            allowHostSoloEncounter(localBattleId, null, localBattleNpcFleetIds);
            return;
        }
        String transitionId = "st1." + localBattleId;
        sharedEncounterInitiator=pendingEncounterInitiator.isBlank()?session.localPlayerId():pendingEncounterInitiator;
        sharedEncounterInitiatorName=sharedEncounterInitiator.equals(session.localPlayerId())?session.localName():playerName(sharedEncounterInitiator);
        if(sharedEncounterInitiator.equals(session.localPlayerId()))retireUnacceptedHostInvitation();
        sharedBattleTransition = new CoopBattleTransition(session.sessionId(), transitionId, localBattleId,
                cleanPlayerId(session.localPlayerId()), guests, clock.getAsLong());
        sharedTransitionTimeoutReported = false;
        sharedTransitionEnemySummary = localEnemySummary;
        sharedTransitionLocationName = localBattleLocationName;
        sharedTransitionNpcFleetIds.clear();
        sharedTransitionNpcFleetIds.addAll(localBattleNpcFleetIds);
        if (!applyTransitionAction(CoopBattleTransition.Action.OFFER, session.localPlayerId(), "", 
                clock.getAsLong(), "host offer")) {
            sharedBattleTransition = null;
            return;
        }
        sendTransitionAction(CoopMessages.BattleTransitionAction.OFFER, "host battle scene started");
        CoopLog.info(CoopBattleBridge.class, "Coop shared battle OFFER sent transitionId=" + transitionId
                + " battleId=" + localBattleId + " enemy=" + localEnemySummary
                + " location=" + localBattleLocationName + " npcFleetIds=" + joinIds(sharedTransitionNpcFleetIds)
                + "; host scene is running; guest consent and authority replica commit remain required");
    }

    private void queueSharedTransitionEngage() {
        if (service.role() != CoopConnectionRole.GUEST || sharedBattleTransition == null
                || !sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)
                || sharedTransitionNpcFleetIds.isEmpty()) {
            return;
        }
        String targetFleetId = sharedTransitionNpcFleetIds.stream()
            .filter(id->findNpcMirror(Global.getSector(),id)!=null)
            .sorted(java.util.Comparator.comparingInt(id->id.startsWith(CoopStationFleetIdentity.PREFIX)?0:1))
            .findFirst().orElse(sharedTransitionNpcFleetIds.get(0));
        if(!engageDialogFleetId.isEmpty()&&!localBattleActive&&!CoopBattleEngineReadings.isDialogOpen(Global.getSector())){
            engageDialogFleetId="";engageDialogFleetName="";engageDialogBecameBattle=false;
        }
        if (!engageDialogFleetId.isEmpty()) {
            if (sharedTransitionNpcFleetIds.contains(engageDialogFleetId)) {
                return;
            }
            abortSharedTransition("guest already has an encounter dialog for a different fleet");
            return;
        }
        if (pendingEngage != null) {
            if (sharedTransitionNpcFleetIds.contains(pendingEngage.coopFleetId())) {
                return;
            }
            abortSharedTransition("guest already has a pending encounter for a different fleet");
            return;
        }
        pendingEngage = new PendingEngage(targetFleetId,
                sharedTransitionEnemySummary == null || sharedTransitionEnemySummary.isBlank()
                        ? "敌方舰队" : sharedTransitionEnemySummary,
                clock.getAsLong(), true, true);
        autosave.request("shared battle transition vs " + pendingEngage.fleetName());
        CoopLog.info(CoopBattleBridge.class, "Coop shared battle queued vanilla encounter prompt coopFleetId="
                + targetFleetId + " transitionId=" + sharedBattleTransition.transitionId());
    }

    private long sceneReadyRetryAt;
    private String sceneReadyLease;
    void tryCompleteGuestTransitionScene(long nowMillis) {
        if (!isBattleReplica() || !localBattleActive
                || !sawCombatFrame || !sharedTransitionActive()) {
            return;
        }
        CoopBattleTransition.Phase phase = sharedBattleTransition.phase();
        if (phase==CoopBattleTransition.Phase.SCENE_READY && isSessionActive() && service.isConnected()
                && sharedBattleTransition.sessionId().equals(session.sessionId()) && localBattleSharesTransition
                && session.peerSessionId()!=null && matchesSharedTransitionScene()
                && (nowMillis>=sceneReadyRetryAt || !session.peerSessionId().equals(sceneReadyLease))) {
            // Repeat the acknowledgement, never START, payment, local creation or COMMIT.
            sceneReadyLease=session.peerSessionId(); sceneReadyRetryAt=nowMillis+2000;
            sendTransitionAction(CoopMessages.BattleTransitionAction.SCENE_READY,"guest scene still ready");
            return;
        }
        if (phase == CoopBattleTransition.Phase.OFFERED || phase == CoopBattleTransition.Phase.ACCEPTED) {
            abortSharedTransition("guest local scene appeared before authority START");
            return;
        }
        if (phase != CoopBattleTransition.Phase.STARTING) {
            return;
        }
        if (!matchesSharedTransitionScene()) {
            CoopLog.warn(CoopBattleBridge.class, "Coop shared battle scene mismatch; refusing SCENE_READY"
                    + " transitionId=" + sharedBattleTransition.transitionId()
                    + " expectedLocation=" + sharedTransitionLocationName
                    + " actualLocation=" + localBattleLocationName
                    + " expectedNpcFleetIds=" + joinIds(sharedTransitionNpcFleetIds)
                    + " actualNpcFleetIds=" + joinIds(localBattleNpcFleetIds)
                    + " expectedEnemy=" + sharedTransitionEnemySummary + " actualEnemy=" + localEnemySummary);
            abortSharedTransition("guest local battle did not match offered location/fleet identity");
            return;
        }
        if (!applyTransitionAction(CoopBattleTransition.Action.SCENE_READY, session.localPlayerId(),
                "guest local combat frame exists after authority START", nowMillis, "guest scene ready")) {
            return;
        }
        localBattleSharesTransition = true;
        sceneReadyLease=session.peerSessionId(); sceneReadyRetryAt=nowMillis+2000;
        sendTransitionAction(CoopMessages.BattleTransitionAction.SCENE_READY, "guest local combat frame exists");
        CoopLog.info(CoopBattleBridge.class, "Coop shared battle guest scene ready transitionId="
                + sharedBattleTransition.transitionId() + " localBattleId=" + localBattleId
                + " sharedBattleId=" + sharedBattleTransition.battleId()
                + "; guest native simulation is gated pending authority frame/commit");
    }

    private boolean matchesSharedTransitionScene() {
        String localLocation = normalizeContext(localBattleLocationName);
        String offeredLocation = normalizeContext(sharedTransitionLocationName);
        if (localLocation.isEmpty() || offeredLocation.isEmpty() || !localLocation.equals(offeredLocation)
                || localBattleNpcFleetIds.isEmpty() || sharedTransitionNpcFleetIds.isEmpty()) {
            return false;
        }
        for (String id : localBattleNpcFleetIds) {
            if (sharedTransitionNpcFleetIds.contains(id)) {
                return true;
            }
        }
        return false;
    }

    /** COMMIT is legal only after both clients have a matching, live local battle scene. */
    private void tryCommitHostSharedTransitionWhenReady(String reason) {
        if (!isBattleAuthority() || !sharedTransitionActive()
                || sharedBattleTransition.phase() != CoopBattleTransition.Phase.SCENE_READY) {
            return;
        }
        if (!localBattleActive || !sawCombatFrame
                || !sharedBattleTransition.battleId().equals(localBattleId)) {
            return;
        }
        if (!matchesSharedTransitionScene()) {
            abortSharedTransition("host local combat scene did not match the offered target/location");
            return;
        }
        if (applyTransitionAction(CoopBattleTransition.Action.COMMIT, session.localPlayerId(), reason,
                clock.getAsLong(), "host commit after local scene readiness")) {
            sendTransitionAction(CoopMessages.BattleTransitionAction.COMMIT, reason);
            localBattleSharesTransition = true;
            rememberSharedCampaignBattle();
            CoopLog.info(CoopBattleBridge.class, "Coop shared battle committed after host and guest scenes ready"
                    + " transitionId=" + sharedBattleTransition.transitionId()
                    + " battleId=" + sharedBattleTransition.battleId());
        }
    }

    // One COMMIT-owned native scene. It proves local cleanup, never admission to a new session.
    private record CommittedScene(String session,String transition,String battle,String authority,String local,String localBattle,CombatEngineAPI engine,boolean delegatedWriter){}
    private CommittedScene committedScene;
    private void rememberCommittedScene(CombatEngineAPI engine,String local){
        if(sharedBattleTransition==null||engine==null||local==null||local.isBlank())return;
        if (service.role()==CoopConnectionRole.HOST && sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE
                && local.equals(sharedBattleTransition.authorityPlayerId()) && (participation==null || !participation.owns(sharedBattleTransition)))
            participation=new CoopHostedParticipation(sharedBattleTransition,session);
        committedScene=new CommittedScene(sharedBattleTransition.sessionId(),sharedBattleTransition.transitionId(),
                sharedBattleTransition.battleId(),sharedBattleTransition.authorityPlayerId(),local,localBattleId,engine,
                service.role()==CoopConnectionRole.GUEST && delegated!=null && delegated.authority()
                        && delegated.binding().battleId().equals(sharedBattleTransition.battleId()));
        if(service.role()==CoopConnectionRole.GUEST&&delegated!=null&&delegated.authority()
                &&delegated.binding().battleId().equals(sharedBattleTransition.battleId())
                &&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE
                &&sharedBattleTransition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                &&!delegated.parentBattle().isEmpty()&&isCommittedAuthorityScene(engine)){
            var sector=Global.getSector();
            if(sector!=null)coop.career.CoopRecoveryOnly.committedNativePursuit(sector.getPersistentData(),
                    recoveryOnlyStage(delegated.parentBattle()),delegated.binding().target(),delegated.binding().battleId());
        }
        if(service.role()==CoopConnectionRole.GUEST&&delegated!=null&&delegated.authority()
                &&sharedBattleTransition.phase()==CoopBattleTransition.Phase.ACTIVE
                &&isCommittedAuthorityScene(engine)&&!delegated.restoredParent().isEmpty()){
            var attempt=restoredPursuitAttempt;
            var sector=Global.getSector();
            if(attempt!=null&&sector!=null&&attempt.session().equals(session.sessionId())
                    &&attempt.parent().scene().equals(delegated.restoredParent())
                    &&attempt.target().equals(delegated.binding().target())){
                coop.career.CoopRecoveryOnly.finish(sector.getPersistentData(),attempt.parent());
                restoredPursuitAttempt=null;
                restoredNativeAllyPreparation=null;
            }
        }
    }
    private boolean matchesCommittedScene(CombatEngineAPI engine){
        var proof=committedScene;
        if(proof==null||engine==null||engine!=proof.engine()||sharedBattleTransition==null
                ||!proof.session().equals(sharedBattleTransition.sessionId())
                ||!proof.transition().equals(sharedBattleTransition.transitionId())
                ||!proof.battle().equals(sharedBattleTransition.battleId())
                ||!proof.authority().equals(sharedBattleTransition.authorityPlayerId())
                ||!proof.localBattle().equals(localBattleId)
                ||session.sessionId()!=null&&!proof.session().equals(session.sessionId()))return false;
        String current=cleanPlayerId(session.localPlayerId());
        return current.isBlank()||current.equals(proof.local());
    }
    private boolean isCommittedAuthorityScene(CombatEngineAPI engine){
        return matchesCommittedScene(engine)&&committedScene.local().equals(committedScene.authority());
    }
    private void finishRetainedAuthorityCampaignReturn(long now){
        var proof=committedScene;
        if(!localBattleActive||!localBattleSharesTransition||proof==null||!isCommittedAuthorityScene(proof.engine()))return;
        publishAuthorityCombatTerminal(proof.engine(),now);
        if("WIN".equals(pendingOutcome)||"LOSS".equals(pendingOutcome)
                ||"DISENGAGED".equals(pendingOutcome))endLocalBattle(pendingOutcome);
    }
    private final CoopCombatReturnExit replicaReturnExit=new CoopCombatReturnExit();
    private final CoopCombatReturnRetry returnRetry=new CoopCombatReturnRetry();
    private boolean finishConfirmedReplicaScene(CombatEngineAPI engine) {
        if(!localBattleActive||!localBattleSharesTransition||sharedBattleTransition==null)return false;
        String local=cleanPlayerId(session.localPlayerId());
        if(isSessionActive()){
            if(!sharedBattleTransition.sessionId().equals(session.sessionId()))return false;
        }else{
            if(!matchesCommittedScene(engine)||engine!=authorityReplicaEngine
                    ||!committedScene.battle().equals(authorityEngineReplicaBattle))return false;
            local=committedScene.local();
        }
        if(local.equals(sharedBattleTransition.authorityPlayerId())
                ||!sharedBattleTransition.committedParticipantPlayerIds().contains(local))return false;
        var phase=sharedBattleTransition.phase();
        if(!phase.returnPending())return false;
        if(engine!=null&&authorityReplicaEngine!=null&&engine!=authorityReplicaEngine)return false;
        if(engine==null)engine=authorityReplicaEngine;
        if(engine==null)try{engine=Global.getCombatEngine();}catch(RuntimeException|LinkageError ignored){}
        String result=sharedBattleTransition.outcome();
        if(replicaReturnExit.request(engine,sharedBattleTransition.battleId(),result)){
            pendingOutcome=result;return true;
        }
        return false;
    }
    private void driveReturnReplay(long now) {
        if(sharedBattleTransition==null||!isSessionActive()||!service.isConnected())return;
        var phase=sharedBattleTransition.phase();
        CoopMessages.BattleTransitionAction replay=null;
        if(isBattleAuthority()){
            if(phase==CoopBattleTransition.Phase.RETURNING)replay=CoopMessages.BattleTransitionAction.RETURN_BEGIN;
            else if(phase==CoopBattleTransition.Phase.CLOSED&&!localBattleActive)replay=CoopMessages.BattleTransitionAction.RETURN_COMMIT;
        }else if(isBattleReplica()&&!localBattleActive&&CoopBattleEngineReadings.currentGameState()==GameState.CAMPAIGN
                &&phase.returnPending())
            replay=CoopMessages.BattleTransitionAction.RETURN_READY;
        if(replay!=null&&returnRetry.due(sharedBattleTransition.transitionId(),replay,now))
            sendTransitionAction(replay,replay==CoopMessages.BattleTransitionAction.RETURN_BEGIN?sharedBattleTransition.outcome():"campaign return confirmation replay");
    }
    private void driveSharedTransitionInCombat(long nowMillis) {
        driveReturnReplay(nowMillis);
        if (!sharedTransitionActive()) {
            return;
        }
        if(resolveUnansweredBattleInvitations(nowMillis))return;
        if (localBattleActive && expireBattleEntryPreparation(nowMillis)) return;
        tryCommitHostSharedTransitionWhenReady("combat-frame readiness poll");
        if (!sharedTransitionActive() || !sharedBattleTransition.isTimedOut(nowMillis)) {
            return;
        }
        CoopBattleTransition.Phase phase = sharedBattleTransition.phase();
        if (phase == CoopBattleTransition.Phase.ACCEPTED && service.role() == CoopConnectionRole.GUEST
                && battleEntryPreparation != null && battleEntryPreparation.belongsTo(sharedBattleTransition)
                && battleEntryPreparation.locallyReady()
                && nowMillis - sharedBattleTransition.createdAtMillis() < CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS
                        + 2 * CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS) {
            // The host owns the shorter per-guest deadline. An early ready guest may wait through
            // the last invitation response, its preparation, and an initiator's explicit Continue.
            return;
        }
        if (phase.entryPending()) {
            CoopLog.warn(CoopBattleBridge.class, "Coop shared transition join timed out phase=" + phase
                    + " transitionId=" + sharedBattleTransition.transitionId()
                    + " missingSceneReady=" + sharedBattleTransition.waitingForScene()
                    + " localScene=" + localBattleActive + "/" + sawCombatFrame);
            abortSharedTransition("transition timed out in phase " + phase);
        } else if (phase.returnPending() && !sharedTransitionTimeoutReported) {
            // ACTIVE combat cannot be rolled back by ABORT. A return timeout needs diagnosis, not a
            // per-frame warning or a state-machine reset that could strand one client in combat.
            sharedTransitionTimeoutReported = true;
            CoopLog.warn(CoopBattleBridge.class, "Coop shared battle return handshake timed out phase=" + phase
                    + " transitionId=" + sharedBattleTransition.transitionId()
                    + "; waiting for campaign return confirmation rather than force-closing the scene");
        }
    }

    private void sendReturnReady(String reason) {
        if (!isBattleReplica() || !sharedTransitionActive()
                || !sharedBattleTransition.phase().returnPending()) {
            return;
        }
        if(sharedBattleTransition.phase()==CoopBattleTransition.Phase.RETURN_READY){
            // A fresh authenticated RETURN_BEGIN after reconnect must be answered even
            // after the bounded periodic replay budget was exhausted during the outage.
            sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_READY,reason);return;
        }
        if (applyTransitionAction(CoopBattleTransition.Action.RETURN_READY, session.localPlayerId(), reason,
                clock.getAsLong(), "guest return ready")) {
            sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_READY, reason);
            CoopLog.info(CoopBattleBridge.class, "Coop guest returned to campaign for shared battle="
                    + sharedBattleTransition.battleId() + " reason=" + reason);
        }
    }

    private void cancelPendingSharedEngage() { cancelPendingSharedEngage(true); }

    private void cancelPendingSharedEngage(boolean dismissEncounter) {
        battleEntryPreparation = null;
        if(dismissEncounter)captureCancelledUncommittedSharedScene();
        boolean awaitingNativeReturn=cancelledDelegatedScene!=null&&sharedBattleTransition!=null
                &&cancelledDelegatedScene.session.equals(sharedBattleTransition.sessionId())
                &&cancelledDelegatedScene.battle.equals(sharedBattleTransition.battleId())&&!cancelledDelegatedScene.returned;
        var targets=new LinkedHashSet<>(sharedTransitionNpcFleetIds);
        for(String target:List.of(requestedHostFleetId,requestedGuestFleetId,initialInitiatorTarget,battleEntryState.offer().target()))
            if(!target.isBlank())targets.add(target);
        var pendingDialog=battleEntryState.offer().dialog();var acceptedDialog=acceptedHostEntryDialog;
        battleEntryState.releaseInitialStart();initiatorGuestTarget="";
        battleEntryState.clearNativeApproval();
        initialInitiatorTarget="";pendingEncounterInitiator="";
        clearAcceptedHostEntry();if(continuation!=null)continuation.clear();
        inheritedPursuitEntry="";
        if(!localBattleActive&&!awaitingNativeReturn)restoreSharedJoinAnchor();
        consentTransitionId="";consentGrantedTransitionId="";consentDialogVisible=false;
        if (dismissEncounter && !localBattleActive&&!awaitingNativeReturn) {
            SectorAPI sector=Global.getSector();
            try {
                var ui=sector==null?null:sector.getCampaignUI();
                var dialog=ui==null?null:ui.getCurrentInteractionDialog();
                if (matchesCancelledDialog(dialog, pendingDialog, acceptedDialog, targets))
                    dismissCancelledDialog(sector, dialog);
                if(targets.contains(engageDialogFleetId)) {
                    CoopEngageDialogStaging.clear(findNpcMirror(sector,engageDialogFleetId));
                    engageDialogFleetId="";engageDialogFleetName="";engageDialogBecameBattle=false;
                }
            }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop cancelled encounter UI cleanup failed",ex);}
            queueBanner("联机：参战准备已取消或超时，已解除本次加入等待；可重新邀请。");
        }
        if (pendingEngage != null && targets.contains(pendingEngage.coopFleetId())) {
            pendingEngage = null;autosave.cancel();
        }
        if (!awaitingNativeReturn) closeAbortedDelegatedAdmission();
    }

    private boolean matchesCancelledDialog(InteractionDialogAPI dialog, InteractionDialogAPI pending,
                                            InteractionDialogAPI accepted, Set<String> targets) {
        if (dialog == null) return false;
        if (dialog == pending || dialog == accepted || dialog.getPlugin() instanceof CoopBattleJoinDialog) return true;
        return CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI fleet
                && (targets.contains(CoopBattleEngineReadings.mirrorCoopFleetId(fleet)) || targets.contains(preEngageFleetId(fleet)));
    }

    private void dismissCancelledDialog(SectorAPI sector, InteractionDialogAPI dialog) {
        var battle = dialogBattle(dialog);
        var player = sector == null ? null : sector.getPlayerFleet();
        try {
            if (battle == null || player == null || !battle.isInvolved(player) || cancelledNativeBattles.contains(battle)) return;
            battle.leave(player, false);
            battle.finish(BattleAPI.BattleSide.NO_JOIN, false);
            cancelledNativeBattles.add(battle);
        } finally {
            dialog.dismiss();
        }
    }

    private void closeAbortedDelegatedAdmission() {
        var transition = sharedBattleTransition;
        if (localBattleActive || transition == null || transition.phase() != CoopBattleTransition.Phase.ABORTED
                || transition.acceptedActions().containsKey(CoopBattleTransition.Action.COMMIT)
                || !transition.sessionId().equals(session.sessionId()) || delegated == null
                || delegated.binding() == null || !transition.battleId().equals(delegated.binding().battleId())) return;
        delegated.localClosed();
    }

    private void abortSharedTransition(String reason) {
        if (!sharedTransitionActive()) {
            return;
        }
        CoopBattleTransition.Phase phase = sharedBattleTransition.phase();
        if (phase.committedOpen()) {
            CoopLog.warn(CoopBattleBridge.class, "Coop cannot abort an active shared battle; return handshake is required"
                    + " phase=" + phase + " transitionId=" + sharedBattleTransition.transitionId());
            return;
        }
        if (applyTransitionAction(CoopBattleTransition.Action.ABORT, session.localPlayerId(), reason,
                clock.getAsLong(), "local transition abort")) {
            CoopMessages.BattleTransitionAction wireAction = CoopMessages.BattleTransitionAction.ABORT;
            sendTransitionAction(wireAction, reason);
            cancelPendingSharedEngage();
            localBattleSharesTransition = false;
            CoopLog.warn(CoopBattleBridge.class, "Coop shared battle transition aborted phase=" + phase
                    + " transitionId=" + sharedBattleTransition.transitionId() + " reason=" + reason);
        }
    }

    private boolean applyTransitionAction(CoopBattleTransition.Action action, String actor,
                                          String reason, long nowMillis, String logContext) {
        if (sharedBattleTransition == null) {
            return false;
        }
        try {
            if (action==CoopBattleTransition.Action.COMMIT && sharedBattleTransition.phase().entryPending()
                    && hostedSetConflicts()) {
                abortSharedTransition("目标或参战舰队已被其他场次占用，取消本次准备");
                return false;
            }
            if (hostedTransfer!=null && hostedTransfer.child.equals(sharedBattleTransition.battleId())) {
                if (!hostedTransfer.apply(session,service::isPeerConnected,sharedBattleTransition,action,
                        cleanPlayerId(actor),reason,nowMillis)) return false;
                if (action==CoopBattleTransition.Action.COMMIT || action==CoopBattleTransition.Action.ABORT)
                    hostedTransfer=null;
            } else if (!sharedBattleTransition.apply(action, cleanPlayerId(actor), reason, nowMillis)) return false;
            if (action == CoopBattleTransition.Action.COMMIT) {
                upgradeSharedReplicaNotices();
                if (isBattleAuthority()) rememberCommittedScene(fleetCommandEngine, cleanPlayerId(session.localPlayerId()));
            }
            if (action == CoopBattleTransition.Action.RETURN_COMMIT) finishDelegatedReturn();
            sharedTransitionTimeoutReported = false;
            CoopLog.info(CoopBattleBridge.class, "Coop shared transition action=" + action
                    + " phase=" + sharedBattleTransition.phase() + " context=" + logContext
                    + " transitionId=" + sharedBattleTransition.transitionId());
            return true;
        } catch (RuntimeException ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop refused shared transition action=" + action
                    + " phase=" + sharedBattleTransition.phase() + " context=" + logContext, ex);
            return false;
        }
    }

    private void finishDelegatedReturn() {
        if (delegated == null || delegated.binding() == null) return;
        delegated.localClosed();
        if (service.role() != CoopConnectionRole.GUEST || !delegated.authority()) return;
        if (!"WIN".equals(sharedBattleTransition.outcome())
                || !delegated.binding().battleId().equals(sharedBattleTransition.battleId())
                || !Objects.equals(session.sessionId(), sharedBattleTransition.sessionId())) return;
        var sector = Global.getSector();
        if (sector == null) return;
        String battle = sharedBattleTransition.battleId();
        coop.career.CoopRecoveryOnly.remember(sector.getPersistentData(), recoveryOnlyStage(battle), battle, List.of());
        try {
            coop.career.CoopGuestRemnantBounty.returned(sector.getPersistentData(), session.remotePlayerId(),
                    session.localPlayerId(), battle);
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not confirm guest Remnant bounty return", failure);
        }
    }

    private final CoopBattleReturnJournal returnJournal = new CoopBattleReturnJournal();

    public void replayConfirmedReturn(String player) {
        if (delegated != null) delegated.replayConfirmedReturn(player);
        if (service.role() != CoopConnectionRole.HOST || !isSessionActive() || readyFleetCommandPeer(player) == null)
            return;
        returnJournal.forPlayer(session.sessionId(), player, entry ->
                sendReturnReceipt(player, entry, CoopMessages.BattleTransitionAction.RETURN_BEGIN, entry.outcome()));
    }

    private void sendReturnReceipt(String peer, CoopBattleReturnJournal.Entry entry,
                                   CoopMessages.BattleTransitionAction action, String reason) {
        service.sendToPeerIfConnected(peer, entry.message(service.nextSeq(), clock.getAsLong(), action, reason));
    }

    private boolean completeSealedReturn(String sender, CoopMessages.BattleTransitionData data) {
        if (service.role() != CoopConnectionRole.HOST || data.action() != CoopMessages.BattleTransitionAction.RETURN_READY
                || readyFleetCommandPeer(sender) == null) return false;
        var entry = returnJournal.match(session.sessionId(), sender, data);
        if (entry == null) return false;
        if (entry.closed()) {
            sendReturnReceipt(sender, entry, CoopMessages.BattleTransitionAction.RETURN_COMMIT,
                    "authenticated completed return replay");
            return true;
        }
        // A withdrawn participant's receipt must not reopen the live barrier.
        return sharedBattleTransition != null && entry.transition().equals(sharedBattleTransition.transitionId())
                && !sharedBattleTransition.isParticipant(sender);
    }

    private void sendTransitionAction(CoopMessages.BattleTransitionAction action, String reason) {
        if(sharedBattleTransition==null)return;
        boolean activeSession=isSessionActive()&&sharedBattleTransition.sessionId().equals(session.sessionId());
        var proof=committedScene;
        boolean retainedAuthority=proof!=null&&isCommittedAuthorityScene(proof.engine());
        if(!activeSession&&!retainedAuthority)return;
        // Seal locally even if the final participant just disconnected. Transport delivery
        // is retried after authentication; losing this record strands RETURN_READY forever.
        if (isBattleAuthority() && service.role() == CoopConnectionRole.HOST) {
            if (action == CoopMessages.BattleTransitionAction.RETURN_BEGIN && ("WIN".equals(reason) || "LOSS".equals(reason)))
                returnJournal.begin(sharedBattleTransition, reason, new CoopBattleReturnJournal.Encounter(
                        sharedTransitionEnemySummary, sharedTransitionLocationName, joinIds(sharedTransitionNpcFleetIds)));
            if (action == CoopMessages.BattleTransitionAction.RETURN_COMMIT)
                returnJournal.closeRound(sharedBattleTransition.battleId());
        }
        if(!activeSession||!service.isConnected())return;
        returnRetry.sent(sharedBattleTransition.transitionId(),action,clock.getAsLong());
        CoopMessages.Message message = CoopMessages.battleTransition(session.sessionId(), service.nextSeq(),
                clock.getAsLong(), sharedBattleTransition.transitionId(), sharedBattleTransition.battleId(),
                action, reason, sharedTransitionEnemySummary, sharedTransitionLocationName,
                joinIds(sharedTransitionNpcFleetIds));
        if(isBattleAuthority()&&!sharedEncounterInitiator.isBlank()){
            try {
                var payload=new org.json.JSONObject(message.payloadJson()).put("encounterInitiator",sharedEncounterInitiator).put("encounterInitiatorName",sharedEncounterInitiatorName);
                message=new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),payload.toString(),message.senderId());
            } catch (org.json.JSONException e) {
                CoopLog.info(CoopBattleBridge.class,"Coop encounter display metadata unavailable: "+e.getMessage());
            }
        }
        if(action==CoopMessages.BattleTransitionAction.COMMIT && guestForce!=null && delegated!=null
                && delegated.authority() && delegated.inheritedScene() && service.role()==CoopConnectionRole.GUEST)
            message=guestForce.attach(message,delegated.parentBattle(),delegated.binding().target(),
                    session.localPlayerId(),session.peerSessionId());
        boolean terminal=action==CoopMessages.BattleTransitionAction.RETURN_BEGIN
                ||action==CoopMessages.BattleTransitionAction.RETURN_COMMIT;
        if (terminal && isBattleAuthority() && delegated!=null && delegated.authority()) {
            var fields=new LinkedHashMap<>(coop.net.CoopJson.parseObject(message.payloadJson()));
            fields.put("pilotMember",sharedBattleTransition.battleId().equals(pilotRound)?pilotMember:"");
            message=new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),
                    coop.compat.CoopNexCommandLedger.json(fields),message.senderId());
        }
        if(service.role()==CoopConnectionRole.HOST && terminal){
            var recipients=sharedBattleTransition.committedParticipantPlayerIds();
            if(service.peerCapacity()<=1&&session.peerRegistry().snapshot().size()<=1
                    &&recipients.size()==1&&recipients.contains(session.remotePlayerId())
                    &&readyFleetCommandPeer(session.remotePlayerId())!=null)service.send(message);
            else for(String id:recipients)
                if(readyFleetCommandPeer(id)!=null)service.sendToPeerIfConnected(id,message);
        } else if(service.role()==CoopConnectionRole.HOST && session.peerRegistry().snapshot().size()>1) {
            for(String id:sharedBattleTransition.participantPlayerIds())service.sendToPeerIfConnected(id,message);
        } else service.send(message);
        CoopLog.info(CoopBattleBridge.class, "Coop BATTLE_TRANSITION sent action=" + action
                + " phase=" + sharedBattleTransition.phase() + " transitionId="
                + sharedBattleTransition.transitionId() + " battleId=" + sharedBattleTransition.battleId());
    }

    private boolean sharedTransitionActive() {
        if (sharedBattleTransition == null) {
            return false;
        }
        CoopBattleTransition.Phase phase = sharedBattleTransition.phase();
        return !phase.terminal();
    }

    private static String normalizeContext(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private String messageSessionId() {
        return session.sessionId();
    }

    private long nowMillisSafe() {
        try {
            return Math.max(0L, clock.getAsLong());
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    private boolean sharedReplicaBattleNotice(CoopMessages.Message message){
        if(!isSessionActive()||!session.sessionId().equals(message.sessionId()))return false;
        var p=CoopMessages.payload(message);String owner=p.requiredString("playerId");
        if(!owner.equals(message.senderId())||readyFleetCommandPeer(owner)==null)return false;
        if(delegated!=null&&delegated.replicaBattleNotice(message))return true;
        if(sharedBattleTransition==null||!sharedBattleTransition.sessionId().equals(message.sessionId())
                ||owner.equals(sharedBattleTransition.authorityPlayerId()))return false;
        var phase=sharedBattleTransition.phase();
        if(phase==CoopBattleTransition.Phase.OFFERED||phase==CoopBattleTransition.Phase.ACCEPTED
                ||phase==CoopBattleTransition.Phase.ABORTED||phase==CoopBattleTransition.Phase.CLOSED)return false;
        if(!sharedBattleTransition.acceptedParticipantPlayerIds().contains(owner)
                &&!sharedBattleTransition.committedParticipantPlayerIds().contains(owner))return false;
        String location=normalizeContext(p.requiredString("locationName"));
        return !location.isBlank()&&location.equals(normalizeContext(sharedTransitionLocationName))
                &&splitIds(p.requiredString("npcFleetIds")).stream().anyMatch(sharedTransitionNpcFleetIds::contains);
    }
    private boolean committedReplicaNotice(RemoteBattleState state){
        if(state==null||!state.active()||state.notice()==null||sharedBattleTransition==null
                ||sharedBattleTransition.phase()!=CoopBattleTransition.Phase.ACTIVE)return false;
        var notice=state.notice();var peer=readyFleetCommandPeer(state.owner());
        return peer!=null&&notice.session().equals(sharedBattleTransition.sessionId())
                &&notice.lease().equals(peer.peerSessionId())
                &&!state.owner().equals(sharedBattleTransition.authorityPlayerId())
                &&sharedBattleTransition.committedParticipantPlayerIds().contains(state.owner())
                &&!normalizeContext(notice.location()).isBlank()
                &&normalizeContext(notice.location()).equals(normalizeContext(sharedTransitionLocationName))
                &&state.fleets().stream().anyMatch(sharedTransitionNpcFleetIds::contains);
    }
    /** A native BEGIN may precede the consent/COMMIT that joins this exact encounter. */
    private void upgradeSharedReplicaNotices(){
        if(committedReplicaNotice(remoteState()))remoteBattleSuppressEndBanner=true;
        remoteBattles.replaceAll((owner,state)->committedReplicaNotice(state)
                ?new RemoteBattleState(state.active(),state.id(),state.owner(),state.fleets(),state.status(),
                    state.signal(),state.digest(),true,state.notice()):state);
    }
    private void handleBattleBegin(CoopMessages.Message message,boolean replicaNotice) {
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String battleId = payload.requiredString("battleId");
        String enemy = payload.requiredString("enemySummary");
        String location = payload.requiredString("locationName");
        String ownerPlayerId = cleanPlayerId(payload.requiredString("playerId"));
        if (!acceptsInboundBattleIdentity(message, battleId, ownerPlayerId, "BATTLE_BEGIN")) {
            return;
        }
        if (isClosedRemoteBattle(message.sessionId(), battleId, ownerPlayerId)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored replayed BATTLE_BEGIN for closed battleId="
                    + battleId + " owner=" + ownerPlayerId);
            return;
        }
        if (service.role()==CoopConnectionRole.HOST && !replicaNotice) {
            String permit=payload.optionalString("soloRewardPermit","");
            if(soloReturns.reserved(battleId,permit)) {
                var peer=readyFleetCommandPeer(ownerPlayerId);
                var opponents=splitIds(payload.requiredString("npcFleetIds"));
                if(peer==null || opponents.size()!=1 || !ownerPlayerId.equals(message.senderId()) || rewards==null)return;
                String target=opponents.iterator().next();
                var scope=new CoopGuestForce.Scope(message.sessionId(),battleId,ownerPlayerId,peer.peerSessionId(),target,permit);
                if(!soloReturns.begin(scope,rewards.verifiedBattlePermit(permit,"",target,ownerPlayerId,Set.of(ownerPlayerId),true),
                        clock.getAsLong(),CoopPursuitOrders.data()))return;
            }
        }
        if (remoteBattleActive && battleId.equals(remoteBattleId)) {
            if (ownerPlayerId.equals(remoteBattleOwnerId)) {
                // A repeated begin must not erase the latest STATUS or duplicate the start banner.
                CoopLog.debug(CoopBattleBridge.class, "Coop ignored duplicate BATTLE_BEGIN battleId="
                        + battleId + " owner=" + ownerPlayerId);
            } else {
                CoopLog.warn(CoopBattleBridge.class, "Coop ignored BATTLE_BEGIN reusing active battleId="
                        + battleId + " with a different owner=" + ownerPlayerId);
            }
            return;
        }
        if (remoteBattleActive) {
            // This client only tracks one remote battle at a time. If a fresh BEGIN supersedes the
            // previous one (e.g. its END was lost during a transition), retire the old identity and
            // release its fleet-side bookkeeping before replacing it. Otherwise a late STATUS for
            // the old battle could reopen it after this newer battle ends.
            String supersededId = remoteBattleId;
            String supersededOwner = remoteBattleOwnerId;
            rememberClosedRemoteBattle(message.sessionId(), supersededId, supersededOwner);
            List<String> supersededFleets = List.copyOf(remoteBattleNpcFleetIds);
            notifyBattleConcluded(supersededFleets, false);
            CoopLog.warn(CoopBattleBridge.class, "Coop BATTLE_BEGIN superseded unfinished remote battleId="
                    + supersededId + " owner=" + supersededOwner + " with battleId=" + battleId);
            lastCombatEndedAtMillis = clock.getAsLong();
        }
        remoteBattleActive = true;
        videoSession.resetRemoteSequence();
        synchronized (this) {
            pendingFleetCommand = null;
            pendingFleetCommandAcknowledged = false;
            lastFleetCommandResult = null;
            fleetCommandClientRevision = 0L;
        }
        videoSession.presentRemoteBattle(battleId);
        remoteBattleSignalAtMillis = clock.getAsLong();
        remoteBattleId = battleId;
        remoteBattleOwnerId = ownerPlayerId;
        var noticePeer=readyFleetCommandPeer(ownerPlayerId);
        remoteBattleNotice=noticePeer==null?null:new RemoteBattleNotice(message.sessionId(),noticePeer.peerSessionId(),location);
        if (service.role() == CoopConnectionRole.HOST && noticePeer != null && !replicaNotice)
            pauseCoordinator.noteGuestBattleStarted(ownerPlayerId);
        remoteBattleSuppressEndBanner=replicaNotice;
        remoteBattleNpcFleetIds.clear();
        remoteBattleNpcFleetIds.addAll(
                splitIds(payload.requiredString("npcFleetIds")));
        if (rewards != null && service.role() == CoopConnectionRole.HOST && !replicaNotice
                && (delegated == null || delegated.encounterFor(battleId).isEmpty())
                && (sharedBattleTransition == null || !battleId.equals(sharedBattleTransition.battleId()))) {
            var opponents = Set.copyOf(remoteBattleNpcFleetIds);
            if (payload.raw().containsKey("soloRewardPermit") && noticePeer != null && message.senderId().equals(ownerPlayerId)) {
                String permit = payload.requiredString("soloRewardPermit");
                if (permit.length()<=80 && opponents.size()==1) {
                    String target=opponents.iterator().next();
                    var origin=new CoopGuestForce.Scope(message.sessionId(),battleId,ownerPlayerId,noticePeer.peerSessionId(),target,permit);
                    if (!soloReturns.reserved(battleId,permit))
                        soloReturns.begin(origin,rewards.verifiedBattlePermit(permit,"",target,ownerPlayerId,Set.of(ownerPlayerId),true),
                                remoteBattleSignalAtMillis,CoopPursuitOrders.data());
                }
                if (permit.length() <= 80) rewards.startedSoloStockRound(permit,ownerPlayerId,battleId,opponents,
                        this::eligibleSoloStockWing,remoteBattleSignalAtMillis);
            } else rewards.startedSoloStockRound(ownerPlayerId,battleId,opponents,remoteBattleSignalAtMillis);
        }
        // The pre-engage offer may list only a station; native combat also pulls in defenders.
        // Learn those exact opponents only from this battle's authenticated authority, so a
        // subsequent pursuit can inherit consent even after the station itself is destroyed.
        if(sharedBattleTransition!=null && battleId.equals(sharedBattleTransition.battleId())
                && ownerPlayerId.equals(sharedBattleTransition.authorityPlayerId())
                && message.senderId().equals(ownerPlayerId))sharedTransitionNpcFleetIds.addAll(remoteBattleNpcFleetIds);
        if(delegated!=null && message.senderId().equals(ownerPlayerId))delegated.rememberEncounterTargets(ownerPlayerId,battleId,remoteBattleNpcFleetIds);
        remoteStatus = null;
        remoteStatusDigest = "";
        queueBanner(battleBeginBanner(playerName(ownerPlayerId), enemy, location));
        CoopLog.info(CoopBattleBridge.class, "Coop BATTLE_BEGIN received battleId=" + battleId
                + " owner=" + ownerPlayerId + " enemy=" + enemy + " location=" + location
                + "; remote battle notice only (local combat has not been entered by this message)");
    }

    private final CoopCasualtyNotices.Feed hostNotices=new CoopCasualtyNotices.Feed();
    private void handleBattleStatus(CoopMessages.Message message) {
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String battleId = payload.requiredString("battleId");
        String senderId = cleanPlayerId(message.senderId());
        String statusOwner = !senderId.isEmpty() ? senderId
                : (battleId.equals(remoteBattleId) ? remoteBattleOwnerId : session.remotePlayerId());
        if (statusOwner == null || statusOwner.isBlank()) {
            if (CoopBattleIdentity.isNamespacedId(battleId)) {
                try {
                    statusOwner = CoopBattleIdentity.parseId(battleId).playerId();
                } catch (IllegalArgumentException ex) {
                    statusOwner = "";
                }
            } else {
                statusOwner = "";
            }
        }
        if (!acceptsInboundBattleIdentity(message, battleId, statusOwner, "BATTLE_STATUS")) {
            return;
        }
        if (isClosedRemoteBattle(message.sessionId(), battleId, statusOwner)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored late BATTLE_STATUS for closed battleId="
                    + battleId + " owner=" + statusOwner);
            return;
        }
        // Once a BATTLE_BEGIN establishes the active remote battle, only snapshots for that exact
        // battle may update its survivor summary. CoopBattleStatus.isNewer intentionally treats a
        // different ID as newer for a standalone/latest-wins observer, but this stateful bridge must
        // not let a stale/foreign stream contaminate the active battle's status or end banner.
        if (remoteBattleActive && (!battleId.equals(remoteBattleId)
                || !statusOwner.equals(remoteBattleOwnerId))) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored BATTLE_STATUS for battleId=" + battleId
                    + " owner=" + statusOwner + " while remote battleId=" + remoteBattleId
                    + " owner=" + remoteBattleOwnerId + " is active");
            return;
        }
        long statusSeq = payload.requiredLong("statusSeq");
        if (!CoopBattleStatus.isNewer(battleId, statusSeq, remoteStatus)) {
            return;
        }
        CoopBattleStatus incomingStatus = CoopBattleStatus.decode(battleId, statusSeq,
                payload.requiredLong("elapsedMillis"),
                payload.requiredString("ships"));
        if (CoopBattleIdentity.isNamespacedId(battleId)
                && !statusEntitiesBelongToPlayer(incomingStatus, statusOwner)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected BATTLE_STATUS whose ship entity identity "
                    + "does not match its owner=" + statusOwner + " battleId=" + battleId);
            return;
        }
        remoteBattleSignalAtMillis = clock.getAsLong();
        remoteStatus = incomingStatus;
        if (service.role()==CoopConnectionRole.GUEST && localBattleActive && localBattleSharesTransition
                && sharedCombatPauseReady() && isBattleReplica() && (delegated==null || delegated.binding()==null)
                && battleId.equals(sharedBattleTransition.battleId())
                && statusOwner.equals(sharedBattleTransition.authorityPlayerId())) {
            for(var notice:hostNotices.receive(incomingStatus)) {
                queueBanner(CoopCasualtyNotices.forHud(notice));
                CoopLog.info(getClass(),"Coop host casualty received battle="+battleId+" notice="+notice);
            }
        }
        if (rewards != null && service.role() == CoopConnectionRole.HOST)
            rewards.signalSoloStockRound(statusOwner, battleId, "", remoteBattleSignalAtMillis);
        if(service.role()==CoopConnectionRole.HOST)soloReturns.signal(statusOwner,battleId,remoteBattleSignalAtMillis);
        if (!remoteBattleActive) {
            // Defensive: status without a begin (should be impossible over TCP) still counts as a
            // battle in progress, so the shared combat pause is asserted.
            remoteBattleActive = true;
            remoteBattleSuppressEndBanner=false;remoteBattleNotice=null;
            remoteBattleId = battleId;
            remoteBattleOwnerId = statusOwner;
        }
        logStatusIfChanged(remoteStatus);
    }

    /**
     * A namespaced battle status must carry entity IDs from the same reporting player. The owner
     * namespace is not {@code ShipAPI.getOwner()} (which only describes tactical side); it prevents
     * one client's local ship id from colliding with or impersonating another client's entity.
     */
    static boolean statusEntitiesBelongToPlayer(CoopBattleStatus status, String playerId) {
        if (status == null || playerId == null || playerId.isBlank()) {
            return false;
        }
        for (CoopBattleStatus.ShipRecord ship : status.ships()) {
            if (!CoopBattleEntityId.belongsToPlayer(ship.shipId(), playerId)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The stream is kept for the Phase 22 tactical-map observer but has no UI any more, so it lands as
     * a change-detected debug line. Never per snapshot: 2.5 Hz of unchanged lines is noise.
     */
    private void logStatusIfChanged(CoopBattleStatus status) {
        String digest = statusDigest(status);
        if (digest.equals(remoteStatusDigest)) {
            return;
        }
        remoteStatusDigest = digest;
        CoopLog.debug(CoopBattleBridge.class, "Coop BATTLE_STATUS " + digest);
    }

    /** Package-private + pure: the one-line summary of a snapshot ("partner 3/4 alive, enemy 1/5"). */
    static String statusDigest(CoopBattleStatus status) {
        if (status == null) {
            return "";
        }
        return "battleId=" + status.battleId()
                + " partner " + aliveCount(status.ownShips()) + "/" + status.ownShips().size()
                + " enemy " + aliveCount(status.enemyShips()) + "/" + status.enemyShips().size();
    }

    private static int aliveCount(List<CoopBattleStatus.ShipRecord> ships) {
        int alive = 0;
        for (CoopBattleStatus.ShipRecord ship : ships) {
            if (ship.state() == CoopBattleStatus.ShipState.ALIVE) {
                alive++;
            }
        }
        return alive;
    }

    private void handleBattleEnd(CoopMessages.Message message) {
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String battleId = payload.requiredString("battleId");
        String ownerPlayerId = payload.requiredString("playerId");
        String outcome = payload.requiredString("outcome");
        if (!acceptsInboundBattleIdentity(message, battleId, ownerPlayerId, "BATTLE_END")) {
            return;
        }
        if (isClosedRemoteBattle(message.sessionId(), battleId, ownerPlayerId)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored duplicate BATTLE_END for closed battleId="
                    + battleId + " owner=" + ownerPlayerId);
            return;
        }
        // An END without a currently active matching BEGIN is not authoritative. Accepting it used to
        // generate duplicate/misleading banners after the first END had already cleared the battle.
        if (!remoteBattleActive) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored unmatched BATTLE_END for inactive battleId="
                    + battleId + " owner=" + ownerPlayerId);
            return;
        }
        // Correlate the end edge with the active remote battle before releasing any shared state.
        // A stale/late event must never clear a newer battle's status, NPC freeze/cooldown bookkeeping,
        // or combat-pause intent.
        if (!battleId.equals(remoteBattleId) || !ownerPlayerId.equals(remoteBattleOwnerId)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ignored BATTLE_END for battleId=" + battleId
                    + " owner=" + ownerPlayerId + " while remote battleId=" + remoteBattleId
                    + " owner=" + remoteBattleOwnerId + " is active; keeping current battle state");
            return;
        }
        rememberClosedRemoteBattle(message.sessionId(), battleId, ownerPlayerId);
        if(service.role()==CoopConnectionRole.HOST && ownerPlayerId.equals(message.senderId()))
            soloReturns.end(ownerPlayerId,battleId,outcome,CoopMessages.payload(message).optionalString("soloMember",""),clock.getAsLong());
        if (rewards != null && service.role() == CoopConnectionRole.HOST)
            rewards.signalSoloStockRound(ownerPlayerId, battleId, outcome, clock.getAsLong());
        // The survivor line rides on the last status that arrived — no new message fields.
        if(!remoteBattleSuppressEndBanner)queueBanner(battleEndBanner(playerName(ownerPlayerId), outcome, survivorSummary(remoteStatus)));
        remoteBattleSuppressEndBanner=false;remoteBattleNotice=null;
        remoteBattleActive = false;
        videoSession.resetRemoteSequence();
        synchronized (this) {
            if (pendingFleetCommand != null) {
                lastFleetCommandResult = new CoopFleetCommand.Result(pendingFleetCommand.sessionId(),
                        pendingFleetCommand.battleId(), pendingFleetCommand.playerId(), pendingFleetCommand.sequence(),
                        fleetCommandClientRevision, CoopFleetCommand.Code.WRONG_BATTLE,
                        "shared battle ended before ACK arrived");
                pendingFleetCommand = null;
                pendingFleetCommandAcknowledged = false;
            }
            fleetCommandClientRevision = 0L;
        }
        videoSession.clearView();
        lastCombatEndedAtMillis = clock.getAsLong();
        remoteBattleSignalAtMillis = 0L;
        remoteStatus = null;
        remoteStatusDigest = "";
        remoteBattleId = "";
        remoteBattleOwnerId = "";
        // Phase 15 fold-in: restart those fleets' engage cooldowns (host) / freeze their mirrors
        // (guest) at battle END, not at BATTLE_RESULT time. The result waits for the partner's
        // encounter dialog to close, and a just-beaten fleet must not re-fire ENGAGE_GUEST into that
        // gap while reconciliation is still in flight.
        List<String> concluded = List.copyOf(remoteBattleNpcFleetIds);
        remoteBattleNpcFleetIds.clear();
        notifyBattleConcluded(concluded, false);
        CoopLog.info(CoopBattleBridge.class, "Coop BATTLE_END received battleId=" + battleId
                + " outcome=" + outcome + " npcFleetIds=" + joinIds(concluded));
    }

    private boolean isClosedRemoteBattle(String sessionId, String battleId, String ownerPlayerId) {
        prepareClosedRemoteBattleLedger(sessionId);
        return closedRemoteBattles.containsKey(remoteBattleLedgerKey(sessionId, battleId, ownerPlayerId));
    }

    private void rememberClosedRemoteBattle(String sessionId, String battleId, String ownerPlayerId) {
        if (battleId == null || battleId.isBlank() || ownerPlayerId == null || ownerPlayerId.isBlank()) {
            return;
        }
        prepareClosedRemoteBattleLedger(sessionId);
        closedRemoteBattles.put(remoteBattleLedgerKey(sessionId, battleId, ownerPlayerId), Boolean.TRUE);
        while (closedRemoteBattles.size() > MAX_CLOSED_REMOTE_BATTLES) {
            String oldest = closedRemoteBattles.keySet().iterator().next();
            closedRemoteBattles.remove(oldest);
        }
    }

    private void prepareClosedRemoteBattleLedger(String sessionId) {
        String normalizedSessionId = cleanPlayerId(sessionId);
        if (!normalizedSessionId.equals(closedRemoteBattleLedgerSessionId)) {
            closedRemoteBattles.clear();
            closedRemoteBattleLedgerSessionId = normalizedSessionId;
        }
    }

    private static String remoteBattleLedgerKey(String sessionId, String battleId, String ownerPlayerId) {
        // Length-prefixing keeps opaque legacy IDs safe even if they contain our separator.
        String session = cleanPlayerId(sessionId);
        String battle = cleanPlayerId(battleId);
        String owner = cleanPlayerId(ownerPlayerId);
        return session.length() + ":" + session + battle.length() + ":" + battle
                + owner.length() + ":" + owner;
    }

    private void handleEngageGuest(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String coopFleetId = payload.requiredString("coopFleetId");
        String fleetName = payload.requiredString("fleetName");
        if(sharedTransitionActive()&&sharedTransitionNpcFleetIds.contains(coopFleetId)
                &&!sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)){
            CoopLog.info(CoopBattleBridge.class,"Coop legacy encounter handoff ignored while explicit invitation awaits decision target="+coopFleetId);return;
        }
        if (localBattleActive || pendingEngage != null || !engageDialogFleetId.isEmpty()) {
            CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST ignored (battle already pending/active,"
                    + " or an earlier handoff's encounter is still open) coopFleetId=" + coopFleetId);
            return;
        }
        boolean hostHandoffHold = "true".equalsIgnoreCase(payload.optionalString("hostHandoffHold", "false"));
        pendingEngage = new PendingEngage(coopFleetId,fleetName,clock.getAsLong(),hostHandoffHold,false,
                payload.optionalString("commissionWar",""),payload.optionalString("factionId",""));
        autosave.request("ENGAGE_GUEST vs " + fleetName);
        CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST queued coopFleetId=" + coopFleetId
                + " fleet=" + fleetName);
    }

    private void handleDialogBegin(CoopMessages.Message message) {
        if (service.role() != CoopConnectionRole.GUEST) {
            return;
        }
        CoopMessages.Payload payload = CoopMessages.payload(message);
        String coopFleetId = payload.requiredString("coopFleetId");
        CoopMessages.DialogKind kind = CoopMessages.DialogKind.valueOf(
                payload.requiredString("kind"));
        if (pendingDialog != null) {
            return;
        }
        pendingDialog = new PendingDialog(coopFleetId, kind, clock.getAsLong());
        CoopLog.info(CoopBattleBridge.class, "Coop DIALOG_BEGIN queued coopFleetId=" + coopFleetId
                + " kind=" + kind);
    }

    // ---- engaging side ---------------------------------------------------------------------------

    private void beginLocalBattle(CombatEngineAPI engine, CoopMessages.BattleKind kind,
                                  String enemySummary, List<String> npcFleetIds) {
        boolean admittedSolo=isBattleAuthority()&&consumeHostSoloAdmission(npcFleetIds);
        rewardService().rememberLocalRecoveryFleet();
        if(service.role()==CoopConnectionRole.GUEST && !permittedGuestSoloPermit.isEmpty()
                && npcFleetIds!=null && npcFleetIds.contains(permittedGuestSoloFleetId)
                && rewardService().ownsRewardPermit(permittedGuestSoloPermit)){
            var sector=Global.getSector();var fleet=sector==null?null:sector.getPlayerFleet();
            if(fleet!=null&&fleet.getBattle()!=null)soloRewardPermits.put(coop.compat.CoopEncounterBattleIdentity.original(fleet.getBattle()),permittedGuestSoloPermit);
        }
        boolean reusePreEngageOffer = isBattleAuthority()
                && !battleEntryState.offer().battle().isBlank()
                && sharedTransitionActive()
                && battleEntryState.offer().battle().equals(sharedBattleTransition.battleId())
                && !battleEntryState.offer().target().isBlank()
                && npcFleetIds != null && npcFleetIds.contains(battleEntryState.offer().target());
        if (isBattleAuthority() && !battleEntryState.offer().battle().isBlank()
                && !reusePreEngageOffer) {
            abortSharedTransition("started battle did not contain the fleet targeted by pre-battle OFFER");
            clearPendingPreEngage();
        }
        commitLocalBattleState(engine,kind,enemySummary,npcFleetIds,reusePreEngageOffer);
        String soloStockPermit = "";
        if (service.role() == CoopConnectionRole.GUEST && !reusePreEngageOffer) {
            var sector = Global.getSector();
            var player = sector == null ? null : sector.getPlayerFleet();
            var battle = player == null ? null : coop.compat.CoopEncounterBattleIdentity.original(player.getBattle());
            String permit = soloRewardPermits.get(battle);
            if (permit != null && npcFleetIds != null) {
                clearSoloChoice();
                if(npcFleetIds.size()==1 && session.peerSessionId()!=null && rewardService().ownsRewardPermit(permit)
                        && rewardService().permitPlayers(permit).equals(Set.of(session.localPlayerId()))) {
                    soloOrigin=new CoopGuestForce.Scope(session.sessionId(),localBattleId,session.localPlayerId(),
                            session.peerSessionId(),npcFleetIds.get(0),permit);
                    soloBattle=battle;
                }
                rewardService().bindNativeSoloStockEncounter(battle, localBattleId, permit);
                soloStockPermit = permit;
            }
        }
        publishOriginalNativeWing();
        publishLocalBattleBegin(soloStockPermit);
        captureNativeAllyBaselines();
        if(delegated!=null&&delegated.authority())delegated.rememberEncounterTargets(session.localPlayerId(),delegated.binding().battleId(),localBattleNpcFleetIds);
        notifyBattleBegun(List.copyOf(localBattleNpcFleetIds));
        continueLocalBattleInitialization(reusePreEngageOffer,admittedSolo);
    }

    private void publishOriginalNativeWing() {
        if (delegated == null || !delegated.authority() || !delegated.binding().battleId().equals(localBattleId)
                || localBattleNpcFleetIds.size() < 2
                || localBattleNpcFleetIds.size() > CoopEncounterTargetHolds.MAX_SUPPORTING + 1) return;
        var sector = Global.getSector();
        var player = sector == null ? null : sector.getPlayerFleet();
        var battle = player == null ? null : player.getBattle();
        if (battle == null || battle.getNonPlayerSide() == null) return;
        var friendly = battle.getPlayerSide();
        if (friendly == null || friendly.stream().noneMatch(fleet -> fleet == player)) return;
        String target = delegated.binding().target();
        if (!localBattleNpcFleetIds.contains(target)) return;
        for (var primary : battle.getNonPlayerSide()) {
            if (!target.equals(CoopBattleEngineReadings.mirrorCoopFleetId(primary))) continue;
            var wings = liveNativeHostileWings(battle, primary, friendly);
            var ids = new LinkedHashSet<String>();
            for (var wing : wings) {
                String id = CoopBattleEngineReadings.mirrorCoopFleetId(wing);
                if (id.isEmpty() || target.equals(id) || !localBattleNpcFleetIds.contains(id) || !ids.add(id)) return;
            }
            if (ids.size() + 1 == localBattleNpcFleetIds.size()) delegated.reportNativeWings(localBattleId, ids);
            return;
        }
    }

    private void commitLocalBattleState(CombatEngineAPI engine,CoopMessages.BattleKind kind,
                                       String enemySummary,List<String> npcFleetIds,boolean reusePreEngageOffer) {
        sessionWasActive = true;
        permittedGuestSoloFleetId="";
        localBattleActive = true;
        clearAcceptedHostEntry();
        resetCombatInputState(true);
        localBattleEndSent = false;
        sawCombatFrame = engine != null;
        var contact = hostPatrol;
        BattleAPI nativePatrolBattle = contact == null ? null : dialogBattle(contact.dialog);
        boolean nativePatrol = contact != null && contact.prepared && !contact.entered && nativePatrolBattle != null
                && coop.compat.CoopEncounterBattleIdentity.original(contact.fleet.getBattle()) == nativePatrolBattle
                && npcFleetIds != null && npcFleetIds.contains(contact.fleet.getId())
                && (!reusePreEngageOffer || battleEntryState.offer().battle().equals(contact.round));
        localBattleId = nativePatrol ? contact.round : reusePreEngageOffer ? battleEntryState.offer().battle()
                : CoopBattleIdentity.createId(session.sessionId(), session.localPlayerId(), service.nextSeq());
        if(!nativePatrol && !reusePreEngageOffer && soloDispatched && soloOrigin!=null && npcFleetIds!=null
                && npcFleetIds.equals(List.of(soloOrigin.target())) && Global.getSector()!=null
                && coop.compat.CoopEncounterBattleIdentity.original(Global.getSector().getPlayerFleet().getBattle())==soloBattle)
            localBattleId=soloChild;
        if (nativePatrol) {
            contact.battle = nativePatrolBattle;
            contact.entered = true;
        }
        clearFleetCommandTargets();
        fleetCommandChannel.reset(session.sessionId(), localBattleId);
        fleetCommandPeerLeases.clear();
        fleetCommandBindings.clear();
        fleetExecutor.resetScope();
        fleetCommandLedgerBattleId = localBattleId;
        if (reusePreEngageOffer) clearPendingPreEngage();
        localEnemySummary = enemySummary == null ? "" : enemySummary;
        localBattleLocationName = CoopBattleEngineReadings.currentLocationName();
        localBattleKind = kind == null ? CoopMessages.BattleKind.PLAYER : kind;
        localBattleSharesTransition = false;
        localBattleBeganAtMillis = clock.getAsLong();
        localStatusSeq = 0L;
        nextStatusAtMillis = 0L;
        spectatorLossRound = "";
        pendingOutcome = "";
        lastSeenShips.clear();
        killFeed.clear();
        localBattleNpcFleetIds.clear();
        if (npcFleetIds != null) {
            localBattleNpcFleetIds.addAll(npcFleetIds);
        }
    }

    private void publishLocalBattleBegin(String soloStockPermit) {
        CoopMessages.Message message = CoopMessages.battleBegin(
                session.sessionId(), service.nextSeq(), clock.getAsLong(),
                localBattleId, session.localPlayerId(), localBattleLocationName,
                localEnemySummary, joinIds(localBattleNpcFleetIds), localBattleKind, soloStockPermit);
        service.send(message);
        service.flushOutbound();
        if (isBattleAuthority()) {
            // Assert the combat pause immediately: the host pump is about to stop advancing, so the
            // frame that would otherwise compute it may never run.
            pauseCoordinator.setEitherInCombat(true);
        }
        CoopLog.info(CoopBattleBridge.class, "Coop BATTLE_BEGIN sent battleId=" + localBattleId
                + " kind=" + localBattleKind + " enemy=" + localEnemySummary
                + " npcFleetIds=" + joinIds(localBattleNpcFleetIds));
        // Phase 15: freeze the guest's mirrors of these fleets now — see BattleFleetListener for why
        // waiting until battle end loses the race against the inbound NPC_FLEET_SET backlog.
    }

    private void continueLocalBattleInitialization(boolean reusePreEngageOffer,boolean admittedSolo) {
        if (isBattleAuthority()) {
            if (reusePreEngageOffer && sharedTransitionActive()
                    && localBattleId.equals(sharedBattleTransition.battleId())) {
                sharedTransitionEnemySummary = localEnemySummary;
                sharedTransitionLocationName = localBattleLocationName;
                sharedTransitionNpcFleetIds.clear();
                sharedTransitionNpcFleetIds.addAll(localBattleNpcFleetIds);
                if (sharedBattleTransition.phase() == CoopBattleTransition.Phase.ACTIVE) {
                    // SCENE_READY can arrive through the combat-safe inbound drainer immediately
                    // before beginLocalBattle runs on this first engine frame.
                    localBattleSharesTransition = true;
                }
                CoopLog.info(CoopBattleBridge.class, "Coop local battle reused pre-battle OFFER identity="
                        + localBattleId + " phase=" + sharedBattleTransition.phase()
                        + " npcFleetIds=" + joinIds(localBattleNpcFleetIds));
                tryCommitHostSharedTransitionWhenReady("host local scene first frame ready");
            } else if (admittedSolo) {
                var sector=Global.getSector();var player=sector==null?null:sector.getPlayerFleet();
                bindHostSoloRecoveryRound(player==null?null:coop.compat.CoopEncounterBattleIdentity.original(player.getBattle()));
                clearPendingPreEngage();
            } else {
                offerSharedTransitionForLocalBattle();
            }
        } else if (isBattleReplica()) {
            tryCompleteGuestTransitionScene(nowMillisSafe());
        }
    }

    /** End presentation when the authority engine resolves the fight, before campaign UI settlement. */
    private void pruneDisconnectedBattleGuests(long now) {
        if(service.role()!=CoopConnectionRole.HOST || sharedBattleTransition==null)return;
        if (hostedTransfer!=null && !checkHostedTransfer(now)) return;
        boolean returning=sharedBattleTransition.phase().returnPending();
        if (participation!=null && participation.owns(sharedBattleTransition)) return;
        if(service.peerCapacity()<=1&&!returning)return;
        boolean changed=false;
        for(String id:sharedBattleTransition.participantPlayerIds())if(!service.isPeerConnected(id)){
            var peer=session.peerRegistry().find(id).orElse(null);
            // Active combat keeps its bounded recovery admission. After native victory,
            // offline players retain terminal rights but cannot block the host's local return.
            if(!returning&&peer!=null&&peer.status()==coop.session.CoopPeerSessionRegistry.Status.RECONNECTING)continue;
            var phase=sharedBattleTransition.phase();
            if(!localBattleActive&&(phase==CoopBattleTransition.Phase.OFFERED||phase==CoopBattleTransition.Phase.ACCEPTED)){
                abortSharedTransition("invited participant disconnected before explicit completion");clearPendingPreEngage();return;
            }
            changed|=sharedBattleTransition.withdrawParticipant(id,now);
        }
        if(!changed)return;
        var phase=sharedBattleTransition.phase();
        if(phase==CoopBattleTransition.Phase.ABORTED)hostSoloDeclinedBattleId=sharedBattleTransition.battleId();
        if(phase==CoopBattleTransition.Phase.ACCEPTED) {
            releaseAcceptedParticipants(session.localPlayerId());
        } else if(phase==CoopBattleTransition.Phase.SCENE_READY)tryCommitHostSharedTransitionWhenReady("remaining scenes ready");
        else if(phase==CoopBattleTransition.Phase.RETURN_READY && !localBattleActive) {
            commitAuthorityReturn(session.localPlayerId(),"remaining participants returned",now,"guest disconnected");
        }
    }

    private String withdrawalRound = "";
    private String spectatorLossRound = "";

    // RC8 reports playerOutBeforeEnd for the escape pod after a forced spectator exit.
    // Preserve an already sealed defeat only on its original authority scene. Real ordered
    // retreats and ships that actually left the map still use the campaign disposition.
    private boolean sealedSpectatorLoss() {
        return !spectatorLossRound.isEmpty() && spectatorLossRound.equals(localBattleId)
                && !spectatorLossRound.equals(withdrawalRound) && localBattleSharesTransition
                && sharedBattleTransition!=null && spectatorLossRound.equals(sharedBattleTransition.battleId())
                && "LOSS".equals(sharedBattleTransition.outcome());
    }

    // RC8 can briefly report the player side as the tactical winner even after
    // its last ship escaped. Only the campaign callback knows playerOutBeforeEnd.
    private boolean awaitingWithdrawal(CombatEngineAPI engine, String battle, int winner) {
        if (battle.equals(withdrawalRound)) return true;
        var fleet=engine.getFleetManager(0);
        if(fleet==null) return false;
        var retreats=fleet.getRetreatedCopy();
        var tasks=fleet.getTaskManager(false);
        boolean ordered=tasks!=null && tasks.isInFullRetreat();
        boolean departed=retreats!=null && retreats.stream().anyMatch(m -> m!=null && !m.isFighterWing());
        if (!ordered && !departed) return false;
        // Wait for the native disposition. Retreat intent itself can never
        // award a win, cancel damage or authorize a world write.
        withdrawalRound=battle;
        CoopLog.info(getClass(),"Coop withdrawal awaiting campaign round="+battle+" engineWinner="+winner
                +" fullRetreat="+ordered+" nativeRosterIncludingReserves="+(retreats==null?-1:retreats.size())
                +" deployedEscapes="+combatAuthorityCapture.deployedEscapes(engine));
        return true;
    }

    private void publishAuthorityCombatTerminal(CombatEngineAPI engine,long now) {
        if(!isBattleAuthority() || !localBattleActive || !localBattleSharesTransition
                || sharedBattleTransition==null || sharedBattleTransition.phase()!=CoopBattleTransition.Phase.ACTIVE
                ||(isSessionActive()? !sharedBattleTransition.sessionId().equals(session.sessionId())
                    : !isCommittedAuthorityScene(engine)))return;
        String battle=sharedBattleTransition.battleId();
        boolean nativeOver=engine.isCombatOver();
        int winner=nativeOver?engine.getWinningSideId():-1;
        if (nativeOver && awaitingWithdrawal(engine,battle,winner)) return;
        if(winner!=0&&winner!=1){
            if(!nativeOver&&spectatorExit.victory(engine,battle,now,combatEntityMapper::entityIdForRemoteOwner))winner=0;
            else if(isCommittedAuthorityScene(engine)
                    &&wipeExit.defeated(engine,battle,now,()->participantDeployer.hasPendingDeployment(sharedBattleTransition.participantPlayerIds())
                        ||deploymentRuntime!=null&&deploymentRuntime.hasPendingPlan(engine,battle,now))
                    &&spectatorExit.defeat(engine,battle)){
                winner=1;
                CoopLog.info(CoopBattleBridge.class,"Coop authority confirmed fleet wipe from native hull losses battle="+battle);
            }
        }
        if(winner!=0 && winner!=1)return; // An unresolved/draw winner is not permission to invent losses.
        String outcome=winner==0?"WIN":"LOSS";
        if (spectatorExit.confirmed(engine,battle,outcome,combatEntityMapper::entityIdForRemoteOwner)) {
            if (winner==1 && isCommittedAuthorityScene(engine) && !battle.equals(withdrawalRound)) {
                var fleet=engine.getFleetManager(0);
                var escaped=fleet==null?null:fleet.getRetreatedCopy();
                var tasks=fleet==null?null:fleet.getTaskManager(false);
                if (escaped!=null && escaped.stream().allMatch(m -> m!=null && m.isFighterWing())
                        && (tasks==null || !tasks.isInFullRetreat())) spectatorLossRound=battle;
            }
            CoopLog.info(CoopBattleBridge.class,"Coop authority spectator exit: no living local deployment; result="+outcome);
        }
        pendingOutcome=outcome;
        sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_BEGIN,outcome);
        applyTransitionAction(CoopBattleTransition.Action.RETURN_BEGIN,sharedBattleTransition.authorityPlayerId(),outcome,now,
                "authority engine resolved combat");
        CoopLog.info(CoopBattleBridge.class,"Coop authority terminal published winner="+winner+"; waiting for both campaign returns");
    }

    private void maybeEndLocalBattle(long nowMillis) {
        if (!localBattleActive) {
            return;
        }
        long age = nowMillis - localBattleBeganAtMillis;
        boolean inCampaign = CoopBattleEngineReadings.currentGameState() == GameState.CAMPAIGN;
        if (isStartTimedOut(sawCombatFrame, age)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop battle " + localBattleId
                    + " never reached a combat frame within " + BATTLE_START_TIMEOUT_MILLIS
                    + "ms; releasing the shared combat pause");
            endLocalBattle("NOT_STARTED");
            return;
        }
        if (isLocalBattleOver(true, sawCombatFrame, inCampaign)) {
            endLocalBattle(pendingOutcome.isEmpty() ? "UNKNOWN" : pendingOutcome);
        }
    }

    private void endLocalBattle(String outcome) {
        if(cancelledDelegatedScene!=null&&!cancelledDelegatedScene.returned&&cancelledDelegatedScene.battle.equals(localBattleId)){finishCancelledDelegatedLocal();return;}
        if(!localBattleActive)return;
        replicaVictoryScene=null;
        clearDeploymentEntry();
        var scene=committedScene;
        if (isSessionActive() && scene != null && matchesCommittedScene(scene.engine())
                && !"NOT_STARTED".equals(outcome)) {
            var members = new LinkedHashSet<>(sharedBattleTransition.committedParticipantPlayerIds());
            members.add(scene.authority());
            long now=clock.getAsLong();
            postBattleOverlap.returned(scene.session(),scene.battle(),scene.local(),members,now);
            var sector=Global.getSector();
            if (sector!=null) postBattleOverlap.advance(scene.session(),scene.local(),sector.getPlayerFleet(),CoopGuestMirrorHandle::current,now);
        }
        boolean retainedAuthority=!isSessionActive()&&scene!=null&&isCommittedAuthorityScene(scene.engine());
        boolean activeBattleSession=isSessionActive()&&(sharedBattleTransition==null
                ||sharedBattleTransition.sessionId().equals(session.sessionId()));
        boolean authorityResult=isBattleAuthority()&&(activeBattleSession||retainedAuthority);
        String battleId = localBattleId;
        List<String> npcFleetIds = List.copyOf(localBattleNpcFleetIds);
        boolean sharedScene = localBattleSharesTransition;
        var returned=new BattleReturnContext(battleId,npcFleetIds,sharedScene,activeBattleSession,retainedAuthority);
        if (authorityResult && battleId.equals(withdrawalRound)) {
            CoopLog.info(getClass(),"Coop withdrawal native disposition round="+battleId+" result="+outcome);
            withdrawalRound="";
        }
        finishAuthorityBattleReturn(outcome,authorityResult);
        retireLocalBattleScene();
        publishLocalCampaignReturn(outcome,returned);
    }

    private record BattleReturnContext(String battleId,List<String> npcFleetIds,boolean sharedScene,
                                      boolean activeBattleSession,boolean retainedAuthority) {}

    private void finishAuthorityBattleReturn(String outcome, boolean authorityResult) {
        if (!authorityResult) return;
        if (sharedBattleTransition != null && sharedBattleTransition.phase() == CoopBattleTransition.Phase.ACTIVE) {
            sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_BEGIN, outcome);
            applyTransitionAction(CoopBattleTransition.Action.RETURN_BEGIN, sharedBattleTransition.authorityPlayerId(),
                    outcome, clock.getAsLong(), "final journal return begin");
        }
        pruneDisconnectedBattleGuests(clock.getAsLong());
        if (sharedBattleTransition != null && sharedBattleTransition.phase().committedOpen())
            publishFinalParticipantResults();
        if (sharedBattleTransition != null && sharedBattleTransition.phase() == CoopBattleTransition.Phase.RETURN_READY)
            commitAuthorityReturn(sharedBattleTransition.authorityPlayerId(), "both returned to campaign",
                    clock.getAsLong(), "host completed campaign return");
    }

    /** Capture the live fleet ledgers before clearing engine bindings, including original disconnected participants. */
    private void publishFinalParticipantResults() {
        try {
            var captured = rewards != null && recoveryBattle != null
                    ? rewards.finishRecoveryRound(recoveryBattle) : participantJournal.finish();
            var players = delegated != null && delegated.authority()
                    ? sharedBattleTransition.committedParticipantPlayerIds() : Set.<String>of();
            if (service.role()==CoopConnectionRole.HOST && recoveryBattle!=null && rewards!=null
                    && recoveryRound.equals(sharedBattleTransition.battleId())) {
                var roster=rewards.freezeHostedParticipation(recoveryBattle,recoveryRound,
                        recoveryRound.equals(pilotRound) && !pilotMember.isEmpty());
                freezeMilestones(recoveryRound,roster);
                rewardParticipants.put(recoveryBattle,roster);
                for(var d:List.copyOf(encounterDialogPlayers.keySet()))
                    if(dialogBattle(d)==recoveryBattle)rememberRewardParticipants(d,roster);
            }
            var results = CoopBattleReturnJournal.withParticipants(captured, players);
            for (var result : results) publishParticipantResult(result);
            if (returnJournal.seal(sharedBattleTransition.battleId(), results))
                CoopLog.info(CoopBattleBridge.class, "Coop authority final journal sealed battleId="
                        + sharedBattleTransition.battleId() + " owners=" + results.size() + " sessionActive=" + isSessionActive());
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CoopBattleBridge.class, "Coop authority participant result unreadable; no inferred losses sent", failure);
        }
    }

    private void publishParticipantResult(CoopAllyBattleOutcome result) {
        if (isSessionActive()) {
            String ledger = "shared:" + sharedBattleTransition.battleId() + ":" + result.ownerPlayerId();
            service.send(CoopMessages.allyBattleResult(session.sessionId(), service.nextSeq(),
                    clock.getAsLong(), ledger, sharedBattleTransition.authorityPlayerId(), result));
        }
        CoopLog.info(CoopBattleBridge.class, "Coop shared authority result owner=" + result.ownerPlayerId()
                + " destroyed=" + result.destroyedMemberIds().size() + " survivors=" + result.survivors().size());
    }

    private void retireLocalBattleScene() {
        if(rewards!=null&&recoveryBattle!=null)rewards.finishRecoveryRound(recoveryBattle);
        recoveryBattle=null;recoveryRound="";
        participantJournal.clear();
        resetCombatInputState();
        localBattleActive = false;
        closeEncoder();terminalExit.clear();spectatorExit.clear();wipeExit.clear();
        // Keep remote campaign staging through pursuit and native loot; return after the encounter closes.
        if(delegatedAnchor!=null){delegatedAnchor.restore();refreshDelegatedAssets();}
        lastCombatEndedAtMillis = clock.getAsLong();
        sawCombatFrame = false;
        lastSeenShips.clear();
        localBattleNpcFleetIds.clear();
        if (isBattleAuthority()) {
            pauseCoordinator.setEitherInCombat(false);
        }
    }

    private void publishLocalCampaignReturn(String outcome,BattleReturnContext returned) {
        String battleId=returned.battleId();
        List<String> npcFleetIds=returned.npcFleetIds();
        boolean sharedScene=returned.sharedScene();
        if (!isSessionActive()||sharedScene&&!returned.activeBattleSession()) {
            if(returned.retainedAuthority())CoopLog.info(CoopBattleBridge.class,"Coop original authority scene returned locally after session ended battleId="+battleId+"; no new-session result sent");
            else CoopLog.warn(CoopBattleBridge.class, discardedResultMessage(battleId, localEnemySummary));
            localBattleSharesTransition = false;
            return;
        }
        // Host initiates the shared return only after the scene has been committed. If the guest
        // never joined, abort the attempted transition after BATTLE_END; do not pretend the battle
        // was shared or cancel the host's local result.
        if (isBattleAuthority() && sharedTransitionActive()
                && sharedBattleTransition.phase() == CoopBattleTransition.Phase.ACTIVE) {
            sendTransitionAction(CoopMessages.BattleTransitionAction.RETURN_BEGIN, outcome);
            applyTransitionAction(CoopBattleTransition.Action.RETURN_BEGIN,
                    session.localPlayerId(), outcome, clock.getAsLong(), "local return begin");
        }
        CoopMessages.Message message = CoopMessages.battleEnd(
                session.sessionId(), service.nextSeq(), clock.getAsLong(),
                battleId, session.localPlayerId(), outcome);
        if(soloOrigin!=null && soloOrigin.round().equals(battleId)) {
            soloVictory="WIN".equals(outcome)&&!soloMember.isBlank();
            soloUntil=clock.getAsLong()+60_000;
            var fields=new LinkedHashMap<>(coop.net.CoopJson.parseObject(message.payloadJson()));
            fields.put("soloMember",soloMember);
            message=new CoopMessages.Message(message.type(),message.sessionId(),message.seq(),message.sentAtMillis(),
                    coop.compat.CoopNexCommandLedger.json(fields));
        }
        service.send(message);
        service.flushOutbound();
        localBattleEndSent = true;
        CoopLog.info(CoopBattleBridge.class, "Coop BATTLE_END submitted to transport (host receipt pending) battleId=" + battleId
                + " outcome=" + outcome);
        if (isBattleAuthority() && sharedTransitionActive()
                && !sharedBattleTransition.phase().returnPending()) {
            abortSharedTransition("host battle ended before the guest scene was committed");
        }
        // Phase 15: tell the world the fight is over now (cooldowns / mirror freeze), and park the
        // campaign result until vanilla has finished applying it behind the encounter dialog.
        notifyBattleConcluded(npcFleetIds, true);
        lastFreezeRefreshMillis = clock.getAsLong();
        if (isBattleReplica() && sharedScene
                && sharedTransitionActive()
                && sharedBattleTransition.phase().committedOpen()) {
            // Independent guest simulation is not allowed to apply a second campaign result for the
            // host's logical battle. A future authority/command replication stage must merge player
            // losses into the canonical result explicitly instead of reconciling two divergent fights.
            CoopLog.warn(CoopBattleBridge.class, "Coop shared battle local result withheld from campaign"
                    + " reconciliation battleId=" + battleId + " sharedBattleId="
                    + sharedBattleTransition.battleId() + "; host result remains authoritative");
        } else {
            pendingResult = new PendingResult(battleId, outcome, npcFleetIds, clock.getAsLong());
        }
        if (isBattleReplica() && sharedTransitionActive()
                && sharedBattleTransition.phase() == CoopBattleTransition.Phase.RETURNING
                && CoopBattleEngineReadings.currentGameState() == GameState.CAMPAIGN) {
            sendReturnReady("guest local battle returned to campaign");
        }
        localBattleSharesTransition = false;
    }

    /**
     * Builds and dispatches the parked {@link CoopBattleResult} once the encounter dialog that
     * finalises the battle has closed. See the class doc for why this cannot happen at
     * {@code BATTLE_END} time.
     */
    private static void finishDefeatedExplorationFleets(SectorAPI sector, CoopBattleResult result) {
        for (String id : result.destroyedFleetIds()) {
            if (!id.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)) continue;
            var fleet = coop.campaign.CoopExplorationDefenders.resolve(sector, id);
            if (fleet == null) continue;
            try {
                coop.campaign.CoopExplorationDefenders.markDefeated(sector, id, fleet);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(CoopBattleBridge.class, "Coop defender completion memory could not be finalized id=" + id, ex);
            }
        }
    }

    private void finishSoloWin(SectorAPI sector, CoopBattleResult result, PendingResult parked) {
        if (service.role() == CoopConnectionRole.HOST) {
            coop.career.CoopGuestMilitaryBounty.confirmSoloReturns(sector, session.localPlayerId(),
                    result.battleId(), session.localPlayerId());
            return;
        }
        if (rewards == null) return;
        var involved = Set.copyOf(parked.npcFleetIds());
        rewards.finishSoloMilitaryReturn(result.battleId(), involved);
        rewards.sealSoloStockReturn(result.battleId(), involved);
    }

    private void drivePendingResult(SectorAPI sector, long nowMillis) {
        if (pendingResult == null) {
            return;
        }
        if(delegated!=null&&delegated.authority()&&sharedBattleTransition!=null
                &&sharedBattleTransition.phase()!=CoopBattleTransition.Phase.CLOSED)return;
        if (sector == null) {
            // No world to read. Never build on the timeout path here: every fleet would look missing
            // and the host would despawn a set of live fleets on the strength of a null sector.
            if (nowMillis - pendingResult.queuedAtMillis() > PENDING_ACTION_TIMEOUT_MILLIS) {
                CoopLog.warn(CoopBattleBridge.class, "Coop discarded the battle result for battleId="
                        + pendingResult.battleId() + ": no sector to read the outcome from");
                pendingResult = null;
            }
            return;
        }
        PendingResultAction action = pendingResultAction(CoopBattleEngineReadings.isDialogOpen(sector), localBattleActive,
                CoopBattleEngineReadings.currentGameState() == GameState.CAMPAIGN, pendingResult.queuedAtMillis(), nowMillis);
        switch (action) {
            case HOLD_AND_RENEW:
                // The post-battle dialog is on screen — not a stuck state, however long the player
                // browses salvage. Renew the parked clock so the timeout only measures what happens
                // after the dialog closes, and keep the freeze/cooldown alive (class doc).
                pendingResult = new PendingResult(pendingResult.battleId(), pendingResult.outcome(),
                        pendingResult.npcFleetIds(), nowMillis);
                if (nowMillis - lastFreezeRefreshMillis >= FREEZE_REFRESH_INTERVAL_MILLIS) {
                    lastFreezeRefreshMillis = nowMillis;
                    notifyBattleConcluded(pendingResult.npcFleetIds(), true);
                    if (service.role() == CoopConnectionRole.GUEST && rewards != null)
                        rewards.keepSoloStockReturn(pendingResult.battleId(), Set.copyOf(pendingResult.npcFleetIds()));
                }
                return;
            case WAIT:
                return;
            case BUILD_TIMED_OUT:
                CoopLog.warn(CoopBattleBridge.class, "Coop building the battle result for battleId="
                        + pendingResult.battleId() + " on the timeout path (no dialog open, but the"
                        + " battle flag or game state never settled); the reported rosters may be"
                        + " pre-finalisation");
                break;
            case BUILD:
                break;
        }
        PendingResult parked = pendingResult;
        pendingResult = null;
        CoopBattleResult result = buildResult(sector, parked);
        CoopLog.info(CoopBattleBridge.class, "Coop battle result ready battleId=" + result.battleId()+" outcome="+result.outcome()
                + " destroyed=" + result.destroyedFleetIds().size()
                + " survivors=" + result.survivingFleets().size()
                + (result.isEmpty() ? " (nothing changed; sent anyway so pacing restarts)" : ""));
        if (isBattleAuthority()) finishDefeatedExplorationFleets(sector, result);
        Consumer<CoopBattleResult> sink = battleResultSink;
        if (sink == null) {
            CoopLog.warn(CoopBattleBridge.class, "Coop battle result for battleId=" + result.battleId()
                    + " has nowhere to go (no result sink wired); it is discarded");
            return;
        }
        if (action == PendingResultAction.BUILD && "WIN".equals(result.outcome())) {
            finishSoloWin(sector, result, parked);
        }
        sink.accept(result);
        if (guestStationRound != null && guestStationRound.round.equals(parked.battleId())) guestStationRound = null;
        if(service.role()==CoopConnectionRole.GUEST&&action==PendingResultAction.BUILD)
            coop.career.CoopRecoveryOnly.finish(sector.getPersistentData(),recoveryOnlyStage(parked.battleId()));
    }

    private coop.career.CoopRecoveryOnly.Stage recoveryOnlyStage(String scene) {
        return new coop.career.CoopRecoveryOnly.Stage(session.sessionId(), session.remotePlayerId(),
                session.localPlayerId(), scene);
    }

    /**
     * Reads the post-battle state of every host fleet this battle involved.
     *
     * <p><b>Destroyed vs survived is read off the world, not off the fight.</b> A fleet that can no
     * longer be found, is not alive, or has no members left is destroyed; anything else is a survivor
     * reported with the roster it has right now, which is what makes a partial outcome (escape,
     * disengage, a fight broken off after two kills) reconcile correctly.
     *
     * <p><b>"Unreadable" is neither.</b> A fleet whose lookup or roster read threw is dropped from the
     * result entirely rather than reported as destroyed: the receiver despawns what this list names
     * ({@link CoopBattleResultReconciler}), so an engine hiccup on this side would delete a live
     * authoritative fleet. Same reasoning as {@link #isAlive} and the null-sector guard in
     * {@link #drivePendingResult} — every unknown resolves away from destruction.
     */
    private CoopBattleResult buildResult(SectorAPI sector, PendingResult parked) {
        List<String> destroyed = new ArrayList<>();
        List<CoopBattleResult.SurvivingFleet> survivors = new ArrayList<>();
        for (String coopFleetId : parked.npcFleetIds()) {
            if (coopFleetId == null || coopFleetId.isEmpty()) {
                continue;
            }
            var observedPatrol = diktatEncounterChannel == null ? null
                    : diktatEncounterChannel.observedDiktatFleet(parked.battleId(), coopFleetId);
            if (observedPatrol != null) {
                survivors.add(observedPatrol);
                continue;
            }
            FleetLookup lookup = lookUpBattleFleet(sector, coopFleetId);
            if (lookup.unreadable()) {
                CoopLog.warn(CoopBattleBridge.class, "Coop omitted coopFleetId=" + coopFleetId
                        + " from the battle result: the world could not be read, and an unreadable"
                        + " fleet must not be reported as destroyed");
                continue;
            }
            CampaignFleetAPI fleet = lookup.fleet();
            if (fleet == null || !coopFleetId.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)&&!isAlive(fleet)) {
                destroyed.add(coopFleetId);
                continue;
            }
            List<CoopFleetSnapshot.Member> members = safeMembers(fleet);
            if (members == null) {
                CoopLog.warn(CoopBattleBridge.class, "Coop omitted coopFleetId=" + coopFleetId
                        + " from the battle result: its roster could not be read in full off a fleet"
                        + " that is still alive (the read threw, came back empty, or came back"
                        + " short of the ships the engine lists)");
                continue;
            }
            if (members.isEmpty()) {
                destroyed.add(coopFleetId);
            } else {
                var exact = service.role() == CoopConnectionRole.HOST && holdsDiktatHandoverTarget(coopFleetId)
                        && sector.getEntityById(coopFleetId) == fleet ? members : originalNpcMembers(coopFleetId, fleet, members);
                survivors.add(new CoopBattleResult.SurvivingFleet(coopFleetId,
                        exact.isEmpty() ? members : exact, !exact.isEmpty()));
            }
        }
        return new CoopBattleResult(parked.battleId(), session.localPlayerId(), parked.outcome(),
                localFleetSize(sector), destroyed, survivors);
    }

    /**
     * Fires on every battle, including one whose opponents resolved to no coop fleet ids at all (an
     * untagged fleet, a context with no other fleet). The listener does role-independent per-battle
     * work — the pre-battle roster capture the ship-loss stats diff against — that an empty list must
     * not skip; its per-id loops are already no-ops on one.
     */
    private void notifyBattleBegun(List<String> coopFleetIds) {
        BattleFleetListener sink = battleFleetSink;
        if (sink == null) {
            return;
        }
        try {
            sink.onLocalBattleBegun(coopFleetIds == null ? List.of() : coopFleetIds);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop battle-begun notification failed", ex);
        }
    }

    /** See {@link #notifyBattleBegun}: an empty id list is a battle too, and the sink knows it. */
    private void notifyBattleConcluded(List<String> coopFleetIds, boolean localBattle) {
        BattleFleetListener sink = battleFleetSink;
        if (sink == null) {
            return;
        }
        try {
            sink.onBattleConcluded(coopFleetIds == null ? List.of() : coopFleetIds, localBattle);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop battle-concluded notification failed", ex);
        }
    }

    /**
     * Campaign-event enrichment (never the trigger): records the outcome so the {@code BATTLE_END} the
     * next campaign frame sends carries something better than {@code UNKNOWN}.
     */
    public void onBattleOccurred(boolean playerWon) {
        if(cancelledDelegatedScene!=null&&!cancelledDelegatedScene.returned)return;
        if (localBattleActive && !sealedSpectatorLoss() && !"DISENGAGED".equals(pendingOutcome)) {
            pendingOutcome = playerWon ? "WIN" : "LOSS";
        }
    }

    /** Same, from {@code reportPlayerEngagement}: the engagement ran to a result. */
    public void onPlayerEngagement(String outcome) {
        if(cancelledDelegatedScene!=null&&!cancelledDelegatedScene.returned)return;
        if (localBattleActive && outcome != null && !outcome.isEmpty()) {
            if (sealedSpectatorLoss()) {
                if (!"LOSS".equals(outcome))
                    CoopLog.info(getClass(),"Coop preserving sealed spectator LOSS round="+localBattleId+" callback="+outcome);
                pendingOutcome="LOSS";
            } else pendingOutcome=outcome;
            rewardAssetSync.run();
        }
    }

    private void sendStatus(CombatEngineAPI engine) {
        List<CoopBattleStatus.ShipRecord> ships = new ArrayList<>();
        Map<String,CoopCasualtyNotices.Status> facts=Map.of();
        if(!isBattleReplica() || !localBattleSharesTransition){
            try{facts=CoopCasualtyNotices.sample(engine);}
            catch(RuntimeException | LinkageError unreadable){CoopLog.warn(getClass(),"Coop casualty display pending",unreadable);}
        }
        boolean truncated = false;
        for (ShipAPI ship : engine.getShips()) {
            if (ship == null || ship.isFighter() || ship.isDrone() || ship.isShuttlePod()) {
                continue;
            }
            if (ships.size() >= MAX_STATUS_SHIPS) {
                truncated = true;
                break;
            }
            boolean enemy = ship.getOwner() != 0;
            String name = CoopBattleEngineReadings.shipDisplayName(ship);
            // Starsector's ship id is only local to this combat engine. Namespace it by the
            // reporting player's persistent identity so snapshots from different players cannot
            // collide when battle observation is expanded to multiple simultaneous battles.
            String id = new CoopBattleEntityId(session.localPlayerId(), CoopBattleEngineReadings.safeShipId(ship)).wireKey();
            var fact=facts.get((enemy?"1/":"0/")+ship.getFleetMemberId());
            var transform = CoopBattleEngineReadings.safeCombatTransform(ship);
            ships.add(new CoopBattleStatus.ShipRecord(
                    id,
                    CoopBattleEngineReadings.hullIdOf(ship),
                    name,
                    enemy,
                    CoopBattleEngineReadings.safeHullLevel(ship),
                    CoopBattleEngineReadings.safeFluxLevel(ship),
                    fact==null?CoopBattleEngineReadings.stateOf(ship):fact.state(),
                    transform.available(), transform.x(), transform.y(),
                    transform.velocityX(), transform.velocityY(), transform.facing(),
                    transform.angularVelocity()));
        }
        if (truncated) {
            CoopLog.warn(CoopBattleBridge.class, "Coop BATTLE_STATUS truncated at "
                    + MAX_STATUS_SHIPS + " ships");
        }
        for(var fact:facts.values())if(lastSeenShips.putIfAbsent(fact.key(),fact.state().name())==null){
            killFeed.add(fact.display());
            CoopLog.info(getClass(),"Coop native casualty round="+localBattleId+" member="+fact.key()+" state="+fact.state());
            if (rewards != null && recoveryBattle != null) {
                if (fact.side() == 1) rewards.noteEnemyLoss(recoveryBattle, localBattleId, fact.id());
                if (fact.side() == 0) rewards.noteFriendlyLoss(recoveryBattle, localBattleId, fact.id());
            }
            if(delegated!=null && delegated.authority() && delegated.binding().battleId().equals(localBattleId))
                delegated.reportCasualty(fact);
        }

        CoopBattleStatus status = new CoopBattleStatus(localBattleId, ++localStatusSeq,
                CoopBattleEngineReadings.elapsedMillis(engine), ships, tailOfKillFeed());
        service.send(CoopMessages.battleStatus(session.sessionId(), service.nextSeq(), clock.getAsLong(),
                status.battleId(), status.statusSeq(), status.elapsedMillis(), status.encodeBody()));
        // The pump is frozen for the whole battle, so nothing else will push these bytes out.
        service.flushOutbound();
    }

    private List<String> tailOfKillFeed() {
        int from = Math.max(0, killFeed.size() - KILL_FEED_DEPTH);
        return new ArrayList<>(killFeed.subList(from, killFeed.size()));
    }

    // ---- host-pushed guest actions ---------------------------------------------------------------

    /**
     * The host-pushed handoff opens the <b>vanilla encounter dialog</b> against the guest's local
     * mirror, not a battle (revised 2026-08-19). Being caught by a pirate is a conversation in
     * vanilla — "the fleet moves to engage", then engage / attempt to disengage / the story-point
     * clean getaway / comm link — and the previous {@code startBattle} call skipped all of it and
     * dropped the guest onto the deployment screen with no choice, which is not the same game.
     *
     * <p>{@code showInteractionDialog(SectorEntityToken)} runs the plugin picker, which lands a plain
     * {@code CampaignFleetAPI} on {@code FleetInteractionDialogPluginImpl}
     * ({@code CoreCampaignPluginImpl}:109-111) — the same one-argument overload the customs path has
     * used in production since the Phase 14 spike. Posture staging is
     * {@link CoopEngageDialogStaging}; from there every option, every disengage roll and the pursuit
     * round are vanilla's, in vanilla's own dialog instance.
     *
     * <p><b>The engagement shield needs nothing here.</b> The pump re-asserts it the moment any
     * dialog owns the screen ({@code CoopNetPump.playerEngagementTargetOrNull} returns null), and
     * that is fine: {@code FleetInteractionDialogPluginImpl} never calls {@code canBeEngaged()} or
     * reads the {@code noCombat} fader anywhere, and its disengage/pursuit rounds are option-panel
     * swaps inside the same plugin instance ({@code ATTEMPT_TO_DISENGAGE} flips the fleet goals and
     * falls through to {@code CONTINUE_INTO_BATTLE} &rarr; {@code dialog.startBattle}) — the dialog
     * never closes and re-enters through {@code BaseLocation}'s gated initiation block. This is the
     * identical path the guest's own right-click engagement already takes in production.
     *
     * <p><b>No {@code BATTLE_BEGIN} is sent here</b>, unlike the fallback: the guest may well not
     * fight. The combat plugin's first frame sends it if a battle happens, tagged
     * {@code ENGAGE_GUEST} via {@link #engageDialogFleetId}. That also means the 15 s
     * {@link #BATTLE_START_TIMEOUT_MILLIS} watchdog cannot fire spuriously while the guest reads the
     * encounter — no local battle is open to time out. The host is held throughout by the guest's
     * screen-pause intent (an interaction dialog is a blocking screen), and if the guest fights, the
     * combat intent takes over on the same {@code BATTLE_BEGIN}.
     */
    private void drivePendingEngage(SectorAPI sector, long nowMillis) {
        if (pendingEngage == null || sector == null) {
            return;
        }
        if (CoopBattleEngineReadings.isCampaignPaused(sector) && !pendingEngage.hostHandoffHold()) {
            // Legacy/ordinary handoffs still wait for a running world. A current host watcher handoff
            // carries hostHandoffHold=true because the host has already stopped the shared clock to
            // close the autoresolve race; the guest must open the choices while paused so its screen
            // intent can take ownership of the hold instead of waiting for the host's timeout.
            pendingEngage = new PendingEngage(pendingEngage.coopFleetId(), pendingEngage.fleetName(),
                    nowMillis,false,pendingEngage.acceptedRemoteJoin(),pendingEngage.commissionWar(),pendingEngage.enemy());
            return;
        }
        long preparationTimeout=sharedPendingEngageTarget(pendingEngage.coopFleetId())
                ? CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS : PENDING_ACTION_TIMEOUT_MILLIS;
        if (nowMillis - pendingEngage.queuedAtMillis() > preparationTimeout) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ENGAGE_GUEST dropped (timed out waiting for a"
                    + " clear campaign frame) coopFleetId=" + pendingEngage.coopFleetId());
            String expiredFleetId=pendingEngage.coopFleetId();
            pendingEngage = null;
            autosave.cancel();
            cancelUnpreparedJoin(expiredFleetId, "accepted invitation could not prepare encounter before timeout");
            return;
        }
        if (localBattleActive || CoopBattleEngineReadings.isDialogOpen(sector) || CoopBattleEngineReadings.currentGameState() != GameState.CAMPAIGN) {
            return;
        }
        // The pre-battle autosave is silently skipped while a dialog is open, so it runs here (the
        // frame we already know is dialog-free) and the battle waits one more frame for it.
        if (autosave.isPending()) {
            autosave.tick(sector);
            return;
        }
        var entry = entryPreparation();
        if (entry != null && service.role() == CoopConnectionRole.GUEST
                && sharedPendingEngageTarget(pendingEngage.coopFleetId()) && !entry.receivedRoster()) {
            return;
        }
        CampaignFleetAPI mirror = service.role()==CoopConnectionRole.HOST
                ? lookUpBattleFleet(sector,pendingEngage.coopFleetId()).fleet()
                : findNpcMirror(sector, pendingEngage.coopFleetId());
        CampaignFleetAPI player = CoopBattleEngineReadings.playerFleetOrNull(sector);
        String coopFleetId = pendingEngage.coopFleetId();
        if (mirror == null && entry != null && service.role() == CoopConnectionRole.GUEST
                && sharedPendingEngageTarget(coopFleetId)) {
            for (String alternative : sharedTransitionNpcFleetIds) {
                if (!alternative.equals(coopFleetId)) {
                    mirror = findNpcMirror(sector, alternative);
                    if (mirror != null) {
                        coopFleetId = alternative;
                        break;
                    }
                }
            }
        }
        if (mirror == null || player == null) {
            return; // retry after NPC mirror rebuild; the deadline above remains authoritative
        }
        if (!commissionHandoffLive(sector,mirror,pendingEngage.commissionWar(),pendingEngage.enemy())) {
            pendingEngage = null;
            autosave.cancel();
            return;
        }
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui == null) {
            return;
        }
        String fleetName = pendingEngage.fleetName();
        boolean acceptedRemoteJoin=pendingEngage.acceptedRemoteJoin();
        pendingEngage = null;
        if(acceptedRemoteJoin&&!stageAcceptedRemoteJoin(sector,player,mirror,ui,fleetName,coopFleetId))return;
        openPendingEngageDialog(sector,player,mirror,ui,fleetName,coopFleetId,acceptedRemoteJoin);
    }

    static boolean commissionHandoffLive(SectorAPI sector,CampaignFleetAPI target,String employer,String enemy) {
        if (employer.isBlank()) return true;
        if (sector == null || target == null || target.getFaction() == null || !enemy.equals(target.getFaction().getId())
                || !employer.equals(coop.career.PersonalCommissions.localFaction(sector))) return false;
        var sponsor = sector.getFaction(employer);
        return sponsor != null && sponsor.isHostileTo(target.getFaction());
    }

    private boolean sharedPendingEngageTarget(String fleetId){
        return sharedTransitionActive()&&sharedTransitionNpcFleetIds.contains(fleetId);
    }

    private void cancelUnpreparedJoin(String fleetId, String reason) {
        if (sharedPendingEngageTarget(fleetId)) {
            abortSharedTransition(reason);
            return;
        }
        // Before OFFER the guest knows only its invite sequence. An ABORT with no transition
        // would never reach that guest and would leave its native encounter holding the clock.
        if (service.role() != CoopConnectionRole.HOST || fleetId.isBlank() || !fleetId.equals(initialInitiatorTarget)
                || requestedHostInvitePlayerId.isBlank() || !requestedHostInvitePlayerId.equals(pendingEncounterInitiator)) return;
        service.sendToPeerIfConnected(requestedHostInvitePlayerId, CoopMessages.battleInvite(
                session.sessionId(), service.nextSeq(), clock.getAsLong(), true, fleetId, requestedHostInviteSeq));
        cancelPendingSharedEngage();
        retireUnacceptedHostInvitation();
    }

    private boolean stageAcceptedRemoteJoin(SectorAPI sector,CampaignFleetAPI player,CampaignFleetAPI mirror,
                                           CampaignUIAPI ui,String fleetName,String coopFleetId){
        try {
            if(sharedJoinAnchor==null){
                sharedJoinAnchor=CoopRemoteBattleStaging.stage(sector,player,mirror,true);
                CoopLog.info(CoopBattleBridge.class,"Coop accepted remote join staged fleetId="+coopFleetId
                    +" returnAnchor="+sharedJoinAnchor.describe());
            }
        } catch(RuntimeException|LinkageError ex){
            restoreSharedJoinAnchor();
            cancelUnpreparedJoin(coopFleetId, "remote join staging unavailable");
            showEncounterUnavailable(ui, fleetName, ex.getMessage());
            CoopLog.warn(CoopBattleBridge.class,"Coop remote join staging failed",ex);return false;
        }

        return true;
    }

    private void openPendingEngageDialog(SectorAPI sector,CampaignFleetAPI player,CampaignFleetAPI mirror,
                                         CampaignUIAPI ui,String fleetName,String coopFleetId,boolean acceptedRemoteJoin){
        String invalidContext = engagementContextBlockReason(sector, player, mirror);
        if (!invalidContext.isEmpty()) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop ENGAGE_GUEST refused stale encounter context coopFleetId=" + coopFleetId
                            + " reason=" + invalidContext + "; no battle or vanilla options opened");
            autosave.cancel();
            restoreSharedJoinAnchor();
            if (acceptedRemoteJoin || sharedPendingEngageTarget(coopFleetId))
                cancelUnpreparedJoin(coopFleetId, "accepted invitation has invalid encounter context: " + invalidContext);
            showEncounterUnavailable(ui, fleetName, invalidContext);
            return;
        }

        String staged = CoopEngageDialogStaging.stage(mirror);
        CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST staging "
                + CoopEngageDialogStaging.describePreconditions(mirror, player)
                + " flags: " + staged);
        // Set before the picker runs, not after: guest interception must see this exact handoff.
        engageDialogFleetId=coopFleetId;engageDialogFleetName=fleetName;engageDialogBecameBattle=false;
        boolean shown = false;
        String failure = "showInteractionDialog returned false";
        try {
            shown = ui.showInteractionDialog(mirror);
        } catch (RuntimeException | LinkageError ex) {
            failure = "showInteractionDialog threw: " + ex;
            CoopLog.warn(CoopBattleBridge.class, "Coop ENGAGE_GUEST showInteractionDialog threw", ex);
        }
        if(shown){completePendingEngageDialog(sector,ui,fleetName,coopFleetId,acceptedRemoteJoin);return;}
        showSafeEncounterFallback(ui, player, mirror, fleetName, coopFleetId, failure);
    }

    private void completePendingEngageDialog(SectorAPI sector,CampaignUIAPI ui,String fleetName,
                                             String coopFleetId,boolean acceptedRemoteJoin){
        ensureGuestEncounterWrapped(sector);
        engageDialogFleetId = coopFleetId;
        engageDialogFleetName = fleetName;
        engageDialogBecameBattle = false;
        CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST opened the vanilla encounter dialog"
                + " vs " + fleetName + " coopFleetId=" + coopFleetId
                + "; waiting for the current battle entry state");
        if(acceptedRemoteJoin&&service.role()==CoopConnectionRole.HOST
                &&coopFleetId.equals(initialInitiatorTarget)){
            acceptedHostEntryDialog=ui.getCurrentInteractionDialog();
            acceptedHostEntryOwner=pendingEncounterInitiator;acceptedHostEntryTarget=coopFleetId;
            acceptedHostEntryDeadline=clock.getAsLong()+PENDING_ACTION_TIMEOUT_MILLIS;
            retryAcceptedHostEntry(acceptedHostEntryDialog);
        }
        if(acceptedRemoteJoin&&service.role()==CoopConnectionRole.GUEST)
            dispatchAcceptedGuestEntry(ui.getCurrentInteractionDialog());
        dispatchInheritedPursuitEntry(ui.getCurrentInteractionDialog());
    }

    /** The initiator gets one start decision, after the accepted roster has prepared its encounters. */
    private boolean awaitInitiatorStart(){
        if(!battleEntryState.initialStartRequired()||sharedBattleTransition==null||sharedBattleTransition.phase()!=CoopBattleTransition.Phase.ACCEPTED)return false;
        var entry = entryPreparation();
        if (entry != null && !entry.allGuestsReady()) return true;
        var sector=safeCurrentSector();var dialog=sector==null||sector.getCampaignUI()==null?null:sector.getCampaignUI().getCurrentInteractionDialog();
        if(dialog==null)return true;
        if(!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
                ||!sharedTransitionNpcFleetIds.contains(service.role()==CoopConnectionRole.HOST?preEngageFleetId(target):CoopBattleEngineReadings.mirrorCoopFleetId(target)))return true;
        var expected=sharedBattleTransition;
        java.util.function.Consumer<com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId> choice=option->{
            if(sharedBattleTransition!=expected||!battleEntryState.initialStartRequired()||expected.phase()!=CoopBattleTransition.Phase.ACCEPTED)return;
            if (entry != null && !entry.allGuestsReady()) return;
            String startOwner=battleEntryState.initialStartOwner();
            battleEntryState.releaseInitialStart();
            if(option==com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE){abortSharedTransition("encounter initiator cancelled before entry");return;}
            battleEntryState.renewOffer(sharedBattleTransition, clock.getAsLong());
            if(applyTransitionAction(CoopBattleTransition.Action.START,session.localPlayerId(),"encounter initiator explicitly continued",clock.getAsLong(),"initiator releases accepted participants")){
                if (service.role() == CoopConnectionRole.GUEST) approveNativeEntry(dialog);
                sendTransitionAction(CoopMessages.BattleTransitionAction.START,"encounter initiator explicitly continued");service.flushOutbound();
                battleEntryPreparation = null;
                CoopLog.info(CoopBattleBridge.class,"Coop encounter initiator released START player="+startOwner+" battle="+expected.battleId());
            }
        };
        String startOwner=battleEntryState.initialStartOwner();
        if(startOwner.equals(session.localPlayerId()))continuation().presentLocalStart(dialog,expected.battleId(),choice);
        else continuation().offerInitialStart(dialog,startOwner,choice);
        return true;
    }

    /** Only an authenticated encounter participant's combat-only dialog bypasses ordinary visiting locks. */
    /** A returned fleet dialog can survive a new connection and the end of its battle room. */
    public boolean usesBattleInteractionGate(InteractionDialogAPI dialog) {
        if (service.role() == CoopConnectionRole.GUEST && guestPursuit.hasReturn()
                && guestPursuit.matchesEncounter(dialog, dialogBattle(dialog))) return true;
        return isSharedEncounterDialog(dialog);
    }

    public boolean isSharedEncounterDialog(InteractionDialogAPI dialog){
        if(dialog==null||!isSessionActive()||!service.isConnected())return false;
        var plugin=dialog.getPlugin();
        boolean fleetDialog=plugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl
                ||plugin instanceof CoopFleetInteractionDialogWrapper w&&w.nativeDelegate() instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
        boolean stagedMarket=plugin instanceof coop.compat.CoopStationMarketDialog market&&market.continuationGate().hasDeferredEngage();
        if(!fleetDialog&&!stagedMarket)return false;
        if(!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target))return false;
        String id=service.role()==CoopConnectionRole.HOST?preEngageFleetId(target):CoopBattleEngineReadings.mirrorCoopFleetId(target);
        if(id.isBlank())return false;
        if(dialog==acceptedHostEntryDialog&&id.equals(acceptedHostEntryTarget))return true;
        if(service.role()==CoopConnectionRole.GUEST&&(id.equals(requestedGuestFleetId)||id.equals(initiatorGuestTarget)))return true;
        return sharedTransitionActive()&&(sharedBattleTransition.authorityPlayerId().equals(session.localPlayerId())||sharedBattleTransition.isParticipant(session.localPlayerId()))&&sharedTransitionNpcFleetIds.contains(id)
                &&(isBattleAuthority()||sharedBattleTransition.transitionId().equals(consentGrantedTransitionId));
    }

    private void clearAcceptedHostEntry(){
        acceptedHostEntryDialog=null;acceptedHostEntryTarget="";acceptedHostEntryOwner="";
        acceptedHostEntryDeadline=nextAcceptedHostEntryDiagnostic=0;
    }
    private void retryAcceptedHostEntry(InteractionDialogAPI dialog){
        if(dialog==null||dialog!=acceptedHostEntryDialog||localBattleActive||!isSessionActive()||!service.isConnected())return;
        if(clock.getAsLong()>acceptedHostEntryDeadline){
            service.sendToPeerIfConnected(acceptedHostEntryOwner,CoopMessages.battleInvite(session.sessionId(),
                    service.nextSeq(),clock.getAsLong(),true,acceptedHostEntryTarget,requestedHostInviteSeq));
            clearAcceptedHostEntry();initialInitiatorTarget="";pendingEncounterInitiator="";
            restoreSharedJoinAnchor();dialog.dismiss();queueBanner("联机：参战界面准备超时，请重新发起邀请。");return;
        }
        ensureGuestEncounterWrapped(safeCurrentSector());
        if(!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
                ||!acceptedHostEntryTarget.equals(preEngageFleetId(target)))return;
        battleEntryState.requireInitialStart(acceptedHostEntryOwner);
        if(continuation().startAcceptedInitial(dialog,acceptedHostEntryOwner)){
            if (dialog == battleEntryState.offer().dialog() && sharedTransitionActive()) approveNativeEntry(dialog);
            continuation().waitForInitialParticipants(dialog);
            CoopLog.info(CoopBattleBridge.class,"Coop accepted host support entry staged=true initiator="
                    +acceptedHostEntryOwner+" target="+acceptedHostEntryTarget);clearAcceptedHostEntry();
        }else if(clock.getAsLong()>=nextAcceptedHostEntryDiagnostic){
            nextAcceptedHostEntryDiagnostic=clock.getAsLong()+5000;
            CoopLog.info(CoopBattleBridge.class,"Coop accepted host support entry awaiting native menu plugin="
                    +(dialog.getPlugin()==null?"null":dialog.getPlugin().getClass().getName())+" target="+acceptedHostEntryTarget);
        }
    }

    /** A support player's Join already is consent; stage the native callback without a second menu choice. */
    boolean dispatchAcceptedGuestEntry(InteractionDialogAPI dialog){
        if(service.role()!=CoopConnectionRole.GUEST||!isSessionActive()||!service.isConnected()
                ||localBattleActive||!sharedTransitionActive()||dialog==null
                ||!(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                ||!sharedBattleTransition.transitionId().equals(consentGrantedTransitionId)
                ||!sharedBattleTransition.isParticipant(session.localPlayerId())
                ||!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)
                ||!sharedTransitionNpcFleetIds.contains(CoopBattleEngineReadings.mirrorCoopFleetId(target)))return false;
        var phase=sharedBattleTransition.phase();
        if(phase!=CoopBattleTransition.Phase.ACCEPTED&&phase!=CoopBattleTransition.Phase.STARTING)return false;
        if(sharedBattleTransition.transitionId().equals(inheritedPursuitEntry))return false;
        if(battleEntryState.approvedNativeDialog(dialog, sharedBattleTransition, nativeEntryConnection()))return false;
        var option=wrapper.acceptedFleetEntryOption();
        if(option==null)return false;
        approveNativeEntry(dialog);
        try{wrapper.optionSelected("加入已同意的战斗",option);return true;}
        catch(RuntimeException|LinkageError ex){abortSharedTransition("accepted guest native entry failed");CoopLog.warn(CoopBattleBridge.class,"Coop accepted guest entry failed",ex);return false;}
    }

    private void approveNativeEntry(InteractionDialogAPI dialog) {
        battleEntryState.approveNativeDialog(dialog, sharedBattleTransition, nativeEntryConnection());
    }

    private long nativeEntryConnection() {
        return service.role() == CoopConnectionRole.HOST
                ? service.peerConnectionGeneration(sharedEncounterInitiator)
                : service.connectionGeneration();
    }

    boolean dispatchInheritedPursuitEntry(InteractionDialogAPI dialog) {
        if(dialog==null||!(dialog.getPlugin() instanceof CoopFleetInteractionDialogWrapper wrapper)
                ||sharedBattleTransition==null||!sharedTransitionActive()||localBattleActive
                ||!sharedBattleTransition.transitionId().equals(inheritedPursuitEntry)
                ||!inheritedPursuitEntry.equals(consentGrantedTransitionId))return false;
        // Consent is inherited only from the authenticated, completed parent encounter.
        // Still use the wrapper and START barrier, never call the combat engine directly.
        inheritedPursuitEntry="";
        try{wrapper.prepareInheritedPursuit();wrapper.optionSelected("跟随本次交战继续追击",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE);return true;}
        catch(RuntimeException|LinkageError ex){abortSharedTransition("inherited pursuit native entry failed");CoopLog.warn(CoopBattleBridge.class,"Coop inherited pursuit entry failed",ex);return false;}
    }

    /**
     * Fail-closed fallback for a handoff whose vanilla encounter dialog will not open. It deliberately
     * does NOT call {@code CampaignUIAPI.startBattle()} automatically. Instead it presents an explicit
     * choice dialog: engage (which starts the battle only after the player selects it), retry the
     * normal vanilla encounter, or decline this handoff without starting combat.
     *
     * <p>The custom dialog also blocks the campaign screen and therefore carries the same shared-screen
     * pause intent while the player decides. If even the custom dialog cannot be opened, the method
     * clears the staged posture, reports the failure, and fails closed: no forced battle is started.
     */
    private void showSafeEncounterFallback(CampaignUIAPI ui, CampaignFleetAPI player, CampaignFleetAPI mirror,
                                           String fleetName, String coopFleetId, String failure) {
        CoopLog.warn(CoopBattleBridge.class, "Coop ENGAGE_GUEST could not open the vanilla encounter"
                + " dialog vs " + fleetName + " (" + failure + "); trying explicit-choice fallback;"
                + " no battle will start without a player choice");

        CoopEngageFallbackDialog fallback = new CoopEngageFallbackDialog(fleetName,
                dialog -> {
                    // This callback only runs after the user chose ENGAGE. A stale fleet can disappear
                    // or enter another battle while a fallback is visible, especially if a third-party
                    // mod disables vanilla's normal dialog pause. Never pass that stale context into the
                    // engine's battle-side lookup/start path.
                    String invalidContext = engagementContextBlockReason(safeCurrentSector(), player, mirror);
                    if (!invalidContext.isEmpty()) {
                        CoopLog.warn(CoopBattleBridge.class,
                                "Coop explicit engage refused stale encounter coopFleetId=" + coopFleetId
                                        + " reason=" + invalidContext + "; no battle started");
                        try {
                            if (dialog != null) {
                                dialog.dismiss();
                            }
                        } catch (RuntimeException | LinkageError dismissError) {
                            CoopLog.warn(CoopBattleBridge.class,
                                    "Could not close the expired encounter fallback", dismissError);
                        }
                        showEncounterUnavailable(ui, fleetName, invalidContext);
                        return;
                    }
                    // Do not send BATTLE_BEGIN here: the first actual combat frame sends it from
                    // onCombatFrame, exactly like the normal encounter path.
                    if (service.role()==CoopConnectionRole.GUEST && isSessionActive() && service.isConnected()
                            && guestNativeEngageGateState(dialog)!=CoopFleetInteractionDialogWrapper.DeferredEngageState.READY) {
                        showEncounterUnavailable(ui, fleetName, "host participation undecided");return;
                    }
                    try {
                        dialog.startBattle(new BattleCreationContext(player, FleetGoal.ATTACK,
                                mirror, FleetGoal.ATTACK));
                        CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST explicit engage selected"
                                + " vs " + fleetName + " coopFleetId=" + coopFleetId);
                    } catch (RuntimeException | LinkageError ex) {
                        CoopLog.warn(CoopBattleBridge.class,
                                "Coop ENGAGE_GUEST explicit start failed; fallback remains open", ex);
                        throw ex;
                    }
                },
                () -> retryVanillaEncounter(ui, player, mirror, fleetName, coopFleetId),
                () -> CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST fallback declined"
                        + " without starting battle coopFleetId=" + coopFleetId));

        if(service.role()==CoopConnectionRole.GUEST&&isSessionActive()&&service.isConnected()) {
            fallback.setConsentGate(d->{
                if(guestNativeEngageGateState(d)!=CoopFleetInteractionDialogWrapper.DeferredEngageState.READY)
                    onGuestFleetEngageSelected(d,"engage",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,"CoopEngageFallbackDialog");
            },this::guestNativeEngageGateState,()->{
                // Cancel via the same request identity as the ordinary native dialog.
                if(!requestedGuestFleetId.isBlank()){
                    service.send(CoopMessages.battleInvite(session.sessionId(),service.nextSeq(),clock.getAsLong(),true,requestedGuestFleetId,requestedGuestInviteSeq));
                    requestedGuestFleetId="";service.flushOutbound();
                }
            });
        }
        boolean shown = false;
        try {
            shown = ui.showInteractionDialog(fallback, mirror);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop ENGAGE_GUEST safe fallback dialog threw; no battle started", ex);
        }
        if (shown) {
            engageDialogFleetId = coopFleetId;
            engageDialogFleetName = fleetName;
            engageDialogBecameBattle = false;
            CoopLog.warn(CoopBattleBridge.class, "Coop ENGAGE_GUEST safe fallback opened for " + fleetName
                    + " coopFleetId=" + coopFleetId
                    + "; combat requires explicit player selection; retry or Escape cannot force battle");
            return;
        }

        restoreSharedJoinAnchor();
        String cleared = CoopEngageDialogStaging.clear(mirror);
        if (engageDialogFleetId.equals(coopFleetId)) {
            engageDialogFleetId = "";
            engageDialogFleetName = "";
            engageDialogBecameBattle = false;
        }
        CoopLog.warn(CoopBattleBridge.class, "Coop ENGAGE_GUEST fail-closed: both vanilla and safe"
                + " encounter dialogs failed for " + fleetName + "; no battle was started; posture cleared: "
                + cleared);
        try {
            ui.showMessageDialog("合作联机无法打开与“" + safeFleetName(fleetName)
                    + "”的交战选项。本次未开始战斗。请与该舰队拉开距离，并保存错误报告。");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop ENGAGE_GUEST could not display fail-closed warning", ex);
        }
    }

    /**
     * Fail-closed validation immediately before opening encounter options or starting a fallback battle.
     * A non-empty result means the target no longer represents a live, co-located, non-battling encounter.
     * Package-private for headless regression tests.
     */
    static String engagementContextBlockReason(SectorAPI sector, CampaignFleetAPI player,
                                               CampaignFleetAPI target) {
        return engagementContextBlockReason(sector, player, target, false);
    }

    static String engagementContextBlockReason(SectorAPI sector, CampaignFleetAPI player,
                                               CampaignFleetAPI target, boolean allowRemoteLocation) {
        if (sector == null) return "no active sector";
        if (player == null) return "player fleet is missing";
        if (target == null) return "target fleet is missing";
        try {
            if (sector.getPlayerFleet() != player) {
                return "player fleet changed since the handoff";
            }
            LocationAPI playerLocation = player.getContainingLocation();
            LocationAPI targetLocation = coop.campaign.CoopExplorationDefenders.location(sector,target);
            if (playerLocation == null || targetLocation == null) {
                return "one of the fleets has no containing location";
            }
            if (player == target) return "target fleet is the player fleet";
            if (!allowRemoteLocation && playerLocation != targetLocation) {
                return "target fleet has left the player's location";
            }
            if (player.isInHyperspaceTransition() || target.isInHyperspaceTransition()) {
                return "one of the fleets is in hyperspace transition";
            }
            if (player.getBattle() != null) {
                return "player fleet is already attached to a battle";
            }
            if (target.getBattle() != null) {
                return "target fleet is already attached to a battle";
            }
            return "";
        } catch (RuntimeException | LinkageError ex) {
            return "engine could not verify current encounter state: " + ex.getClass().getSimpleName();
        }
    }

    private static SectorAPI safeCurrentSector() {
        try {
            return Global.getSector();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static void showEncounterUnavailable(CampaignUIAPI ui, String fleetName, String reason) {
        if (ui == null) return;
        try {
            ui.showMessageDialog("与“" + safeFleetName(fleetName)
                    + "”的遭遇已失效（" + displayEncounterBlockReason(reason) + "）。本次未开始战斗。"
                    + "请返回战役界面；如果该舰队仍然存在，请重试。");
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Could not show the stale-encounter safety notice", ex);
        }
    }

    private static String safeFleetName(String name) {
        return name == null || name.isBlank() ? "该舰队" : name;
    }

    /** Converts internal encounter guard reasons to player-facing Simplified Chinese. */
    static String displayEncounterBlockReason(String reason) {
        if (reason == null || reason.isBlank()) return "未知原因";
        return switch (reason) {
            case "no active sector" -> "当前没有活动战役";
            case "player fleet is missing" -> "找不到玩家舰队";
            case "target fleet is missing" -> "找不到目标舰队";
            case "target fleet is the player fleet" -> "目标是玩家自己的舰队";
            case "remote encounter position unavailable" -> "无法确定目标舰队的位置";
            case "host participation undecided" -> "尚未收到主机参战选择，不能开始战斗";
            case "player fleet changed since the handoff" -> "交战交接期间玩家舰队已发生变化";
            case "one of the fleets has no containing location" -> "其中一支舰队不在有效地点";
            case "target fleet has left the player's location" -> "目标舰队已离开玩家所在地点";
            case "one of the fleets is in hyperspace transition" -> "其中一支舰队正在进行超空间跃迁";
            case "player fleet is already attached to a battle" -> "玩家舰队已进入另一场战斗";
            case "target fleet is already attached to a battle" -> "目标舰队已进入另一场战斗";
            default -> reason.startsWith("engine could not verify current encounter state:")
                    ? "游戏引擎无法确认当前遭遇状态（" + reason.substring(reason.lastIndexOf(':') + 1).trim() + "）"
                    : "遭遇状态已变化，请返回战役界面后重试";
        };
    }

    private void retryVanillaEncounter(CampaignUIAPI ui, CampaignFleetAPI player, CampaignFleetAPI mirror,
                                       String fleetName, String coopFleetId) {
        String invalidContext = engagementContextBlockReason(safeCurrentSector(), player, mirror);
        if (!invalidContext.isEmpty()) {
            CoopLog.warn(CoopBattleBridge.class,
                    "Coop vanilla encounter retry refused stale target coopFleetId=" + coopFleetId
                            + " reason=" + invalidContext);
            if(sharedTransitionActive() && sharedTransitionNpcFleetIds.contains(coopFleetId))
                abortSharedTransition("accepted invitation has invalid encounter context: "+invalidContext);
            showEncounterUnavailable(ui, fleetName, invalidContext);
            return;
        }
        boolean shown = false;
        try {
            shown = ui.showInteractionDialog(mirror);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop ENGAGE_GUEST retry of vanilla encounter threw", ex);
        }
        if (shown) {
            CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST vanilla encounter retry opened"
                    + " vs " + fleetName + " coopFleetId=" + coopFleetId);
            return;
        }
        // The user explicitly chose retry. If the vanilla picker still cannot open, return to the
        // safe choice dialog; never reinterpret a failed retry as consent to fight.
        showSafeEncounterFallback(ui, player, mirror, fleetName, coopFleetId,
                "normal encounter retry returned false");
    }

    /**
     * Watches the handoff encounter to its end. There are only two outcomes and neither needs a
     * message of its own: the guest fought (the combat seam already sent
     * {@code BATTLE_BEGIN}/{@code BATTLE_END} and tagged them {@code ENGAGE_GUEST}), or it did not —
     * it disengaged cleanly, was let go, or picked Leave. The second case resolves the handoff
     * silently, which is correct: the host sent an invitation, not an order, and its per-fleet 120 s
     * cooldown re-arms on its own so the same hostile can catch the guest again later.
     */
    /** MarketCMD swaps plugins inside its option call. Retain its new FID before the combat return. */
    public void onUnavailableMarketTarget(InteractionDialogAPI dialog){
        if(localBattleActive||dialog==null||!isSessionActive()||!service.isConnected())return;
        var target=dialog.getInteractionTarget();
        if(target==null||target.getMarket()==null||sharedBattleTransition==null)return;
        String id="station-market:"+target.getMarket().getId();
        if(!sharedTransitionNpcFleetIds.contains(id))return;
        abortSharedTransition("market defense disappeared before native engagement");
        clearPendingPreEngage();
    }

    public void retainNativeEncounterWrapper(InteractionDialogAPI dialog) {
        if(dialog==null||!isSessionActive()||!service.isConnected())return;
        try {
            var nativePlugin=dialog.getPlugin();
            if(!(nativePlugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl))return;
            var wrapper=coop.compat.CoopFleetInteractionCampaignPlugin.wrap(this,nativePlugin);
            wrapper.attachExisting(dialog);dialog.setPlugin(wrapper);refreshEncounterContinuation(dialog);
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopBattleBridge.class,"Coop station native encounter retention failed",ex);}
    }

    /** Verify the actual on-screen plugin; do not infer that the engine picker used our wrapper. */
    private InteractionDialogAPI defenderProbeDialog;
    private long nextReturnedMenuDiagnosticAt;private String returnedMenuDiagnostic="";
    void observeReturnedPursuit(SectorAPI sector){
        if(service.role()!=CoopConnectionRole.HOST||!isSessionActive()||!service.isConnected()||sector==null||sector.getCampaignUI()==null)return;
        var dialog=sector.getCampaignUI().getCurrentInteractionDialog();if(dialog==null||dialog.getOptionPanel()==null)return;
        var panel=dialog.getOptionPanel();
        long menuNow=clock.getAsLong();
        if(menuNow>=nextReturnedMenuDiagnosticAt&&sharedBattleTransition!=null
                &&(sharedBattleTransition.phase().returnPending()||sharedBattleTransition.phase()==CoopBattleTransition.Phase.CLOSED)
                &&(ownsSharedCampaignBattle(dialogBattle(dialog))||encounterDialogInitiators.containsKey(dialog))){
            nextReturnedMenuDiagnosticAt=menuNow+2000;
            String options=java.util.Arrays.stream(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.values()).filter(panel::hasOption).map(Enum::name).collect(java.util.stream.Collectors.joining(","));
            String signature=dialog.getPlugin().getClass().getName()+" owner="+encounterInitiator(dialog)+" options="+options;
            if(!signature.equals(returnedMenuDiagnostic)){returnedMenuDiagnostic=signature;CoopLog.info(CoopBattleBridge.class,"Coop returned menu observed "+signature);}
        }
        rememberReturnedEncounter(dialog);
        if(encounterInitiator(dialog).isBlank())return;
        if(dialog.getPlugin() instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl)retainNativeEncounterWrapper(dialog);
        refreshEncounterContinuation(dialog);
    }

    void ensureGuestEncounterWrapped(SectorAPI sector) {
        if((service.role()!=CoopConnectionRole.GUEST && service.role()!=CoopConnectionRole.HOST)||!isSessionActive()||!service.isConnected()||localBattleActive
                ||sector==null||sector.getCampaignUI()==null)return;
        InteractionDialogAPI dialog=sector.getCampaignUI().getCurrentInteractionDialog();
        if(dialog==null)return;
        var onScreen=dialog.getPlugin();
        rememberReturnedEncounter(dialog);
        // MarketCMD may replace the FID after combat, while its target station is already gone.
        // The remembered dialog is the encounter identity; rebind the new BattleAPI before
        // testing live target hostility, which is no longer meaningful on the pursuit menu.
        if(encounterDialogInitiators.containsKey(dialog)) {
            String owner=encounterDialogInitiators.get(dialog);
            BattleAPI battle=dialogBattle(dialog);
            if(battle!=null) {
                encounterInitiators.put(battle,owner);
                // The dialog may survive while native settlement replaces BattleAPI. Carry
                // both identity and the actual accepted reward membership to that new object.
                var players=rewardParticipants.get(battle);
                if(players==null)players=encounterRewardPlayers.get(dialog);
                if(players==null&&service.role()==CoopConnectionRole.HOST)players=Set.of(session.localPlayerId());
                if(players!=null&&!players.isEmpty())rememberRewardParticipants(dialog,players);
            }
            if(onScreen instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl) {
                retainNativeEncounterWrapper(dialog);
                onScreen=dialog.getPlugin();
            }
            refreshEncounterContinuation(dialog);
        }
        if(onScreen instanceof CoopFleetInteractionDialogWrapper || onScreen instanceof coop.compat.CoopStationMarketDialog)return;
        if(dialog!=defenderProbeDialog && dialog.getInteractionTarget() instanceof CampaignFleetAPI){
            defenderProbeDialog=dialog;coop.campaign.CoopExplorationDefenders.refresh(sector);
        }
        // MarketCMD.engage() constructs a straightToEngage fleet plugin and calls init immediately.
        // Retain the initialized market wrapper even with no surviving station: its explicit
        // Leave fallback is also needed after defenses vanish, without bypassing confirmations.
        if(onScreen instanceof com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl marketPlugin
                && coop.time.CoopMarketTradePolicy.isMarket(dialog.getInteractionTarget())) {
            dialog.setPlugin(new coop.compat.CoopStationMarketDialog(
                marketPlugin,this,dialog));refreshEncounterContinuation(dialog);return;
        }
        if(!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target))return;
        boolean acceptedSupport=service.role()==CoopConnectionRole.HOST&&dialog==acceptedHostEntryDialog
                &&acceptedHostEntryTarget.equals(preEngageFleetId(target));
        if(!acceptedSupport && !shouldInterceptFleetInteraction(target) && !(dialog.getPlugin()!=null
                && dialog.getPlugin().getContext() instanceof com.fs.starfarer.api.campaign.FleetEncounterContextPlugin context
                && ownsSharedCampaignBattle(context.getBattle())))return;
        try{
            var nativePlugin=dialog.getPlugin();
            if(nativePlugin instanceof CoopFleetInteractionDialogWrapper)return;
            if(!(nativePlugin instanceof com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl))return;
            var wrapper=coop.compat.CoopFleetInteractionCampaignPlugin.wrap(this,nativePlugin);
            wrapper.attachExisting(dialog);dialog.setPlugin(wrapper);
            CoopLog.info(CoopBattleBridge.class,"Coop repaired guest encounter consent wrapper fleetId="+CoopBattleEngineReadings.mirrorCoopFleetId(target)
                +" native="+nativePlugin.getClass().getName());
        }catch(RuntimeException|LinkageError ex){
            CoopLog.warn(CoopBattleBridge.class,"Coop guest encounter consent wrapper failed; cancelling unguarded encounter",ex);
            dialog.dismiss();queueBanner("联机：无法建立主机参战确认，本次遭遇已取消，请重试。");
        }
    }

    private void driveEngageDialog(SectorAPI sector) {
        if (engageDialogFleetId.isEmpty()) {
            return;
        }
        if (localBattleActive || CoopBattleEngineReadings.isDialogOpen(sector) || CoopBattleEngineReadings.currentGameState() != GameState.CAMPAIGN) {
            // Still on screen, or the battle it produced is running / about to run.
            return;
        }
        if (engageDialogBecameBattle) {
            CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST encounter resolved into a battle"
                    + " coopFleetId=" + engageDialogFleetId);
        } else {
            restoreSharedJoinAnchor();
            String declinedFleetId = engageDialogFleetId;
            String cleared = CoopEngageDialogStaging.clear(findNpcMirror(sector, engageDialogFleetId));
            if (service.role() == CoopConnectionRole.GUEST && sharedTransitionActive()
                    && sharedTransitionNpcFleetIds.contains(declinedFleetId)
                    && sharedBattleTransition.phase() != CoopBattleTransition.Phase.ACTIVE) {
                abortSharedTransition("guest declined/disengaged from vanilla encounter");
            }
            CoopLog.info(CoopBattleBridge.class, "Coop ENGAGE_GUEST handoff resolved without a battle"
                    + " (disengaged or left) coopFleetId=" + engageDialogFleetId
                    + " fleet=" + engageDialogFleetName + "; no battle messages were sent, posture"
                    + " cleared: " + cleared);
        }
        restoreSharedJoinAnchor();
        engageDialogFleetId = "";
        engageDialogFleetName = "";
        engageDialogBecameBattle = false;
    }

    private void drivePendingDialog(SectorAPI sector, long nowMillis) {
        if (pendingDialog == null || sector == null) {
            return;
        }
        if (CoopBattleEngineReadings.isCampaignPaused(sector)) {
            // Same rule as the handoff above: a synthesized patrol stop is an encounter the guest did
            // not ask for, and it waits for a world that is actually running. Renewed, not aged out.
            pendingDialog = new PendingDialog(pendingDialog.coopFleetId(), pendingDialog.kind(),
                    nowMillis);
            return;
        }
        if (nowMillis - pendingDialog.queuedAtMillis() > PENDING_ACTION_TIMEOUT_MILLIS) {
            CoopLog.warn(CoopBattleBridge.class, "Coop DIALOG_BEGIN dropped (timed out waiting for a"
                    + " clear campaign frame) coopFleetId=" + pendingDialog.coopFleetId());
            pendingDialog = null;
            return;
        }
        if (localBattleActive || remoteBattleActive || CoopBattleEngineReadings.isDialogOpen(sector)
                || CoopBattleEngineReadings.currentGameState() != GameState.CAMPAIGN) {
            return;
        }
        CampaignFleetAPI mirror = findNpcMirror(sector, pendingDialog.coopFleetId());
        CampaignUIAPI ui = sector.getCampaignUI();
        if (mirror == null || ui == null) {
            CoopLog.warn(CoopBattleBridge.class, "Coop DIALOG_BEGIN dropped: no local mirror for"
                    + " coopFleetId=" + pendingDialog.coopFleetId());
            pendingDialog = null;
            return;
        }
        CoopMessages.DialogKind kind = pendingDialog.kind();
        String coopFleetId = pendingDialog.coopFleetId();
        pendingDialog = null;
        if(CoopCustomsDialogStaging.staleRunningDarkStop(sector,kind)){
            CoopLog.info(CoopBattleBridge.class,"Coop queued running-dark stop cancelled: actual local transponder is on target="+coopFleetId);return;
        }
        String staged = CoopCustomsDialogStaging.stage(sector, mirror, kind);
        // Staging just took the mirror's engagement shield down; own that until the encounter closes.
        customsDialogFleetId = coopFleetId;
        CoopLog.info(CoopBattleBridge.class, "Coop DIALOG_BEGIN staging kind=" + kind
                + " " + CoopCustomsDialogStaging.describePreconditions(mirror) + " flags: " + staged);
        boolean shown = false;
        try {
            shown = ui.showInteractionDialog(mirror);
            CoopLog.info(CoopBattleBridge.class, "Coop DIALOG_BEGIN showInteractionDialog returned="
                    + shown + " target=" + CoopBattleEngineReadings.safeName(mirror));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop DIALOG_BEGIN showInteractionDialog threw", ex);
        }
        if (!shown) {
            // No encounter to protect: put the shield back on the same frame rather than leaving the
            // mirror eligible for battle pull-in until some later dialog-free frame.
            restoreCustomsShield(sector);
        }
    }

    /**
     * Puts back the engagement shield {@link CoopCustomsDialogStaging#stage} had to clear, once the
     * encounter it staged is off screen (whether it ended in a fight, a scan, or nothing).
     *
     * <p>Without this the mirror carries {@code FLEET_IGNORES_OTHER_FLEETS} cleared for the rest of
     * its life — {@code CoopFleetMirror} only sets that flag on the frame it creates the fleet, and a
     * live mirror takes the refresh-identity early return — so vanilla's
     * {@code FleetInteractionDialogPluginImpl.pullInNearbyFleets} would drag it into the guest's next
     * unrelated battle and the resulting {@code BATTLE_RESULT} would apply losses to a host fleet that
     * never fought. Same shape as {@link #driveEngageDialog}'s posture clear.
     */
    private void driveCustomsDialog(SectorAPI sector) {
        if (customsDialogFleetId.isEmpty() || sector == null) {
            return;
        }
        if (localBattleActive || CoopBattleEngineReadings.isDialogOpen(sector) || CoopBattleEngineReadings.currentGameState() != GameState.CAMPAIGN) {
            return;
        }
        restoreCustomsShield(sector);
    }

    /** Best-effort re-assert of the staged mirror's shield; clears the marker either way. */
    private void restoreCustomsShield(SectorAPI sector) {
        if (customsDialogFleetId.isEmpty()) {
            return;
        }
        String coopFleetId = customsDialogFleetId;
        customsDialogFleetId = "";
        String restored = CoopCustomsDialogStaging.restoreEngagementShield(
                sector == null ? null : findNpcMirror(sector, coopFleetId));
        CoopLog.info(CoopBattleBridge.class, "Coop DIALOG_BEGIN encounter resolved coopFleetId="
                + coopFleetId + "; engagement shield restored: " + restored);
    }

    // ---- spectator banners -----------------------------------------------------------------------

    /**
     * Posts every queued banner as soon as a campaign UI exists. Banners are queued rather than sent
     * from the inbound handler because messages arrive on pump frames that may have no sector yet
     * (load, teardown), and {@code addMessage} on a half-built UI is not worth the risk.
     */
    private void flushCombatBanners(CombatEngineAPI engine) {
        com.fs.starfarer.api.combat.CombatUIAPI ui;
        try { ui=engine.getCombatUI(); }
        catch (RuntimeException | LinkageError ex) { return; }
        if (ui==null) return;
        int count=0;
        while (!pendingBanners.isEmpty() && count++<4) {
            String text=pendingBanners.peek();
            try { ui.addMessage(0,text); pendingBanners.poll(); }
            catch (RuntimeException | LinkageError ex) { return; }
        }
    }

    private void flushBanners(SectorAPI sector) {
        if (pendingBanners.isEmpty() || sector == null) {
            return;
        }
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui == null) {
            return;
        }
        String banner;
        while ((banner = pendingBanners.poll()) != null) {
            addMessage(ui, banner);
        }
    }

    private void queueBanner(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        while (pendingBanners.size() >= MAX_PENDING_BANNERS) {
            pendingBanners.poll();
        }
        pendingBanners.add(text);
    }

    /** 玩家可见的战斗开始提示，保持原有战役信息流布局。 */
    static String battleBeginBanner(String partnerName, String enemySummary, String locationName) {
        String partner = displayPartnerName(partnerName);
        String enemy = enemySummary == null || enemySummary.isBlank() ? "敌方舰队" : enemySummary;
        if (locationName == null || locationName.isBlank()) {
            return "联机：" + partner + " 加入了战斗，敌方：" + enemy + "。";
        }
        return "联机：" + partner + " 加入了战斗，地点：" + locationName + "，敌方：" + enemy + "。";
    }

    private static String displayPartnerName(String partnerName) {
        if (partnerName == null || partnerName.isBlank()
                || "Your partner".equalsIgnoreCase(partnerName.trim())
                || "Your co-op partner".equalsIgnoreCase(partnerName.trim())) {
            return "你的联机伙伴";
        }
        return partnerName.trim();
    }

    /** 玩家可见的战斗结束提示。 */
    static String battleEndBanner(String partnerName, String outcome, String survivorSummary) {
        String partner = displayPartnerName(partnerName);
        String tail = survivorSummary == null || survivorSummary.isEmpty()
                ? "" : "（最近报告：" + survivorSummary + "）";
        String phrase=outcomePhrase(outcome);
        return "联机：" + partner + " 结束了战斗" + (phrase.equals("结束了战斗") ? "" : "，"+phrase) + tail + "。";
    }

    /**
     * The outcome string is whatever vanilla's engagement callbacks produced ({@code WIN} /
     * {@code LOSS} from {@code reportBattleOccurred}, an {@code EngagementOutcome} name from
     * {@code reportPlayerEngagement}) or one of the bridge's own fallbacks; anything unrecognised
     * degrades to a neutral phrase rather than printing an enum at the player.
     */
    private static String outcomePhrase(String outcome) {
        String normalized = outcome == null ? "" : outcome.trim().toUpperCase(Locale.ROOT);
        if (normalized.contains("DISENGAGE")) {
            return "已脱离战斗";
        }
        if (normalized.contains("WIN") || normalized.contains("VICTOR")) {
            return "赢得了战斗";
        }
        if (normalized.contains("LOSS") || normalized.contains("LOSE") || normalized.contains("DEFEAT")) {
            return "战败了";
        }
        return "结束了战斗";
    }

    /**
     * Partner-fleet survivors as of the newest {@code BATTLE_STATUS} that arrived — deliberately
     * approximate (the last snapshot is up to {@link #STATUS_INTERVAL_MILLIS} old and destroyed ships
     * leave the capture entirely), which is why the banner labels it "last report". Empty when no
     * status ever arrived.
     */
    static String survivorSummary(CoopBattleStatus status) {
        if (status == null || status.ownShips().isEmpty()) {
            return "";
        }
        List<CoopBattleStatus.ShipRecord> own = status.ownShips();
        return aliveCount(own) + " / " + own.size() + " 艘舰船存活";
    }

    /**
     * Bind combat control/status messages to the authenticated TCP sender and the owner embedded in
     * new cb1 battle ids. Older opaque battle ids are tolerated only in the still-shipped one-peer
     * transport; once a multi-peer transport exists they are ambiguous and must fail closed.
     */
    private boolean acceptsInboundBattleIdentity(CoopMessages.Message message, String battleId,
                                                 String declaredOwner, String messageType) {
        String owner = cleanPlayerId(declaredOwner);
        String sender = cleanPlayerId(message.senderId());
        String currentSessionId = cleanPlayerId(session.sessionId());
        if (!currentSessionId.isEmpty() && !currentSessionId.equals(message.sessionId())) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected " + messageType
                    + " for a different Coop session envelopeSession=" + message.sessionId()
                    + " currentSession=" + currentSessionId + " battleId=" + battleId);
            return false;
        }
        if (!sender.isEmpty() && !owner.isEmpty() && !sender.equals(owner)) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected " + messageType
                    + " sender/playerId mismatch sender=" + sender + " playerId=" + owner
                    + " battleId=" + battleId);
            return false;
        }
        String authenticatedOwner = sender.isEmpty() ? owner : sender;
        if (authenticatedOwner.isEmpty()) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected " + messageType
                    + " without a player identity battleId=" + battleId);
            return false;
        }
        if (CoopBattleIdentity.isNamespacedId(battleId)) {
            if (!CoopBattleIdentity.belongsTo(battleId, message.sessionId(), authenticatedOwner)) {
                CoopLog.warn(CoopBattleBridge.class, "Coop rejected " + messageType
                        + " whose battleId is not owned by its sender/session sender="
                        + authenticatedOwner + " envelopeSession=" + message.sessionId()
                        + " battleId=" + battleId);
                return false;
            }
        } else if (service.peerCapacity() > 1) {
            CoopLog.warn(CoopBattleBridge.class, "Coop rejected legacy unscoped " + messageType
                    + " on multi-peer transport sender=" + authenticatedOwner + " battleId=" + battleId);
            return false;
        }
        return true;
    }

    private static String cleanPlayerId(String playerId) {
        return playerId == null ? "" : playerId.trim();
    }

    private String playerName(String playerId) {
        if (playerId != null) {
            coop.session.CoopPeerSessionRegistry.PeerSnapshot peer =
                    session.peerRegistry().find(playerId).orElse(null);
            if (peer != null && peer.name() != null && !peer.name().isEmpty()) {
                return peer.name();
            }
        }
        String name = partnerName();
        return name == null || name.isEmpty() ? "你的联机伙伴" : name;
    }

    private String partnerName() {
        String name = session.remoteName();
        return name == null || name.isEmpty() ? "你的联机伙伴" : name;
    }

    private static void addMessage(CampaignUIAPI ui, String text) {
        try {
            ui.addMessage(text);
        } catch (RuntimeException | LinkageError ignored) {
            // banner is best-effort
        }
    }

    // ---- session lifecycle -----------------------------------------------------------------------

    private void onSessionEnded(SectorAPI sector) {
        if (hostedTransfer!=null && sector!=null && sector==safeCurrentSector())
            hostedTransfer.cancel(hostedTransfer.session,hostedTransfer.child,"SESSION_ENDED_BEFORE_ENTRY");
        if (hostPatrol != null) abandonPatrolContact(hostPatrol.dialog);
        releaseSharedPatrol();
        pendingNativeSeal=null;
        replicaVictoryScene=null;clearDeploymentEntry();
        wipeExit.clear();spectatorExit.clear();
        recoveryBattle=null;recoveryRound="";
        witnessedNativeReturnDialog=null;witnessedNativeReturnScene="";
        rewardValidationWaiting=false;repairEvidenceNotice=false;nextRewardValidationNoticeAt=0;
        restoreSharedJoinAnchor();
        sharedCampaignBattles.clear();settledGuestBattles.clear();rewardParticipants.clear();
        consentTransitionId=""; consentGrantedTransitionId=""; consentDialogVisible=false;
        if(deploymentRuntime!=null)deploymentRuntime.clear();
        hostedTransfer=null;participation=null;pilotRound=pilotMember="";
        initiatorGuestTarget="";battleEntryState.clear();sharedEncounterInitiator="";sharedEncounterInitiatorName="";permittedGuestSoloFleetId="";permittedGuestSoloPermit="";soloRewardPermits.clear();encounterInitiators.clear();encounterDialogInitiators.clear();encounterDialogPlayers.clear();encounterRewardPlayers.clear();guestStationRound=null;stationState.clear();pendingStationStates.clear();stationMarkets.clear();stationSent.clear();nextStationStateAt=lastStationRefresh=0;pendingEncounterInitiator="";initialInitiatorTarget="";pursuitParent="";inheritedPursuitEntry="";if(continuation!=null)continuation.clear();if(delegated!=null)delegated.clear();encounterTargetHolds.clear();delegatedAnchor=null;remoteBattles.clear();
        requestedGuestFleetId=""; retireUnacceptedHostInvitation(); lastRequests.clear();
        clearHostSoloAdmission(); nextReplicaStatsAt=0;replicaPeakUs=replicaGapPeakMs=lastReplicaAdvanceAt=capturePeakUs=encodePeakUs=0;
        nativeAllyRound = null;
        nativeAllyReturn = null;
        nativeAllyReadback = null;
        nativeAllyPreparation = null;
        restoredNativeAllyPreparation = null;
        hostNativeAllies.clear();

        if (localBattleActive && !localBattleEndSent) {
            CoopLog.warn(CoopBattleBridge.class, discardedResultMessage(localBattleId, localEnemySummary));
        }
        if (localBattleActive || remoteBattleActive) {
            // The session edge closes the combat window too, so the RTT filter stops holding it open.
            lastCombatEndedAtMillis = clock.getAsLong();
        }
        localBattleActive = false;
        sawCombatFrame = false;
        lastSeenShips.clear();
        killFeed.clear();
        localBattleNpcFleetIds.clear();
        remoteBattleNpcFleetIds.clear();
        if (pendingResult != null) {
            CoopLog.warn(CoopBattleBridge.class,"Coop session ended before BATTLE_RESULT confirmation battleId="
                    +pendingResult.battleId()+"; BATTLE_END transport and host commit are separate");
            pendingResult = null;
        }
        pendingEngage = null;
        pendingDialog = null;
        // The handoff that queued this save is gone with the session; without the cancel the request
        // survives into the next one and lands a multi-second "pre-battle" save with no battle
        // anywhere — and burns the throttle the next real handoff needs.
        autosave.cancel();
        engageDialogFleetId = "";
        engageDialogFleetName = "";
        engageDialogBecameBattle = false;
        sharedBattleTransition = null;
        battleEntryPreparation = null;
        sharedTransitionTimeoutReported = false;
        sharedTransitionEnemySummary = "";
        sharedTransitionLocationName = "";
        sharedTransitionNpcFleetIds.clear();
        clearPendingPreEngage();
        localBattleSharesTransition = false;
        localBattleLocationName = "";
        localBattleKind = CoopMessages.BattleKind.PLAYER;
        restoreCustomsShield(sector);
        if (remoteBattleActive) {
            String abandonedBattleId = remoteBattleId;
            String abandonedOwnerId = remoteBattleOwnerId;
            rememberClosedRemoteBattle(session.sessionId(), abandonedBattleId, abandonedOwnerId);
            remoteBattleActive = false;
            remoteBattleSuppressEndBanner=false;remoteBattleNotice=null;
            remoteBattleSignalAtMillis = 0L;
            remoteStatus = null;
            remoteStatusDigest = "";
            remoteBattleOwnerId = "";
            remoteBattleId = "";
            queueBanner("联机连接已中断。你的联机伙伴仍会在其电脑上完成战斗；"
                    + "下次连接时将由房主权威状态进行同步。");
            CoopLog.warn(CoopBattleBridge.class, "Coop session lost while player=" + abandonedOwnerId
                    + " was fighting battleId=" + abandonedBattleId + "; spectator released");
        }
        resetOptionalCombatFeatures();
        pauseCoordinator.setEitherInCombat(false);
    }

    // ---- Phase 15 helpers ------------------------------------------------------------------------

    /** Comma-joined for the flat envelope (it has no arrays). Empty ids are dropped. */
    static String joinIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return "";
        }
        StringBuilder joined = new StringBuilder();
        for (String id : ids) {
            if (id == null || id.isEmpty()) {
                continue;
            }
            if (joined.length() > 0) {
                joined.append(',');
            }
            joined.append(id);
        }
        return joined.toString();
    }

    /** Reverses {@link #joinIds}, de-duplicating and dropping blanks. */
    static List<String> splitIds(String joined) {
        List<String> ids = new ArrayList<>();
        if (joined == null || joined.isEmpty()) {
            return ids;
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String raw : joined.split(",", -1)) {
            String id = raw.trim();
            if (!id.isEmpty()) {
                unique.add(id);
            }
        }
        ids.addAll(unique);
        return ids;
    }

    /**
     * The host {@code coopFleetId}s on the other side of this battle.
     *
     * <p>{@code BattleAPI.getNonPlayerSide()} is the authoritative list when the campaign battle
     * exists (it covers fleets that joined the engagement, not just the one the player clicked);
     * {@code BattleCreationContext.getOtherFleet()} is the fallback, which is what the
     * {@code startBattle} path produces.
     *
     * <p><b>The guest only ever reports mirror-tagged ids.</b> A guest-side fleet that is not a
     * mirror has a locally minted id that means nothing to the host, and reporting it could name an
     * unrelated host fleet. The host has no such problem: its fleets' engine ids <em>are</em> the
     * {@code coopFleetId}s the Phase 9 set is keyed on.
     */
    static List<String> opponentCoopFleetIds(CombatEngineAPI engine, boolean isHost) {
        List<CampaignFleetAPI> side = new ArrayList<>();
        try {
            BattleCreationContext context = engine.getContext();
            CampaignFleetAPI other = context == null ? null : context.getOtherFleet();
            if (other == null) {
                return List.of();
            }
            BattleAPI battle = null;
            try {
                battle = other.getBattle();
            } catch (RuntimeException | LinkageError ignored) {
                // fall through to the single-fleet context
            }
            List<CampaignFleetAPI> nonPlayer = battle == null ? null : battle.getNonPlayerSide();
            if (nonPlayer != null && !nonPlayer.isEmpty()) {
                side.addAll(nonPlayer);
            } else {
                side.add(other);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop could not enumerate the battle's opposing"
                    + " fleets; its campaign result will report nothing", ex);
            return List.of();
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (CampaignFleetAPI fleet : side) {
            if (fleet == null) {
                continue;
            }
            String mirrorId = CoopBattleEngineReadings.mirrorCoopFleetId(fleet);
            if (!mirrorId.isEmpty()) {
                ids.add(mirrorId);
            } else if (isHost) {
                String id = safeId(fleet);
                if (!id.isEmpty()) {
                    ids.add(id);
                }
            }
        }
        return new ArrayList<>(ids);
    }

    /**
     * The outcome of one fleet lookup. {@code unreadable} is the third state the caller needs:
     * "the scan threw" is not the same answer as "this fleet is gone".
     */
    record FleetLookup(CampaignFleetAPI fleet, boolean unreadable) {
    }

    /** A host fleet by {@code coopFleetId}: the guest's mirror tag first, then a raw engine id. */
    static FleetLookup lookUpBattleFleet(SectorAPI sector, String coopFleetId) {
        if (sector == null || coopFleetId == null || coopFleetId.isEmpty()) {
            return new FleetLookup(null, false);
        }
        if(coopFleetId.startsWith(coop.campaign.CoopExplorationDefenders.PREFIX)) {
            try{return new FleetLookup(coop.campaign.CoopExplorationDefenders.resolve(sector,coopFleetId),false);}
            catch(RuntimeException | LinkageError ex){return new FleetLookup(null,true);}
        }
        CampaignFleetAPI mirror = findNpcMirror(sector, coopFleetId);
        if (mirror != null) {
            return new FleetLookup(mirror, false);
        }
        try {
            var locations=sector.getAllLocations();
            if(locations==null)return new FleetLookup(null,true);
            boolean incomplete=false;
            for (LocationAPI location : locations) {
                if (location==null)continue;
                var fleets=location.getFleets();
                if(fleets==null){
                    incomplete=true;
                    continue;
                }
                for (CampaignFleetAPI fleet : fleets) {
                    if (fleet != null && coopFleetId.equals(safeId(fleet))) return new FleetLookup(fleet,false);
                }
            }
            return new FleetLookup(null,incomplete);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopBattleBridge.class, "Coop fleet lookup failed for " + coopFleetId, ex);
            return new FleetLookup(null, true);
        }
    }

    /**
     * This fleet's replicable roster, or {@code null} when reading it failed.
     *
     * <p>The distinction is load-bearing. {@code CoopFleetSnapshotFactory.captureMembers} answers both
     * "this fleet has no ships left" and "I could not read this fleet" with an empty list, and
     * {@link #buildResult} turns the first into a destruction report — so without the engine roster
     * cross-check below, one throw on this side despawns a live fleet on the other. A roster the
     * engine says is non-empty but that captured nothing is reported as unreadable, not as a loss.
     *
     * <p>Same reasoning one step further (2026-09-04): a roster that captured <em>some</em> of its
     * ships is short by the rest, and {@code CoopBattleResultReconciler.applySurvivingRoster} deletes
     * every ship the survivor list does not name. A partial read is therefore unreadable here too —
     * the omission costs one unreconciled fleet, the alternative costs real ships.
     */
    private List<CoopFleetSnapshot.Member> originalNpcMembers(String target, CampaignFleetAPI fleet,
                                                               List<CoopFleetSnapshot.Member> members) {
        if (service.role() != CoopConnectionRole.GUEST) return List.of();
        List<CoopFleetSnapshot.Member> result = new ArrayList<>(members.size());
        Set<String> memberIds = new LinkedHashSet<>();
        for (var member : members) {
            String hostId = npcMemberResolver.hostMemberId(target, fleet, member.fleetMemberId());
            if (hostId.isBlank() || !memberIds.add(hostId)) return List.of();
            result.add(new CoopFleetSnapshot.Member(hostId, member.hullId(), member.variantId(),
                    member.shipName(), member.captainName(), member.cr(), member.hullFraction()));
        }
        return result;
    }

    private static List<CoopFleetSnapshot.Member> safeMembers(CampaignFleetAPI fleet) {
        List<FleetMemberAPI> engineRoster;
        try {
            engineRoster = fleet.getFleetData().getMembersListCopy();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        CoopFleetSnapshotFactory.Capture capture;
        try {
            capture = CoopFleetSnapshotFactory.captureRoster(fleet);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        if (capture.partial()) {
            return null;
        }
        List<CoopFleetSnapshot.Member> members = capture.members();
        return members.isEmpty() && engineRoster != null && !engineRoster.isEmpty() ? null : members;
    }

    private static boolean isAlive(CampaignFleetAPI fleet) {
        try {
            return fleet.isAlive();
        } catch (RuntimeException | LinkageError ex) {
            // Unknown liveness must not report a live fleet as destroyed: the host would despawn it.
            return true;
        }
    }

    /**
     * Informational only — the partner's mirror of this fleet is refreshed by the 10 Hz Phase 8
     * {@code FLEET_SNAPSHOT} stream, which already carries the full roster. See
     * {@link CoopBattleResult} for why no own-roster payload is duplicated here.
     */
    private static int localFleetSize(SectorAPI sector) {
        try {
            CampaignFleetAPI player = sector == null ? null : sector.getPlayerFleet();
            return player == null ? 0 : player.getFleetData().getMembersListCopy().size();
        } catch (RuntimeException | LinkageError ex) {
            return 0;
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

    // ---- engine helpers (all best-effort) --------------------------------------------------------

    public boolean guaranteedCampaignEscape(){return isSessionActive();}

    private boolean isSessionActive() {
        return !closed && session.handshakeValidated() && session.seedLong() != null && session.sessionId() != null;
    }

    static CampaignFleetAPI findNpcMirror(SectorAPI sector, String coopFleetId) {
        return CoopBattleEngineReadings.findNpcMirror(sector, coopFleetId);
    }

    private record PendingEngage(String coopFleetId, String fleetName, long queuedAtMillis,
                                 boolean hostHandoffHold, boolean acceptedRemoteJoin, String commissionWar, String enemy) {
        PendingEngage(String id,String name,long at,boolean hold,boolean accepted){this(id,name,at,hold,accepted,"","");}
        PendingEngage(String id,String name,long at,boolean hold){this(id,name,at,hold,false);}
    }

    private record PendingDialog(String coopFleetId, CoopMessages.DialogKind kind, long queuedAtMillis) {
    }

    /** A finished battle whose campaign result is waiting for vanilla to finalise it (Phase 15). */
    private record PendingResult(String battleId, String outcome, List<String> npcFleetIds,
                                 long queuedAtMillis) {
    }
}
