package coop.combat;
import com.fs.starfarer.api.combat.MissileAPI;
/** Authority propulsion only; native physics and trails continue between entity samples. */
final class CoopCombatMissileMotion {
 private MissileAPI tracked;private long tick=Long.MIN_VALUE,lastAt,handoffs,updates;
 private float offsetX,offsetY,offsetAngle;
 void apply(MissileAPI missile,CoopCombatAuthorityFrame.EntityState state,CoopCombatVisualMotion.Pose pose,long next,long now){
  boolean first=tracked!=missile;float dt=first?0:Math.max(0,Math.min(.04f,(now-lastAt)/1000f));
  if(first){tracked=missile;tick=Long.MIN_VALUE;missile.setMissileAI(null);handoffs++;}
  if(missile.getMissileAI()!=null)missile.setMissileAI(null);
  if(next>tick){
   var at=missile.getLocation();float dx=pose.x()-at.x,dy=pose.y()-at.y;
   if(!Float.isFinite(dx)||!Float.isFinite(dy)||Math.hypot(dx,dy)>600){at.set(pose.x(),pose.y());missile.setFacing(pose.facing());offsetX=offsetY=offsetAngle=0;}
   else{offsetX=dx;offsetY=dy;offsetAngle=((pose.facing()-missile.getFacing())%360+540)%360-180;}
   missile.getVelocity().set(state.velocityX(),state.velocityY());missile.setAngularVelocity(state.angularVelocity());tick=next;updates++;
   if(first){missile.setFacing(pose.facing());offsetAngle=0;}
  }
  if(dt>0){
   float blend=(float)(1-Math.exp(-dt/.12));float x=offsetX*blend,y=offsetY*blend;
   double length=Math.hypot(x,y),limit=400*dt;if(length>limit){x*=limit/length;y*=limit/length;}
   var v=missile.getVelocity();double speed=Math.hypot(v.x,v.y);
   if(speed>1){double ux=v.x/speed,uy=v.y/speed,along=x*ux+y*uy,minimum=-speed*dt*.5;if(along<minimum){x+=(minimum-along)*ux;y+=(minimum-along)*uy;}}
   missile.getLocation().translate(x,y);offsetX-=x;offsetY-=y;
   float turn=Math.max(-180*dt,Math.min(180*dt,offsetAngle*blend));missile.setFacing(missile.getFacing()+turn);offsetAngle-=turn;
  }
  lastAt=Math.max(lastAt,now);
 }
 long handoffs(){return handoffs;}long updates(){return updates;}
}
