package coop.net;

/**
 * Session message capability used by campaign and battle domain services.
 *
 * <p>Connection setup, socket polling, retransmission and shutdown belong to the
 * transport implementation and its composition root. Domain services only choose
 * which messages to send. Implementations preserve the transport's ordering,
 * sequence allocation and recipient checks; this interface adds no fallback.
 */
public interface CoopMessageTransport {
    /** The existing protocol's complete UDP datagram budget, including its envelope. */
    int MAX_DATAGRAM_BYTES = 1200;

    CoopConnectionRole role();

    boolean isConnected();

    boolean isPeerConnected(String playerId);

    /** True when a proven live socket for this exact player supplied a TCP frame at or after the cutoff. */
    default boolean hasPeerTcpActivitySince(String playerId, long cutoffMillis) { return false; }

    int peerCapacity();

    /** Allocate the next sequence from this transport's existing session counter. */
    long nextSeq();

    /** Send using the existing host/guest role routing rules. */
    void send(CoopMessages.Message message);

    /** Existing reply routing, including the documented null-recipient behavior. */
    void sendTo(String senderId, CoopMessages.Message message);

    /** Send only to this connected recipient; a missing recipient never becomes a broadcast. */
    boolean sendToPeerIfConnected(String recipientPlayerId, CoopMessages.Message message);

    /** Send only to this connected datagram recipient; never fall back to another peer. */
    boolean sendDatagramToPeerIfConnected(String recipientPlayerId, String payload);

    /** Register the existing bounded callback for messages finally discarded by transport. */
    void setOutboundDiscardListener(CoopOutboundDiscardListener listener);
}
