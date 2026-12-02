package coop.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinCovertActionCodecTest {
    @Test
    void roundTripsBoundedSnapshotAndSortsStableEventIds() {
        var snapshot = CoopNexerelinCovertActionFixtures.sample(44);
        var decoded = CoopNexerelinCovertActionCodec.decode(CoopNexerelinCovertActionCodec.encode(snapshot));
        assertEquals(snapshot, decoded);
        assertEquals("NEXCOV-0000000000000001", decoded.actions().get(0).eventId());
        assertTrue(decoded.summary().contains("covertActions=2"));
    }

    @Test
    void rejectsInvalidFieldBoundsSchemaAndMalformedBodies() {
        assertThrows(IllegalArgumentException.class, () ->
                new CoopNexerelinCovertActionSnapshot(1, java.util.List.of(
                        CoopNexerelinCovertActionFixtures.action("", CoopNexerelinCovertActionSnapshot.Lifecycle.ACTIVE))));
        assertThrows(IllegalArgumentException.class, () ->
                new CoopNexerelinCovertActionSnapshot.Action("id", "def", "name", "display",
                        "", "", "", "", "", "", "", "",
                        CoopNexerelinCovertActionSnapshot.Lifecycle.ACTIVE, "IN_PROGRESS", "", 2, -1,
                        1f, 1f, false));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinCovertActionCodec.decode("not-base64!"));
        String encoded = CoopNexerelinCovertActionCodec.encode(CoopNexerelinCovertActionFixtures.sample(1));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinCovertActionCodec.decode(encoded + "!"));
        assertThrows(IllegalArgumentException.class, () ->
                CoopNexerelinCovertActionCodec.decode(encoded.repeat(CoopNexerelinCovertActionCodec.MAX_ENCODED_CHARS + 1)));
    }
}
