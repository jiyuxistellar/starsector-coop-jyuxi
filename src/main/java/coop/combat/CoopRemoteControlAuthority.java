package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.fleet.CoopGuestMirrorHandle;
import java.util.*;
import java.util.function.*;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One host scene. Only explicit, authenticated single-member orders may add ships.
 * Pilot packets and tactical orders are never deployment orders. Native deployment
 * remains the source of participation, damage, CR and shared DP accounting.
 */
final class CoopRemoteControlAuthority {
    private final CoopBattleTransition round;
    private final CombatEngineAPI engine;
    private final Map<String,Submission> submissions=new LinkedHashMap<>();
    private final Map<String,Admission> launched=new LinkedHashMap<>();
    private final Map<String,Long> refresh=new HashMap<>();
    private final Map<ShipAPI,Admission> byHull=new IdentityHashMap<>();
    private record Submission(String lease,long sequence) {}
    private record Admission(String key,FleetMemberAPI member,String nativeId,ShipAPI ship,float cost,
                             CoopCombatSpawnPlacement.Reserved support) {}
    private Admission pending;
    private boolean conflict;
    // RC8 may pump a combat callback before spawnFleetMember has returned.
    // A reentrant observer must not close a hold owned by the outer call.
    private boolean submitting, observing;

    CoopRemoteControlAuthority(CoopBattleTransition round,CombatEngineAPI engine) {
        this.round=Objects.requireNonNull(round);
        this.engine=Objects.requireNonNull(engine);
    }
    boolean owns(CoopBattleTransition current,CombatEngineAPI scene) {
        return current==round && scene==engine && round.phase()==CoopBattleTransition.Phase.ACTIVE;
    }
    // The original engine remains evidence after RETURN_BEGIN. It no longer grants control.
    boolean ownsEvidence(CoopBattleTransition current,CombatEngineAPI scene) {
        return current==round && scene==engine && (round.phase()==CoopBattleTransition.Phase.ACTIVE
                || round.phase().hasReturnMenu());
    }
    boolean unresolved() {return conflict || pending!=null;}
    boolean pendingFor(String player) {
        return pending!=null && CoopBattleEntityId.belongsToPlayer(pending.key,player);
    }
    boolean confirmedFor(String player,int count) {
        if(count<1 || count>256 || unresolved())return false;
        return launched.keySet().stream().filter(k->CoopBattleEntityId.belongsToPlayer(k,player)).count()==count;
    }
    List<ShipAPI> admittedBodies() {
        return launched.values().stream().map(Admission::ship).toList();
    }
    boolean launched(String key) { return launched.containsKey(key); }
    static boolean module(ShipAPI ship){
        return ship!=null && (ship.isStationModule() || ship.getParentStation()!=null);
    }
    boolean hasLaunch(String key,ShipAPI ship) {
        Admission row=launched.get(key);
        return row!=null && ship!=null && row.ship==ship && row.member==ship.getFleetMember();
    }
    /** A disposed campaign mirror cannot revoke the existing hull's ledger owner.
     * This fallback has no role in authenticating input or selecting a new deployment. */
    String witnessedOwner(ShipAPI ship,String live) {
        var proof=byHull.get(ship);
        if(proof==null)return live;
        if(proof.member!=ship.getFleetMember() || !proof.nativeId.equals(proof.member.getId())
                || live!=null&&!live.isBlank()&&!proof.key.equals(live)) {
            conflict=true;
            return null;
        }
        return proof.key;
    }
    // coop_ally is a separate AI-only contract. The native FID can already own that
    // mirror and its settlement. Do not admit it a second time as an independent seat.
    private static boolean availableMirror(String player,CampaignFleetAPI fleet) {
        return fleet!=null && fleet==CoopGuestMirrorHandle.current(player) && fleet.getBattle()==null;
    }
    private static boolean uniqueEngineMember(String player,FleetMemberAPI member) {
        var id=member.getId();
        if(id==null || id.isBlank())return false;
        for(var row:CoopGuestMirrorHandle.allCurrent().entrySet()) {
            if(row.getKey().equals(player))continue;
            var data=row.getValue().getFleetData();
            var list=data==null?null:data.getMembersListCopy();
            if(list==null || list.stream().anyMatch(m->m==null || id.equals(m.getId())))return false;
        }
        return true;
    }
    static Map<String,Integer> roster(String player,CampaignFleetAPI fleet,boolean mirror) {
        if(fleet==null || fleet.getFleetData()==null || player==null || player.isBlank()
                || mirror && !availableMirror(player,fleet))return Map.of();
        List<FleetMemberAPI> list=fleet.getFleetData().getMembersListCopy();
        if(list==null)return Map.of();
        Map<String,Integer> costs=new TreeMap<>();
        for(var member:list) {
            if(member==null)return Map.of();
            if(member.isFighterWing()||member.isStation()||!member.canBeDeployedForCombat())continue;
            String id=mirror?CoopGuestMirrorHandle.sourceMemberId(fleet,member.getId()):member.getId();
            if(id==null || id.isBlank() || id.length()>128 || !id.equals(id.trim())
                    || id.equals("deployment-manifest") || id.startsWith("transient:") || id.startsWith("fleet-member:")
                    || mirror && (!CoopGuestMirrorHandle.confirmsSource(player,fleet,member.getId(),id)
                                  || !uniqueEngineMember(player,member)))return Map.of();
            float dp=member.getDeploymentPointsCost();
            if(!Float.isFinite(dp)||dp<0||dp>10000||costs.put(id,(int)Math.ceil(dp))!=null||costs.size()>256)
                return Map.of();
        }
        return Collections.unmodifiableMap(costs);
    }
    private static String requested(CoopCombatInputCommand c) {
        if(!c.deploymentOnly())return "";
        List<String> ids=CoopCombatStringListCodec.unpack(c.deployedMembers());
        return ids.size()==1 && CoopCombatStringListCodec.pack(ids).equals(c.deployedMembers())?ids.get(0):"";
    }
    enum Result { BLOCKED, STALE, USED, BUDGET, WAIT, DEPLOYED }
    Result deploy(String sender,String lease,CoopCombatInputCommand order,Map<String,Integer> offered,
            CoopSharedDeploymentRuntime budget,Function<String,FleetMemberAPI> resolver,
            Function<ShipAPI,String> mapper,List<CoopCombatSpawnPlacement.Reserved> reservations,
            BooleanSupplier authorized) {
        return deploy(sender,lease,order,offered,budget,resolver,mapper,reservations,authorized,Entry.NORMAL);
    }

    enum Entry { NORMAL, INITIAL, SUPPORT }
    private boolean window(Entry entry) {
        if(engine.isCombatOver())return false;
        var ui=engine.getCombatUI();
        boolean deploying=ui!=null && ui.isShowingDeploymentDialog();
        return entry==Entry.INITIAL ? deploying : !deploying && !engine.isPaused();
    }
    Result deploy(String sender,String lease,CoopCombatInputCommand order,Map<String,Integer> offered,
            CoopSharedDeploymentRuntime budget,Function<String,FleetMemberAPI> resolver,
            Function<ShipAPI,String> mapper,List<CoopCombatSpawnPlacement.Reserved> reservations,
            BooleanSupplier authorized, Entry entry) {
        return deploy(sender,lease,order,offered,budget,resolver,mapper,reservations,authorized,entry,0f);
    }
    Result deploy(String sender,String lease,CoopCombatInputCommand order,Map<String,Integer> offered,
            CoopSharedDeploymentRuntime budget,Function<String,FleetMemberAPI> resolver,
            Function<ShipAPI,String> mapper,List<CoopCombatSpawnPlacement.Reserved> reservations,
            BooleanSupplier authorized, Entry entry,float reserve) {
        if(submitting || observing)return Result.WAIT;
        submitting=true;
        try {
            return submit(sender,lease,order,offered,budget,resolver,mapper,reservations,authorized,entry,reserve);
        } finally {
            submitting=false;
        }
    }
    private Result submit(String sender,String lease,CoopCombatInputCommand order,Map<String,Integer> offered,
            CoopSharedDeploymentRuntime budget,Function<String,FleetMemberAPI> resolver,
            Function<ShipAPI,String> mapper,List<CoopCombatSpawnPlacement.Reserved> reservations,
            BooleanSupplier authorized, Entry entry,float reserve) {
        if(!Float.isFinite(reserve) || reserve<0 || entry!=Entry.INITIAL && reserve!=0)return Result.BLOCKED;
        String id=requested(order);
        if(id.isBlank() || !offered.containsKey(id) || lease==null || lease.isBlank()
                || !order.playerId().equals(sender) || !order.peerSessionId().equals(lease)
                || !order.sessionId().equals(round.sessionId()) || !order.battleId().equals(round.battleId())
                || !round.committedParticipantPlayerIds().contains(sender) || !round.isParticipant(sender)
                || !owns(round,engine) || !authorized.getAsBoolean())return Result.BLOCKED;
        var last=submissions.get(sender);
        if(order.inputSequence()<=0||last!=null && last.lease.equals(lease)&&order.inputSequence()<=last.sequence)
            return Result.STALE;
        submissions.put(sender,new Submission(lease,order.inputSequence()));
        String key=new CoopBattleEntityId(sender,id).wireKey();
        if(launched.containsKey(key))return Result.USED;
        if(unresolved() || !budget.activeFor(engine,round.battleId()) || !window(entry))
            return Result.WAIT;
        var fleet=CoopGuestMirrorHandle.current(sender);
        if(!availableMirror(sender,fleet))return Result.BLOCKED;
        var member=resolver.apply(key);
        if(member==null || member.isFighterWing() || member.isStation() || !member.canBeDeployedForCombat()
                || !uniqueEngineMember(sender,member))return Result.BLOCKED;
        if(!CoopGuestMirrorHandle.confirmsSource(sender,fleet,member.getId(),id) || fleet.getFleetData()==null
                || fleet.getFleetData().getMembersListCopy().stream().noneMatch(m->m==member))return Result.BLOCKED;
        float dp=member.getDeploymentPointsCost();
        if(!Float.isFinite(dp) || dp<0 || (int)Math.ceil(dp)!=offered.get(id))return Result.BLOCKED;
        if(!budget.remoteAvailable(sender,key,member))return Result.USED;
        if(dp>budget.remoteRemaining()-reserve)return Result.BUDGET;
        var manager=engine.getFleetManager(0);
        float radius=member.getHullSpec()==null?300f:Math.max(300f,member.getHullSpec().getCollisionRadius());
        if(!Float.isFinite(radius))return Result.BLOCKED;
        boolean support=entry==Entry.SUPPORT;
        var at=support?CoopCombatSpawnPlacement.reinforcement(engine,radius,budget.supportSlots(reservations))
                :CoopCombatSpawnPlacement.entry(engine,radius,reservations);
        if(at==null)return Result.WAIT;
        if(manager==null || manager.getShipFor(member)!=null || engine.getShips()==null
                || engine.getShips().stream().anyMatch(s->s!=null && s.getFleetMember()==member))
            return Result.BLOCKED;
        // RC8 spawnFleetMember explicitly permits members outside the reserves. Do not expose a
        // guest ship to the host's reserve picker during a failed or disconnected submission.
        var reserves=manager.getReservesCopy();
        if(reserves==null || reserves.stream().anyMatch(m->m!=null && m!=member
                && member.getId().equals(m.getId())))return Result.BLOCKED;
        if(!authorized.getAsBoolean() || !owns(round,engine) || !availableMirror(sender,fleet)
                || !window(entry) || Float.compare(dp,member.getDeploymentPointsCost())!=0
                || !budget.remoteAvailable(sender,key,member) || dp>budget.remoteRemaining()-reserve)return Result.BLOCKED;
        // Record the attempt before crossing the native boundary. A thrown call,
        // null return or pending-add never licenses another spawn on a retry.
        var slot=support?new CoopCombatSpawnPlacement.Reserved(
                new org.lwjgl.util.vector.Vector2f(at.x,at.y),radius):null;
        String nativeId=member.getId();
        if(nativeId==null || nativeId.isBlank())return Result.BLOCKED;
        var attempt=new Admission(key,member,nativeId,null,dp,slot);
        budget.holdRemoteEntry(key,dp,support?member:null,slot);
        pending=attempt;
        ShipAPI ship=CoopCombatDeploymentEntry.explicit(engine,member,
                ()->manager.spawnFleetMember(member,at,support?270f:90f,0f));
        pending=new Admission(key,member,nativeId,ship,dp,slot);
        return readBody(budget,mapper)?Result.DEPLOYED:Result.WAIT;
    }
    /** Read back the native body even after disconnect, but never grant a new lease here. */
    boolean observe(CoopSharedDeploymentRuntime budget,Function<ShipAPI,String> mapper) {
        if(submitting || observing || pending==null || conflict)return false;
        observing=true;
        try {
            return readBody(budget,mapper);
        } finally {
            observing=false;
        }
    }
    private boolean readBody(CoopSharedDeploymentRuntime budget,Function<ShipAPI,String> mapper) {
        if(pending==null || conflict || !budget.activeFor(engine,round.battleId()))return false;
        Admission candidate=pending;
        var manager=engine.getFleetManager(0);
        if(manager==null)return false;
        ShipAPI ship=manager.getShipFor(candidate.member);
        var ships=engine.getShips();
        if(ship==null || !engine.isEntityInPlay(ship) || ships==null || ships.stream().noneMatch(s->s==ship)
                || ship.getFleetMember()==null || ship.getFleetMemberId()==null || candidate.member.getId()==null)return false;
        String mapped=mapper.apply(ship);
        boolean missing=mapped==null || mapped.isBlank();
        if(Float.compare(candidate.cost,candidate.member.getDeploymentPointsCost())!=0
                || (candidate.ship!=null && candidate.ship!=ship) || ship.getOwner()!=0
                || ship.getFleetMember()!=candidate.member || !candidate.nativeId.equals(candidate.member.getId())
                || !candidate.nativeId.equals(ship.getFleetMemberId())
                || !missing && !candidate.key.equals(mapped) || ship.isStationModule() || ship.isDrone()
                || ship.isFighter() || ship.isShuttlePod() || ship.getParentStation()!=null
                || ships.stream().anyMatch(s->s!=null && s!=ship && !module(s)
                        && (candidate.key.equals(mapper.apply(s)) || s.getFleetMember()==candidate.member
                            || candidate.nativeId.equals(s.getFleetMemberId())))) {
            conflict=true;
            return false;
        }
        // Losing the campaign mirror after a successful native return cannot
        // erase a ship. Without a live mapping require the exact returned root.
        if(missing && candidate.ship!=ship)return false;
        if(candidate.support!=null){
            // The manager already placed the hull. A delayed observation must not teleport it.
            budget.markRemoteSupport(ship,candidate.support);
        }
        ship.setAlly(true);
        budget.recordRemoteBody(candidate.key,candidate.member);
        var proof=new Admission(candidate.key,candidate.member,candidate.nativeId,ship,candidate.cost,candidate.support);
        launched.put(candidate.key,proof);
        byHull.put(ship,proof);
        pending=null;
        refresh.clear();
        return true;
    }
    boolean due(String player,long now) {
        if(refresh.getOrDefault(player,Long.MIN_VALUE)>now)return false;
        refresh.put(player,now+750);
        return true;
    }
    static String manifest(Collection<String> members){
        return coop.handshake.CoopChecksum.sha256Text(
                coop.compat.CoopNexCommandLedger.json(new TreeSet<>(members).stream().toList()));
    }
    List<String> members(String player) {
        List<String> members=new ArrayList<>();
        for(String key:launched.keySet()) {
            var id=CoopBattleEntityId.fromWireKey(key);
            if(id.playerId().equals(player))members.add(id.localEntityId());
        }
        return members;
    }

    String feedback(String player,CoopSharedDeploymentRuntime runtime,Result result) {
        return page(members(player),runtime,result,false,false);
    }
    static String page(List<String> ids,CoopSharedDeploymentRuntime runtime,Result result,
                       boolean initial,boolean done) {
        return page(ids,runtime.remoteRemaining(),result,initial,done);
    }
    static String page(List<String> ids,float left,Result result,boolean initial,boolean done) {
        if(!Float.isFinite(left))throw new IllegalStateException("invalid remote deployment budget");
        float available=Math.max(0f,left);
        return new JSONObject(Map.of("remaining",(int)Math.floor(available),"available",Float.toString(available),
                "members",new JSONArray(ids),"initial",initial,"done",done,
                "status",result==null?"":result.name())).toString();
    }
    static List<List<String>> pages(List<String> ids){
        if(ids.size()>256)throw new IllegalArgumentException("oversized manifest");
        List<List<String>> batches=new ArrayList<>();
        for(int i=0;i<ids.size();i+=8)batches.add(List.copyOf(ids.subList(i,Math.min(i+8,ids.size()))));
        return batches.isEmpty()?List.of(List.of()):batches;
    }
}
