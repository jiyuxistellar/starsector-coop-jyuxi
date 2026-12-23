package coop.save;

import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.save.CoopGuestSnapshotRecoveryExecutor.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopOfflineFleetArchiveTest {
    private static final String SEED = "MN-123";
    private static final String FINGERPRINT = "a".repeat(64);
    private static final long NOW = 10_000L;

    @Test
    void freshWorldCanRestoreAnySingleGuestAndAllEstablishedSeatsStayIsolated() {
        var host = host();
        for (int seat = 1; seat <= 3; seat++) {
            String owner = "guest-" + seat;
            var copy = archive(host, owner, false);
            var fresh = new LinkedHashMap<String, Object>();
            var preview = copy.preview(fresh, SEED, FINGERPRINT, NOW);
            assertTrue(preview.executable());
            assertEquals(owner, preview.snapshot().getPlayerId());
            assertTrue(fresh.isEmpty());
            assertEquals(APPLIED, copy.restore(fresh, SEED, FINGERPRINT, NOW, preview.recoveryId(),
                    restored -> assertEquals(owner, restored.getPlayerId())).status());
            assertEquals(owner, fresh.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
            assertEquals("room", fresh.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID));
            assertEquals("host", CoopOfflineFleetArchive.recoveredHost(fresh, owner));
            assertEquals(ALREADY_APPLIED, copy.restore(fresh, SEED, FINGERPRINT, NOW, preview.recoveryId(),
                    ignored -> fail("replay")).status());
            assertFalse(fresh.containsKey(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY));
            assertEquals(PLAYER_MISMATCH, copy.preview(host, SEED, FINGERPRINT, NOW).status());
            for (int other = 1; other <= 3; other++) {
                if (other == seat) continue;
                assertEquals(PLAYER_MISMATCH,
                        archive(host, "guest-" + other, false).preview(fresh, SEED, FINGERPRINT, NOW).status());
                assertEquals("", CoopOfflineFleetArchive.recoveredHost(fresh, "guest-" + other));
            }
        }
    }

    @Test
    void protectsSeedCampaignPreviewAndSuccessCommit() {
        var copy = archive(host(), "guest-1", false);
        var guest = new LinkedHashMap<String, Object>();
        assertEquals(SEED_MISMATCH, copy.preview(guest, SEED, "b".repeat(64), NOW).status());
        assertEquals(SEED_MISMATCH, copy.preview(guest, "other", FINGERPRINT, NOW).status());
        assertEquals(CAMPAIGN_MISMATCH, copy.preview(Map.of(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "other"),
                SEED, FINGERPRINT, NOW).status());
        assertEquals(CAMPAIGN_MISMATCH, copy.preview(Map.of(CoopOfflineFleetArchive.RECOVERY_HOST, "other"),
                SEED, FINGERPRINT, NOW).status());
        var preview = copy.preview(guest, SEED, FINGERPRINT, NOW);
        AtomicInteger attempts = new AtomicInteger();
        assertEquals(INVALID_PLAN, copy.restore(guest, SEED, FINGERPRINT, NOW, "stale",
                ignored -> fail("unconfirmed restore")).status());
        assertEquals(APPLY_FAILED, copy.restore(guest, SEED, FINGERPRINT, NOW, preview.recoveryId(),
                ignored -> { attempts.incrementAndGet(); throw new IllegalStateException("failed apply"); }).status());
        assertTrue(guest.isEmpty());
        assertEquals(APPLIED, copy.restore(guest, SEED, FINGERPRINT, NOW, preview.recoveryId(),
                ignored -> attempts.incrementAndGet()).status());
        assertEquals(2, attempts.get());
    }

    @Test
    void exportsSelectedProtectedVersionAndRejectsCorruptionOrUnknownOwner() {
        var host = host();
        host.put(CoopGuestSnapshotStore.PINNED_KEY, Map.of("guest-2", snapshot("guest-2", NOW - 2)));
        var protectedCopy = archive(host, "guest-2", true).preview(Map.of(), SEED, FINGERPRINT, NOW);
        assertEquals(NOW - 2, protectedCopy.snapshot().getCapturedAtMillis());
        String text = CoopOfflineFleetArchive.export(host, "guest-2", true, SEED, FINGERPRINT, NOW);
        assertThrows(IllegalArgumentException.class, () -> CoopOfflineFleetArchive.read(text + "!"));
        assertThrows(IllegalArgumentException.class, () -> CoopOfflineFleetArchive.read(text.replace("host", "other")));
        assertThrows(IllegalArgumentException.class, () -> archive(host, "guest-3", true));
        assertThrows(IllegalArgumentException.class, () -> archive(host, "host", false));
        assertNotEquals(CoopOfflineFleetArchive.exportFile("guest-1", false),
                CoopOfflineFleetArchive.exportFile("guest-2", false));
    }

    @Test void manualFleetRecoveryCanReadTheSameArchivePastTheOldEightMiBLimit() {
        var saved=host();
        var guest=snapshot("guest-1",NOW-1);
        guest.setFleetImage("A".repeat(8*1024*1024+1));
        saved.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,Map.of("guest-1",guest));
        String text=CoopOfflineFleetArchive.export(saved,"guest-1",false,SEED,FINGERPRINT,NOW);
        assertTrue(text.length()>8*1024*1024);
        var preview=CoopOfflineFleetArchive.read(text).preview(Map.of(),SEED,FINGERPRINT,NOW);
        assertTrue(preview.executable());
        assertEquals(guest.getFleetImage().length(),preview.snapshot().getFleetImage().length());
    }

    private static CoopOfflineFleetArchive archive(Map<String, Object> host, String player, boolean pinned) {
        return CoopOfflineFleetArchive.read(CoopOfflineFleetArchive.export(host, player, pinned, SEED, FINGERPRINT, NOW));
    }

    private static Map<String, Object> host() {
        var host = new LinkedHashMap<String, Object>();
        host.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "host");
        host.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "room");
        host.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY, Map.of(
                "guest-1", snapshot("guest-1", NOW - 1),
                "guest-2", snapshot("guest-2", NOW - 1),
                "guest-3", snapshot("guest-3", NOW - 1)));
        return host;
    }

    private static CoopGuestSnapshot snapshot(String player, long time) {
        var snapshot = new CoopGuestSnapshot();
        snapshot.setPlayerId(player);
        snapshot.setPlayerName("客机 " + player);
        snapshot.setCampaignId("room");
        snapshot.setSeedString(SEED);
        snapshot.setCapturedAtMillis(time);
        snapshot.setFleetImage("fixture");
        return snapshot;
    }
}
