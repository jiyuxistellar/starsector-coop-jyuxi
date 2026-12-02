package coop.net;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Regression coverage for UDP peer attribution when multiple guests share a public NAT IP. */
class CoopNetServiceMultiGuestRoutingTest {

    @Test
    void senderTokenDisambiguatesGuestsBehindSameNatAddress() throws Exception {
        CoopNetService service = new CoopNetService(() -> 1_000L, 4);
        CoopPeerLink guestA = service.peerForTest(0);
        CoopPeerLink guestB = service.peerForTest(1);
        InetAddress sharedNat = InetAddress.getByName("198.51.100.40");

        guestA.attach(null, sharedNat, 1_000L, false, 1L);
        guestA.learnSenderId("guest-a");
        guestB.attach(null, sharedNat, 1_000L, false, 2L);
        guestB.learnSenderId("guest-b");

        // Distinct external ports do not help the old source-IP-only lookup. Identity does.
        assertSame(guestA, service.peerForDatagramForTest(
                address("198.51.100.40", 41_001), CoopMessages.wireToken("guest-a")));
        assertSame(guestB, service.peerForDatagramForTest(
                address("198.51.100.40", 52_002), CoopMessages.wireToken("guest-b")));
    }

    @Test
    void unknownTokenOrWrongAddressFailsClosedInsteadOfFallingBackToFirstPeer() throws Exception {
        CoopNetService service = new CoopNetService(() -> 1_000L, 4);
        InetAddress sharedNat = InetAddress.getByName("198.51.100.40");
        CoopPeerLink guestA = service.peerForTest(0);
        CoopPeerLink guestB = service.peerForTest(1);
        guestA.attach(null, sharedNat, 1_000L, false, 1L);
        guestA.learnSenderId("guest-a");
        guestB.attach(null, sharedNat, 1_000L, false, 2L);
        guestB.learnSenderId("guest-b");

        assertNull(service.peerForDatagramForTest(address("198.51.100.40", 41_001),
                CoopMessages.wireToken("not-a-known-guest")));
        assertNull(service.peerForDatagramForTest(address("203.0.113.88", 41_001),
                CoopMessages.wireToken("guest-b")));
        assertNull(service.peerForDatagramForTest(address("198.51.100.40", 41_001), null));
    }


    @Test
    void duplicatedLearnedIdentityIsAmbiguousAndFailsClosed() throws Exception {
        CoopNetService service = new CoopNetService(() -> 1_000L, 4);
        InetAddress sharedNat = InetAddress.getByName("198.51.100.40");
        CoopPeerLink guestA = service.peerForTest(0);
        CoopPeerLink guestB = service.peerForTest(1);
        guestA.attach(null, sharedNat, 1_000L, false, 1L);
        guestA.learnSenderId("duplicate-id");
        guestB.attach(null, sharedNat, 1_000L, false, 2L);
        guestB.learnSenderId("duplicate-id");

        assertNull(service.peerForDatagramForTest(address("198.51.100.40", 41_001),
                CoopMessages.wireToken("duplicate-id")));
    }

    @Test
    void singlePeerCompatibilityPathKeepsTheExistingPreIdentityBehavior() throws Exception {
        CoopNetService service = new CoopNetService(() -> 1_000L, 1);
        CoopPeerLink onlyPeer = service.peerForTest(0);
        onlyPeer.attach(null, InetAddress.getByName("198.51.100.40"), 1_000L, false, 1L);

        // Existing v1 sessions/tests can emit transport state before a TCP frame has taught the
        // peer table a sender ID. Keep this fallback only while there is exactly one peer slot.
        assertSame(onlyPeer, service.peerForDatagramForTest(
                address("198.51.100.40", 41_001), "pre-identity-token"));
    }

    private static SocketAddress address(String host, int port) throws Exception {
        return new InetSocketAddress(InetAddress.getByName(host), port);
    }
}
