package coop.util;

import coop.testing.LogCapture;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopLogRawAddressTest {
    @Test
    void preservesIpAddressesInLogsDuringTheActiveTestingPhase() {
        String endpoint = "TCP peer 198.51.100.42:7777 and IPv6 2001:db8::7";
        LogCapture capture = new LogCapture().attachTo(CoopLog.getLogger(CoopLogRawAddressTest.class));
        try {
            CoopLog.info(CoopLogRawAddressTest.class, endpoint);
            assertTrue(capture.messages.stream().anyMatch(endpoint::equals), capture.messages.toString());
        } finally {
            capture.detach();
        }
    }
}
