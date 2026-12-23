package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import com.fs.starfarer.api.combat.listeners.ApplyDamageResultAPI;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.api.combat.listeners.DamageListener;
import com.fs.starfarer.api.combat.listeners.DamageTakenModifier;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Reads resolved state from the host's actual CombatEngineAPI. It never mutates gameplay state. */
public final class CoopCombatAuthorityCapture {
    private final CoopCombatMissileEndCapture missileEnds=new CoopCombatMissileEndCapture();
    private final Deque<CoopCombatAuthorityFrame.HitEvent> recentMissileEnds=new ArrayDeque<>();
    private final Map<String,Long> missileEndMillis=new java.util.HashMap<>();
    private final Map<String,Long> missingSinceMillis=new java.util.LinkedHashMap<>();
    private final Map<String,Boolean> phaseDiagnostics=new java.util.LinkedHashMap<>();
    private static final int MAX_REMEMBERED_HITS = 128;
    private static final int MAX_CAPTURED_TRANSIENTS = 256;

    private final IdentityHashMap<Object, String> transientIds = new IdentityHashMap<>();
    private final CoopCombatPartIdentity partIdentities = new CoopCombatPartIdentity();
    private final Deque<CoopCombatAuthorityFrame.HitEvent> recentHits = new ArrayDeque<>();
    private final IdentityHashMap<DamagingProjectileAPI,CoopCombatAuthorityFrame.EntityState> observedShots=new IdentityHashMap<>();
    private final IdentityHashMap<DamagingProjectileAPI,Long> observedShotMillis=new IdentityHashMap<>();
    private record Critical(CoopCombatAuthorityFrame.HitEvent hit,CoopCombatAuthorityFrame.Removal removal){}
    private final Deque<Critical> critical=new ArrayDeque<>();private boolean criticalOverflow;
    private void critical(Critical event){if(critical.size()>=8192){criticalOverflow=true;return;}critical.addLast(event);}
    List<CoopCombatAuthorityFrame> reliablePages(CoopCombatAuthorityFrame scope){if(criticalOverflow)throw new IllegalStateException("authority critical event capture bound exceeded");var pages=new ArrayList<CoopCombatAuthorityFrame>();var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();var deaths=new ArrayList<CoopCombatAuthorityFrame.Removal>();for(var event:critical){if(hits.size()+deaths.size()>=128){pages.add(criticalPage(scope,hits,deaths));hits=new ArrayList<>();deaths=new ArrayList<>();}if(event.hit()!=null)hits.add(event.hit());else deaths.add(event.removal());}if(!hits.isEmpty()||!deaths.isEmpty())pages.add(criticalPage(scope,hits,deaths));return pages;}
    private static CoopCombatAuthorityFrame criticalPage(CoopCombatAuthorityFrame scope,List<CoopCombatAuthorityFrame.HitEvent> hits,List<CoopCombatAuthorityFrame.Removal> deaths){return new CoopCombatAuthorityFrame(scope.sessionId(),scope.battleId(),scope.authorityPlayerId(),scope.authorityTick(),scope.simulationMillis(),List.of(),List.of(),hits,List.of(),deaths,List.of(),scope.authorityMillis());}
    void reliableCommitted(){critical.clear();}
    private long transientSequence;
    private final CoopCombatSamplingOrder samplingOrder = new CoopCombatSamplingOrder();
    private long damageSequence;
    private long currentTick,lifecycleMillis;
    private final Map<String,Long> hitMillis=new java.util.HashMap<>();
    private String sessionId = "";
    private String battleId = "";
    private String authorityPlayerId = "";
    private CombatEngineAPI listenerEngine;
    private DamageListener damageListener;
    private final CoopCombatKillAttribution killAttribution = new CoopCombatKillAttribution();
    private Function<ShipAPI, String> killSourceIdentity;

    void trackKillSources(Function<ShipAPI, String> resolver) { killSourceIdentity = resolver; }

    Map<com.fs.starfarer.api.fleet.FleetMemberAPI, CoopBattleEntityId> provenKills(
            String round, Set<com.fs.starfarer.api.fleet.FleetMemberAPI> casualties) {
        return killAttribution.fromNativeCasualties(round, casualties);
    }

    void closeKillTracking() { killAttribution.close(); }

    private record Contact(DamagingProjectileAPI shot,Vector2f point,boolean shield,long tick){}
    private final IdentityHashMap<CombatEntityAPI,Deque<Contact>> impactContacts=new IdentityHashMap<>();
    private final class DamageObserver implements DamageListener,DamageTakenModifier {
        public String modifyDamageTaken(Object param,CombatEntityAPI target,com.fs.starfarer.api.combat.DamageAPI damage,Vector2f point,boolean shield){
            if (killSourceIdentity != null) {
                try { killAttribution.before(param, target); }
                catch (RuntimeException | LinkageError unavailable) { /* Keep the native damage path intact. */ }
            }
            // Vanilla's later DamageListener may name only the attacking ship. Observe the
            // original projectile and exact contact now, but emit nothing until damage resolves.
            if(param instanceof DamagingProjectileAPI shot&&target!=null&&point!=null&&Float.isFinite(point.x)&&Float.isFinite(point.y)
                    &&(impactContacts.size()<256||impactContacts.containsKey(target))){
                var stack=impactContacts.computeIfAbsent(target,k->new ArrayDeque<>());
                if(stack.size()<8)stack.addLast(new Contact(shot,new Vector2f(point),shield,currentTick));
            }
            return null; // Observer only: never change damage, armor, EMP or flux.
        }
        public void reportDamageApplied(Object source, CombatEntityAPI target, ApplyDamageResultAPI result) {
            if (killSourceIdentity != null && result != null) {
                try { killAttribution.after(battleId, source, target, result.getDamageToHull(), killSourceIdentity); }
                catch (RuntimeException | LinkageError unavailable) { /* An unreadable strike is not evidence. */ }
            }
            onDamageApplied(source, target, result);
        }
    }
    private String listenerBattleId = "";
    private Function<ShipAPI, String> currentRemoteOwnerMapper;

    private final java.util.Set<String> removedEntityIds = new java.util.HashSet<>();
    private final Map<String,ShipAPI> previousShipObjects = new java.util.HashMap<>();
    private final Map<String,Boolean> previousShips = new java.util.LinkedHashMap<>();
    private final Map<String,CoopCombatAuthorityFrame.Removal> pendingRemovals = new java.util.LinkedHashMap<>();
    private final Map<String,java.util.Set<String>> removalAcks = new java.util.HashMap<>();
    private java.util.Set<String> removalRecipients = java.util.Set.of();
    public void setRemovalRecipients(java.util.Set<String> recipients) {
        removalRecipients = java.util.Set.copyOf(recipients);
    }
    public boolean acknowledgeRemoval(String entityId, long tick, String peerId) {
        var removal = pendingRemovals.get(entityId);
        if (removal == null || removal.tick() != tick || !removalRecipients.contains(peerId)) return false;
        var acks = removalAcks.computeIfAbsent(entityId, ignored -> new java.util.HashSet<>());
        acks.add(peerId);
        if (!removalRecipients.isEmpty() && acks.containsAll(removalRecipients)) {
            pendingRemovals.remove(entityId); removalAcks.remove(entityId);
        }
        return true;
    }
    public int pendingRemovalCount() { return pendingRemovals.size(); }
    private void noteRemoval(String id, boolean destroyed) {
        if (removedEntityIds.contains(id)) return;
        if (pendingRemovals.size() >= 4096) throw new IllegalStateException("unacknowledged removal cap exceeded");
        removedEntityIds.add(id);
        var removal=new CoopCombatAuthorityFrame.Removal(id,currentTick,destroyed);pendingRemovals.put(id,removal);critical(new Critical(null,removal));
    }

    private record ShipIdentity(String entityId,String remoteEntityId) {}
    // One synchronous observation/capture sample only; never retain ownership across callbacks.
    private Map<ShipAPI,ShipIdentity> sampledIdentities;
    private static final int MAX_SAMPLED_IDENTITIES=4096;

    /** Sample projectile births at combat-frame cadence, including shots that die between 100 ms snapshots. */
    public void observeProjectiles(CombatEngineAPI engine) {
        if(listenerEngine!=engine || battleId.isBlank())return;
        var previousIdentities=sampledIdentities;sampledIdentities=new IdentityHashMap<>();
        try {
        Set<DamagingProjectileAPI> unique=Collections.newSetFromMap(new IdentityHashMap<>());
        unique.addAll(safeProjectiles(engine));unique.addAll(safeMissiles(engine));
        int budget=MAX_CAPTURED_TRANSIENTS;
        int side=safePlayerShip(engine)==null?0:safeOwner(safePlayerShip(engine),0);
        for(var shot:unique) {
            if(shot==null || budget--<=0)continue;
            try {
                if(shot.isExpired())continue;
                if(shot instanceof MissileAPI m)missileEnds.track(m,lifecycleMillis);
                if(!observedShots.containsKey(shot) && observedShots.size()>=MAX_CAPTURED_TRANSIENTS)continue;
                var kind=shot instanceof MissileAPI?CoopSharedCombatFrame.EntityKind.MISSILE:CoopSharedCombatFrame.EntityKind.PROJECTILE;
                observedShots.put(shot,transientState(shot,transientEntityId(shot),kind,
                    safeString(shot::getProjectileSpecId,""),"",side,false));
                observedShotMillis.put(shot,lifecycleMillis);
            }catch(RuntimeException|LinkageError ignored){}
        }
        observedShots.keySet().removeIf(shot->lifecycleMillis-observedShotMillis.getOrDefault(shot,0L)>200);
        observedShotMillis.keySet().retainAll(observedShots.keySet());
        }finally{sampledIdentities=previousIdentities;}
    }

    private record ArmorSnapshot(int width,int height,int[] cells,String encoded){}
    // Capture-instance and battle owned. Values never escape; only immutable encoded strings do.
    private final LinkedHashMap<String,ArmorSnapshot> armorSnapshots=new LinkedHashMap<>(64,.75f,true);
    private long armorSnapshotHits,armorSnapshotMisses;
    String armorStatistics(){return "armorEncodingHits="+armorSnapshotHits+" armorEncodingMisses="+armorSnapshotMisses;}
    private final Map<String,CoopCombatNativeRuntime.State> nativeStates=new java.util.LinkedHashMap<>();
    Map<String,CoopCombatNativeRuntime.State> nativeStates(){return Map.copyOf(nativeStates);}

    public CoopCombatAuthorityFrame capture(CombatEngineAPI engine, String sessionId, String battleId,
                                            String authorityPlayerId, long authorityTick,
                                            Function<ShipAPI, String> remoteOwnerEntityId) {
        return capture(engine,sessionId,battleId,authorityPlayerId,authorityTick,remoteOwnerEntityId,Math.max(0,authorityTick)*100L);
    }
    /** Runtime clock is independent of frame rate; legacy fixtures retain their 100ms tick clock. */
    public CoopCombatAuthorityFrame capture(CombatEngineAPI engine,String sessionId,String battleId,
            String authorityPlayerId,long authorityTick,Function<ShipAPI,String> remoteOwnerEntityId,long sampledAtMillis){
        Objects.requireNonNull(engine,"engine");
        var previousIdentities=sampledIdentities;sampledIdentities=new IdentityHashMap<>();
        try {
            prepareScope(engine, sessionId, battleId, authorityPlayerId, authorityTick, sampledAtMillis,
                    remoteOwnerEntityId);
            return sampleFrame(engine, remoteOwnerEntityId);
        } finally {
            sampledIdentities = previousIdentities;
        }
    }

    private CoopCombatAuthorityFrame sampleFrame(CombatEngineAPI engine, Function<ShipAPI, String> owner) {
        ShipAPI player = safePlayerShip(engine);
        int side = player == null ? 0 : safeOwner(player, 0);
        var ships = readShipRoster(engine);
        var missiles = new ArrayList<>(safeMissiles(engine));
        var projectiles = new ArrayList<>(safeProjectiles(engine));
        missileEnds.observeNativeExplosions(projectiles, missiles, lifecycleMillis, this::noteMissileEnd);
        missileEnds.observe(missiles, lifecycleMillis, missile -> noteMissileEnd(missile, missile.didDamage()));
        updateShipLiveness(engine, ships, player, owner);
        nativeStates.clear();

        var frame = new SampledFrame(ships.size() + missiles.size() + projectiles.size());
        int shipLimit = missiles.isEmpty() && projectiles.isEmpty() ? CoopCombatAuthorityFrame.MAX_ENTITIES : 128;
        var weapons = new IdentityHashMap<ShipAPI, List<WeaponAPI>>();
        for (var ship : ships) if (ship != null) weapons.put(ship, safeWeapons(ship));
        var orderedShips = samplingOrder.ships(ships, player, shipLimit,
                ship -> {
                    var roster = weapons.get(ship);
                    return roster == null ? CoopCombatAuthorityFrame.MAX_WEAPONS + 1 : roster.size();
                });
        collectShips(frame, orderedShips, weapons, player, side, owner, shipLimit);
        collectProjectiles(frame, missiles, projectiles, side);
        for (var entry : frame.shipIds.entrySet()) {
            collectWeapons(frame.weapons, entry.getValue(), weapons.get(entry.getKey()), false);
        }
        transientIds.keySet().removeIf(entity -> !frame.seenTransients.contains(entity));
        long simulationMillis = Math.max(0L, Math.round(safeFloat(() -> engine.getTotalElapsedTime(false), 0f) * 1000f));
        var hits = visibleHits();
        coop.util.CoopPerformanceDiagnostics.capacity(7,
                Math.max(0, pendingRemovals.size() - CoopCombatAuthorityFrame.MAX_ENTITIES));
        return new CoopCombatAuthorityFrame(sessionId, battleId, authorityPlayerId, currentTick, simulationMillis,
                frame.entities, frame.weapons, hits, frame.ships,
                pendingRemovals.values().stream().limit(CoopCombatAuthorityFrame.MAX_ENTITIES).toList(),
                captureBeams(engine, frame.shipIds));
    }

    private static final class SampledFrame {
        final List<CoopCombatAuthorityFrame.EntityState> entities;
        final List<CoopCombatAuthorityFrame.ShipState> ships = new ArrayList<>();
        final List<CoopCombatAuthorityFrame.WeaponState> weapons = new ArrayList<>();
        final Map<ShipAPI, String> shipIds = new IdentityHashMap<>();
        final Set<String> entityIds = new HashSet<>();
        final Set<Object> entityObjects = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Object> seenTransients = Collections.newSetFromMap(new IdentityHashMap<>());

        SampledFrame(int rosterSize) {
            entities = new ArrayList<>(Math.min(CoopCombatAuthorityFrame.MAX_ENTITIES, rosterSize));
        }
    }

    private static List<ShipAPI> readShipRoster(CombatEngineAPI engine) {
        var nativeShips = engine.getShips();
        if (nativeShips == null) throw new IllegalStateException("authority ship roster unavailable");
        var ships = new ArrayList<>(nativeShips);
        // The native command shuttle is a control placeholder, not a replicated hull.
        ships.removeIf(ship -> ship != null && ship.isShuttlePod());
        ships.sort(java.util.Comparator.comparingInt(ship -> ship != null && ship.isFighter() ? 1 : 0));
        return ships;
    }

    // Native RC8 may retire the tactical object before the next network sample.
    // Classify the original fleet member, never the name or a full-retreat command.
    private final java.util.Set<String> withdrawnIds=new HashSet<>();
    private static java.util.Set<String> withdrawnMembers(CombatEngineAPI engine) {
        var keys=new HashSet<String>();
        for(int side=0;side<=1;side++){
            var manager=engine.getFleetManager(side);
            if(manager==null)continue;
            var escaped=manager.getRetreatedCopy();
            if(escaped==null || escaped.isEmpty())continue;
            var disabled=manager.getDisabledCopy();
            var destroyed=manager.getDestroyedCopy();
            if(disabled==null || destroyed==null)continue;
            for(var member:escaped)if(member!=null && !member.isFighterWing()
                    && member.getId()!=null && !member.getId().isBlank())keys.add(side+"/"+member.getId());
            for(var member:disabled)if(member!=null)keys.remove(side+"/"+member.getId());
            for(var member:destroyed)if(member!=null)keys.remove(side+"/"+member.getId());
        }
        return keys;
    }
    private static boolean withdrawn(ShipAPI ship,java.util.Set<String> keys) {
        if(keys.isEmpty() || ship==null || ship.isFighter() || ship.getParentStation()!=null
                || ship.getStationSlot()!=null || ship.getFleetMemberId()==null)return false;
        return keys.contains(ship.getOriginalOwner()+"/"+ship.getFleetMemberId());
    }
    private final java.util.Set<String> fieldedMembers=new HashSet<>();
    int deployedEscapes(CombatEngineAPI engine) {
        var escaped=withdrawnMembers(engine);
        return (int)fieldedMembers.stream().filter(escaped::contains).count();
    }
    private void retireWithdrawn(String id) {
        if(removedEntityIds.contains(id) && !withdrawnIds.contains(id))return;
        if(withdrawnIds.add(id))coop.util.CoopLog.info(CoopCombatAuthorityCapture.class,
                "Coop native retreat round="+battleId+" entity="+id+" tick="+currentTick);
        missingSinceMillis.remove(id);
        noteRemoval(id,false);
    }
    private void updateShipLiveness(CombatEngineAPI engine,List<ShipAPI> ships, ShipAPI playerShip,
                                    Function<ShipAPI, String> remoteOwnerEntityId) {
        var escaped=withdrawnMembers(engine);
        for(var s:ships)if(s!=null && s.getOriginalOwner()==0 && !s.isFighter() && !s.isDrone()
                && !s.isStationModule() && !s.isShuttlePod() && s.getFleetMemberId()!=null
                && !s.getFleetMemberId().isBlank() && engine.isEntityInPlay(s) && !withdrawn(s,escaped))
            fieldedMembers.add("0/"+s.getFleetMemberId());
        if(!escaped.isEmpty()||!withdrawnIds.isEmpty())ships.removeIf(ship->{
            if (ship==null)return false;
            String id=shipEntityId(ship,playerShip,remoteOwnerEntityId);
            if(withdrawn(ship,escaped))retireWithdrawn(id);
            return withdrawnIds.contains(id);
        });
        Map<String,Boolean> currentShips = new java.util.LinkedHashMap<>();
        for (ShipAPI ship : ships) {
            if (ship == null) continue;
            String id = shipEntityId(ship, playerShip, remoteOwnerEntityId);
            // An unreadable roster/ship is not proof of death: fail this capture and retain the journal.
            boolean alive = ship.isAlive() && !ship.isHulk();
            boolean phased=safeBoolean(ship::isPhased,false);Boolean priorPhase=phaseDiagnostics.put(id,phased);
            if((priorPhase!=null && priorPhase!=phased)||(priorPhase==null&&phased))coop.util.CoopLog.info(CoopCombatAuthorityCapture.class,"Coop phase transition entity="+id+" phased="+phased+" tick="+currentTick);
            if(missingSinceMillis.remove(id)!=null)coop.util.CoopLog.info(CoopCombatAuthorityCapture.class,"Coop live entity returned entity="+id+" tick="+currentTick);
            currentShips.put(id,alive);
            if (!alive) noteRemoval(id,true);
        }
        for (var previous : previousShips.entrySet()) if (!currentShips.containsKey(previous.getKey())) {
            ShipAPI old=previousShipObjects.get(previous.getKey());
            if(withdrawnIds.contains(previous.getKey()))continue;
            if(withdrawn(old,escaped)){retireWithdrawn(previous.getKey());continue;}
            // A phase/teleport plugin may temporarily remove a live ship from the engine list.
            // Omission is not a death certificate or a permanent retirement of its stable ID.
            if(old!=null && (!safeBoolean(old::isAlive,true) || safeBoolean(old::isHulk,false)))noteRemoval(previous.getKey(),true);
            else if(old!=null && safeBoolean(old::isRetreating,false))retireWithdrawn(previous.getKey());
            else {
                currentShips.put(previous.getKey(),true);
                Long absent=missingSinceMillis.putIfAbsent(previous.getKey(),lifecycleMillis);
                if(absent==null)coop.util.CoopLog.info(CoopCombatAuthorityCapture.class,"Coop live entity absent entity="+previous.getKey()+" tick="+currentTick+" samplingGraceMillis=2000");
                // Read the retained native object briefly; a temporary phase/teleport list omission
                // must not freeze its position, health, or phase state on the replica.
                if(old!=null && lifecycleMillis-missingSinceMillis.get(previous.getKey())<=2000)ships.add(old);
            }
        }
        armorSnapshots.keySet().retainAll(currentShips.keySet());
        previousShipObjects.keySet().retainAll(currentShips.keySet());
        for (ShipAPI ship : ships) if (ship != null) previousShipObjects.put(shipEntityId(ship,playerShip,remoteOwnerEntityId),ship);
        previousShips.clear(); previousShips.putAll(currentShips);
    }

    private void collectShips(SampledFrame frame, List<ShipAPI> ships, Map<ShipAPI, List<WeaponAPI>> rosters,
                              ShipAPI player, int side, Function<ShipAPI, String> owner, int limit) {
        int weaponBudget = 0;
        for (var ship : ships) {
            var roster = rosters.get(ship);
            int weaponCount = roster.size();
            if (frame.entities.size() >= limit || weaponBudget + weaponCount > CoopCombatAuthorityFrame.MAX_WEAPONS) {
                coop.util.CoopPerformanceDiagnostics.capacity(0, 1);
                coop.util.CoopPerformanceDiagnostics.capacity(3, weaponCount);
                continue;
            }
            weaponBudget += weaponCount;
            var identity = sampledIdentity(ship, player, owner);
            String id = identity.entityId();
            if (id == null || id.isBlank() || !frame.entityIds.add(id)) continue;
            frame.entityObjects.add(ship);
            frame.shipIds.put(ship, id);
            frame.ships.add(realShipState(ship, id, roster));
            frame.entities.add(shipState(ship, id, side, player, identity.remoteEntityId()));
        }
    }

    private void collectProjectiles(SampledFrame frame, List<MissileAPI> missiles,
                                    List<DamagingProjectileAPI> projectiles, int side) {
        int remaining = CoopCombatAuthorityFrame.MAX_ENTITIES - frame.entities.size();
        var selected = samplingOrder.projectiles(missiles, projectiles, remaining);
        frame.seenTransients.addAll(missiles);
        frame.seenTransients.addAll(projectiles);
        for (var shot : selected) {
            if (!frame.entityObjects.add(shot)) continue;
            String id = transientEntityId(shot);
            if (!frame.entityIds.add(id)) continue;
            var missile = shot instanceof MissileAPI;
            var spec = safeString(shot::getProjectileSpecId, "");
            if (missile && spec.isBlank()) spec = missileHullId((MissileAPI) shot);
            var kind = missile ? CoopSharedCombatFrame.EntityKind.MISSILE : CoopSharedCombatFrame.EntityKind.PROJECTILE;
            frame.entities.add(transientState(shot, id, kind, spec, "", side, missile));
        }
        repeatRecentProjectiles(frame);
    }

    private static String missileHullId(MissileAPI missile) {
        return safeString(() -> missile.getSpec() == null || missile.getSpec().getHullSpec() == null
                ? null : missile.getSpec().getHullSpec().getHullId(), "");
    }

    private void repeatRecentProjectiles(SampledFrame frame) {
        observedShots.keySet().removeIf(shot -> lifecycleMillis - observedShotMillis.getOrDefault(shot, 0L) > 200);
        observedShotMillis.keySet().retainAll(observedShots.keySet());
        for (var entry : observedShots.entrySet()) {
            var shot = entry.getKey();
            var state = entry.getValue();
            frame.seenTransients.add(shot);
            if (frame.entities.size() < CoopCombatAuthorityFrame.MAX_ENTITIES) {
                if (frame.entityIds.add(state.entityId())) frame.entities.add(state);
            } else if (!frame.entityIds.contains(state.entityId()) && frame.entityObjects.add(shot)) {
                coop.util.CoopPerformanceDiagnostics.capacity(shot instanceof MissileAPI ? 1 : 2, 1);
            }
        }
    }

    private static void collectWeapons(List<CoopCombatAuthorityFrame.WeaponState> rows, String shipId,
                                       List<WeaponAPI> roster, boolean recovering) {
        int ordinal = 0;
        for (var weapon : roster) {
            if (weapon == null) continue;
            if (rows.size() >= CoopCombatAuthorityFrame.MAX_WEAPONS) {
                coop.util.CoopPerformanceDiagnostics.capacity(3, 1);
                continue;
            }
            String slot = slotId(weapon);
            if (slot.isBlank()) slot = "slot-" + ordinal;
            String id = safeString(() -> weapon.getSpec() == null ? null : weapon.getSpec().getWeaponId(), "");
            if (id.isBlank()) id = safeString(weapon::getId, "unknown-weapon");
            if (!recovering && id.isBlank()) id = "unknown-weapon";
            long cooldown = Math.max(0L, Math.round(safeFloat(weapon::getCooldownRemaining, 0f) * 1000f));
            int ammo = safeBoolean(weapon::usesAmmo, false) ? Math.max(0, safeInt(weapon::getAmmo, 0)) : -1;
            rows.add(new CoopCombatAuthorityFrame.WeaponState(shipId, slot, id, cooldown, ammo,
                    safeBoolean(() -> CoopCombatWeaponBits.active(weapon), false),
                    safeBoolean(weapon::isDisabled, false), safeFloat(weapon::getCurrAngle, 0f)));
            ordinal++;
        }
    }

    private List<CoopCombatAuthorityFrame.HitEvent> visibleHits() {
        List<CoopCombatAuthorityFrame.HitEvent> hits = new ArrayList<>(recentHits);
        hits.removeIf(hit -> lifecycleMillis-hitMillis.getOrDefault(hit.eventId(),lifecycleMillis)>800);
        var retained=new HashSet<String>();for(var hit:recentHits)retained.add(hit.eventId());hitMillis.keySet().retainAll(retained);
        while (recentHits.size() > MAX_REMEMBERED_HITS) {coop.util.CoopPerformanceDiagnostics.capacity(5,1);hitMillis.remove(recentHits.removeFirst().eventId());}
        recentMissileEnds.removeIf(e->lifecycleMillis-missileEndMillis.getOrDefault(e.eventId(),0L)>800);
        missileEndMillis.keySet().retainAll(recentMissileEnds.stream().map(CoopCombatAuthorityFrame.HitEvent::eventId).collect(java.util.stream.Collectors.toSet()));
        hits.addAll(recentMissileEnds);
        return hits;
    }

    /** Atomic game-thread recovery capture, paged by the existing entity and weapon bounds. */
    List<CoopCombatEncodeWorker.Input> recoveryPages(CombatEngineAPI engine,String session,String battle,String authority,long cut,long now,Function<ShipAPI,String> mapper){
        if(engine==null||engine.getShips()==null)throw new IllegalStateException("recovery roster unavailable");
        prepareScope(engine,session,battle,authority,cut,now,mapper);
        var player=safePlayerShip(engine);int side=player==null?0:safeOwner(player,0);long sim=Math.max(0,Math.round(safeFloat(()->engine.getTotalElapsedTime(false),0)*1000f));
        var all=new ArrayList<ShipAPI>(engine.getShips());var included=Collections.newSetFromMap(new IdentityHashMap<ShipAPI,Boolean>());included.addAll(all);for(var old:previousShipObjects.values())if(old!=null&&!included.contains(old)&&old.isAlive()&&!old.isHulk()){all.add(old);included.add(old);}
        var escaped=withdrawnMembers(engine);
        all.removeIf(ship->ship!=null && (withdrawn(ship,escaped)
                || !withdrawnIds.isEmpty() && withdrawnIds.contains(shipEntityId(ship,player,mapper))));
        var pages=new ArrayList<CoopCombatEncodeWorker.Input>();var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();var details=new ArrayList<CoopCombatAuthorityFrame.ShipState>();var weapons=new ArrayList<CoopCombatAuthorityFrame.WeaponState>();var runtime=new LinkedHashMap<String,CoopCombatNativeRuntime.State>();
        var beamIds=new IdentityHashMap<ShipAPI,String>();for(var ship:all)if(ship!=null)beamIds.put(ship,shipEntityId(ship,player,mapper));
        var beamsByShip=new java.util.HashMap<String,List<CoopCombatAuthorityFrame.BeamState>>();if(engine.getBeams()!=null)for(var beam:engine.getBeams())if(beam!=null&&beam.getSource()!=null&&beamIds.containsKey(beam.getSource())&&beam.getFrom()!=null&&beam.getTo()!=null){var color=beam.getCoreColor();var state=new CoopCombatAuthorityFrame.BeamState(beam.getFrom().x,beam.getFrom().y,beam.getTo().x,beam.getTo().y,Math.max(0,Math.min(1000,beam.getWidth())),color==null?0xffffffff:color.getRGB(),Math.max(0,Math.min(1,beam.getBrightness())),beamIds.get(beam.getSource()),slotId(beam.getWeapon()));beamsByShip.computeIfAbsent(state.sourceEntityId(),k->new ArrayList<>()).add(state);}
        var recoveryBeams=new ArrayList<CoopCombatAuthorityFrame.BeamState>();
        var seen=new HashSet<String>();
        for(var ship:all){if(ship==null||ship.isShuttlePod())continue;String id=shipEntityId(ship,player,mapper);if(!seen.add(id))continue;var guns=safeWeapons(ship);if(guns.size()>CoopCombatAuthorityFrame.MAX_WEAPONS)throw new IllegalStateException("single hull exceeds recovery weapon page");var shipBeams=beamsByShip.getOrDefault(id,List.of());if(shipBeams.size()>256)throw new IllegalStateException("single hull exceeds recovery beam page");
            if(entities.size()>=CoopCombatAuthorityFrame.MAX_ENTITIES||weapons.size()+guns.size()>CoopCombatAuthorityFrame.MAX_WEAPONS||recoveryBeams.size()+shipBeams.size()>256){pages.add(recoveryPage(session,battle,authority,cut,sim,now,entities,weapons,details,runtime,recoveryBeams));recoveryBeams=new ArrayList<>();entities=new ArrayList<>();details=new ArrayList<>();weapons=new ArrayList<>();runtime=new LinkedHashMap<>();}
            recoveryBeams.addAll(shipBeams);entities.add(shipState(ship,id,side,player,sampledIdentity(ship,player,mapper).remoteEntityId()));details.add(realShipState(ship,id,guns));var nativeState=nativeStates.get(id);if(nativeState==null)throw new IllegalStateException("native recovery dependency unreadable: "+id);runtime.put(id,nativeState);
            collectWeapons(weapons, id, guns, true);
        }
        var transients=Collections.newSetFromMap(new IdentityHashMap<DamagingProjectileAPI,Boolean>());transients.addAll(safeMissiles(engine));transients.addAll(safeProjectiles(engine));
        if(all.size()+transients.size()>8192)throw new IllegalStateException("recovery entity bound exceeded");
        for(var shot:transients){if(shot==null||shot.isExpired())continue;if(entities.size()>=CoopCombatAuthorityFrame.MAX_ENTITIES){pages.add(recoveryPage(session,battle,authority,cut,sim,now,entities,weapons,details,runtime,recoveryBeams));recoveryBeams=new ArrayList<>();entities=new ArrayList<>();details=new ArrayList<>();weapons=new ArrayList<>();runtime=new LinkedHashMap<>();}var kind=shot instanceof MissileAPI?CoopSharedCombatFrame.EntityKind.MISSILE:CoopSharedCombatFrame.EntityKind.PROJECTILE;entities.add(transientState(shot,transientEntityId(shot),kind,safeString(shot::getProjectileSpecId,""),"",side,shot instanceof MissileAPI));}
        if(!entities.isEmpty()||pages.isEmpty())pages.add(recoveryPage(session,battle,authority,cut,sim,now,entities,weapons,details,runtime,recoveryBeams));return List.copyOf(pages);
    }
    private CoopCombatEncodeWorker.Input recoveryPage(String session,String battle,String authority,long tick,long sim,long now,List<CoopCombatAuthorityFrame.EntityState> entities,List<CoopCombatAuthorityFrame.WeaponState> weapons,List<CoopCombatAuthorityFrame.ShipState> details,Map<String,CoopCombatNativeRuntime.State> runtime,List<CoopCombatAuthorityFrame.BeamState> beams){
        return new CoopCombatEncodeWorker.Input(new CoopCombatAuthorityFrame(session,battle,authority,tick,sim,entities,weapons,List.of(),details,List.of(),beams,now),runtime,now);
    }

    private String sourceId(DamagingProjectileAPI projectile) {
        ShipAPI source=safeSource(projectile);
        return source==null?"":shipEntityId(source,safePlayerShip(listenerEngine),currentRemoteOwnerMapper);
    }
    private static String slotId(WeaponAPI weapon) {
        return weapon==null?"":safeString(()->weapon.getSlot()==null?"":weapon.getSlot().getId(),"");
    }
    static String nativeWeaponId(DamagingProjectileAPI shot){
        if(shot==null)return "";
        if(shot.getWeapon()!=null)return weaponId(shot.getWeapon());
        if(shot instanceof MissileAPI missile)return safeString(()->missile.getWeaponSpec()==null?"":missile.getWeaponSpec().getWeaponId(),"");
        return "";
    }
    private static String weaponId(WeaponAPI weapon) {
        return weapon==null?"":safeString(()->weapon.getSpec()==null?weapon.getId():weapon.getSpec().getWeaponId(),"");
    }
    private static List<CoopCombatAuthorityFrame.BeamState> captureBeams(CombatEngineAPI engine,Map<ShipAPI,String> shipIds) {
        List<CoopCombatAuthorityFrame.BeamState> result=new ArrayList<>();
        var beams=engine.getBeams();if(beams==null)return result;
        for(var beam:beams) {

            if(beam==null || beam.getFrom()==null || beam.getTo()==null)continue;
            if(result.size()>=256){coop.util.CoopPerformanceDiagnostics.capacity(4,1);continue;}
            var color=beam.getCoreColor();
            result.add(new CoopCombatAuthorityFrame.BeamState(beam.getFrom().x,beam.getFrom().y,
                beam.getTo().x,beam.getTo().y,Math.max(0f,Math.min(1000f,beam.getWidth())),
                color==null?0xffffffff:color.getRGB(),Math.max(0f,Math.min(1f,beam.getBrightness())),
                shipIds.getOrDefault(beam.getSource(),""),slotId(beam.getWeapon())));
        }
        return result;
    }

    private void prepareScope(CombatEngineAPI engine,String session,String battle,String authority,long tick,long now,Function<ShipAPI,String> mapper){
        String nextSession=requireText(session,"sessionId"),nextBattle=requireText(battle,"battleId"),nextAuthority=requireText(authority,"authorityPlayerId");
        boolean hasPreviousScope=!sessionId.isEmpty()||!battleId.isEmpty()||!authorityPlayerId.isEmpty();
        if(hasPreviousScope&&(!sessionId.equals(nextSession)||!battleId.equals(nextBattle)||!authorityPlayerId.equals(nextAuthority))){
            // The caller may configure this capture's recipients before its first frame.
            // Only a real scope change retires observations; first binding must retain
            // already observed short-lived shots and current recipient configuration.
            var recipients=removalRecipients;cleanup(listenerEngine);removalRecipients=recipients;
        }
        sessionId=nextSession;battleId=nextBattle;authorityPlayerId=nextAuthority;
        currentTick=Math.max(0,tick);lifecycleMillis=Math.max(0,now);currentRemoteOwnerMapper=mapper;
        ensureDamageListener(engine);
    }

    public void cleanup(CombatEngineAPI engine) {
        nativeStates.clear();armorSnapshots.clear();armorSnapshotHits=armorSnapshotMisses=0;samplingOrder.clear();critical.clear();criticalOverflow=false;
        phaseDiagnostics.clear();missingSinceMillis.clear();
        detachDamageListener();
        missileEnds.clear();recentMissileEnds.clear();missileEndMillis.clear();
        recentHits.clear();hitMillis.clear();lifecycleMillis=0; previousShips.clear(); previousShipObjects.clear(); withdrawnIds.clear(); fieldedMembers.clear(); removedEntityIds.clear(); pendingRemovals.clear(); removalAcks.clear();
        removalRecipients = java.util.Set.of();
        currentRemoteOwnerMapper = null;
        transientIds.clear(); observedShots.clear();observedShotMillis.clear();
        partIdentities.clear();
        transientSequence = 0L;samplingOrder.clear();
        damageSequence = 0L;
        currentTick = 0L;
        sessionId = battleId = authorityPlayerId = "";
    }

    private CoopCombatAuthorityFrame.ShipState realShipState(ShipAPI ship,String id,List<WeaponAPI> sampledWeapons) {
        try{nativeStates.put(id,CoopCombatNativeRuntime.capture(ship,target->shipEntityId(target,safePlayerShip(listenerEngine),currentRemoteOwnerMapper),sampledWeapons));}catch(RuntimeException|LinkageError ex){nativeStates.remove(id);}
        var variant = ship.getVariant();
        var armor = ship.getArmorGrid(); float[][] grid = armor == null ? null : armor.getGrid();
        int width = grid == null ? 0 : grid.length;
        int height = width == 0 ? 0 : grid[0].length;
        if (width > 64 || height > 64) throw new IllegalArgumentException("unsupported armor grid size");
        String encodedArmor=encodedArmor(id,grid,width,height);
        var tracker=ship.getFluxTracker();
        float flux = tracker==null ? 0f : Math.max(0f,tracker.getCurrFlux());
        return new CoopCombatAuthorityFrame.ShipState(id, variant == null ? "" : variant.getHullVariantId(),
                Math.max(0f,ship.getHitpoints()),flux,tracker==null ? 0f : Math.min(flux,Math.max(0f,tracker.getHardFlux())),
                ship.getCurrentCR(),width,height,encodedArmor,
                variant == null ? 0 : variant.getNumFluxVents(),variant == null ? 0 : variant.getNumFluxCapacitors(),
                variant == null ? "" : CoopCombatEngineReplica.pack(variant.getHullMods()),
                variant == null ? "" : CoopCombatEngineReplica.pack(variant.getWings()),ship.isPhased(),
                Math.max(0f,Math.min(1f,ship.getAlphaMult())),captureVisuals(ship));
    }

    private String encodedArmor(String id,float[][] grid,int width,int height){
        for(int x=0;x<width;x++)if(grid[x].length!=height)throw new IllegalArgumentException("ragged armor grid");
        var previous=armorSnapshots.get(id);
        if(previous!=null&&previous.width()==width&&previous.height()==height){
            boolean equal=true;
            for(int x=0;x<width&&equal;x++)for(int y=0;y<height;y++)
                if(previous.cells()[x*height+y]!=Float.floatToIntBits(Math.max(0f,grid[x][y]))){equal=false;break;}
            if(equal){armorSnapshotHits++;return previous.encoded();}
        }
        int[] cells=new int[width*height];byte[] bytes=new byte[cells.length*4];int offset=0;
        for(int x=0;x<width;x++)for(int y=0;y<height;y++){
            int bits=Float.floatToIntBits(Math.max(0f,grid[x][y]));cells[x*height+y]=bits;
            bytes[offset++]=(byte)(bits>>>24);bytes[offset++]=(byte)(bits>>>16);bytes[offset++]=(byte)(bits>>>8);bytes[offset++]=(byte)bits;
        }
        String encoded=java.util.Base64.getEncoder().encodeToString(bytes);
        armorSnapshots.put(id,new ArmorSnapshot(width,height,cells,encoded));
        while(armorSnapshots.size()>CoopCombatAuthorityFrame.MAX_ENTITIES)armorSnapshots.remove(armorSnapshots.keySet().iterator().next());
        armorSnapshotMisses++;return encoded;
    }

    private static CoopCombatAuthorityFrame.VisualState captureVisuals(ShipAPI ship) {
        var system=ship.getSystem();var phase=ship.getPhaseCloak();var engines=ship.getEngineController();var sprite=ship.getSpriteAPI();
        return new CoopCombatAuthorityFrame.VisualState(system==null?"":safeString(system::getId,""),
            system==null||system.getState()==null?"IDLE":system.getState().name(),
            system==null?0:unit(safeFloat(system::getEffectLevel,0)),phase==null?0:unit(safeFloat(phase::getEffectLevel,0)),
            unit(safeFloat(ship::getExtraAlphaMult,1)),unit(safeFloat(ship::getExtraAlphaMult2,1)),
            sprite==null||sprite.getColor()==null?-1:sprite.getColor().getRGB(),
            engines==null||engines.getFlameColorShifter()==null||engines.getFlameColorShifter().getCurr()==null?-1:engines.getFlameColorShifter().getCurr().getRGB(),
            engines==null||engines.getExtendLengthFraction()==null?0:visualFlame(engines.getExtendLengthFraction().getCurr()),
            engines==null||engines.getExtendWidthFraction()==null?0:visualFlame(engines.getExtendWidthFraction().getCurr()),
            engines==null||engines.getExtendGlowFraction()==null?0:visualFlame(engines.getExtendGlowFraction().getCurr()),ship.isHulk(),ship.getFluxTracker()!=null&&ship.getFluxTracker().isVenting());
    }
    private static float unit(float v){return Math.max(0,Math.min(1,v));}
    private static float visualFlame(float v){return Math.max(-10,Math.min(10,v));}

    private void ensureDamageListener(CombatEngineAPI engine) {
        impactContacts.clear();
        killAttribution.clearPending();
        if (listenerEngine == engine && damageListener != null && battleId.equals(listenerBattleId)) return;
        detachDamageListener();
        listenerEngine = engine;
        listenerBattleId = battleId;
        damageListener = new DamageObserver();
        try {
            CombatListenerManagerAPI manager = engine.getListenerManager();
            if (manager != null) manager.addListener(damageListener);
        } catch (RuntimeException | LinkageError ignored) {
            // State snapshots remain useful if a modded engine refuses listeners; hit feedback is optional.
            damageListener = null;
        }
    }

    private void detachDamageListener() {
        if (listenerEngine != null && damageListener != null) {
            try {
                CombatListenerManagerAPI manager = listenerEngine.getListenerManager();
                if (manager != null && manager.hasListener(damageListener)) manager.removeListener(damageListener);
            } catch (RuntimeException | LinkageError ignored) { }
        }
        listenerEngine = null;
        damageListener = null;
        impactContacts.clear();
        killAttribution.clearPending();
        listenerBattleId = "";
    }

    private void onDamageApplied(Object source, CombatEntityAPI target, ApplyDamageResultAPI result) {
        try {
            if (target == null || result == null || battleId.isBlank()) return;
            Contact contact=null;var stack=impactContacts.get(target);
            if(stack!=null){
                if(!stack.isEmpty())contact=stack.removeLast();
                if(stack.isEmpty())impactContacts.remove(target);
                if(contact!=null&&(contact.tick()!=currentTick||source!=contact.shot()&&source!=safeSource(contact.shot())))contact=null;
            }
            if(contact!=null)source=contact.shot();
            if(source instanceof MissileAPI m&&m.didDamage())noteMissileEnd(m,true);
            if(target instanceof MissileAPI m&&m.getHitpoints()<=0)noteMissileEnd(m,false);
            String targetId = entityIdForDamageTarget(target);
            if (targetId.isBlank()) return;
            ShipAPI sourceShip = null;
            String projectileId = "";
            if (source instanceof DamagingProjectileAPI projectile) {
                sourceShip = safeSource(projectile);
                projectileId = transientIds.computeIfAbsent(projectile, ignored ->
                        new CoopBattleEntityId(authorityPlayerId, "transient:" + (++transientSequence)).wireKey());
            } else if (source instanceof com.fs.starfarer.api.combat.BeamAPI beam) {
                sourceShip=beam.getSource();
            } else if (source instanceof WeaponAPI weapon) {
                sourceShip = safeWeaponShip(weapon);
            } else if (source instanceof ShipAPI ship) {
                sourceShip = ship;
            }
            String sourceId = sourceShip == null ? "" : shipEntityId(sourceShip,
                    safePlayerShip(listenerEngine), currentRemoteOwnerMapper);
            float damage = Math.max(0f, finiteOrZero(result.getDamageToHull())
                    + finiteOrZero(result.getTotalDamageToArmor()) + finiteOrZero(result.getDamageToShields()));
            float emp = Math.max(0f, finiteOrZero(result.getEmpDamage()));
            boolean shieldHit = contact!=null?contact.shield():finiteOrZero(result.getDamageToShields()) > 0f;
            boolean fatal = target.isExpired() || finiteOrZero(target.getHullLevel()) <= 0f;
            String eventId = authorityPlayerId + ':' + battleId + ':' + (++damageSequence);
            Vector2f hitPoint=contact!=null?contact.point():source instanceof DamagingProjectileAPI projectile?projectile.getLocation():
                source instanceof com.fs.starfarer.api.combat.BeamAPI beam?beam.getTo():null;
            boolean hasPoint=hitPoint!=null && Float.isFinite(hitPoint.x) && Float.isFinite(hitPoint.y);
            hitMillis.put(eventId,lifecycleMillis);
            recentHits.addLast(new CoopCombatAuthorityFrame.HitEvent(eventId, currentTick, sourceId,
                    targetId, projectileId, damage, emp, shieldHit, fatal,hasPoint,
                    hasPoint?hitPoint.x:0,hasPoint?hitPoint.y:0));
            critical(new Critical(recentHits.peekLast(),null));
            while (recentHits.size() > MAX_REMEMBERED_HITS) {coop.util.CoopPerformanceDiagnostics.capacity(5,1);hitMillis.remove(recentHits.removeFirst().eventId());}
        } catch (RuntimeException | LinkageError ignored) {
            // Damage observers must not mutate or crash the authoritative combat engine.
        }
    }

    private void noteMissileEnd(MissileAPI missile,boolean impact){
        if(battleId.isBlank()||missile.isFizzling()&&!impact)return;
        Vector2f at=missile.getLocation();if(at==null||!Float.isFinite(at.x)||!Float.isFinite(at.y))return;
        if(!missileEnds.first(missile,lifecycleMillis))return;
        String id=transientEntityId(missile);
        String event=(impact?CoopCombatMissileEndCapture.IMPACT:CoopCombatMissileEndCapture.DESTROYED)+authorityPlayerId+":"+battleId+":"+(++damageSequence);
        recentMissileEnds.addLast(new CoopCombatAuthorityFrame.HitEvent(event,currentTick,sourceId(missile),id,id,0,0,false,true,true,at.x,at.y));
        critical(new Critical(recentMissileEnds.peekLast(),null));missileEndMillis.put(event,lifecycleMillis);
        while(recentMissileEnds.size()>128){coop.util.CoopPerformanceDiagnostics.capacity(6,1);missileEndMillis.remove(recentMissileEnds.removeFirst().eventId());}
    }

    private String entityIdForDamageTarget(CombatEntityAPI target) {
        if (target instanceof ShipAPI ship) return shipEntityId(ship,
                safePlayerShip(listenerEngine), currentRemoteOwnerMapper);
        return transientEntityId(target);
    }

    ShipAPI knownShip(String id){return previousShipObjects.get(id);}

    private static boolean individualPart(ShipAPI ship) {
        return safeBoolean(ship::isFighter,false) || safeBoolean(ship::isDrone,false)
                || safeBoolean(ship::isStationModule,false);
    }

    private String shipEntityId(ShipAPI ship,ShipAPI playerShip,Function<ShipAPI,String> remoteOwnerEntityId){
        return sampledIdentity(ship,playerShip,remoteOwnerEntityId).entityId();
    }
    private ShipIdentity sampledIdentity(ShipAPI ship,ShipAPI playerShip,Function<ShipAPI,String> remoteOwnerEntityId){
        if(sampledIdentities==null)return resolveIdentity(ship,playerShip,remoteOwnerEntityId);
        var known=sampledIdentities.get(ship);if(known!=null)return known;
        var identity=resolveIdentity(ship,playerShip,remoteOwnerEntityId);
        if(sampledIdentities.size()<MAX_SAMPLED_IDENTITIES)sampledIdentities.put(ship,identity);
        return identity;
    }
    private ShipIdentity resolveIdentity(ShipAPI ship, ShipAPI playerShip, Function<ShipAPI, String> remoteOwnerEntityId) {
        // A detached module can stop reporting isStationModule while it is still the
        // same body. Preserve its established part identity before fleet ownership.
        String pinnedPart=partIdentities.known(ship);
        if(pinnedPart!=null)return new ShipIdentity(pinnedPart,null);
        // Wing members and station modules may share their parent's fleet-member ID.
        // Keep their per-engine identity separate instead of merging multiple bodies into one ship.
        if (individualPart(ship)) {
            String id=safeString(ship::getId, "");
            return new ShipIdentity(partIdentities.identity(ship,authorityPlayerId,id),null);
        }
        String remote = remoteOwnerEntityId == null ? null : safeApply(remoteOwnerEntityId, ship);
        if (remote != null && !remote.isBlank()) {
            try {
                CoopBattleEntityId.fromWireKey(remote);
                return new ShipIdentity(remote,remote);
            } catch (IllegalArgumentException ignored) { }
        }
        String memberId = safeString(ship::getFleetMemberId, "");
        String localId = memberId.isBlank() ? "engine-ship:" + safeString(ship::getId, "unknown") : "fleet-member:" + memberId;
        if (ship == playerShip) localId = memberId.isBlank() ? "player-ship:" + safeString(ship::getId, "unknown") : "fleet-member:" + memberId;
        return new ShipIdentity(new CoopBattleEntityId(authorityPlayerId, localId).wireKey(),remote);
    }

    private CoopCombatAuthorityFrame.EntityState shipState(ShipAPI ship, String entityId, int playerSide,
                                                            ShipAPI playerShip, String resolvedRemoteEntityId) {
        Vector2f location = safeVector(ship::getLocation);
        Vector2f velocity = safeVector(ship::getVelocity);
        String owner = "";
        if (!individualPart(ship) && resolvedRemoteEntityId != null && !resolvedRemoteEntityId.isBlank()) {
            try { owner = CoopBattleEntityId.fromWireKey(resolvedRemoteEntityId).playerId(); }
            catch (IllegalArgumentException ignored) { }
        }
        if (ship == playerShip) owner = authorityPlayerId;
        String specId = safeString(() -> ship.getHullSpec() == null ? null : ship.getHullSpec().getHullId(), "unknown-hull");
        String name = safeString(ship::getName, specId);
        float hull = safeFloat(ship::getHullLevel, 0f);
        float flux = safeFloat(ship::getFluxLevel, 0f);
        ShieldAPI shield = safeShield(ship);
        String shieldApiType = shield == null ? "NONE" : safeString(
                () -> shield.getType() == null ? "UNKNOWN" : shield.getType().name(), "UNKNOWN");
        CoopShieldType shieldType = CoopShieldType.fromApiName(shieldApiType);
        boolean shieldPresent = shield != null && shieldType != CoopShieldType.NONE;
        boolean shieldActive = shieldPresent && safeBoolean(shield::isOn, false);
        float shieldFacing = shield == null ? safeFloat(ship::getFacing, 0f)
                : safeFloat(shield::getFacing, safeFloat(ship::getFacing, 0f));
        float shieldRadius = shieldPresent ? Math.min(2_000f, Math.max(0f, safeFloat(shield::getRadius, 0f))) : 0f;
        float shieldArc = 0f;
        if (shieldPresent) {
            shieldArc = Math.max(0f, safeFloat(shield::getActiveArc, 0f));
            if (shieldArc <= 0f) shieldArc = Math.max(0f, safeFloat(shield::getArc, 0f));
            shieldArc = Math.min(360f, shieldArc);
        }
        if (!shieldPresent) shieldType = CoopShieldType.NONE;
        CoopSharedCombatFrame.EntityKind kind = safeBoolean(ship::isFighter, false)
                ? CoopSharedCombatFrame.EntityKind.FIGHTER
                : (safeBoolean(ship::isDrone, false) ? CoopSharedCombatFrame.EntityKind.DRONE : CoopSharedCombatFrame.EntityKind.SHIP);
        int side = safeOwner(ship, playerSide);
        return new CoopCombatAuthorityFrame.EntityState(entityId, owner, kind,
                side == playerSide ? CoopSharedCombatFrame.Side.FRIENDLY : (side < 0
                        ? CoopSharedCombatFrame.Side.NEUTRAL : CoopSharedCombatFrame.Side.HOSTILE),
                specId, name, location.x, location.y, velocity.x, velocity.y,
                safeFloat(ship::getFacing, 0f), safeFloat(ship::getAngularVelocity, 0f),
                hull, flux, shieldPresent, shieldActive, shieldType, shieldFacing, shieldRadius, shieldArc,
                safeBoolean(ship::isAlive, false) && !safeBoolean(ship::isHulk, false));
    }

    private String transientEntityId(Object entity) {
        return transientIds.computeIfAbsent(entity, ignored ->
                new CoopBattleEntityId(authorityPlayerId, "transient:" + (++transientSequence)).wireKey());
    }

    private CoopCombatAuthorityFrame.EntityState transientState(DamagingProjectileAPI entity, String entityId,
            CoopSharedCombatFrame.EntityKind kind, String specId, String displayName, int playerSide,
            boolean includePropulsion) {
        Vector2f location = safeVector(entity::getLocation);
        Vector2f velocity = safeVector(entity::getVelocity);
        int side = safeOwner(entity, playerSide);
        // Read the same native fields in the same order as the old constructor chain. In
        // particular, later native getters may mutate a previously returned live vector.
        float x=location.x, y=location.y, vx=velocity.x, vy=velocity.y;
        float facing=safeFloat(entity::getFacing,0f);
        float angular=safeFloat(entity::getAngularVelocity,0f);
        float hull=safeFloat(entity::getHullLevel,0f);
        boolean alive=!safeBoolean(entity::isExpired,true);
        var relation=side==playerSide?CoopSharedCombatFrame.Side.FRIENDLY:(side<0
                ?CoopSharedCombatFrame.Side.NEUTRAL:CoopSharedCombatFrame.Side.HOSTILE);
        // All scalar helpers above are finite, and IDs/kinds come from this capture.
        // A mod can nevertheless mutate an earlier vector during another getter. Keep
        // the original validation failure before calling any source/weapon/engine getter.
        if(!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(vx)||!Float.isFinite(vy)) {
            new CoopCombatAuthorityFrame.EntityState(entityId,"",kind,relation,specId,displayName,
                    x,y,vx,vy,facing,angular,hull,0f,0f,alive);
        }
        String source=sourceId(entity), slot=slotId(entity.getWeapon()), weapon=nativeWeaponId(entity);
        var propulsion=includePropulsion?CoopCombatMissileVisuals.capture((MissileAPI)entity):null;
        // Construct the final immutable value once, rather than allocate a base value
        // and copy every field again for origin and (for missiles) propulsion.
        return new CoopCombatAuthorityFrame.EntityState(entityId,"",kind,relation,specId,displayName,
                x,y,vx,vy,facing,angular,hull,0f,false,false,CoopShieldType.NONE,
                facing,0f,0f,alive,source,slot,weapon,propulsion);
    }

    private static ShipAPI safePlayerShip(CombatEngineAPI engine) {
        try { return engine == null ? null : engine.getPlayerShip(); } catch (RuntimeException | LinkageError ex) { return null; }
    }
    private static List<ShipAPI> safeShips(CombatEngineAPI engine) {
        try { List<ShipAPI> value = engine.getShips(); return value == null ? List.of() : value; } catch (RuntimeException | LinkageError ex) { return List.of(); }
    }
    private static List<MissileAPI> safeMissiles(CombatEngineAPI engine) {
        try { List<MissileAPI> value = engine.getMissiles(); return value == null ? List.of() : value; } catch (RuntimeException | LinkageError ex) { return List.of(); }
    }
    private static List<DamagingProjectileAPI> safeProjectiles(CombatEngineAPI engine) {
        try { List<DamagingProjectileAPI> value = engine.getProjectiles(); return value == null ? List.of() : value; } catch (RuntimeException | LinkageError ex) { return List.of(); }
    }
    private static List<WeaponAPI> safeWeapons(ShipAPI ship) {
        try { List<WeaponAPI> value = ship.getAllWeapons(); return value == null ? List.of() : value; } catch (RuntimeException | LinkageError ex) { return List.of(); }
    }
    private static ShieldAPI safeShield(ShipAPI ship) {
        try { return ship.getShield(); } catch (RuntimeException | LinkageError ex) { return null; }
    }
    private static ShipAPI safeSource(DamagingProjectileAPI projectile) {
        try { return projectile.getSource(); } catch (RuntimeException | LinkageError ex) { return null; }
    }
    private static ShipAPI safeWeaponShip(WeaponAPI weapon) {
        try { return weapon.getShip(); } catch (RuntimeException | LinkageError ex) { return null; }
    }
    private static int safeOwner(CombatEntityAPI entity, int fallback) {
        try { return entity.getOwner(); } catch (RuntimeException | LinkageError ex) { return fallback; }
    }
    private static Vector2f safeVector(java.util.function.Supplier<Vector2f> supplier) {
        try {
            Vector2f value = supplier.get();
            if (value != null && Float.isFinite(value.x) && Float.isFinite(value.y)) return value;
        } catch (RuntimeException | LinkageError ignored) { }
        return new Vector2f(0f, 0f);
    }
    private static float safeFloat(java.util.function.Supplier<Float> supplier, float fallback) {
        try { Float value = supplier.get(); return value != null && Float.isFinite(value) ? value : fallback; }
        catch (RuntimeException | LinkageError ex) { return fallback; }
    }
    private static float finiteOrZero(float value) { return Float.isFinite(value) ? value : 0f; }
    private static int safeInt(java.util.function.Supplier<Integer> supplier, int fallback) {
        try { Integer value = supplier.get(); return value == null ? fallback : value; } catch (RuntimeException | LinkageError ex) { return fallback; }
    }
    private static boolean safeBoolean(java.util.function.Supplier<Boolean> supplier, boolean fallback) {
        try { Boolean value = supplier.get(); return value == null ? fallback : value; } catch (RuntimeException | LinkageError ex) { return fallback; }
    }
    private static String safeString(java.util.function.Supplier<String> supplier, String fallback) {
        try { String value = supplier.get(); return value == null || value.isBlank() ? fallback : value; } catch (RuntimeException | LinkageError ex) { return fallback; }
    }
    private static String safeApply(Function<ShipAPI, String> mapper, ShipAPI ship) {
        try { return mapper.apply(ship); } catch (RuntimeException | LinkageError ex) { return null; }
    }
    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return text;
    }
}
