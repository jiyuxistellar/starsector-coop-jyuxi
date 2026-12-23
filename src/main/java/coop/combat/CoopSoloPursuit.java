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
        Round(CoopGuestForce.Scope scope){this.scope=scope;}
    }
    CoopGuestForce.Scope origin(String round){var r=live.get(round);return r==null?null:r.scope;}
    void clear(){ live.clear();parents.clear(); }
    boolean begin(CoopGuestForce.Scope scope,boolean permitValid,long now,Map<String,Object> data) {
        if(!permitValid || scope.permit().isBlank() || scope.target().isBlank() || scope.lease()==null
                || scope.lease().isBlank() || !CoopBattleIdentity.belongsTo(scope.round(),scope.session(),scope.owner()))
            return false;
        var prior=live.get(scope.round());
        if(prior!=null)return prior.scope.equals(scope)&&!prior.ended;
        String parent=parents.get(scope.round());
        if(parent!=null) {
            var source=live.get(parent);
            if(source==null || !source.won || now>=source.until || !source.child.equals(scope.round())
                    || !source.scope.owner().equals(scope.owner()) || !source.scope.permit().equals(scope.permit())
                    || !source.scope.target().equals(scope.target()) || !source.scope.session().equals(scope.session())
                    || !CoopGuestForce.enterSolo(data,source.scope,source.operation,scope.round()))return false;
        } else if(live.values().stream().anyMatch(r->r.scope.permit().equals(scope.permit())))return false;
        if (live.size()>=128) {
            live.entrySet().removeIf(e->e.getValue().until<=now && !e.getKey().equals(parent));
            parents.entrySet().removeIf(e->!live.containsKey(e.getValue()));
            if(live.size()>=128)return false;
        }
        var entered=new Round(scope);
        entered.until=now+TTL;
        live.put(scope.round(),entered);
        return true;
    }
    void end(String owner,String round,String outcome,String ship,long now) {
        var r=live.get(round);
        if(r==null||r.ended||!r.scope.owner().equals(owner))return;
        r.ended=true;r.won="WIN".equals(outcome)&&!ship.isBlank()&&ship.length()<=512;
        r.until=now+TTL;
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
    boolean pending(long now) {
        return live.values().stream().anyMatch(r->r.won&&!r.child.isEmpty()&&!live.containsKey(r.child)&&now<r.until);
    }
    void reconciled(Map<String,Object> data,String owner,String round,Set<String> targets) {
        Round current=live.get(round);
        if(current==null||!current.ended||!owner.equals(current.scope.owner())||!targets.contains(current.scope.target()))return;
        String parent=parents.get(round);
        if(parent!=null)CoopGuestForce.closeSolo(data,parent,round);
        for(var r:live.values())if(r.scope.permit().equals(current.scope.permit()))r.won=false;
    }
    // The caller has already checked the sender's live authenticated connection, campaign and snapshot sequence.
    CoopMessages.Message frame(Map<String,Object> data,String player,String lease,String session,String round,
                               String binding,String operation,String stage,String child,ForceImage image,
                               long sequence,long now,boolean targetAvailable) {
        var r=live.get(round);
        if(r==null||!r.won||!targetAvailable||now>=r.until||!player.equals(r.scope.owner())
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
