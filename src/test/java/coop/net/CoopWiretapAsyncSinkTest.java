package coop.net;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CoopWiretapAsyncSinkTest {
    @AfterEach void resetRegistration() {
        CoopWiretap.setActiveForTesting(null);
        CoopWiretap.setEnabledForTesting(false);
        CoopWiretap.setSampleIntervalForTesting(CoopWiretap.DEFAULT_SAMPLE_INTERVAL);
    }

    private static void await(CountDownLatch signal) throws InterruptedException {
        assertTrue(signal.await(3, TimeUnit.SECONDS), "controlled logger action completed");
    }

    @Test void slowAppenderNeverBlocksCombatOffersAndBothQueueBoundsHold() throws Exception {
        var started = new CountDownLatch(1); var release = new CountDownLatch(1);
        var sink = new CoopWiretapAsyncSink(line -> {
            started.countDown();
            try { release.await(); } catch (InterruptedException failure) { throw new AssertionError(failure); }
        });
        try {
            sink.accept("first"); await(started);
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                for (int i = 0; i < 10000; i++) sink.accept("x".repeat(4096));
            });
            var snapshot = sink.snapshot();
            assertTrue(snapshot.queuedLines() <= CoopWiretapAsyncSink.MAX_PENDING_LINES);
            assertTrue(snapshot.queuedPayloadBytes() <= CoopWiretapAsyncSink.MAX_PENDING_PAYLOAD_BYTES);
            assertTrue(snapshot.queuedLines() > 0); assertTrue(snapshot.dropped() > 0);
            assertEquals(10001, snapshot.offered());
            assertEquals(0, snapshot.written(), "the controlled appender is still blocked");
            assertTimeoutPreemptively(Duration.ofSeconds(1), sink::close);
            assertEquals(0, sink.snapshot().queuedLines());
            assertEquals(0, sink.snapshot().queuedPayloadBytes());
        } finally { sink.close(); release.countDown(); assertTrue(sink.awaitStopped(3000)); }
    }

    @Test void pressureDropsAreReportedAndRetainedLinesKeepOrderWithoutTruncation() throws Exception {
        var started = new CountDownLatch(1); var release = new CountDownLatch(1);
        var completed = new CountDownLatch(4); List<String> lines = java.util.Collections.synchronizedList(new ArrayList<>());
        var sink = new CoopWiretapAsyncSink(line -> {
            if (line.equals("first")) { started.countDown(); try { release.await(); } catch (InterruptedException failure) { throw new AssertionError(failure); } }
            lines.add(line); completed.countDown();
        }, 2, 1000);
        try {
            sink.accept("first"); await(started);
            sink.accept("body=" + "a".repeat(100)); sink.accept("last"); sink.accept("dropped");
            assertEquals(1, sink.snapshot().dropped());
            release.countDown(); await(completed);
            assertEquals("first", lines.get(0));
            assertTrue(lines.get(1).contains("droppedTraceLines=1"), lines.toString());
            assertEquals("body=" + "a".repeat(100), lines.get(2));
            assertEquals("last", lines.get(3));
            assertFalse(lines.contains("dropped"));
        } finally { release.countDown(); sink.close(); assertTrue(sink.awaitStopped(3000)); }
    }

    @Test void oversizeDiagnosticIsRejectedBeforeStartingAWorker() throws Exception {
        var output = new AtomicInteger(); var sink = new CoopWiretapAsyncSink(line -> output.incrementAndGet(), 2, 16);
        sink.accept("x".repeat(9));
        assertEquals(1, sink.snapshot().dropped());
        assertEquals(0, sink.snapshot().queuedPayloadBytes());
        assertFalse(sink.snapshot().workerStarted());
        sink.close(); assertTrue(sink.awaitStopped(100)); assertEquals(0, output.get());
    }

    @Test void aFailingAppenderCannotEscapeToTheProducerAndWorkerCanContinue() throws Exception {
        var first = new AtomicInteger(); var success = new CountDownLatch(1);
        var sink = new CoopWiretapAsyncSink(line -> {
            if (first.getAndIncrement() == 0) throw new IllegalStateException("controlled appender failure");
            if (line.equals("second")) success.countDown();
        });
        try {
            assertDoesNotThrow(() -> sink.accept("first")); sink.accept("second"); await(success);
            assertEquals(1, sink.snapshot().failed());
        } finally { sink.close(); assertTrue(sink.awaitStopped(3000)); }
    }

    @Test void closingIdleOrBlockedOutputIsIdempotentAndRejectsAllLateWork() throws Exception {
        var sink = new CoopWiretapAsyncSink(line -> fail("closed sink must not create a worker"));
        sink.close(); sink.close(); sink.accept("late");
        assertFalse(sink.snapshot().workerStarted());
        assertTrue(sink.snapshot().closed()); assertEquals(1, sink.snapshot().dropped());
        assertTrue(sink.awaitStopped(100));
    }

    @Test void explicitFullWiretapStillLogsEveryRawPayloadThroughTheProductionQueue() throws Exception {
        var completed = new CountDownLatch(20); List<String> lines = java.util.Collections.synchronizedList(new ArrayList<>());
        var sink = new CoopWiretapAsyncSink(line -> { lines.add(line); completed.countDown(); });
        var tap = new CoopWiretap(() -> 1000, sink);
        try {
            CoopWiretap.setEnabledForTesting(true); CoopWiretap.setSampleIntervalForTesting(1);
            for (int i = 0; i < 20; i++) {
                String body = i + "-" + "payload".repeat(100);
                String packet = CoopMessages.datagram("s", "sender", CoopMessages.Type.COMBAT_AUTHORITY_FRAME, i, 7, body);
                tap.recordSend(packet, packet.length());
            }
            await(completed); assertEquals(20, lines.size());
            for (int i = 0; i < 20; i++) assertTrue(lines.get(i).endsWith("body=" + i + "-" + "payload".repeat(100)), lines.get(i));
            assertEquals(0, sink.snapshot().dropped());
        } finally { tap.close(); assertTrue(sink.awaitStopped(3000)); }
    }

    @Test void closingAnOldWiretapCannotClearTheReplacementRegistration() {
        List<String> oldLines = new ArrayList<>(), newLines = new ArrayList<>();
        var old = new CoopWiretap(() -> 1000, oldLines::add);
        var replacement = new CoopWiretap(() -> 1000, newLines::add);
        CoopWiretap.setEnabledForTesting(true); CoopWiretap.setSampleIntervalForTesting(1);
        CoopWiretap.setActiveForTesting(old); CoopWiretap.setActiveForTesting(replacement);
        old.close(); old.close();
        String packet = CoopMessages.datagram("s", "sender", CoopMessages.Type.FLEET_SNAPSHOT, 1, 7, "payload");
        CoopWiretap.noteSend(packet, packet.length()); old.recordSend(packet, packet.length());
        assertTrue(oldLines.isEmpty()); assertEquals(1, newLines.size());
        replacement.close(); CoopWiretap.noteSend(packet, packet.length()); assertEquals(1, newLines.size());
    }

    @Test void disabledWiretapNeverStartsAnOutputWorkerAndReconnectRetainsItsOpenSink() throws Exception {
        var written = new CountDownLatch(1); var sink = new CoopWiretapAsyncSink(line -> written.countDown());
        var tap = new CoopWiretap(() -> 1000, sink);
        try {
            String packet = CoopMessages.datagram("s", "sender", CoopMessages.Type.FLEET_SNAPSHOT, 1, 7, "payload");
            CoopWiretap.setEnabledForTesting(false); tap.recordSend(packet, packet.length());
            assertFalse(sink.snapshot().workerStarted());
            tap.sessionEnded(); tap.sessionStarted(); assertFalse(sink.snapshot().closed());
            CoopWiretap.setEnabledForTesting(true); tap.recordSend(packet, packet.length()); await(written);
        } finally { tap.close(); assertTrue(sink.awaitStopped(3000)); }
    }

    @Test void installingANewPumpReleasesThePreviousDiagnosticSinkWithoutStartingIt() throws Exception {
        var output = new CoopWiretapAsyncSink(line -> fail("no traffic was offered"));
        var previous = new CoopWiretap(() -> 1000, output);
        CoopWiretap.setActiveForTesting(previous);
        var replacement = CoopWiretap.installFresh(() -> 2000);
        try {
            assertTrue(output.snapshot().closed(), "fresh pump must release its predecessor's owned diagnostic worker");
            assertFalse(output.snapshot().workerStarted(), "quiet replacement must not start an old logger worker");
            previous.close(); previous.sessionStarted(); previous.sessionEnded();
            assertTrue(output.awaitStopped(100));
        } finally { replacement.close(); }
    }
}
