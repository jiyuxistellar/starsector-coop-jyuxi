package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.DamageDealtModifier;
import java.util.*;
import java.util.function.*;
import org.lwjgl.util.vector.Vector2f;

/** Native fire prediction and shot adoption. It has no campaign or network damage authority. */
final class CoopCombatNativeWeapons {
    static final long MATCH_MILLIS=750,IMPACT_GRACE=300,GENERATION_WAIT=40;
    private static final String GUARD="coop_cosmetic_native_fire";
    record Claim(DamagingProjectileAPI object,boolean waitForNative,boolean nativeEffect){}
    private static final class Shot {
        final DamagingProjectileAPI object;final ShipAPI source;final String slot,weapon,spec;final long born;
        boolean claimed,ballisticAligned;long ended=-1,corrected=-1;
        Shot(DamagingProjectileAPI object,ShipAPI source,String slot,String weapon,String spec,long born){this.object=object;this.source=source;this.slot=slot;this.weapon=weapon;this.spec=spec;this.born=born;}
    }
    private static final class Gun {int authorityAmmo=-1;long tick=-1;float authorityCooldown=-1;boolean burstAuthorized;long lastContinuousBeamAt=Long.MIN_VALUE/2;}
    private final CombatEngineAPI engine;
    private final Predicate<ShipAPI> enabled,local;
    private final LongSupplier localMask;
    private final IdentityHashMap<DamagingProjectileAPI,Shot> shots=new IdentityHashMap<>();
    private final IdentityHashMap<ShipAPI,Map<String,List<Shot>>> candidates=new IdentityHashMap<>();
    private long claimCandidatesChecked,claimLookups;
    private final Map<String,Shot> claims=new LinkedHashMap<>();
    private final Map<String,Long> waiting=new LinkedHashMap<>();
    private final Set<DamagingProjectileAPI> fallback=Collections.newSetFromMap(new IdentityHashMap<>());
    private final IdentityHashMap<DamagingProjectileAPI,Long> fallbackEnded=new IdentityHashMap<>();
    private final IdentityHashMap<WeaponAPI,Gun> guns=new IdentityHashMap<>();
    private final IdentityHashMap<ShipAPI,DamageDealtModifier> guards=new IdentityHashMap<>();
    private final IdentityHashMap<DamageAPI,Float> guarded=new IdentityHashMap<>();
    private final IdentityHashMap<Object,IdentityHashMap<CombatEntityAPI,Long>> impacts=new IdentityHashMap<>();
    private final IdentityHashMap<DamagingProjectileAPI,Long> stoppedRays=new IdentityHashMap<>();
    private final Set<DamagingProjectileAPI> pendingRayStops=Collections.newSetFromMap(new IdentityHashMap<>());
    private final CoopCombatRayShieldVisuals rayShields=new CoopCombatRayShieldVisuals();
    private long observedAt;
    private long adopted,suppressed,corrections,localFireFrames,remoteFireFrames,ballisticBirthCorrections,nativeRayBirths;
    CoopCombatNativeWeapons(CombatEngineAPI engine,Predicate<ShipAPI> enabled,Predicate<ShipAPI> local,LongSupplier mask){this.engine=engine;this.enabled=enabled;this.local=local;this.localMask=mask;}
    boolean enabled(ShipAPI ship){return ship!=null&&enabled.test(ship);}
    boolean local(ShipAPI ship){return enabled(ship)&&local.test(ship);}
    void guard(ShipAPI source){
        if(!enabled(source)||guards.containsKey(source)||guards.size()>=4096)return;
        DamageDealtModifier listener=(param,target,value,point,shield)->{
            // A collision callback is not proof of a visible native glow: cosmetic damage
            // is zero, so the engine's glow may have zero brightness. Emit it explicitly.
            boolean shown=false;
            if(param instanceof DamagingProjectileAPI shot&&target instanceof ShipAPI hit)try{
                shown=CoopCombatImpactVisuals.show(engine,hit,point,shield,shot);
                stopRay(shot,hit,observedAt);
            }catch(RuntimeException|LinkageError ignored){}
            if(shown&&param!=null&&target!=null
                    &&(impacts.size()<4096||impacts.containsKey(param))){
                var targets=impacts.computeIfAbsent(param,p->new IdentityHashMap<>());
                if(targets.size()<32)targets.put(target,observedAt);
            }
            if(value!=null){if(guarded.size()<4096)guarded.putIfAbsent(value,value.getFluxComponent());
                if(value.getModifier()!=null)value.getModifier().modifyMult(GUARD,0);
                value.setFluxComponent(0);}
            return GUARD;
        };
        source.addListener(listener);guards.put(source,listener);
    }
    void observe(long now){
        retireImpacts();
        stoppedRays.entrySet().removeIf(e->now-e.getValue()>7500);
        observedAt=now;impacts.entrySet().removeIf(e->{e.getValue().entrySet().removeIf(x->now-x.getValue()>MATCH_MILLIS);return e.getValue().isEmpty();});
        Set<DamagingProjectileAPI> live=Collections.newSetFromMap(new IdentityHashMap<>());
        if(engine.getProjectiles()!=null)live.addAll(engine.getProjectiles());
        if(engine.getMissiles()!=null)live.addAll(engine.getMissiles());
        for(var object:live){
            if(fallback.contains(object))continue;
            ShipAPI source=object.getSource();if(!enabled(source))continue;
            zero(object);
            if(shots.containsKey(object)||shots.size()>=2048)continue;
            WeaponAPI weapon=object.getWeapon();String slot=weapon==null||weapon.getSlot()==null?"":Objects.toString(weapon.getSlot().getId(),"");
            String id=CoopCombatAuthorityCapture.nativeWeaponId(object);
            if(nativeRay(object)){
                nativeRayBirths++;
                if(nativeRayBirths<=6)coop.util.CoopLog.info(CoopCombatNativeWeapons.class,
                    "Coop native ray geometry retained slot="+slot+" weapon="+id+" spec="+object.getProjectileSpecId()
                    +" nativeClass="+object.getClass().getName()+" spawnType="+object.getSpawnType()+" local="+local(source));
            }
            shots.put(object,new Shot(object,source,slot,id,Objects.toString(object.getProjectileSpecId(),""),now));
        }
        // Preserve pulse endpoints until an actual displayed shield contact. A swept head
        // catches fast pulses between frames, without waiting a network round trip.
        rayShields.retain(live);int rayBudget=64;
        var ships=engine.getShips();CoopCombatRayShieldVisuals.Frame shieldFrame=null;
        if(ships!=null)for(var object:live)try{
            if(!enabled(object.getSource())||!nativeRay(object)||rayStopped(object))continue;
            if(rayBudget--<=0)break;
            if(shieldFrame==null)shieldFrame=new CoopCombatRayShieldVisuals.Frame();
            var contact=rayShields.contact(object,ships,shieldFrame);
            if(contact!=null){
                // Impact callbacks may be implemented by another mod. Refresh all geometry before
                // the next ray, even if such a callback mutates a shield and then throws.
                shieldFrame.invalidate();
                if(stopRay(object,contact.target(),now)
                        &&CoopCombatImpactVisuals.show(engine,contact.target(),contact.point(),true,object)
                        &&(impacts.size()<4096||impacts.containsKey(object)))
                    impacts.computeIfAbsent(object,k->new IdentityHashMap<>()).put(contact.target(),now);
            }
        }catch(RuntimeException|LinkageError ignored){}
        retireImpacts();
        for(var shot:shots.values()){
            boolean alive=live.contains(shot.object)&&!shot.object.isExpired()&&engine.isEntityInPlay(shot.object);
            if(!alive&&shot.ended<0)shot.ended=now;
            if(!shot.claimed&&now-shot.born>1000){if(alive)engine.removeEntity(shot.object);if(shot.ended<0)shot.ended=now;}
        }
        shots.entrySet().removeIf(e->e.getValue().ended>=0&&now-e.getValue().ended>MATCH_MILLIS);
        waiting.entrySet().removeIf(e->now-e.getValue()>1500);
        candidates.clear();
        for(var shot:shots.values())if(!shot.claimed)candidates.computeIfAbsent(shot.source,k->new HashMap<>())
                .computeIfAbsent(shot.slot,k->new ArrayList<>()).add(shot);
    }
    Claim claim(CoopCombatAuthorityFrame.EntityState state,ShipAPI source,long now){
        Shot shot=claims.get(state.entityId());
        if(shot==null&&enabled(source)){
            double best=Double.POSITIVE_INFINITY;
            claimLookups++;
            for(var candidate:candidates.getOrDefault(source,Map.of()).getOrDefault(state.sourceSlotId(),List.of())){
                claimCandidatesChecked++;
                if((candidate.object instanceof MissileAPI)!=(state.kind()==CoopSharedCombatFrame.EntityKind.MISSILE))continue;
                if(candidate.claimed||candidate.source!=source||now<candidate.born||now-candidate.born>MATCH_MILLIS
                        ||!candidate.slot.equals(state.sourceSlotId())||!candidate.weapon.equals(state.sourceWeaponId())
                        ||!candidate.spec.isEmpty()&&!candidate.spec.equals(state.specId()))continue;
                var at=candidate.object.getLocation();double score=at==null?candidate.born:Math.hypot(at.x-state.x(),at.y-state.y());
                // Same source/slot/spec can contain several rounds in flight. Proximity alone
                // can attach an orthogonal prediction to a different authoritative round.
                if(!(candidate.object instanceof MissileAPI))score+=1000*(1-directionCosine(candidate.object.getVelocity(),state));
                if(score<best){shot=candidate;best=score;}
            }
            if(shot!=null){shot.claimed=true;claims.put(state.entityId(),shot);waiting.remove(state.entityId());adopted++;trimClaims();}
        }
        if(shot!=null){
            if(shot.ended>=0||shot.object.isExpired()||!engine.isEntityInPlay(shot.object)){
                if(shot.ended<0)shot.ended=now;
                boolean wait=nativeRay(shot.object)||now-shot.ended<IMPACT_GRACE;if(wait)suppressed++;
                return new Claim(null,wait,true);
            }
            return new Claim(shot.object,false,true);
        }
        if(enabled(source)){
            if(waiting.size()>=4096&&!waiting.containsKey(state.entityId()))return new Claim(null,false,false);
            long start=waiting.computeIfAbsent(state.entityId(),id->now);
            return new Claim(null,now-start<GENERATION_WAIT,false);
        }
        return new Claim(null,false,false);
    }
    private void trimClaims(){while(claims.size()>4096){var i=claims.entrySet().iterator();var old=i.next();shots.remove(old.getValue().object);i.remove();}}
    void discardPrediction(String id){var shot=claims.remove(id);if(shot==null)return;engine.removeEntity(shot.object);shots.remove(shot.object);impacts.remove(shot.object);waiting.remove(id);}
    boolean nativeEffect(String id){return claims.containsKey(id);}
    boolean rayStopped(DamagingProjectileAPI shot){return stoppedRays.containsKey(shot);}
    boolean stopRay(DamagingProjectileAPI shot,ShipAPI target,long now){
        if(shot==null||!nativeRay(shot))return false;
        var spec=shot.getProjectileSpec();
        if(target!=null&&target.isFighter()&&spec!=null&&spec.isPassThroughFighters()
                &&(!spec.isPassThroughFightersOnlyWhenDestroyed()||!target.isAlive()||target.isHulk()))return false;
        if(stoppedRays.size()>=2048&&!stoppedRays.containsKey(shot))return false;
        stoppedRays.put(shot,now);pendingRayStops.add(shot);
        var recorded=shots.get(shot);if(recorded!=null&&recorded.ended<0)recorded.ended=now;
        return true;
    }
    void retireImpacts(){
        for(var shot:pendingRayStops)engine.removeEntity(shot);
        pendingRayStops.clear();
    }
    boolean nativeObject(String id,DamagingProjectileAPI object){var shot=claims.get(id);return shot!=null&&shot.object==object;}
    void fallback(DamagingProjectileAPI object){fallback.add(object);}
    void removeFallback(DamagingProjectileAPI object){fallback.remove(object);fallbackEnded.remove(object);}
    boolean impactGrace(DamagingProjectileAPI object,long now){
        if(object==null||!fallback.contains(object)||engine.isEntityInPlay(object))return false;
        long ended=fallbackEnded.computeIfAbsent(object,p->now);return now-ended<IMPACT_GRACE;
    }
    private static double directionCosine(Vector2f velocity,CoopCombatAuthorityFrame.EntityState state){
        if(velocity==null)return 1;
        double a=Math.hypot(velocity.x,velocity.y),b=Math.hypot(state.velocityX(),state.velocityY());
        if(a<1||b<1)return 1;
        return Math.max(-1,Math.min(1,((double)velocity.x*state.velocityX()+(double)velocity.y*state.velocityY())/(a*b)));
    }
    /** MovingRay owns two endpoints and a ray extender, not one movable point.
     * BattleOnline likewise leaves MovingRay geometry to native weapon simulation.
     * Use public spawn types so this stays independent of obfuscated engine classes. */
    static boolean nativeRay(DamagingProjectileAPI object){
        var type=object.getSpawnType();
        return type==com.fs.starfarer.api.loading.ProjectileSpawnType.BEAM
                ||type==com.fs.starfarer.api.loading.ProjectileSpawnType.BALLISTIC_AS_BEAM;
    }
    void alignBallistic(String id,CoopCombatAuthorityFrame.EntityState state,CoopCombatVisualMotion.Pose pose){
        var shot=claims.get(id);
        if(shot==null||shot.ballisticAligned||shot.object instanceof MissileAPI||nativeRay(shot.object))return;
        if(Math.hypot(state.velocityX(),state.velocityY())<1)return;
        // Do not steer every native frame, or erase normal spread/short prediction differences.
        // A gross heading disagreement is resolved once, using world motion, not hull rotation.
        var velocity=shot.object.getVelocity();
        if(velocity==null)return;
        shot.ballisticAligned=true;
        float facing=shot.object.getFacing();
        float facingError=Math.abs(((pose.facing()-facing)%360+540)%360-180);
        boolean wrongMotion=Math.hypot(velocity.x,velocity.y)<1||directionCosine(velocity,state)<Math.cos(Math.toRadians(30));
        if(!wrongMotion&&facingError<=30)return;
        float vx=velocity.x,vy=velocity.y;
        if(wrongMotion){shot.object.getLocation().set(pose.x(),pose.y());velocity.set(state.velocityX(),state.velocityY());}
        shot.object.setFacing(pose.facing());
        ballisticBirthCorrections++;corrections++;
        if(ballisticBirthCorrections<=6)coop.util.CoopLog.info(CoopCombatNativeWeapons.class,
            "Coop ballistic birth direction aligned entity="+id+" slot="+shot.slot+" weapon="+shot.weapon+" spec="+shot.spec+" nativeClass="+shot.object.getClass().getName()+" spawnType="+shot.object.getSpawnType()+" predictedVx="+vx+" predictedVy="+vy
            +" authorityVx="+state.velocityX()+" authorityVy="+state.velocityY()+" predictedFacing="+facing+" authorityFacing="+state.facing()
            +" displayedHullFacing="+shot.source.getFacing());
    }
    void correct(String id,CoopCombatAuthorityFrame.EntityState state,CoopCombatVisualMotion.Pose pose,long tick){
        var shot=claims.get(id);if(shot==null||shot.corrected==tick||nativeRay(shot.object))return;shot.corrected=tick;
        var at=shot.object.getLocation();double error=Math.hypot(pose.x()-at.x,pose.y()-at.y);
        double tolerance=Math.max(40,Math.min(600,Math.hypot(state.velocityX(),state.velocityY())*(local(shot.source)?.25:.10)));
        if(error>tolerance){float blend=error>600?1:.2f;at.x+=(pose.x()-at.x)*blend;at.y+=(pose.y()-at.y)*blend;
            var v=shot.object.getVelocity();v.x+=(state.velocityX()-v.x)*blend;v.y+=(state.velocityY()-v.y)*blend;
            if(error>600)shot.object.setFacing(pose.facing());corrections++;}
    }
    void sync(ShipAPI ship,WeaponAPI weapon,CoopCombatAuthorityFrame.WeaponState state,long tick){
        if(!enabled(ship))return;
        if(guns.size()>=4096&&!guns.containsKey(weapon))return;
        var gun=guns.computeIfAbsent(weapon,w->new Gun());if(tick<=gun.tick)return;
        // Apply an entire weapon revision atomically with respect to its sequence watermark.
        // Disabled/repair flags must not escape the same stale-packet guard as ammo/cooldown.
        if(state.disabled()&&!weapon.isDisabled())weapon.disable(true);
        else if(!state.disabled()&&weapon.isDisabled())weapon.repair();
        if(state.ammoRemaining()>=0&&weapon.usesAmmo()){
            long count=weapon.getAmmo();
            if(gun.authorityAmmo<0)count=state.ammoRemaining();
            else if(state.ammoRemaining()>gun.authorityAmmo)count+=(long)state.ammoRemaining()-gun.authorityAmmo;
            weapon.setAmmo(CoopCombatHudValues.ammo((int)Math.max(0,Math.min(state.ammoRemaining(),count)),weapon.getMaxAmmo()));gun.authorityAmmo=state.ammoRemaining();
        }
        // Repeated snapshots must not refill spent rounds or erase a native cooldown.
        // Native projectile setters reset the burst tracker and divide by the spec delay.
        // Zero writes can corrupt zero-delay trackers; positive writes during a burst
        // abort/restart it. Let native simulation own its cycle, only extend an idle
        // finite positive cooldown when authority actually requires a longer wait.
        float total=weapon.getCooldown(),current=weapon.getCooldownRemaining();
        float incoming=state.cooldownRemainingMillis()/1000f;
        // Only a new authoritative cooldown cycle may extend the local tracker.
        // Replaying a delayed countdown every packet pins native kinetic weapons in recovery.
        if((!weapon.isBeam()||weapon.isBurstBeam())&&!state.firing() && incoming>gun.authorityCooldown+.001f
                && !weapon.isInBurst() && Float.isFinite(total) && total>0
                && Float.isFinite(current) && incoming>current+.001f
                )
            weapon.setRemainingCooldownTo(Math.min(incoming,total));
        gun.authorityCooldown=incoming;gun.tick=tick;
    }
    boolean drive(ShipAPI ship,WeaponAPI weapon,CoopCombatAuthorityFrame.WeaponState state,boolean fresh,boolean beam,long now){
        if(!enabled(ship))return false;guard(ship);
        boolean manual=local(ship),pressed=manual&&selected(ship,weapon,localMask.getAsLong());
        // Native hold fire suppresses automatic groups, not an explicit manual shot.
        // A delayed authority firing flag must not force a held local group to fire.
        boolean automatic=manual&&!ship.isHoldFire()&&!ship.isHoldFireOneFrame()
                &&automatic(ship,weapon)&&!selectedByPlayer(ship,weapon);
        boolean confirmedAutomatic=automatic&&(state.firing()||beam);
        boolean continuation=false;
        if(manual&&guns.size()<4096){var gun=guns.computeIfAbsent(weapon,w->new Gun());
            if(pressed)gun.burstAuthorized=true;
            continuation=gun.burstAuthorized&&!weapon.isBeam()&&weapon.isInBurst();
            if(!pressed&&!weapon.isInBurst())gun.burstAuthorized=false;
        }
        // A packet describes firing at capture time, not a command to abort a native burst.
        var remoteGun=guns.get(weapon);
        if(remoteGun==null&&guns.size()<4096){remoteGun=new Gun();guns.put(weapon,remoteGun);}
        boolean remoteContinuation=false;
        if(!manual&&remoteGun!=null){
            if(fresh&&state.firing())remoteGun.burstAuthorized=true;
            remoteContinuation=remoteGun.burstAuthorized&&!weapon.isBeam()&&weapon.isInBurst();
            if(!state.firing()&&!weapon.isInBurst())remoteGun.burstAuthorized=false;
        }
        // A continuous remote beam may have a brief negative sample between independently
        // received beam and weapon records. Bridge at most 100ms; never stretch burst beams,
        // local manual input, disabled weapons, stale streams or a sustained stop.
        boolean continuous=false;
        if(!manual&&remoteGun!=null&&weapon.isBeam()&&!weapon.isBurstBeam()){
            if(fresh&&!state.disabled()&&!weapon.isDisabled()&&(state.firing()||beam))remoteGun.lastContinuousBeamAt=now;
            continuous=now>=remoteGun.lastContinuousBeamAt&&now-remoteGun.lastContinuousBeamAt<=100;
        }
        boolean active=fresh&&!state.disabled()&&!weapon.isDisabled()
                &&(manual?(pressed||continuation||automatic):(state.firing()||beam||remoteContinuation||continuous));
        weapon.setForceNoFireOneFrame(!active);weapon.setForceFireOneFrame(active&&(manual?(pressed||confirmedAutomatic):(state.firing()||beam||continuous)));
        if(active){if(local(ship))localFireFrames++;else remoteFireFrames++;
            // Missing last-shot visuals come from the authoritative projectile stream, not invented ammo.
            // Native continuous-beam charge/cooldown is never reset every render frame.
        }
        return active;
    }
    static boolean selectedByPlayer(ShipAPI ship,WeaponAPI weapon){
        var group=ship.getSelectedGroupAPI();
        return group!=null&&group.getWeaponsCopy()!=null&&group.getWeaponsCopy().contains(weapon);
    }
    static boolean automatic(ShipAPI ship,WeaponAPI weapon){
        var groups=ship.getWeaponGroupsCopy();if(groups==null)return false;
        for(var group:groups)if(group!=null&&group.isAutofiring()&&group.getWeaponsCopy()!=null&&group.getWeaponsCopy().contains(weapon))return true;
        return false;
    }
    static boolean selected(ShipAPI ship,WeaponAPI weapon,long mask){
        var groups=ship.getWeaponGroupsCopy();
        if(groups!=null&&!groups.isEmpty())for(int i=0;i<groups.size()&&i<7;i++)if((mask&(1L<<i))!=0){
            var group=groups.get(i);if(group==null)continue;var all=group.getWeaponsCopy();
            if(all!=null&&all.contains(weapon)){
                if(group.getType()!=com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING)return true;
                var active=group.getActiveWeapon();if(active==null)for(var candidate:all)if(candidate!=null&&!candidate.isDisabled()){active=candidate;break;}
                return active==weapon;
            }
        }
        if(groups!=null&&!groups.isEmpty())return false;
        var variant=ship.getVariant();var specs=variant==null?null:variant.getWeaponGroups();
        if(specs==null||weapon.getSlot()==null)return false;
        for(int i=0;i<specs.size()&&i<7;i++)if((mask&(1L<<i))!=0&&specs.get(i).getSlots().contains(weapon.getSlot().getId())){
            if(specs.get(i).getType()!=com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING)return true;
            for(var candidate:ship.getAllWeapons())if(candidate!=null&&!candidate.isDisabled()&&candidate.getSlot()!=null&&specs.get(i).getSlots().contains(candidate.getSlot().getId()))return candidate==weapon;
        }
        return false;
    }
    boolean consumeImpact(String authorityProjectile,ShipAPI source,ShipAPI target,long now){
        var claim=claims.get(authorityProjectile);Object key=claim==null?null:claim.object;
        if(key==null&&authorityProjectile.isEmpty())for(var entry:impacts.entrySet())
            if(entry.getKey() instanceof BeamAPI beam&&beam.getSource()==source&&entry.getValue().containsKey(target)){key=entry.getKey();break;}
        var targets=impacts.get(key);if(targets==null)return false;Long at=targets.remove(target);
        return at!=null&&now>=at&&now-at<=MATCH_MILLIS;
    }
    static void zero(DamagingProjectileAPI shot){shot.setDamageAmount(0);var d=shot.getDamage();if(d!=null){d.setMultiplier(0);d.setFluxComponent(0);}}
    String statistics(){return "claimCandidatesChecked="+claimCandidatesChecked+" claimLookups="+claimLookups+" nativeFireLocalFrames="+localFireFrames+" nativeFireRemoteFrames="+remoteFireFrames+" adoptedNativeShots="+adopted+" suppressedShotEchoes="+suppressed+" nativeShotCorrections="+corrections+" ballisticBirthCorrections="+ballisticBirthCorrections+" nativeRayBirths="+nativeRayBirths+" pendingNativeShots="+shots.size();}
    void baseline(){for(var gun:guns.values())gun.tick=-1;for(var shot:claims.values())shot.corrected=-1;}
    void cleanup(){
        for(var shot:shots.values())try{if(engine.isEntityInPlay(shot.object))engine.removeEntity(shot.object);}catch(RuntimeException|LinkageError ignored){}
        for(var e:guards.entrySet())try{e.getKey().removeListener(e.getValue());}catch(RuntimeException|LinkageError ignored){}
        for(var e:guarded.entrySet())try{if(e.getKey().getModifier()!=null)e.getKey().getModifier().unmodify(GUARD);e.getKey().setFluxComponent(e.getValue());}catch(RuntimeException|LinkageError ignored){}
        impacts.clear();stoppedRays.clear();pendingRayStops.clear();rayShields.clear();candidates.clear();shots.clear();claims.clear();waiting.clear();fallback.clear();fallbackEnded.clear();guns.clear();guards.clear();guarded.clear();
    }
}
