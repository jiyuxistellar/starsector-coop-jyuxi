package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.HostIdentityProbe.api;
import static org.junit.jupiter.api.Assertions.*;

/** Real capture, short-lived observation and recovery entry points; native APIs are controlled fixtures. */
class CoopTransientCaptureAllocationTest {
    static final class Rig implements AutoCloseable {
        final List<String> calls=new ArrayList<>();
        final List<DamagingProjectileAPI> shots=new ArrayList<>();
        final List<MissileAPI> missiles=new ArrayList<>();
        final Vector2f location=new Vector2f(1.5f,-2f),velocity=new Vector2f(11f,22f);
        final CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();
        final ShipAPI source;
        final WeaponAPI weapon;
        final ShipEngineControllerAPI propulsion;
        final DamagingProjectileAPI shot;
        final CombatEngineAPI engine;
        String owner="guest",spec="projectile-spec";
        boolean noSource,noWeapon,badVector,throwWeapon,throwMotion,throwPropulsion,expired;
        int side=0; float facing=-450f,hull=1.2f;
        Rig(boolean missile) {
            source=api(ShipAPI.class,(m,a)->switch(m){case "getFleetMemberId"->"source-member";case "getId"->"source-engine";default->null;});
            var slot=api(WeaponSlotAPI.class,(m,a)->{calls.add("slot."+m);return m.equals("getId")?"slot-a":null;});
            var weaponSpec=api(WeaponSpecAPI.class,(m,a)->{calls.add("spec."+m);return m.equals("getWeaponId")?"gun-a":null;});
            weapon=api(WeaponAPI.class,(m,a)->{calls.add("weapon."+m);return switch(m){case "getSlot"->slot;case "getSpec"->weaponSpec;case "getId"->"gun-fallback";default->null;};});
            propulsion=api(ShipEngineControllerAPI.class,(m,a)->{calls.add("engine."+m);return switch(m){case "isAccelerating","isStrafingRight","isFlamedOut"->true;default->null;};});
            var hullSpec=api(ShipHullSpecAPI.class,(m,a)->m.equals("getHullId")?"missile-hull-fallback":null);
            var missileSpec=api(MissileSpecAPI.class,(m,a)->m.equals("getHullSpec")?hullSpec:null);
            HostIdentityProbe.Call behavior=(m,a)->{
                calls.add(m);
                return switch(m){
                    case "getLocation"->{if(throwMotion)throw new IllegalStateException("native location unavailable");yield location;}
                    case "getVelocity"->{if(badVector)location.x=Float.NaN;yield velocity;}
                    case "getOwner"->side;case "getFacing"->facing;case "getAngularVelocity"->-3f;case "getHullLevel"->hull;
                    case "getHitpoints"->10f;case "getFlightTime"->4.25f;
                    case "isExpired"->expired;case "getProjectileSpecId"->spec;
                    case "getSource"->noSource?null:source;
                    case "getWeapon"->{if(throwWeapon)throw new IllegalStateException("native weapon unavailable");yield noWeapon?null:weapon;}
                    case "getEngineController"->{if(throwPropulsion)throw new NoClassDefFoundError("optional native propulsion unavailable");yield propulsion;}
                    case "getSpec"->missileSpec;case "getWeaponSpec"->weaponSpec;
                    default->null;
                };
            };
            shot=missile?api(MissileAPI.class,behavior):api(DamagingProjectileAPI.class,behavior);
            if(missile)missiles.add((MissileAPI)shot);else shots.add(shot);
            var listeners=api(CombatListenerManagerAPI.class,(m,a)->null);
            engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips","getBeams"->List.of();case "getMissiles"->missiles;case "getProjectiles"->shots;case "getListenerManager"->listeners;default->null;});
        }
        CoopCombatAuthorityFrame frame(long tick){return capture.capture(engine,"session","battle","host",tick,s->new CoopBattleEntityId(owner,"fleet-member:source-member").wireKey(),1000+tick*33);}
        CoopCombatAuthorityFrame.EntityState state(long tick){return frame(tick).entities().get(0);}
        public void close(){capture.cleanup(engine);}
    }
    @Test void projectilePreservesNormalizedFieldsOriginAndNativeGetterOrder(){
        try(var r=new Rig(false)){
            var state=r.state(1);
            assertEquals(1.5f,state.x());assertEquals(-2f,state.y());assertEquals(11f,state.velocityX());assertEquals(22f,state.velocityY());
            assertEquals(270f,state.facing());assertEquals(270f,state.shieldFacing());assertEquals(-3f,state.angularVelocity());assertEquals(1f,state.hullFraction());
            assertEquals(CoopSharedCombatFrame.Side.FRIENDLY,state.side());assertFalse(state.shieldPresent());assertNull(state.propulsion());assertTrue(state.alive());
            assertEquals("guest",CoopBattleEntityId.fromWireKey(state.sourceEntityId()).playerId());assertEquals("slot-a",state.sourceSlotId());assertEquals("gun-a",state.sourceWeaponId());
            int start=r.calls.indexOf("getLocation");
            assertEquals(List.of("getLocation","getVelocity","getOwner","getFacing","getAngularVelocity","getHullLevel","isExpired","getSource","getWeapon","weapon.getSlot","weapon.getSlot","slot.getId","getWeapon","getWeapon","weapon.getSpec","weapon.getSpec","spec.getWeaponId"),r.calls.subList(start,r.calls.size()));
            r.owner="other";assertEquals("other",CoopBattleEntityId.fromWireKey(r.state(2).sourceEntityId()).playerId());
        }
    }
    @Test void missilePropulsionAndSpecFallbackMatchRecoverySnapshot(){
        try(var r=new Rig(true)){
            r.spec="";var normal=r.state(1);
            assertEquals("missile-hull-fallback",normal.specId());
            assertEquals(new CoopCombatAuthorityFrame.MissileVisual(65,true,false,4.25f),normal.propulsion());
            int origin=r.calls.lastIndexOf("spec.getWeaponId"),engine=r.calls.lastIndexOf("getEngineController");assertTrue(engine>origin);
            // Recovery deliberately uses projectile-spec directly, including empty fallback,
            // while normal capture has the separate native missile hull-spec fallback.
            r.spec="projectile-spec";normal=r.state(2);
            var pages=r.capture.recoveryPages(r.engine,"session","battle","host",2,1066,s->new CoopBattleEntityId(r.owner,"fleet-member:source-member").wireKey());
            assertEquals(1,pages.size());assertEquals(List.of(normal),pages.get(0).frame().entities());
        }
    }
    @Test void shortLivedObservationKeepsOriginWithoutAddingMissilePropulsion(){
        for(boolean missile:List.of(false,true))try(var r=new Rig(missile)){
            r.frame(1);r.capture.observeProjectiles(r.engine);r.shots.clear();r.missiles.clear();
            var remembered=r.state(2);assertEquals("guest",CoopBattleEntityId.fromWireKey(remembered.sourceEntityId()).playerId());assertEquals("gun-a",remembered.sourceWeaponId());
            assertNull(remembered.propulsion(),"observation retains its existing schema; only full capture/recovery samples propulsion");
            assertTrue(r.frame(10).entities().isEmpty(),"expired observation lifetime unchanged");
        }
    }
    @Test void missingSourcesWeaponsAndExceptionalNativeValuesKeepTheirFallbacks(){
        try(var r=new Rig(false)){
            r.noSource=true;r.noWeapon=true;r.throwMotion=true;r.facing=Float.NaN;r.hull=Float.POSITIVE_INFINITY;r.side=-1;
            var state=r.state(1);assertEquals(0f,state.x());assertEquals(0f,state.y());assertEquals(0f,state.facing());assertEquals(0f,state.hullFraction());
            assertEquals("",state.sourceEntityId());assertEquals("",state.sourceSlotId());assertEquals("",state.sourceWeaponId());assertEquals(CoopSharedCombatFrame.Side.NEUTRAL,state.side());
        }
        try(var r=new Rig(true)){
            r.noWeapon=true;r.throwPropulsion=true;r.side=1;
            var state=r.state(1);assertEquals("gun-a",state.sourceWeaponId());assertNull(state.propulsion());assertEquals(CoopSharedCombatFrame.Side.HOSTILE,state.side());
        }
    }
    @Test void mutatedVectorFailsBeforeAnyOriginGetterAndObservationRetainsLastGoodValue(){
        try(var r=new Rig(false)){
            var good=r.state(1);r.capture.observeProjectiles(r.engine);r.calls.clear();r.badVector=true;
            var failure=assertThrows(IllegalArgumentException.class,()->r.frame(2));assertEquals("x must be finite",failure.getMessage());assertFalse(r.calls.contains("getSource"));assertFalse(r.calls.contains("getWeapon"));
            // Reset finite input so the mutation happens during getVelocity again; observation
            // catches its failed sample without removing the last valid remembered state.
            r.location.x=1.5f;r.calls.clear();assertDoesNotThrow(()->r.capture.observeProjectiles(r.engine));assertFalse(r.calls.contains("getSource"));
            r.shots.clear();var retained=r.state(3);assertEquals(good,retained);
        }
    }
    @Test void weaponGetterFailureStillEscapesCaptureButIsIsolatedByObservation(){
        try(var r=new Rig(false)){
            r.frame(1);r.throwWeapon=true;r.calls.clear();assertThrows(IllegalStateException.class,()->r.frame(2));
            assertTrue(r.calls.indexOf("getWeapon")>r.calls.indexOf("isExpired"));
            assertDoesNotThrow(()->r.capture.observeProjectiles(r.engine));r.shots.clear();assertTrue(r.frame(3).entities().isEmpty());
        }
    }
}
