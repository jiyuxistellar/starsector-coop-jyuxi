package coop.combat;

import coop.net.CoopMessages;
import coop.save.CoopGuestFleetImage.ForceImage;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * One solo permit spans a native encounter. A victory and a payment belong
 * to one tactical round within that encounter. No party invitation or second
 * application of the native story option is needed for its paid child.
 */
final class CoopSoloPursuit {
    private static final long TTL=60_000;
    private final Map<String,Round> live=new LinkedHashMap<>();
    private final Map<String,String> parents=new HashMap<>();
    private static final class Round {
        final CoopGuestForce.Scope scope;
        long until;
        boolean ended, won;
        String child="",operation="";
        ForceImage prepared;
        String probe="",proposed="";
        long probeSeq;
        String freeVersion="", winningMember="";
        CoopFreeSoloChoice free,menu;
        boolean freeEntered,freeChild,settled;
        // Set only by H's post-apply callback. Never transfer this authority
        // to a different sector or infer it from a timeout or a saved WIN.
        Map<String,Object> appliedIn;
        String outcome="";
        Round(CoopGuestForce.Scope scope){this.scope=scope;}
    }
    CoopGuestForce.Scope origin(String round){var r=live.get(round);return r==null?null:r.scope;}
    void clear(){ live.clear();parents.clear(); }
    boolean begin(CoopGuestForce.Scope scope,boolean permitValid,long now,Map<String,Object> data) {
        if(!permitValid || scope.permit().isBlank() || scope.target().isBlank() || scope.lease()==null
                || scope.lease().isBlank() || !CoopBattleIdentity.belongsTo(scope.round(),scope.session(),scope.owner()))
            return false;
        return enter(scope,now,data,null);
    }
    private boolean enter(CoopGuestForce.Scope scope,long now,Map<String,Object> data,CoopFreeSoloChoice free) {
        var prior=live.get(scope.round());
        if(prior!=null)return prior.scope.equals(scope)&&!prior.ended;
        String parent=parents.get(scope.round());
        if(parent!=null) {
            var source=live.get(parent);
            if(source==null || source.appliedIn!=null || !source.won || now>=source.until || !source.child.equals(scope.round())
                    || !source.scope.owner().equals(scope.owner()) || !source.scope.permit().equals(scope.permit())
                    || !source.scope.target().equals(scope.target()) || !source.scope.session().equals(scope.session()))return false;
        } else if(live.values().stream().anyMatch(r->r.scope.permit().equals(scope.permit())))return false;
        if (live.size()>=128) {
            // An ancestor can time out while its child is still fighting. Keep both ends
            // until the final result has reconciled every entered link.
            Set<String> pinned=new HashSet<>();
            for (Round r:live.values()) if ((r.won || r.freeEntered && !r.settled) && !r.child.isEmpty() && live.containsKey(r.child)) {
                pinned.add(r.scope.round());
                pinned.add(r.child);
            }
            live.entrySet().removeIf(e->e.getValue().until<=now && !e.getKey().equals(parent) && !pinned.contains(e.getKey())
                    && e.getValue().appliedIn==null && (!e.getValue().freeChild || e.getValue().settled));
            parents.entrySet().removeIf(e->!live.containsKey(e.getValue()));
            if(live.size()>=128)return false;
        }
        // Rejection for capacity must not consume the durable payment.
        if (parent!=null) {
            Round source=live.get(parent);
            if (source.free!=null) {
                if (!source.free.equals(free) || source.freeEntered || CoopGuestForce.exists(data,parent)) return false;
                if(!CoopFreeSoloLedger.enter(data,free,source.until))return false;
                source.freeEntered=true;
            } else if (free!=null || !CoopGuestForce.enterSolo(data,source.scope,source.operation,scope.round())) return false;
        }
        var entered=new Round(scope);
        entered.until=now+TTL;
        entered.freeChild=free!=null;
        live.put(scope.round(),entered);
        return true;
    }
    void end(String owner,String round,String outcome,String ship,long now) {
        var r=live.get(round);
        if(r==null||r.ended||!r.scope.owner().equals(owner))return;
        r.outcome=outcome;r.ended=true;r.won="WIN".equals(outcome)&&!ship.isBlank()&&ship.length()<=512;
        if(r.won)r.winningMember=ship;
        r.until=now+TTL;
    }
    // One declaration per authenticated solo BEGIN. Keep the target proof in H's version space.
    CoopFreeSoloChoice offer(CoopGuestForce.Scope origin,String version) {
        var r=live.get(origin.round());
        if(r==null || r.ended || !r.scope.equals(origin) || !version.matches("[0-9a-f]{64}")
                || !r.freeVersion.isEmpty() && !version.equals(r.freeVersion))return null;
        r.freeVersion=version;
        return CoopFreeSoloChoice.offer(origin,version);
    }
    // An OFFER from the original callback precedes SELECT on the ordered
    // invite lane. A missing or conflicting menu cannot be supplied by SELECT.
    void menu(CoopFreeSoloChoice offer,String actor,String fresh,long now) {
        var r=live.get(offer.parent());
        if (r==null || r.menu!=null || !offer.valid(r.scope) || !actor.equals(r.scope.owner())
                || !offer.version().equals(r.freeVersion) || !fresh.equals(r.freeVersion)
                || r.settled || r.free!=null || now>=r.until) return;
        r.menu=offer;
    }
    String decide(CoopFreeSoloChoice order,String actor,boolean query,String fresh,Map<String,Object> data,long now,String host,String lease,long sequence) {
        var r=live.get(order.parent());
        if(r==null || !order.valid(r.scope) || !actor.equals(r.scope.owner()) || !order.version().equals(r.freeVersion))
            return "DENIED";
        if(r.free!=null && !order.equals(r.free))return "CONFLICT";
        if(r.appliedIn!=null)return "DENIED";
        if(r.freeEntered)return "ENTERED";
        if(now>=r.until)return "EXPIRED";
        if(!order.equals(r.menu))return query ? "MISSING" : "DENIED";
        if(!r.ended)return "WAIT_WIN";
        if(!r.won || !r.winningMember.equals(order.member()) || !fresh.equals(r.freeVersion)
                || r.prepared!=null || CoopGuestForce.exists(data,order.parent()))return "DENIED";
        if(r.free!=null)return CoopFreeSoloLedger.selected(data,order,r.until)?"SELECTED":"DENIED";
        if(query)return "MISSING";
        if(!r.child.isEmpty() || parents.containsKey(order.child()) || live.containsKey(order.child())
                || live.size()>=128 || live.values().stream().anyMatch(x->x.operation.equals(order.operation())))return "CONFLICT";
        // Reserve this one name. The child has no Round or rights until its engine reports BEGIN.
        if(!CoopFreeSoloLedger.select(data,r.scope,order,r.until,host,lease,sequence))return "CONFLICT";
        r.free=order;r.child=order.child();r.operation=order.operation();
        parents.put(r.child,r.scope.round());
        return "SELECTED";
    }
    CoopFreeSoloChoice reservedFree(String child) {
        var r=live.get(parents.get(child));
        return r==null?null:r.free;
    }
    boolean enterFree(CoopGuestForce.Scope scope, CoopMessages.Payload begin,String fresh,long now,Map<String,Object> data) {
        var order=reservedFree(scope.round());
        if(order==null || !order.version().equals(fresh) || !order.matchesEntry(begin,scope.lease()))return false;
        return enter(scope,now,data,order);
    }
    boolean freeHeld(String target,long now) {
        return live.values().stream().anyMatch(r->r.scope.target().equals(target) && !r.settled
                && (r.freeChild || r.free!=null || !r.freeVersion.isEmpty() && (!r.ended || r.won) && now<r.until));
    }
    boolean pendingFreeBegin(String child) {
        return reservedFree(child)!=null && !live.containsKey(child);
    }
    boolean canReconcile(CoopBattleResult result,long now,Map<String,Object> data,boolean laterParent) {
        var round=result.battleId();
        if(pendingFreeBegin(round))return false;
        if(CoopFreeSoloLedger.recorded(data,round) && (live.get(round)==null || live.get(round).settled))return false;
        var current=live.get(round);
        if(current!=null && current.appliedIn!=null)return false;
        if(current!=null && (current.free!=null || current.freeChild)) {
            if(current.free!=null && (current.freeEntered || !laterParent))return false;
            if(!current.ended || !current.scope.owner().equals(result.engagingPlayerId())
                    || !result.outcome().equals(current.outcome)
                    || !Set.copyOf(result.involvedFleetIds()).equals(Set.of(current.scope.target())))return false;
        }
        for (var target:result.involvedFleetIds()) {
            if(CoopFreeSoloLedger.held(data,target) && (current==null || current.free==null && !current.freeChild))return false;
            if(freeHeld(target,now) && (current==null || !current.scope.target().equals(target)
                    || !current.scope.owner().equals(result.engagingPlayerId())))return false;
        }
        return true;
    }
    boolean held(String target,long now) {
        return live.values().stream().anyMatch(r->r.scope.target().equals(target)
                && (!r.ended || r.won) && now<r.until);
    }
    boolean reserved(String child,String permit) {
        return parents.containsKey(child) || live.values().stream().anyMatch(r->!r.child.isEmpty()&&r.scope.permit().equals(permit));
    }
    void signal(String player,String round,long now){
        var r=live.get(round);
        if(r!=null&&!r.ended&&r.scope.owner().equals(player))r.until=now+TTL;
    }
    void retryApplied(Map<String,Object> data) {
        for(var r:live.values())if(r.appliedIn!=null)
            reconciled(data,r.scope.owner(),r.scope.round(),Set.of(r.scope.target()));
    }
    void verifySelections(Map<String,Object> data) {
        retryApplied(data);
        for (var r:live.values()) if (r.free!=null && !r.freeEntered && !r.settled
                && !CoopFreeSoloLedger.selected(data,r.free,r.until))
            throw new IllegalStateException("原追击选择与本次共同保存不符。");
    }
    boolean pending(long now) {
        return live.values().stream().anyMatch(r->r.freeChild && !r.settled
                || r.won && !r.child.isEmpty() && !live.containsKey(r.child) && now<r.until);
    }
    void reconciled(Map<String,Object> data,String owner,String round,Set<String> targets) {
        Round current=live.get(round);
        if(current==null||current.settled||!current.ended||!owner.equals(current.scope.owner())||!targets.contains(current.scope.target()))return;
        // A late parent result is not proof that its paid successor has returned.
        if(!current.child.isEmpty() && (current.free==null || current.freeEntered))return;
        var free=current.free!=null?current.free:reservedFree(round);
        if(free!=null) {
            if(data==null || current.appliedIn!=null && current.appliedIn!=data)
                throw new IllegalStateException("免费追击结算须核对原战役。");
            current.appliedIn=data;
            CoopFreeSoloLedger.settle(data,free,round);
        }
        while(true) {
            String parent=parents.get(round);
            if(parent==null)break;
            CoopGuestForce.closeSolo(data,parent,round);
            round=parent;
        }
        current.appliedIn=null;
        for(var r:live.values())if(r.scope.permit().equals(current.scope.permit())){r.won=false;r.settled=true;}
    }
    // The caller has already checked the sender's live authenticated connection, campaign and snapshot sequence.
    CoopMessages.Message frame(Map<String,Object> data,String player,String lease,String session,String round,
                               String binding,String operation,String stage,String child,ForceImage image,
                               long sequence,long now,boolean targetAvailable) {
        var r=live.get(round);
        if(r==null||r.free!=null||!r.won||!targetAvailable||now>=r.until||!player.equals(r.scope.owner())
                || !session.equals(r.scope.session()) || !r.scope.binding().equals(binding)
                || !CoopBattleIdentity.belongsTo(child,session,player)||child.equals(round)||live.containsKey(child)
                || parents.containsKey(child)&&!parents.get(child).equals(round)
                || !r.child.isEmpty()&&(!r.child.equals(child)||!r.operation.equals(operation)))return null;
        if("PREPARE".equals(stage)) {
            if(!lease.equals(r.scope.lease()) || image==null || image.points()<1 || !operation.matches("[0-9a-f-]{36}")
                    || !r.child.isEmpty() || CoopGuestForce.exists(data,round)
                    || r.prepared!=null && (!operation.equals(r.probe)||!child.equals(r.proposed)||sequence<=r.probeSeq))return null;
            r.prepared=image;r.probe=operation;r.proposed=child;r.probeSeq=sequence;
            return new CoopMessages.Message(CoopMessages.Type.BATTLE_INVITE_DECLINE,session,sequence,now,
                    json(Map.of("soloForce",operation,"prepared",image.digest(),"parent",round,"child",child,"bind",binding,
                            "owner",player,"lease",lease,"fleetId",r.scope.target(),"requestSeq",sequence)));
        }
        if(r.prepared!=null && r.child.isEmpty()){
            if(!("AFTER".equals(stage)||"RETRY".equals(stage))||!r.probe.equals(operation)||!r.proposed.equals(child)
                    ||image==null||lease==null||lease.isBlank()||r.scope.lease().equals(lease)&&sequence<=r.probeSeq
                    ||"AFTER".equals(stage)&&!r.scope.lease().equals(lease)
                    ||!image.parent().equals(r.prepared.revision()) || image.points()!=r.prepared.points()-1
                    ||!image.other().equals(r.prepared.other()) || image.revision().equals(image.parent()))return null;
            if(!CoopGuestForce.record(data,r.scope,operation,false,r.prepared,r.probeSeq))return null;
            r.operation=operation;r.child=child;parents.put(child,round);
        }
        if ("RETRY".equals(stage)) {
            var paid=CoopGuestForce.read(data,round);
            if(image==null || lease==null || lease.isBlank() || !child.equals(r.child) || !operation.equals(r.operation))return null;
            if("CONFIRMING".equals(paid.get("state"))) {
                // Only reconstruct a missing AFTER from an adjacent revision of the same actor.
                // A reconnect can restart TCP numbering. The original reservation remains immutable.
                if(!image.parent().equals(paid.get("revision")) || image.revision().equals(image.parent())
                        || !image.other().equals(paid.get("other"))
                        || image.points()!=Integer.parseInt((String)paid.get("points"))-1)return null;
                if(!CoopGuestForce.record(data,r.scope,operation,true,image,sequence,lease))return null;
                paid=CoopGuestForce.read(data,round);
            }
            if (!CoopGuestForce.paid(data,r.scope,operation)
                    || !image.parent().equals(paid.get("revision"))
                    || !image.revision().equals(paid.get("paidRevision")) || !image.other().equals(paid.get("other"))
                    || !Integer.toString(image.points()).equals(paid.get("remaining")))return null;
        } else {
            if(!r.scope.lease().equals(lease)||!("BEFORE".equals(stage)||"AFTER".equals(stage)))return null;
            if(!CoopGuestForce.record(data,r.scope,operation,"AFTER".equals(stage),image,sequence))return null;
            if("BEFORE".equals(stage)) {
                r.operation=operation;r.child=child;parents.put(child,round);
                return null;
            }
        }
        if(!child.equals(r.child)||!CoopGuestForce.reserveSolo(data,r.scope,operation,child))return null;
        // A tagged reply on the established invitation control lane never enters the choice UI.
        return new CoopMessages.Message(CoopMessages.Type.BATTLE_INVITE_DECLINE,session,sequence,now,
                json(Map.of("soloForce",operation,"parent",round,"child",child,"bind",binding,
                        "owner",player,"lease",lease,"fleetId",r.scope.target(),"requestSeq",sequence)));
    }
    static boolean matches(CoopMessages.Message reply,CoopGuestForce.Scope scope,String operation,String child,String lease) {
        if(operation.isEmpty()||!scope.session().equals(reply.sessionId())
                || reply.type()!=CoopMessages.Type.BATTLE_INVITE_DECLINE)return false;
        var p=CoopMessages.payload(reply);
        return operation.equals(p.requiredString("soloForce")) && scope.binding().equals(p.requiredString("bind"))
                && scope.owner().equals(p.requiredString("owner"))&&scope.round().equals(p.requiredString("parent"))
                && child.equals(p.requiredString("child"))&&scope.target().equals(p.requiredString("fleetId"))
                && Objects.equals(lease,p.requiredString("lease"));
    }
}
