package coop.net;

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
}
