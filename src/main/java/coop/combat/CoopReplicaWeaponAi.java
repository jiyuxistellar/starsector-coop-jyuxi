package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import java.util.IdentityHashMap;
import java.util.List;

/** Reversible remote-replica weapon decision suppression. Native weapons still advance and fire. */
final class CoopReplicaWeaponAi {
    private static final int MAX_SHIPS=512,MAX_GROUPS=4096;
    private static final class Group {final boolean automatic;long seen;Group(boolean automatic){this.automatic=automatic;}}
    private static final class ShipGroups {final IdentityHashMap<WeaponGroupAPI,Group> groups=new IdentityHashMap<>();long epoch;}
    private final IdentityHashMap<ShipAPI,ShipGroups> ships=new IdentityHashMap<>();
    private int groups;
    private long suppressions,failures;
    private boolean closed;

    void update(ShipAPI ship,boolean remoteOwner) {
        if(closed||ship==null)return;
        if(!remoteOwner){release(ship);return;}
        List<WeaponGroupAPI> current;
        try {current=ship.getWeaponGroupsCopy();}
        catch(RuntimeException|LinkageError ex){failures++;release(ship);return;}
        if(current==null||current.isEmpty()){release(ship);return;}
        ShipGroups state=ships.get(ship);
        if(state==null){if(ships.size()>=MAX_SHIPS)return;state=new ShipGroups();ships.put(ship,state);}
        long epoch=++state.epoch;
        for(WeaponGroupAPI group:current){
            if(group==null)continue;
            Group saved=state.groups.get(group);
            try {
                if(saved==null){
                    if(groups>=MAX_GROUPS)continue;
                    saved=new Group(group.isAutofiring());state.groups.put(group,saved);groups++;
                }
                saved.seen=epoch;
                // The native toggle invokes forceOff callbacks; do not repeat it on an already-off group.
                if(group.isAutofiring()){group.toggleOff();suppressions++;}
            }catch(RuntimeException|LinkageError ex){failures++;}
        }
        var iterator=state.groups.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();
            if(entry.getValue().seen!=epoch&&restore(entry.getKey(),entry.getValue())){iterator.remove();groups--;}
        }
        if(state.groups.isEmpty())ships.remove(ship);
    }
    private boolean restore(WeaponGroupAPI group,Group saved){
        try {
            if(group.isAutofiring()!=saved.automatic){if(saved.automatic)group.toggleOn();else group.toggleOff();}
            return true;
        }catch(RuntimeException|LinkageError ex){failures++;return false;}
    }
    private void restoreGroups(ShipGroups state){
        var iterator=state.groups.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();
            if(restore(entry.getKey(),entry.getValue())){iterator.remove();groups--;}
        }
    }
    void release(ShipAPI ship){
        ShipGroups state=ships.get(ship);if(state==null)return;
        restoreGroups(state);if(state.groups.isEmpty())ships.remove(ship);
    }
    void releaseAll(){
        var iterator=ships.values().iterator();
        while(iterator.hasNext()){var state=iterator.next();restoreGroups(state);if(state.groups.isEmpty())iterator.remove();}
    }
    void retain(CombatEngineAPI engine){
        var iterator=ships.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();boolean present;
            try{present=engine.isEntityInPlay(entry.getKey())&&!entry.getKey().isHulk();}
            catch(RuntimeException|LinkageError ex){failures++;present=false;}
            if(!present){restoreGroups(entry.getValue());if(entry.getValue().groups.isEmpty())iterator.remove();}
        }
    }
    void cleanup(){
        if(closed)return;closed=true;
        for(var state:ships.values())for(var entry:state.groups.entrySet())restore(entry.getKey(),entry.getValue());
        ships.clear();groups=0;
    }
    String statistics(){return "replicaWeaponAiSuppressions="+suppressions+" replicaWeaponAiFailures="+failures;}
}
