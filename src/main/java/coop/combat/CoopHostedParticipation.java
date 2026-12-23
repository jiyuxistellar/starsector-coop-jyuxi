package coop.combat;

import coop.session.CoopSessionState;
import coop.session.CoopPeerSessionRegistry;
import java.util.*;
import java.util.function.Predicate;

/** Authority-thread lifetime. The COMMIT roster never shrinks, even if an unused seat leaves. */
final class CoopHostedParticipation {
    private final CoopBattleTransition source;
    private final Map<String,String> leases = new LinkedHashMap<>();
    private final Map<String,Long> deadlines = new LinkedHashMap<>();
    private final Set<String> deployed = new LinkedHashSet<>();
    private boolean observable = true;

    CoopHostedParticipation(CoopBattleTransition round,CoopSessionState session) {
        source=round;
        for (String id:round.committedParticipantPlayerIds())
            session.peerRegistry().find(id).ifPresent(p->leases.put(id,p.peerSessionId()));
    }

    boolean owns(CoopBattleTransition round) {
        return source==round && source.phase()==CoopBattleTransition.Phase.ACTIVE;
    }
    void observed(String entity) {
        if (entity!=null && !entity.isBlank()) deployed.add(CoopBattleEntityId.fromWireKey(entity).playerId());
    }
    void unreadable() { observable=false; }
    void lost(String sid,String id,String lease,long deadline) {
        if (owns(source) && source.sessionId().equals(sid) && lease!=null && lease.equals(leases.get(id)))
            deadlines.merge(id,deadline,Math::min);
    }
    boolean pending() { return !deadlines.isEmpty(); }

    /** At equality expiry wins. A stale connection or a resumed lobby without scene proof cannot vote. */
    Map<String,Boolean> tick(CoopSessionState s,Predicate<String> connected,long now) {
        if (!owns(source) || !source.sessionId().equals(s.sessionId())
                || !source.authorityPlayerId().equals(s.localPlayerId())) return Map.of();
        var result=new LinkedHashMap<String,Boolean>();
        for (var it=deadlines.entrySet().iterator();it.hasNext();) {
            var row=it.next();
            var id=row.getKey();
            var peer=s.peerRegistry().find(id).orElse(null);
            if (now>=row.getValue()) {
                if (source.isParticipant(id)) result.put(id,observable && !deployed.contains(id));
                leases.remove(id);
                it.remove();
            } else if (peer!=null && peer.status()==CoopPeerSessionRegistry.Status.CONNECTED && peer.handshakeValidated()
                    && peer.seedLocked() && connected.test(id) && !Objects.equals(leases.get(id),peer.peerSessionId())) {
                leases.put(id,peer.peerSessionId());
                it.remove();
            }
        }
        return result;
    }
}
