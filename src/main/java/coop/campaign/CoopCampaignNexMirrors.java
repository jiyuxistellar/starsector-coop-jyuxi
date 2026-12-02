package coop.campaign;

import coop.config.CoopNexVersions;
import com.fs.starfarer.api.Global;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import coop.compat.CoopNexerelinCompat;
import coop.compat.CoopNexerelinDiplomacyCapture;
import coop.compat.CoopNexerelinDiplomacyCodec;
import coop.compat.CoopNexerelinDiplomacyReplica;
import coop.compat.CoopNexerelinDiplomacySnapshot;
import coop.compat.CoopNexerelinOperationCapture;
import coop.compat.CoopNexerelinOperationCodec;
import coop.compat.CoopNexerelinOperationReplica;
import coop.compat.CoopNexerelinOperationSnapshot;
import coop.compat.CoopNexerelinGroundBattleCapture;
import coop.compat.CoopNexerelinGroundBattleCodec;
import coop.compat.CoopNexerelinGroundBattleReplica;
import coop.compat.CoopNexerelinGroundBattleSnapshot;
import coop.compat.CoopNexerelinCovertActionCapture;
import coop.compat.CoopNexerelinCovertActionCodec;
import coop.compat.CoopNexerelinCovertActionReplica;
import coop.compat.CoopNexerelinCovertActionSnapshot;

/** One reusable session's four read-only Nex mirrors; no Nex mutator or campaign coordinator dependency. */
final class CoopCampaignNexMirrors {
    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final BooleanSupplier replaying;

    CoopCampaignNexMirrors(CoopMessageTransport service, CoopSessionState session,
                          LongSupplier clock, BooleanSupplier replaying) {
        this.service = service;
        this.session = session;
        this.clock = clock;
        this.replaying = replaying;
    }

    // Phase 34D11-C: low-rate, host-authoritative read-only mirror of the audited Nexerelin diplomacy
    // surface. The guest stores this snapshot but does not write AllianceManager/DiplomacyManager state.
    static final long NEX_DIPLOMACY_SYNC_INTERVAL_MILLIS = 15000L;
    private long lastNexDiplomacySyncMillis;
    private long nexDiplomacyAuthorityTick;
    private boolean nexDiplomacyCaptureWarningLogged;
    private final CoopNexerelinDiplomacyCapture nexDiplomacyCapture = new CoopNexerelinDiplomacyCapture();
    private final CoopNexerelinDiplomacyReplica nexDiplomacyReplica = new CoopNexerelinDiplomacyReplica();

    // Phase 34D11-E: selected Nexerelin invasion/raid Intel, summarized as a host-authoritative
    // read-only snapshot. The guest does not instantiate Nex Intel or apply battle/market results.
    static final long NEX_OPERATION_INTEL_SYNC_INTERVAL_MILLIS = 5000L;
    private static final long NEX_OPERATION_INTEL_VIEW_MAX_AGE_MILLIS = 20_000L;
    private long lastNexOperationIntelSyncMillis;
    private long nexOperationIntelAuthorityTick;
    private boolean nexOperationIntelWarningLogged;
    private boolean nexOperationIntelReadyLogged;
    private long lastNexOperationSnapshotAtMillis = -1L;
    private CoopNexerelinOperationSnapshot latestHostOperationSnapshot;
    private final CoopNexerelinOperationCapture nexOperationCapture = new CoopNexerelinOperationCapture();
    private final CoopNexerelinOperationReplica nexOperationReplica = new CoopNexerelinOperationReplica();

    // Phase 34D11-F: host-authoritative, getter-only summary of ongoing Nexerelin ground battles.
    // The guest sees an expiring Coop mirror only; it never creates GroundBattleIntel or writes units/losses.
    static final long NEX_GROUND_BATTLE_SYNC_INTERVAL_MILLIS = 5000L;
    private static final long NEX_GROUND_BATTLE_VIEW_MAX_AGE_MILLIS = 20_000L;
    private long lastNexGroundBattleSyncMillis;
    private long nexGroundBattleAuthorityTick;
    private boolean nexGroundBattleWarningLogged;
    private boolean nexGroundBattleReadyLogged;
    private long lastNexGroundBattleSnapshotAtMillis = -1L;
    private CoopNexerelinGroundBattleSnapshot latestHostGroundBattleSnapshot;
    private final CoopNexerelinGroundBattleCapture nexGroundBattleCapture = new CoopNexerelinGroundBattleCapture();
    private final CoopNexerelinGroundBattleReplica nexGroundBattleReplica = new CoopNexerelinGroundBattleReplica();


    // Phase 34D11-G: getter-only Nexerelin covert-action mirror. The guest receives DTOs only and
    // never invokes CovertActionIntel.execute/abort/dialog setters or AgentIntel queue mutators.
    static final long NEX_COVERT_ACTION_SYNC_INTERVAL_MILLIS = 5000L;
    private static final long NEX_COVERT_ACTION_VIEW_MAX_AGE_MILLIS = 20_000L;
    private long lastNexCovertActionSyncMillis;
    private long nexCovertActionAuthorityTick;
    private boolean nexCovertActionWarningLogged;
    private boolean nexCovertActionReadyLogged;
    private long lastNexCovertActionSnapshotAtMillis = -1L;
    private CoopNexerelinCovertActionSnapshot latestHostCovertActionSnapshot;
    private final CoopNexerelinCovertActionCapture nexCovertActionCapture = new CoopNexerelinCovertActionCapture();
    private final CoopNexerelinCovertActionReplica nexCovertActionReplica = new CoopNexerelinCovertActionReplica();

    /**
     * D11-C host capture: send only a bounded, read-only snapshot of the audited Nexerelin 0.12.2c
     * AllianceManager/DiplomacyManager getters. No Nexerelin mutator, Intel constructor or campaign
     * event is invoked here. This is a mirror/diagnostic milestone, not write-back compatibility.
     */
    void tickNexerelinDiplomacySync() {
        if (!isHost() || !isActive()) return;
        long nowMillis = now();
        // Wall-clock corrections must not suppress this stream indefinitely. If local time moved
        // backwards, run one fresh poll immediately; the guest mirror independently fails closed.
        if (lastNexDiplomacySyncMillis != 0L && nowMillis >= lastNexDiplomacySyncMillis
                && nowMillis - lastNexDiplomacySyncMillis < NEX_DIPLOMACY_SYNC_INTERVAL_MILLIS) return;
        lastNexDiplomacySyncMillis = nowMillis;
        try {
            if (Global.getSector() == null || Global.getSettings() == null
                    || Global.getSettings().getModManager() == null) return;
            CoopNexerelinCompat.RuntimeStatus status = CoopNexerelinCompat.inspect(
                    Global.getSettings().getModManager());
            if (!status.enabled()) return;
            if (!CoopNexVersions.supports(status.nexerelin().version())) {
                if (!nexDiplomacyCaptureWarningLogged) {
                    CoopLog.warn(CoopCampaignNexMirrors.class,
                            "D11 diplomacy snapshot disabled: audited Nexerelin version is "
                                    + CoopNexVersions.SUPPORTED
                                    + " but runtime reports " + status.nexerelin().version());
                    nexDiplomacyCaptureWarningLogged = true;
                }
                return;
            }
            CoopNexerelinCompat.NexApiSurface surface = CoopNexerelinCompat.inspectNexApiSurface(
                    coop.compat.CoopNexerelinCompat.scriptClassLoader());
            if (!surface.allianceReadSurfaceReady() || !surface.diplomacyReadSurfaceReady()) {
                if (!nexDiplomacyCaptureWarningLogged) {
                    CoopLog.warn(CoopCampaignNexMirrors.class,
                            "D11 diplomacy snapshot disabled: audited Nexerelin read API surface is incomplete");
                    nexDiplomacyCaptureWarningLogged = true;
                }
                return;
            }
            long tick = nextDiplomacyTick();
            CoopNexerelinDiplomacySnapshot snapshot = nexDiplomacyCapture.capture(
                    Global.getSector(), tick, coop.compat.CoopNexerelinCompat.scriptClassLoader());
            publishDiplomacy(snapshot, tick, nowMillis);
        } catch (RuntimeException | LinkageError ex) {
            if (!nexDiplomacyCaptureWarningLogged) {
                CoopLog.warn(CoopCampaignNexMirrors.class,
                        "D11-C Nexerelin diplomacy capture/send failed; no campaign state was modified", ex);
                nexDiplomacyCaptureWarningLogged = true;
            }
        }
    }

    /** Guest: accept the host snapshot into a read-only mirror; no Nexerelin world state is written. */
    void applyNexerelinDiplomacySnapshot(CoopMessages.Message message) {
        if (!isGuest() || !isActive()) return;
        CoopNexerelinDiplomacyReplica.Result result = nexDiplomacyReplica.accept(
                session.sessionId(), session.remotePlayerId(), message, now());
        if (result.outcome() == CoopNexerelinDiplomacyReplica.Outcome.ACCEPTED) {
            CoopLog.info(CoopCampaignNexMirrors.class,
                    "D11-C guest stored read-only host diplomacy mirror " + result.snapshot().summary());
        } else if (result.outcome() != CoopNexerelinDiplomacyReplica.Outcome.STALE_TICK) {
            CoopLog.warn(CoopCampaignNexMirrors.class,
                    "D11-C rejected Nexerelin diplomacy snapshot outcome=" + result.outcome());
        }
    }

    /**
     * Most recent fresh read-only host mirror, or null before the first valid snapshot / after three
     * missed polls. Staleness uses the guest's local clock and never trusts the remote sentAt field.
     */
    CoopNexerelinDiplomacySnapshot nexerelinDiplomacyMirror() {
        if (!isGuest() || !isActive()) {
            nexDiplomacyReplica.reset();
            return null;
        }
        return nexDiplomacyReplica.latest(now(), CoopNexerelinDiplomacyReplica.DEFAULT_MAX_AGE_MILLIS);
    }

    /** Pulls the next D11 diplomacy snapshot forward after the transport drops a coalesced copy. */
    void forceResendNexerelinDiplomacySnapshot() {
        lastNexDiplomacySyncMillis = 0L;
    }

    /**
     * D11-E: broadcast a bounded read-only view of the host's Nexerelin 0.12.2c invasion/raid Intel.
     * The message is a replaceable snapshot: the guest only shows this data and never constructs
     * Nexerelin Intel, applies market effects, or reports operation outcomes back into its world.
     */
    void tickNexerelinOperationIntelSync() {
        if (!isHost() || !isActive() || replaying.getAsBoolean()) return;
        long nowMillis = now();
        if (lastNexOperationIntelSyncMillis != 0L && nowMillis >= lastNexOperationIntelSyncMillis
                && nowMillis - lastNexOperationIntelSyncMillis < NEX_OPERATION_INTEL_SYNC_INTERVAL_MILLIS) return;
        lastNexOperationIntelSyncMillis = nowMillis;
        try {
            if (Global.getSector() == null || Global.getSettings() == null
                    || Global.getSettings().getModManager() == null) return;
            CoopNexerelinCompat.RuntimeStatus status = CoopNexerelinCompat.inspect(
                    Global.getSettings().getModManager());
            if (!status.enabled() || !CoopNexVersions.supports(status.nexerelin().version())) {
                latestHostOperationSnapshot = null;
                lastNexOperationSnapshotAtMillis = -1L;
                return;
            }
            CoopNexerelinCompat.NexApiSurface surface = CoopNexerelinCompat.inspectNexApiSurface(
                    coop.compat.CoopNexerelinCompat.scriptClassLoader());
            if (!surface.operationIntelReadSurfaceReady()) {
                if (!nexOperationIntelWarningLogged) {
                    CoopLog.warn(CoopCampaignNexMirrors.class,
                            "D11-E Nexerelin operation Intel mirror disabled: audited read API is incomplete");
                    nexOperationIntelWarningLogged = true;
                }
                return;
            }
            long tick = nextOperationTick();
            CoopNexerelinOperationSnapshot snapshot = nexOperationCapture.capture(
                    Global.getSector(), tick, nowMillis, coop.compat.CoopNexerelinCompat.scriptClassLoader());
            publishOperation(snapshot, tick, nowMillis);
        } catch (RuntimeException | LinkageError ex) {
            if (!nexOperationIntelWarningLogged) {
                CoopLog.warn(CoopCampaignNexMirrors.class,
                        "D11-E Nexerelin operation Intel capture/send failed closed; no campaign state was modified", ex);
                nexOperationIntelWarningLogged = true;
            }
            nexOperationIntelReadyLogged = false;
        }
    }

    void applyNexerelinOperationIntelSnapshot(CoopMessages.Message message) {
        if (!isGuest() || !isActive()) return;
        CoopNexerelinOperationReplica.Result result = nexOperationReplica.accept(
                session.sessionId(), session.remotePlayerId(), message, now());
        if (result.outcome() == CoopNexerelinOperationReplica.Outcome.ACCEPTED) {
            // The UI polls nexerelinOperationIntelView(); we deliberately do not add or mutate Nex Intel.
        } else if (result.outcome() != CoopNexerelinOperationReplica.Outcome.STALE_TICK) {
            CoopLog.warn(CoopCampaignNexMirrors.class,
                    "D11-E rejected Nexerelin operation Intel snapshot outcome=" + result.outcome());
        }
    }

    /** Fresh host view or guest mirror for the Coop-owned read-only Intel page; null while stale. */
    CoopNexerelinOperationSnapshot nexerelinOperationIntelView() {
        if (!isActive()) {
            nexOperationReplica.reset();
            return null;
        }
        long nowMillis = now();
        if (isGuest()) {
            return nexOperationReplica.latest(nowMillis, NEX_OPERATION_INTEL_VIEW_MAX_AGE_MILLIS);
        }
        if (isHost()) {
            if (latestHostOperationSnapshot == null || lastNexOperationSnapshotAtMillis < 0L
                    || nowMillis < lastNexOperationSnapshotAtMillis
                    || nowMillis - lastNexOperationSnapshotAtMillis > NEX_OPERATION_INTEL_VIEW_MAX_AGE_MILLIS) {
                return null;
            }
            return latestHostOperationSnapshot;
        }
        return null;
    }

    /** Periodic latest-wins snapshot self-heals after transport coalescing/queue overflow. */
    void forceResendNexerelinOperationIntelSnapshot() {
        lastNexOperationIntelSyncMillis = 0L;
    }


    /** D11-F: publish bounded, getter-only ground battle summaries from the authoritative host sector. */
    void tickNexerelinGroundBattleSync() {
        if (!isHost() || !isActive() || replaying.getAsBoolean()) return;
        long nowMillis = now();
        if (lastNexGroundBattleSyncMillis != 0L && nowMillis >= lastNexGroundBattleSyncMillis
                && nowMillis - lastNexGroundBattleSyncMillis < NEX_GROUND_BATTLE_SYNC_INTERVAL_MILLIS) return;
        lastNexGroundBattleSyncMillis = nowMillis;
        try {
            if (Global.getSector() == null || Global.getSettings() == null
                    || Global.getSettings().getModManager() == null) return;
            CoopNexerelinCompat.RuntimeStatus status = CoopNexerelinCompat.inspect(
                    Global.getSettings().getModManager());
            if (!status.enabled() || !CoopNexVersions.supports(status.nexerelin().version())) {
                latestHostGroundBattleSnapshot = null;
                lastNexGroundBattleSnapshotAtMillis = -1L;
                nexGroundBattleCapture.reset();
                return;
            }
            CoopNexerelinCompat.NexApiSurface surface = CoopNexerelinCompat.inspectNexApiSurface(
                    coop.compat.CoopNexerelinCompat.scriptClassLoader());
            if (!surface.groundBattleIntelReadSurfaceReady()) {
                latestHostGroundBattleSnapshot = null;
                lastNexGroundBattleSnapshotAtMillis = -1L;
                if (!nexGroundBattleWarningLogged) {
                    CoopLog.warn(CoopCampaignNexMirrors.class,
                            "D11-F Nexerelin ground battle mirror disabled: audited GroundBattleIntel getter surface is incomplete");
                    nexGroundBattleWarningLogged = true;
                }
                return;
            }
            long tick = nextGroundBattleTick();
            CoopNexerelinGroundBattleSnapshot snapshot = nexGroundBattleCapture.capture(
                    Global.getSector(), tick, nowMillis, coop.compat.CoopNexerelinCompat.scriptClassLoader());
            publishGroundBattle(snapshot, tick, nowMillis);
        } catch (RuntimeException | LinkageError ex) {
            if (!nexGroundBattleWarningLogged) {
                CoopLog.warn(CoopCampaignNexMirrors.class,
                        "D11-F Nexerelin ground battle capture/send failed closed; no units or campaign state were modified", ex);
                nexGroundBattleWarningLogged = true;
            }
            nexGroundBattleReadyLogged = false;
        }
    }

    void applyNexerelinGroundBattleSnapshot(CoopMessages.Message message) {
        if (!isGuest() || !isActive()) return;
        CoopNexerelinGroundBattleReplica.Result result = nexGroundBattleReplica.accept(
                session.sessionId(), session.remotePlayerId(), message, now());
        if (result.outcome() != CoopNexerelinGroundBattleReplica.Outcome.ACCEPTED
                && result.outcome() != CoopNexerelinGroundBattleReplica.Outcome.STALE_TICK) {
            CoopLog.warn(CoopCampaignNexMirrors.class,
                    "D11-F rejected Nexerelin ground battle snapshot outcome=" + result.outcome());
        }
    }

    /** Fresh host view or guest mirror for the combined read-only operations Intel page; null while stale. */
    CoopNexerelinGroundBattleSnapshot nexerelinGroundBattleView() {
        if (!isActive()) {
            nexGroundBattleReplica.reset();
            return null;
        }
        long nowMillis = now();
        if (isGuest()) return nexGroundBattleReplica.latest(nowMillis, NEX_GROUND_BATTLE_VIEW_MAX_AGE_MILLIS);
        if (isHost()) {
            if (latestHostGroundBattleSnapshot == null || lastNexGroundBattleSnapshotAtMillis < 0L
                    || nowMillis < lastNexGroundBattleSnapshotAtMillis
                    || nowMillis - lastNexGroundBattleSnapshotAtMillis > NEX_GROUND_BATTLE_VIEW_MAX_AGE_MILLIS) return null;
            return latestHostGroundBattleSnapshot;
        }
        return null;
    }

    void forceResendNexerelinGroundBattleSnapshot() {
        lastNexGroundBattleSyncMillis = 0L;
    }


    /** D11-G: publish bounded, getter-only Nexerelin covert-action status summaries. */
    void tickNexerelinCovertActionSync() {
        if (!isHost() || !isActive() || replaying.getAsBoolean()) return;
        long nowMillis = now();
        if (lastNexCovertActionSyncMillis != 0L && nowMillis >= lastNexCovertActionSyncMillis
                && nowMillis - lastNexCovertActionSyncMillis < NEX_COVERT_ACTION_SYNC_INTERVAL_MILLIS) return;
        lastNexCovertActionSyncMillis = nowMillis;
        try {
            if (Global.getSector() == null || Global.getSettings() == null
                    || Global.getSettings().getModManager() == null) return;
            CoopNexerelinCompat.RuntimeStatus status = CoopNexerelinCompat.inspect(
                    Global.getSettings().getModManager());
            if (!status.enabled() || !CoopNexVersions.supports(status.nexerelin().version())) {
                latestHostCovertActionSnapshot = null;
                lastNexCovertActionSnapshotAtMillis = -1L;
                nexCovertActionCapture.reset();
                return;
            }
            CoopNexerelinCompat.NexApiSurface surface = CoopNexerelinCompat.inspectNexApiSurface(
                    coop.compat.CoopNexerelinCompat.scriptClassLoader());
            if (!surface.covertActionIntelReadSurfaceReady()) {
                latestHostCovertActionSnapshot = null;
                lastNexCovertActionSnapshotAtMillis = -1L;
                if (!nexCovertActionWarningLogged) {
                    CoopLog.warn(CoopCampaignNexMirrors.class,
                            "D11-G Nexerelin covert-action mirror disabled: audited CovertActionIntel getter surface is incomplete");
                    nexCovertActionWarningLogged = true;
                }
                return;
            }
            long tick = nextCovertActionTick();
            CoopNexerelinCovertActionSnapshot snapshot = nexCovertActionCapture.capture(
                    Global.getSector(), tick, nowMillis, coop.compat.CoopNexerelinCompat.scriptClassLoader());
            publishCovertAction(snapshot, tick, nowMillis);
        } catch (RuntimeException | LinkageError ex) {
            if (!nexCovertActionWarningLogged) {
                CoopLog.warn(CoopCampaignNexMirrors.class,
                        "D11-G Nexerelin covert-action capture/send failed closed; no campaign state was modified", ex);
                nexCovertActionWarningLogged = true;
            }
            nexCovertActionReadyLogged = false;
        }
    }

    void applyNexerelinCovertActionSnapshot(CoopMessages.Message message) {
        if (!isGuest() || !isActive()) return;
        CoopNexerelinCovertActionReplica.Result result = nexCovertActionReplica.accept(
                session.sessionId(), session.remotePlayerId(), message, now());
        if (result.outcome() != CoopNexerelinCovertActionReplica.Outcome.ACCEPTED
                && result.outcome() != CoopNexerelinCovertActionReplica.Outcome.STALE_TICK) {
            CoopLog.warn(CoopCampaignNexMirrors.class,
                    "D11-G rejected Nexerelin covert-action snapshot outcome=" + result.outcome());
        }
    }

    /** Fresh host view or guest mirror; never an instruction to execute or abort an action. */
    CoopNexerelinCovertActionSnapshot nexerelinCovertActionView() {
        if (!isActive()) {
            nexCovertActionReplica.reset();
            return null;
        }
        long nowMillis = now();
        if (isGuest()) return nexCovertActionReplica.latest(nowMillis, NEX_COVERT_ACTION_VIEW_MAX_AGE_MILLIS);
        if (isHost()) {
            if (latestHostCovertActionSnapshot == null || lastNexCovertActionSnapshotAtMillis < 0L
                    || nowMillis < lastNexCovertActionSnapshotAtMillis
                    || nowMillis - lastNexCovertActionSnapshotAtMillis > NEX_COVERT_ACTION_VIEW_MAX_AGE_MILLIS) return null;
            return latestHostCovertActionSnapshot;
        }
        return null;
    }

    void forceResendNexerelinCovertActionSnapshot() {
        lastNexCovertActionSyncMillis = 0L;
    }

    long nextDiplomacyTick() { return Math.incrementExact(nexDiplomacyAuthorityTick); }

    void publishDiplomacy(CoopNexerelinDiplomacySnapshot snapshot, long tick, long nowMillis) {
        String body = CoopNexerelinDiplomacyCodec.encode(snapshot);
        send(CoopMessages.nexDiplomacySnapshot(session.sessionId(), service.nextSeq(), nowMillis, body));
        nexDiplomacyAuthorityTick = tick;
        nexDiplomacyCaptureWarningLogged = false;
        CoopLog.info(CoopCampaignNexMirrors.class,
                "D11-C host sent Nexerelin read-only diplomacy snapshot " + snapshot.summary());
    }

    long nextOperationTick() { return Math.incrementExact(nexOperationIntelAuthorityTick); }

    void publishOperation(CoopNexerelinOperationSnapshot snapshot, long tick, long nowMillis) {
        String body = CoopNexerelinOperationCodec.encode(snapshot);
        send(CoopMessages.nexOperationIntelSnapshot(session.sessionId(), service.nextSeq(), nowMillis, body));
        nexOperationIntelAuthorityTick = tick;
        latestHostOperationSnapshot = snapshot;
        lastNexOperationSnapshotAtMillis = nowMillis;
        nexOperationIntelWarningLogged = false;
        if (!nexOperationIntelReadyLogged) {
            CoopLog.info(CoopCampaignNexMirrors.class,
                    "D11-E host enabled selected Nexerelin invasion/raid Intel read-only mirror "
                            + snapshot.summary());
            nexOperationIntelReadyLogged = true;
        }
    }

    long nextGroundBattleTick() { return Math.incrementExact(nexGroundBattleAuthorityTick); }

    void publishGroundBattle(CoopNexerelinGroundBattleSnapshot snapshot, long tick, long nowMillis) {
        String body = CoopNexerelinGroundBattleCodec.encode(snapshot);
        send(CoopMessages.nexGroundBattleSnapshot(session.sessionId(), service.nextSeq(), nowMillis, body));
        nexGroundBattleAuthorityTick = tick;
        latestHostGroundBattleSnapshot = snapshot;
        lastNexGroundBattleSnapshotAtMillis = nowMillis;
        nexGroundBattleWarningLogged = false;
        if (!nexGroundBattleReadyLogged) {
            CoopLog.info(CoopCampaignNexMirrors.class,
                    "D11-F host enabled Nexerelin ground battle read-only mirror " + snapshot.summary());
            nexGroundBattleReadyLogged = true;
        }
    }

    long nextCovertActionTick() { return Math.incrementExact(nexCovertActionAuthorityTick); }

    void publishCovertAction(CoopNexerelinCovertActionSnapshot snapshot, long tick, long nowMillis) {
        String body = CoopNexerelinCovertActionCodec.encode(snapshot);
        send(CoopMessages.nexCovertActionSnapshot(session.sessionId(), service.nextSeq(), nowMillis, body));
        nexCovertActionAuthorityTick = tick;
        latestHostCovertActionSnapshot = snapshot;
        lastNexCovertActionSnapshotAtMillis = nowMillis;
        nexCovertActionWarningLogged = false;
        if (!nexCovertActionReadyLogged) {
            CoopLog.info(CoopCampaignNexMirrors.class,
                    "D11-G host enabled Nexerelin CovertActionIntel read-only mirror " + snapshot.summary());
            nexCovertActionReadyLogged = true;
        }
    }

    void reset() {
        lastNexDiplomacySyncMillis = 0L;
        nexDiplomacyAuthorityTick = 0L;
        nexDiplomacyCaptureWarningLogged = false;
        nexDiplomacyReplica.reset();
        lastNexOperationIntelSyncMillis = 0L;
        nexOperationIntelAuthorityTick = 0L;
        nexOperationIntelWarningLogged = false;
        nexOperationIntelReadyLogged = false;
        lastNexOperationSnapshotAtMillis = -1L;
        latestHostOperationSnapshot = null;
        nexOperationCapture.reset();
        nexOperationReplica.reset();
        lastNexGroundBattleSyncMillis = 0L;
        nexGroundBattleAuthorityTick = 0L;
        nexGroundBattleWarningLogged = false;
        nexGroundBattleReadyLogged = false;
        lastNexGroundBattleSnapshotAtMillis = -1L;
        latestHostGroundBattleSnapshot = null;
        nexGroundBattleCapture.reset();
        nexGroundBattleReplica.reset();
        lastNexCovertActionSyncMillis = 0L;
        nexCovertActionAuthorityTick = 0L;
        nexCovertActionWarningLogged = false;
        nexCovertActionReadyLogged = false;
        lastNexCovertActionSnapshotAtMillis = -1L;
        latestHostCovertActionSnapshot = null;
        nexCovertActionCapture.reset();
        nexCovertActionReplica.reset();
    }

    private void send(CoopMessages.Message message) { service.send(message); }
    private long now() { return clock.getAsLong(); }
    private boolean isHost() { return service.role() == CoopConnectionRole.HOST; }
    private boolean isGuest() { return service.role() == CoopConnectionRole.GUEST; }
    private boolean isActive() {
        return session.handshakeValidated() && session.seedLong() != null && session.sessionId() != null;
    }
}
