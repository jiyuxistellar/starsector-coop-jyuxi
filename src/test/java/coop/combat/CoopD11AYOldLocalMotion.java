package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.*;

/** Native pilot movement prediction only. Never accepts client health, hits or rewards. */
final class CoopD11AYOldLocalMotion {
    static final long MAX_SAMPLE_AGE=350;
    private static final class Track {long tick=Long.MIN_VALUE,at,simulation;float x,y,vx,vy;}
    private final Map<String,Track> tracks=new HashMap<>();
    private long nativeFrames,softCorrections,hardCorrections;
    void forget(String id){tracks.remove(id);}
    void clear(){tracks.clear();nativeFrames=softCorrections=hardCorrections=0;}
    void apply(ShipAPI ship,CoopCombatSnapshotBuffer.MotionSample sample,
               CoopCombatVisualMotion.Pose target,long now){
        String id=sample.state().entityId();var track=tracks.computeIfAbsent(id,k->new Track());
        nativeFrames++;
        // The physics engine owns intervening frames. Repeatedly writing a network pose would
        // erase the acceleration just simulated by native controls, even with a smooth target.
        if(track.tick==sample.tick())return;
        var state=sample.state();var at=ship.getLocation();
        double error=Math.hypot(target.x()-at.x,target.y()-at.y);
        boolean first=track.tick==Long.MIN_VALUE;
        float dt=Math.max(0,Math.min(100,now-track.at))/1000f;
        double speed=Math.hypot(state.velocityX(),state.velocityY());
        double tolerance=Math.max(6,Math.min(48,speed*.08));
        float sampleDt=Math.max(0,Math.min(1000,sample.simulationMillis()-track.simulation))/1000f;
        boolean teleport=!first&&Math.hypot(state.x()-track.x-track.vx*sampleDt,state.y()-track.y-track.vy*sampleDt)>600;
        boolean hard=first||!Float.isFinite(at.x)||!Float.isFinite(at.y)||teleport;
        if(hard){
            at.set(target.x(),target.y());ship.getVelocity().set(state.velocityX(),state.velocityY());
            ship.setFacing(target.facing());ship.setAngularVelocity(state.angularVelocity());hardCorrections++;
        }else{
            float blend=(float)(1-Math.exp(-dt/.12));
            if(error>tolerance){at.x+=(target.x()-at.x)*blend;at.y+=(target.y()-at.y)*blend;
                var v=ship.getVelocity();v.x+=(state.velocityX()-v.x)*blend;v.y+=(state.velocityY()-v.y)*blend;softCorrections++;}
            float angle=((target.facing()-ship.getFacing()+540)%360)-180;
            if(Math.abs(angle)>8){ship.setFacing(ship.getFacing()+angle*blend);
                ship.setAngularVelocity(ship.getAngularVelocity()+(state.angularVelocity()-ship.getAngularVelocity())*blend);}
        }
        track.tick=sample.tick();track.at=now;track.simulation=sample.simulationMillis();track.x=state.x();track.y=state.y();track.vx=state.velocityX();track.vy=state.velocityY();
    }
    String statistics(){return "nativePilotFrames="+nativeFrames+" nativePilotSoftCorrections="+softCorrections+" nativePilotHardCorrections="+hardCorrections;}
}
