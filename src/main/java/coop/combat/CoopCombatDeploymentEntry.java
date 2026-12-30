package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.FleetMemberDeploymentListener;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.util.*;
import java.util.function.*;
import org.lwjgl.util.vector.Vector2f;

/** One native scene's entry placement; no movement correction after an instance was observed. */
final class CoopCombatDeploymentEntry implements FleetMemberDeploymentListener,AutoCloseable {
    private static final String KEY="coop.manual-entry.v1";
    private final CombatEngineAPI engine;
    private final BooleanSupplier authorized;
    private final Predicate<FleetMemberAPI> localMember;
    private final Predicate<ShipAPI> remoteMember;
    private final Set<ShipAPI> seen=Collections.newSetFromMap(new IdentityHashMap<>());
    // Native member IDs belong to this engine, not to the owner's network namespace.
    // Retain admission after a hull leaves getShips (retreat, phase, or native replacement).
    private final Set<String> enteredMembers=new HashSet<>();
    private final List<CoopCombatSpawnPlacement.Reserved> slots;
    private FleetMemberAPI explicitMember;
    private boolean closed, detached;
    private final boolean initialObservation;
    private boolean nativeBodyObserved;

    // The first deployment screen is neutral only if observed continuously from
    // engine creation, before simulation, with no player-side body or losses.
    boolean pristineDeployment(CombatEngineAPI current) {
        return pristineDeployment(current, null);
    }

    private String deploymentGuard = "unproven";

    boolean pristineDeployment(CombatEngineAPI current, com.fs.starfarer.api.campaign.BattleAPI expected) {
        if (!initialObservation || closed || current!=engine || nativeBodyObserved || !enteredMembers.isEmpty()
                || engine.getTotalElapsedTime(false)!=0f || engine.getCombatUI()==null
                || !engine.getCombatUI().isShowingDeploymentDialog()) return false;
        var fleet=engine.getFleetManager(0);
        var ships=engine.getShips();
        if (ships==null || fleet==null || ships.stream().anyMatch(Objects::isNull)
                || !empty(fleet.getDisabledCopy()) || !empty(fleet.getDestroyedCopy())
                || !empty(fleet.getRetreatedCopy())) return false;
        var deployed = fleet.getDeployedCopy();
        if (deployed == null) return false;
        var friendly = ships.stream().filter(ship -> ship.getOwner() == 0).toList();
        if (friendly.isEmpty()) return deployed.isEmpty();
        // RC8 may auto-spawn an allied civilian wing on the opening selection
        // screen before any seat has deployed. A friendly flag is not ownership.
        if (friendly.size() != deployed.size()) return deny("unmatched-members");
        var sector = com.fs.starfarer.api.Global.getSector();
        var player = sector == null ? null : sector.getPlayerFleet();
        var battle = player == null ? null : coop.compat.CoopEncounterBattleIdentity.original(player.getBattle());
        if (battle == null || expected != null && battle != expected) return deny("changed-battle");
        var side = battle.getPlayerSideSnapshot();
        if (side == null || side.stream().noneMatch(f -> f == player)) return deny("missing-player");
        var members = Collections.newSetFromMap(new IdentityHashMap<FleetMemberAPI,Boolean>());
        members.addAll(deployed);
        var mirrors = coop.fleet.CoopGuestMirrorHandle.allCurrent();
        var stations=new IdentityHashMap<ShipAPI,com.fs.starfarer.api.campaign.CampaignFleetAPI>();
        var children=new IdentityHashMap<ShipAPI,Set<String>>();
        var modules=Collections.newSetFromMap(new IdentityHashMap<ShipAPI,Boolean>());
        for (var ship : friendly) {
            var member = ship.getFleetMember();
            if (member == null || !members.remove(member) || fleet.getShipFor(member) != ship)
                return deny("unmatched-ship");
            if (!ship.isAlly() || !member.isAlly() || ship.getOriginalOwner()!=0 || ship.isHulk())
                return deny("not-native-ally");
            if (member.getId() == null || member.getId().isBlank() || !member.getId().equals(ship.getFleetMemberId()))
                return deny("unbound-member");
            var origin = battle.getSourceFleet(member);
            // RC8 station attachments have deployed bodies but no independent
            // campaign roster. Do not discover a side from their ally bit.
            if (ship.isStationModule()) {
                var root=ship.getParentStation();
                var slot=ship.getStationSlot();
                if(root==null || root==ship || root.isStationModule() || !root.isStation()
                        || root.getParentStation()!=null || slot==null || slot.getId()==null || slot.getId().isBlank())
                    return deny("unattached-module");
                if(localMember.test(member) || remoteMember.test(ship))return deny("controlled-module");
                if(!children.computeIfAbsent(root,r->new HashSet<>()).add(slot.getId())
                        || !modules.add(ship)) return deny("duplicate-mount");
                continue;
            }
            if(ship.getParentStation()!=null || ship.getStationSlot()!=null)return deny("unexpected-mount");
            // The campaign's combined-fleet index can be unavailable during
            // teardown. Only a unique object in the original side's complete
            // rosters may fill a missing entry. Never overrule an actual source.
            if (origin == null) {
                for (var candidate : side) {
                    if (candidate==null || candidate.getFleetData()==null) return deny("incomplete-side");
                    var list=candidate.getFleetData().getMembersListCopy();
                    if (list==null) return deny("missing-roster");
                    var initial=candidate.getFleetData().getSnapshot();
                    for (var roster : initial==null ? List.of(list) : List.of(list,initial)) {
                        boolean found=false;
                        for (var own : roster) {
                            if (own==null || own.getId()==null) return deny("incomplete-roster");
                            if (!member.getId().equals(own.getId())) continue;
                            if (found || own!=member || origin!=null && origin!=candidate)
                                return deny("ambiguous-roster");
                            found=true;
                            origin=candidate;
                        }
                    }
                }
                if (origin==null) return deny("absent-from-rosters");
            }
            if (origin==player || origin.isPlayerFleet()) return deny("player-source");
            if (mirrors.containsValue(origin)) return deny("mirror-source");
            var bound=origin;
            if (side.stream().noneMatch(f -> f==bound)) return deny("outside-original-side");
            var tags = origin.getMemoryWithoutUpdate();
            if (tags == null || tags.contains(coop.fleet.CoopMirrorTags.PLAYER_MIRROR_TAG)
                    || localMember.test(member) || remoteMember.test(ship)) return deny("protected-source");
            if (ship.isStation()) stations.put(ship,origin);
        }
        for (var attached : children.entrySet()) {
            var root=attached.getKey();
            var origin=stations.get(root);
            if(origin==null)return deny("unproven-root");
            var listed=root.getChildModulesCopy();
            if(listed==null || listed.size()!=attached.getValue().size())return deny("partial-tree");
            for(var child:listed) {
                if(child==null || child.getParentStation()!=root || !modules.remove(child))
                    return deny("changed-tree");
                var declared=battle.getSourceFleet(child.getFleetMember());
                if(declared!=null && declared!=origin)return deny("conflicting-source");
            }
        }
        return members.isEmpty() && modules.isEmpty();
    }
    private boolean deny(String reason) { deploymentGuard = reason; return false; }

    /** One bounded readback on isolation. Never used as a substitute for pristineDeployment. */
    String isolationEvidence(CombatEngineAPI current) {
        var ui = engine.getCombatUI();
        var fleet = engine.getFleetManager(0);
        var ships = engine.getShips();
        String counts = fleet == null ? "unknown" : sizeOf(fleet.getDeployedCopy()) + "/"
                + sizeOf(fleet.getDisabledCopy()) + "/" + sizeOf(fleet.getDestroyedCopy()) + "/"
                + sizeOf(fleet.getRetreatedCopy());
        return "initial=" + initialObservation + " closed=" + closed + " bound=" + (engine == current)
                + " elapsed=" + engine.getTotalElapsedTime(false)
                + " dialog=" + (ui != null && ui.isShowingDeploymentDialog())
                + " body=" + nativeBodyObserved + " members=" + enteredMembers.size()
                + " total=" + sizeOf(ships) + " ally=" + (ships == null ? -1 :
                ships.stream().filter(x -> x != null && x.getOwner() == 0).count())
                + " deployed/disabled/destroyed/retreated=" + counts + " reason=" + deploymentGuard
                + " types=" + bodyTypes(ships);
    }
    private static Map<String,Integer> bodyTypes(List<ShipAPI> ships) {
        Map<String,Integer> types=new TreeMap<>();
        if (ships!=null) for(var ship: ships) {
            if(ship==null || ship.getOwner()!=0) continue;
            var member=ship.getFleetMember();
            var hull=ship.getHullSpec();
            String kind=(ship.isFighter()?"fighter":ship.isDrone()?"drone":ship.isShuttlePod()?"pod":
                    ship.isStationModule()?"module":ship.isStation()?"station":"ship")
                    +"/"+(hull==null?"?":hull.getHullId())+"/"+(member==null?"no-member":member.getType());
            types.merge(types.containsKey(kind) || types.size()<20 ? kind:"others",1,Integer::sum);
        }
        return types;
    }
    private static int sizeOf(List<?> items) { return items == null ? -1 : items.size(); }

    private static boolean empty(List<?> items) { return items!=null && items.isEmpty(); }
    CoopCombatDeploymentEntry(CombatEngineAPI engine,BooleanSupplier authorized,
            Predicate<FleetMemberAPI> localMember,Predicate<ShipAPI> remoteMember,boolean initialScene,
            List<CoopCombatSpawnPlacement.Reserved> slots){
        this.engine=engine;this.authorized=authorized;this.localMember=localMember;this.remoteMember=remoteMember;this.slots=slots;
        initialObservation=initialScene && engine.getListenerManager()!=null;
        // Map/native setup may create fleet members before EveryFrameCombatPlugin.init.
        // FleetManager also exposes pending native bodies not yet in engine.getShips().
        var existing=Collections.newSetFromMap(new IdentityHashMap<ShipAPI,Boolean>());
        existing.addAll(Objects.requireNonNullElse(engine.getShips(),List.<ShipAPI>of()));
        var manager=engine.getFleetManager(0);
        if(manager!=null)for(var member:Objects.requireNonNullElse(manager.getDeployedCopy(),List.<FleetMemberAPI>of()))
            if(member!=null){var ship=manager.getShipFor(member);if(ship!=null)existing.add(ship);}
        for(var ship:existing)if(remember(ship)&&initialScene&&authorized.getAsBoolean()
                &&normal(ship)&&remoteMember.test(ship))place(ship);
        var listeners=engine.getListenerManager();if(listeners!=null)listeners.addListener(this);
        var data=engine.getCustomData();if(data!=null)data.put(KEY,this);
    }
    private boolean remember(ShipAPI ship){
        if(ship==null || ship.getOwner()==0 || seen.size()>=2048)nativeBodyObserved=true;
        if(ship==null||seen.size()>=2048)return false;
        if(!seen.add(ship)){
            if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","DEPLOY_BODY","CHANGE","SKIP","SAME_BODY","","","","","engine",coop.presence.Flight.ref(engine),"body",coop.presence.Flight.ref(ship));
            return false;
        }
        if(ship.getOwner()==0&&!ship.isFighter()&&!ship.isDrone()&&!ship.isShuttlePod()
                &&!ship.isStationModule()&&ship.getParentStation()==null&&ship.getFleetMember()!=null){
            var original=ship.getFleetMember();String id=original.getId();
            if(id!=null&&!id.isBlank()){
                boolean first=enteredMembers.add(id);
                if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","DEPLOY_ENTRY","WRITE","INFO",first?"FIRST_BODY":"NEW_BODY","","","",id,
                        "engine",coop.presence.Flight.ref(engine),"body",coop.presence.Flight.ref(ship),"member",coop.presence.Flight.ref(original),"entered",true);
            }
        }
        return true;
    }
    static boolean hasEntered(CombatEngineAPI engine,FleetMemberAPI member){
        var data=engine.getCustomData();Object value=data==null?null:data.get(KEY);
        return value instanceof CoopCombatDeploymentEntry e&&!e.closed&&e.engine==engine
                &&(e.seen.size()>=2048||e.enteredMembers.contains(member.getId()));
    }
    static Set<ShipAPI> enteredShips(CombatEngineAPI engine){
        var data=engine.getCustomData();Object value=data==null?null:data.get(KEY);
        return value instanceof CoopCombatDeploymentEntry e&&!e.closed&&e.engine==engine?Collections.unmodifiableSet(e.seen):Set.of();
    }
    private static boolean normal(ShipAPI ship){return ship!=null&&ship.getOwner()==0&&!ship.isHulk()
            &&!ship.isFighter()&&!ship.isDrone()&&!ship.isShuttlePod()&&!ship.isStation()
            &&!ship.isStationModule()&&ship.getParentStation()==null&&ship.getStationSlot()==null
            &&ship.getFleetMember()!=null&&ship.getLocation()!=null&&ship.getVelocity()!=null;}
    @Override public void reportFleetMemberDeployed(DeployedFleetMemberAPI deployed){
        if(closed||deployed==null)return;
        try{
            var ship=deployed.getShip();
            // Register exact instances even during a programmatic spawn which later throws.
            if(!remember(ship))return;
            if(deployed.getMember()==explicitMember){reserve(ship);return;}
            if(!normal(ship)||!authorized.getAsBoolean())return;
            boolean manual=false;var ui=engine.getCombatUI();
            if(localMember.test(deployed.getMember())&&ui!=null&&ui.isShowingDeploymentDialog()){
                var selected=ui.getCurrentlySelectedInFleetDeploymentDialog();
                if(selected!=null)for(var member:selected)if(member==deployed.getMember()){manual=true;break;}
            }
            if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","DEPLOY_CALLBACK","READ","INFO",manual?"NATIVE_SELECTED":"NO_MANUAL_WITNESS","","","","","engine",coop.presence.Flight.ref(engine),"body",coop.presence.Flight.ref(ship));
            if(manual||remoteMember.test(ship))place(ship);
        }catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(getClass(),"Coop native deployment entry unavailable",ex);}
    }
    private boolean place(ShipAPI ship){
        float radius=Math.max(300f,ship.getCollisionRadius());var at=CoopCombatSpawnPlacement.entry(engine,radius,slots);
        if(at==null)return false; // no later in-combat relocation if this admission has no safe slot
        ship.getLocation().set(at);ship.setFacing(90f);ship.getVelocity().set(0,0);ship.setAngularVelocity(0);
        engine.updateStationModuleLocations(ship);
        reserve(ship);
        return true;
    }
    private void reserve(ShipAPI ship){if(normal(ship))slots.add(new CoopCombatSpawnPlacement.Reserved(
            new Vector2f(ship.getLocation()),Math.max(300f,ship.getCollisionRadius())));}
    /** Explicit Coop spawns already supply a position. UI selection is not their source. */
    static ShipAPI explicit(CombatEngineAPI engine,FleetMemberAPI member,Supplier<ShipAPI> spawn){
        var data=engine.getCustomData();Object value=data==null?null:data.get(KEY);
        var entry=value instanceof CoopCombatDeploymentEntry e&&!e.closed&&e.engine==engine?e:null;
        if(entry==null)return spawn.get();
        var prior=entry.explicitMember;entry.explicitMember=member;
        try{var ship=spawn.get();if(entry.remember(ship))entry.reserve(ship);return ship;}finally{entry.explicitMember=prior;}
    }
    // A normal return from removeListener alone does not attest teardown.
    boolean detachedFromEngine(){
        var listeners=engine.getListenerManager();
        var data=engine.getCustomData();
        if((listeners!=null && listeners.hasListener(this)) || (data!=null && data.get(KEY)==this))
            detached=false;
        return detached;
    }
    @Override public void close(){
        if(detached)return;
        // Disable placement immediately. If unregistering was interrupted,
        // read back the native registration before retrying this same entry.
        boolean retry=closed;
        closed=true;
        var listeners=engine.getListenerManager();
        if(listeners!=null && (!retry || listeners.hasListener(this)))listeners.removeListener(this);
        var data=engine.getCustomData();if(data!=null&&data.get(KEY)==this)data.remove(KEY);
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","DEPLOY_UNLOAD","BEFORE","INFO","CLEAR_ENGINE","","","","","engine",coop.presence.Flight.ref(engine),"count",enteredMembers.size());
        seen.clear();enteredMembers.clear();slots.clear();explicitMember=null;
        detached=true;
    }
}
