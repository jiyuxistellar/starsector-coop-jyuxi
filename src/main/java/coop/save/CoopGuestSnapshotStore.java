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
 * {@link #PERSISTENT_MAP_KEY} as well. The recovery UI selects a saved archive for the authenticated guest before a local replacement.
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
    public static final String PINNED_KEY = "coop.guestFleetSnapshots.protected.v1";
    private static final String LAST_COMPLETE_KEY = "coop.guestSnapshots.lastComplete.v1";
    private static final String LAST_WALLET_KEY = "coop.guestSnapshots.lastWallet.v1";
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
        LinkedHashMap<String, CoopGuestSnapshot> archive = savedMap(persistentData.get(PERSISTENT_MAP_KEY));
        if (persistentData.get(PERSISTENT_KEY) instanceof CoopGuestSnapshot legacy && !normalize(legacy.getPlayerId()).isEmpty())
            archive.putIfAbsent(legacy.getPlayerId(), legacy);
        LinkedHashMap<String, CoopGuestSnapshot> pinned = savedMap(persistentData.get(PINNED_KEY));
        var lastComplete = savedMap(persistentData.get(LAST_COMPLETE_KEY));
        CoopGuestSnapshot selected = null;
        for (var entry : latestByPlayer.entrySet()) {
            var id = entry.getKey();
            var fresh = entry.getValue();
            if (!id.equals(fresh.getPlayerId()) || !CoopDebrisFence.accepts(persistentData,fresh)) continue;
            CoopGuestSnapshot previous = archive.get(id);
            if (previous != null && !previous.getShips().isEmpty()) {
                CoopGuestSnapshot protectedCopy = pinned.get(id);
                if (protectedCopy == null || protectedCopy.getFleetImage().isEmpty() && !previous.getFleetImage().isEmpty())
                    pinned.put(id, previous);
            }
            if (!sameCampaign(lastComplete.get(id),fresh)) lastComplete.remove(id);
            if (!lastComplete.containsKey(id) && sameCampaign(previous,fresh) && !previous.getFleetImage().isEmpty()) {
                lastComplete.put(id, previous);
            }
            // An ordinary save may still publish a summary, but must not expose a
            // rejected full image in the current or legacy slot while keeping a
            // conflicting version as lastComplete.
            if (!keepComplete(persistentData,lastComplete,fresh)
                    && (!fresh.getFleetImage().isEmpty() || CoopDebrisFence.tracked(persistentData,id))) continue;
            archive.put(id, fresh);
            if (selected == null || id.equals(latestPlayerId)) selected = fresh;
        }
        if (selected == null) return false;
        persistentData.put(PINNED_KEY, pinned);
        persistentData.put(LAST_COMPLETE_KEY, lastComplete);
        persistentData.put(PERSISTENT_MAP_KEY, archive);
        // Compatibility for pre-multi-guest readers. Never publish a rejected owner in this slot.
        persistentData.put(PERSISTENT_KEY, selected);
        return true;
    }

    private static LinkedHashMap<String, CoopGuestSnapshot> savedMap(Object raw) {
        LinkedHashMap<String, CoopGuestSnapshot> copy = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> entries) entries.forEach((id, snapshot) -> {
            if (id instanceof String key && snapshot instanceof CoopGuestSnapshot value
                    && key.equals(value.getPlayerId())) copy.put(key, value);
        });
        return copy;
    }

    public static CoopGuestSnapshot archived(Map<String,Object> data, String player, boolean pinned) {
        if (data == null || normalize(player).isEmpty()) return null;
        Object raw = data.get(pinned ? PINNED_KEY : PERSISTENT_MAP_KEY);
        if (raw instanceof Map<?,?> entries && entries.get(player) instanceof CoopGuestSnapshot found
                && player.equals(found.getPlayerId())) return found;
        return !pinned && data.get(PERSISTENT_KEY) instanceof CoopGuestSnapshot legacy
                && player.equals(legacy.getPlayerId()) ? legacy : null;
    }

    private static boolean sameCampaign(CoopGuestSnapshot stored, CoopGuestSnapshot current) {
        return stored != null && java.util.Objects.equals(stored.getCampaignId(), current.getCampaignId())
                && java.util.Objects.equals(stored.getSeedString(), current.getSeedString());
    }

    public static synchronized boolean rememberComplete(Map<String,Object> data,CoopGuestSnapshot snapshot) {
        if (!CoopDebrisFence.accepts(data,snapshot)) return false;
        if (!saveComplete(data,snapshot)) return false;
        return CoopDebrisFence.confirmUpload(data,snapshot);
    }

    static synchronized boolean canCommitCheckout(Map<String,Object> data,CoopGuestSnapshot source,CoopGuestSnapshot next) {
        var owner=source.getPlayerId();
        var live=latestByPlayer.get(owner);
        return source==lastComplete(data,owner) && owner.equals(next.getPlayerId()) && sameCampaign(source,next)
                && (live==null || CoopDebrisArchive.fingerprint(live).equals(CoopDebrisArchive.fingerprint(source)))
                && CoopDebrisFence.accepts(data,source)
                && keepComplete(data,savedMap(data.get(LAST_COMPLETE_KEY)),next);
    }

    /** Only for the verified native order. The host never promotes an unapproved purchase. */
    static synchronized boolean commitCheckout(Map<String,Object> data,CoopGuestSnapshot source,CoopGuestSnapshot next) {
        if (!canCommitCheckout(data,source,next)) return false;
        // STOCK already records the physical sale. Stage only the five copy-on-write
        // archive slots. A failed publication must leave that receipt retryable
        // against its exact source, without ever visiting the shelf a second time.
        var staged=new LinkedHashMap<>(data);
        if (!saveComplete(staged,next)) return false;
        String owner=next.getPlayerId();
        var current=savedMap(data.get(PERSISTENT_MAP_KEY));
        current.put(owner,next);
        staged.put(PERSISTENT_MAP_KEY,current);
        if (data.get(PERSISTENT_KEY) instanceof CoopGuestSnapshot legacy
                && owner.equals(legacy.getPlayerId())) staged.put(PERSISTENT_KEY,next);
        if (!CoopDebrisFence.confirmCheckout(staged,next,source)) return false;
        var prior=new LinkedHashMap<String,Object>();
        var live=latestByPlayer.get(owner);
        boolean committed=false;
        try {
            for (String key : java.util.List.of(PERSISTENT_MAP_KEY,PERSISTENT_KEY,CoopDebrisFence.UPLOADS,
                    CoopDebrisFence.CONFIRMED,LAST_COMPLETE_KEY)) {
                if (data.get(key)==staged.get(key)) continue;
                prior.put(key,data.get(key));
                data.put(key,staged.get(key));
                if (data.get(key)!=staged.get(key)) return false;
            }
            latestByPlayer.remove(owner);
            committed=CoopDebrisFence.confirmedImage(data,next);
            if (committed && owner.equals(latestPlayerId)) latestPlayerId=null;
            return committed;
        } finally {
            if (!committed) {
                if (live!=null) latestByPlayer.putIfAbsent(owner,live);
                prior.forEach((key,old)->{
                    if (data.get(key)==staged.get(key)) {
                        if (old==null) data.remove(key);
                        else data.put(key,old);
                    }
                });
            }
        }
    }

    /** Refuse to discard a more recent, unpublished owner image when taking the reservation. */
    public static synchronized boolean freezeDebris(Map<String,Object> data, CoopGuestSnapshot source) {
        var owner = source.getPlayerId();
        var live = latestByPlayer.get(owner);
        if (live != null && !CoopDebrisArchive.fingerprint(live).equals(CoopDebrisArchive.fingerprint(source))) return false;
        if (CoopDebrisFence.busy(data,owner) || !CoopDebrisFence.accepts(data,source)
                || !saveComplete(data,source)) return false;
        latestByPlayer.remove(owner);
        if (owner.equals(latestPlayerId)) latestPlayerId = null;
        return true;
    }

    public static synchronized boolean postDebris(Map<String,Object> data,String id,String ticket,String from,
                                                   CoopGuestSnapshot next,boolean promote) {
        if (!CoopDebrisFence.matches(data,id,ticket,from,next,promote)) return false;
        if (!promote) return saveComplete(data,next);
        var archive = savedMap(data.get(PERSISTENT_MAP_KEY));
        archive.put(next.getPlayerId(),next);
        data.put(PERSISTENT_MAP_KEY,archive);
        if (data.get(PERSISTENT_MAP_KEY)!=archive) return false;
        if (!(data.get(PERSISTENT_KEY) instanceof CoopGuestSnapshot legacy)
                || next.getPlayerId().equals(legacy.getPlayerId())) {
            data.put(PERSISTENT_KEY,next);
            if (data.get(PERSISTENT_KEY)!=next) return false;
        }
        return true;
    }

    private static boolean saveComplete(Map<String,Object> data,CoopGuestSnapshot snapshot) {
        var saved=savedMap(data.get(LAST_COMPLETE_KEY));
        String player=snapshot.getPlayerId();
        if (!saved.containsKey(player)) {
            var previous=archived(data,player,false);
            if (sameCampaign(previous,snapshot) && !previous.getFleetImage().isEmpty()) saved.put(player,previous);
        }
        if (!keepComplete(data,saved,snapshot)) return false;
        data.put(LAST_COMPLETE_KEY,saved);
        return data.get(LAST_COMPLETE_KEY)==saved;
    }

    private static boolean keepComplete(Map<String,Object> data,Map<String,CoopGuestSnapshot> saved,CoopGuestSnapshot snapshot) {
        if (snapshot.getFleetImage().isEmpty()) return false;
        String player=snapshot.getPlayerId();
        var known=saved.get(player);
        if (sameCampaign(known,snapshot) && !CoopGuestFleetImage.preservesAssetHistory(known,snapshot)) return false;
        var previousWallet=lastWallet(data,player);
        if (sameCampaign(previousWallet,snapshot)) {
            var previous=CoopGuestWalletImage.read(previousWallet);
            var candidate=CoopGuestFleetImage.completeWallet(snapshot);
            var prior=CoopGuestFleetImage.completeWallet(known);
            if (previous!=null && CoopGuestWalletImage.preserves(prior,previous)
                    && !CoopGuestWalletImage.preserves(previous,candidate) && !CoopGuestWalletImage.preserves(candidate,previous))
                return false;
        }
        saved.put(player,snapshot);
        return true;
    }

    public static CoopGuestSnapshot lastComplete(Map<String, Object> data, String player) {
        var current = archived(data,player,false);
        if (data.get(LAST_COMPLETE_KEY) instanceof Map<?,?> entries && entries.get(player) instanceof CoopGuestSnapshot copy
                && player.equals(copy.getPlayerId()) && !copy.getFleetImage().isEmpty()
                && (current==null || sameCampaign(copy,current))) return copy;
        if (current==null || !current.getFleetImage().isEmpty()) return current;
        var pinned = archived(data, player, true);
        return sameCampaign(pinned, current) && !pinned.getFleetImage().isEmpty() ? pinned : null;
    }

    public static boolean rememberWallet(Map<String,Object> data,CoopGuestSnapshot snapshot) {
        if (CoopDebrisFence.busy(data,snapshot.getPlayerId())) return false;
        var incoming=CoopGuestWalletImage.read(snapshot);
        if (incoming==null || incoming.time()!=snapshot.getCapturedAtMillis() || incoming.balance()!=snapshot.getCredits()) return false;
        String owner=snapshot.getPlayerId();
        var entries=savedMap(data.get(LAST_WALLET_KEY));
        var complete=lastComplete(data,owner);
        var canonical=sameCampaign(complete,snapshot)?CoopGuestFleetImage.completeWallet(complete):null;
        if (canonical!=null && !CoopGuestWalletImage.preserves(canonical,incoming)) return false;
        var previous=entries.get(owner);
        if (sameCampaign(previous,snapshot)) {
            var old=CoopGuestWalletImage.read(previous);
            if (old!=null && CoopGuestWalletImage.preserves(canonical,old) && !CoopGuestWalletImage.preserves(old,incoming)) return false;
        }
        entries.put(owner,CoopGuestWalletImage.onlyWallet(snapshot));
        data.put(LAST_WALLET_KEY,entries);
        return true;
    }

    public static CoopGuestSnapshot lastWallet(Map<String,Object> data,String player) {
        if (!(data.get(LAST_WALLET_KEY) instanceof Map<?,?> rows)
                || !(rows.get(player) instanceof CoopGuestSnapshot entry) || !player.equals(entry.getPlayerId())) return null;
        return entry;
    }

    public static CoopGuestSnapshot withLatestWallet(Map<String,Object> data,CoopGuestSnapshot archive) {
        var wallet=lastWallet(data,archive.getPlayerId());
        if (!sameCampaign(wallet,archive)) return archive;
        if (archive.getFleetImage().isEmpty()) return archive;
        var income=CoopGuestWalletImage.read(wallet);
        var baseline=CoopGuestFleetImage.completeWallet(archive);
        if (baseline==null || !CoopGuestWalletImage.preserves(baseline,income)) return archive;
        var copy=CoopGuestSnapshot.decodeBody(archive.encodeBody());
        copy.setWalletImage(wallet.getWalletImage());
        return copy;
    }

    public static boolean admitsSave(Map<String,Object> data,CoopGuestSnapshot image) {
        return saveConflict(data,image).isEmpty();
    }

    public static String saveConflict(Map<String,Object> data,CoopGuestSnapshot image) {
        if (!CoopDebrisFence.accepts(data,image)) return "debrisFence";
        var prior=lastComplete(data,image.getPlayerId());
        if (image.getFleetImage().isEmpty()) {
            if (sameCampaign(prior,image)) return "missingFleetImage";
            return conflictsWithLatestAssets(data,image)?"latestAssets":"";
        }
        if (CoopGuestFleetImage.completeWallet(image)==null) return "invalidWallet";
        return sameCampaign(prior,image)?CoopGuestFleetImage.assetHistoryConflict(prior,image):"";
    }

    public static boolean conflictsWithLatestAssets(Map<String,Object> data,CoopGuestSnapshot archive) {
        if (!CoopDebrisFence.accepts(data,archive)) return true;
        String owner=archive.getPlayerId();
        var complete=lastComplete(data,owner);
        if (CoopGuestFleetImage.conflictsWithCompleteArchive(complete,archive)) return true;
        var savedWallet=lastWallet(data,owner);
        if (!sameCampaign(savedWallet,archive) || !archive.getFleetImage().isEmpty()) return false;
        var newest=CoopGuestWalletImage.read(savedWallet);
        var selected=CoopGuestWalletImage.read(archive);
        var baseline=sameCampaign(complete,archive)?CoopGuestFleetImage.completeWallet(complete):null;
        return newest!=null && selected!=null && CoopGuestWalletImage.preserves(baseline,newest)
                && !CoopGuestWalletImage.preserves(newest,selected);
    }

    public static Map<String, CoopGuestSnapshot> savedPlayers(Map<String, Object> data, boolean pinned) {
        var snapshots = savedMap(data.get(pinned ? PINNED_KEY : PERSISTENT_MAP_KEY));
        if (!pinned) savedMap(data.get(LAST_WALLET_KEY)).forEach(snapshots::putIfAbsent);
        if (!pinned && data.get(PERSISTENT_KEY) instanceof CoopGuestSnapshot legacy
                && !normalize(legacy.getPlayerId()).isEmpty()) snapshots.putIfAbsent(legacy.getPlayerId(), legacy);
        return Collections.unmodifiableMap(snapshots);
    }

    public static void protect(Map<String,Object> data, String player, CoopGuestSnapshot saved) {
        if (saved == null || !player.equals(saved.getPlayerId()) || archived(data, player, false) != saved)
            throw new IllegalArgumentException("Archive selection changed");
        var pinned = savedMap(data.get(PINNED_KEY));
        pinned.put(player, saved);
        data.put(PINNED_KEY, pinned);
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
