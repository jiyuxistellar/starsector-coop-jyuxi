package coop.save;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.handshake.CoopChecksum;
import coop.seed.CoopSeedSync;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import static coop.save.CoopGuestSnapshotRecoveryExecutor.Status.*;

/** One guest's saved fleet, transferred explicitly by the room host outside the live session. */
public final class CoopOfflineFleetArchive {
    public static final String IMPORT_FILE = "coop_fleet_recovery.txt";
    public static final String RECOVERY_HOST = "coop.offlineFleetRecovery.host";
    private static final String FORMAT = "COOP_FLEET_ARCHIVE_1";
    private static final int MAX_BYTES = CoopGuestFleetImage.MAX_ARCHIVE_BYTES + 512;

    private final String host;
    private final String fingerprint;
    private final String snapshotBody;

    private CoopOfflineFleetArchive(String host, String fingerprint, String snapshotBody) {
        if (!validId(host) || fingerprint == null || !fingerprint.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("房主编号或星区指纹无效");
        this.host = host;
        this.fingerprint = fingerprint;
        this.snapshotBody = snapshotBody;
    }

    public static String exportFile(String playerId, boolean protectedCopy) {
        if (!validId(playerId)) throw new IllegalArgumentException("玩家编号无效");
        return "coop_fleet_" + CoopChecksum.sha256Text(playerId).substring(0, 24)
                + (protectedCopy ? "_protected.txt" : "_saved.txt");
    }

    public static CoopGuestSnapshot exportable(Map<String,Object> save,String player,boolean protectedCopy) {
        if (protectedCopy) return CoopGuestSnapshotStore.archived(save,player,true);
        var snapshot=CoopGuestSnapshotStore.lastComplete(save,player);
        return snapshot==null?CoopGuestSnapshotStore.lastWallet(save,player):snapshot;
    }

    public static String export(Map<String, Object> save, String player, boolean protectedCopy,
                                String seed, String fingerprint, long now) {
        String host = stored(save, CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID);
        String campaign = stored(save, CoopSeedSync.PERSISTENT_CAMPAIGN_ID);
        if (!validId(campaign) || !stored(save, RECOVERY_HOST).isEmpty())
            throw new IllegalArgumentException("需要房主的原战役存档");
        CoopGuestSnapshot snapshot = exportable(save,player,protectedCopy);
        if (snapshot == null) throw new IllegalArgumentException("找不到所选客机的存档归档");
        if (CoopGuestSnapshotStore.conflictsWithLatestAssets(save,snapshot))
            throw new IllegalArgumentException("所选归档与后续资产记录有冲突，请导出本人最近一次完整归档");
        var archive = new CoopOfflineFleetArchive(host, fingerprint, CoopGuestSnapshotStore.withLatestWallet(save,snapshot).encodeBody());
        var plan = archive.prepare(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, campaign),
                seed, fingerprint, now).plan();
        if (!plan.executable()) throw new IllegalArgumentException("所选归档与房主存档不一致");
        String material = archive.material();
        String result = FORMAT + "\n" + CoopChecksum.sha256Text(material) + "\n" + material;
        checkSize(result);
        return result;
    }

    public static CoopOfflineFleetArchive read(String text) {
        checkSize(text);
        String[] lines = text.split("\n", 5);
        if (lines.length != 5 || !FORMAT.equals(lines[0])
                || !CoopChecksum.sha256Text(lines[2] + "\n" + lines[3] + "\n" + lines[4]).equals(lines[1]))
            throw new IllegalArgumentException("归档格式或校验值不一致");
        return new CoopOfflineFleetArchive(lines[2], lines[3], lines[4]);
    }

    public String host() { return host; }

    public static String recoveredHost(Map<String, Object> save, String localPlayer) {
        return localPlayer != null && localPlayer.equals(stored(save, CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                ? stored(save, RECOVERY_HOST) : "";
    }

    public CoopGuestSnapshotRecoveryExecutor.Plan preview(Map<String, Object> save, String seed,
                                                          String worldFingerprint, long now) {
        return prepare(save, seed, worldFingerprint, now).plan();
    }

    public CoopGuestSnapshotRecoveryExecutor.Plan preview(SectorAPI sector,String seed,String worldFingerprint,long now) {
        var save=sector.getPersistentData();
        var ready=prepare(save,seed,worldFingerprint,now);
        if (ready.plan().status()==ALREADY_APPLIED
                && CoopGuestSnapshotRecoveryExecutor.reopenEmptyLegacyRestore(save,sector,ready.plan().snapshot()))
            ready=prepare(save,seed,worldFingerprint,now);
        return ready.plan();
    }

    public CoopGuestSnapshotRecoveryExecutor.Plan restore(Map<String, Object> save, String seed,
            String worldFingerprint, long now, String confirmedRecoveryId,
            CoopGuestSnapshotRecoveryExecutor.RecoveryApplier applier) {
        return restoreWithReview(save,seed,worldFingerprint,now,confirmedRecoveryId,snapshot->{applier.applyReplacement(snapshot);return "";});
    }

    public CoopGuestSnapshotRecoveryExecutor.Plan restoreWithReview(Map<String,Object> save,String seed,
            String worldFingerprint,long now,String confirmedRecoveryId,CoopGuestSnapshotRecoveryExecutor.ReviewedApplier applier) {
        Objects.requireNonNull(save, "save");
        Preparation ready = prepare(save, seed, worldFingerprint, now);
        var result = ready.plan();
        if (!result.executable()) return result;
        if (!result.recoveryId().equals(confirmedRecoveryId))
            return rejected(INVALID_PLAN, "所确认的归档已变化，请重新预览");
        result = CoopGuestSnapshotRecoveryExecutor.executeWithReview(result, ready.scratch(), ready.context(), applier);
        if (result.status()==REVIEW_REQUIRED)
            save.put(CoopGuestSnapshotRecoveryExecutor.PROGRESS_KEY,ready.scratch().get(CoopGuestSnapshotRecoveryExecutor.PROGRESS_KEY));
        if (result.status() == APPLIED) {
            var snapshot = result.snapshot();
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, snapshot.getPlayerId());
            save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, snapshot.getCampaignId());
            save.put(RECOVERY_HOST, host);
            save.put(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY,
                    ready.scratch().get(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY));
            save.put(CoopGuestSnapshotRecoveryExecutor.PROGRESS_KEY,
                    ready.scratch().get(CoopGuestSnapshotRecoveryExecutor.PROGRESS_KEY));
        }
        return result;
    }

    private record Preparation(CoopGuestSnapshotRecoveryExecutor.Plan plan,
            Map<String, Object> scratch, CoopGuestSnapshotRecoveryExecutor.Context context) { }

    private Preparation prepare(Map<String, Object> save, String seed, String worldFingerprint, long now) {
        if (!fingerprint.equals(worldFingerprint))
            return refused(SEED_MISMATCH, "星区指纹不一致，请载入与房主开局一致的战役");
        CoopGuestSnapshot snapshot;
        try {
            snapshot = CoopGuestSnapshot.decodeBody(snapshotBody);
        } catch (RuntimeException ex) {
            return refused(INVALID_ARCHIVE, "归档清单无法读取");
        }
        String owner = snapshot.getPlayerId();
        String campaign = snapshot.getCampaignId();
        String previousOwner = stored(save, CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID);
        String previousCampaign = stored(save, CoopSeedSync.PERSISTENT_CAMPAIGN_ID);
        String previousHost = stored(save, RECOVERY_HOST);
        if (!validId(owner) || host.equals(owner) || (!previousOwner.isEmpty() && !previousOwner.equals(owner)))
            return refused(PLAYER_MISMATCH, "归档属于其他玩家");
        if (!validId(campaign) || (!previousCampaign.isEmpty() && !previousCampaign.equals(campaign))
                || (!previousHost.isEmpty() && !previousHost.equals(host)))
            return refused(CAMPAIGN_MISMATCH, "归档属于其他房主或战役");
        if (!snapshot.getSeedString().equals(seed))
            return refused(SEED_MISMATCH, "游戏种子与归档不一致");
        if (!CoopGuestFleetImage.recoverable(snapshot))
            return refused(INVALID_PAYLOAD, "这份旧归档只有舰队概要");
        var context = new CoopGuestSnapshotRecoveryExecutor.Context(owner, campaign, seed, now);
        var scratch = new LinkedHashMap<String, Object>();
        scratch.put(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY,
                save.get(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY));
        scratch.put(CoopGuestSnapshotRecoveryExecutor.PROGRESS_KEY,
                save.get(CoopGuestSnapshotRecoveryExecutor.PROGRESS_KEY));
        scratch.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY, Map.of(owner, snapshot));
        return new Preparation(CoopGuestSnapshotRecoveryExecutor.prepare(scratch, context), scratch, context);
    }

    private static Preparation refused(CoopGuestSnapshotRecoveryExecutor.Status status, String detail) {
        return new Preparation(rejected(status, detail), Map.of(), null);
    }

    private static CoopGuestSnapshotRecoveryExecutor.Plan rejected(
            CoopGuestSnapshotRecoveryExecutor.Status status, String detail) {
        return new CoopGuestSnapshotRecoveryExecutor.Plan(status, "", null, detail);
    }

    private String material() { return host + "\n" + fingerprint + "\n" + snapshotBody; }

    private static String stored(Map<String, Object> save, String key) {
        Object value = save.get(key);
        return value instanceof String id ? id : "";
    }

    private static boolean validId(String id) {
        return id != null && !id.isBlank() && id.length() <= 160
                && id.equals(id.trim()) && id.chars().noneMatch(Character::isISOControl);
    }

    private static void checkSize(String text) {
        if (text == null || text.length() > MAX_BYTES
                || text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new IllegalArgumentException("归档大小超出上限");
    }
}
