package coop.compat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinOperationCodecTest {
    static CoopNexerelinOperationSnapshot.Operation operation(String id,
            CoopNexerelinOperationSnapshot.Kind kind,
            CoopNexerelinOperationSnapshot.Status status) {
        return new CoopNexerelinOperationSnapshot.Operation(id, kind,
                switch (kind) {
                    case INVASION -> "INVASION";
                    case RAID -> "RAID";
                    case OFFENSIVE_FLEET -> "OFFENSIVE_FLEET";
                },
                switch (kind) {
                    case INVASION -> "围攻星港";
                    case RAID -> "边境袭击";
                    case OFFENSIVE_FLEET -> "敌对舰队行动";
                },
                "hegemony", "独立势力", "source-market", "核心世界", "target-market", "边境殖民地",
                status, status == CoopNexerelinOperationSnapshot.Status.ENDED ? "SUCCESS" : "",
                3, 12.5f, kind == CoopNexerelinOperationSnapshot.Kind.RAID
                        || kind == CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET ? 140f : null);
    }

    static CoopNexerelinOperationSnapshot sample(long tick) {
        return new CoopNexerelinOperationSnapshot(tick, List.of(
                operation("NEXOP-0000000000000002", CoopNexerelinOperationSnapshot.Kind.RAID,
                        CoopNexerelinOperationSnapshot.Status.ENDING),
                operation("NEXOP-0000000000000001", CoopNexerelinOperationSnapshot.Kind.INVASION,
                        CoopNexerelinOperationSnapshot.Status.ACTIVE),
                operation("NEXOP-0000000000000003", CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET,
                        CoopNexerelinOperationSnapshot.Status.ACTIVE)));
    }

    @Test
    void roundTripsUnicodeOptionalValuesAndSortsEventIdsDeterministically() {
        var snapshot = sample(42);
        String encoded = CoopNexerelinOperationCodec.encode(snapshot);
        assertEquals(encoded, CoopNexerelinOperationCodec.encode(snapshot));
        var decoded = CoopNexerelinOperationCodec.decode(encoded);
        assertEquals(snapshot, decoded);
        assertEquals("NEXOP-0000000000000001", decoded.operations().get(0).eventId());
        assertEquals("围攻星港", decoded.operations().get(0).name());
        assertNull(decoded.operations().get(0).raidStrength());
        assertEquals(140f, decoded.operations().get(1).raidStrength());
        assertEquals(CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET, decoded.operations().get(2).kind());
        assertEquals("敌对舰队行动", decoded.operations().get(2).name());
        assertEquals(42, decoded.authorityTick());
        assertEquals("tick=42,operations=3,invasions=1,raids=1,offensiveFleets=1,active=2,ended=0",
                decoded.summary());
    }

    @Test
    void rejectsBlankMalformedOversizeAndCorruptBodies() {
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(null));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(""));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode("bad*body"));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(
                "A".repeat(CoopNexerelinOperationCodec.MAX_ENCODED_CHARS + 1)));
        byte[] raw = Base64.getUrlDecoder().decode(CoopNexerelinOperationCodec.encode(sample(1)));
        byte[] wrongMagic = raw.clone();
        wrongMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(
                Base64.getUrlEncoder().withoutPadding().encodeToString(wrongMagic)));
        byte[] unknownSchema = raw.clone();
        unknownSchema[5] = 2;
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(
                Base64.getUrlEncoder().withoutPadding().encodeToString(unknownSchema)));
        byte[] trailing = Arrays.copyOf(raw, raw.length + 1);
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(
                Base64.getUrlEncoder().withoutPadding().encodeToString(trailing)));
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinOperationCodec.decode(
                Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(raw, 9))));
    }

    @Test
    void rejectsInvalidBoundsAndDuplicateEventIds() {
        assertThrows(IllegalArgumentException.class, () -> new CoopNexerelinOperationSnapshot(-1, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new CoopNexerelinOperationSnapshot.Operation(
                "x", CoopNexerelinOperationSnapshot.Kind.RAID, "RAID", "raid", "", "", "", "", "", "",
                CoopNexerelinOperationSnapshot.Status.ACTIVE, "", -1, Float.NaN, null));
        var one = operation("duplicate", CoopNexerelinOperationSnapshot.Kind.RAID,
                CoopNexerelinOperationSnapshot.Status.ACTIVE);
        var two = operation("duplicate", CoopNexerelinOperationSnapshot.Kind.INVASION,
                CoopNexerelinOperationSnapshot.Status.ACTIVE);
        assertThrows(IllegalArgumentException.class, () -> new CoopNexerelinOperationSnapshot(1, List.of(one, two)));
        List<CoopNexerelinOperationSnapshot.Operation> tooMany = new ArrayList<>();
        for (int i = 0; i <= CoopNexerelinOperationSnapshot.MAX_OPERATIONS; i++) {
            tooMany.add(operation("event-" + i, CoopNexerelinOperationSnapshot.Kind.RAID,
                    CoopNexerelinOperationSnapshot.Status.ACTIVE));
        }
        assertThrows(IllegalArgumentException.class, () -> new CoopNexerelinOperationSnapshot(1, tooMany));
    }

    @Test
    void maximumAllowedOperationCountStillFitsWireByteCap() {
        List<CoopNexerelinOperationSnapshot.Operation> operations = new ArrayList<>();
        for (int i = 0; i < CoopNexerelinOperationSnapshot.MAX_OPERATIONS; i++) {
            operations.add(operation(String.format(java.util.Locale.ROOT, "NEXOP-%016X", i + 1),
                    i % 3 == 0 ? CoopNexerelinOperationSnapshot.Kind.INVASION
                            : i % 3 == 1 ? CoopNexerelinOperationSnapshot.Kind.RAID
                            : CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET,
                    CoopNexerelinOperationSnapshot.Status.ACTIVE));
        }
        var encoded = CoopNexerelinOperationCodec.encode(new CoopNexerelinOperationSnapshot(9, operations));
        assertTrue(encoded.length() <= CoopNexerelinOperationCodec.MAX_ENCODED_CHARS);
        assertEquals(CoopNexerelinOperationSnapshot.MAX_OPERATIONS,
                CoopNexerelinOperationCodec.decode(encoded).operations().size());
    }
}
