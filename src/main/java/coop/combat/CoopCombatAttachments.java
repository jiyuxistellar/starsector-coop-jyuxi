package coop.combat;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.*;
import java.util.function.Predicate;
/** Attach modules to the parent's displayed pose after all parent corrections have been applied. */
final class CoopCombatAttachments {
 static void align(Map<String,ShipAPI> ships,Map<String,CoopCombatNativeRuntime.State> states,Predicate<ShipAPI> present){
  var done=new HashSet<String>();var visiting=new HashSet<String>();
  for(var id:states.keySet())align(id,ships,states,present,done,visiting,0);
 }
 private static boolean align(String id,Map<String,ShipAPI> ships,Map<String,CoopCombatNativeRuntime.State> states,
        Predicate<ShipAPI> present,Set<String> done,Set<String> visiting,int depth){
  if(done.contains(id))return true;if(depth>16||!visiting.add(id))return false;
  try{
   var state=states.get(id);if(state==null||state.attachment().parent().isEmpty()){done.add(id);return true;}
   var child=ships.get(id);var parentId=state.attachment().parent();var parent=ships.get(parentId);
   if(child==null||parent==null||child==parent||!present.test(child)||!present.test(parent)
       ||!align(parentId,ships,states,present,done,visiting,depth+1))return false;
   var pose=CoopCombatNativeRuntime.compose(new CoopCombatVisualMotion.Pose(parent.getLocation().x,parent.getLocation().y,parent.getFacing()),state.attachment());
   float turn=((pose.facing()-child.getFacing())%360+540)%360-180;
   child.getLocation().set(pose.x(),pose.y());child.setFacing(pose.facing());child.setAngularVelocity(parent.getAngularVelocity());
   float omega=(float)Math.toRadians(parent.getAngularVelocity());
   child.getVelocity().set(parent.getVelocity().x-omega*(pose.y()-parent.getLocation().y),parent.getVelocity().y+omega*(pose.x()-parent.getLocation().x));
   if(child.getAllWeapons()!=null)for(var weapon:child.getAllWeapons())weapon.setCurrAngle(((weapon.getCurrAngle()+turn)%360+360)%360);
   done.add(id);return true;
  }finally{visiting.remove(id);}
 }
}
