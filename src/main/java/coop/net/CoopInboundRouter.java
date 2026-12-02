package coop.net;

import java.util.EnumMap;
import java.util.Objects;
import java.util.function.Consumer;

/** Per-runtime routes. Admission is deliberately completed before dispatch reaches this table. */
final class CoopInboundRouter<K extends Enum<K>, M> implements AutoCloseable {
    private final EnumMap<K, Consumer<M>> routes;
    private Consumer<M> fallback;
    private boolean closed;

    CoopInboundRouter(Class<K> keys, Consumer<M> fallback) {
        routes = new EnumMap<>(keys);
        this.fallback = Objects.requireNonNull(fallback);
    }

    void register(K key, Consumer<M> handler) {
        if (closed) throw new IllegalStateException("Router closed");
        if (routes.putIfAbsent(key, Objects.requireNonNull(handler)) != null) {
            throw new IllegalArgumentException("Duplicate route: " + key);
        }
    }

    void dispatch(K key, M message) {
        if (closed) return;
        routes.getOrDefault(key, fallback).accept(message);
    }

    @Override public void close() {
        closed = true;
        routes.clear();
        fallback = null;
    }
}
