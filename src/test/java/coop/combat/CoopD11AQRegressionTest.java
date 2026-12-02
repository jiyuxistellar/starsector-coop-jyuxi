package coop.combat;

import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;

class CoopD11AQRegressionTest {
    static final String TARGET=new CoopBattleEntityId("host","fleet-member:target").wireKey();
    static CoopCombatNativeRuntime.State state(boolean overloaded,float time,boolean aim){var s=CoopD11APRegressionTest.nativeState();return new CoopCombatNativeRuntime.State(s.thrust(),s.flamedOut(),s.systemId(),s.cooldown(),s.ammo(),s.reload(),s.phaseCooldown(),s.phaseAmmo(),s.engines(),s.weapons(),new CoopCombatNativeRuntime.Flux(overloaded,time),new CoopCombatNativeRuntime.Target(aim,30,40,TARGET));}
    static class Fixture {
        boolean overloaded,venting;final Vector2f mouse=new Vector2f(1,2);ShipAPI lock;Map<String,Object> writes=new LinkedHashMap<>();
        ShipAPI enemy=api(ShipAPI.class,(m,a)->m.equals("isAlive")?true:null);
        FluxTrackerAPI flux=api(FluxTrackerAPI.class,(m,a)->switch(m){
            case "isOverloaded"->overloaded;case "isVenting"->venting;
            case "forceOverload"->{overloaded=true;writes.put(m,a[0]);yield null;}
            case "stopVenting"->{venting=false;writes.put(m,true);yield null;}
            case "stopOverload"->{overloaded=false;writes.put(m,true);yield null;}
            case "setOverloadDuration","setOverloadProgress"->{writes.put(m,a[0]);yield null;}
            default->null;
        });
        ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getMouseTarget"->mouse;case "getFluxTracker"->flux;case "getShipTarget"->lock;case "setShipTarget"->{lock=(ShipAPI)a[0];yield null;}case "useSystem","giveCommand","setShipAI"->throw new AssertionError("duplicate gameplay command: "+m);default->null;});
    }
    @Test void allAngleCodesAndFlagsMatchDonorBitLayout(){for(int q=0;q<16384;q++)for(int flags=0;flags<4;flags++){float a=q*360f/16384f;int packed=CoopCombatWeaponBits.pack(a,(flags&1)!=0,(flags&2)!=0);assertEquals((q<<2)|flags,packed);assertEquals(a,CoopCombatWeaponBits.angle(packed));assertEquals((flags&1)!=0,CoopCombatWeaponBits.disabled(packed));assertEquals((flags&2)!=0,CoopCombatWeaponBits.firing(packed));}}
    @Test void rotationErrorIsLessThanOneQuantizationStep(){for(float a=-1080;a<=1080;a+=.137f){float back=CoopCombatWeaponBits.angle(CoopCombatWeaponBits.pack(a,false,false));float expected=((a%360)+360)%360;float error=Math.abs(((back-expected+540)%360)-180);assertTrue(error<=360f/16384f+.0001f);}}
    @Test void negativeAnglesAndFullTurnsNormalize(){assertEquals(0,CoopCombatWeaponBits.pack(360,false,false));assertEquals(0,CoopCombatWeaponBits.pack(-720,false,false));assertEquals(270,CoopCombatWeaponBits.angle(CoopCombatWeaponBits.pack(-90,false,false)));}
    @Test void nonFiniteAnglesFailClosed(){assertThrows(IllegalArgumentException.class,()->CoopCombatWeaponBits.pack(Float.NaN,false,false));assertThrows(IllegalArgumentException.class,()->CoopCombatWeaponBits.pack(Float.POSITIVE_INFINITY,false,false));}
    @Test void overloadEntryStopsVentingAndUsesFiniteAuthorityTime(){var f=new Fixture();f.venting=true;CoopCombatNativeRuntime.apply(f.ship,state(true,3,false));assertFalse(f.venting);assertTrue(f.overloaded);assertEquals(3f,f.writes.get("forceOverload"));}
    @Test void alreadyOverloadedRefreshDoesNotRetriggerEntry(){var f=new Fixture();f.overloaded=true;CoopCombatNativeRuntime.apply(f.ship,state(true,2,false));assertFalse(f.writes.containsKey("forceOverload"));assertEquals(2f,f.writes.get("setOverloadDuration"));assertEquals(0f,f.writes.get("setOverloadProgress"));}
    @Test void normalStateStopsOldOverload(){var f=new Fixture();f.overloaded=true;CoopCombatNativeRuntime.apply(f.ship,state(false,0,false));assertFalse(f.overloaded);assertEquals(true,f.writes.get("stopOverload"));}
    @Test void idleStateDoesNotRepeatedlyStopOverload(){var f=new Fixture();CoopCombatNativeRuntime.apply(f.ship,state(false,0,false));assertFalse(f.writes.containsKey("stopOverload"));}
    @Test void invalidOverloadTimeIsRejected(){assertThrows(IllegalArgumentException.class,()->state(true,Float.MAX_VALUE,false));assertThrows(IllegalArgumentException.class,()->state(true,-1,false));assertThrows(IllegalArgumentException.class,()->state(true,Float.NaN,false));}
    @Test void remoteAimAndLockResolveToLocalMirror(){var f=new Fixture();CoopCombatNativeRuntime.apply(f.ship,state(false,0,true),id->id.equals(TARGET)?f.enemy:null,true);assertEquals(new Vector2f(30,40),f.mouse);assertSame(f.enemy,f.lock);}
    @Test void localPilotAimAndLockAreNeverOverwritten(){var f=new Fixture();f.lock=f.enemy;CoopCombatNativeRuntime.apply(f.ship,state(false,0,true),id->null,false);assertEquals(new Vector2f(1,2),f.mouse);assertSame(f.enemy,f.lock);}
    @Test void missingTargetCanResolveOnLaterApplication(){var f=new Fixture();var s=state(false,0,true);CoopCombatNativeRuntime.apply(f.ship,s,id->null,true);assertNull(f.lock);CoopCombatNativeRuntime.apply(f.ship,s,id->f.enemy,true);assertSame(f.enemy,f.lock);}
    @Test void authorityClearRemovesOnlyRemoteLock(){var f=new Fixture();f.lock=f.enemy;var s=state(false,0,false);s=new CoopCombatNativeRuntime.State(s.thrust(),s.flamedOut(),s.systemId(),s.cooldown(),s.ammo(),s.reload(),s.phaseCooldown(),s.phaseAmmo(),s.engines(),s.weapons(),s.flux(),CoopCombatNativeRuntime.NO_TARGET);CoopCombatNativeRuntime.apply(f.ship,s,id->f.enemy,true);assertNull(f.lock);assertEquals(new Vector2f(1,2),f.mouse);}
    @Test void invalidTargetCoordinatesOrIdentityFailClosed(){assertThrows(IllegalArgumentException.class,()->new CoopCombatNativeRuntime.Target(true,Float.NaN,0,""));assertThrows(IllegalArgumentException.class,()->new CoopCombatNativeRuntime.Target(true,0,0,"bad-id"));}
    @Test void newNativeChannelsRoundTripThroughRealStream(){var s=state(true,3.5f,true);var frame=CoopD11APRegressionTest.fixture(1);var sender=CoopD11APRegressionTest.sender();var receiver=CoopD11APRegressionTest.receiver();CoopD11APRegressionTest.deliver(receiver,sender.encode(frame,Map.of(frame.entities().get(0).entityId(),s),1100),1100);assertEquals(s,receiver.nativeStates().get(frame.entities().get(0).entityId()));}
    @Test void captureReadsNativeFluxAimAndNamespacedTarget(){var f=new Fixture();f.overloaded=true;f.lock=f.enemy;var ship=api(ShipAPI.class,(m,a)->switch(m){case "getMouseTarget"->f.mouse;case "getShipTarget"->f.enemy;case "getFluxTracker"->api(FluxTrackerAPI.class,(n,b)->n.equals("isOverloaded")?true:n.equals("getOverloadTimeRemaining")?4.5f:null);default->null;});var s=CoopCombatNativeRuntime.capture(ship,t->TARGET);assertEquals(new CoopCombatNativeRuntime.Flux(true,4.5f),s.flux());assertEquals(new CoopCombatNativeRuntime.Target(true,1,2,TARGET),s.target());}
    @Test void captureCapsUnboundedDonorStyleOverload(){var ship=api(ShipAPI.class,(m,a)->m.equals("getFluxTracker")?api(FluxTrackerAPI.class,(n,b)->n.equals("isOverloaded")?true:n.equals("getOverloadTimeRemaining")?Float.MAX_VALUE:null):null);assertEquals(3600f,CoopCombatNativeRuntime.capture(ship).flux().remaining());}
    @Test void legacyNativeStateHelperUsesNeutralNewChannels(){var s=CoopD11APRegressionTest.nativeState();assertEquals(CoopCombatNativeRuntime.NORMAL,s.flux());assertEquals(CoopCombatNativeRuntime.NO_TARGET,s.target());}
    static WeaponAPI weapon(int burst,boolean firing,boolean inBurst){var spec=api(com.fs.starfarer.api.loading.WeaponSpecAPI.class,(m,a)->m.equals("getBurstSize")?burst:null);return api(WeaponAPI.class,(m,a)->switch(m){case "getSpec"->spec;case "isFiring"->firing;case "isInBurst"->inBurst;default->null;});}
    @Test void burstWeaponKeepsActiveFlagBetweenIndividualShots(){assertTrue(CoopCombatWeaponBits.active(weapon(3,false,true)));}
    @Test void completedBurstDoesNotRemainActive(){assertFalse(CoopCombatWeaponBits.active(weapon(3,true,false)));}
    @Test void ordinaryWeaponUsesFiringFlag(){assertTrue(CoopCombatWeaponBits.active(weapon(1,true,false)));assertFalse(CoopCombatWeaponBits.active(weapon(1,false,true)));}
    @Test void missingWeaponSpecFallsBackToFiringFlag(){assertTrue(CoopCombatWeaponBits.active(api(WeaponAPI.class,(m,a)->m.equals("isFiring")?true:null)));}

}
