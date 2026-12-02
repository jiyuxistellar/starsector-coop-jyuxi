package coop.combat;

import java.util.*;
import java.util.function.Consumer;

/** Bounded, retryable reconciliation. Only authenticated replica frames may reach this class. */
public final class CoopCombatEntityReconciler<T> {
    public interface Port<T> {
        /** Parent identity is a dependency, never a hint to invent an unattached duplicate. */
        default String parentId(CoopCombatAuthorityFrame.EntityState state) { return ""; }
        T find(CoopCombatAuthorityFrame.EntityState state);
        T findRemoved(String entityId);
        T spawn(CoopCombatAuthorityFrame.EntityState state, CoopCombatAuthorityFrame frame);
        boolean present(T entity);
        void apply(T entity, CoopCombatAuthorityFrame.EntityState state, CoopCombatAuthorityFrame frame);
        void remove(T entity, boolean destroyed);
    }
    private record Retry(long at, int attempts) { }
    private final Port<T> port;
    private final Map<String,T> entities = new LinkedHashMap<>();
    private final Map<String,Retry> retries = new HashMap<>();
    private final Map<String,CoopCombatAuthorityFrame.Removal> tombstones = new LinkedHashMap<>();
    private final Map<String,Long> ackedAt = new HashMap<>();
    private final Map<String,Long> nextRemovalProbe = new HashMap<>();
    private long removalProbes;
    private final Consumer<CoopCombatAuthorityFrame.Removal> acknowledge;
    private CoopCombatAuthorityFrame latest;
    private CoopCombatAuthorityFrame dependencyFrame;
    private Map<String,String> dependencyParents=Map.of();
    private List<CoopCombatAuthorityFrame.EntityState> dependencyStates=List.of(),orderedStates=List.of();
    private long dependencyBuilds,dependencyReuses;
    private long spawnAttempts, failures, applications, confirmedRemovals;
    public String statistics() { return "mapped="+entities.size()+" retry="+retries.size()+" spawnAttempts="+spawnAttempts
            +" removalProbes="+removalProbes+" failures="+failures+" applications="+applications+" removed="+confirmedRemovals
            +" dependencyBuilds="+dependencyBuilds+" dependencyReuses="+dependencyReuses; }

    public CoopCombatEntityReconciler(Port<T> port, Consumer<CoopCombatAuthorityFrame.Removal> acknowledge) {
        this.port = Objects.requireNonNull(port); this.acknowledge = Objects.requireNonNull(acknowledge);
    }
    public boolean offer(CoopCombatAuthorityFrame frame) {
        if (latest != null && !frame.isNewerThan(latest)) return false;
        if (tombstones.size() + frame.removals().stream().filter(r -> !tombstones.containsKey(r.entityId())).count() > 4096)
            throw new IllegalStateException("combat tombstone cap exceeded");
        if(latest!=null){
            var complete=new HashSet<String>();for(var d:latest.shipStates())complete.add(d.entityId());
            // Missing blueprints are a dependency wait. A real blueprint response may wake it,
            // but ordinary motion updates must not disable failure backoff.
            for(var d:frame.shipStates())if(!complete.contains(d.entityId()))retries.remove(d.entityId());
        }
        latest = frame;
        invalidateDependencies();
        for (var removal : frame.removals()) {
            var old=tombstones.get(removal.entityId());
            var merged=old==null?removal:new CoopCombatAuthorityFrame.Removal(removal.entityId(),
                    Math.max(old.tick(),removal.tick()),old.destroyed()||removal.destroyed());
            tombstones.put(removal.entityId(),merged);
            if(!merged.equals(old)){ackedAt.remove(removal.entityId());nextRemovalProbe.remove(removal.entityId());}
        }
        return true;
    }
    void baseline(){latest=null;retries.clear();invalidateDependencies();}
    void invalidateDependencies(){dependencyFrame=null;dependencyParents=Map.of();dependencyStates=orderedStates=List.of();}
    void reliableRemovals(List<CoopCombatAuthorityFrame.Removal> removals){
        for(var removal:removals){var old=tombstones.get(removal.entityId());if(old==null||removal.tick()>old.tick()){if(tombstones.size()>=4096&&!tombstones.containsKey(removal.entityId()))throw new IllegalStateException("combat tombstone cap");tombstones.put(removal.entityId(),removal);nextRemovalProbe.remove(removal.entityId());invalidateDependencies();}}
    }
    public void advance(long now) {
        if (latest == null) return;
        int spawnBudget = 4;
        // Explicit tombstones, never snapshot omission, authorize deletion. Confirm before ACK.
        int removalBudget=16;
        for (var removal : tombstones.values()) {
            if(now<nextRemovalProbe.getOrDefault(removal.entityId(),Long.MIN_VALUE))continue;
            if(removalBudget--<=0)continue;
            removalProbes++;
            T entity = entities.get(removal.entityId());
            try {
                if (entity == null) entity = port.findRemoved(removal.entityId());
                if (entity != null && port.present(entity)) port.remove(entity, removal.destroyed());
                if (entity == null || !port.present(entity)) {
                    entities.remove(removal.entityId()); retries.remove(removal.entityId());
                    // Confirmed absent bodies need periodic orphan checks, not a full engine scan
                    // every render frame. Pending/failed removals still retry every frame.
                    nextRemovalProbe.put(removal.entityId(),now+1000);
                    if (latest.removals().stream().anyMatch(r->r.entityId().equals(removal.entityId())&&r.tick()==removal.tick()) && now - ackedAt.getOrDefault(removal.entityId(), Long.MIN_VALUE / 2) >= 1000) {
                        acknowledge.accept(removal); confirmedRemovals++; ackedAt.put(removal.entityId(), now);
                    }
                }
            } catch (RuntimeException | LinkageError ex) { /* retry removal; never acknowledge a failure */ }
        }
        for (var state : dependencyOrder()) {
            if (tombstones.containsKey(state.entityId()) || !isShip(state.kind()) || !state.alive()) continue;
            T entity = entities.get(state.entityId());
            try {
                String parent=port.parentId(state);
                if(parent!=null&&!parent.isEmpty()){
                    T dependency=entities.get(parent);
                    if(dependency==null||!port.present(dependency))continue;
                }
                if (entity != null && !port.present(entity)) { entities.remove(state.entityId()); entity = null; }
                if (entity == null) {
                    Retry retry = retries.get(state.entityId());
                    if (retry != null && now < retry.at()) continue;
                    entity = port.find(state);
                    if (entity == null) {
                        if (spawnBudget-- <= 0) continue;
                        spawnAttempts++;
                        entity = port.spawn(state, latest);
                    }
                    if (entity == null || !port.present(entity)) { failed(state.entityId(), now); continue; }
                    if (entities.size() >= 4096) throw new IllegalStateException("live entity cap exceeded");
                    entities.put(state.entityId(), entity);
                }
                Retry failure = retries.get(state.entityId());
                if (failure != null && now < failure.at()) continue;
                port.apply(entity, state, latest); applications++;
                retries.remove(state.entityId());
            } catch (RuntimeException | LinkageError ex) { failed(state.entityId(), now); }
        }
        // A capped/partial snapshot must never delete or forget a live mapped entity.
    }
    private List<CoopCombatAuthorityFrame.EntityState> dependencyOrder(){
        boolean unchanged=dependencyFrame==latest;
        if(unchanged)for(var state:dependencyStates)if(!Objects.equals(dependencyParents.get(state.entityId()),Objects.toString(port.parentId(state),""))){unchanged=false;break;}
        if(unchanged){dependencyReuses++;return orderedStates;}
        var states=new LinkedHashMap<String,CoopCombatAuthorityFrame.EntityState>();
        for(var state:latest.entities())if(isShip(state.kind())&&state.alive()&&!tombstones.containsKey(state.entityId()))states.put(state.entityId(),state);
        var parents=new HashMap<String,String>();for(var state:states.values())parents.put(state.entityId(),Objects.toString(port.parentId(state),""));
        var ordered=new ArrayList<CoopCombatAuthorityFrame.EntityState>();var done=new HashSet<String>();var visiting=new HashSet<String>();
        for(var state:states.values())order(state,states,parents,ordered,done,visiting,0);
        dependencyFrame=latest;dependencyParents=parents;dependencyStates=List.copyOf(states.values());orderedStates=List.copyOf(ordered);dependencyBuilds++;
        return orderedStates;
    }
    private boolean order(CoopCombatAuthorityFrame.EntityState state,Map<String,CoopCombatAuthorityFrame.EntityState> states,
            Map<String,String> parents,List<CoopCombatAuthorityFrame.EntityState> ordered,Set<String> done,Set<String> visiting,int depth){
        if(done.contains(state.entityId()))return true;
        if(depth>16||!visiting.add(state.entityId()))return false;
        try{
            String parent=parents.get(state.entityId());
            if(parent!=null&&!parent.isEmpty()){
                if(tombstones.containsKey(parent))return false;
                var dependency=states.get(parent);
                if(dependency!=null){if(!order(dependency,states,parents,ordered,done,visiting,depth+1))return false;}
                // External parent availability stays live in advance(), including late arrivals.
            }
            done.add(state.entityId());ordered.add(state);return true;
        }finally{visiting.remove(state.entityId());}
    }
    private void failed(String id, long now) {
        failures++;
        Retry old = retries.get(id); int attempts = old == null ? 1 : Math.min(8, old.attempts()+1);
        retries.put(id, new Retry(now + Math.min(4000, 250L << (attempts-1)), attempts));
    }
    public static boolean isShip(CoopSharedCombatFrame.EntityKind kind) {
        return kind == CoopSharedCombatFrame.EntityKind.SHIP || kind == CoopSharedCombatFrame.EntityKind.FIGHTER
                || kind == CoopSharedCombatFrame.EntityKind.DRONE;
    }
    public int mappedCount() { return entities.size(); }
    public int pendingRetryCount() { return retries.size(); }
}
