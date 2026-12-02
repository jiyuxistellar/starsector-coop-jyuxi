package coop.compat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoopNexerelinGroundBattleCodecTest {
    @Test
    void roundTripsChineseNamesAggregatesOptionalStateAndCanonicalOrder() {
        var snapshot = CoopNexerelinGroundBattleFixtures.sample(73);
        String encoded = CoopNexerelinGroundBattleCodec.encode(snapshot);
        assertEquals(encoded, CoopNexerelinGroundBattleCodec.encode(snapshot));
        var decoded = CoopNexerelinGroundBattleCodec.decode(encoded);
        assertEquals(snapshot, decoded);
        assertEquals("苍蓝港", decoded.battles().get(0).marketName());
        assertEquals("ATTACKER_VICTORY", decoded.battles().get(1).outcome());
        assertTrue(decoded.summary().contains("groundBattles=2"));
    }

    @Test
    void rejectsMalformedBoundsEnumsDuplicatesAndTrailingBytes() {
        assertThrows(IllegalArgumentException.class, () -> CoopNexerelinGroundBattleCodec.decode("not-base64"));
        assertThrows(IllegalArgumentException.class,
                () -> CoopNexerelinGroundBattleCodec.decode("A".repeat(CoopNexerelinGroundBattleCodec.MAX_ENCODED_CHARS + 1)));
        var active = CoopNexerelinGroundBattleFixtures.battle("same", CoopNexerelinGroundBattleSnapshot.Status.ACTIVE);
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinGroundBattleSnapshot(1, List.of(active, active)));
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinGroundBattleSnapshot.Battle("id", "", "", "", "", "", "",
                        CoopNexerelinGroundBattleSnapshot.Status.ACTIVE, "", 1, false,
                        1, 2, 0, 0, 1f, 1f));
        assertThrows(IllegalArgumentException.class,
                () -> new CoopNexerelinGroundBattleSnapshot.Battle("id", "", "", "", "", "", "",
                        CoopNexerelinGroundBattleSnapshot.Status.ACTIVE, "", 1, false,
                        1, 0, 0, 0, Float.NaN, 1f));
        List<CoopNexerelinGroundBattleSnapshot.Battle> tooMany = new ArrayList<>();
        for (int i = 0; i <= CoopNexerelinGroundBattleSnapshot.MAX_BATTLES; i++) {
            tooMany.add(CoopNexerelinGroundBattleFixtures.battle("id-" + i, CoopNexerelinGroundBattleSnapshot.Status.ACTIVE));
        }
        assertThrows(IllegalArgumentException.class, () -> new CoopNexerelinGroundBattleSnapshot(1, tooMany));

        byte[] valid = Base64.getUrlDecoder().decode(CoopNexerelinGroundBattleCodec.encode(CoopNexerelinGroundBattleFixtures.sample(1)));
        byte[] trailing = java.util.Arrays.copyOf(valid, valid.length + 1);
        assertThrows(IllegalArgumentException.class,
                () -> CoopNexerelinGroundBattleCodec.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(trailing)));
    }
}
