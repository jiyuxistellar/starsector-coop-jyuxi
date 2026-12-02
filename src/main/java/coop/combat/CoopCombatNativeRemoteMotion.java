package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;

/** Native integration between packets, with a finite presentation correction budget.
 * Packet age is NOT connection state. Session teardown remains the bridge's responsibility.
 */
final class CoopCombatNativeRemoteMotion {
    static final float HARD_RESET_DISTANCE=600;
    private long tick=Long.MIN_VALUE,updates,nativeFrames,lastAt,hardResets,corrections;
    private double maximumOffset;
    private float offsetX,offsetY,offsetAngle;
    private CoopCombatSnapshotBuffer.MotionSample previousAuthority;
    private boolean baselinePending;
    void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now) {
        apply(ship,sample,fallback,revision,now,null,1);
    }
    void applyProjected(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,double sourceRate){
        applyProjected(ship,sample,fallback,revision,now,sourceRate,false);
    }
    void applyProjected(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,double sourceRate,boolean paused){
        long next=sample==null?revision:sample.tick();
        float scale=sample!=null&&next>tick?CoopCombatLocalMotion.timeScale(ship):1;
        var projected=sample!=null&&next>tick?project(sample,fallback,now,paused?0:sourceRate,scale):null;
        apply(ship,sample,fallback,revision,now,projected,scale,paused);
    }
    void applyContinuous(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
            CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,double sourceRate,boolean paused,
            boolean teleport,float forwardTravel){
        applyContinuous(ship,sample,fallback,revision,now,sourceRate,paused,teleport,forwardTravel,0);
    }
    void applyContinuous(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
            CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,double sourceRate,boolean paused,
            boolean teleport,float forwardTravel,float extraBlendSeconds){
        long next=sample==null?revision:sample.tick();float scale=CoopCombatLocalMotion.timeScale(ship);
        var projected=sample!=null&&next>tick?project(sample,fallback,now,paused?0:sourceRate,scale):null;
        apply(ship,sample,fallback,revision,now,projected,scale,paused,true,teleport,forwardTravel,extraBlendSeconds);
    }
    /** Presentation projection is supplied only by the replica's validated per-entity clock.
     * Legacy callers retain their raw-pose/distance reset contract. */
    void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,
               CoopCombatVisualMotion.Pose projected,float timeScale) {
        apply(ship,sample,fallback,revision,now,projected,timeScale,false);
    }
    private void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,
               CoopCombatVisualMotion.Pose projected,float timeScale,boolean paused) {
        apply(ship,sample,fallback,revision,now,projected,timeScale,paused,false,false,Float.NaN,0);
    }
    private void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatAuthorityFrame.EntityState fallback,long revision,long now,
               CoopCombatVisualMotion.Pose projected,float timeScale,boolean paused,boolean continuous,boolean teleport,float forwardTravel,float extraBlendSeconds) {
        var state=sample==null?fallback:sample.state();
        long next=sample==null?revision:sample.tick();
        boolean first=tick==Long.MIN_VALUE;
        float dt=first||paused?0:Math.max(0,Math.min(continuous?.12f:.04f,(now-lastAt)/1000f));
        if(next>tick){
            var target=projected==null?new CoopCombatVisualMotion.Pose(state.x(),state.y(),state.facing()):projected;
            float dx=target.x()-ship.getLocation().x,dy=target.y()-ship.getLocation().y;
            double distance=Math.hypot(dx,dy);
            if(!first&&Double.isFinite(distance))maximumOffset=Math.max(maximumOffset,distance);
            boolean discontinuity=continuous?teleport:projected==null?distance>HARD_RESET_DISTANCE
                    :baselinePending&&distance>HARD_RESET_DISTANCE||authorityDiscontinuity(sample,timeScale);
            if(first||!Float.isFinite(dx)||!Float.isFinite(dy)||discontinuity){
                if(!first)hardResets++;
                ship.getLocation().set(target.x(),target.y());ship.setFacing(target.facing());
                offsetX=offsetY=offsetAngle=0;
            }else{
                if(distance>.01)corrections++;
                // Replace the residual; never add another packet's error to existing correction debt.
                offsetX=dx;offsetY=dy;
                offsetAngle=((target.facing()-ship.getFacing())%360+540)%360-180;
            }
            ship.getVelocity().set(state.velocityX(),state.velocityY());
            ship.setAngularVelocity(state.angularVelocity());
            previousAuthority=sample;baselinePending=false;tick=next;updates++;
        }else nativeFrames++;
        if(dt>0){
            float blend=(float)(1-Math.exp(-dt/(.18 + extraBlendSeconds)));
            float cx=offsetX*blend,cy=offsetY*blend;
            double length=Math.hypot(cx,cy),limit=2000*dt;
            if(length>limit){cx*=limit/length;cy*=limit/length;}
            var v=ship.getVelocity();double speed=Math.hypot(v.x,v.y);
            // A correction may slow forward travel, but must not reverse it to chase an older packet.
            if(speed>1){double ux=v.x/speed,uy=v.y/speed,along=cx*ux+cy*uy;
                double minimum=continuous&&Float.isFinite(forwardTravel)?-forwardTravel:-speed*dt*.5;
                if(along<minimum){cx+=(minimum-along)*ux;cy+=(minimum-along)*uy;}}
            if(cx!=0||cy!=0)ship.getLocation().translate(cx,cy);
            offsetX-=cx;offsetY-=cy;
            float turn=Math.max(-80*dt,Math.min(80*dt,offsetAngle*blend));
            if(turn!=0)ship.setFacing(ship.getFacing()+turn);
            offsetAngle-=turn;
            if(Math.hypot(offsetX,offsetY)<.01){offsetX=offsetY=0;}
        }
        lastAt=Math.max(lastAt,now);
    }
    private boolean authorityDiscontinuity(CoopCombatSnapshotBuffer.MotionSample sample,float timeScale){
        if(sample==null||previousAuthority==null)return false;
        var a=previousAuthority.state();var b=sample.state();
        if(!a.entityId().equals(b.entityId())||a.kind()!=b.kind()||!a.ownerPlayerId().equals(b.ownerPlayerId()))return true;
        long gap=sample.simulationMillis()-previousAuthority.simulationMillis();
        // A long missing interval is ambiguous. Correct boundedly instead of calling local drift a teleport.
        if(gap<0||gap>1000)return false;
        double seconds=gap/1000.0*timeScale;
        return Math.hypot(b.x()-a.x()-a.velocityX()*seconds,b.y()-a.y()-a.velocityY()*seconds)>HARD_RESET_DISTANCE;
    }
    static CoopCombatVisualMotion.Pose project(CoopCombatSnapshotBuffer.MotionSample sample,
            CoopCombatAuthorityFrame.EntityState fallback,long now,double sourceRate,float timeScale){
        var state=sample==null?fallback:sample.state();
        double rate=Double.isFinite(sourceRate)?Math.max(0,Math.min(4,sourceRate)):0;
        double scale=Float.isFinite(timeScale)?Math.max(0,Math.min(10,timeScale)):1;
        double age=sample==null||sample.receivedAt()<0?0:Math.min(120,Math.max(0,now-sample.receivedAt()))/1000.0;
        float seconds=(float)Math.min(.12,age*rate*scale);
        return new CoopCombatVisualMotion.Pose(state.x()+state.velocityX()*seconds,state.y()+state.velocityY()*seconds,
                state.facing()+state.angularVelocity()*seconds);
    }
    void baseline(long now){tick=-1;lastAt=now-16;offsetX=offsetY=offsetAngle=0;previousAuthority=null;baselinePending=true;}
    static float weaponAngle(float networkAngle,float networkFacing,float nativeFacing){
        return ((networkAngle-networkFacing+nativeFacing)%360+360)%360;
    }
    long updates(){return updates;}
    long nativeFrames(){return nativeFrames;}
    long hardResets(){return hardResets;}
    long corrections(){return corrections;}
    double maximumOffset(){return maximumOffset;}
    // Retain the diagnostic field for log compatibility; missing packets never force a stop here.
    long stops(){return 0;}
}
