package coop.testing;

import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.net.CoopOutboundDiscardListener;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** In-memory message port: no service inheritance, socket, thread or engine setup. */
public final class RecordingMessageTransport implements CoopMessageTransport {
    public record Delivery(String recipient, CoopMessages.Message message) { }
    public record Datagram(String recipient, String payload) { }

    private final CoopConnectionRole role;
    private long sequence;
    private CoopOutboundDiscardListener discardListener = CoopOutboundDiscardListener.NONE;
    public final Set<String> connectedPeers = new LinkedHashSet<>();
    public final List<Delivery> directed = new ArrayList<>();
    public final List<CoopMessages.Message> roleRouted = new ArrayList<>();
    public final List<Datagram> datagrams = new ArrayList<>();

    public RecordingMessageTransport(CoopConnectionRole role) { this.role = role; }
    @Override public CoopConnectionRole role() { return role; }
    @Override public boolean isConnected() { return !connectedPeers.isEmpty(); }
    @Override public boolean isPeerConnected(String playerId) { return connectedPeers.contains(playerId); }
    @Override public int peerCapacity() { return 3; }
    @Override public long nextSeq() { return ++sequence; }
    @Override public void send(CoopMessages.Message message) { roleRouted.add(message); }
    @Override public void sendTo(String senderId, CoopMessages.Message message) {
        if (senderId == null) send(message);
        else sendToPeerIfConnected(senderId, message);
    }
    @Override public boolean sendToPeerIfConnected(String recipient, CoopMessages.Message message) {
        if (!isPeerConnected(recipient)) return false;
        directed.add(new Delivery(recipient, message));
        return true;
    }
    @Override public boolean sendDatagramToPeerIfConnected(String recipient, String payload) {
        if (!isPeerConnected(recipient)) return false;
        datagrams.add(new Datagram(recipient, payload));
        return true;
    }
    @Override public void setOutboundDiscardListener(CoopOutboundDiscardListener listener) {
        discardListener = listener;
    }
    public void finallyDiscard(CoopMessages.Message message, String cause) {
        discardListener.onOutboundDiscarded(message, cause);
    }
}
