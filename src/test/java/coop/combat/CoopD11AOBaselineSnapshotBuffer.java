package coop.combat;
import java.util.*;
/** Bounded simulation-time interpolation. Arrival jitter never becomes projectile velocity. */
final class CoopD11AOBaselineSnapshotBuffer {
    private record Entry(CoopCombatAuthorityFrame frame,long at,Map<String,CoopCombatAuthorityFrame.EntityState> entities){}
    private final ArrayDeque<Entry> frames=new ArrayDeque<>();
    private double rate=1,delay=DELAY,cursor;
    private long sampledAt=Long.MIN_VALUE,sampledTick=-1,resyncs;
    private boolean cursorReady;
    double rate(){return rate;}
    double delay(){return delay;}
    long resyncs(){return resyncs;}
    String statistics(){return "bufferFrames="+frames.size()+" playbackRate="+String.format(java.util.Locale.ROOT,"%.3f",rate)+" renderDelayMs="+(int)delay+" clockResyncs="+resyncs;}
    private long newestTick=-1;
    static final long DELAY=120,EXTRAPOLATE=60;
    boolean offer(CoopCombatAuthorityFrame frame,long at){
        if(frame.authorityTick()<=newestTick)return false;
        newestTick=frame.authorityTick();
        if(at<0)at=frame.simulationMillis();
        var map=new HashMap<String,CoopCombatAuthorityFrame.EntityState>();for(var s:frame.entities())map.put(s.entityId(),s);
        frames.addLast(new Entry(frame,at,map));while(frames.size()>8)frames.removeFirst();
        if(frames.size()>1){
            var first=frames.peekFirst();var last=frames.peekLast();long span=last.at-first.at;
            double sourceSpan=last.frame.authorityMillis()>=0&&first.frame.authorityMillis()>=0?(double)last.frame.authorityMillis()-first.frame.authorityMillis():span;
            if(sourceSpan>0)rate=Math.max(0,Math.min(4,(double)(last.frame.simulationMillis()-first.frame.simulationMillis())/sourceSpan));
            if(span>0){
                double mean=(double)span/(frames.size()-1),deviation=0;Entry previous=null;
                for(var e:frames){if(previous!=null)deviation+=Math.abs((e.at-previous.at)-mean);previous=e;}
                delay=Math.max(DELAY,Math.min(220,mean+2*deviation/(frames.size()-1)));
            }
        }
        return true;
    }
    CoopCombatAuthorityFrame display(long now){
        if(frames.isEmpty())return null;
        double time=renderTime(now);Entry selected=frames.peekFirst();
        for(var e:frames){if(e.frame.simulationMillis()>time)break;selected=e;}
        return selected.frame;
    }
    private double renderTime(long now){
        var latest=frames.peekLast();if(latest==null)return 0;
        if(sampledAt==now&&sampledTick==newestTick)return cursor;
        double desired=latest.frame.simulationMillis()+(Math.max(0,Math.min(delay+EXTRAPOLATE,now-latest.at))-delay)*rate;
        desired=Math.max(frames.peekFirst().frame.simulationMillis(),Math.min(latest.frame.simulationMillis()+EXTRAPOLATE,desired));
        long dt=sampledAt==Long.MIN_VALUE?0:Math.max(0,now-sampledAt);
        if(!cursorReady||dt>500||Math.abs(desired-cursor)>500){if(cursorReady)resyncs++;cursor=desired;cursorReady=true;}
        else if(desired>cursor){double step=dt*rate;double correction=Math.max(-step*.2,Math.min(step*.2,desired-cursor-step));cursor=Math.min(desired,cursor+Math.max(0,step+correction));}
        // Never rewind on ordinary arrival jitter, and never remain behind retained history.
        cursor=Math.max(cursor,frames.peekFirst().frame.simulationMillis());
        sampledAt=now;sampledTick=newestTick;return cursor;
    }
    long receivedAt(CoopCombatAuthorityFrame frame){for(var e:frames)if(e.frame==frame)return e.at;return -1;}
    CoopCombatVisualMotion.Pose pose(CoopCombatAuthorityFrame.EntityState state,long now,boolean local){
        var newest=frames.peekLast();
        double time=local&&newest!=null?newest.frame.simulationMillis()+Math.min(EXTRAPOLATE,Math.max(0,now-newest.at)*rate):renderTime(now);Entry left=null,right=null;
        for(var e:frames){if(e.frame.simulationMillis()<=time)left=e;else{right=e;break;}}
        if(left==null)left=frames.peekFirst();
        if(left==null)return new CoopCombatVisualMotion.Pose(state.x(),state.y(),state.facing());
        var a=left.entities.get(state.entityId());if(a==null)return new CoopCombatVisualMotion.Pose(state.x(),state.y(),state.facing());
        var b=right==null?null:right.entities.get(state.entityId());
        long span=right==null?0:right.frame.simulationMillis()-left.frame.simulationMillis();
        if(!local&&b!=null&&span>0&&span<=500&&a.alive()&&b.alive()&&Math.hypot(b.x()-a.x(),b.y()-a.y())<1500){
            float t=(float)Math.max(0,Math.min(1,(time-left.frame.simulationMillis())/span));
            float angle=((b.facing()-a.facing()+540)%360)-180;
            return new CoopCombatVisualMotion.Pose(a.x()+(b.x()-a.x())*t,a.y()+(b.y()-a.y())*t,a.facing()+angle*t);
        }
        float dt=(float)Math.max(0,Math.min(EXTRAPOLATE,time-left.frame.simulationMillis()))/1000f;
        return new CoopCombatVisualMotion.Pose(a.x()+a.velocityX()*dt,a.y()+a.velocityY()*dt,a.facing()+a.angularVelocity()*dt);
    }
    CoopCombatAuthorityFrame latest(){return frames.isEmpty()?null:frames.peekLast().frame;}
    int size(){return frames.size();}
    void clear(){frames.clear();newestTick=-1;rate=1;delay=DELAY;cursorReady=false;sampledAt=Long.MIN_VALUE;sampledTick=-1;resyncs=0;}
}
