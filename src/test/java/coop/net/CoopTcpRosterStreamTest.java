package coop.net;

import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSnapshot;
import java.util.ArrayList;
import java.util.Arrays;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopTcpRosterStreamTest {
    private final CoopTcpRosterStream sender = new CoopTcpRosterStream();
    private final CoopTcpRosterStream receiver = new CoopTcpRosterStream();

    private static String line(ByteBuffer b) {
        return StandardCharsets.US_ASCII.decode(b).toString().stripTrailing();
    }

    private static byte[] wire(CoopMessages.Message m) {
        return (CoopMessages.encode(m) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test void negotiatedRostersWaitForTheCorrectCreditAndReassembleExactly() {
        var m = CoopMessages.npcFleetSet("s", 17, 100, 1, "数据-ab".repeat(55_000)).withSenderId("host");
        byte[] data = wire(m);
        assertFalse(sender.start(m, data, 0));
        sender.enable();
        assertTrue(sender.start(m, data, 0));
        var first = line(sender.takeNext(true, 1));
        var second = line(sender.takeNext(true, 1));
        assertNull(sender.takeNext(true, 1));
        sender.credit(CoopTcpRosterStream.CREDIT + "18 " + CoopTcpRosterStream.PART_BYTES, 2);
        assertNull(sender.takeNext(true, 2));
        assertNull(receiver.accept(first));
        assertNull(receiver.accept(second));
        sender.credit(line(receiver.takeNext(false, 2)), 2);
        CoopMessages.Message delivered = null;
        for (ByteBuffer next; (next = sender.takeNext(true, 3)) != null;) {
            delivered = receiver.accept(line(next));
            sender.credit(line(receiver.takeNext(false, 3)), 3);
        }
        assertEquals(m, delivered);
        assertFalse(sender.busy());
    }

    @Test void missingCreditFallsBackOnceAndAReplacementStartsFromByteZero() {
        var m = CoopMessages.npcFleetSet("s", 24, 100, 1, "spec".repeat(90_000)).withSenderId("host");
        sender.enable();
        assertTrue(sender.start(m, wire(m), 100));
        assertNull(receiver.accept(line(sender.takeNext(true, 110))));
        assertNull(sender.fallbackIfStalled(111));
        assertSame(m, sender.fallbackIfStalled(11_000));
        assertFalse(sender.start(m, wire(m), 11_001));
        receiver.reset();
        assertFalse(receiver.busy());
        sender.enable();
        assertTrue(sender.start(m, wire(m), 12_000));
        assertNull(receiver.accept(line(sender.takeNext(true, 12_001))));
        assertSame(m, sender.reset());
    }

    @Test void incompressibleAndShortTailPartsStayWithinTheirLogicalBounds() {
        byte[] raw = new byte[3 * CoopTcpRosterStream.PART_BYTES + 7];
        new Random(243).nextBytes(raw);
        var m = CoopMessages.npcFleetSet("s", 29, 1, 1, "test");
        sender.enable();
        assertTrue(sender.start(m, raw, 0));
        String first = line(sender.takeNext(true, 1));
        String second = line(sender.takeNext(true, 1));
        assertTrue(first.contains(" r "));
        assertNull(receiver.accept(first));
        assertNull(receiver.accept(second));
        sender.credit(line(receiver.takeNext(false, 1)), 1);
        assertNull(receiver.accept(line(sender.takeNext(true, 1))));
        String last = line(sender.takeNext(true, 1));
        assertTrue(last.contains(" " + (3 * CoopTcpRosterStream.PART_BYTES) + " r "));
    }

    @Test void incidentSizedRosterSurvivesOneThreeSecondStallAndAReplacementWhileTheOtherPeerFinishes() {
        var roster = incidentRoster();
        byte[] frame = wire(roster);
        assertEquals(1_214_336, frame.length);
        var fastSender = new CoopTcpRosterStream();
        var fastReceiver = new CoopTcpRosterStream();
        sender.enable();
        fastSender.enable();
        assertTrue(sender.start(roster, frame, 0));
        assertTrue(fastSender.start(roster, frame, 0));
        assertNull(receiver.accept(line(sender.takeNext(true, 1))));
        String obsoleteSecondPart = line(sender.takeNext(true, 1));
        assertNull(sender.takeNext(true, 3001), "the slow seat still has only two parts in flight");
        assertNull(sender.fallbackIfStalled(3001));
        var receivedFast = finish(fastSender, fastReceiver, 50);
        assertEquals(roster, receivedFast, "the fast seat completes while the slow seat holds a partial roster");

        assertSame(roster, sender.reset());
        receiver.reset();
        assertThrows(IllegalArgumentException.class, () -> receiver.accept(obsoleteSecondPart));
        sender.enable();
        assertTrue(sender.start(roster, frame, 3001));
        var recovered = finish(sender, receiver, 3002);
        assertEquals(roster, recovered);
        var view = CoopNpcFleetSetSnapshot.decode(CoopMessages.payload(recovered).requiredString("set"));
        assertEquals(95, view.fleets().size());
        assertEquals(4608, view.fleets().stream().mapToInt(fleet -> fleet.members().size()).sum());
        assertFalse(sender.busy());
        assertFalse(fastSender.busy());

        var legacy = new CoopTcpSnapshotFrames.Assembly();
        var oldFrames = new String(CoopTcpSnapshotFrames.split(roster.seq(), frame),
                StandardCharsets.US_ASCII).lines().toList();
        for (String part : oldFrames.subList(0, oldFrames.size() - 1)) assertNull(legacy.accept(part));
        assertEquals(roster, legacy.accept(oldFrames.get(oldFrames.size() - 1)));
    }

    private static CoopMessages.Message finish(CoopTcpRosterStream producer, CoopTcpRosterStream consumer, long now) {
        CoopMessages.Message complete = null;
        for (ByteBuffer next; (next = producer.takeNext(true, now)) != null;) {
            assertNull(complete, "one logical roster yields one publication");
            complete = consumer.accept(line(next));
            producer.credit(line(consumer.takeNext(false, now)), now);
        }
        return complete;
    }

    private static CoopMessages.Message incidentRoster() {
        // Ship counts and the first published frame size come from the anonymized Nov 29 replay.
        int[] counts = {1, 288, 153, 21, 12, 4, 5, 3, 5, 7, 10, 11, 2, 3, 8, 3, 4, 6, 4, 4,
                269, 260, 270, 27, 273, 3, 130, 86, 12, 3, 14, 11, 7, 5, 7, 27, 0, 6, 3, 4,
                12, 7, 2, 7, 23, 4, 4, 7, 298, 265, 298, 183, 255, 297, 12, 17, 5, 5, 14, 14,
                8, 5, 43, 4, 6, 11, 9, 7, 6, 6, 3, 11, 7, 8, 12, 9, 32, 261, 6, 11, 13, 17,
                9, 13, 20, 15, 12, 6, 1, 300, 6, 5, 18, 2, 6};
        int ships = Arrays.stream(counts).sum();
        int extra = 0;
        for (int attempt = 0; attempt < 4; attempt++) {
            var random = new Random(198733);
            var fleets = new ArrayList<CoopNpcFleetSnapshot>();
            int index = 0;
            for (int i = 0; i < counts.length; i++) {
                var members = new ArrayList<CoopFleetSnapshot.Member>();
                for (int j = 0; j < counts[i]; j++) {
                    int length = 1 + extra / ships + (index++ < extra % ships ? 1 : 0);
                    var refit = new StringBuilder(length);
                    for (int k = 0; k < length; k++) refit.append((char) ('a' + random.nextInt(26)));
                    members.add(new CoopFleetSnapshot.Member("ship-" + i + "-" + j, "lasher", "lasher_Standard",
                            "Ship " + j, "", .7f, 1f, "", "", "", false, 0, "", "", refit.toString()));
                }
                fleets.add(CoopNpcFleetSnapshot.create("fleet-" + i, "pirates", "Fleet " + i, "corvus",
                        i, 0, 0, 0, true, null, "", members));
            }
            var set = CoopNpcFleetSetSnapshot.create(fleets);
            var message = CoopMessages.npcFleetSet("incident-sized-room", 71, 1, 1, set.encode()).withSenderId("host");
            int delta = 1_214_336 - wire(message).length;
            if (delta == 0) return message;
            extra += delta;
            assertTrue(extra >= 0, "fleet fixture exceeded the reported frame size");
        }
        throw new AssertionError("Cannot calibrate the fleet fixture to the reported frame size");
    }
}
