package coop.net;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Owns notice throttling; the injected sink records the banner and persistent event in order. */
final class CoopNoticeDelivery<C> implements AutoCloseable {
    record Notice<C>(String kind, String text, C color) { }
    private final long intervalMillis;
    private final Consumer<Notice<C>> sink;
    private final Map<String, Long> nextAllowed = new HashMap<>();
    private boolean closed;

    CoopNoticeDelivery(long intervalMillis, Consumer<Notice<C>> sink) {
        this.intervalMillis = intervalMillis;
        this.sink = sink;
    }

    void post(String kind, long nowMillis, String text, C color) {
        if (closed) return;
        Long allowedAt = nextAllowed.get(kind);
        if (allowedAt != null && nowMillis < allowedAt) return;
        nextAllowed.put(kind, nowMillis + intervalMillis);
        sink.accept(new Notice<>(kind, text, color));
    }

    void reset() { nextAllowed.clear(); }
    @Override public void close() { closed = true; nextAllowed.clear(); }
}
