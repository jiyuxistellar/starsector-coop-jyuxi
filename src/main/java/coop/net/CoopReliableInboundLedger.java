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
    // After flushing, only rejected batches remain at the front. A repeat
    // already covered by that debt needs no second copy on the next flush.
    private final Map<String, Integer> retryPrefix = new LinkedHashMap<>();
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
        var debt = pending.computeIfAbsent(sender, ignored -> new ArrayList<>());
        if (!fresh) {
            duplicates++;
            int retry = retryPrefix.getOrDefault(sender, 0);
            if (retry > 0 && debt.subList(0, retry).contains(sequence)) return false;
        }
        // The receive window is larger than the sender's full outstanding window.
        // Repeated copies cannot consume the space needed by new receipts.
        if (debt.size() >= maximumPerSender) {
            int rejected = retryPrefix.getOrDefault(sender, 0);
            if (rejected > 0) retryPrefix.put(sender, new LinkedHashSet<>(debt.subList(0, rejected)).size());
            var distinct = new LinkedHashSet<>(debt);
            debt.clear();
            debt.addAll(distinct);
        }
        if (debt.size() < maximumPerSender || !debt.contains(sequence)) {
            if (debt.size() >= maximumPerSender) {
                debt.remove(0);
                retryPrefix.computeIfPresent(sender, (id, n) -> n > 1 ? n - 1 : null);
            }
            debt.add(sequence);
        }

        return fresh;
    }

    boolean hasPending() { return !pending.isEmpty(); }
    long duplicates() { return duplicates; }
    int count(String senderId) { var known = applied.get(key(senderId)); return known == null ? 0 : known.size(); }
    int total() { return applied.values().stream().mapToInt(java.util.Set::size).sum(); }

    void flush(int batchSize, BiConsumer<String, List<Long>> acknowledge) {
        flushAccepted(batchSize, (sender, batch) -> { acknowledge.accept(sender,batch); return true; });
    }

    void flushAccepted(int batchSize, java.util.function.BiPredicate<String,List<Long>> send) {
        if (batchSize < 1) throw new IllegalArgumentException("Nonpositive acknowledgment batch");
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var sequences = entry.getValue();
            for (int from = 0; from < sequences.size();) {
                int end = Math.min(sequences.size(), from + batchSize);
                var batch = sequences.subList(from,end);
                if (send.test(entry.getKey(), List.copyOf(batch))) batch.clear();
                else from = end;
            }
            if (sequences.isEmpty()) {
                retryPrefix.remove(entry.getKey());
                it.remove();
            } else retryPrefix.put(entry.getKey(), sequences.size());
        }
    }

    void retireReceipts(String sender) { pending.remove(key(sender)); retryPrefix.remove(key(sender)); }
    void clear() { applied.clear(); pending.clear(); retryPrefix.clear(); duplicates = 0; }
    private static String key(String senderId) { return senderId == null ? "" : senderId; }
}
