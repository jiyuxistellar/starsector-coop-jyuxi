package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.*;

/** Native pilot physics owns normal motion; authority corrections are bounded presentation adjustments. */
final class CoopCombatLocalMotion {
    static final long MAX_SAMPLE_AGE=350;
    static final float MAX_STEP_SECONDS=.04f;
    private static final class Track {
        long tick=Long.MIN_VALUE,at,simulation;
        float x,y,vx,vy;boolean correcting,movingSource;
    }
    private final Map<String,Track> tracks=new HashMap<>();
    private long nativeFrames,softCorrections,hardCorrections,reusedSamples,positionWrites;
    private float maximumStep;
    void forget(String id){tracks.remove(id);}
    boolean tracked(String id){return tracks.containsKey(id);}
    /** Seed a native-control handoff after the authority motion path consumed the current sample.
     * A normal mode switch is not a first-spawn/teleport; the next genuinely newer sample still corrects it.
     */
    void resume(CoopCombatSnapshotBuffer.MotionSample sample,long now){
        var state=sample.state();var track=tracks.computeIfAbsent(state.entityId(),k->new Track());
        track.tick=sample.tick();track.at=now;track.simulation=sample.simulationMillis();
        track.x=state.x();track.y=state.y();track.vx=state.velocityX();track.vy=state.velocityY();
        track.correcting=false;track.movingSource=false;
    }

    void baseline(Map<String,ShipAPI> bindings,long now,long simulation){for(var entry:tracks.entrySet()){var ship=bindings.get(entry.getKey());if(ship==null||ship.getLocation()==null)continue;var t=entry.getValue();t.tick=-1;t.at=now-16;t.simulation=simulation;t.x=ship.getLocation().x;t.y=ship.getLocation().y;t.vx=ship.getVelocity().x;t.vy=ship.getVelocity().y;t.correcting=false;}}
    void clear(){tracks.clear();nativeFrames=softCorrections=hardCorrections=reusedSamples=positionWrites=0;maximumStep=0;}
    void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,CoopCombatVisualMotion.Pose target,long now){
        apply(ship,sample,target,now,false,false,Float.NaN,0);
    }
    void applyContinuous(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,CoopCombatVisualMotion.Pose target,long now,boolean teleport,float forwardTravel){
        applyContinuous(ship,sample,target,now,teleport,forwardTravel,0);
    }
    void applyContinuous(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,CoopCombatVisualMotion.Pose target,long now,boolean teleport,float forwardTravel,float extraLead){
        apply(ship,sample,target,now,true,teleport,forwardTravel,extraLead);
    }
    private void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,CoopCombatVisualMotion.Pose target,long now,boolean continuous,boolean sourceTeleport,float forwardTravel,float extraLead){
        String id=sample.state().entityId();var track=tracks.computeIfAbsent(id,k->new Track());nativeFrames++;
        var state=sample.state();var at=ship.getLocation();boolean first=track.tick==Long.MIN_VALUE,fresh=sample.tick()>track.tick;
        // A repeated or old packet must never keep steering the local pilot toward a frozen target.
        if(!first&&(!fresh||now-sample.receivedAt()>MAX_SAMPLE_AGE)){
            reusedSamples++;track.correcting=false;track.at=now;return;
        }
        float dt=Math.max(0,Math.min(continuous?.12f:MAX_STEP_SECONDS,(now-track.at)/1000f));
        float timeScale=timeScale(ship);
        float sampleDt=Math.max(0,Math.min(1000,sample.simulationMillis()-track.simulation))/1000f;
        boolean teleport=continuous?sourceTeleport:fresh&&!first&&Math.hypot(state.x()-track.x-track.vx*sampleDt*timeScale,state.y()-track.y-track.vy*sampleDt*timeScale)>600;
        if(first||!Float.isFinite(at.x)||!Float.isFinite(at.y)||teleport){
            // A local native blink may already have happened. Confirmation never seizes velocity, turning or aim.
            double allowance=continuous&&!first?Math.max(8,Math.hypot(ship.getVelocity().x,ship.getVelocity().y)*.15*timeScale):0;
            if(first||!Float.isFinite(at.x)||!Float.isFinite(at.y)||Math.hypot(target.x()-at.x,target.y()-at.y)>allowance){at.set(target.x(),target.y());positionWrites++;}
            if(!continuous||first){ship.getVelocity().set(state.velocityX(),state.velocityY());ship.setFacing(target.facing());ship.setAngularVelocity(state.angularVelocity());}
            hardCorrections++;track.correcting=false;
        }else{
            if(!fresh)reusedSamples++;
            var velocity=ship.getVelocity();double speed=Math.hypot(velocity.x,velocity.y);
            if(fresh){double progress=(state.x()-track.x)*velocity.x+(state.y()-track.y)*velocity.y;
                track.movingSource=speed>20&&progress/speed>.1;}
            double dx=target.x()-at.x,dy=target.y()-at.y;
            // A bounded lead along current native velocity is expected while commands cross the network.
            // This is a presentation allowance, not an RTT measurement or a change to damage authority.
            if(speed>20&&track.movingSource){double ux=velocity.x/speed,uy=velocity.y/speed;
                double along=dx*ux+dy*uy,allowance=Math.max(12,Math.min(240,speed*(.15+extraLead)*timeScale));
                if(along<0){double ignored=Math.min(-along,allowance);dx+=ux*ignored;dy+=uy*ignored;}}
            double error=Math.hypot(dx,dy);
            if(fresh)track.correcting=error>6;
            if(track.correcting&&error>6&&dt>0){
                float blend=(float)(1-Math.exp(-dt/.12));double step=Math.min(error*blend,Math.min(2000,Math.max(120,error*9))*dt);
                double cx=dx/error*step,cy=dy/error*step;
                if(continuous&&Float.isFinite(forwardTravel)&&speed>1){double ux=velocity.x/speed,uy=velocity.y/speed,along=cx*ux+cy*uy;
                    if(along< -forwardTravel){cx+=(-forwardTravel-along)*ux;cy+=(-forwardTravel-along)*uy;}}
                at.x+=cx;at.y+=cy;softCorrections++;positionWrites++;maximumStep=Math.max(maximumStep,(float)Math.hypot(cx,cy));
            }else if(error<=6)track.correcting=false;
            // Do not rewrite native velocity to an older remote sample while a pilot is controlling it.
            float angle=((target.facing()-ship.getFacing())%360+540)%360-180;
            float angularAllowance=Math.max(8,Math.min(45,Math.abs(ship.getAngularVelocity())*.15f));
            // Tolerate only a trailing authority angle during a native turn.
            if (extraLead > 0 && angle * ship.getAngularVelocity() < 0)
                angularAllowance = Math.min(55, angularAllowance + Math.abs(ship.getAngularVelocity()) * extraLead);
            if(fresh&&Math.abs(angle)>angularAllowance&&dt>0){float change=angle*(float)(1-Math.exp(-dt/.15));change=Math.max(-80*dt,Math.min(80*dt,change));ship.setFacing(ship.getFacing()+change);}
        }
        track.tick=sample.tick();track.at=now;track.simulation=sample.simulationMillis();track.x=state.x();track.y=state.y();track.vx=state.velocityX();track.vy=state.velocityY();
    }
    static float timeScale(ShipAPI ship){try{var stats=ship.getMutableStats();var time=stats==null?null:stats.getTimeMult();float value=time==null?1:time.getModifiedValue();return Float.isFinite(value)&&value>0?Math.min(10,value):1;}catch(RuntimeException|LinkageError ex){return 1;}}
    String statistics(){return "nativePilotFrames="+nativeFrames+" nativePilotSoftCorrections="+softCorrections+" nativePilotHardCorrections="+hardCorrections+" nativePoseWrites="+positionWrites+" reusedMotionSamples="+reusedSamples+" maximumLocalCorrectionStep="+(int)maximumStep;}
}
