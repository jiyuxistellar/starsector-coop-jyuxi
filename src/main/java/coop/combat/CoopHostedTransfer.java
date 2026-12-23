package coop.combat;

import coop.session.CoopSessionState;
import coop.session.CoopPeerSessionRegistry;
import java.util.*;
import java.util.function.Predicate;

/** A single H-operated native scene. Never take a second decision after preparing its next round. */
final class CoopHostedTransfer {
    enum Status { READY, WAIT, EXPIRED }
    final String session,parent,child,target,owner,operation,revision;
    final long grace;
    private final Map<String,String> leases=new LinkedHashMap<>();
    private final Map<String,Long> missing=new HashMap<>();
    private boolean closed;
    Runnable parentRepairs=()->{};
    private final Set<String> expired=new LinkedHashSet<>();
    boolean restrict(Set<String> roster) {
        roster.removeAll(expired);
        return roster.equals(leases.keySet()) && !roster.isEmpty();
    }
    boolean withdrawExpired(CoopBattleTransition next,long now) {
        if (next==null || !child.equals(next.battleId())) return false;
        boolean changed=false;
        for (String id:expired) changed|=next.withdrawParticipant(id,now);
        return changed;
    }
    private boolean retire(String actor) {
        if (actor.equals(owner) || leases.size()<=1 || !leases.containsKey(actor)) return false;
        expired.add(actor);
        missing.remove(actor);
        leases.remove(actor);
        return true;
    }

    CoopHostedTransfer(CoopSessionState s,CoopBattleTransition source,String child,String target,String owner,
                       Set<String> guests,String version,long now,long grace) {
        this.session=s.sessionId();
        this.parent=source.battleId();
        this.child=child;
        this.target=target;
        this.owner=owner;
        this.grace=Math.max(0,grace);
        if (!source.sessionId().equals(session) || !source.returnedVictory()
                || !source.authorityPlayerId().equals(s.localPlayerId()) || source.committedRound()==null
                || !source.committedParticipantPlayerIds().containsAll(guests))
            throw new IllegalStateException("unconfirmed pursuit parent");
        for (var guest:guests) leases.put(guest,s.peerRegistry().find(guest).orElseThrow().peerSessionId());
        var seats=new LinkedHashSet<>(guests);
        seats.add(s.localPlayerId());
        if (!CoopPursuitOrders.select(CoopPursuitOrders.data(),session,parent,owner,target,child,version,seats,now,"HOSTED"))
            throw new IllegalStateException("pursuit already decided or quarantined"
                    +" parent="+parent+" ownerEligible="+seats.contains(owner)
                    +" targetValid="+CoopEncounterTargetHolds.validId(target)
                    +" priorDecision="+CoopPursuitOrders.chosen(CoopPursuitOrders.data(),parent)
                    +" worldPending="+CoopWorldEvidence.blocked(CoopPursuitOrders.data(),target)
                    +" targetHeld="+CoopPursuitOrders.blocked(CoopPursuitOrders.data(),target)
                    +" forceRecorded="+(CoopPursuitOrders.data()!=null && CoopGuestForce.exists(CoopPursuitOrders.data(),parent)));
        revision=version;
        operation=(String)CoopPursuitOrders.read(CoopPursuitOrders.data(),target,parent).get("operation");
        if (operation==null || operation.isBlank()) throw new IllegalStateException("missing pursuit operation");
    }
    boolean sameOrder(Map<String,Object> row) {
        return operation.equals(row.get("operation")) && session.equals(row.get("session"))
                && owner.equals(row.get("owner")) && parent.equals(row.get("parent")) && target.equals(row.get("target"))
                && child.equals(row.get("next")) && revision.equals(row.get("version"))
                && "HOSTED".equals(row.get("route"));
    }
    void stageParent(coop.rewards.CoopSharedRewardService rewards,com.fs.starfarer.api.campaign.BattleAPI battle) {
        parentRepairs=rewards.repairsOnAbort(battle,parent);
        var proof=rewards.parentReturnProof(battle,session,parent);
        if (!proof.isEmpty()) CoopPursuitOrders.rememberParent(CoopPursuitOrders.data(),this,proof);
    }
    void drop(String sid,String id,String lease,long deadline) {
        if (!closed && session.equals(sid) && lease!=null && lease.equals(leases.get(id)))
            missing.merge(id,deadline,Math::min);
    }
    Status status(CoopSessionState s,Predicate<String> connected,long now) {
        if (closed || !s.sessionId().equals(session) || !sameOrder(CoopPursuitOrders.read(CoopPursuitOrders.data(),target,parent))
                || !CoopPursuitOrders.ready(CoopPursuitOrders.data(),session,parent,target,child,owner,Set.of(owner),now))
            return Status.EXPIRED;
        for (var e:new ArrayList<>(leases.entrySet())) {
            String player=e.getKey();
            var peer=s.peerRegistry().find(player).orElse(null);
            boolean authenticated=peer!=null && peer.status()==CoopPeerSessionRegistry.Status.CONNECTED
                    && peer.handshakeValidated() && peer.seedLocked() && connected.test(player);
            if (!authenticated) missing.computeIfAbsent(player,k->now>Long.MAX_VALUE-grace?Long.MAX_VALUE:now+grace);
            if (missing.containsKey(player) && now>=missing.get(player)) {
                if (!retire(player)) return Status.EXPIRED;
                continue;
            }
            if (authenticated && !peer.peerSessionId().equals(e.getValue())) {
                e.setValue(peer.peerSessionId());
                missing.remove(player);
            }
        }
        return missing.isEmpty()?Status.READY:Status.WAIT;
    }
    void cancel(String sid,String id,String reason) {
        if (closed || !session.equals(sid) || !child.equals(id)) return;
        var data=CoopPursuitOrders.data();
        var before=CoopPursuitOrders.read(data,target,parent);
        if (CoopPursuitOrders.PENDING.equals(before.get("phase")) && sameOrder(before)
                && child.equals(before.get("next")) && parent.equals(before.get("holder"))) {
            // Keep this transition recoverable on a failed campaign journal write. Repair rows are idempotent.
            parentRepairs.run();
            var still=CoopPursuitOrders.read(data,target,parent);
            if (!sameOrder(still) || !before.equals(still))
                throw new IllegalStateException("pursuit changed while publishing parent receipts");
            CoopPursuitOrders.isolate(data,session,parent,target,reason);
        } else if (before.isEmpty()) {
            // A missing journal is not proof that the native call never ran.
            CoopPursuitOrders.isolate(data,session,parent,target,reason);
        }
        closed=true;
    }
    boolean apply(CoopSessionState s,Predicate<String> connected,CoopBattleTransition next,
                  CoopBattleTransition.Action action,String actor,String reason,long now) {
        if (!child.equals(next.battleId()) || !session.equals(next.sessionId())
                || !session.equals(s.sessionId()) || !next.authorityPlayerId().equals(s.localPlayerId())) return false;
        if (action==CoopBattleTransition.Action.ABORT) {
            var current=CoopPursuitOrders.read(CoopPursuitOrders.data(),target,parent);
            if (!actor.equals(s.localPlayerId()) || !next.phase().entryPending()
                    || !current.isEmpty() && !sameOrder(current)) return false;
            if (!next.apply(action,actor,reason,now)) return false;
            cancel(session,child,"PREPARATION_ABORTED");
            return true;
        }
        Status state=status(s,connected,now);
        if (state==Status.EXPIRED) return false;
        withdrawExpired(next,now);
        if (state==Status.WAIT && (missing.containsKey(actor)
                || action!=CoopBattleTransition.Action.ACCEPT && action!=CoopBattleTransition.Action.SCENE_READY))
            return false;
        var mask=new LinkedHashSet<>(next.participantPlayerIds());
        if (!leases.keySet().equals(mask)) return false;
        mask.add(s.localPlayerId());
        if (action==CoopBattleTransition.Action.COMMIT) {
            var row=CoopPursuitOrders.read(CoopPursuitOrders.data(),target,parent);
            if (CoopPursuitOrders.confirmedForce(row) && !"CONFIRMED_PAID".equals(row.get("nativeDispatch"))) return false;
        }
        if (!mask.contains(owner) || !next.apply(action,actor,reason,now)) return false;
        if (action==CoopBattleTransition.Action.COMMIT) {
            CoopPursuitOrders.enter(CoopPursuitOrders.data(),session,parent,target,child,owner,mask,now);
            closed=true;
        }
        return true;
    }
}
