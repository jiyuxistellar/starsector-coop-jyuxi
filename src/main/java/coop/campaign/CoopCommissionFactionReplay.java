package coop.campaign;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.career.PersonalCommissions;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopPeerSessionRegistry.Status;
import coop.session.CoopSessionState;

/** Restores the native standing of each guest's own commission after joining or reconnecting. */
final class CoopCommissionFactionReplay {
    private static final int PAIRS_PER_PEER = 8;
    private static final long INTERVAL = 250L;
    private final Map<String, Progress> streams = new HashMap<>();
    private long nextPoll;

    private static final class Progress {
        final String lease, faction;
        final List<String> targets;
        int next;

        Progress(String lease, String faction, List<String> targets) {
            this.lease = lease;
            this.faction = faction;
            this.targets = targets;
        }
    }

    void tick(SectorAPI sector, CoopMessageTransport transport, CoopSessionState session, long now) {
        if (now < nextPoll || sector == null || sector.getPersistentData() == null) return;
        nextPoll = now + INTERVAL;
        FactionAPI player = sector.getPlayerFaction();
        if (player == null) return;
        var eligible = new HashSet<String>();
        for (var peer : session.peerRegistry().snapshot()) {
            String owner = peer.playerId();
            String lease = peer.peerSessionId();
            if (peer.status() != Status.CONNECTED || !peer.handshakeValidated() || !peer.seedLocked() || lease == null
                    || !Objects.equals(session.sessionId(), peer.sessionId()) || !transport.isPeerConnected(owner)) continue;
            String faction = PersonalCommissions.forPlayer(sector, owner);
            FactionAPI source = faction.isEmpty() || faction.equals(player.getId()) ? null : sector.getFaction(faction);
            if (source == null) continue;
            eligible.add(owner);
            var progress = streams.get(owner);
            if (progress == null || !lease.equals(progress.lease) || !faction.equals(progress.faction)) {
                progress = new Progress(lease, faction, sector.getAllFactions().stream().map(FactionAPI::getId)
                        .filter(id -> !id.equals(faction) && !id.equals(player.getId())).distinct().sorted().toList());
                streams.put(owner, progress);
            }
            for (int sent = 0; sent < PAIRS_PER_PEER && progress.next < progress.targets.size(); sent++) {
                String target = progress.targets.get(progress.next);
                float value = source.getRelationship(target);
                if (CoopFactionRelations.validStanding(value)
                        && !transport.sendToPeerIfConnected(owner, CoopMessages.factionRelDelta(
                                session.sessionId(), transport.nextSeq(), now, faction, target, value))) break;
                progress.next++;
            }
        }
        streams.keySet().retainAll(eligible);
    }

    void clear() {
        streams.clear();
        nextPoll = 0;
    }
}
