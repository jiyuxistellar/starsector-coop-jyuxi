package coop.net;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Session-scoped receiver ledger. Resume preserves it; ending the session clears it. */
final class CoopReliableInboundLedger {
    private final int maximumPerSender;
    private final Map<String, LinkedHashSet<Long>> applied = new LinkedHashMap<>();
    private final Map<String, List<Long>> pending = new LinkedHashMap<>();
    private long duplicates;

    CoopReliableInboundLedger(int maximumPerSender) {
        if (maximumPerSender < 1) throw new IllegalArgumentException("Nonpositive dedup bound");
        this.maximumPerSender = maximumPerSender;
    }

    boolean record(String senderId, long sequence) {
        String sender = key(senderId);
        var known = applied.computeIfAbsent(sender, ignored -> new LinkedHashSet<>());
        boolean fresh = known.add(sequence);
        while (known.size() > maximumPerSender) {
            var oldest = known.iterator(); oldest.next(); oldest.remove();
        }
        // A duplicate still owes an ACK: the first acknowledgment may have been lost.
        pending.computeIfAbsent(sender, ignored -> new ArrayList<>()).add(sequence);
        if (!fresh) duplicates++;
        return fresh;
    }

    boolean hasPending() { return !pending.isEmpty(); }
    long duplicates() { return duplicates; }
    int count(String senderId) { var known = applied.get(key(senderId)); return known == null ? 0 : known.size(); }
    int total() { return applied.values().stream().mapToInt(java.util.Set::size).sum(); }

    void flush(int batchSize, BiConsumer<String, List<Long>> acknowledge) {
        if (batchSize < 1) throw new IllegalArgumentException("Nonpositive acknowledgment batch");
        for (var entry : pending.entrySet()) {
            var sequences = entry.getValue();
            for (int from = 0; from < sequences.size(); from += batchSize) {
                acknowledge.accept(entry.getKey(), sequences.subList(from, Math.min(sequences.size(), from + batchSize)));
            }
        }
        pending.clear();
    }

    void clear() { applied.clear(); pending.clear(); duplicates = 0; }
    private static String key(String senderId) { return senderId == null ? "" : senderId; }
}
