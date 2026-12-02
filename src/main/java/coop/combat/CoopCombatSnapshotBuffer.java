package coop.combat;
import java.util.*;
/** Bounded simulation-time interpolation. Arrival jitter never becomes projectile velocity. */
final class CoopCombatSnapshotBuffer {
    /** Actual sample time for one independently arriving entity, never the newest batch's time. */
    record MotionSample(CoopCombatAuthorityFrame.EntityState state,long tick,long simulationMillis,long receivedAt) { }
    private final Map<String,ArrayDeque<MotionSample>> motion=new LinkedHashMap<>();
    private static final class Correction {
        long tick=Long.MIN_VALUE,at,lastAt;boolean local;
        float x,y,angle,vx,vy,angular;CoopCombatVisualMotion.Pose last;
    }
    private final Map<String,Correction> corrections=new HashMap<>();
    private record Entry(CoopCombatAuthorityFrame frame,long at,Map<String,CoopCombatAuthorityFrame.EntityState> entities,Map<String,Map<String,CoopCombatAuthorityFrame.WeaponState>> weapons){}
    private final ArrayDeque<Entry> frames=new ArrayDeque<>();
    private double rate=1,delay=DELAY,cursor,movingRate=1,movingDelay=DELAY;
    private record ClockSample(long simulation,long wall,long at){}
    private final ArrayDeque<ClockSample> clockSamples=new ArrayDeque<>();
    private long clockSimulation=Long.MIN_VALUE,clockWall=Long.MIN_VALUE,progressWall=Long.MIN_VALUE;
    private boolean sourceStopped,explicitPause,resumeCursor;
    boolean sourcePauseChanged(boolean paused,long now){
        if(explicitPause==paused)return false;
        explicitPause=paused;sourceStopped=true;clockSamples.clear();
        // Retain the last simulation fence: a queued pause heartbeat after resume is not progress.
        rate=0;delay=movingDelay;sampledAt=now;resumeCursor=false;return true;
    }
    void recovery(){
        double r=movingRate,d=movingDelay;boolean p=explicitPause,stopped=sourceStopped;
        long sim=clockSimulation,wall=clockWall,progress=progressWall;clear();
        movingRate=r;movingDelay=d;rate=p||stopped?0:r;delay=d;explicitPause=p;sourceStopped=stopped;
        clockSimulation=sim;clockWall=wall;progressWall=progress;
    }
    private void sourceClock(CoopCombatAuthorityFrame frame,long at){
        long sim=frame.simulationMillis(),wall=frame.authorityMillis()>=0?frame.authorityMillis():at;
        if(wall<clockWall||sim<clockSimulation)return;
        if(wall==clockWall&&sim==clockSimulation)return;
        if(clockSimulation!=Long.MIN_VALUE&&sim==clockSimulation){
            if(wall-progressWall>=100){sourceStopped=true;rate=0;clockSamples.clear();}
        }else{
            if(sourceStopped&&!explicitPause){clockSamples.clear();rate=movingRate;delay=movingDelay;resumeCursor=true;sourceStopped=false;}
            clockSamples.addLast(new ClockSample(sim,wall,at));while(clockSamples.size()>32)clockSamples.removeFirst();
            var first=clockSamples.peekFirst();long span=wall-first.wall();
            if(!explicitPause&&span>0){rate=Math.max(0,Math.min(4,(double)(sim-first.simulation())/span));if(rate>0)movingRate=rate;}
            progressWall=wall;
        }
        clockSimulation=sim;clockWall=wall;if(explicitPause)rate=0;
    }
    private long sampledAt=Long.MIN_VALUE,sampledTick=-1,resyncs;
    private boolean cursorReady,clockStarted;
    double rate(){return rate;}
    double delay(){return delay;}
    long resyncs(){return resyncs;}
    String statistics(){return "bufferFrames="+frames.size()+" playbackRate="+String.format(java.util.Locale.ROOT,"%.3f",rate)+" renderDelayMs="+(int)delay+" clockResyncs="+resyncs;}
    private long newestTick=-1;
    static final long DELAY=120,EXTRAPOLATE=60,LOCAL_PREDICTION=220;
    boolean offer(CoopCombatAuthorityFrame frame,long at){
        return offer(frame,at,Map.of());
    }
    boolean offer(CoopCombatAuthorityFrame frame,long at,Map<String,MotionSample> samples){
        if(frame.authorityTick()<=newestTick)return false;
        newestTick=frame.authorityTick();
        if(at<0)at=frame.simulationMillis();
        var map=new HashMap<String,CoopCombatAuthorityFrame.EntityState>();for(var s:frame.entities())map.put(s.entityId(),s);
        for(var state:frame.entities()){
            var sample=samples.get(state.entityId());
            if(sample==null)sample=new MotionSample(state,frame.authorityTick(),frame.simulationMillis(),at);
            var history=motion.computeIfAbsent(state.entityId(),id->new ArrayDeque<>());
            if(history.isEmpty()||sample.tick()>history.peekLast().tick()){
                history.addLast(sample);while(history.size()>32)history.removeFirst();
            }
        }
        for(var removal:frame.removals()){motion.remove(removal.entityId());corrections.remove(removal.entityId());}
        final long now=at;
        motion.entrySet().removeIf(item->{
            boolean expired=!map.containsKey(item.getKey())&&now-item.getValue().peekLast().receivedAt()>1500;
            if(expired)corrections.remove(item.getKey());return expired;
        });
        while(motion.size()>4096){String id=motion.keySet().iterator().next();motion.remove(id);corrections.remove(id);}
        // Independent batches for the same authority sample replace that sample in history.
        if(!frames.isEmpty()&&frames.peekLast().frame.simulationMillis()==frame.simulationMillis()
            &&frames.peekLast().frame.authorityMillis()==frame.authorityMillis()){
            at=frames.peekLast().at;frames.removeLast();
        }
        var weapons=new HashMap<String,Map<String,CoopCombatAuthorityFrame.WeaponState>>();
        for(var w:frame.weapons())weapons.computeIfAbsent(w.shipEntityId(),k->new HashMap<>()).put(w.slotId(),w);
        frames.addLast(new Entry(frame,at,map,weapons));while(frames.size()>32)frames.removeFirst();
        sourceClock(frame,at);
        if(clockSamples.size()>1&&!sourceStopped&&!explicitPause){
            var first=clockSamples.peekFirst();var last=clockSamples.peekLast();long span=last.at()-first.at();
            if(span>0){double mean=(double)span/(clockSamples.size()-1),deviation=0;ClockSample previous=null;
                for(var e:clockSamples){if(previous!=null)deviation+=Math.abs((e.at()-previous.at())-mean);previous=e;}
                double floor=mean<=40&&clockSamples.size()>=3?32:DELAY;
                delay=Math.max(floor,Math.min(220,mean+2*deviation/(clockSamples.size()-1)));movingDelay=delay;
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
        if(explicitPause&&cursorReady){sampledAt=now;sampledTick=newestTick;return cursor;}
        if(resumeCursor){cursor=cursorReady?Math.max(cursor,latest.frame.simulationMillis()):latest.frame.simulationMillis();cursorReady=true;clockStarted=false;sampledAt=now;resumeCursor=false;}
        if(sampledAt==now&&sampledTick==newestTick)return cursor;
        double desired=latest.frame.simulationMillis()+(Math.max(0,Math.min(delay+EXTRAPOLATE,now-latest.at))-delay)*rate;
        desired=Math.max(frames.peekFirst().frame.simulationMillis(),Math.min(latest.frame.simulationMillis()+EXTRAPOLATE,desired));
        long dt=sampledAt==Long.MIN_VALUE?0:Math.max(0,now-sampledAt);
        if(!cursorReady||dt>500||Math.abs(desired-cursor)>500){if(cursorReady)resyncs++;cursor=desired;cursorReady=true;clockStarted=false;}
        else if(!clockStarted){if(desired>cursor){cursor=desired;clockStarted=true;}}
        else {
            // Track the source clock continuously. Clamping each step to a jittery arrival target
            // used to stop the cursor whenever the adaptive delay increased on packet arrival.
            double step=dt*rate;
            double error=desired-(cursor+step);
            double correction=Math.max(-step*.1,Math.min(step*.1,error*.05));
            cursor=Math.min(latest.frame.simulationMillis()+EXTRAPOLATE,cursor+Math.max(0,step+correction));
        }
        // Never rewind on ordinary arrival jitter, and never remain behind retained history.
        cursor=Math.max(cursor,frames.peekFirst().frame.simulationMillis());
        sampledAt=now;sampledTick=newestTick;return cursor;
    }
    long receivedAt(CoopCombatAuthorityFrame frame){for(var e:frames)if(e.frame==frame)return e.at;return -1;}
    CoopCombatVisualMotion.Pose pose(CoopCombatAuthorityFrame.EntityState state,long now,boolean local){
        var history=motion.get(state.entityId());
        if(history==null||history.isEmpty()||!state.alive())return new CoopCombatVisualMotion.Pose(state.x(),state.y(),state.facing());
        var newest=history.peekLast();
        double time=local?newest.simulationMillis()+Math.min(LOCAL_PREDICTION,Math.max(0,now-newest.receivedAt())*rate):renderTime(now);
        MotionSample left=null,right=null;
        for(var sample:history){if(sample.simulationMillis()<=time)left=sample;else{right=sample;break;}}
        if(left==null)left=history.peekFirst();
        var a=left.state();var b=right==null?null:right.state();
        long span=right==null?0:right.simulationMillis()-left.simulationMillis();
        CoopCombatVisualMotion.Pose target;
        if(!local&&b!=null&&span>0&&span<=500&&a.alive()&&b.alive()&&Math.hypot(b.x()-a.x(),b.y()-a.y())<1500){
            float t=(float)Math.max(0,Math.min(1,(time-left.simulationMillis())/span));
            float angle=((b.facing()-a.facing()+540)%360)-180;
            target=new CoopCombatVisualMotion.Pose(a.x()+(b.x()-a.x())*t,a.y()+(b.y()-a.y())*t,a.facing()+angle*t);
        }else{
            float dt=(float)Math.max(0,Math.min(local?LOCAL_PREDICTION:EXTRAPOLATE,time-left.simulationMillis()))/1000f;
            target=new CoopCombatVisualMotion.Pose(a.x()+a.velocityX()*dt,a.y()+a.velocityY()*dt,a.facing()+a.angularVelocity()*dt);
        }
        if(!local)return target;
        if(rate==0){corrections.remove(state.entityId());return target;}
        // Blend authority corrections over a few render frames, never teleport for ordinary jitter.
        var correction=corrections.computeIfAbsent(state.entityId(),id->new Correction());
        if(correction.tick!=newest.tick()||!correction.local){
            float dt=Math.max(0,Math.min(100,now-correction.lastAt))/1000f;
            float dx=correction.last==null?0:correction.last.x()+correction.vx*dt-target.x();
            float dy=correction.last==null?0:correction.last.y()+correction.vy*dt-target.y();
            if(correction.last!=null&&now-correction.lastAt<=100&&Math.hypot(dx,dy)<=256){
                correction.x=dx;correction.y=dy;
                correction.angle=((correction.last.facing()+correction.angular*dt-target.facing()+540)%360)-180;
            }else{correction.x=correction.y=correction.angle=0;}
            correction.tick=newest.tick();correction.at=now;correction.local=true;
        }
        float remaining=Math.max(0,1-(now-correction.at)/80f);
        var result=new CoopCombatVisualMotion.Pose(target.x()+correction.x*remaining,target.y()+correction.y*remaining,
                target.facing()+correction.angle*remaining);
        correction.last=result;correction.lastAt=now;correction.vx=newest.state().velocityX();
        correction.vy=newest.state().velocityY();correction.angular=newest.state().angularVelocity();return result;
    }
    float weaponAngle(CoopCombatAuthorityFrame.WeaponState state,long now,boolean local){
        if(local||frames.isEmpty())return state.angle();double time=renderTime(now);Entry left=null,right=null;
        for(var e:frames){if(e.frame.simulationMillis()<=time)left=e;else{right=e;break;}}
        if(left==null)left=frames.peekFirst();var a=left.weapons.getOrDefault(state.shipEntityId(),Map.of()).get(state.slotId());if(a==null)return state.angle();
        var b=right==null?null:right.weapons.getOrDefault(state.shipEntityId(),Map.of()).get(state.slotId());long span=right==null?0:right.frame.simulationMillis()-left.frame.simulationMillis();
        if(b==null||span<=0||span>500)return a.angle();float t=(float)Math.max(0,Math.min(1,(time-left.frame.simulationMillis())/span));float delta=((b.angle()-a.angle()+540)%360)-180;return (a.angle()+delta*t+360)%360;
    }
    /** Sample hull-relative turret angles on the same render clock as the ship. */
    float weaponAngleRelative(CoopCombatAuthorityFrame.WeaponState state,long now,float renderedFacing){
        if(frames.isEmpty())return state.angle();
        double time=renderTime(now);Entry left=null,right=null;
        for(var e:frames){if(e.frame.simulationMillis()<=time)left=e;else{right=e;break;}}
        if(left==null)left=frames.peekFirst();
        var a=left.weapons.getOrDefault(state.shipEntityId(),Map.of()).get(state.slotId());
        if(a==null)return state.angle();
        var hull=left.entities.get(state.shipEntityId());float first=a.angle()-(hull==null?0:hull.facing());
        var b=right==null?null:right.weapons.getOrDefault(state.shipEntityId(),Map.of()).get(state.slotId());
        long span=right==null?0:right.frame.simulationMillis()-left.frame.simulationMillis();
        float relative=first;
        if(b!=null&&span>0&&span<=500){var nextHull=right.entities.get(state.shipEntityId());float second=b.angle()-(nextHull==null?0:nextHull.facing());
            float delta=((second-first)%360+540)%360-180;
            relative+=delta*(float)Math.max(0,Math.min(1,(time-left.frame.simulationMillis())/span));}
        return ((renderedFacing+relative)%360+360)%360;
    }
    MotionSample motionSample(String id){var h=motion.get(id);return h==null||h.isEmpty()?null:h.peekLast();}
    CoopCombatAuthorityFrame.EntityState entity(String id){var latest=frames.peekLast();return latest==null?null:latest.entities.get(id);}
    CoopCombatAuthorityFrame latest(){return frames.isEmpty()?null:frames.peekLast().frame;}
    int size(){return frames.size();}
    void clear(){frames.clear();motion.clear();corrections.clear();newestTick=-1;rate=1;delay=DELAY;cursorReady=false;clockStarted=false;sampledAt=Long.MIN_VALUE;sampledTick=-1;resyncs=0;clockSamples.clear();clockSimulation=clockWall=progressWall=Long.MIN_VALUE;sourceStopped=explicitPause=resumeCursor=false;movingRate=1;movingDelay=DELAY;}
}
