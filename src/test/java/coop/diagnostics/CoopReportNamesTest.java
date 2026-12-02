package coop.diagnostics;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.time.ZoneId;
import static org.junit.jupiter.api.Assertions.*;

class CoopReportNamesTest {
    @Test void explicitRolesHaveStablePrefixesAndUnknownNeverLooksLikeAHost() {
        Instant at = Instant.parse("2026-11-11T01:02:03.004Z");
        for (String role : new String[]{"host", "HOST", "H-host"})
            assertEquals("H-host_20261111-090203-004_v0.2.70_012345abcdef.zip",
                    CoopReportNames.filename(role, "0.2.70", at, ZoneId.of("Asia/Shanghai"), "012345abcdef"));
        assertTrue(CoopReportNames.filename("Guest", "0.2.70", at, ZoneId.of("UTC"), "012345abcdef")
                .startsWith("G-guest_20261111-010203-004_"));
        for (String role : new String[]{null, "", "NONE", "host/../../guest", "hosting"})
            assertTrue(CoopReportNames.filename(role, "0.2.70", at, ZoneId.of("UTC"), "012345abcdef")
                    .startsWith("U-unknown_"));
    }

    @Test void malformedVersionCannotEscapeTheOutputFolder() {
        Instant at = Instant.parse("2026-11-11T01:02:03Z");
        for (String version : new String[]{null, "", "../../escape", "0.2.70\r\nnew", "x".repeat(65)}) {
            String name = CoopReportNames.filename("guest", version, at, ZoneId.of("UTC"), "012345abcdef");
            assertEquals("G-guest_20261111-010203-000_vunknown_012345abcdef.zip", name);
            assertFalse(name.contains("/"));
        }
    }

    @Test void suffixIsValidatedAndSuppliedInputsAreDeterministic() {
        Instant at = Instant.parse("2026-11-11T01:02:03Z");
        assertEquals(CoopReportNames.filename("host", "0.2.70", at, ZoneId.of("UTC"), "012345abcdef"),
                CoopReportNames.filename("host", "0.2.70", at, ZoneId.of("UTC"), "012345abcdef"));
        for (String suffix : new String[]{null, "", "../file", "ABCDEF012345", "f".repeat(33)})
            assertThrows(IllegalArgumentException.class,
                    () -> CoopReportNames.filename("host", "0.2.70", at, ZoneId.of("UTC"), suffix));
    }
}
