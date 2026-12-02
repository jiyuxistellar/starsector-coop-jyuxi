package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.DamageDealtModifier;
import com.fs.starfarer.api.loading.*;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

/** API simulation of native weapon births/collisions; not a real Starsector gameplay test. */
class CoopD11AWWeaponsTest {
 static final String ID=CoopD11UNativePresentationTest.SHIP;
 static class Rig {
  final Set<Object> present=Collections.newSetFromMap(new IdentityHashMap<>());
  final List<Object> listeners=new ArrayList<>();
  final Map<String,Object> writes=new HashMap<>();
  boolean local=true,ready=true,beam,disabled,force,noFire,burst,missileShot,paused,failNativeListener;int ammo=10,manualSpawns,nativeSpawns;float cooldown;long mask=1;
  final Map<String,MutableStat> stats=new HashMap<>();
  final MutableShipStatsAPI mutable=api(MutableShipStatsAPI.class,(m,a)->stats.computeIfAbsent(m,k->new MutableStat(1)));
  final FluxTrackerAPI flux=api(FluxTrackerAPI.class,(m,a)->null);
  final WeaponSpecAPI spec=api(WeaponSpecAPI.class,(m,a)->m.equals("getWeaponId")?"lightautocannon":null);
  final WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"WS0001":null);
  final WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m){
   case "getId"->"lightautocannon";case "getSpec"->spec;case "getSlot"->slot;case "getShip"->this.ship;
   case "isInBurst"->burst;case "isBeam"->beam;case "isDisabled"->disabled;case "usesAmmo"->true;case "getAmmo"->ammo;case "getMaxAmmo"->10;case "getCooldownRemaining"->cooldown;
   case "getBeams"->List.of();case "getLocation"->new Vector2f();
   case "setForceFireOneFrame"->{force=(boolean)a[0];yield null;}case "setForceNoFireOneFrame"->{noFire=(boolean)a[0];yield null;}
   case "setAmmo"->{ammo=(int)a[0];yield null;}case "setRemainingCooldownTo"->{cooldown=(float)a[0];yield null;}
   case "disable"->{disabled=true;yield null;}case "repair"->{disabled=false;yield null;}default->null;
  });
  final WeaponGroupAPI group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "getWeaponsCopy"->List.of(weapon);case "getType"->WeaponGroupType.LINKED;default->null;});
  final ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){
   case "getFleetMemberId","getId"->"a";case "getMaxHitpoints"->1000f;case "getMutableStats"->mutable;case "getFluxTracker"->flux;case "getCollisionClass"->CollisionClass.SHIP;
   case "getAllWeapons"->List.of(weapon);case "getWeaponGroupsCopy"->List.of(group);case "getLocation","getVelocity"->new Vector2f();case "isAlive"->true;
   case "addListener"->{listeners.add(a[0]);if(failNativeListener&&a[0] instanceof com.fs.starfarer.api.combat.listeners.AdvanceableListener)throw new IllegalStateException("registered then failed");yield null;}case "removeListener"->{listeners.remove(a[0]);yield null;}default->null;
  });
  final CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
   case "getShips"->List.of(ship);case "getPlayerShip"->local?ship:null;case "isPaused"->paused;
   case "getProjectiles"->present.stream().filter(x->x instanceof DamagingProjectileAPI).map(x->(DamagingProjectileAPI)x).toList();case "getMissiles"->List.of();
   case "isEntityInPlay"->a[0]==ship||present.contains(a[0]);case "removeEntity"->{present.remove(a[0]);yield null;}
   case "spawnProjectile"->{manualSpawns++;yield shot((ShipAPI)a[0],(WeaponAPI)a[1],(Vector2f)a[3]);}
   case "spawnMuzzleFlashOrSmoke"->{writes.merge("muzzle",1,(x,y)->(int)x+(int)y);yield null;}
   case "applyDamage"->{writes.merge("damage",1,(x,y)->(int)x+(int)y);yield null;}default->null;
  });
  CoopCombatNativeWeapons registry(){return new CoopCombatNativeWeapons(engine,s->ready&&s==ship,s->local,()->mask);}
  CoopCombatNativePresentation presentation(){var p=new CoopCombatNativePresentation(engine,id->ID.equals(id)?ship:null);p.nativeWeapons(s->ready&&s==ship,s->local,()->mask);return p;}
  DamagingProjectileAPI shot(ShipAPI source,WeaponAPI sourceWeapon,Vector2f at){
   var position=new Vector2f(at);var velocity=new Vector2f(100,0);var modifier=new MutableStat(1);float[] multiplier={1},flux={7};
   var damage=api(DamageAPI.class,(m,a)->switch(m){case "getDamage","getBaseDamage"->100f;case "getModifier"->modifier;case "getMultiplier"->multiplier[0];case "setMultiplier"->{multiplier[0]=(float)a[0];yield null;}case "getFluxComponent"->flux[0];case "setFluxComponent"->{flux[0]=(float)a[0];yield null;}default->null;});
   Class<? extends DamagingProjectileAPI> type=missileShot?MissileAPI.class:DamagingProjectileAPI.class;
   DamagingProjectileAPI shot=api(type,(m,a)->switch(m){case "getSource"->source;case "getWeapon"->sourceWeapon;case "getProjectileSpecId"->"different-projectile-spec";case "getDamage"->damage;case "getLocation"->position;case "getVelocity"->velocity;case "setMissileAI"->{writes.put("missileAI",true);yield null;}case "setDamageAmount"->{writes.put("shotDamage",a[0]);yield null;}default->null;});present.add(shot);return shot;
  }
  DamagingProjectileAPI nativeShot(){nativeSpawns++;return shot(ship,weapon,new Vector2f(20,30));}
  void stepWeapon(){if(force&&!noFire&&!disabled&&cooldown<=0&&ammo>0){nativeShot();ammo--;cooldown=.5f;}}
 }
 static CoopCombatAuthorityFrame.WeaponState state(boolean fire,int ammo,long cooldown){return new CoopCombatAuthorityFrame.WeaponState(ID,"WS0001","lightautocannon",cooldown,ammo,fire,false);}
 static CoopCombatAuthorityFrame.EntityState ownedShip(){return new CoopCombatAuthorityFrame.EntityState(ID,"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"wolf","Wolf",1,2,0,0,90,0,1,0,0,true);}
 static CoopCombatAuthorityFrame frame(long tick,boolean projectile,boolean firing){return CoopD11UNativePresentationTest.frame(tick,projectile?List.of(ownedShip(),CoopD11UNativePresentationTest.bullet()):List.of(ownedShip()),List.of(state(firing,firing?9:10,firing?500:0)),List.of(),List.of());}
 @Test void localFireStartsBeforeAnyAuthorityFiringBit(){var f=new Rig();var n=f.registry();n.drive(f.ship,f.weapon,state(false,10,0),true,false,1000);assertTrue(f.force);assertFalse(f.noFire);f.stepWeapon();assertEquals(1,f.nativeSpawns);assertEquals(0,f.manualSpawns);n.cleanup();}
 @Test void releaseDisabledAndStaleInputCannotLatchFiring(){var f=new Rig();var n=f.registry();n.drive(f.ship,f.weapon,state(false,10,0),true,false,1000);f.mask=0;n.drive(f.ship,f.weapon,state(true,10,0),true,false,1016);assertFalse(f.force);f.mask=1;n.drive(f.ship,f.weapon,state(true,10,0),false,false,1032);assertFalse(f.force);f.disabled=true;n.drive(f.ship,f.weapon,state(true,10,0),true,false,1048);assertFalse(f.force);}
 @Test void remoteNativeProjectileWeaponStartsFromReceivedFiringBit(){var f=new Rig();f.local=false;var p=f.presentation();p.offer(frame(1,false,true),1000);p.advance(1000);assertTrue(f.force);f.stepWeapon();assertEquals(1,f.nativeSpawns);p.cleanup();}
 @Test void nativeBulletIsAdoptedRatherThanSpawnedTwiceOrReplayingMuzzle(){var f=new Rig();var nativeShot=f.nativeShot();var p=f.presentation();p.offer(frame(1,true,false),1000);p.advance(1000);assertEquals(0,f.manualSpawns);assertTrue(f.present.contains(nativeShot));assertEquals(1,f.present.size());assertFalse(f.writes.containsKey("muzzle"));assertEquals(0f,f.writes.get("shotDamage"));p.advance(1016);assertEquals(1,f.present.size());p.cleanup();assertTrue(f.present.isEmpty());}
 @Test void nativeGenerationGetsOneFrameToRunBeforeFallback(){var f=new Rig();f.local=false;var p=f.presentation();p.offer(frame(1,true,true),1000);p.advance(1000);assertEquals(0,f.manualSpawns);f.stepWeapon();p.advance(1016);assertEquals(0,f.manualSpawns);assertEquals(1,f.present.size());p.cleanup();}
 @Test void missingNativeGenerationFallsBackAfterABoundedWait(){var f=new Rig();var p=f.presentation();p.offer(frame(1,true,false),1000);p.advance(1000);assertEquals(0,f.manualSpawns);p.advance(1041);assertEquals(1,f.manualSpawns);p.cleanup();}
 @Test void expiredPredictedShotDoesNotImmediatelyRespawnFromItsAuthorityEcho(){var f=new Rig();var n=f.registry();var shot=f.nativeShot();n.observe(1000);f.present.remove(shot);n.observe(1016);var claim=n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1020);assertTrue(claim.waitForNative());assertNull(claim.object());assertTrue(claim.nativeEffect());assertFalse(n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1400).waitForNative());n.cleanup();}
 @Test void wrongWeaponOrSourceCannotConsumeAnotherShotsTicket(){var f=new Rig();var n=f.registry();var shot=f.nativeShot();n.observe(1000);var other=api(ShipAPI.class,(m,a)->null);assertNull(n.claim(CoopD11UNativePresentationTest.bullet(),other,1010).object());assertSame(shot,n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1010).object());}
 @Test void lateAuthorityCooldownDoesNotResetTheNativeWeaponAndCreateAnotherVolley(){var f=new Rig();var n=f.registry();n.sync(f.ship,f.weapon,state(false,10,0),1);f.ammo=9;f.cooldown=.5f;n.sync(f.ship,f.weapon,state(false,10,0),2);assertEquals(9,f.ammo);assertEquals(.5f,f.cooldown);f.stepWeapon();assertEquals(0,f.nativeSpawns);}
 @Test void authoritativeAmmoDepletionAndReloadAreAppliedWithoutDoubleSpending(){var f=new Rig();var n=f.registry();n.sync(f.ship,f.weapon,state(false,10,0),1);f.ammo=9;n.sync(f.ship,f.weapon,state(false,9,0),2);assertEquals(9,f.ammo);n.sync(f.ship,f.weapon,state(false,10,0),3);assertEquals(10,f.ammo);n.sync(f.ship,f.weapon,state(false,0,0),4);assertEquals(0,f.ammo);}
 @Test void remoteEmptyMagazineDoesNotInventAmmoFromRepeatedFiringFlag(){var f=new Rig();f.local=false;f.ammo=0;var n=f.registry();n.drive(f.ship,f.weapon,state(true,0,0),true,false,1000);f.stepWeapon();assertEquals(0,f.nativeSpawns);assertEquals(0,f.ammo);}
 @Test void visualCollisionDamageIsGuardedWithoutChangingWeaponBaseDamage(){var f=new Rig();var n=f.registry();n.guard(f.ship);n.guard(f.ship);assertEquals(1,f.listeners.size());var damage=f.nativeShot().getDamage();((DamageDealtModifier)f.listeners.get(0)).modifyDamageDealt(null,f.ship,damage,new Vector2f(),false);assertEquals(0,damage.getModifier().getModifiedValue());assertEquals(100,damage.getBaseDamage());assertEquals(0,damage.getFluxComponent());n.cleanup();assertTrue(f.listeners.isEmpty());assertEquals(1,damage.getModifier().getModifiedValue());assertEquals(7,damage.getFluxComponent());}
 @Test void unconfirmedShotsAreBoundedAndRemovedWhenNoAuthorityEverConfirmsThem(){var f=new Rig();var n=f.registry();f.nativeShot();n.observe(1000);n.observe(2001);assertTrue(f.present.isEmpty());n.observe(3000);assertTrue(n.statistics().contains("pendingNativeShots=0"));n.cleanup();}
 @Test void authoritativeShotCorrectionDoesNotRewindEveryNativePhysicsFrame(){var f=new Rig();var n=f.registry();var shot=f.nativeShot();n.observe(1000);n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1000);shot.getLocation().x=24;n.correct("shot",CoopD11UNativePresentationTest.bullet(),new CoopCombatVisualMotion.Pose(20,30,45),1);assertEquals(24,shot.getLocation().x);shot.getLocation().x=2000;n.correct("shot",CoopD11UNativePresentationTest.bullet(),new CoopCombatVisualMotion.Pose(20,30,45),2);assertEquals(20,shot.getLocation().x);}
 @Test void eachAuthorityEntityCanOnlyAdoptOneNativeShot(){var f=new Rig();var n=f.registry();var a=f.nativeShot();var b=f.nativeShot();n.observe(1000);var first=n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1000).object();assertTrue(first==a||first==b);assertSame(first,n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1016).object());}

 @Test void aReleasedBurstCanFinishWithoutStartingAnotherShot(){var f=new Rig();var n=f.registry();n.drive(f.ship,f.weapon,state(false,10,0),true,false,1000);f.burst=true;f.mask=0;n.drive(f.ship,f.weapon,state(false,10,0),true,false,1016);assertFalse(f.noFire);assertFalse(f.force);f.burst=false;n.drive(f.ship,f.weapon,state(false,10,0),true,false,1032);assertTrue(f.noFire);}
 @Test void nativeImpactAndAuthorityEchoShareOneImpactEffect(){var f=new Rig();var n=f.registry();n.guard(f.ship);var shot=f.nativeShot();n.observe(1000);((DamageDealtModifier)f.listeners.get(0)).modifyDamageDealt(shot,f.ship,shot.getDamage(),new Vector2f(),false);n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1016);assertTrue(n.consumeImpact("shot",f.ship,f.ship,1020));assertFalse(n.consumeImpact("shot",f.ship,f.ship,1020));n.cleanup();}

 @Test void fullReplicaPathDrivesLocalWeaponsWithoutWaitingForAuthorityFire(){
  var f=new Rig();var p=new CoopCombatEngineReplica(f.engine,"host",r->{});
  var initial=frame(1,false,false);p.offer(initial,1000);p.localFireMask(1);p.advance(1000);
  assertTrue(f.force);f.stepWeapon();assertEquals(1,f.nativeSpawns);assertEquals(0,f.manualSpawns);
  p.offer(frame(2,true,true),1032);p.advance(1200);assertEquals(0,f.manualSpawns);assertEquals(0,f.stats.get("getHullDamageTakenMult").getModifiedValue());
  p.cleanup();assertTrue(f.present.isEmpty());assertTrue(f.listeners.isEmpty());
 }
 @Test void alternatingGroupDoesNotFireAllItsBarrelsAtOnce(){var f=new Rig();var second=api(WeaponAPI.class,(m,a)->null);var group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "getWeaponsCopy"->List.of(f.weapon,second);case "getType"->WeaponGroupType.ALTERNATING;case "getActiveWeapon"->f.weapon;default->null;});var ship=api(ShipAPI.class,(m,a)->m.equals("getWeaponGroupsCopy")?List.of(group):null);assertTrue(CoopCombatNativeWeapons.selected(ship,f.weapon,1));assertFalse(CoopCombatNativeWeapons.selected(ship,second,1));}
 @Test void nativeMissileIsAdoptedWithoutASecondGuidanceAi(){var f=new Rig();f.missileShot=true;var object=f.nativeShot();var old=CoopD11UNativePresentationTest.bullet();var missile=new CoopCombatAuthorityFrame.EntityState(old.entityId(),old.ownerPlayerId(),CoopSharedCombatFrame.EntityKind.MISSILE,old.side(),old.specId(),old.displayName(),old.x(),old.y(),old.velocityX(),old.velocityY(),old.facing(),old.angularVelocity(),old.hullFraction(),old.fluxLevel(),0,true).withOrigin(ID,"WS0001","lightautocannon");var p=f.presentation();p.offer(CoopD11UNativePresentationTest.frame(1,List.of(ownedShip(),missile),List.of(),List.of(),List.of()),1000);p.advance(1000);assertEquals(0,f.manualSpawns);assertTrue(f.present.contains(object));assertTrue(f.writes.containsKey("missileAI"));p.cleanup();}
}
