package coop.net;

/** JVM-local, epoch-aligned elapsed time. Never restore a connection deadline after a cold load. */
final class CoopSessionClock {
    private static final long WALL_ORIGIN = System.currentTimeMillis();
    private static final long MONOTONIC_ORIGIN = System.nanoTime();

    private CoopSessionClock() {}

    static long millis() {
        return WALL_ORIGIN + (System.nanoTime() - MONOTONIC_ORIGIN) / 1_000_000L;
    }
}
