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
    private boolean closed;
    CoopCombatDeploymentEntry(CombatEngineAPI engine,BooleanSupplier authorized,
            Predicate<FleetMemberAPI> localMember,Predicate<ShipAPI> remoteMember,boolean initialScene,
            List<CoopCombatSpawnPlacement.Reserved> slots){
        this.engine=engine;this.authorized=authorized;this.localMember=localMember;this.remoteMember=remoteMember;this.slots=slots;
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
        if(ship==null||seen.size()>=2048||!seen.add(ship))return false;
        if(ship.getOwner()==0&&!ship.isFighter()&&!ship.isDrone()&&!ship.isShuttlePod()
                &&!ship.isStationModule()&&ship.getParentStation()==null&&ship.getFleetMember()!=null){
            String id=ship.getFleetMember().getId();if(id!=null&&!id.isBlank())enteredMembers.add(id);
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
    @Override public void close(){if(closed)return;closed=true;
        var listeners=engine.getListenerManager();if(listeners!=null)listeners.removeListener(this);
        var data=engine.getCustomData();if(data!=null&&data.get(KEY)==this)data.remove(KEY);
        seen.clear();enteredMembers.clear();slots.clear();explicitMember=null;
    }
}
