package coop.save;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CoopGuestSnapshotRecoveryExecutorTest {
    private static final long NOW = 10_000_000L;

    @Test
    void requiresTheLocalPlayersOwnSnapshotAndMatchingCampaignSeed() {
        Map<String, Object> data = archive(snapshot("player-a", "campaign-1", "seed-1", NOW - 1_000L));
        var ready = prepare(data, "player-a", "campaign-1", "seed-1");
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.READY, ready.status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.SNAPSHOT_RECEIVED, ready.progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.SNAPSHOT_RECEIVED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-a").progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.NOT_RECEIVED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-b").progress(),
                "one visitor's received snapshot must not mark another visitor as received");
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.NO_SNAPSHOT,
                prepare(data, "player-b", "campaign-1", "seed-1").status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.CAMPAIGN_MISMATCH,
                prepare(data, "player-a", "campaign-2", "seed-1").status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.SEED_MISMATCH,
                prepare(data, "player-a", "campaign-1", "seed-2").status());
    }

    @Test
    void recoveryProgressIsIsolatedForEachGuestInTheSamePersistentArchive() {
        CoopGuestSnapshot a = snapshot("player-a", "campaign-1", "seed-1", NOW - 1_000L);
        CoopGuestSnapshot b = snapshot("player-b", "campaign-1", "seed-1", NOW - 2_000L);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY, Map.of("player-a", a, "player-b", b));

        var planA = CoopGuestSnapshotRecoveryExecutor.prepare(data,
                new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW));
        var planB = CoopGuestSnapshotRecoveryExecutor.prepare(data,
                new CoopGuestSnapshotRecoveryExecutor.Context("player-b", "campaign-1", "seed-1", NOW));
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.SNAPSHOT_RECEIVED, planA.progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.SNAPSHOT_RECEIVED, planB.progress());

        var restoredA = CoopGuestSnapshotRecoveryExecutor.execute(planA, data,
                new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW),
                ignored -> { });
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.FLEET_STATE_RESTORED, restoredA.progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.FLEET_STATE_RESTORED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-a").progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.SNAPSHOT_RECEIVED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-b").progress(),
                "restoring guest A must not mark guest B's fleet restored");
    }

    @Test
    void legacySnapshotIsOnlyUsedWhenEmbeddedIdentityMatchesLocalPlayer() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(CoopGuestSnapshotStore.PERSISTENT_KEY,
                snapshot("player-a", "campaign-1", "seed-1", NOW - 1_000L));
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.READY,
                prepare(data, "player-a", "campaign-1", "seed-1").status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.NO_SNAPSHOT,
                prepare(data, "player-b", "campaign-1", "seed-1").status());
    }

    @Test
    void sameRecoveryCannotBeAppliedTwiceAndLedgerIsCommittedOnlyAfterSuccess() {
        Map<String, Object> data = archive(snapshot("player-a", "campaign-1", "seed-1", NOW - 1_000L));
        var plan = prepare(data, "player-a", "campaign-1", "seed-1");
        AtomicInteger attempts = new AtomicInteger();
        var failed = CoopGuestSnapshotRecoveryExecutor.execute(plan, data, new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW), snap -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("test failure");
        });
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.APPLY_FAILED, failed.status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.RESTORE_FAILED, failed.progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.RESTORE_FAILED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-a").progress());
        assertFalse(data.containsKey(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY));

        var applied = CoopGuestSnapshotRecoveryExecutor.execute(plan, data, new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW), snap -> attempts.incrementAndGet());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.APPLIED, applied.status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.FLEET_STATE_RESTORED, applied.progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.FLEET_STATE_RESTORED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-a").progress());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.NOT_RECEIVED,
                CoopGuestSnapshotRecoveryExecutor.progressFor(data, "player-b").progress());
        assertEquals(2, attempts.get());
        var retried = CoopGuestSnapshotRecoveryExecutor.prepare(data,
                new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW));
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.ALREADY_APPLIED, retried.status());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Progress.FLEET_STATE_RESTORED, retried.progress());
        var concurrent = CoopGuestSnapshotRecoveryExecutor.execute(plan, data, new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW), snap -> fail("must not reapply"));
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.ALREADY_APPLIED, concurrent.status());
    }

    @Test
    void futureTimestampAndMalformedPayloadFailClosed() {
        Map<String, Object> future = archive(snapshot("player-a", "campaign-1", "seed-1", NOW + 60_000L));
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.INVALID_TIMESTAMP,
                prepare(future, "player-a", "campaign-1", "seed-1").status());

        CoopGuestSnapshot bad = snapshot("player-a", "campaign-1", "seed-1", NOW - 1_000L);
        bad.setCredits(Double.NaN);
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.INVALID_PAYLOAD,
                prepare(archive(bad), "player-a", "campaign-1", "seed-1").status());
    }

    @Test
    void forgedOrStalePlanCannotBypassLocalIdentityAndArchiveChecks() {
        Map<String, Object> data = archive(snapshot("player-a", "campaign-1", "seed-1", NOW - 1_000L));
        var context = new CoopGuestSnapshotRecoveryExecutor.Context("player-a", "campaign-1", "seed-1", NOW);
        var plan = CoopGuestSnapshotRecoveryExecutor.prepare(data, context);
        var forged = new CoopGuestSnapshotRecoveryExecutor.Plan(plan.status(), plan.recoveryId(),
                snapshot("player-b", "campaign-1", "seed-1", NOW - 1_000L), plan.detail());
        AtomicInteger applies = new AtomicInteger();
        var forgedResult = CoopGuestSnapshotRecoveryExecutor.execute(forged, data, context,
                snap -> applies.incrementAndGet());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.INVALID_PLAN, forgedResult.status());
        assertEquals(0, applies.get());

        var stale = CoopGuestSnapshotRecoveryExecutor.execute(plan, archive(snapshot(
                "player-a", "campaign-1", "seed-1", NOW - 2_000L)), context, snap -> applies.incrementAndGet());
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.INVALID_PLAN, stale.status());
        assertEquals(0, applies.get());
    }

    private static CoopGuestSnapshotRecoveryExecutor.Plan prepare(Map<String, Object> data,
                                                                   String player, String campaign, String seed) {
        return CoopGuestSnapshotRecoveryExecutor.prepare(data,
                new CoopGuestSnapshotRecoveryExecutor.Context(player, campaign, seed, NOW));
    }

    private static Map<String, Object> archive(CoopGuestSnapshot snapshot) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY, Map.of(snapshot.getPlayerId(), snapshot));
        return data;
    }

    private static CoopGuestSnapshot snapshot(String player, String campaign, String seed, long capturedAt) {
        CoopGuestSnapshot snapshot = new CoopGuestSnapshot();
        snapshot.setSessionId("prior-session");
        snapshot.setPlayerId(player);
        snapshot.setPlayerName(player);
        snapshot.setCampaignId(campaign);
        snapshot.setSeedString(seed);
        snapshot.setCapturedAtMillis(capturedAt);
        snapshot.setCredits(123.0d);
        return snapshot;
    }
}
