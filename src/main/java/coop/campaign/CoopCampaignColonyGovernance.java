package coop.campaign;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.campaign.CoopColonyGovernanceState.Edit;
import coop.campaign.CoopColonyGovernanceState.Governor;
import coop.campaign.CoopColonyGovernanceState.Snapshot;
import coop.colony.CoopColonyCapacity;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.net.CoopNetStartupConfig;
import coop.session.CoopPeerSessionRegistry;
import coop.session.CoopSessionState;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/** Host confirmation of human governor edits and the shared allowance for the current room. */
final class CoopCampaignColonyGovernance {
    private static final long POLL_MILLIS = 500L;
    private static final long SNAPSHOT_MILLIS = 5_000L;
    private static final String SYNCED_STAFF = "coop.colonyGovernors.synced.";

    private final CoopMessageTransport transport;
    private final CoopSessionState session;
    private final Predicate<String> blockedMarket;
    private final Map<String, Long> receipts = new HashMap<>();
    private String sessionId;
    private long nextPoll;
    private long nextSnapshot;
    private Map<String, Governor> hostPlacements;
    private Snapshot published;
    private Snapshot received;
    private long receivedSeq;
    private Map<String, Governor> observedLocal;
    private long pendingSeq;
    private List<Edit> pendingEdits = List.of();

    CoopCampaignColonyGovernance(CoopMessageTransport transport, CoopSessionState session,
                                  Predicate<String> blockedMarket) {
        this.transport = transport;
        this.session = session;
        this.blockedMarket = blockedMarket;
    }

    void tick(SectorAPI sector, long now) {
        if (!active()) return;
        ensureCurrentSession();
        if (now < nextPoll) return;
        nextPoll = now + POLL_MILLIS;
        List<CoopPeerSessionRegistry.PeerSnapshot> peers = registeredPeers();
        int seats = transport.role() == CoopConnectionRole.HOST
                ? peers.size() + 1 : received == null ? 1 : received.seats();
        CoopColonyCapacity.apply(sector, seats);
        if (!transport.isConnected() || !hasWorld(sector)) return;
        CoopColonyGovernorWorld world = world(sector);
        if (transport.role() == CoopConnectionRole.HOST) publish(peers, world, now);
        else if (received != null) reconcileGuest(sector, world, now);
    }

    void handle(CoopMessages.Message message, SectorAPI sector) {
        if (!active() || !Objects.equals(session.sessionId(), message.sessionId())) return;
        String sender = message.senderId();
        if (sender == null) return;
        ensureCurrentSession();
        if (transport.role() == CoopConnectionRole.HOST) {
            if (!hasWorld(sector) || registeredPeers().stream().noneMatch(peer -> sender.equals(peer.playerId()))
                    || message.seq() <= receipts.getOrDefault(sender, 0L)) return;
            receiveEdits(message, world(sector), sender);
        } else if (sender.equals(session.remotePlayerId()) && message.seq() > receivedSeq) {
            received = CoopColonyGovernanceState.decodeSnapshot(message, CoopNetStartupConfig.MAX_ROOM_PLAYERS_V1);
            receivedSeq = message.seq();
            nextPoll = 0L;
        }
    }

    private void receiveEdits(CoopMessages.Message message, CoopColonyGovernorWorld world, String actor) {
        List<Edit> edits = CoopColonyGovernanceState.decodeEdits(message);
        Map<String, Governor> current = hostState(world);
        Map<String, Governor> next = CoopColonyGovernanceState.commit(current, actor, edits, world.editableMarkets());
        if (next != null && world.apply(next, world.markets())) hostPlacements = next;
        receipts.put(actor, message.seq());
        rearm();
    }

    private Map<String, Governor> hostState(CoopColonyGovernorWorld world) {
        if (hostPlacements == null) return world.governors();
        Map<String, Governor> present = new LinkedHashMap<>(hostPlacements);
        present.keySet().retainAll(world.markets());
        String host = session.localPlayerId();
        var changes = CoopColonyGovernanceState.edits(host, present, world.localGovernors(), world.markets());
        var edited = CoopColonyGovernanceState.commit(present, host, changes, world.markets());
        return edited == null ? present : edited;
    }

    private void publish(List<CoopPeerSessionRegistry.PeerSnapshot> peers, CoopColonyGovernorWorld world, long now) {
        Map<String, Governor> state = hostState(world);
        if (!world.apply(state, world.markets())) return;
        hostPlacements = state;
        Set<String> markets = world.editableMarkets();
        Map<String, Governor> visible = new LinkedHashMap<>(state);
        visible.keySet().retainAll(markets);
        int seats = peers.size() + 1;
        Snapshot snapshot = new Snapshot(seats, 0L, markets, visible);
        if (snapshot.equals(published) && now < nextSnapshot) return;
        Set<String> recipients = new LinkedHashSet<>();
        for (var peer : peers) {
            recipients.add(peer.playerId());
            if (peer.status() != CoopPeerSessionRegistry.Status.CONNECTED) continue;
            Snapshot acknowledged = new Snapshot(seats, receipts.getOrDefault(peer.playerId(), 0L), markets, visible);
            transport.sendToPeerIfConnected(peer.playerId(), packet(now, CoopColonyGovernanceState.encodeSnapshot(acknowledged)));
        }
        receipts.keySet().retainAll(recipients);
        published = snapshot;
        nextSnapshot = now + SNAPSHOT_MILLIS;
    }

    private void reconcileGuest(SectorAPI sector, CoopColonyGovernorWorld world, long now) {
        if (pendingSeq != 0L && received.receipt() < pendingSeq) return;
        Map<String, Governor> authoritative = received.placements();
        String actor = session.localPlayerId();
        if (pendingSeq != 0L) {
            if (!confirmed(authoritative, actor) && sector.getCampaignUI() != null) {
                sector.getCampaignUI().addMessage("联机：管理员指派未被主机确认，已恢复共享殖民地的指派。");
            }
            pendingSeq = 0L;
            pendingEdits = List.of();
        }
        Set<String> shared = new LinkedHashSet<>(world.markets());
        shared.retainAll(received.markets());
        Map<String, Governor> local = world.localGovernors();
        if (observedLocal == null) {
            observedLocal = savedBaseline(sector, local, authoritative, actor);
        }
        List<Edit> edits = CoopColonyGovernanceState.edits(actor, observedLocal, local, shared);
        if (!edits.isEmpty() && CoopColonyGovernanceState.commit(authoritative, actor, edits, shared) != null) {
            CoopMessages.Message proposal = packet(now, CoopColonyGovernanceState.encodeEdits(edits));
            transport.send(proposal);
            pendingSeq = proposal.seq();
            pendingEdits = edits;
            observe(local, shared);
        } else if (world.apply(authoritative, shared)) {
            observe(world.readLocalGovernors(shared), shared);
            saveBaseline(sector, actor);
        }
    }

    private static Map<String, Governor> savedBaseline(SectorAPI sector, Map<String, Governor> local,
                                                        Map<String, Governor> authoritative, String actor) {
        Object saved = sector.getPersistentData().get(SYNCED_STAFF + actor);
        if (saved instanceof Map<?, ?> records) {
            Map<String, Governor> baseline = new LinkedHashMap<>();
            for (var entry : records.entrySet()) {
                if (entry.getKey() instanceof String market && entry.getValue() instanceof String person) {
                    try {
                        baseline.put(market, new Governor(actor, CoopColonyGovernanceState.person(person)));
                    } catch (IllegalArgumentException invalid) {
                        // The host's current snapshot still decides the placement.
                    }
                }
            }
            return baseline;
        }
        Map<String, Governor> baseline = new LinkedHashMap<>(local);
        Set<String> assigned = new LinkedHashSet<>();
        authoritative.values().forEach(governor -> assigned.add(governor.person().personId()));
        // One-time import of a pre-sync save's native staff, only to a vacant colony.
        baseline.entrySet().removeIf(entry -> !authoritative.containsKey(entry.getKey())
                && !assigned.contains(entry.getValue().person().personId()));
        return baseline;
    }

    private void saveBaseline(SectorAPI sector, String actor) {
        Map<String, String> records = new LinkedHashMap<>();
        observedLocal.forEach((market, governor) -> records.put(market, governor.person().encode()));
        String key = SYNCED_STAFF + actor;
        if (!records.equals(sector.getPersistentData().get(key))) sector.getPersistentData().put(key, records);
    }

    private void observe(Map<String, Governor> current, Set<String> shared) {
        for (String market : shared) {
            Governor governor = current.get(market);
            if (governor == null) observedLocal.remove(market);
            else observedLocal.put(market, governor);
        }
    }

    private boolean confirmed(Map<String, Governor> authoritative, String actor) {
        for (Edit edit : pendingEdits) {
            Governor governor = authoritative.get(edit.market());
            if (edit.replacement() == null) {
                if (governor != null && actor.equals(governor.owner())) return false;
            } else if (governor == null || !actor.equals(governor.owner())
                    || !edit.replacement().personId().equals(governor.person().personId())) return false;
        }
        return true;
    }

    private List<CoopPeerSessionRegistry.PeerSnapshot> registeredPeers() {
        return session.peerRegistry().snapshot().stream().filter(peer -> peer.handshakeValidated()
                && peer.seedLocked() && sessionId.equals(peer.sessionId())
                && peer.status() != CoopPeerSessionRegistry.Status.DISCONNECTED).toList();
    }

    private boolean active() {
        return session.lobbyReleased() && session.handshakeValidated() && session.seedLong() != null
                && session.sessionId() != null && transport.role() != CoopConnectionRole.NONE;
    }

    private static boolean hasWorld(SectorAPI sector) {
        return sector != null && sector.getCharacterData() != null && sector.getEconomy() != null
                && sector.getPersistentData() != null;
    }

    private CoopColonyGovernorWorld world(SectorAPI sector) {
        return new CoopColonyGovernorWorld(sector, session.localPlayerId(), blockedMarket);
    }

    private CoopMessages.Message packet(long now, String payload) {
        return new CoopMessages.Message(CoopMessages.Type.COLONY_GOVERNANCE, sessionId,
                transport.nextSeq(), now, payload);
    }

    void rearm() {
        nextPoll = 0L;
        nextSnapshot = 0L;
    }

    private void ensureCurrentSession() {
        String current = session.sessionId();
        if (current.equals(sessionId)) return;
        reset();
        sessionId = current;
    }

    void reset() {
        sessionId = null;
        hostPlacements = null;
        published = null;
        received = null;
        receivedSeq = 0L;
        observedLocal = null;
        pendingSeq = 0L;
        pendingEdits = List.of();
        receipts.clear();
        rearm();
    }
}
