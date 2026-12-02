package coop.net;

import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class CoopTcpSnapshotFramesTest {
    private static final String SESSION = "nil-battle-session";
    private static final String TOKEN = CoopMessages.wireToken(SESSION);
    private static final String TARGET = "a861b";

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void hostDeliversTheWholeOversizedRosterToEveryGuestOnRealTcp(int guestCount) throws Exception {
        var host = new CoopNetService(guestCount);
        var guests = new ArrayList<CoopNetService>();
        var received = new ArrayList<List<CoopMessages.Message>>();
        int port;
        try (var reservation = ServerSocketChannel.open()) {
            reservation.bind(new InetSocketAddress("127.0.0.1", 0));
            port = ((InetSocketAddress) reservation.getLocalAddress()).getPort();
        }
        try {
            host.setLocalSenderId("host");
            host.startHost(port);
            for (int i = 0; i < guestCount; i++) {
                var guest = new CoopNetService();
                guests.add(guest);
                received.add(new ArrayList<>());
                guest.setLocalSenderId("guest-" + i);
                guest.connect("127.0.0.1", port);
                guest.send(CoopMessages.ping(SESSION, guest.nextSeq(), 100));
            }
            var admitted = new ArrayList<String>();
            Runnable frame = () -> {
                host.beginFrame();
                host.flushOutbound();
                for (int i = 0; i < guests.size(); i++) {
                    var guest = guests.get(i);
                    guest.beginFrame();
                    guest.flushOutbound();
                    for (CoopMessages.Message m; (m = guest.pollInbound()) != null; ) {
                        received.get(i).add(m);
                    }
                }
                for (CoopMessages.Message m; (m = host.pollInbound()) != null; ) {
                    if (m.type() == CoopMessages.Type.PING) {
                        admitted.add(m.senderId());
                    }
                }
            };
            await(() -> admitted.size() == guestCount, frame);
            host.setExpectedSessionToken(TOKEN);
            for (String id : admitted) {
                assertTrue(host.markPeerProven(id));
            }
            for (var guest : guests) {
                guest.setExpectedSessionToken(TOKEN);
            }
            var firstFrame = CoopMessages.ping(SESSION, host.nextSeq(), 200).withSenderId("host");
            var set = nilRoster(host.nextSeq(), TARGET);
            var after = CoopMessages.ping(SESSION, host.nextSeq(), 201).withSenderId("host");
            assertTrue(frame(set).length > CoopNetService.MAX_FRAME_BYTES);
            host.send(firstFrame);
            host.send(set);
            host.send(after);
            await(() -> received.stream().allMatch(list -> list.contains(after)), frame);
            for (var list : received) {
                assertEquals(List.of(firstFrame, set, after), list);
                var fleets = CoopNpcFleetSetSnapshot.decode(CoopMessages.payload(list.get(1)).requiredString("set"))
                        .fleets();
                assertEquals(88, fleets.size());
                assertTrue(fleets.stream().anyMatch(fleet -> fleet.coopFleetId().equals(TARGET)));
            }
        } finally {
            guests.forEach(CoopNetService::shutdown);
            host.shutdown();
        }
    }

    @Test
    void missingPieceAndLinkReplacementCannotPublishAPartialOrOldFleetSet() {
        var slot = new CoopPeerLink(0, CoopNetService.MAX_FRAME_BYTES);
        var previous = nilRoster(1, TARGET);
        var latest = nilRoster(2, "new-target");
        var missing = parts(previous);
        var whole = parts(latest);
        assertTrue(whole.size() > 2);
        assertTrue(whole.stream().allMatch(part -> part.length() + 1 < 256 * 1024));
        assertNull(slot.snapshotAssembly().accept(missing.get(0)));
        assertThrows(IllegalArgumentException.class, () -> slot.snapshotAssembly().accept(missing.get(2)));
        assertNull(slot.snapshotAssembly().accept(missing.get(0)));
        slot.detach();
        assertThrows(IllegalArgumentException.class, () -> slot.snapshotAssembly().accept(missing.get(1)));
        for (int i = 0; i < whole.size() - 1; i++) {
            assertNull(slot.snapshotAssembly().accept(whole.get(i)), "part " + i);
        }
        assertEquals(latest, slot.snapshotAssembly().accept(whole.get(whole.size() - 1)));
        assertThrows(IllegalArgumentException.class,
                () -> slot.snapshotAssembly().accept(whole.get(whole.size() - 1)));
    }

    private static CoopMessages.Message nilRoster(long seq, String target) {
        List<CoopNpcFleetSnapshot> fleets = new ArrayList<>();
        for (int i = 0; i < 88; i++) {
            String id = i == 0 ? target : "patrol-" + i;
            List<CoopFleetSnapshot.Member> members = new ArrayList<>();
            for (int j = 0; j < (i == 0 ? 5 : 18); j++) {
                members.add(new CoopFleetSnapshot.Member(id + '-' + j, "lasher", "lasher_Standard",
                        "舰船🌌" + j, "Officer", .7f, 1f, "", "", "", false, 2, "steady", "",
                        "test_fitting_".repeat(47)));
            }
            fleets.add(CoopNpcFleetSnapshot.create(id, "pirates", i == 0 ? "Nil" : "巡逻队", "corvus",
                    -3036, -5434, 0, 0, true, null, "", members));
        }
        return CoopMessages.npcFleetSet(SESSION, seq, 200, 100, CoopNpcFleetSetSnapshot.create(fleets).encode())
                .withSenderId("host");
    }

    private static byte[] frame(CoopMessages.Message message) {
        return (CoopMessages.encode(message) + '\n').getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> parts(CoopMessages.Message message) {
        return new String(CoopTcpSnapshotFrames.split(message.seq(), frame(message)), StandardCharsets.US_ASCII)
                .lines().toList();
    }

    private static void await(BooleanSupplier condition, Runnable frame) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < until) {
            frame.run();
            Thread.sleep(2);
        }
        assertTrue(condition.getAsBoolean(), "TCP room did not deliver before the test deadline");
    }
}
