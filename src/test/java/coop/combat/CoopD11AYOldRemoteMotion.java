package coop.combat;

/** Removes bounded packet-arrival discontinuities without changing authority state or velocity. */
final class CoopD11AYOldRemoteMotion {
    private CoopCombatVisualMotion.Pose last;
    private long at,tick=Long.MIN_VALUE,correctionAt;
    private float vx,vy,angular,offsetX,offsetY,offsetAngle;
    CoopCombatVisualMotion.Pose sample(CoopCombatVisualMotion.Pose target,long nextTick,long now,float nextVx,float nextVy,float nextAngular){
        if(last!=null&&nextTick!=tick&&now>=at&&now-at<=250){
            float dt=(now-at)/1000f;
            float dx=last.x()+vx*dt-target.x(),dy=last.y()+vy*dt-target.y();
            double error=Math.hypot(dx,dy);
            if(error>32&&error<=600){offsetX=dx;offsetY=dy;offsetAngle=((last.facing()+angular*dt-target.facing())%360+540)%360-180;correctionAt=now;}
            else if(error>600){offsetX=offsetY=offsetAngle=0;}
        }else if(last==null||now<at||now-at>250){offsetX=offsetY=offsetAngle=0;}
        float remaining=Math.max(0,1-(now-correctionAt)/120f);
        last=new CoopCombatVisualMotion.Pose(target.x()+offsetX*remaining,target.y()+offsetY*remaining,target.facing()+offsetAngle*remaining);
        at=now;tick=nextTick;vx=nextVx;vy=nextVy;angular=nextAngular;return last;
    }
}
