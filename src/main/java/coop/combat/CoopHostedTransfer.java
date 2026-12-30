package coop.combat;

import com.fs.starfarer.api.campaign.BattleAPI;
import coop.session.CoopSessionState;
import coop.session.CoopPeerSessionRegistry;
import java.util.*;
import java.util.function.Predicate;

/** A single H-operated native scene. Never take a second decision after preparing its next round. */
final class CoopHostedTransfer {
    enum Status { READY, WAIT, EXPIRED }
    final String session,parent,child,target,owner,operation,revision;
    final long grace;
    final CoopRemotePursuitAdmission staged;
    private final Map<String,String> leases=new LinkedHashMap<>();
    private final Map<String,Long> missing=new HashMap<>();
    private boolean closed;
    // Sector facades can change while still exposing the same campaign.
    // Map identity (never contents) distinguishes a cold copy of the same order.
    private final Map<String,Object> campaign=CoopPursuitOrders.data();
    boolean ownsStore(Map<String,Object> data) { return campaign!=null && campaign==data; }
    boolean ownsCampaign(com.fs.starfarer.api.campaign.SectorAPI sector) {
        return sector!=null && ownsStore(sector.getPersistentData());
    }
    boolean warnedDetached;
    private CoopBattleTransition entryScene;
    Runnable parentRepairs=()->{};
    // Retain the exact undispatched dialog only while the ABORT receipt is pending.
    CoopBattleEntryState.Offer<com.fs.starfarer.api.campaign.InteractionDialogAPI> pendingParent;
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
        if (!CoopRemotePursuitAdmission.capable(s,guests))
            throw new IllegalStateException("unconfirmed pursuit preparation capability before selection");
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
        staged=s.reversibleRemoteBattleEnabled() && !owner.equals(s.localPlayerId())
                ? new CoopRemotePursuitAdmission(owner,guests,operation) : null;
    }
    boolean sameOrder(Map<String,Object> row) {
        return operation.equals(row.get("operation")) && session.equals(row.get("session"))
                && owner.equals(row.get("owner")) && parent.equals(row.get("parent")) && target.equals(row.get("target"))
                && child.equals(row.get("next")) && revision.equals(row.get("version"))
                && "HOSTED".equals(row.get("route"));
    }
    // A reservation is not a transfer. It fixes the one legitimate native
    // dispatch instant before RC8 takes control, while all leases still exist.
    // A replacement campaign, expiry before dispatch or any receipt edit fails.
    private Map<String,Object> admitted;
    private long dispatchedAt;
    boolean reserveRemote(CoopSessionState s, Predicate<String> link,CoopBattleTransition next,long now) {
        if (!s.remoteControlEnabled() || admitted!=null || closed || !session.equals(s.sessionId())
                || !child.equals(next.battleId()) || !ownsCampaign(com.fs.starfarer.api.Global.getSector())
                || status(s,link,now)!=Status.READY || next.isTimedOut(now)
                || !next.participantPlayerIds().equals(leases.keySet())
                || !CoopRemotePursuitAdmission.capable(s,leases.keySet())) return false;
        var row=CoopPursuitOrders.read(campaign,target,parent);
        if (!sameOrder(row) || !("CONFIRMED_FREE".equals(row.get("nativeDispatch"))
                || "CONFIRMED_PAID".equals(row.get("nativeDispatch"))))return false;
        admitted=Map.copyOf(row);
        dispatchedAt=now;
        return true;
    }
    boolean transferRemote(CoopRemoteControlRound proof,long now) {
        if (admitted==null || closed || now<dispatchedAt || !proof.dispatched
                || !proof.original.equals(leases.keySet()) || !proof.round.battleId().equals(child)
                || !proof.round.sessionId().equals(session) || !ownsCampaign(com.fs.starfarer.api.Global.getSector())
                || !proof.order.equals(coop.handshake.CoopChecksum.sha256Text(operation))
                || !admitted.equals(CoopPursuitOrders.read(campaign,target,parent)))return false;
        var players=new LinkedHashSet<>(proof.original);
        players.add(proof.round.authorityPlayerId());
        if (!CoopPursuitOrders.transfer(campaign,session,parent,target,child,owner,players,dispatchedAt))return false;
        closed=true;
        return true;
    }

    private BattleAPI parentBattle;
    BattleAPI parentBattle() { return parentBattle; }
    void stageParent(coop.rewards.CoopSharedRewardService rewards,BattleAPI battle) {
        if (!ownsCampaign(com.fs.starfarer.api.Global.getSector()))
            throw new IllegalStateException("pursuit parent campaign changed");
        parentBattle=battle;
        if (rewards==null) return;
        parentRepairs=rewards.repairsOnAbort(battle,parent);
        var proof=rewards.parentReturnProof(battle,session,parent);
        if (!proof.isEmpty()) CoopPursuitOrders.rememberParent(CoopPursuitOrders.data(),this,proof);
    }
    void drop(String sid,String id,String lease,long deadline) {
        if (!closed && session.equals(sid) && lease!=null && lease.equals(leases.get(id)))
            missing.merge(id,deadline,Math::min);
    }
    Status status(CoopSessionState s,Predicate<String> connected,long now) {
        if (closed || !session.equals(s.sessionId())) return Status.EXPIRED;
        try {
            var data=CoopPursuitOrders.data();
            if (!ownsStore(data) || !sameOrder(CoopPursuitOrders.read(data,target,parent))
                    || !CoopPursuitOrders.ready(data,session,parent,target,child,owner,Set.of(owner),now))
                return Status.EXPIRED;
        } catch (RuntimeException damaged) {
            coop.util.CoopLog.warn(CoopHostedTransfer.class,
                    "Pursuit receipt unreadable, revoking uncommitted entry "+child,damaged);
            return Status.EXPIRED;
        }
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
                if (entryScene!=null) entryScene.requireCurrentScene(player);
                e.setValue(peer.peerSessionId());
                missing.remove(player);
            }
        }
        return missing.isEmpty()?Status.READY:Status.WAIT;
    }
    // Only the bound authority's live ABORT may enter this path. A missing
    // or replaced row is no reason to keep START alive, nor is it permission
    // to discard its receipt, compensate, or settle the replacement.
    private Map<String,Object> awaitingReview;
    boolean finishRevocation() { return finishRevocation("PREPARATION_ABORTED"); }
    boolean finishRevocation(String reason) {
        if (closed) return true;
        if (!ownsCampaign(com.fs.starfarer.api.Global.getSector())) return false;
        var row=CoopPursuitOrders.read(CoopPursuitOrders.data(),target,parent);
        if (!sameOrder(row) || !parent.equals(row.get("holder"))) return false;
        if (CoopPursuitOrders.REVIEW.equals(row.get("phase"))) {
            if (!row.equals(awaitingReview)) return false;
        } else if (!CoopPursuitOrders.PENDING.equals(row.get("phase"))) return false;
        cancel(session,child,reason);
        return closed;
    }
    void cancel(String sid,String id,String reason) {
        if (closed || !session.equals(sid) || !child.equals(id)
                || !ownsCampaign(com.fs.starfarer.api.Global.getSector())) return;
        var data=CoopPursuitOrders.data();
        var before=CoopPursuitOrders.read(data,target,parent);
        if (CoopPursuitOrders.PENDING.equals(before.get("phase")) && sameOrder(before)
                && child.equals(before.get("next")) && parent.equals(before.get("holder"))) {
            // Keep this transition recoverable on a failed campaign journal write. Repair rows are idempotent.
            parentRepairs.run();
            var still=CoopPursuitOrders.read(data,target,parent);
            if (!sameOrder(still) || !before.equals(still))
                throw new IllegalStateException("pursuit changed while publishing parent receipts");
            var expected=new LinkedHashMap<>(before);
            expected.put("phase",CoopPursuitOrders.REVIEW);
            expected.put("occupied",List.of());
            expected.put("reason",reason);
            awaitingReview=expected;
            CoopPursuitOrders.isolate(data,session,parent,target,reason);
            if (!expected.equals(CoopPursuitOrders.read(data,target,parent)))
                throw new IllegalStateException("pursuit cancellation receipt missing");
        } else if (before.isEmpty()) {
            // A missing journal is not proof that the native call never ran.
            CoopPursuitOrders.isolate(data,session,parent,target,reason);
            var unresolved=CoopPursuitOrders.read(data,target,parent);
            if (!session.equals(unresolved.get("session")) || !CoopPursuitOrders.REVIEW.equals(unresolved.get("phase")))
                throw new IllegalStateException("unresolved pursuit not isolated");
        }
        closed=true;
    }
    boolean apply(CoopSessionState s,Predicate<String> connected,CoopBattleTransition next,
                  CoopBattleTransition.Action action,String actor,String reason,long now) {
        if (!child.equals(next.battleId()) || !session.equals(next.sessionId())
                || !session.equals(s.sessionId()) || !next.authorityPlayerId().equals(s.localPlayerId())) return false;
        if (action==CoopBattleTransition.Action.ABORT) {
            if (!actor.equals(s.localPlayerId()) || !next.phase().entryPending()) return false;
            if (!next.apply(action,actor,reason,now)) return false;
            if (!finishRevocation()) throw new IllegalStateException("Revoked pursuit awaiting original order "+child);
            return true;
        }
        // A queued packet can run before the expiry poll on this frame. Do not let
        // a late scene or COMMIT renew the expired START leg. ABORT above still works.
        if (next.phase().admittingNativeScene() && next.isTimedOut(now)) return false;
        Status state=status(s,connected,now);
        if (state==Status.EXPIRED) return false;
        withdrawExpired(next,now);
        if (state==Status.WAIT && (missing.containsKey(actor)
                || action!=CoopBattleTransition.Action.ACCEPT && action!=CoopBattleTransition.Action.SCENE_READY))
            return false;
        var mask=new LinkedHashSet<>(next.participantPlayerIds());
        if (!leases.keySet().equals(mask)) return false;
        if (action==CoopBattleTransition.Action.START && !CoopRemotePursuitAdmission.capable(s,mask)) return false;
        if (staged!=null && (action==CoopBattleTransition.Action.SCENE_READY && !staged.current(s,next,actor)
                || action==CoopBattleTransition.Action.COMMIT && !staged.canCommit(s,next))) return false;
        mask.add(s.localPlayerId());
        if (action==CoopBattleTransition.Action.COMMIT) {
            if (!next.waitingForScene().isEmpty()) return false;
            // Connection checks have run since the first read. Do not transfer
            // an identical receipt loaded into another campaign, or a replacement.
            if (!ownsCampaign(com.fs.starfarer.api.Global.getSector())) return false;
            var row=CoopPursuitOrders.read(campaign,target,parent);
            if (!sameOrder(row)) return false;
            if (CoopPursuitOrders.confirmedForce(row) && !"CONFIRMED_PAID".equals(row.get("nativeDispatch"))) return false;
        }
        if (!mask.contains(owner)) return false;
        if (action==CoopBattleTransition.Action.COMMIT) {
            if (!next.commitPursuit(actor,reason,now,()->CoopPursuitOrders.transfer(
                    campaign,session,parent,target,child,owner,mask,now))) return false;
            closed=true;
        } else if (!next.apply(action,actor,reason,now)) return false;
        if (action==CoopBattleTransition.Action.SCENE_READY) entryScene=next;
        return true;
    }
}
