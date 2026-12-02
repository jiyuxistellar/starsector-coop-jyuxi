package coop.combat;

import com.fs.starfarer.api.combat.*;
import java.awt.Color;
import java.util.*;
import java.util.function.Function;
import org.lwjgl.util.vector.Vector2f;

/** Guest visual engine objects only. Authoritative frames remain the sole source of damage. */
public final class CoopCombatNativePresentation {
    private record SavedDamage(float damage,float multiplier,float flux) { }
    private final CombatEngineAPI engine;
    private final CoopCombatSyncDetail syncDetail;
    private final CoopCombatMoteRegistry motes;
    private final Map<String,CoopCombatTransientMotion> transientMotion=new HashMap<>();
    private final Map<String,CoopCombatMissileMotion> missileMotion=new HashMap<>();
    private final Set<String> launchedBallistics=new HashSet<>();
    private final Map<String,Long> transientSeenAt=new HashMap<>();
    private long omissionKeeps,expiredVisualSuppressions;
    private final CoopCombatReplicaAudio audio=new CoopCombatReplicaAudio();
    private final Function<String,ShipAPI> ships;
    private final Map<String,DamagingProjectileAPI> projectiles=new LinkedHashMap<>();
    private final Map<String,Long> retries=new HashMap<>();
    private final Set<String> muzzleShown=new LinkedHashSet<>();
    private final Set<String> seenHits=new LinkedHashSet<>();
    private record PendingHit(CoopCombatAuthorityFrame.HitEvent event,long received){}
    private static final class ImpactStyle {
        final CoopCombatImpactVisuals.Style style;long received;
        ImpactStyle(CoopCombatImpactVisuals.Style style,long received){this.style=style;this.received=received;}
    }
    private final Map<String,PendingHit> pendingHits=new LinkedHashMap<>();
    private final Map<String,Long> recentHitParticles=new LinkedHashMap<>();
    private int duplicateHitInterval;private long reducedHitParticles;
    void duplicateHitInterval(int millis){duplicateHitInterval=Math.max(0,Math.min(100,millis));}
    private boolean hitParticles(String target,long now){
        if(duplicateHitInterval==0)return true;
        var previous=recentHitParticles.get(target);
        if(previous!=null&&now>=previous&&now-previous<duplicateHitInterval){reducedHitParticles++;return false;}
        if(recentHitParticles.size()>=512&&!recentHitParticles.containsKey(target))recentHitParticles.remove(recentHitParticles.keySet().iterator().next());
        recentHitParticles.put(target,now);return true;
    }
    private final Map<String,ImpactStyle> impactStyles=new LinkedHashMap<>();
    private record HitTarget(ShipAPI ship,long seen){}
    private final Map<String,HitTarget> hitTargets=new LinkedHashMap<>();
    private long expiredHits,empFeedback;
    private void finishHit(String id){
        pendingHits.remove(id);seenHits.add(id);
        while(seenHits.size()>4096)seenHits.remove(seenHits.iterator().next());
    }
    private final Set<String> endedVisuals=new LinkedHashSet<>();
    private void endedVisual(String id){endedVisuals.add(id);while(endedVisuals.size()>8192)endedVisuals.remove(endedVisuals.iterator().next());}
    private final Set<String> pendingTerminalRemovals=new LinkedHashSet<>();
    private void endTransient(String id){
        endedVisual(id);
        if(projectiles.containsKey(id))pendingTerminalRemovals.add(id);
        transientSeenAt.remove(id);retries.remove(id);missileTicks.remove(id);
        missileMotion.remove(id);transientMotion.remove(id);launchedBallistics.remove(id);
    }
    /** Authenticated terminal state must not wait for the delayed pose or an unpaused renderer. */
    void reliableRemovals(List<CoopCombatAuthorityFrame.Removal> removals){
        for(var removal:removals)endTransient(removal.entityId());
        retireTerminalVisuals();
    }
    private void retireTerminalVisuals(){
        for(var id:new ArrayList<>(pendingTerminalRemovals))try{
            var object=projectiles.get(id);
            if(object!=null){
                if(engine.isEntityInPlay(object))engine.removeEntity(object);
                motes.remove(object);if(nativeWeapons!=null)nativeWeapons.removeFallback(object);
                projectiles.remove(id);
            }
            pendingTerminalRemovals.remove(id);
        }catch(RuntimeException|LinkageError ex){failures++;}
    }
    private final Map<DamageAPI,SavedDamage> damage=new IdentityHashMap<>();
    private CoopCombatNativeWeapons nativeWeapons;
    private java.util.function.Predicate<ShipAPI> nativeStepDriving=s->false;
    private record WeaponKey(String ship,String slot){}
    private record WeaponSample(CoopCombatAuthorityFrame.WeaponState state,long tick,long at){}
    /** Reused on render callbacks; native substeps only read this prepared state. */
    private static final class DrivenWeapon {
        final WeaponAPI weapon;CoopCombatAuthorityFrame.WeaponState state;long at,epoch;boolean beam;
        DrivenWeapon(WeaponAPI weapon){this.weapon=weapon;}
    }
    private final Map<WeaponKey,WeaponSample> weaponSamples=new LinkedHashMap<>();
    private final IdentityHashMap<ShipAPI,List<DrivenWeapon>> stepWeapons=new IdentityHashMap<>();
    private final IdentityHashMap<WeaponAPI,DrivenWeapon> drivenWeapons=new IdentityHashMap<>();
    private long preparationEpoch;
    private final IdentityHashMap<ShipAPI,List<WeaponAPI>> allStepWeapons=new IdentityHashMap<>();
    void prepareNativeShip(ShipAPI ship,List<WeaponAPI> weapons){
        var previous=allStepWeapons.put(ship,weapons);
        if(previous==null||sameWeapons(previous,weapons))return;
        for(var old:previous){boolean retained=false;for(var current:weapons)if(current==old){retained=true;break;}
            if(!retained){old.setForceNoFireOneFrame(true);old.setForceFireOneFrame(false);drivenWeapons.remove(old);}}
    }
    private static boolean sameWeapons(List<WeaponAPI> a,List<WeaponAPI> b){if(a==b)return true;if(a.size()!=b.size())return false;for(int n=0;n<a.size();n++)if(a.get(n)!=b.get(n))return false;return true;}
    private void prepareWeapon(ShipAPI ship,WeaponAPI weapon,WeaponSample sampled,boolean beam){
        var entry=drivenWeapons.computeIfAbsent(weapon,DrivenWeapon::new);
        entry.state=sampled.state();entry.at=sampled.at();entry.beam=beam;entry.epoch=preparationEpoch;
        stepWeapons.computeIfAbsent(ship,s->new ArrayList<>()).add(entry);
    }
    private long weaponLeaseExpirations,weaponSampleCapacity;
    void nativeStepDriving(java.util.function.Predicate<ShipAPI> enabled){nativeStepDriving=Objects.requireNonNull(enabled);}
    void forgetShip(ShipAPI ship){motes.forgetShip(ship);stopNativeStep(ship);var roster=allStepWeapons.remove(ship);if(roster!=null)for(var weapon:roster)drivenWeapons.remove(weapon);stepWeapons.remove(ship);weaponSamples.entrySet().removeIf(e->ships.apply(e.getKey().ship())==ship);}
    void stopNativeStep(ShipAPI ship){var list=allStepWeapons.get(ship);if(list!=null)for(var weapon:list)if(weapon!=null){weapon.setForceNoFireOneFrame(true);weapon.setForceFireOneFrame(false);}}
    private void stopAllNativeSteps(){for(var ship:allStepWeapons.keySet())stopNativeStep(ship);}
    void driveNativeStep(ShipAPI ship,long now){
        if(engine.isPaused()||nativeWeapons!=null&&(!nativeEnabled(ship)||nativeWeapons.local(ship)))return;
        var prepared=stepWeapons.get(ship);if(prepared==null)return;
        for(var entry:prepared){
            boolean fresh=now>=entry.at&&now-entry.at<=500;
            if(nativeWeapons!=null)nativeWeapons.drive(ship,entry.weapon,entry.state,fresh,entry.beam,now);
            else{boolean active=fresh&&!entry.state.disabled()&&!entry.weapon.isDisabled()&&(entry.state.firing()||entry.beam);
                entry.weapon.setForceNoFireOneFrame(!active);entry.weapon.setForceFireOneFrame(active);}
        }
    }
    private boolean rememberWeapons(CoopCombatAuthorityFrame next,long received,long maintenanceNow,boolean maintaining){
        boolean capacity=false;
        for(var removed:next.removals())weaponSamples.entrySet().removeIf(e->e.getKey().ship().equals(removed.entityId()));
        for(var state:next.weapons()){
            var sample=motionSampler==null?null:motionSampler.apply(state.shipEntityId());
            long tick=sample==null?next.authorityTick():sample.tick();
            long at=sample==null?received:sample.receivedAt();
            if(maintaining&&expiredWeapon(at,maintenanceNow))continue;
            var key=new WeaponKey(state.shipEntityId(),state.slotId());var old=weaponSamples.get(key);
            if(old!=null&&tick<=old.tick())continue;
            if(weaponSamples.size()>=8192&&old==null){weaponSampleCapacity++;capacity=true;continue;}
            weaponSamples.put(key,new WeaponSample(state,tick,at));
        }
        return capacity;
    }
    private static boolean expiredWeapon(long at,long now){return at>=0&&(now<at||now-at>500);}
    private void maintainWeapons(long now){
        var iterator=weaponSamples.entrySet().iterator();
        while(iterator.hasNext()){
            var entry=iterator.next();if(!expiredWeapon(entry.getValue().at(),now))continue;
            var source=ships.apply(entry.getKey().ship());
            if(source!=null&&(nativeWeapons==null||!nativeWeapons.local(source)))try{
                var weapon=snapshotWeaponSlots(source).get(entry.getKey().slot());
                if(weapon!=null){weapon.setForceNoFireOneFrame(true);weapon.setForceFireOneFrame(false);}
            }catch(RuntimeException|LinkageError ex){failures++;}
            iterator.remove();weaponLeaseExpirations++;
        }
        // Admission uses the same render wall clock as expiry. A later batch's own
        // arrival may exceed the publication's first-batch timestamp; that is not
        // a clock rollback. Retry the latest page after expired entries free space,
        // excluding stale entries before the capacity check so they cannot starve it.
        if(weaponPageNeedsRetry&&weaponSamples.size()<8192&&weaponFrame!=null)
            weaponPageNeedsRetry=rememberWeapons(weaponFrame,weaponReceivedAt,now,true);
    }
    void nativeWeapons(java.util.function.Predicate<ShipAPI> enabled,java.util.function.Predicate<ShipAPI> local,java.util.function.LongSupplier mask){
        nativeWeapons=new CoopCombatNativeWeapons(engine,enabled,local,mask);
    }
    boolean nativeEnabled(ShipAPI ship){return nativeWeapons!=null&&nativeWeapons.enabled(ship);}
    void guardSource(ShipAPI ship){if(nativeWeapons!=null)nativeWeapons.guard(ship);}
    boolean syncWeapon(ShipAPI ship,WeaponAPI weapon,CoopCombatAuthorityFrame.WeaponState state,long tick){
        if(!nativeEnabled(ship))return false;nativeWeapons.sync(ship,weapon,state,tick);return true;
    }
    private final CoopCombatMissileExplosions missileExplosions=new CoopCombatMissileExplosions();
    private CoopCombatAuthorityFrame frame;
    private long receivedAt;
    private final CoopCombatWeaponSlots cachedWeaponSlots=new CoopCombatWeaponSlots();
    private final Function<ShipAPI,Map<String,WeaponAPI>> slotSampler=this::snapshotWeaponSlots;
    private Function<ShipAPI,List<WeaponAPI>> weaponRoster=ShipAPI::getAllWeapons;
    private boolean frameWeaponRoster;
    /** The legacy/default sampler may change topology during a spawn callback. */
    void setWeaponRosterSampler(Function<ShipAPI,List<WeaponAPI>> sampler){weaponRoster=Objects.requireNonNull(sampler);frameWeaponRoster=false;}
    /** Only an owner of a stable synchronous callback roster may select this path. */
    void setFrameWeaponRosterSampler(Function<ShipAPI,List<WeaponAPI>> sampler){weaponRoster=Objects.requireNonNull(sampler);frameWeaponRoster=true;}
    private Map<String,WeaponAPI> snapshotWeaponSlots(ShipAPI source){
        // The index replaces its slot map on topology changes; it never mutates a map
        // already returned here. Reusing that private map freezes this callback's lookup
        // without copying every native roster or rejecting its optional null entries.
        return cachedWeaponSlots.slots(source,weaponRoster.apply(source));
    }
    private CoopCombatAuthorityFrame weaponFrame;
    private long weaponReceivedAt;
    private boolean weaponPageNeedsRetry;
    private Map<String,Map<String,List<CoopCombatAuthorityFrame.BeamState>>> beamIndex=Map.of();
    /** Native firing follows latest state, independently of the delayed projectile display clock. */
    void offerWeapons(CoopCombatAuthorityFrame next,long now){
        if(weaponFrame!=null&&!next.isNewerThan(weaponFrame))return;
        weaponFrame=next;weaponReceivedAt=now;weaponPageNeedsRetry=rememberWeapons(next,now,0,false);
        // Preserve the native explosion style before retiring the body. Visual explosion
        // playback still uses the existing pause/age/budget rules below.
        missileExplosions.remember(next,projectiles,now);
        for(var hit:next.hitEvents())if(CoopCombatMissileEndCapture.terminal(hit))endTransient(hit.projectileEntityId());
        reliableRemovals(next.removals());
        // A removed hull may still be the target of a delayed last-hit visual. Never restore it to simulation.
        hitTargets.entrySet().removeIf(e->now<e.getValue().seen()||now-e.getValue().seen()>1500);
        for(var e:next.entities())if(CoopCombatEntityReconciler.isShip(e.kind())){var ship=ships.apply(e.entityId());if(ship!=null)hitTargets.put(e.entityId(),new HitTarget(ship,now));}
        while(hitTargets.size()>512)hitTargets.remove(hitTargets.keySet().iterator().next());
        // Receive transient events immediately. The delayed motion frame may skip an entire
        // hit-bearing publication during a catch-up or burst of incoming snapshots.
        for(var hit:next.hitEvents())if(!seenHits.contains(hit.eventId())&&!pendingHits.containsKey(hit.eventId()))
            pendingHits.put(hit.eventId(),new PendingHit(hit,now));
        while(pendingHits.size()>256){finishHit(pendingHits.keySet().iterator().next());expiredHits++;}
        var index=new HashMap<String,Map<String,List<CoopCombatAuthorityFrame.BeamState>>>();
        for(var beam:next.beams())index.computeIfAbsent(beam.sourceEntityId(),k->new HashMap<>())
                .computeIfAbsent(beam.slotId(),k->new ArrayList<>()).add(beam);
        beamIndex=index;
    }
    private java.util.function.ToLongFunction<String> revisionSampler;
    private Function<String,CoopCombatSnapshotBuffer.MotionSample> motionSampler;
    void setMotionSampler(Function<String,CoopCombatSnapshotBuffer.MotionSample> sampler){motionSampler=sampler;}
    void setRevisionSampler(java.util.function.ToLongFunction<String> sampler){revisionSampler=sampler;}
    private long revision(String id){long tick=revisionSampler==null?-1:revisionSampler.applyAsLong(id);return tick<0?frame.authorityTick():tick;}
    private long spawned,failures,hits,missileVisualSamples,missileThrustSamples,worldBallisticSpawns,missileAuthorityHandoffs,missileDirectionRebuilds;
    private final Map<String,Long> missileTicks=new HashMap<>();
    private java.util.function.BiFunction<CoopCombatAuthorityFrame.EntityState,Long,CoopCombatVisualMotion.Pose> poseSampler;
    void setPoseSampler(java.util.function.BiFunction<CoopCombatAuthorityFrame.EntityState,Long,CoopCombatVisualMotion.Pose> sampler){poseSampler=sampler;}
    private java.util.function.BiFunction<CoopCombatAuthorityFrame.WeaponState,Long,Float> weaponAngleSampler;
    void setWeaponAngleSampler(java.util.function.BiFunction<CoopCombatAuthorityFrame.WeaponState,Long,Float> sampler){weaponAngleSampler=sampler;}
    public CoopCombatNativePresentation(CombatEngineAPI engine,Function<String,ShipAPI> ships) {
        this(engine,ships,CoopCombatSyncDetail.PRECISE);
    }
    CoopCombatNativePresentation(CombatEngineAPI engine,Function<String,ShipAPI> ships,CoopCombatSyncDetail detail){
        this.engine=Objects.requireNonNull(engine);this.ships=Objects.requireNonNull(ships);this.syncDetail=Objects.requireNonNull(detail);motes=new CoopCombatMoteRegistry(engine);
    }
    void baseline(){recentHitParticles.clear();stopAllNativeSteps();weaponSamples.clear();stepWeapons.clear();drivenWeapons.clear();allStepWeapons.clear();frame=weaponFrame=null;weaponPageNeedsRetry=false;beamIndex=Map.of();missileTicks.clear();transientMotion.clear();missileMotion.clear();if(nativeWeapons!=null)nativeWeapons.baseline();}
    public void offer(CoopCombatAuthorityFrame next,long now) {
        if(frame!=null && !next.isNewerThan(frame))return;
        frame=next;receivedAt=now;offerWeapons(next,now);
    }
    public void advance(long now) {
        motes.maintain();maintainWeapons(now);
        retireTerminalVisuals();
        if(frame==null)return;
        // Particles/beam hit glows cannot age while a native deployment or command UI is paused.
        // Keep latest state, but do not pile up new transient effects on that frozen engine.
        if(engine.isPaused()) {
            for(String id:new ArrayList<>(pendingHits.keySet()))finishHit(id);
            return;
        }
        var weaponLookup=new IdentityHashMap<ShipAPI,Map<String,WeaponAPI>>();
        if(nativeWeapons!=null)try{nativeWeapons.observe(now);}catch(RuntimeException|LinkageError ex){failures++;}
        boolean fresh=receivedAt<0 || now-receivedAt<=500;
        Set<String> live = advanceProjectiles(now, weaponLookup, fresh);
        observeImpactStyles(now);
        missileExplosions.remember(frame, projectiles, now);
        retireUnseenProjectiles(now, live, fresh);
        advanceMounts(now, weaponLookup);
        advanceImpacts(now);
    }

    private Set<String> advanceProjectiles(long now, Map<ShipAPI, Map<String, WeaponAPI>> weaponLookup, boolean fresh) {
        Set<String> live = new HashSet<>();
        if (!fresh) return live;
        for (var state : frame.entities()) {
            if (!state.alive() || !CoopCombatEntityStream.transientKind(state.kind())) continue;
            String id = state.entityId();
            if (endedVisuals.contains(id)) continue;
            live.add(id);
            transientSeenAt.put(id, now);
            try {
                presentProjectile(state, now, weaponLookup);
            } catch (RuntimeException | LinkageError ex) {
                failures++;
                retries.put(id, now + 250);
            }
        }
        return live;
    }

    private void presentProjectile(CoopCombatAuthorityFrame.EntityState state, long now,
                                   Map<ShipAPI, Map<String, WeaponAPI>> weaponLookup) {
        String id = state.entityId();
        DamagingProjectileAPI object = projectiles.get(id);
        if (nativeWeapons != null && object != null && nativeWeapons.rayStopped(object)) {
            endedVisual(id);
            return;
        }
        ShipAPI source = ships.apply(state.sourceEntityId());
        String generatedWeapon = CoopCombatGeneratedVisuals.sourceWeapon(state);
        // Launch/first adoption must use one actual entity revision. The delayed display
        // pose belongs to ship presentation, not the world trajectory of a new shot.
        var sample = motionSampler == null ? null : motionSampler.apply(id);
        var flight = sample == null ? state : sample.state();
        var pose = projectilePose(state, flight, sample, now);
        long flightTick = sample == null ? revision(id) : sample.tick();
        boolean replacedNativeMissile = false;
        if (nativeWeapons != null && !(object instanceof MissileAPI && engine.isEntityInPlay(object)
                && missileMotion.containsKey(id))) {
            var claim = nativeWeapons.claim(flight, source, now);
            // Restart a badly misdirected prediction with a fresh native trail. Rotating
            // or teleporting its existing trail is precisely what draws a transverse bar.
            if (claim.object() instanceof MissileAPI candidate && !missileMotion.containsKey(id)
                    && predictionNeedsNewTrail(candidate.getVelocity(), flight)) {
                nativeWeapons.discardPrediction(id);
                claim = new CoopCombatNativeWeapons.Claim(null, false, false);
                missileDirectionRebuilds++;
                replacedNativeMissile = true;
            }
            if (claim.object() != null) {
                if (object != null && object != claim.object()) {
                    engine.removeEntity(object);
                    motes.remove(object);
                    nativeWeapons.removeFallback(object);
                }
                object = claim.object();
                projectiles.put(id, object);
                muzzleShown.add(id);
                trimMuzzles();
            } else if ((object == null || !engine.isEntityInPlay(object)) && claim.waitForNative()) return;
        }
        if (object != null && !engine.isEntityInPlay(object)
                && (nativeWeapons == null || !nativeWeapons.nativeObject(id, object))) {
            // Do not emit a locally completed graphic again from retained authority state.
            endedVisual(id);
            expiredVisualSuppressions++;
            return;
        }
        if (object == null || !engine.isEntityInPlay(object)) {
            object = spawnProjectile(state, flight, pose, source, object, generatedWeapon, replacedNativeMissile,
                    now, weaponLookup);
            if (object == null) return;
        }
        if (object instanceof MissileAPI missile) motes.present(state, source, missile);
        advanceProjectileMotion(state, flight, pose, flightTick, now, object, source, generatedWeapon);
    }

    private CoopCombatVisualMotion.Pose projectilePose(CoopCombatAuthorityFrame.EntityState state,
                                                        CoopCombatAuthorityFrame.EntityState flight,
                                                        CoopCombatSnapshotBuffer.MotionSample sample, long now) {
        if (sample != null) return CoopCombatVisualMotion.target(flight, sample.receivedAt(), now);
        if (poseSampler != null) return poseSampler.apply(state, now);
        return CoopCombatVisualMotion.target(state, receivedAt, now);
    }

    private static boolean predictionNeedsNewTrail(Vector2f velocity, CoopCombatAuthorityFrame.EntityState flight) {
        double speed = velocity == null ? 0 : Math.hypot(velocity.x, velocity.y);
        double authoritySpeed = Math.hypot(flight.velocityX(), flight.velocityY());
        if (systemWeapon(flight.sourceWeaponId()) || speed <= 1 || authoritySpeed <= 1) return false;
        double dotProduct = (double) velocity.x * flight.velocityX() + (double) velocity.y * flight.velocityY();
        return dotProduct / (speed * authoritySpeed) < .5;
    }

    private void trimMuzzles() {
        while (muzzleShown.size() > 16384) muzzleShown.remove(muzzleShown.iterator().next());
    }

    private DamagingProjectileAPI spawnProjectile(CoopCombatAuthorityFrame.EntityState state,
                                                   CoopCombatAuthorityFrame.EntityState flight,
                                                   CoopCombatVisualMotion.Pose pose, ShipAPI source,
                                                   DamagingProjectileAPI object, String generatedWeapon,
                                                   boolean replacedNativeMissile, long now,
                                                   Map<ShipAPI, Map<String, WeaponAPI>> weaponLookup) {
        if(nativeEnabled(source)&&nativeWeapons.impactGrace(object,now))return null;
        if(object!=null){motes.remove(object);if(nativeWeapons!=null)nativeWeapons.removeFallback(object);}
        if(now<retries.getOrDefault(state.entityId(),Long.MIN_VALUE))return null;
        WeaponAPI weapon=source==null?null:(frameWeaponRoster
                ?weaponLookup.computeIfAbsent(source,slotSampler)
                :cachedWeaponSlots.slots(source,weaponRoster.apply(source))).get(state.sourceSlotId());
        // A projectile spec is not a weapon ID. Require the captured, exact source weapon.
        if(generatedWeapon!=null)weapon=null; // System mines have no mounted weapon or slot.
        if(source==null || (generatedWeapon==null && (weapon==null || !weaponId(weapon).equals(state.sourceWeaponId()))))return null;
        var launch=pose;
        boolean nativeBallistic=state.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE&&syncDetail.nativeTransient(state.kind());
        // Captured projectiles already use world coordinates. They have left the
        // muzzle: rotating their world velocity with a differently presented hull
        // turns a forward volley sideways and fans successive rounds apart.
        var spawnedEntity=engine.spawnProjectile(source,weapon,generatedWeapon==null?state.sourceWeaponId():generatedWeapon,
            new Vector2f(launch.x(),launch.y()),launch.facing(),new Vector2f());
        if(!(spawnedEntity instanceof DamagingProjectileAPI projectile)) {
            if(spawnedEntity!=null)engine.removeEntity(spawnedEntity);
            retries.put(state.entityId(),now+250);failures++;return null;
        }
        if(nativeBallistic&&!CoopCombatNativeWeapons.nativeRay(projectile)){projectile.getLocation().set(launch.x(),launch.y());projectile.getVelocity().set(flight.velocityX(),flight.velocityY());projectile.setFacing(launch.facing());launchedBallistics.add(state.entityId());worldBallisticSpawns++;}
        object=projectile;projectiles.put(state.entityId(),object);spawned++;
        if(nativeWeapons!=null)nativeWeapons.fallback(object);
        if(object instanceof MissileAPI missile){missile.setMissileAI(null);if(generatedWeapon!=null)missile.setWeaponSpec(generatedWeapon);}
        // Preserve game-native textures, trails and rendering; prohibit local collisions.
        if(generatedWeapon!=null||!nativeEnabled(source))object.setCollisionClass(CollisionClass.NONE);object.setDamageAmount(0f);
        zeroTransient(object.getDamage());
        boolean nativeEffect=replacedNativeMissile||nativeWeapons!=null&&nativeWeapons.nativeEffect(state.entityId());
        if (!nativeEffect && weapon != null && muzzleShown.add(state.entityId())) {
            engine.spawnMuzzleFlashOrSmoke(source, weapon.getLocation(), weapon.getSpec(), state.facing());
            trimMuzzles();
        }
        if(!nativeEffect)audio.projectile(state.entityId(),weapon,source,frame.simulationMillis());
        return object;
    }

    private void advanceProjectileMotion(CoopCombatAuthorityFrame.EntityState state,
                                         CoopCombatAuthorityFrame.EntityState flight, CoopCombatVisualMotion.Pose pose,
                                         long flightTick, long now, DamagingProjectileAPI object, ShipAPI source,
                                         String generatedWeapon) {
        boolean adopted=nativeWeapons!=null&&nativeWeapons.nativeObject(state.entityId(),object);
        // Ordinary native bullets keep their emitted trajectory: steering an already
        // predicted round toward a later authority sample produces visible curved shots.
        boolean ballistic=state.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE;
        if(CoopCombatNativeWeapons.nativeRay(object)){
            // Native emission initialized both endpoints. Never move just the head,
            // overwrite the extender velocity, or steer an already drawn pulse.
        }else if(object instanceof MissileAPI missile){
            var controller=missileMotion.computeIfAbsent(state.entityId(),id->new CoopCombatMissileMotion());long before=controller.handoffs();
            controller.apply(missile,flight,pose,flightTick,now);missileAuthorityHandoffs+=controller.handoffs()-before;
        }else if(adopted){
            // Validate a prediction's heading once when authority first identifies it.
            // Thereafter ordinary bullets fly natively. Only the existing catastrophic
            // (>600 world units) reset remains; missiles retain guidance corrections.
            if(ballistic)nativeWeapons.alignBallistic(state.entityId(),flight,pose);
            if(!ballistic||Math.hypot(pose.x()-object.getLocation().x,pose.y()-object.getLocation().y)>600)
                nativeWeapons.correct(state.entityId(),flight,pose,flightTick);
        }
        else if(syncDetail.nativeTransient(state.kind())){
            if(!ballistic||launchedBallistics.add(state.entityId()))transientMotion.computeIfAbsent(state.entityId(),id->new CoopCombatTransientMotion()).apply(object,state,pose,revision(state.entityId()));
        }
        else{object.getLocation().set(pose.x(),pose.y());object.getVelocity().set(flight.velocityX(),flight.velocityY());} // native contrails need the real motion vector
        if(object instanceof MissileAPI missile){
            boolean newTick=missileTicks.getOrDefault(state.entityId(),-1L)!=flightTick;
            // Unguided or script-driven missiles still need native thrust commands every frame.
            CoopCombatMissileVisuals.apply(missile,flight.propulsion(),newTick);
            if(flight.propulsion()!=null){missileVisualSamples++;if((flight.propulsion().commands()&1)!=0&&!flight.propulsion().flamedOut()&&!flight.propulsion().fizzling())missileThrustSamples++;}
            missileTicks.put(state.entityId(),flightTick);
        }
        if(!(object instanceof MissileAPI)&&!CoopCombatNativeWeapons.nativeRay(object)&&!adopted&&!syncDetail.nativeTransient(state.kind()))object.setFacing(pose.facing());
        if(generatedWeapon!=null||!nativeEnabled(source))object.setCollisionClass(CollisionClass.NONE);object.setDamageAmount(0f);
    }

    private void observeImpactStyles(long now) {
        for(var entry:projectiles.entrySet())try{
            var saved=impactStyles.get(entry.getKey());
            if(saved!=null)saved.received=now;
            else{var style=CoopCombatImpactVisuals.style(entry.getValue());
                if(style!=null)impactStyles.put(entry.getKey(),new ImpactStyle(style,now));}
        }catch(RuntimeException|LinkageError ignored){}
        impactStyles.entrySet().removeIf(e->now-e.getValue().received>2000);
        while(impactStyles.size()>2048)impactStyles.remove(impactStyles.keySet().iterator().next());
    }

    private void retireUnseenProjectiles(long now, Set<String> live, boolean fresh) {
        // Stream publications are partial; keep native motion for a bounded omission lease.
        // Terminal events and stale streams still end immediately.
        if(motionSampler!=null&&fresh)for(var id:projectiles.keySet()){
            if(!live.contains(id)&&!endedVisuals.contains(id)&&now-transientSeenAt.getOrDefault(id,Long.MIN_VALUE/2)<=600){live.add(id);omissionKeeps++;}
        }
        transientSeenAt.keySet().retainAll(live);
        // Lease expiry ends only visual lifetime.
        for(var entry:new ArrayList<>(projectiles.entrySet()))if(!live.contains(entry.getKey())) {
            try {engine.removeEntity(entry.getValue());motes.remove(entry.getValue());if(nativeWeapons!=null)nativeWeapons.removeFallback(entry.getValue());projectiles.remove(entry.getKey());}
            catch(RuntimeException|LinkageError ex){failures++;}
        }
        retries.keySet().removeIf(id->!live.contains(id));missileTicks.keySet().retainAll(live);missileMotion.keySet().retainAll(live);transientMotion.keySet().retainAll(live);launchedBallistics.retainAll(live);
    }

    private void advanceMounts(long now, Map<ShipAPI,Map<String,WeaponAPI>> weaponLookup) {
        preparationEpoch++;
        for(var list:stepWeapons.values())list.clear();
        cachedWeaponSlots.retain(engine.getShips());
        for(var sampled:weaponSamples.values()) {
            var state=sampled.state();
            boolean weaponFresh=sampled.at()<0||now>=sampled.at()&&now-sampled.at()<=500;
            var source=ships.apply(state.shipEntityId());if(source==null)continue;
            var slots=weaponLookup.computeIfAbsent(source,slotSampler);
            var weapon=slots.get(state.slotId());if(weapon==null||!state.weaponId().equals(weaponId(weapon)))continue;
            var remoteBeams=beamIndex.getOrDefault(state.shipEntityId(),Map.of()).getOrDefault(state.slotId(),List.of());
            if(nativeWeapons!=null&&!nativeEnabled(source)){weapon.setForceNoFireOneFrame(true);weapon.setForceFireOneFrame(false);continue;}
            boolean nativeFiring=false;
            if(nativeEnabled(source)){
                // getCurrAngle/setCurrAngle are WORLD angles. Rotating this value again
                // with a smoothed hull points live weapons sideways before they emit a shot.
                // Manual local aim remains owned by the native player controller.
                if(!nativeWeapons.local(source))weapon.setCurrAngle(state.angle());
                try{
                    if(nativeStepDriving.test(source)&&!nativeWeapons.local(source)){
                        prepareWeapon(source,weapon,sampled,!remoteBeams.isEmpty());
                        nativeFiring=weaponFresh&&!state.disabled()&&(state.firing()||!remoteBeams.isEmpty());
                    }else nativeFiring=nativeWeapons.drive(source,weapon,state,weaponFresh,!remoteBeams.isEmpty(),now);
                }
                catch(RuntimeException|LinkageError ex){failures++;}
                if(!weapon.isBeam())continue;
            }else if(!weapon.isBeam())continue;
            if(nativeWeapons==null&&nativeStepDriving.test(source))prepareWeapon(source,weapon,sampled,!remoteBeams.isEmpty());
            try {
                if(!nativeEnabled(source))zero(weapon.getDamage());
                boolean firing=nativeEnabled(source)?nativeFiring:weaponFresh && !state.disabled() && (state.firing() || !remoteBeams.isEmpty());
                boolean local=nativeWeapons!=null&&nativeWeapons.local(source);
                if(!nativeEnabled(source)){weapon.setForceNoFireOneFrame(!firing);weapon.setForceFireOneFrame(firing);}
                if(firing&&!local&&!nativeEnabled(source)) {weapon.setRemainingCooldownTo(0f);weapon.setCurrAngle(weaponAngleSampler==null?state.angle():weaponAngleSampler.apply(state,now));}
                var nativeBeams=weapon.getBeams();
                audio.beam(weapon,source,firing,nativeBeams!=null&&!nativeBeams.isEmpty(),now);
                if(nativeBeams!=null)for(var beam:nativeBeams) {
                    zeroTransient(beam.getDamage());
                    // Native multi-beam weapons retain separate paths. Only legacy fallback is clipped.
                    if(!local&&!nativeEnabled(source))for(var remote:remoteBeams) {
                        beam.getFrom().set(remote.fromX(),remote.fromY());beam.getTo().set(remote.toX(),remote.toY());break;
                    }
                }
            } catch(RuntimeException|LinkageError ex){failures++;}
        }
        drivenWeapons.values().removeIf(entry->entry.epoch!=preparationEpoch);
    }

    private void advanceImpacts(long now) {
        int impactBudget=24;
        for(var queued:new ArrayList<>(pendingHits.entrySet())) {
            var event=queued.getValue().event();
            if(seenHits.contains(event.eventId())){pendingHits.remove(event.eventId());continue;}
            if(now-queued.getValue().received()>1200){finishHit(event.eventId());expiredHits++;continue;}
            if(impactBudget<=0)break;
            if(missileExplosions.event(engine,event)){
                impactBudget--;
                var missile=projectiles.get(event.projectileEntityId());
                if(missile!=null){engine.removeEntity(missile);if(nativeWeapons!=null)nativeWeapons.removeFallback(missile);}
                endedVisual(event.projectileEntityId());
                finishHit(event.eventId());continue;
            }
            ShipAPI target=ships.apply(event.targetEntityId());
            if(target==null){var remembered=hitTargets.get(event.targetEntityId());if(remembered!=null&&now>=remembered.seen()&&now-remembered.seen()<=1500)target=remembered.ship();}
            if(target==null)continue;
            impactBudget--;
            try {
                Vector2f at=new Vector2f(target.getLocation());
                if(event.hasPosition())at.set(event.hitX(),event.hitY());
                else for(var state:frame.entities())if(state.entityId().equals(event.projectileEntityId())) {at.set(state.x(),state.y());break;}
                Color color=event.shieldHit()?new Color(110,180,255):new Color(255,170,70);
                var projectile=projectiles.get(event.projectileEntityId());
                // An authoritative hit also ends a ray that missed the local cosmetic
                // collision. Do not steer its endpoints or let a late sample resurrect it.
                if(nativeWeapons!=null&&nativeWeapons.stopRay(projectile,target,now))endedVisual(event.projectileEntityId());
                boolean nativeImpact=nativeWeapons!=null&&nativeWeapons.consumeImpact(event.projectileEntityId(),ships.apply(event.sourceEntityId()),target,now);
                var cachedStyle=impactStyles.get(event.projectileEntityId());
                var style=cachedStyle==null?CoopCombatImpactVisuals.style(projectile):cachedStyle.style;
                if(!nativeImpact&&(event.empDamage()>0||event.fatal()||style==null||!style.ballistic()||hitParticles(event.targetEntityId(),now)))CoopCombatImpactVisuals.show(engine,target,at,event.shieldHit(),style,event.damage(),!event.projectileEntityId().isEmpty());
                if(event.empDamage()>0){CoopCombatImpactVisuals.emp(engine,target,at);empFeedback++;}
                if(event.damage()>0)engine.addFloatingDamageText(at,event.damage(),color,target,null);
                finishHit(event.eventId());hits++;
            } catch(RuntimeException|LinkageError ex){failures++;}
        }
        if(nativeWeapons!=null)try{nativeWeapons.retireImpacts();}catch(RuntimeException|LinkageError ex){failures++;}
    }
    static boolean systemWeapon(String id){return "motelauncher".equals(id)||"motelauncher_hf".equals(id);}
    private static void zeroTransient(DamageAPI value) {
        if(value!=null){value.setDamage(0f);value.setMultiplier(0f);value.setFluxComponent(0f);}
    }
    private void zero(DamageAPI value) {
        if(value==null)return;
        damage.computeIfAbsent(value,d->new SavedDamage(d.getDamage(),d.getMultiplier(),d.getFluxComponent()));
        value.setDamage(0f);value.setMultiplier(0f);value.setFluxComponent(0f);
    }
    private static String weaponId(WeaponAPI weapon) {
        return weapon.getSpec()==null?weapon.getId():weapon.getSpec().getWeaponId();
    }
    static WeaponAPI weapon(ShipAPI source,String slot) {
        if(source==null || source.getAllWeapons()==null)return null;
        for(var weapon:source.getAllWeapons())if(weapon!=null && weapon.getSlot()!=null && slot.equals(weapon.getSlot().getId()))return weapon;
        return null;
    }
    public String statistics(){return "reducedHitParticles="+reducedHitParticles+" weaponContinuityEntries="+weaponSamples.size()+" weaponLeaseExpirations="+weaponLeaseExpirations+" weaponSampleCapacity="+weaponSampleCapacity+" "+syncDetail.statistics()+" omissionKeeps="+omissionKeeps+" expiredVisualSuppressions="+expiredVisualSuppressions+" nativeProjectiles="+projectiles.size()+" spawned="+spawned+" worldBallisticSpawns="+worldBallisticSpawns+" hitFeedback="+hits+" empFeedback="+empFeedback+" pendingHitFeedback="+pendingHits.size()+" expiredHitFeedback="+expiredHits+" cachedImpactStyles="+impactStyles.size()+" failures="+failures+" missileVisualSamples="+missileVisualSamples+" missileThrustSamples="+missileThrustSamples+" missileAuthorityHandoffs="+missileAuthorityHandoffs+" missileDirectionRebuilds="+missileDirectionRebuilds+missileExplosions.statistics()+" "+motes.statistics()+" "+audio.statistics()+" "+(nativeWeapons==null?"":nativeWeapons.statistics());}
    public void cleanup() {
        stopAllNativeSteps();motes.clear();
        missileExplosions.clear();cachedWeaponSlots.retain(null);
        recentHitParticles.clear();duplicateHitInterval=0;reducedHitParticles=0;transientMotion.clear();missileMotion.clear();launchedBallistics.clear();transientSeenAt.clear();pendingHits.clear();hitTargets.clear();impactStyles.clear();expiredHits=0;
        if(nativeWeapons!=null)nativeWeapons.cleanup();
        for(var projectile:projectiles.values())try{engine.removeEntity(projectile);}catch(RuntimeException|LinkageError ignored){}
        for(var entry:damage.entrySet())try {
            var d=entry.getKey();var saved=entry.getValue();d.setDamage(saved.damage());d.setMultiplier(saved.multiplier());d.setFluxComponent(saved.flux());
        }catch(RuntimeException|LinkageError ignored){}
        weaponSamples.clear();stepWeapons.clear();drivenWeapons.clear();allStepWeapons.clear();muzzleShown.clear();audio.clear();projectiles.clear();missileTicks.clear();retries.clear();seenHits.clear();endedVisuals.clear();pendingTerminalRemovals.clear();damage.clear();frame=weaponFrame=null;weaponPageNeedsRetry=false;beamIndex=Map.of();
    }
}
