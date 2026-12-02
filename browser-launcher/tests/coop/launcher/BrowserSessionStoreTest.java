package coop.launcher;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Deterministic session-policy checks: injected time and tokens, no sleeps or native processes. */
public final class BrowserSessionStoreTest {
    private static final long FIVE_MINUTES = 300_000L;
    private static final long TWELVE_HOURS = 12 * 3600_000L;
    private static int assertions;

    private static void check(boolean ok, String reason) {
        assertions++;
        if (!ok) throw new AssertionError(reason);
    }

    private static final class Fixture {
        final AtomicLong time;
        final BrowserSessionStore store;
        Fixture(long now, String prefix) {
            time = new AtomicLong(now);
            AtomicInteger sequence = new AtomicInteger();
            store = new BrowserSessionStore(time::get, () -> prefix + "-" + sequence.incrementAndGet());
        }
        BrowserSessionStore.Pairing pair() throws Exception { return store.pair(store.issuePageCode()); }
    }

    private static void rejected(BrowserSessionStore store, String code, BrowserSessionStore.Rejection reason) throws Exception {
        try { store.pair(code); }
        catch (BrowserSessionStore.PairingRejected failure) {
            check(failure.reason() == reason, "pairing rejects with the expected policy reason");
            return;
        }
        throw new AssertionError("pairing unexpectedly accepted a rejected operation");
    }

    private static void pageCodesAreIndependentAndSingleUse() throws Exception {
        Fixture fixture = new Fixture(1_000, "multiple-tabs");
        String first = fixture.store.issuePageCode(), second = fixture.store.issuePageCode();
        BrowserSessionStore.Pairing left = fixture.store.pair(first), right = fixture.store.pair(second);
        check(fixture.store.touch(left.id()) == left.session(), "first tab's handoff establishes its own session");
        check(fixture.store.touch(right.id()) == right.session(), "issuing another tab does not invalidate the first tab");
        check(!left.id().equals(right.id()) && !left.session().csrf.equals(right.session().csrf),
                "separate sessions receive separate identifiers and CSRF values");
        check(!left.id().equals(left.session().csrf) && !left.id().equals(first),
                "session id, CSRF value and handoff are independent token requests");
        rejected(fixture.store, first, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        rejected(fixture.store, second, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        rejected(fixture.store, null, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        check(fixture.store.touch(null) == null && fixture.store.touch("not-a-session") == null,
                "absent and unknown session identifiers remain unauthenticated");
    }

    private static void handoffsPreserveExactLifetimeAndCapacity() throws Exception {
        Fixture lifetime = new Fixture(0, "handoff-life");
        String exact = lifetime.store.issuePageCode();
        lifetime.time.set(FIVE_MINUTES);
        BrowserSessionStore.Pairing accepted = lifetime.store.pair(exact);
        check(lifetime.store.touch(accepted.id()) != null, "handoff is valid at exactly five minutes");
        String expired = lifetime.store.issuePageCode();
        lifetime.time.addAndGet(FIVE_MINUTES + 1);
        rejected(lifetime.store, expired, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        check(lifetime.store.touch(lifetime.pair().id()) != null, "expired handoff does not prevent a fresh local handoff");

        Fixture bounded = new Fixture(0, "bounded-pages");
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 65; i++) codes.add(bounded.store.issuePageCode());
        rejected(bounded.store, codes.get(0), BrowserSessionStore.Rejection.INVALID_HANDOFF);
        check(bounded.store.touch(bounded.store.pair(codes.get(1)).id()) != null,
                "capacity eviction removes the oldest outstanding handoff only");
        check(bounded.store.touch(bounded.store.pair(codes.get(64)).id()) != null,
                "latest outstanding handoff remains usable at capacity");
    }

    private static void failureWindowDoesNotConsumeBlockedCodes() throws Exception {
        Fixture fixture = new Fixture(0, "pair-limits");
        for (int i = 0; i < 5; i++) rejected(fixture.store, "bad-" + i, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        rejected(fixture.store, fixture.store.issuePageCode(), BrowserSessionStore.Rejection.RATE_LIMITED);
        try {
            fixture.store.checkPairingAllowed();
            throw new AssertionError("rate-limited transport body parsing should remain blocked");
        } catch(BrowserSessionStore.PairingRejected failure) {
            check(failure.reason() == BrowserSessionStore.Rejection.RATE_LIMITED,
                    "transport can reject the limit before parsing its JSON body");
        }
        fixture.time.set(FIVE_MINUTES);
        String retry = fixture.store.issuePageCode();
        rejected(fixture.store, retry, BrowserSessionStore.Rejection.RATE_LIMITED);
        fixture.time.incrementAndGet();
        BrowserSessionStore.Pairing recovered = fixture.store.pair(retry);
        check(fixture.store.touch(recovered.id()) != null,
                "window resets strictly after five minutes, and blocked attempt did not consume the handoff");
    }

    private static void successfulPairingResetsFailureCount() throws Exception {
        Fixture fixture = new Fixture(0, "reset-failures");
        for (int i = 0; i < 4; i++) rejected(fixture.store, "first-" + i, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        check(fixture.store.touch(fixture.pair().id()) != null, "success remains available before the failure threshold");
        for (int i = 0; i < 4; i++) rejected(fixture.store, "second-" + i, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        check(fixture.store.touch(fixture.pair().id()) != null, "successful pairing resets the failure count within the same window");
    }

    private static void httpAndWebSocketIdleBoundariesRemainDistinct() throws Exception {
        Fixture fixture = new Fixture(100, "idle-boundaries");
        BrowserSessionStore.Pairing paired = fixture.pair();
        fixture.time.addAndGet(TWELVE_HOURS - 1);
        check(fixture.store.streamActive(paired.session()), "WebSocket remains active just before twelve hours");
        fixture.time.incrementAndGet();
        check(!fixture.store.streamActive(paired.session()), "WebSocket is inactive at the exact twelve-hour boundary");
        check(fixture.store.touch(paired.id()) == paired.session(), "HTTP accepts its exact twelve-hour idle boundary");
        check(fixture.store.streamActive(paired.session()), "HTTP access renews the session used by an existing WebSocket");
        fixture.time.addAndGet(TWELVE_HOURS + 1);
        check(fixture.store.touch(paired.id()) == null, "HTTP rejects a session one millisecond beyond its idle lifetime");
        fixture.time.set(100);
        check(fixture.store.touch(paired.id()) == null, "an expired session identifier stays removed after clock adjustment");

        Fixture stream = new Fixture(0, "nonrenewing-stream");
        BrowserSessionStore.Pairing watched = stream.pair();
        stream.time.set(TWELVE_HOURS - 1);
        check(stream.store.streamActive(watched.session()), "observing stream validity does not itself expire a fresh session");
        stream.time.addAndGet(2);
        check(!stream.store.streamActive(watched.session()) && stream.store.touch(watched.id()) == null,
                "WebSocket activity never renews HTTP session lifetime");
    }

    private static void httpAccessRenewsAnIdleSession() throws Exception {
        Fixture fixture = new Fixture(0, "sliding-access");
        BrowserSessionStore.Pairing paired = fixture.pair();
        long elevenHours = 11 * 3600_000L;
        fixture.time.addAndGet(elevenHours);
        check(fixture.store.touch(paired.id()) == paired.session(), "authenticated access renews a session before expiry");
        fixture.time.addAndGet(elevenHours);
        check(fixture.store.touch(paired.id()) == paired.session(), "idle lifetime slides instead of expiring at absolute creation age");
    }

    private static void sessionCapacityConsumesThenReleasesHandoffs() throws Exception {
        Fixture fixture = new Fixture(0, "session-capacity");
        List<BrowserSessionStore.Pairing> sessions = new ArrayList<>();
        for (int i = 0; i < 16; i++) sessions.add(fixture.pair());
        for (BrowserSessionStore.Pairing paired : sessions)
            check(fixture.store.touch(paired.id()) == paired.session(), "each of sixteen allowed local sessions is independently accessible");
        String full = fixture.store.issuePageCode();
        rejected(fixture.store, full, BrowserSessionStore.Rejection.SESSION_LIMIT);
        rejected(fixture.store, full, BrowserSessionStore.Rejection.INVALID_HANDOFF);
        fixture.time.set(TWELVE_HOURS);
        rejected(fixture.store, fixture.store.issuePageCode(), BrowserSessionStore.Rejection.SESSION_LIMIT);
        fixture.time.incrementAndGet();
        BrowserSessionStore.Pairing fresh = fixture.pair();
        check(fixture.store.touch(fresh.id()) == fresh.session(), "expired sessions free capacity for a new local connection");
        check(fixture.store.touch(sessions.get(0).id()) == null && fixture.store.touch(sessions.get(15).id()) == null,
                "expired capacity entries are removed rather than remaining authenticatable");
    }

    private static void stateAndDependenciesRemainPerInstance() throws Exception {
        // Identical injected inputs deliberately produce identical token strings.
        // Each store must still own separate handoffs, sessions and download maps.
        Fixture first = new Fixture(100, "repeatable"), second = new Fixture(100, "repeatable");
        String leftCode = first.store.issuePageCode(), rightCode = second.store.issuePageCode();
        check(leftCode.equals(rightCode), "handoff generation uses the supplied deterministic token source");
        BrowserSessionStore.Pairing left = first.store.pair(leftCode), right = second.store.pair(rightCode);
        check(left.id().equals(right.id()) && left.session().csrf.equals(right.session().csrf),
                "same explicit inputs produce the same result without hidden clock or entropy reads");
        check(first.store.touch(left.id()) == left.session() && second.store.touch(right.id()) == right.session()
                && left.session() != right.session(), "identical identifiers in separate bridges never share session state");
        Path reportFile=Files.createTempFile("coop-session-report-", ".zip");
        try { left.session().downloads.put("report", coop.diagnostics.CoopSavedReport.capture(reportFile)); } finally { Files.deleteIfExists(reportFile); }
        check(right.session().downloads.isEmpty(), "per-session diagnostic registrations do not leak into another bridge");
        first.time.addAndGet(TWELVE_HOURS + 1);
        check(first.store.touch(left.id()) == null && second.store.touch(right.id()) == right.session(),
                "expiry in one store does not revoke the other store's session");

        Fixture other = new Fixture(0, "other-install");
        check(other.store.touch(right.id()) == null, "an unpaired different installation cannot use another installation's session");
        String foreign = second.store.issuePageCode();
        rejected(other.store, foreign, BrowserSessionStore.Rejection.INVALID_HANDOFF);
    }

    public static void main(String[] args) throws Exception {
        pageCodesAreIndependentAndSingleUse();
        handoffsPreserveExactLifetimeAndCapacity();
        failureWindowDoesNotConsumeBlockedCodes();
        successfulPairingResetsFailureCount();
        httpAndWebSocketIdleBoundariesRemainDistinct();
        httpAccessRenewsAnIdleSession();
        sessionCapacityConsumesThenReleasesHandoffs();
        stateAndDependenciesRemainPerInstance();
        System.out.println("PASS " + assertions + " assertions (deterministic per-instance handoff/session policy; no sleeping)");
    }
}
