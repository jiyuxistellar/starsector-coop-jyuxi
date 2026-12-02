package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;

/** Keep native HUD inputs in the native engine's units, including its delayed stat cache.
 * This changes replica presentation only; authority damage/results and wire values are untouched. */
final class CoopCombatHudValues {
    record Capacity(float hull,float flux) { }
    static float capacity(float value){return Float.isFinite(value)&&value>0?value:0;}
    static Capacity capacity(ShipAPI ship){
        var tracker=ship.getFluxTracker();
        float shipFlux=capacity(ship.getMaxFlux()),trackerFlux=capacity(tracker==null?shipFlux:tracker.getMaxFlux());
        return new Capacity(capacity(ship.getMaxHitpoints()),Math.min(shipFlux,trackerFlux));
    }
    static float value(float raw,float remoteCap,float localCap){
        if(!Float.isFinite(raw)||raw<=0||localCap<=0)return 0;
        return remoteCap>0?CoopCombatNativeRuntime.clamp(raw/remoteCap)*localCap:Math.min(raw,localCap);
    }
    static void apply(ShipAPI ship,CoopCombatAuthorityFrame.EntityState state,
                      CoopCombatAuthorityFrame.ShipState detail,CoopCombatNativeRuntime.State runtime,Capacity caps){
        var limits=runtime==null?CoopCombatNativeRuntime.NO_LIMITS:runtime.limits();
        ship.setHitpoints(detail==null?caps.hull()*state.hullFraction():value(detail.hitpoints(),limits.hull(),caps.hull()));
        var tracker=ship.getFluxTracker();if(tracker==null)return;
        float current=detail==null?caps.flux()*state.fluxLevel():value(detail.currentFlux(),limits.flux(),caps.flux());
        float hard=detail==null?Math.min(capacity(tracker.getHardFlux()),current):Math.min(current,value(detail.hardFlux(),limits.flux(),caps.flux()));
        tracker.setHardFlux(0);tracker.setCurrFlux(current);tracker.setHardFlux(hard);
    }
    static float cooldown(float remaining,float maximum){
        if(!Float.isFinite(remaining)||remaining<0)return 0;
        // A few third-party systems report no total until initialized; retain finite legacy time.
        return Float.isFinite(maximum)&&maximum>0?Math.min(remaining,maximum):remaining;
    }
    static int ammo(int count,int maximum){return Math.max(0,maximum>0?Math.min(count,maximum):count);}
    private CoopCombatHudValues() { }
}
