package coop.combat;

import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.session.CoopSessionState;
import java.util.*;

/**
 * Experimental, one per hosted pursuit with a remote initiator. No native-scene
 * or COMMIT privilege is conferred by allocating this object. A deferred seat
 * keeps its original dialog, roster, lease and consent, but no RC8 engine.
 * Control messages already pass through the authenticated transport; the
 * additional stamp fences queued messages from a previous connection.
 */
final class CoopRemotePursuitAdmission {
    private static final String FIELD = "nativeReleaseV1";
    private final String owner;
    private final String order;
    private final Set<String> original;
    private final Map<String,String> released = new HashMap<>();

    CoopRemotePursuitAdmission(String owner, Set<String> seats, String operation) {
        order=coop.handshake.CoopChecksum.sha256Text(operation);
        this.owner=owner;
        original=Set.copyOf(seats);
        if (!original.contains(owner)) throw new IllegalArgumentException("pursuit owner outside prepared seats");
    }
    static boolean capable(CoopSessionState state, Collection<String> seats) {
        if(state.conflictingRemoteModes())return false;
        if(state.remoteControlEnabled())return !seats.isEmpty() && seats.size()<=2
                && seats.stream().allMatch(state::remoteControlAgreed);
        return !state.reversibleRemoteBattleEnabled()
                || !seats.isEmpty() && seats.stream().allMatch(state::reversibleRemoteBattleAgreed);
    }
    private static String stamp(CoopBattleTransition scene, String order,String player, String lease,
                                CoopMessages.BattleTransitionAction action) {
        if (lease==null || lease.isBlank()) throw new IllegalStateException("missing native entry lease");
        // Do not put the reconnect token on the wire or in a reason/log field.
        return coop.handshake.CoopChecksum.sha256Text(String.join("\n","nativeReleaseV1",scene.sessionId(),
                scene.transitionId(),scene.battleId(),scene.authorityPlayerId(),order,player,action.name(),lease));
    }
    private static CoopMessages.Message bind(CoopMessages.Message m,String value) {
        try {
            String payload=new org.json.JSONObject(m.payloadJson()).put(FIELD,value).toString();
            return new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),payload,m.senderId());
        } catch (org.json.JSONException malformed) { throw new IllegalArgumentException("invalid release data",malformed); }
    }
    private static String invitation(String sid,String sender,String player,String lease,
            CoopMessages.BattleTransitionData data,String owner,String mode) {
        return coop.handshake.CoopChecksum.sha256Text(String.join("\n","originalPursuitV1",sid,sender,player,lease,
                data.transitionId(),data.battleId(),data.reason(),data.npcFleetIds(),data.locationName(),owner,mode));
    }
    static CoopMessages.Message offerFor(CoopMessages.Message m,CoopSessionState s,String peer,
                                       CoopRemotePursuitAdmission staged,String initiator) {
        String mode=staged==null?"direct":staged.order;
        String owner=staged==null?initiator:staged.owner;
        if (!s.reversibleRemoteBattleAgreed(peer)) throw new IllegalStateException("unnegotiated pursuit");
        String lease=s.peerRegistry().find(peer).orElseThrow().peerSessionId();
        String proof=invitation(m.sessionId(),s.localPlayerId(),peer,lease,CoopMessages.parseBattleTransition(m),owner,mode);
        try {
            String payload=new org.json.JSONObject(m.payloadJson()).put("encounterInitiator",owner)
                    .put("pursuitScopeV1",mode).put(FIELD,proof).toString();
            return new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),payload,m.senderId());
        } catch (org.json.JSONException malformed) { throw new IllegalArgumentException("invalid pursuit offer",malformed); }
    }
    static String scope(CoopMessages.Message m, CoopSessionState s, CoopMessages.BattleTransitionData data) {
        var p=CoopMessages.payload(m);
        String owner=p.optionalString("encounterInitiator","");
        String mode=p.optionalString("pursuitScopeV1","");
        String sender=m.senderId();
        if (!s.reversibleRemoteBattleAgreed(sender) || owner.isBlank() || owner.length()>128
                || (!"direct".equals(mode) && (owner.equals(sender) || mode.length()!=64))) return "";
        String expected=invitation(m.sessionId(),sender,s.localPlayerId(),s.peerSessionId(),data,owner,mode);
        return expected.equals(p.optionalString(FIELD,""))?mode:"";
    }
    static final class Replica {
        final CoopBattleTransition scene;
        final String order;
        private String admitted;
        Replica(CoopBattleTransition scene,String order) { this.scene=scene; this.order=order; }
        CoopMessages.Message ready(CoopMessages.Message m,CoopSessionState s) {
            return bind(m,stamp(scene,order,s.localPlayerId(),s.peerSessionId(),CoopMessages.BattleTransitionAction.SCENE_READY));
        }
        boolean authorize(CoopMessages.Message m,CoopSessionState s) {
            if (!s.reversibleRemoteBattleAgreed(scene.authorityPlayerId())
                    || !stamp(scene,order,s.localPlayerId(),s.peerSessionId(),CoopMessages.BattleTransitionAction.START)
                        .equals(CoopMessages.payload(m).optionalString(FIELD,""))) return false;
            admitted=s.peerSessionId();
            return true;
        }
        boolean admitted(CoopSessionState s) {
            return admitted!=null && s.reversibleRemoteBattleAgreed(scene.authorityPlayerId());
        }
        boolean acceptsCommit(CoopMessages.Message m,CoopSessionState s) {
            return admitted(s) && stamp(scene,order,s.localPlayerId(),s.peerSessionId(),CoopMessages.BattleTransitionAction.COMMIT)
                    .equals(CoopMessages.payload(m).optionalString(FIELD,""));
        }
        boolean released(CoopSessionState s) {
            return s.reversibleRemoteBattleAgreed(scene.authorityPlayerId()) && Objects.equals(admitted,s.peerSessionId());
        }
    }

    // H keeps only the immutable decision, never a second operation or a new
    // deployment permit. A renewal may obtain it from its existing native scene.
    final class Receipt {
        final CoopBattleTransition round;
        private final Map<String,Delivery> last = new HashMap<>();
        private record Delivery(String lease,long sent) {}
        private CoopMessages.Message decision;
        Receipt(CoopBattleTransition round) {this.round=round;}

        void publish(CoopSessionState s,CoopNetService net,CoopHostedParticipation seats,CoopMessages.Message m) {
            if (decision!=null) return;
            decision=m;
            for (String id:round.committedParticipantPlayerIds()) deliver(s,net,seats,id,null,m.sentAtMillis());
        }
        void deliver(CoopSessionState s,CoopNetService net,CoopHostedParticipation seats,String id,
                CoopMessages.Message request,long now) {
            if (decision==null || seats==null || !round.sessionId().equals(s.sessionId())
                    || !round.authorityPlayerId().equals(s.localPlayerId()) || !released.containsKey(id)
                    || !net.isPeerConnected(id) || !s.reversibleRemoteBattleAgreed(id)) return;
            var peer=s.peerRegistry().find(id).orElse(null);
            if (peer==null || !seats.stillHere(round,id,peer.peerSessionId())) return;
            String lease=peer.peerSessionId();
            if (request==null) {
                if (!lease.equals(released.get(id))) return;
            } else if (!stamp(round,order,id,lease,CoopMessages.BattleTransitionAction.SCENE_READY)
                    .equals(CoopMessages.payload(request).optionalString(FIELD,""))) return;
            var previous=last.get(id);
            if (previous!=null && lease.equals(previous.lease()) && now-previous.sent()<1000) return;
            var m=new CoopMessages.Message(decision.type(),decision.sessionId(),net.nextSeq(),now,
                    decision.payloadJson(),decision.senderId());
            if (send(net,id,bind(m,stamp(round,order,id,lease,CoopMessages.BattleTransitionAction.COMMIT))))
                last.put(id,new Delivery(lease,now));
        }
    }
    boolean acceptsReady(CoopMessages.Message m,CoopSessionState s,CoopBattleTransition scene,String id) {
        String lease=released.get(id);
        return current(s,scene,id) && stamp(scene,order,id,lease,CoopMessages.BattleTransitionAction.SCENE_READY)
                .equals(CoopMessages.payload(m).optionalString(FIELD,""));
    }
    boolean ownerPresent(CoopSessionState s,CoopBattleTransition scene) {
        return scene.phase().admittingNativeScene() && current(s,scene,owner) && !scene.waitingForScene().contains(owner);
    }
    boolean current(CoopSessionState s,CoopBattleTransition scene,String id) {
        return scene.isParticipant(id) && original.contains(id) && s.reversibleRemoteBattleAgreed(id)
                && s.hasRemoteBattleAgreement(id,released.get(id));
    }
    static boolean send(CoopNetService net,String id,CoopMessages.Message message) {
        long link=net.peerConnectionGeneration(id);
        return link>0 && net.isPeerConnectionProven(link,id) && net.sendToConnection(link,id,message);
    }
    // A TCP enqueue failure is not a release. Replayed START travels only to
    // the missing seat, on a freshly negotiated lease, never to the whole room.
    boolean offer(CoopSessionState s,CoopNetService net,CoopBattleTransition scene,String id,
                  boolean authorityLive,CoopMessages.Message message,boolean replay) {
        if (!original.contains(id) || !scene.waitingForScene().contains(id)
                || !scene.sessionId().equals(s.sessionId()) || !scene.authorityPlayerId().equals(s.localPlayerId())
                || !capable(s,scene.participantPlayerIds()) || !net.isPeerConnected(id)
                || !id.equals(owner) && (!authorityLive || !ownerPresent(s,scene) || !net.isPeerConnected(owner))) return false;
        String lease=s.peerRegistry().find(id).orElseThrow().peerSessionId();
        if (!replay && lease.equals(released.get(id))) return false;
        if (!send(net,id,bind(message,stamp(scene,order,id,lease,CoopMessages.BattleTransitionAction.START)))) return false;
        released.put(id,lease);
        return true;
    }
    boolean canCommit(CoopSessionState s,CoopBattleTransition scene) {
        return ownerPresent(s,scene) && scene.waitingForScene().isEmpty()
                && scene.participantPlayerIds().stream().allMatch(id->current(s,scene,id));
    }
}
