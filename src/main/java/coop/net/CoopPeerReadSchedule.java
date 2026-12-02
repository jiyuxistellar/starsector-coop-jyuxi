package coop.net;

/** Per-service frame schedule. Polls within a frame share one order and the original total budget. */
final class CoopPeerReadSchedule {
    private int first, next;

    void beginFrame(int count) {
        if (count <= 0) { clear(); return; }
        first = Math.floorMod(next,count);
        next = (first+1)%count;
    }
    int slot(int offset, int count) { return (first+offset)%count; }
    void clear() { first=0; next=0; }
}
