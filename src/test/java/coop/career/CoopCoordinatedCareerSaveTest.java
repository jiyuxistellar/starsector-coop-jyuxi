package coop.career;

import com.fs.starfarer.api.Global;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopSaveCheckpoint;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopCoordinatedCareerSaveTest {
    @Test void twoOpenScreensKeepTheirOwnPairedSaveAfterRejoiningAndChangingWhoHosts() throws Exception {
        var previousSector = Global.getSector();
        var previousSettings = Global.getSettings();
        var previousFactory = Global.getFactory();
        CareerAssetCheckpointTest.installArchiveEngine();
        try {
            var h = new Seat("H", 110_000f, 20f, "PENDING");
            var a = new Seat("A", 54_000f, 45f, "DONE");
            var b = new Seat("B", 89_000f, 68f, "PENDING");
            var first = new Room("first", h, a, b);
            first.save(10_000);
            assertTrue(a.checkpoint.isAutosavePending());
            assertTrue(b.checkpoint.isAutosavePending());
            assertFalse(a.tick(12_000));
            assertFalse(b.tick(12_000));
            assertFalse(a.checkpoint.onLocalGameSaved(CoopSaveCheckpoint.REASON_HOST_SAVE, 12_001));
            a.screenOpen = false;
            assertTrue(a.tick(13_000));
            assertFalse(b.tick(13_000));
            first.now = 30_000;
            assertTrue(first.checkpoint.onLocalGameSaved(CoopSaveCheckpoint.REASON_SESSION_END, first.now));
            assertFalse(a.tick(30_000));
            assertTrue(b.checkpoint.isAutosavePending());
            b.screenOpen = false;
            assertTrue(b.tick(31_000));
            assertEquals(1, a.saved.size());
            assertEquals(1, b.saved.size());

            CoopGuestSnapshotStore.clear();
            assertTrue(CoopGuestSnapshotStore.snapshots().isEmpty());
            var loadedH = reopen(h.saved.get(0));
            var loadedA = reopen(a.saved.get(0));
            var loadedB = reopen(b.saved.get(0));
            assertEquals("PENDING", loadedH.report());
            assertEquals("DONE", loadedA.report());
            assertEquals("PENDING", loadedB.report());
            first.verifyGuestArchives(54_000f, 89_000f);
            assertEquals(110_000f, loadedH.state.wallet.get());
            assertEquals(54_000f, loadedA.state.wallet.get());
            assertEquals(89_000f, loadedB.state.wallet.get());

            var second = new Room("second", loadedA, loadedH, loadedB);
            assertTrue(CoopGuestSnapshotStore.snapshots().isEmpty());
            loadedA.state.wallet.set(57_000f);
            loadedH.state.fuel = 21f;
            loadedB.state.wallet.set(95_000f);
            second.save(80_000);
            assertFalse(loadedH.tick(81_000));
            assertFalse(loadedB.tick(81_000));
            loadedB.screenOpen = false;
            assertTrue(loadedB.tick(81_500));
            loadedH.screenOpen = false;
            assertTrue(loadedH.tick(82_000));
            assertEquals(57_000f, reopen(loadedA.saved.get(0)).state.wallet.get());
            var oldHost = reopen(loadedH.saved.get(0));
            assertEquals(110_000f, oldHost.state.wallet.get());
            assertEquals(21f, oldHost.state.fuel);
            var continuingGuest = reopen(loadedB.saved.get(0));
            assertEquals(95_000f, continuingGuest.state.wallet.get());
            assertEquals("PENDING", continuingGuest.report());
            second.verifyGuestArchives(110_000f, 95_000f);
            first.verifyGuestArchives(54_000f, 89_000f);
            assertNull(CoopGuestSnapshotStore.archived(loadedA.state.save, "A", false));
            assertNull(CoopGuestSnapshotStore.archived(h.state.save, "H", false));
        } finally {
            CoopGuestSnapshotStore.clear();
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }

    private static Seat reopen(CoopGuestSnapshot snapshot) throws Exception {
        var loaded = new Seat(snapshot.getPlayerId(), 0f, 0f, "");
        Global.setSector(loaded.state.sector);
        assertEquals("", CoopGuestFleetImage.restore(loaded.state.sector, snapshot));
        return loaded;
    }

    private static final class Room {
        final String session;
        final Seat host, firstGuest, secondGuest;
        final CoopSaveCheckpoint checkpoint = new CoopSaveCheckpoint();
        long now;

        Room(String session, Seat host, Seat firstGuest, Seat secondGuest) {
            this.session = session;
            this.host = host;
            this.firstGuest = firstGuest;
            this.secondGuest = secondGuest;
            CoopGuestSnapshotStore.bindSession(session);
            for (var guest : List.of(firstGuest, secondGuest)) {
                guest.session = session;
                guest.checkpoint.reset();
                guest.checkpoint.setSender((id, reason) -> false);
            }
            checkpoint.setSender((id, reason) -> {
                firstGuest.checkpoint.onCheckpointReceived(id, reason, now);
                secondGuest.checkpoint.onCheckpointReceived(id, reason, now);
                return true;
            });
        }

        void save(long timestamp) {
            now = timestamp;
            for (var guest : List.of(firstGuest, secondGuest)) {
                CoopGuestSnapshotStore.publish(guest.state.owner, guest.capture(timestamp));
            }
            assertTrue(CoopGuestSnapshotStore.writeInto(host.state.save));
            host.session = session;
            host.saved.add(host.capture(timestamp));
            assertTrue(checkpoint.onLocalGameSaved(CoopSaveCheckpoint.REASON_HOST_SAVE, now));
        }

        void verifyGuestArchives(float first, float second) {
            var left = CoopGuestSnapshotStore.archived(host.state.save, firstGuest.state.owner, false);
            var right = CoopGuestSnapshotStore.archived(host.state.save, secondGuest.state.owner, false);
            assertNotNull(left);
            assertNotNull(right);
            assertEquals(first, (float) left.getCredits());
            assertEquals(second, (float) right.getCredits());
            assertEquals(session, left.getSessionId());
            assertEquals(session, right.getSessionId());
        }
    }

    private static final class Seat {
        final CareerAssetCheckpointTest.Assets state;
        final CoopSaveCheckpoint checkpoint = new CoopSaveCheckpoint();
        final List<CoopGuestSnapshot> saved = new ArrayList<>();
        boolean screenOpen = true;
        String session;
        long now;

        Seat(String actor, float credits, float fuel, String report) {
            state = new CareerAssetCheckpointTest.Assets(actor, credits);
            state.fuel = fuel;
            state.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, actor);
            state.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign");
            Global.setSector(state.sector);
            if (!report.isEmpty()) CoopGalatiaReport.restore(state.sector,
                    Map.of("actor", actor, "contact", "jangala-commander", "stage", report), actor, false);
        }

        String report() {
            Global.setSector(state.sector);
            return CoopGalatiaReport.capture(state.sector).get("stage");
        }

        CoopGuestSnapshot capture(long time) {
            Global.setSector(state.sector);
            var snapshot = CoopGuestSnapshotFactory.capture(state.sector, session, state.owner, state.owner, "campaign", "seed", time);
            assertFalse(snapshot.getFleetImage().isEmpty());
            return CoopGuestSnapshot.decodeBody(snapshot.encodeBody());
        }

        boolean tick(long time) {
            now = time;
            return checkpoint.tick(new CoopSaveCheckpoint.AutosaveTarget() {
                @Override public boolean canAutosaveNow() { return !screenOpen; }
                @Override public void autosave() { saved.add(capture(now)); }
            }, time);
        }
    }
}
