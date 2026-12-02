package coop.launcher;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Per-bridge owner of local handoffs, sessions and pairing limits.
 *
 * <p>Time and tokens are inputs, so expiry and replay policy can be checked
 * without sleeping or changing the process clock. HTTP parsing, origin checks,
 * CSRF comparisons and cookie serialization remain transport responsibilities.
 */
final class BrowserSessionStore {
    private static final long HANDOFF_MILLIS = 300_000L;
    private static final long PAIR_WINDOW_MILLIS = 300_000L;
    private static final long SESSION_IDLE_MILLIS = 12 * 3600_000L;
    private static final int MAX_HANDOFFS = 64;
    private static final int MAX_SESSIONS = 16;
    private static final int MAX_PAIR_FAILURES = 5;

    enum Rejection { RATE_LIMITED, INVALID_HANDOFF, SESSION_LIMIT }

    static final class PairingRejected extends Exception {
        private final Rejection reason;
        PairingRejected(Rejection reason) { super(reason.name()); this.reason = reason; }
        Rejection reason() { return reason; }
    }

    static final class Session {
        final String csrf;
        final Map<String,coop.diagnostics.CoopSavedReport> downloads = Collections.synchronizedMap(new LinkedHashMap<>());
        private volatile long last;
        private Session(String csrf, long last) { this.csrf = csrf; this.last = last; }
    }

    record Pairing(String id, Session session) { }

    private final LongSupplier milliseconds;
    private final Supplier<String> tokens;
    private final Map<String,Session> sessions = new ConcurrentHashMap<>();
    private final LinkedHashMap<String,Long> handoffs = new LinkedHashMap<>();
    private int failedPairs;
    private long pairWindow;

    BrowserSessionStore(LongSupplier milliseconds, Supplier<String> tokens) {
        this.milliseconds = Objects.requireNonNull(milliseconds, "milliseconds");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        pairWindow = milliseconds.getAsLong();
    }

    synchronized String issuePageCode() {
        long now = milliseconds.getAsLong();
        handoffs.entrySet().removeIf(entry -> now - entry.getValue() > HANDOFF_MILLIS);
        while (handoffs.size() >= MAX_HANDOFFS) handoffs.remove(handoffs.keySet().iterator().next());
        String code = tokens.get();
        handoffs.put(code, now);
        return code;
    }

    synchronized Pairing pair(String code) throws PairingRejected {
        long now = milliseconds.getAsLong();
        checkPairingAllowed(now);
        Long issued = code == null ? null : handoffs.remove(code);
        if (issued == null || now - issued > HANDOFF_MILLIS) {
            failedPairs++;
            throw new PairingRejected(Rejection.INVALID_HANDOFF);
        }
        sessions.entrySet().removeIf(entry -> now - entry.getValue().last > SESSION_IDLE_MILLIS);
        // Consume the handoff before checking capacity, as with the previous bridge policy.
        if (sessions.size() >= MAX_SESSIONS) throw new PairingRejected(Rejection.SESSION_LIMIT);
        Session session = new Session(tokens.get(), now);
        String id = tokens.get();
        sessions.put(id, session);
        failedPairs = 0;
        return new Pairing(id, session);
    }

    /** Let the transport preserve rate-limit rejection before parsing a pairing body. */
    synchronized void checkPairingAllowed() throws PairingRejected {
        checkPairingAllowed(milliseconds.getAsLong());
    }

    private void checkPairingAllowed(long now) throws PairingRejected {
        if (now - pairWindow > PAIR_WINDOW_MILLIS) { pairWindow = now; failedPairs = 0; }
        if (failedPairs >= MAX_PAIR_FAILURES) throw new PairingRejected(Rejection.RATE_LIMITED);
    }

    /** HTTP accepts the exact twelve-hour boundary and renews the idle timestamp. */
    Session touch(String id) {
        Session session = id == null ? null : sessions.get(id);
        long now = milliseconds.getAsLong();
        if (session == null || now - session.last > SESSION_IDLE_MILLIS) {
            if (id != null) sessions.remove(id);
            return null;
        }
        session.last = now;
        return session;
    }

    /** Preserve the existing WebSocket loop's strict, non-renewing idle boundary. */
    boolean streamActive(Session session) {
        return milliseconds.getAsLong() - session.last < SESSION_IDLE_MILLIS;
    }
}
