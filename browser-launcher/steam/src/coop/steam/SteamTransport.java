package coop.steam;

import java.io.IOException;
import java.util.List;

/** Authenticated Steam identity and bounded message I/O, owned by the sidecar thread. */
public interface SteamTransport extends AutoCloseable {
    record Packet(String peer, int channel, byte[] data) {}
    String localId();
    boolean send(String peer, int channel, byte[] data, boolean reliable) throws IOException;
    List<Packet> receive(int max) throws IOException;
    void callbacks() throws IOException;
    void closePeer(String peer);
    default boolean healthy(String peer) { return true; }
    @Override void close();
}
