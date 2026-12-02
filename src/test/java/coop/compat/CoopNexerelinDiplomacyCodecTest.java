package coop.compat;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinDiplomacyCodecTest {
    private static CoopNexerelinDiplomacySnapshot sample() {
        Map<String, CoopNexerelinDiplomacySnapshot.FactionMetrics> factions = new LinkedHashMap<>();
        factions.put("hegemony", new CoopNexerelinDiplomacySnapshot.FactionMetrics("hegemony", 17.25f, 0f));
        factions.put("独立势力", new CoopNexerelinDiplomacySnapshot.FactionMetrics("独立势力", null, 4.5f));
        return new CoopNexerelinDiplomacySnapshot(42L,
                List.of(new CoopNexerelinDiplomacySnapshot.Alliance(
                        "alliance-1", "星际联合", "COOPERATIVE", List.of("hegemony", "独立势力"))),
                factions);
    }

    @Test
    void roundTripsUnicodeAndOptionalMetricsDeterministically() {
        var snapshot = sample();
        String encoded = CoopNexerelinDiplomacyCodec.encode(snapshot);
        assertEquals(encoded, CoopNexerelinDiplomacyCodec.encode(snapshot));
        var decoded = CoopNexerelinDiplomacyCodec.decode(encoded);
        assertEquals(snapshot, decoded);
        assertNull(decoded.factions().get("独立势力").warWeariness());
        assertEquals(0f, decoded.factions().get("hegemony").badboy());
        assertEquals("tick=42,alliances=1,factions=2,warWeariness=1,badboy=2", decoded.summary());
    }

    @Test
    void rejectsBlankOversizeAndMalformedBase64Bodies() {
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinDiplomacyCodec.decode(null));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinDiplomacyCodec.decode(""));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinDiplomacyCodec.decode("not*base64"));
        assertThrows(IllegalArgumentException.class,
                () -> CoopNexerelinDiplomacyCodec.decode("A".repeat(CoopNexerelinDiplomacyCodec.MAX_ENCODED_CHARS + 1)));
    }

    @Test
    void rejectsTrailingBytesAndUnknownSchema() {
        byte[] encoded = Base64.getUrlDecoder().decode(CoopNexerelinDiplomacyCodec.encode(sample()));
        byte[] trailing = java.util.Arrays.copyOf(encoded, encoded.length + 1);
        trailing[trailing.length - 1] = 1;
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinDiplomacyCodec.decode(
                Base64.getUrlEncoder().withoutPadding().encodeToString(trailing)));

        byte[] unknownSchema = encoded.clone();
        unknownSchema[5] = 2; // schema version is the two bytes after the four-byte magic
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinDiplomacyCodec.decode(
                Base64.getUrlEncoder().withoutPadding().encodeToString(unknownSchema)));
    }

    @Test
    void rejectsNonFiniteNumbersAndDuplicateIdentifiers() {
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinDiplomacySnapshot.FactionMetrics("hegemony", Float.NaN, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinDiplomacySnapshot.Alliance(
                        "alliance-1", "Alliance", "NEUTRAL", List.of("hegemony", "hegemony")));
        var first = new CoopNexerelinDiplomacySnapshot.Alliance("same", "A", "NEUTRAL", List.of());
        var second = new CoopNexerelinDiplomacySnapshot.Alliance("same", "B", "NEUTRAL", List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinDiplomacySnapshot(1, List.of(first, second), Map.of()));
    }
}
