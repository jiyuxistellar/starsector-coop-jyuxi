package coop.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.IdentityHashMap;

/** Per-replica presentation compensation. Observes native time; never advances the engine or changes timeMult. */
final class CoopCombatPresentationClock {
    private static final class Track {long at;double nativeSeconds;float x,y;boolean manual;}
    private final IdentityHashMap<ShipAPI,Track> tracks=new IdentityHashMap<>();
    private long adjustments,reanchors;private double peak;
    /** Returns this frame's forward display travel, or NaN when actual native integration is unavailable. */
    float compensate(ShipAPI ship,long now,double total,boolean available,double rate,float scale,
                     boolean paused,boolean fresh,boolean manual,boolean teleport){
        var p=ship.getLocation();var v=ship.getVelocity();
        if(!available||!Double.isFinite(total)||total<0||p==null||v==null){tracks.remove(ship);return Float.NaN;}
        var old=tracks.get(ship);
        if(old==null){if(tracks.size()>=4096)return Float.NaN;old=new Track();old.at=now;old.nativeSeconds=total;old.x=p.x;old.y=p.y;old.manual=manual;tracks.put(ship,old);reanchors++;return Float.NaN;}
        long wall=now-old.at;double nativeDelta=total-old.nativeSeconds;
        if(wall<0){tracks.remove(ship);reanchors++;return Float.NaN;}
        boolean valid=wall>0&&wall<=250&&nativeDelta>0&&nativeDelta<=2&&manual==old.manual
                &&Double.isFinite(rate)&&rate>=0&&rate<=4&&Float.isFinite(scale)&&scale>0&&scale<=10;
        if(valid&&!paused&&fresh&&!teleport){
            // Native MAX_STEP may truncate a slow render frame; fast-time ship steps are already in nativeDelta.
            double seconds=Math.min(.12,wall/1000.0)*rate*scale-nativeDelta;
            double dx=v.x*seconds,dy=v.y*seconds,length=Math.hypot(dx,dy),limit=2000*Math.min(.12,wall/1000.0);
            if(length>limit){dx*=limit/length;dy*=limit/length;}
            double turn=ship.getAngularVelocity()*seconds;
            if(Double.isFinite(dx)&&Double.isFinite(dy)&&Double.isFinite(turn)){
                if(Math.hypot(dx,dy)>.0001||Math.abs(turn)>.0001){p.translate((float)dx,(float)dy);ship.setFacing(ship.getFacing()+(float)Math.max(-45,Math.min(45,turn)));adjustments++;peak=Math.max(peak,Math.hypot(dx,dy));}
            }
        }else if(!valid)reanchors++;
        float forward=Float.NaN;double speed=Math.hypot(v.x,v.y);
        if(valid&&!paused&&!teleport&&speed>1)forward=(float)Math.max(0,((p.x-old.x)*v.x+(p.y-old.y)*v.y)/speed);
        old.at=now;old.nativeSeconds=total;old.manual=manual;
        return forward;
    }
    void displayed(ShipAPI ship){var t=tracks.get(ship);if(t!=null&&ship.getLocation()!=null){t.x=ship.getLocation().x;t.y=ship.getLocation().y;}}
    void forget(ShipAPI ship){tracks.remove(ship);}
    void reanchor(){tracks.clear();}
    String statistics(){return "visualClockAdjustments="+adjustments+" visualClockReanchors="+reanchors+" visualClockPeakStep="+(int)peak;}
}
