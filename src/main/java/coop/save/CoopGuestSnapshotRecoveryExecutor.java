package coop.save;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Fail-closed, idempotent execution boundary for restoring a guest-owned recovery snapshot.
 *
 * <p>This class deliberately does not contain Starsector engine mutation code. A production adapter
 * must first construct a complete replacement state off to the side, validate every referenced hull,
 * variant and cargo item, then apply the replacement idempotently. The executor validates identity and
 * payload shape, prevents the host from applying a guest's snapshot to the host fleet, and commits its
 * recovery ledger only after the adapter reports success. A failed adapter leaves the snapshot eligible
 * for a later retry.
 *
 * <p>The snapshot archive must already have been explicitly transferred to the recovering player's
 * local save. Merely finding a host-side archive is not a command to mutate the host campaign.
 */
public final class CoopGuestSnapshotRecoveryExecutor {
    public static final String LEDGER_KEY = "coop.guestSnapshotRecoveryLedger.v1";
    /** Per-player lifecycle journal, separate from the idempotency ledger. */
    public static final String PROGRESS_KEY = "coop.guestSnapshotRecoveryProgress.v1";
    public static final int MAX_CARGO_STACKS = 262_144;
    public static final int MAX_SHIPS = 8192;
    public static final int MAX_OFFICERS = 4096;
    private static final long ALLOWED_FUTURE_SKEW_MILLIS = 30_000L;

    public enum Status {
        READY,
        APPLIED,
        ALREADY_APPLIED,
        NO_SNAPSHOT,
        INVALID_ARCHIVE,
        PLAYER_MISMATCH,
        CAMPAIGN_MISMATCH,
        SEED_MISMATCH,
        UNSUPPORTED_FORMAT,
        INVALID_TIMESTAMP,
        INVALID_PAYLOAD,
        APPLY_FAILED,
        REVIEW_REQUIRED,
        INVALID_PLAN
    }

    /**
     * Durable lifecycle state. SNAPSHOT_RECEIVED means an authenticated/validated snapshot is
     * available in this player's local persistent data; it does not imply fleet mutation succeeded.
     */
    public enum Progress {
        NOT_RECEIVED,
        SNAPSHOT_RECEIVED,
        FLEET_STATE_RESTORED,
        RESTORE_NEEDS_REVIEW,
        RESTORE_FAILED,
        REJECTED
    }

    public record ProgressRecord(String playerId, String recoveryId, Progress progress,
                                 long updatedAtMillis, String detail) {
        public ProgressRecord {
            playerId = normalize(playerId);
            recoveryId = normalize(recoveryId);
            Objects.requireNonNull(progress, "progress");
            detail = normalize(detail);
        }
    }

    public record Context(String localPlayerId, String campaignId, String seedString, long nowMillis) {
        public Context {
            localPlayerId = normalize(localPlayerId);
            campaignId = normalize(campaignId);
            seedString = normalize(seedString);
        }
    }

    public record Plan(Status status, String recoveryId, CoopGuestSnapshot snapshot, String detail,
                       Progress progress) {
        public Plan {
            Objects.requireNonNull(status, "status");
            recoveryId = normalize(recoveryId);
            detail = normalize(detail);
            Objects.requireNonNull(progress, "progress");
        }
        /** Source-compatible constructor for previous callers and forged-plan validation tests. */
        public Plan(Status status, String recoveryId, CoopGuestSnapshot snapshot, String detail) {
            this(status, recoveryId, snapshot, detail, defaultProgress(status));
        }
        public boolean executable() {
            return status == Status.READY && snapshot != null && !recoveryId.isEmpty()
                    && progress == Progress.SNAPSHOT_RECEIVED;
        }
    }

    @FunctionalInterface
    public interface RecoveryApplier {
        /** Replace the local player's state idempotently with this validated snapshot, or throw. */
        void applyReplacement(CoopGuestSnapshot snapshot) throws Exception;
    }

    @FunctionalInterface
    public interface ReviewedApplier {
        String applyReplacement(CoopGuestSnapshot snapshot) throws Exception;
    }

    private CoopGuestSnapshotRecoveryExecutor() { }

    /**
     * Looks up the requested player's archive entry; only the legacy single-snapshot entry is used
     * as a fallback, and only if its embedded player identity matches the local player.
     */
    public static Plan prepare(Map<String, Object> persistentData, Context context) {
        Objects.requireNonNull(context, "context");
        if (context.localPlayerId().isEmpty() || context.campaignId().isEmpty()
                || context.seedString().isEmpty() || context.nowMillis() <= 0L) {
            return reject(Status.INVALID_PAYLOAD, "recovery context is missing local identity, campaign, seed, or clock");
        }
        if (persistentData == null) return reject(Status.NO_SNAPSHOT, "no local persistent data");

        Object archiveObject = persistentData.get(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY);
        CoopGuestSnapshot snapshot = null;
        if (archiveObject != null) {
            if (!(archiveObject instanceof Map<?, ?> archive)) {
                return reject(Status.INVALID_ARCHIVE, "multi-guest snapshot archive is not a map");
            }
            Object raw = archive.get(context.localPlayerId());
            if (raw != null && !(raw instanceof CoopGuestSnapshot)) {
                return reject(Status.INVALID_ARCHIVE, "archive entry has an unsupported object type");
            }
            snapshot = (CoopGuestSnapshot) raw;
        }
        if (snapshot == null) {
            Object legacy = persistentData.get(CoopGuestSnapshotStore.PERSISTENT_KEY);
            if (legacy != null && !(legacy instanceof CoopGuestSnapshot)) {
                return reject(Status.INVALID_ARCHIVE, "legacy snapshot has an unsupported object type");
            }
            if (legacy instanceof CoopGuestSnapshot candidate
                    && context.localPlayerId().equals(normalize(candidate.getPlayerId()))) {
                snapshot = candidate;
            }
        }
        if (snapshot == null) return reject(Status.NO_SNAPSHOT, "no snapshot belongs to the local player");
        if (!context.localPlayerId().equals(normalize(snapshot.getPlayerId()))) {
            return reject(Status.PLAYER_MISMATCH, "snapshot playerId does not match the local player");
        }
        if (snapshot.getFormatVersion() != CoopGuestSnapshot.FORMAT_VERSION) {
            return reject(Status.UNSUPPORTED_FORMAT, "snapshot format version is not supported");
        }
        if (!context.campaignId().equals(normalize(snapshot.getCampaignId()))) {
            return reject(Status.CAMPAIGN_MISMATCH, "snapshot belongs to a different or unidentified campaign");
        }
        if (!context.seedString().equals(normalize(snapshot.getSeedString()))) {
            return reject(Status.SEED_MISMATCH, "snapshot seed does not match the local campaign");
        }
        if (snapshot.getCapturedAtMillis() <= 0L
                || snapshot.getCapturedAtMillis() > context.nowMillis() + ALLOWED_FUTURE_SKEW_MILLIS) {
            return reject(Status.INVALID_TIMESTAMP, "snapshot timestamp is missing or implausibly in the future");
        }
        String validation = validatePayload(snapshot);
        if (!validation.isEmpty()) return reject(Status.INVALID_PAYLOAD, validation);

        String recoveryId = recoveryId(snapshot);
        Map<String, Long> ledger = readLedger(persistentData);
        if (ledger.containsKey(recoveryId)) {
            writeProgress(persistentData, context.localPlayerId(), recoveryId,
                    Progress.FLEET_STATE_RESTORED, context.nowMillis(),
                    "the snapshot is already recorded as restored");
            return new Plan(Status.ALREADY_APPLIED, recoveryId, snapshot,
                    "this exact snapshot has already been applied", Progress.FLEET_STATE_RESTORED);
        }
        writeProgress(persistentData, context.localPlayerId(), recoveryId,
                Progress.SNAPSHOT_RECEIVED, context.nowMillis(),
                "validated snapshot is available locally; fleet state is not yet confirmed restored");
        return new Plan(Status.READY, recoveryId, snapshot,
                "snapshot passed identity and payload checks; restore has not run", Progress.SNAPSHOT_RECEIVED);
    }

    /**
     * Executes a validated replacement once per recovery ID. The adapter must replace rather than
     * append, because process termination between applying state and committing the ledger can cause
     * a retry; the adapter's idempotency is the final defence against a half-finished process exit.
     */
    public static Plan execute(Plan proposedPlan, Map<String, Object> persistentData, Context context,
                               RecoveryApplier applier) {
        Objects.requireNonNull(applier, "applier");
        return executeWithReview(proposedPlan,persistentData,context,snapshot->{applier.applyReplacement(snapshot);return "";});
    }

    public static Plan executeWithReview(Plan proposedPlan, Map<String,Object> persistentData, Context context,
                                         ReviewedApplier applier) {
        Objects.requireNonNull(proposedPlan, "proposedPlan");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(applier, "applier");
        if (!proposedPlan.executable()) return proposedPlan;
        if (persistentData == null) {
            return new Plan(Status.APPLY_FAILED, proposedPlan.recoveryId(), proposedPlan.snapshot(),
                    "cannot commit recovery ledger without local persistent data", Progress.RESTORE_FAILED);
        }

        // Plan is a public value object and can be stale or manually constructed by any caller.
        // Revalidate it against the current local archive at the mutation boundary; do not rely on
        // callers remembering to invoke prepare() first. Apply the freshly validated archive object,
        // not a potentially changed snapshot reference carried by a stale plan.
        String suppliedSnapshotId;
        try {
            suppliedSnapshotId = recoveryId(proposedPlan.snapshot());
        } catch (RuntimeException ex) {
            return new Plan(Status.INVALID_PLAN, proposedPlan.recoveryId(), null,
                    "proposed plan snapshot could not be fingerprinted", Progress.REJECTED);
        }
        if (!suppliedSnapshotId.equals(proposedPlan.recoveryId())) {
            return new Plan(Status.INVALID_PLAN, proposedPlan.recoveryId(), null,
                    "proposed plan recovery ID does not match its snapshot");
        }
        Plan reviewed = prepare(persistentData, context);
        if (reviewed.status() == Status.ALREADY_APPLIED) {
            return reviewed;
        }
        if (reviewed.status() != Status.READY) {
            return reviewed;
        }
        if (!reviewed.recoveryId().equals(proposedPlan.recoveryId())) {
            // Reject the stale plan, but do not mark the newly archived snapshot as rejected: it may
            // be perfectly valid and should remain in SNAPSHOT_RECEIVED state for a fresh plan.
            return new Plan(Status.INVALID_PLAN, proposedPlan.recoveryId(), reviewed.snapshot(),
                    "proposed plan no longer matches the locally archived snapshot", Progress.REJECTED);
        }

        Map<String, Long> ledger = readLedger(persistentData);
        if (ledger.containsKey(reviewed.recoveryId())) {
            return new Plan(Status.ALREADY_APPLIED, reviewed.recoveryId(), reviewed.snapshot(),
                    "this recovery ID was committed by another execution");
        }
        try {
            String unresolved=applier.applyReplacement(reviewed.snapshot());
            if (!unresolved.isBlank()) {
                writeProgress(persistentData,context.localPlayerId(),reviewed.recoveryId(),Progress.RESTORE_NEEDS_REVIEW,
                        context.nowMillis(),unresolved);
                return new Plan(Status.REVIEW_REQUIRED,reviewed.recoveryId(),reviewed.snapshot(),unresolved);
            }
            ledger.put(reviewed.recoveryId(), context.nowMillis());
            persistentData.put(LEDGER_KEY, ledger);
            writeProgress(persistentData, context.localPlayerId(), reviewed.recoveryId(),
                    Progress.FLEET_STATE_RESTORED, context.nowMillis(),
                    "replacement applied and recovery ledger committed");
            return new Plan(Status.APPLIED, reviewed.recoveryId(), reviewed.snapshot(),
                    "replacement applied and ledger committed", Progress.FLEET_STATE_RESTORED);
        } catch (Exception | LinkageError ex) {
            writeProgress(persistentData, context.localPlayerId(), reviewed.recoveryId(),
                    Progress.RESTORE_FAILED, context.nowMillis(),
                    "recovery adapter failed: " + ex.getClass().getSimpleName());
            return new Plan(Status.APPLY_FAILED, reviewed.recoveryId(), reviewed.snapshot(),
                    "recovery adapter failed: " + ex.getClass().getSimpleName(), Progress.RESTORE_FAILED);
        }
    }

    /** Reads the last persisted recovery lifecycle state for one player only. */
    public static ProgressRecord progressFor(Map<String, Object> persistentData, String playerId) {
        String player = normalize(playerId);
        if (persistentData == null || player.isEmpty()) {
            return new ProgressRecord(player, "", Progress.NOT_RECEIVED, 0L, "no local recovery record");
        }
        Object raw = persistentData.get(PROGRESS_KEY);
        if (!(raw instanceof Map<?, ?> records)) {
            return new ProgressRecord(player, "", Progress.NOT_RECEIVED, 0L, "no local recovery record");
        }
        Object entryObject = records.get(player);
        if (!(entryObject instanceof Map<?, ?> entry)) {
            return new ProgressRecord(player, "", Progress.NOT_RECEIVED, 0L, "no local recovery record");
        }
        String recoveryId = entry.get("recoveryId") instanceof String s ? s : "";
        String state = entry.get("progress") instanceof String s ? s : "";
        long updatedAt = entry.get("updatedAtMillis") instanceof Number n ? n.longValue() : 0L;
        String detail = entry.get("detail") instanceof String s ? s : "";
        Progress progress;
        try {
            progress = Progress.valueOf(state);
        } catch (IllegalArgumentException ex) {
            progress = Progress.REJECTED;
        }
        return new ProgressRecord(player, recoveryId, progress, updatedAt, detail);
    }

    private static Progress defaultProgress(Status status) {
        if (status == Status.READY) return Progress.SNAPSHOT_RECEIVED;
        if (status == Status.APPLIED || status == Status.ALREADY_APPLIED) return Progress.FLEET_STATE_RESTORED;
        if (status == Status.APPLY_FAILED) return Progress.RESTORE_FAILED;
        if (status == Status.REVIEW_REQUIRED) return Progress.RESTORE_NEEDS_REVIEW;
        if (status == Status.NO_SNAPSHOT) return Progress.NOT_RECEIVED;
        return Progress.REJECTED;
    }

    public static boolean reopenEmptyLegacyRestore(Map<String,Object> recovery,com.fs.starfarer.api.campaign.SectorAPI sector,
                                                   CoopGuestSnapshot snapshot) {
        var ledger=readLedger(recovery);
        if (ledger.isEmpty()) return false;
        String id=recoveryId(snapshot);
        if (!ledger.containsKey(id) || !CoopGuestFleetImage.missedLegacyRestore(sector,snapshot)) return false;
        ledger.remove(id);
        recovery.put(LEDGER_KEY,ledger);
        return true;
    }

    private static void writeProgress(Map<String, Object> persistentData, String playerId, String recoveryId,
                                      Progress progress, long nowMillis, String detail) {
        if (persistentData == null || normalize(playerId).isEmpty()) return;
        LinkedHashMap<String, Object> byPlayer = new LinkedHashMap<>();
        Object existing = persistentData.get(PROGRESS_KEY);
        if (existing instanceof Map<?, ?> records) {
            for (Map.Entry<?, ?> entry : records.entrySet()) {
                if (entry.getKey() instanceof String key) byPlayer.put(key, entry.getValue());
            }
        }
        LinkedHashMap<String, Object> record = new LinkedHashMap<>();
        record.put("recoveryId", normalize(recoveryId));
        record.put("progress", progress.name());
        record.put("updatedAtMillis", nowMillis);
        record.put("detail", normalize(detail));
        byPlayer.put(normalize(playerId), record);
        persistentData.put(PROGRESS_KEY, byPlayer);
    }

    private static String validatePayload(CoopGuestSnapshot snapshot) {
        if (!Double.isFinite(snapshot.getCredits()) || snapshot.getCredits() < 0d) return "credits must be finite and non-negative";
        List<CoopGuestSnapshot.CargoStack> cargo = snapshot.getCargo();
        List<CoopGuestSnapshot.Ship> ships = snapshot.getShips();
        List<CoopGuestSnapshot.Officer> officers = snapshot.getOfficers();
        if (cargo == null || ships == null || officers == null) return "snapshot collection is null";
        if (cargo.size() > MAX_CARGO_STACKS) return "too many cargo stacks";
        if (ships.size() > MAX_SHIPS) return "too many ships";
        if (officers.size() > MAX_OFFICERS) return "too many officers";
        for (CoopGuestSnapshot.CargoStack stack : cargo) {
            if (stack == null || normalize(stack.getType()).isEmpty() || normalize(stack.getId()).isEmpty()
                    || !Double.isFinite(stack.getQuantity()) || stack.getQuantity() < 0d) {
                return "invalid cargo stack";
            }
        }
        boolean needsRefit = false;
        for (CoopGuestSnapshot.Ship ship : ships) {
            if (ship == null || normalize(ship.getHullId()).isEmpty() || ship.getVariantId() == null) {
                return "ship is missing hullId or variantId";
            }
            if (normalize(ship.getVariantId()).isEmpty()) {
                if (!ship.getVariantId().isEmpty()) return "invalid variantId";
                needsRefit = true;
            }
            if (!Float.isFinite(ship.getCr()) || ship.getCr() < 0f || ship.getCr() > 1.5f
                    || !Float.isFinite(ship.getHullFraction()) || ship.getHullFraction() < 0f
                    || ship.getHullFraction() > 1f) {
                return "ship condition is outside accepted bounds";
            }
        }
        if (needsRefit && !CoopGuestFleetImage.provesPrivateRefits(snapshot)) {
            return "missing variantId without a matching complete private refit";
        }
        for (CoopGuestSnapshot.Officer officer : officers) {
            if (officer == null || normalize(officer.getName()).isEmpty() || officer.getLevel() < 0
                    || officer.getLevel() > 100) return "invalid officer entry";
        }
        return "";
    }

    private static String recoveryId(CoopGuestSnapshot snapshot) {
        String material = snapshot.getFormatVersion() + "|" + snapshot.getPlayerId() + "|"
                + snapshot.getCampaignId() + "|" + snapshot.getSeedString() + "|"
                + snapshot.getCapturedAtMillis() + "|" + snapshot.encodeBody();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 not available", impossible);
        }
    }

    private static Map<String, Long> readLedger(Map<String, Object> data) {
        Object raw = data.get(LEDGER_KEY);
        if (raw instanceof Map<?, ?> map) {
            LinkedHashMap<String, Long> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String key && entry.getValue() instanceof Number n) {
                    copy.put(key, n.longValue());
                }
            }
            return copy;
        }
        if (raw != null) return new LinkedHashMap<>();
        return new LinkedHashMap<>();
    }

    private static Plan reject(Status status, String detail) {
        return new Plan(status, "", null, detail);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
