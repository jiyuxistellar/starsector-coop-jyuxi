package coop.util;

import java.util.ArrayList;
import java.util.List;

/** Scalar observations owned by one transport lifecycle. Only the existing reporter formats rows. */
public final class CoopNetworkDiagnostics {
    public enum Event {
        ATTACH, CHANNEL_CLOSED, TCP_EOF, TCP_READ_FAILURE, TCP_WRITE_FAILURE,
        OUTBOUND_QUEUE_CAP, HANDSHAKE_DEADLINE, BAD_FRAMES, EXPLICIT_DROP, PEER_LEFT,
        LOCAL_SHUTDOWN, GRACE_STARTED, RESUME_REQUEST_SENT, RESUME_ACCEPTED,
        RESUME_REJECTED, GRACE_EXPIRED, GRACE_ENDED, STALE_CONTROL, SENDER_MISMATCH;
        boolean drop() {
            return switch (this) {
                case CHANNEL_CLOSED, TCP_EOF, TCP_READ_FAILURE, TCP_WRITE_FAILURE,
                     OUTBOUND_QUEUE_CAP, HANDSHAKE_DEADLINE, BAD_FRAMES, EXPLICIT_DROP -> true;
                default -> false;
            };
        }
    }
    public enum Failure { NONE, SOCKET, CLOSED_CHANNEL, IO, RUNTIME, OTHER }
    private static final class Peer {
        long generation, inbound, inboundPeak, controls, controlPeak, outbound, outboundPeak, bytes, bytesPeak;
        boolean live, proven, dirty;
        Event first, last, firstDrop, lastDrop;
        long firstDropGeneration, lastDropGeneration;
        Failure failure = Failure.NONE;
        final long[] events = new long[Event.values().length];
    }
    // Process-local diagnostic identity only; never used by gameplay or wire authentication.
    private static final java.util.concurrent.atomic.AtomicLong NEXT_LIFECYCLE = new java.util.concurrent.atomic.AtomicLong();
    private final long lifecycle = NEXT_LIFECYCLE.incrementAndGet();
    private final Peer[] peers;
    private final String role;
    private long deferred, deferredPeak;
    private boolean closed;

    public CoopNetworkDiagnostics(String role, int slots) {
        this.role = "HOST".equals(role) ? "HOST" : "GUEST".equals(role) ? "GUEST" : "NONE";
        peers = new Peer[Math.max(1, Math.min(8, slots))];
        for (int i = 0; i < peers.length; i++) peers[i] = new Peer();
    }
    public static Failure failure(Throwable error) {
        if (error == null) return Failure.NONE;
        if (error instanceof java.net.SocketException) return Failure.SOCKET;
        if (error instanceof java.nio.channels.ClosedChannelException) return Failure.CLOSED_CHANNEL;
        if (error instanceof java.io.IOException) return Failure.IO;
        if (error instanceof RuntimeException) return Failure.RUNTIME;
        return Failure.OTHER;
    }
    public synchronized void queue(int slot, long generation, boolean live, boolean proven,
                                   long inbound, long controls, long outbound, long bytes) {
        if (closed || slot < 0 || slot >= peers.length) return;
        Peer p = peers[slot]; p.dirty = true; p.generation = generation; p.live = live; p.proven = proven;
        p.inbound = Math.max(0, inbound); p.inboundPeak = Math.max(p.inboundPeak, p.inbound);
        p.controls = Math.max(0, controls); p.controlPeak = Math.max(p.controlPeak, p.controls);
        p.outbound = Math.max(0, outbound); p.outboundPeak = Math.max(p.outboundPeak, p.outbound);
        p.bytes = Math.max(0, bytes); p.bytesPeak = Math.max(p.bytesPeak, p.bytes);
    }
    public synchronized void deferred(long count) {
        if (closed) return;
        deferred = Math.max(0, count); deferredPeak = Math.max(deferredPeak, deferred);
    }
    public synchronized void event(int slot, long generation, Event event, Failure failure) {
        if (closed || event == null || slot < 0 || slot >= peers.length) return;
        Peer p = peers[slot]; p.dirty = true; p.generation = generation;
        if (p.first == null) p.first = event;
        p.last = event; p.events[event.ordinal()]++;
        if (event.drop()) {
            if (p.firstDrop == null) { p.firstDrop = event; p.firstDropGeneration = generation; }
            p.lastDrop = event; p.lastDropGeneration = generation;
        }
        if (failure != null && failure != Failure.NONE && p.failure == Failure.NONE) p.failure = failure;
    }
    public synchronized void close() { closed = true; }
    synchronized boolean closed() { return closed; }
    /** Called only by the diagnostic worker; no transport/engine objects are read. */
    synchronized List<String> drainRows() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < peers.length; i++) {
            Peer p = peers[i]; if (!p.dirty) continue;
            rows.add("Coop perf tcp lifecycle=" + lifecycle + " role=" + role + " slot=" + i + " generation=" + p.generation
                    + " live=" + p.live + " proven=" + p.proven + " inboundTotal=" + p.inbound
                    + " inboundTotalPeak=" + p.inboundPeak + " control=" + p.controls + " controlPeak=" + p.controlPeak
                    + " deferred=" + deferred + " deferredPeak=" + deferredPeak + " outbound=" + p.outbound
                    + " outboundPeak=" + p.outboundPeak + " outboundBytes=" + p.bytes + " outboundBytesPeak=" + p.bytesPeak);
            if (p.first != null) {
                StringBuilder row = new StringBuilder("Coop perf reconnect lifecycle=").append(lifecycle).append(" role=").append(role).append(" slot=").append(i)
                        .append(" generation=").append(p.generation).append(" first=").append(p.first)
                        .append(" last=").append(p.last).append(" firstDrop=").append(p.firstDrop == null ? "NONE" : p.firstDrop)
                        .append(" firstDropGeneration=").append(p.firstDropGeneration)
                        .append(" lastDrop=").append(p.lastDrop == null ? "NONE" : p.lastDrop)
                        .append(" lastDropGeneration=").append(p.lastDropGeneration)
                        .append(" failure=").append(p.failure);
                for (Event e : Event.values()) if (p.events[e.ordinal()] != 0) row.append(' ').append(e).append('=').append(p.events[e.ordinal()]);
                rows.add(row.toString());
            }
            p.dirty = false; p.first = p.last = p.firstDrop = p.lastDrop = null; p.firstDropGeneration = p.lastDropGeneration = 0L; p.failure = Failure.NONE;
            java.util.Arrays.fill(p.events, 0L);
            p.inboundPeak = p.inbound; p.controlPeak = p.controls; p.outboundPeak = p.outbound; p.bytesPeak = p.bytes;
        }
        deferredPeak = deferred;
        return rows;
    }
}
