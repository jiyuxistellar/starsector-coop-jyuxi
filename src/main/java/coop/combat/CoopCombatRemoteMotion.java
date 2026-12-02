package coop.combat;

/** One bounded correction offset; normal packets never restart an existing correction. */
final class CoopCombatRemoteMotion {
    static final float MAX_OFFSET=600,WINDOW=120;
    private CoopCombatVisualMotion.Pose raw;
    private long at,tick=Long.MIN_VALUE;
    private float vx,vy,angular,offsetX,offsetY,offsetAngle,remaining;
    private long nudges,snaps;
    private float peak;
    CoopCombatVisualMotion.Pose sample(CoopCombatVisualMotion.Pose target,long nextTick,long now,float nextVx,float nextVy,float nextAngular){
        long elapsed=raw==null?0:Math.max(0,now-at);
        if(remaining>0){float factor=Math.max(0,1-elapsed/remaining);offsetX*=factor;offsetY*=factor;offsetAngle*=factor;remaining=Math.max(0,remaining-elapsed);}
        if(raw==null||now<at||elapsed>500){offsetX=offsetY=offsetAngle=remaining=0;}
        else if(nextTick!=tick){
            float dt=Math.min(250,elapsed)/1000f;
            // Compare raw targets, never feed the already-corrected display position back in.
            float dx=raw.x()+vx*dt-target.x(),dy=raw.y()+vy*dt-target.y();
            double innovation=Math.hypot(dx,dy);
            float angle=((raw.facing()+angular*dt-target.facing())%360+540)%360-180;
            if(innovation>MAX_OFFSET){offsetX=offsetY=offsetAngle=remaining=0;snaps++;}
            else if(innovation>1.5||Math.abs(angle)>3&&Math.abs(angle)<=90){
                offsetX+=dx;offsetY+=dy;
                double length=Math.hypot(offsetX,offsetY);
                if(length>MAX_OFFSET){offsetX*=MAX_OFFSET/length;offsetY*=MAX_OFFSET/length;}
                offsetAngle=Math.max(-45,Math.min(45,offsetAngle+angle));remaining=WINDOW;nudges++;
                peak=Math.max(peak,(float)Math.hypot(offsetX,offsetY));
            }
        }
        var display=new CoopCombatVisualMotion.Pose(target.x()+offsetX,target.y()+offsetY,target.facing()+offsetAngle);
        raw=target;at=now;tick=nextTick;vx=nextVx;vy=nextVy;angular=nextAngular;return display;
    }
    void baseline(com.fs.starfarer.api.combat.ShipAPI ship,long now){raw=new CoopCombatVisualMotion.Pose(ship.getLocation().x,ship.getLocation().y,ship.getFacing());at=now-16;tick=-1;offsetX=offsetY=offsetAngle=remaining=0;vx=ship.getVelocity().x;vy=ship.getVelocity().y;angular=ship.getAngularVelocity();}
    long corrections(){return nudges;}
    long hardResets(){return snaps;}
    float maximumOffset(){return peak;}
}
