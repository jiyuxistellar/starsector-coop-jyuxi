package coop.combat;
import com.fs.starfarer.api.combat.*;
/** Replays authority propulsion through the native missile engine; never restores guidance/damage. */
final class CoopCombatMissileVisuals {
 private static final ShipCommand[] COMMANDS={ShipCommand.ACCELERATE,ShipCommand.ACCELERATE_BACKWARDS,ShipCommand.DECELERATE,ShipCommand.TURN_LEFT,ShipCommand.TURN_RIGHT,ShipCommand.STRAFE_LEFT,ShipCommand.STRAFE_RIGHT};
 static CoopCombatAuthorityFrame.MissileVisual capture(MissileAPI missile){
  try{
   var e=missile.getEngineController();int mask=0;
   if(e!=null){boolean[] flags={e.isAccelerating(),e.isAcceleratingBackwards(),e.isDecelerating(),e.isTurningLeft(),e.isTurningRight(),e.isStrafingLeft(),e.isStrafingRight()};for(int i=0;i<flags.length;i++)if(flags[i])mask|=1<<i;}
   return new CoopCombatAuthorityFrame.MissileVisual(mask,e!=null&&e.isFlamedOut(),missile.isFizzling(),missile.getFlightTime(),CoopCombatMineVisuals.capture(missile));
  }catch(RuntimeException|LinkageError ex){return null;}
 }
 static void apply(MissileAPI missile,CoopCombatAuthorityFrame.MissileVisual state,boolean newTick){
  if(state==null)return;CoopCombatMineVisuals.render(missile,state.mine());var engine=missile.getEngineController();
  if(newTick){CoopCombatMineVisuals.apply(missile,state.mine());missile.setFlightTime(state.flightTime());if((state.flamedOut()||state.fizzling())&&!missile.isFizzling())missile.flameOut();}
  if(!state.flamedOut()&&!state.fizzling()){
   for(int i=0;i<COMMANDS.length;i++)if((state.commands()&(1<<i))!=0)missile.giveCommand(COMMANDS[i]);
   if(engine!=null&&(state.commands()&1)!=0)engine.forceShowAccelerating();
  }
 }
}
