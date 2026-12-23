package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Observes assignments created by the native map after a deliberate local input. */
final class CoopFleetTacticalInput {
    record Order(CoopFleetCommand.Action action, String member, String target, CoopNativeTacticalCommand nativeOrder) {
        Order(CoopFleetCommand.Action action, String member, String target) { this(action, member, target, null); }
        Order marker() { return new Order(action, "", target, nativeOrder); }
        Order removal() {
            return new Order(action, member, target, new CoopNativeTacticalCommand(nativeOrder.type(), nativeOrder.target(), true));
        }
    }
    private record Snapshot(Map<String, Order> assignments, boolean assault, boolean retreat) {}
    private final Deque<Order> outgoing = new ArrayDeque<>();
    private final Map<Order, Integer> retries = new LinkedHashMap<>();
    private String battle = "";
    private String connection = "";
    void replicaScope(String battleId,String lease) {
        if (!java.util.Objects.equals(connection,lease)) {
            scope("");
            connection=lease;
        }
        scope(battleId);
    }
    // A native side-wide retreat is a one-shot toggle. While the initial map
    // is paused there may be no authority deployment to bind it to yet.
    Order nextReplicaOrder(CoopCombatAuthorityFrame authority) {
        if (retryVisible(authority)) return null;
        followNewDeployments(authority);
        var order=next();
        if (order!=null && order.action()==CoopFleetCommand.Action.FULL_RETREAT
                && order.member().isEmpty() && (authority==null || !battle.equals(authority.battleId())
                        || authority.simulationMillis()<=0)) return null;
        if (order!=null && order.action()==CoopFleetCommand.Action.FULL_RETREAT && order.member().isEmpty()
                && deferredRetreat && awaitingRetreat) {
            if (!retreatSession.isEmpty() && (!retreatSession.equals(authority.sessionId())
                    || !retreatAuthority.equals(authority.authorityPlayerId()))) {
                outgoing.removeFirst();
                retries.remove(order);
                deferredRetreat=awaitingRetreat=false;
                return null;
            }
            retreatSession=authority.sessionId();
            retreatAuthority=authority.authorityPlayerId();
            retreatTick=authority.authorityTick();
        }
        return order;
    }
    private final java.util.Set<String> orderedRetreats=new HashSet<>();
    private String retreatOwner="";
    private String retreatSession="",retreatAuthority="";
    private long retreatTick=-1;
    static final String NO_DEPLOYED_AI="no living deployed AI ships owned by this player in command scope";
    static final String PILOT_BUSY="pilot selection precedes native retreat AI";
    private String automaticMember="";
    private String pilotFollow="";
    private boolean awaitingRetreat;
    private boolean armedRetreat;
    private boolean deferredRetreat;
    // The native command map can close on the same input. Sample the side's
    // transition even when the assignments view has already disappeared.
    private static boolean withdrawing(CombatEngineAPI engine) {
        var manager=engine==null?null:engine.getFleetManager(0);
        var tasks=manager==null?null:manager.getTaskManager(false);
        return tasks!=null && tasks.isInFullRetreat();
    }

    static String emptyRetreatNotice(CoopFleetCommand.Request request) {
        var entity=request.controlledEntityId();
        if (entity.isEmpty()) return "本次整队撤退未执行。当前没有可接令的本人 AI 舰，请核对后续逐舰回执。";
        String label="";
        if (CoopBattleEntityId.belongsToPlayer(entity,request.playerId())) {
            String id=CoopBattleEntityId.fromWireKey(entity).localEntityId();
            if (id.startsWith("fleet-member:")) id=id.substring("fleet-member:".length());
            if (id.matches("[A-Za-z0-9_-]{1,32}")) label=" ["+id+"]";
        }
        return "单舰"+label+" 当前不可接令，此单未执行。其他舰船的回执仍有效。";
    }

    static boolean emptyDeployment(CoopFleetCommand.Result answer) {
        return answer.code()==CoopFleetCommand.Code.UNAUTHORIZED && answer.totalCount()==0
                && answer.members().isEmpty() && (NO_DEPLOYED_AI.equals(answer.reason())
                    || PILOT_BUSY.equals(answer.reason()));
    }

    boolean result(CoopFleetCommand.Request request,CoopFleetCommand.Result answer) {
        if (!request.sessionId().equals(answer.sessionId()) || !request.playerId().equals(answer.playerId())
                || !request.battleId().equals(answer.battleId()) || request.sequence()!=answer.sequence()
                || !battle.equals(request.battleId()) || !answer.terminal()) return false;
        if(request.action()==CoopFleetCommand.Action.FULL_RETREAT && request.controlledEntityId().isEmpty()
                && awaitingRetreat && request.playerId().equals(retreatOwner)){
            if (!request.sessionId().equals(retreatSession)) return false;
            if(answer.code()==CoopFleetCommand.Code.APPLIED || answer.code()==CoopFleetCommand.Code.PARTIAL_APPLIED){
                // Member detail is bounded. An omitted member may already have spent
                // a command point. Never infer missing execution from a truncated list.
                for (var m:answer.members()) {
                    var name=memberName(m.entityId());
                    if (name!=null) orderedRetreats.add(name);
                }
                awaitingRetreat=false;
                if (orderedRetreats.size()!=answer.totalCount() || answer.totalCount()==0)
                    deferredRetreat=false;
            } else if(emptyDeployment(answer) && NO_DEPLOYED_AI.equals(answer.reason())){
                // Only the authority's empty roster response can defer until new evidence.
                // A participant denial is terminal, even if it has the same wire code.
                awaitingRetreat=false;
            } else if (answer.code()!=CoopFleetCommand.Code.STALE_REVISION) {
                awaitingRetreat=deferredRetreat=false;
            }
        }
        // A side-wide retreat may reach the authority before the flagship's automatic
        // input. A real denial, a manual order or an ambiguous outcome stays final.
        String target=request.controlledEntityId();
        // A matching late revision rejection must not fall through to the
        // direct-order retry path after the player has resumed manual control.
        if (pilotRevoked && inFlightFollow!=null && inFlightFollow.member().equals(target)) {
            pilotRevoked=false;
            inFlightFollow=null;
            return false;
        }
        boolean pilotPending=emptyDeployment(answer) && PILOT_BUSY.equals(answer.reason())
                && !target.isEmpty() && target.equals(automaticMember);
        boolean conflict=answer.code()==CoopFleetCommand.Code.STALE_REVISION;
        if (!target.isEmpty() && target.equals(pilotFollow) && !conflict && !pilotPending) {
            pilotFollow="";
            inFlightFollow=null;
        }
        if ((conflict || pilotPending)
                && request.action()==CoopFleetCommand.Action.FULL_RETREAT
                && (request.controlledEntityId().isEmpty() || inFlightFollow!=null
                    && inFlightFollow.member().equals(request.controlledEntityId()))) {
            if (!deferredRetreat || !request.sessionId().equals(retreatSession)
                    || !request.playerId().equals(retreatOwner)) return false;
            if (!request.controlledEntityId().isEmpty()) {
                var name=memberName(request.controlledEntityId());
                if (name==null || !orderedRetreats.contains(name)) return false;
                var retry=new Order(request.action(),request.controlledEntityId(),request.targetEntityId(),request.nativeOrder());
                if (pilotPending) pilotFollow=target;
                if (retries.merge(retry,1,Integer::sum)>12) {
                    pilotFollow="";
                    retries.remove(retry);
                    return false;
                }
                revisionRetry=retry;
                return true;
            }
        }
        return result(request,answer.code());
    }

    // CoopNetPump.remoteBattleEntityKey encodes the owner's original member id.
    // Local authority snapshots may use fleet-member:. Neither is a reason to
    // rewrite the wire key. The authority will re-bind the exact ship and pilot.
    private String memberName(String id) {
        if (!CoopBattleEntityId.belongsToPlayer(id,retreatOwner)) return null;
        String name=CoopBattleEntityId.fromWireKey(id).localEntityId();
        if (name.startsWith("fleet-member:")) name=name.substring("fleet-member:".length());
        return name.isBlank() || name.indexOf(':')>=0 ? null : name;
    }

    // At most one per snapshot. A slow previous command must not leave a
    // second ship queued after it died, changed owner or disappeared.
    private Order following;
    // A rejected revision has not consumed CP. A retry still requires the
    // same unique deployment in a later frame, including on paused maps.
    private Order revisionRetry;
    private Order inFlightFollow;
    private boolean pilotRevoked;
    private boolean retryVisible(CoopCombatAuthorityFrame frame) {
        if (revisionRetry==null) return false;
        var pending=revisionRetry;
        boolean same=deferredRetreat && frame!=null && battle.equals(frame.battleId())
                && retreatSession.equals(frame.sessionId()) && retreatAuthority.equals(frame.authorityPlayerId());
        if (same && (frame.authorityTick()<=retreatTick || frame.simulationMillis()<=0)) return true;
        revisionRetry=null;
        if (same) {
            retreatTick=frame.authorityTick();
            String expected=memberName(pending.member());
            int count=0;
            boolean valid=false;
            for (var member:frame.entities()) {
                if (expected==null || !expected.equals(memberName(member.entityId()))) continue;
                count++;
                valid=pending.member().equals(member.entityId()) && member.alive()
                        && member.ownerPlayerId().equals(retreatOwner)
                        && member.kind()==CoopSharedCombatFrame.EntityKind.SHIP
                        && member.side()==CoopSharedCombatFrame.Side.FRIENDLY;
            }
            if (valid && count==1) {
                following=pending;
                outgoing.addFirst(pending);
                return false;
            }
        }
        retries.remove(pending);
        if (!same) deferredRetreat=false;
        return false;
    }

    private void followNewDeployments(CoopCombatAuthorityFrame frame) {
        if (following!=null) {
            if (deferredRetreat && frame!=null && battle.equals(frame.battleId())
                    && retreatSession.equals(frame.sessionId()) && retreatAuthority.equals(frame.authorityPlayerId())
                    && frame.authorityTick()==retreatTick) return;
            outgoing.removeFirstOccurrence(following);
            following=null;
        }
        if(!deferredRetreat || awaitingRetreat || retreatOwner.isBlank() || frame==null
                || !battle.equals(frame.battleId()) || frame.simulationMillis()<=0
                || !frame.sessionId().equals(retreatSession) || !frame.authorityPlayerId().equals(retreatAuthority)
                || frame.authorityTick()<=retreatTick || !outgoing.isEmpty() || orderedRetreats.size()>=64)return;
        retreatTick=frame.authorityTick();
        var candidates=new LinkedHashMap<String,String>();
        for(var member:frame.entities()){
            if(member.kind()!=CoopSharedCombatFrame.EntityKind.SHIP || !member.alive()
                    || member.side()!=CoopSharedCombatFrame.Side.FRIENDLY
                    || !member.ownerPlayerId().equals(retreatOwner)) continue;
            var name=memberName(member.entityId());
            if (name==null || orderedRetreats.contains(name)) continue;
            candidates.merge(name,member.entityId(),(first,other)->"");
        }
        for (String wire:candidates.values()) if (!wire.isEmpty()) {
            following=new Order(CoopFleetCommand.Action.FULL_RETREAT,wire,"");
            add(following);
            break;
        }
    }
    private Snapshot before;
    private int observeFrames;

    void scope(String battleId) {
        if (battle.equals(battleId)) return;
        battle = battleId;
        before = null;
        pilotRevoked=false;
        automaticMember=pilotFollow="";
        armedRetreat=deferredRetreat=awaitingRetreat=false;
        following=revisionRetry=inFlightFollow=null;orderedRetreats.clear();retreatOwner=retreatSession=retreatAuthority="";retreatTick=-1;
        observeFrames = 0;
        outgoing.clear();
        retries.clear();
    }

    void before(CombatEngineAPI engine, List<InputEventAPI> events, String player, Function<ShipAPI, String> ids) {
        if (!commandMap(engine) || events == null || events.stream().noneMatch(CoopFleetTacticalInput::mapInput)) return;
        before = snapshot(engine, player, ids);
        if(!before.retreat)armedRetreat=true;
        observeFrames = 5;
    }

    void after(CombatEngineAPI engine, String player, Function<ShipAPI, String> ids) {
        automaticMember="";
        if (observeFrames <= 0 && !deferredRetreat) return;
        boolean ordered=withdrawing(engine);
        if (ordered && deferredRetreat && player.equals(retreatOwner)) {
            var ship=engine.getPlayerShip();
            // Same RC8 inverted UI flag used by CoopCombatPilotInputCollector.
            if (ship!=null && ship.isAlive() && !ship.isHulk() && !ship.isShuttlePod()
                    && !engine.isUIAutopilotOn()) {
                String id=ids.apply(ship);
                if (id!=null && memberName(id)!=null) automaticMember=id;
            }
            if (!pilotFollow.isEmpty() && !pilotFollow.equals(automaticMember)) {
                if (following!=null && pilotFollow.equals(following.member())) {
                    outgoing.removeFirstOccurrence(following);
                    retries.remove(following);
                    following=null;
                }
                if (revisionRetry!=null && pilotFollow.equals(revisionRetry.member())) {
                    retries.remove(revisionRetry);
                    revisionRetry=null;
                }
                if (inFlightFollow!=null && pilotFollow.equals(inFlightFollow.member())) {
                    retries.remove(inFlightFollow);
                    pilotRevoked=true;
                }
                pilotFollow="";
            }
        }
        if(deferredRetreat && !ordered){
            pilotFollow="";
            deferredRetreat=false;
            if (revisionRetry!=null) retries.remove(revisionRetry);
            revisionRetry=null;
            if (following!=null) outgoing.removeFirstOccurrence(following);
            following=null;
            outgoing.removeIf(x->x.action()==CoopFleetCommand.Action.FULL_RETREAT
                    && (x.member().isEmpty() || orderedRetreats.contains(memberName(x.member()))));
        }
        if(observeFrames<=0)return;
        observeFrames--;
        boolean edge=armedRetreat && ordered && !deferredRetreat;
        if(edge){
            armedRetreat=false;
            add(new Order(CoopFleetCommand.Action.FULL_RETREAT, "", ""));
            retreatOwner=player; deferredRetreat=awaitingRetreat=true;
            retreatSession=retreatAuthority="";
            retreatTick=-1;
            orderedRetreats.clear();
        }
        if(!commandMap(engine))return;
        var now = snapshot(engine, player, ids);
        boolean global = edge || before.assault != now.assault;
        if (!edge && before.assault != now.assault) add(new Order(now.assault ? CoopFleetCommand.Action.ASSAULT_OWNED
                : CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", ""));
        if (!global) {
            var changedTargets = new HashSet<Order>();
            for (var entry : now.assignments.entrySet()) {
                if (!entry.getKey().startsWith("ship|")) continue;
                var old = before.assignments.get(entry.getKey());
                if (entry.getValue().equals(old) || old == null && entry.getValue().nativeOrder == null) continue;
                add(entry.getValue());
                changedTargets.add(entry.getValue().marker());
            }
            for (var entry : now.assignments.entrySet()) {
                if (entry.getKey().startsWith("ship|") || before.assignments.containsKey(entry.getKey())
                        || changedTargets.contains(entry.getValue())) continue;
                add(entry.getValue());
            }
            for (var entry : before.assignments.entrySet()) {
                if (entry.getKey().startsWith("ship|") || now.assignments.containsKey(entry.getKey())) continue;
                add(entry.getValue().removal());
            }
        }
        before = now;
    }

    private void add(Order order) {
        outgoing.addLast(order);
    }

    Order next() { return outgoing.peekFirst(); }
    void sent() {
        pilotRevoked=false;
        var sent=outgoing.pollFirst();
        inFlightFollow=sent!=null && sent==following?sent:null;
        if (inFlightFollow!=null) {
            orderedRetreats.add(memberName(sent.member()));
            following=null;
        }
    }

    /** Retry against the authority revision carried by the response. */
    boolean result(CoopFleetCommand.Request request, CoopFleetCommand.Code code) {
        var order = new Order(request.action(), request.controlledEntityId(), request.targetEntityId(), request.nativeOrder());
        if (code == CoopFleetCommand.Code.STALE_REVISION && retries.merge(order, 1, Integer::sum) <= 12) {
            outgoing.addFirst(order);
            return true;
        }
        retries.remove(order);
        return false;
    }

    private static boolean mapInput(InputEventAPI input) {
        return input != null && !input.isConsumed() && !input.isRepeat() && (input.isMouseDownEvent() || input.isMouseUpEvent() || input.isKeyDownEvent());
    }

    private static boolean commandMap(CombatEngineAPI engine) {
        var ui = engine == null ? null : engine.getCombatUI();
        return ui != null && ui.isShowingCommandUI() && !ui.isShowingDeploymentDialog() && !engine.isUIShowingDialog();
    }

    private static Snapshot snapshot(CombatEngineAPI engine, String player, Function<ShipAPI, String> ids) {
        var fleet = engine.getFleetManager(0);
        if (fleet == null || engine.getShips() == null) return new Snapshot(Map.of(), false, false);
        var side = fleet.getTaskManager(false);
        var own = new LinkedHashMap<String, Order>();
        var observed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<CombatTaskManagerAPI, Boolean>());
        for (var ship : engine.getShips()) {
            if (ship == null || !ship.isAlive() || ship == engine.getPlayerShip() || ship.getOwner() != 0 || ship.isFighter() || ship.isStationModule()) continue;
            String member = ids.apply(ship);
            if (member == null || member.isBlank() || !CoopBattleEntityId.belongsToPlayer(member, player)) continue;
            var deployed = fleet.getDeployedFleetMember(ship);
            if (deployed == null || !deployed.canBeGivenOrders()) continue;
            var tasks = fleet.getTaskManager(deployed.isAlly());
            if (tasks == null) continue;
            Order order = order(tasks.getAssignmentFor(ship), member, ids);
            if (order != null) own.put("ship|" + member, order);
            if (observed.add(tasks) && tasks.getAllAssignments() != null) for (var assignment : tasks.getAllAssignments()) {
                Order offered = order(assignment, "", ids);
                if (offered != null && offered.nativeOrder != null)
                    own.put("marker|" + offered.nativeOrder.type() + "|" + offered.nativeOrder.target() + "|" + offered.target, offered);
            }
        }
        return new Snapshot(own, side != null && side.isFullAssault(), side != null && side.isInFullRetreat());
    }

    static Order order(CombatFleetManagerAPI.AssignmentInfo entry, String member, Function<ShipAPI, String> ids) {
        if (entry == null) return new Order(CoopFleetCommand.Action.SEARCH_AND_DESTROY, member, "");
        var target = entry.getTarget();
        var type = entry.getType();
        if (type == null) return null;
        if (type == CombatAssignmentType.RETREAT) return new Order(CoopFleetCommand.Action.FULL_RETREAT, member, "");
        if (type == CombatAssignmentType.SEARCH_AND_DESTROY) return new Order(CoopFleetCommand.Action.SEARCH_AND_DESTROY, member, "");
        CoopNativeTacticalCommand.Target kind;
        String key;
        if (target instanceof BattleObjectiveAPI objective) {
            kind = CoopNativeTacticalCommand.Target.OBJECTIVE;
            key = CoopTacticalOrder.objectiveId(objective);
        } else if (target instanceof DeployedFleetMemberAPI deployed && deployed.getShip() != null) {
            kind = CoopNativeTacticalCommand.Target.SHIP;
            key = ids.apply(deployed.getShip());
        } else if (target != null) {
            kind = CoopNativeTacticalCommand.Target.POINT;
            key = CoopNativeTacticalCommand.encodePoint(target.getLocation());
        } else {
            kind = CoopNativeTacticalCommand.Target.NONE;
            key = "";
        }
        if (key == null || (key.isBlank() && kind != CoopNativeTacticalCommand.Target.NONE)
                || (key.equals(member) && !key.isEmpty())) return null;
        try {
            return new Order(CoopFleetCommand.Action.NATIVE_ASSIGNMENT, member, key, new CoopNativeTacticalCommand(type, kind, false));
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
    }
}
