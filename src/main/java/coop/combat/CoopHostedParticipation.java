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
    private final boolean desktop;
    private final Set<String> deskInterruptions=new LinkedHashSet<>();
    boolean canAttach(CoopBattleTransition round,String id,String lease,long now) {
        if(stillHere(round,id,lease))return true;
        Long until=deadlines.get(id);
        return desktop && until!=null && now<until && owns(round) && round.isParticipant(id)
                && leases.containsKey(id) && lease!=null && !lease.isBlank()
                && (deskInterruptions.contains(id) || !lease.equals(leases.get(id)));
    }
    boolean confirmAttach(CoopBattleTransition round,String id,String lease,long now) {
        if(!canAttach(round,id,lease,now))return false;
        leases.put(id,lease);
        deadlines.remove(id);
        deskInterruptions.remove(id);
        return true;
    }
    void deskLost(CoopBattleTransition round,String id,String lease,long deadline) {
        if(!desktop || !owns(round) || !round.isParticipant(id) || lease==null || !lease.equals(leases.get(id)))return;
        if(!deadlines.containsKey(id))deskInterruptions.add(id);
        deadlines.merge(id,deadline,Math::min);
    }

    CoopHostedParticipation(CoopBattleTransition round,CoopSessionState session) {
        source=round;desktop=false;
        for (String id:round.committedParticipantPlayerIds())
            session.peerRegistry().find(id).ifPresent(p->leases.put(id,p.peerSessionId()));
    }

    // The live directory may already describe a new lease by the first H frame.
    CoopHostedParticipation(CoopRemoteControlRound dispatched) {
        source=dispatched.round;desktop=true;
        for(String id:source.committedParticipantPlayerIds())
            leases.put(id,dispatched.seats.get(id).lease);
    }

    boolean owns(CoopBattleTransition round) {
        return source==round && source.phase()==CoopBattleTransition.Phase.ACTIVE;
    }
    boolean stillHere(CoopBattleTransition round,String id,String lease) {
        return owns(round) && round.isParticipant(id) && round.committedParticipantPlayerIds().contains(id)
                && lease!=null && lease.equals(leases.get(id)) && !deadlines.containsKey(id);
    }

    // Only the authority's already committed pursuit may repeat its receipt.
    // This retains no campaign data and cannot apply another transition.
    private final Map<String,Long> replied = new HashMap<>();
    private coop.net.CoopMessages.Message receipt;
    void rememberDecision(coop.net.CoopMessages.Message sent) {
        if (receipt!=null || !owns(source)) return;
        receipt=sent;
        for(String seat:leases.keySet()) replied.put(seat,sent.sentAtMillis());
    }
    void repeatDecision(CoopBattleTransition round,String id,String lease,coop.net.CoopNetService net,long now) {
        if (receipt==null || !stillHere(round,id,lease) || !net.isPeerConnected(id)
                || now-replied.getOrDefault(id,receipt.sentAtMillis())<1000) return;
        var copy=new coop.net.CoopMessages.Message(receipt.type(),receipt.sessionId(),net.nextSeq(),now,
                receipt.payloadJson(),receipt.senderId());
        if(net.sendToPeerIfConnected(id,copy)) replied.put(id,now);
    }

    void observed(String entity) {
        if (entity!=null && !entity.isBlank()) deployed.add(CoopBattleEntityId.fromWireKey(entity).playerId());
    }
    void unreadable() { observable=false; }
    void lost(String sid,String id,String lease,long deadline) {
        if (owns(source) && source.sessionId().equals(sid) && lease!=null && lease.equals(leases.get(id))){
            deskInterruptions.remove(id);
            deadlines.merge(id,deadline,Math::min);
        }
    }
    boolean pending() { return !deadlines.isEmpty(); }

    /** At equality expiry wins. A stale connection or a resumed lobby without scene proof cannot vote. */
    Map<String,Boolean> tick(CoopSessionState s,Predicate<String> connected,long now) {
        return tick(s,connected,now,id->false);
    }
    Map<String,Boolean> tick(CoopSessionState s,Predicate<String> connected,long now,Predicate<String> uncertain) {
        if (!owns(source) || !source.sessionId().equals(s.sessionId())
                || !source.authorityPlayerId().equals(s.localPlayerId())) return Map.of();
        var result=new LinkedHashMap<String,Boolean>();
        for (var it=deadlines.entrySet().iterator();it.hasNext();) {
            var row=it.next();
            var id=row.getKey();
            var peer=s.peerRegistry().find(id).orElse(null);
            if (now>=row.getValue()) {
                // Expired leases cannot recover. Keep only this decision pending for the native observation.
                if(uncertain.test(id))continue;
                if (source.isParticipant(id)) result.put(id,observable && !deployed.contains(id));
                deskInterruptions.remove(id);
                leases.remove(id);
                it.remove();
            } else if (peer!=null && peer.status()==CoopPeerSessionRegistry.Status.CONNECTED && peer.handshakeValidated()
                    && peer.seedLocked() && connected.test(id) && !Objects.equals(leases.get(id),peer.peerSessionId())) {
                if(desktop)continue; // The authenticated desk must complete the original recovery.
                leases.put(id,peer.peerSessionId());
                it.remove();
            }
        }
        return result;
    }
}
