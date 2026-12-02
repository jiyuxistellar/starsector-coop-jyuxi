package coop.net;

import coop.session.CoopSessionState;
import coop.util.CoopLog;

import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Session-scoped reliable admission and receipts. Reconnect keeps the same dedup ledger. */
final class CoopReliableReceiveFlow {
    private static final int MAX_APPLIED_SEQUENCES = 2048;

    private final CoopNetService transport;
    private final CoopSessionState session;
    private final BooleanSupplier gameplayActive;
    private final Function<CoopMessages.Message, String> authenticatedGuest;
    private final LongSupplier clock;
    private final CoopReliableInboundLedger reliableInbound = new CoopReliableInboundLedger(MAX_APPLIED_SEQUENCES);

    CoopReliableReceiveFlow(CoopNetService transport, CoopSessionState session, BooleanSupplier gameplayActive,
            Function<CoopMessages.Message, String> authenticatedGuest, LongSupplier clock) {
        this.transport = transport;
        this.session = session;
        this.gameplayActive = gameplayActive;
        this.authenticatedGuest = authenticatedGuest;
        this.clock = clock;
    }

    boolean admitOneShot(CoopMessages.Message message, boolean preDropProven) {
        String sender = admittedSender(message, preDropProven);
        if (sender == null) return false;
        // Record before dispatch, even if the handler throws. A duplicate still earns a fresh ACK.
        if (reliableInbound.record(sender, message.seq())) return true;
        CoopLog.info(CoopNetPump.class, "Coop dropping duplicate reliable type=" + message.type()
                + " seq=" + message.seq() + " from " + sender);
        return false;
    }

    void receiveAck(CoopMessages.Message message, long generation) {
        String sender = admittedSender(message, false);
        if (sender != null) {
            transport.acknowledgeReliableFrom(generation, sender, CoopMessages.parseReliableAckSeqs(message));
        }
    }

    void flushReliableAcks() {
        if (!reliableInbound.hasPending()) return;
        String sessionId = session.sessionId();
        long now = clock.getAsLong();
        reliableInbound.flush(CoopMessages.MAX_RELIABLE_ACK_SEQS, (sender, seqs) -> {
            try {
                var ack = CoopMessages.reliableAck(sessionId, transport.nextSeq(), now, seqs);
                transport.sendReliableAckTo(sender, ack);
            } catch (RuntimeException ex) {
                CoopLog.warn(CoopNetPump.class, "Coop could not acknowledge " + seqs.size()
                        + " reliable message(s) from " + sender, ex);
            }
        });
    }

    long duplicates() { return reliableInbound.duplicates(); }
    int count(String sender) { return reliableInbound.count(sender); }
    int total() { return reliableInbound.total(); }
    void clear() { reliableInbound.clear(); }

    private String admittedSender(CoopMessages.Message message, boolean preDropProven) {
        String sessionId = session.sessionId();
        if (!gameplayActive.getAsBoolean() || sessionId == null || !sessionId.equals(message.sessionId())) return null;
        var role = transport.role();
        String sender = message.senderId();
        if (role == CoopConnectionRole.GUEST) {
            String host = session.remotePlayerId();
            var evidence = new CoopInboundAdmissionPolicy.ReliableEvidence(role, true, sessionId, message.sessionId(),
                    host, sender, preDropProven, false, 0, null, null);
            return CoopInboundAdmissionPolicy.admitsReliable(evidence) ? host : null;
        }
        if (role != CoopConnectionRole.HOST) return null;
        if (!preDropProven) return authenticatedGuest.apply(message);

        boolean unstamped = sender == null || sender.isBlank();
        int peerCount = unstamped ? session.peerRegistry().snapshot().size() : 0;
        String primary = unstamped ? session.remotePlayerId() : null;
        String resolved = unstamped ? primary : sender;
        var peer = resolved == null ? null : session.peerRegistry().find(resolved).orElse(null);
        var evidence = new CoopInboundAdmissionPolicy.ReliableEvidence(role, true, sessionId, message.sessionId(),
                null, sender, true, false, peerCount, primary, peer);
        return CoopInboundAdmissionPolicy.admitsReliable(evidence) ? resolved : null;
    }
}
