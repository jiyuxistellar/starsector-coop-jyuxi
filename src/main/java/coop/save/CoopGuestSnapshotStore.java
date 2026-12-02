package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.util.CoopLog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Host-side disaster-recovery snapshots for every guest in the current campaign session.
 *
 * <p>The original {@link #PERSISTENT_KEY} is retained for saves written by older builds and older
 * tools that expect one guest snapshot. Multi-guest builds write the complete peer-indexed archive to
 * {@link #PERSISTENT_MAP_KEY} as well. The archive is deliberately write-only in this phase: it is
 * stored recovery material, not permission to rewrite a guest's campaign state during live play.
 *
 * <p>Snapshots are indexed by the <em>authenticated envelope sender</em>, and the ID inside the
 * snapshot must match that sender. A caller cannot overwrite another player's recovery record by
 * putting a different player ID in the body. Entries use insertion order for deterministic save
 * output; publishing an updated snapshot replaces only that player's entry.
 */
public final class CoopGuestSnapshotStore {

    /** Legacy sector persistent-data key; keep stable so old saves remain readable. */
    public static final String PERSISTENT_KEY = "coop.guestFleetSnapshot";
    /** New sector persistent-data key containing all current-session guest recovery snapshots. */
    public static final String PERSISTENT_MAP_KEY = "coop.guestFleetSnapshots.v2";
    public static final int ARCHIVE_FORMAT_VERSION = 2;

    private static final LinkedHashMap<String, CoopGuestSnapshot> latestByPlayer = new LinkedHashMap<>();
    private static String latestPlayerId;
    private static String currentSessionId;

    private CoopGuestSnapshotStore() {
    }

    /** Compatibility API for local tests/tools; production should pass the authenticated sender ID. */
    public static synchronized void publish(CoopGuestSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        publish(snapshot.getPlayerId(), snapshot);
    }

    /**
     * Host: record a snapshot under the peer proven by the message envelope.
     *
     * @throws IllegalArgumentException if the authenticated ID is blank or does not match the body
     */
    public static synchronized void publish(String authenticatedPlayerId, CoopGuestSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String playerId = normalize(authenticatedPlayerId);
        String bodyPlayerId = normalize(snapshot.getPlayerId());
        if (playerId.isEmpty()) {
            throw new IllegalArgumentException("authenticatedPlayerId must not be blank");
        }
        if (!playerId.equals(bodyPlayerId)) {
            throw new IllegalArgumentException("snapshot playerId does not match authenticated sender");
        }
        String snapshotSessionId = normalize(snapshot.getSessionId());
        if (snapshotSessionId.isEmpty()) {
            throw new IllegalArgumentException("snapshot sessionId must not be blank");
        }
        if (currentSessionId == null) {
            currentSessionId = snapshotSessionId;
        } else if (!currentSessionId.equals(snapshotSessionId)) {
            throw new IllegalArgumentException("snapshot sessionId does not match the store session");
        }
        latestByPlayer.put(playerId, snapshot);
        latestPlayerId = playerId;
    }

    /** Most recently published snapshot, retained for the legacy single-guest API. */
    public static synchronized CoopGuestSnapshot latest() {
        return latestPlayerId == null ? null : latestByPlayer.get(latestPlayerId);
    }

    /** The most recently received snapshot for one guest, or null if that guest has not reported. */
    public static synchronized CoopGuestSnapshot latest(String playerId) {
        String normalized = normalize(playerId);
        return normalized.isEmpty() ? null : latestByPlayer.get(normalized);
    }

    /** Immutable ordered copy of all known guest snapshots for the current in-memory session. */
    public static synchronized Map<String, CoopGuestSnapshot> snapshots() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(latestByPlayer));
    }

    /**
     * Pins the current campaign session. Entering a different session drops only in-memory recovery
     * snapshots from the previous session; data already written in the previous save is untouched.
     * Passing null/blank means no co-op session is active.
     */
    public static synchronized void bindSession(String sessionId) {
        String normalized = normalize(sessionId);
        String next = normalized.isEmpty() ? null : normalized;
        if (Objects.equals(currentSessionId, next)) {
            return;
        }
        latestByPlayer.clear();
        latestPlayerId = null;
        currentSessionId = next;
    }

    /**
     * Drops held snapshots on game/session teardown. Does not remove snapshot data already written
     * into a save; that copy remains the recovery point for that save.
     */
    public static synchronized void clear() {
        latestByPlayer.clear();
        latestPlayerId = null;
        currentSessionId = null;
    }

    /**
     * Writes every held guest snapshot plus the latest snapshot under the legacy key. If no new
     * snapshot has arrived, any recovery material already in the save remains untouched.
     *
     * @return true when at least one snapshot was written.
     */
    public static synchronized boolean writeInto(Map<String, Object> persistentData) {
        if (persistentData == null || latestByPlayer.isEmpty()) {
            return false;
        }
        LinkedHashMap<String, CoopGuestSnapshot> archive = new LinkedHashMap<>(latestByPlayer);
        persistentData.put(PERSISTENT_MAP_KEY, archive);
        CoopGuestSnapshot latest = latest();
        if (latest != null) {
            // Compatibility for pre-multi-guest readers; new recovery tooling should use MAP_KEY.
            persistentData.put(PERSISTENT_KEY, latest);
        }
        return true;
    }

    /** Engine-facing form for {@code CoopModPlugin.beforeGameSave()}. Never throws into a game save. */
    public static void writeIntoCurrentSector() {
        try {
            if (snapshots().isEmpty()) {
                return;
            }
            SectorAPI sector = Global.getSector();
            if (sector == null) {
                return;
            }
            if (writeInto(sector.getPersistentData())) {
                CoopLog.info(CoopGuestSnapshotStore.class, "Coop embedded " + snapshots().size()
                        + " guest recovery snapshot(s) in the host save under " + PERSISTENT_MAP_KEY
                        + " (legacy latest key retained): " + latest().summary());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(CoopGuestSnapshotStore.class,
                    "Failed to embed coop guest snapshots in the save", ex);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
