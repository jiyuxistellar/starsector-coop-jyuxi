package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;

/** Packet-driven remote motion. No render-clock pose sampling or repeated position writes. */
final class CoopD11BBOldRemoteMotion {
    static final long MAX_NATIVE_AGE=350;
    private long tick=Long.MIN_VALUE,updates,nativeFrames,stops;
    private boolean stopped;
    void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now) {
        var state=sample==null?fallback:sample.state();
        long next=sample==null?revision:sample.tick();
        if(next>tick){
            ship.getLocation().set(state.x(),state.y());
            ship.getVelocity().set(state.velocityX(),state.velocityY());
            ship.setFacing(state.facing());ship.setAngularVelocity(state.angularVelocity());
            tick=next;stopped=false;updates++;
        } else nativeFrames++;
        // Bound missing-packet drift; freeze once, resume only on a fresh entity revision.
        if(!stopped&&sample!=null&&now>=sample.receivedAt()&&now-sample.receivedAt()>MAX_NATIVE_AGE){
            ship.getVelocity().set(0,0);ship.setAngularVelocity(0);stopped=true;stops++;
        }
    }
    static float weaponAngle(float networkAngle,float networkFacing,float nativeFacing){
        return ((networkAngle-networkFacing+nativeFacing)%360+360)%360;
    }
    long updates(){return updates;}
    long nativeFrames(){return nativeFrames;}
    long stops(){return stops;}
}
