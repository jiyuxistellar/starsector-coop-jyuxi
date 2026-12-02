package coop.net;

/** Applies the same one-shot receive ledger as CoopNetPump for a fixture's in-memory relay. */
public final class CoopReliableRelayFixture {
    private final CoopReliableInboundLedger inbound = new CoopReliableInboundLedger(4096);

    public boolean accepts(CoopMessages.Message message) {
        return !CoopMessages.isReliableOneShot(message.type())
                || inbound.record(message.senderId(), message.seq());
    }

    public long duplicates() {
        return inbound.duplicates();
    }
}
