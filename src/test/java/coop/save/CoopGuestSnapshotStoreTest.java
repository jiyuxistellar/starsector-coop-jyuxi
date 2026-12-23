package coop.save;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopGuestSnapshotStoreTest {

    @BeforeEach
    void clearBeforeTest() {
        CoopGuestSnapshotStore.clear();
    }

    @AfterEach
    void clearStore() {
        CoopGuestSnapshotStore.clear();
    }

    @Test
    void theLatestPublishedSnapshotIsTheOneWritten() {
        CoopGuestSnapshot first = named("first");
        CoopGuestSnapshot second = named("second");
        Map<String, Object> persistentData = new HashMap<>();

        CoopGuestSnapshotStore.publish(first);
        CoopGuestSnapshotStore.publish(second);

        assertTrue(CoopGuestSnapshotStore.writeInto(persistentData));
        assertSame(second, persistentData.get(CoopGuestSnapshotStore.PERSISTENT_KEY));
    }


    @Test
    void snapshotsFromMultiplePlayersAreKeptIndependently() {
        CoopGuestSnapshot first = named("player-a", "first", 100d);
        CoopGuestSnapshot second = named("player-b", "second", 200d);

        CoopGuestSnapshotStore.publish("player-a", first);
        CoopGuestSnapshotStore.publish("player-b", second);
        CoopGuestSnapshotStore.publish("player-a", named("player-a", "first-new", 150d));

        assertEquals(2, CoopGuestSnapshotStore.snapshots().size());
        assertEquals("first-new", CoopGuestSnapshotStore.latest("player-a").getPlayerName());
        assertEquals(150d, CoopGuestSnapshotStore.latest("player-a").getCredits(), 0.0001d);
        assertSame(second, CoopGuestSnapshotStore.latest("player-b"));
        assertThrows(UnsupportedOperationException.class,
                () -> CoopGuestSnapshotStore.snapshots().clear());
    }

    @Test
    void switchingSessionDropsOnlyInMemorySnapshotsFromThePreviousSession() {
        CoopGuestSnapshotStore.bindSession("session-a");
        CoopGuestSnapshotStore.publish("player-a", namedInSession("session-a", "player-a", "old session", 100d));
        Map<String, Object> persistentData = new HashMap<>();
        assertTrue(CoopGuestSnapshotStore.writeInto(persistentData));
        Object savedArchive = persistentData.get(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY);

        CoopGuestSnapshotStore.bindSession("session-b");

        assertTrue(CoopGuestSnapshotStore.snapshots().isEmpty());
        assertSame(savedArchive, persistentData.get(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY),
                "binding a new live session must not mutate the already-written save");
        CoopGuestSnapshotStore.publish("player-a", namedInSession("session-b", "player-a", "new session", 200d));
        assertEquals(1, CoopGuestSnapshotStore.snapshots().size());
        assertEquals("session-b", CoopGuestSnapshotStore.latest("player-a").getSessionId());
    }

    @Test
    void saveWritesAllGuestSnapshotsAndKeepsLegacyLatestSnapshotKey() {
        CoopGuestSnapshot first = named("player-a", "first", 100d);
        CoopGuestSnapshot second = named("player-b", "second", 200d);
        Map<String, Object> persistentData = new HashMap<>();

        CoopGuestSnapshotStore.publish("player-a", first);
        CoopGuestSnapshotStore.publish("player-b", second);

        assertTrue(CoopGuestSnapshotStore.writeInto(persistentData));
        Object rawArchive = persistentData.get(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY);
        assertTrue(rawArchive instanceof Map<?, ?>);
        Map<?, ?> archive = (Map<?, ?>) rawArchive;
        assertEquals(2, archive.size());
        assertSame(first, archive.get("player-a"));
        assertSame(second, archive.get("player-b"));
        assertSame(second, persistentData.get(CoopGuestSnapshotStore.PERSISTENT_KEY),
                "older tools keep seeing the most recently received guest snapshot");
    }

    @Test
    void multiGuestArchiveSurvivesXStreamRoundTripUsedByCampaignSaves() {
        CoopGuestSnapshot first = named("player-a", "first", 100d);
        CoopGuestSnapshot second = named("player-b", "second", 200d);
        CoopGuestSnapshotStore.publish("player-a", first);
        CoopGuestSnapshotStore.publish("player-b", second);
        Map<String, Object> persistentData = new LinkedHashMap<>();
        assertTrue(CoopGuestSnapshotStore.writeInto(persistentData));

        XStream xstream = new XStream(new DomDriver());
        xstream.alias("coopGuestSnap", CoopGuestSnapshot.class);
        xstream.alias("coopGuestSnapStack", CoopGuestSnapshot.CargoStack.class);
        xstream.alias("coopGuestSnapShip", CoopGuestSnapshot.Ship.class);
        xstream.alias("coopGuestSnapOfficer", CoopGuestSnapshot.Officer.class);
        String xml = xstream.toXML(persistentData.get(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY));
        Object decoded = xstream.fromXML(xml);

        assertTrue(decoded instanceof Map<?, ?>);
        Map<?, ?> archive = (Map<?, ?>) decoded;
        assertEquals(2, archive.size());
        assertEquals("player-a", ((CoopGuestSnapshot) archive.get("player-a")).getPlayerId());
        assertEquals(200d, ((CoopGuestSnapshot) archive.get("player-b")).getCredits(), 0.0001d);
    }

    @Test
    void authenticatedPlayerCannotPublishAnotherPlayersSnapshot() {
        CoopGuestSnapshot forged = named("player-b", "spoofed", 999d);
        assertThrows(IllegalArgumentException.class,
                () -> CoopGuestSnapshotStore.publish("player-a", forged));
        assertTrue(CoopGuestSnapshotStore.snapshots().isEmpty());
    }

    @Test
    void anIncompleteNewSaveKeepsTheLatestCompleteArchiveAndTheExplicitProtection() {
        var data = new HashMap<String,Object>();
        var pinned = named("A","manually protected",100);
        var newer = named("A","newer complete",200);
        var incomplete = named("A","summary only",300);
        pinned.setFleetImage("old-complete");
        newer.setFleetImage("new-complete");
        CoopGuestSnapshotStore.publish("A",pinned);
        assertTrue(CoopGuestSnapshotStore.writeInto(data));
        CoopGuestSnapshotStore.protect(data,"A",pinned);
        CoopGuestSnapshotStore.publish("A",newer);
        assertTrue(CoopGuestSnapshotStore.writeInto(data));
        CoopGuestSnapshotStore.publish("A",incomplete);
        assertTrue(CoopGuestSnapshotStore.writeInto(data));
        assertSame(incomplete,CoopGuestSnapshotStore.archived(data,"A",false));
        assertSame(newer,CoopGuestSnapshotStore.lastComplete(data,"A"));
        assertSame(pinned,CoopGuestSnapshotStore.archived(data,"A",true));
    }

    @Test
    void snapshotWithoutSessionIdentityIsRejected() {
        CoopGuestSnapshot invalid = new CoopGuestSnapshot();
        invalid.setPlayerId("player-a");
        assertThrows(IllegalArgumentException.class,
                () -> CoopGuestSnapshotStore.publish("player-a", invalid));
    }

    @Test
    void withoutASnapshotTheExistingSaveEntryIsLeftAlone() {
        // An older snapshot from a previous session beats none at all: this is recovery material, and
        // a host that saves before the guest connects must not wipe what the last session left.
        CoopGuestSnapshot previousSession = named("previous");
        Map<String, Object> persistentData = new HashMap<>();
        persistentData.put(CoopGuestSnapshotStore.PERSISTENT_KEY, previousSession);

        assertFalse(CoopGuestSnapshotStore.writeInto(persistentData));

        assertSame(previousSession, persistentData.get(CoopGuestSnapshotStore.PERSISTENT_KEY));
    }

    @Test
    void clearDropsTheHeldSnapshotOnly() {
        CoopGuestSnapshot snapshot = named("held");
        Map<String, Object> persistentData = new HashMap<>();
        CoopGuestSnapshotStore.publish(snapshot);
        CoopGuestSnapshotStore.writeInto(persistentData);

        CoopGuestSnapshotStore.clear();

        assertNull(CoopGuestSnapshotStore.latest());
        // The copy already written into a save is untouched: clearing it would throw away the only one.
        assertSame(snapshot, persistentData.get(CoopGuestSnapshotStore.PERSISTENT_KEY));
    }

    @Test
    void theDocumentedKeyIsPinned() {
        // README_DEV.md documents this key as deliberately write-only; renaming it silently would
        // strand every existing host save's recovery material.
        assertEquals("coop.guestFleetSnapshot", CoopGuestSnapshotStore.PERSISTENT_KEY);
    }

    private static CoopGuestSnapshot named(String playerId, String playerName, double credits) {
        return namedInSession("session-test", playerId, playerName, credits);
    }

    private static CoopGuestSnapshot namedInSession(String sessionId, String playerId,
                                                    String playerName, double credits) {
        CoopGuestSnapshot snapshot = new CoopGuestSnapshot();
        snapshot.setSessionId(sessionId);
        snapshot.setPlayerId(playerId);
        snapshot.setPlayerName(playerName);
        snapshot.setCredits(credits);
        return snapshot;
    }

    private static CoopGuestSnapshot named(String playerName) {
        return named(playerName.toLowerCase().replace(' ', '-'), playerName, 0d);
    }
}
