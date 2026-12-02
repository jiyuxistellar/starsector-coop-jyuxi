package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import org.lwjgl.util.vector.Vector2f;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11UNativePresentationTest {
    static final String SHIP=new CoopBattleEntityId("host","fleet-member:a").wireKey();
    static CoopCombatAuthorityFrame.EntityState bullet() {
        return new CoopCombatAuthorityFrame.EntityState("shot","",CoopSharedCombatFrame.EntityKind.PROJECTILE,
            CoopSharedCombatFrame.Side.HOSTILE,"different-projectile-spec","",20,30,100,0,45,0,0,0,0,true)
            .withOrigin(SHIP,"WS0001","lightautocannon");
    }
    static CoopCombatAuthorityFrame frame(long tick,List<CoopCombatAuthorityFrame.EntityState> entities,
            List<CoopCombatAuthorityFrame.WeaponState> weapons,List<CoopCombatAuthorityFrame.HitEvent> hits,
            List<CoopCombatAuthorityFrame.BeamState> beams) {
        return new CoopCombatAuthorityFrame("session","battle","host",tick,tick*100,entities,weapons,hits,List.of(),List.of(),beams);
    }
    static class Fixture {
        Map<String,Object> writes=new HashMap<>();Set<Object> present=Collections.newSetFromMap(new IdentityHashMap<>());
        int spawns,particles;boolean failSpawn,beam;
        Vector2f position=new Vector2f(),velocity=new Vector2f();
        DamageAPI damage=api(DamageAPI.class,(m,a)->{if(m.startsWith("set"))writes.put(m,a[0]);return null;});
        WeaponSlotAPI slot=api(WeaponSlotAPI.class,(m,a)->m.equals("getId")?"WS0001":null);
        WeaponAPI weapon=api(WeaponAPI.class,(m,a)->switch(m){
            case "getSlot"->slot;case "getId"->"lightautocannon";case "isBeam"->beam;
            case "getDamage"->damage;case "getBeams"->List.of();case "getLocation"->new Vector2f();
            default->{if(m.startsWith("set"))writes.put(m,a[0]);yield null;}
        });
        ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getAllWeapons"->List.of(weapon);case "getLocation","getVelocity"->new Vector2f();default->null;});
        DamagingProjectileAPI projectile=api(DamagingProjectileAPI.class,(m,a)->switch(m){
            case "getLocation"->position;case "getVelocity"->velocity;case "getDamage"->damage;
            default->{if(m.startsWith("set"))writes.put(m,a[0]);yield null;}
        });
        CombatEngineAPI engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "spawnProjectile"->{spawns++;assertEquals("lightautocannon",a[2]);assertSame(weapon,a[1]);
                if(failSpawn)throw new IllegalStateException("injected");present.add(projectile);yield projectile;}
            case "isEntityInPlay"->present.contains(a[0]);case "removeEntity"->{present.remove(a[0]);yield null;}
            case "addHitParticle"->{particles++;yield null;}default->null;
        });
        CoopCombatNativePresentation create(){return new CoopCombatNativePresentation(engine,id->SHIP.equals(id)?ship:null);}
    }
    @Test void zeroHullProjectileIsAliveAndShortLivedBirthSurvivesSnapshotGap() {
        List<DamagingProjectileAPI> shots=new ArrayList<>();
        var shot=api(DamagingProjectileAPI.class,(m,a)->switch(m){
            case "getProjectileSpecId"->"ballistic";case "getLocation","getVelocity"->new Vector2f();default->null;});
        var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
            case "getShips","getMissiles","getBeams"->List.of();case "getProjectiles"->shots;default->null;});
        var capture=new CoopCombatAuthorityCapture();capture.capture(engine,"s","b","host",1,null);
        shots.add(shot);capture.observeProjectiles(engine);shots.clear();
        var received=capture.capture(engine,"s","b","host",2,null);
        assertEquals(1,received.entities().size());assertTrue(received.entities().get(0).alive());
        assertEquals(0,received.entities().get(0).hullFraction());
        assertTrue(capture.capture(engine,"s","b","host",5,null).entities().isEmpty());capture.cleanup(engine);
    }
    @Test void hitCoordinatesAreFiniteAndRoundTrip() {
        var hit=new CoopCombatAuthorityFrame.HitEvent("impact",1,"",SHIP,"",25,3,true,false,true,12,34);
        var f=frame(1,List.of(),List.of(),List.of(hit),List.of());
        assertEquals(f,CoopCombatAuthorityFrame.decodeBody(f.encodeBody()));
        assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.HitEvent("bad",1,"",SHIP,"",1,0,false,false,true,Float.NaN,0));
    }
    @Test void v7RoundTripsSourceWeaponAndBeamIdentity() {
        var f=frame(1,List.of(bullet()),List.of(),List.of(),List.of(new CoopCombatAuthorityFrame.BeamState(1,2,3,4,5,0xffffffff,1,SHIP,"WS0001")));
        assertEquals(f,CoopCombatAuthorityFrame.decodeBody(f.encodeBody()));
    }
    @Test void nativeProjectileUsesWeaponIdRatherThanProjectileSpecAndHasNoLocalDamage() {
        var f=new Fixture();var p=f.create();p.offer(frame(1,List.of(bullet()),List.of(),List.of(),List.of()),1000);p.advance(1050);
        assertEquals(1,f.spawns);assertEquals(25,f.position.x);assertEquals(CollisionClass.NONE,f.writes.get("setCollisionClass"));
        assertEquals(0f,f.writes.get("setDamageAmount"));assertEquals(0f,f.writes.get("setMultiplier"));
        p.advance(1060);assertEquals(1,f.spawns);
    }
    @Test void missingSourceIsRetriedWithoutUnownedProjectileOrSpriteFallback() {
        var f=new Fixture();boolean[] ready={false};var p=new CoopCombatNativePresentation(f.engine,id->ready[0]?f.ship:null);
        p.offer(frame(1,List.of(bullet()),List.of(),List.of(),List.of()),1000);p.advance(1000);assertEquals(0,f.spawns);
        ready[0]=true;p.advance(1010);assertEquals(1,f.spawns);
    }
    @Test void failedSpawnBacksOffAndNewSnapshotOmissionRemovesVisualOnly() {
        var f=new Fixture();f.failSpawn=true;var p=f.create();p.offer(frame(1,List.of(bullet()),List.of(),List.of(),List.of()),1000);
        p.advance(1000);f.failSpawn=false;p.advance(1249);assertEquals(1,f.spawns);p.advance(1250);assertEquals(2,f.spawns);
        p.offer(frame(2,List.of(),List.of(),List.of(),List.of()),1300);p.advance(1300);assertTrue(f.present.isEmpty());
    }
    @Test void staleFramesStopNativeBeamsAndDiscardOldProjectiles() {
        var f=new Fixture();f.beam=true;var p=f.create();var ship=CoopCombatEntityReconcilerTest.ship(SHIP);
        p.offer(frame(1,List.of(ship,bullet()),List.of(new CoopCombatAuthorityFrame.WeaponState(SHIP,"WS0001","lightautocannon",0,-1,true,false)),List.of(),List.of()),1000);
        p.advance(1000);assertEquals(true,f.writes.get("setForceFireOneFrame"));
        p.advance(1501);assertTrue(f.present.isEmpty());assertEquals(false,f.writes.get("setForceFireOneFrame"));
    }
    @Test void repeatedAuthorityHitsProduceOneFeedbackAndDoNotApplyDamage() {
        var f=new Fixture();var p=f.create();var hit=new CoopCombatAuthorityFrame.HitEvent("hit",1,"",SHIP,"shot",50,0,true,false);
        p.offer(frame(1,List.of(bullet()),List.of(),List.of(hit),List.of()),1000);p.advance(1000);p.advance(1010);
        assertTrue(f.particles>=4);int first=f.particles;p.offer(frame(2,List.of(),List.of(),List.of(hit),List.of()),1020);p.advance(1020);assertEquals(first,f.particles);
        p.cleanup();assertTrue(f.present.isEmpty());
    }
    @Test void guestSoloCombatDiscardsOldScreenPauseAndAcceptsFreshCampaignIntent() {
        var c=new coop.time.CoopSharedPauseCoordinator();c.applyGuestScreenPauseIntent("guest",true,1);
        assertTrue(c.effectivePaused());c.setGuestsInCombat(Set.of("guest"));assertFalse(c.effectivePaused());
        c.setEitherInCombat(true);assertTrue(c.effectivePaused());c.setEitherInCombat(false);assertFalse(c.effectivePaused());
        c.setGuestsInCombat(Set.of());assertFalse(c.effectivePaused(),"old encounter screen must not reappear after combat timeout");
        c.applyGuestScreenPauseIntent("guest",true,2);assertTrue(c.effectivePaused());c.reset();assertFalse(c.effectivePaused());
    }
    @Test void otherPlayersMenuAndManualPauseStillHoldTheWorldDuringSoloCombat() {
        var c=new coop.time.CoopSharedPauseCoordinator();c.setGuestsInCombat(Set.of("a"));
        c.applyGuestScreenPauseIntent("b",true,1);assertTrue(c.effectivePaused());
        c.applyGuestScreenPauseIntent("b",false,2);c.applyGuestKeyPauseIntent("a",true,1);assertFalse(c.effectivePaused());
        c.applyGuestKeyPauseIntent("b",true,3);assertTrue(c.effectivePaused());
    }
}
