package coop.net;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Consumer;

/** One wiretap's bounded, optional diagnostic output. Never runs game API or socket work. */
final class CoopWiretapAsyncSink implements Consumer<String>, AutoCloseable {
    static final int MAX_PENDING_LINES = 256;
    static final long MAX_PENDING_PAYLOAD_BYTES = 512L * 1024;
    record Snapshot(int queuedLines, long queuedPayloadBytes, long offered, long written,
                    long dropped, long failed, boolean workerStarted, boolean closed) {}

    private final Consumer<String> output;
    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private final int lineLimit;
    private final long payloadLimit;
    private long queuedBytes, offered, written, dropped, failed, announcedDropped, announcedFailed;
    private boolean closed;
    private Thread worker;

    CoopWiretapAsyncSink(Consumer<String> output) {
        this(output, MAX_PENDING_LINES, MAX_PENDING_PAYLOAD_BYTES);
    }

    CoopWiretapAsyncSink(Consumer<String> output, int lineLimit, long payloadLimit) {
        this.output = Objects.requireNonNull(output, "output");
        if (lineLimit < 1 || payloadLimit < 2) throw new IllegalArgumentException("diagnostic queue bounds");
        this.lineLimit = lineLimit;
        this.payloadLimit = payloadLimit;
    }

    /** Enqueue only. A full or closed diagnostic queue cannot stall combat or grow without bound. */
    @Override public void accept(String line) {
        Objects.requireNonNull(line, "line");
        synchronized (this) {
            offered++;
            long bytes = 2L * line.length(); // conservative retained UTF-16 payload, plus bounded entry overhead
            if (closed || bytes > payloadLimit || pending.size() >= lineLimit || queuedBytes + bytes > payloadLimit) {
                dropped++;
                return;
            }
            pending.addLast(line);
            queuedBytes += bytes;
            if (worker == null) {
                try {
                    worker = new Thread(this::drain, "coop-wiretap-log");
                    worker.setDaemon(true);
                    worker.start(); // serialize first start with close; no logger or game API under this lock
                } catch (RuntimeException | LinkageError unavailable) {
                    failed++;
                    dropped += pending.size();
                    pending.clear(); queuedBytes = 0;
                    closed = true;
                }
            }
            notifyAll();
        }
    }

    private void drain() {
        try {
            while (true) {
                String line, notice;
                synchronized (this) {
                    while (pending.isEmpty() && !closed) {
                        try { wait(); }
                        catch (InterruptedException interrupted) { /* diagnostic output has no interrupt-driven game work */ }
                    }
                    if (closed) return;
                    line = pending.removeFirst(); queuedBytes -= 2L * line.length();
                    notice = dropped > announcedDropped || failed > announcedFailed
                            ? "Coop wiretap async output droppedTraceLines=" + dropped + " failedWrites=" + failed
                              + " queuedLines=" + pending.size() + " queuedPayloadBytes=" + queuedBytes
                              + " (diagnostics only; protocol/event delivery unchanged)" : null;
                    announcedDropped = dropped; announcedFailed = failed;
                }
                // Logger/appender work stays outside this monitor. Even a stuck disk logger
                // cannot hold the producer or close() lock. At most one line is in flight.
                if (notice != null) write(notice, false);
                write(line, true);
            }
        } finally {
            synchronized (this) { notifyAll(); }
        }
    }

    private void write(String line, boolean payload) {
        synchronized (this) { if (closed) { if (payload) dropped++; return; } }
        try {
            output.accept(line);
            synchronized (this) { written++; }
        } catch (RuntimeException | LinkageError unavailable) {
            synchronized (this) { failed++; }
        }
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(pending.size(), queuedBytes, offered, written, dropped, failed, worker != null, closed);
    }

    /** Stop accepting and discard pending diagnostics; never join a potentially blocked appender. */
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        dropped += pending.size();
        pending.clear(); queuedBytes = 0;
        notifyAll();
    }

    boolean awaitStopped(long millis) throws InterruptedException {
        Thread current;
        synchronized (this) { current = worker; }
        if (current == null) return true;
        current.join(Math.max(1L, millis));
        return !current.isAlive();
    }
}
