package coop.combat;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.mission.FleetSide;
import java.lang.ref.WeakReference;
/** A confirmed authority result ends a replica once; frozen native UI cannot hold its fader. */
final class CoopCombatReturnExit {
 private WeakReference<CombatEngineAPI> engineRef=new WeakReference<>(null);
 private String battle="",outcome="";
 private boolean submitted, attempted;
 boolean request(CombatEngineAPI engine,String battleId,String result){
  if(engine==null||battleId==null||battleId.isBlank()||!("WIN".equals(result)||"LOSS".equals(result)||"DISENGAGED".equals(result)))return false;
  if(!battleId.equals(battle)){
   engineRef=new WeakReference<>(engine);battle=battleId;outcome=result;submitted=attempted=false;
  }else if(engineRef.get()!=engine)return false;
  if(!outcome.equals(result))return false; // sealed result cannot change on a replay
  engine.setDoNotEndCombat(false);
  engine.setCombatNotOverFor(0f);
  if(engine.isPaused())engine.setPaused(false);
  // The replica only needs a local fade. Its simulated winner is not a campaign result.
  if(!submitted){
   // A throwing native end can already have taken effect. This is only a
   // local fade latch, never a receipt for a return or a new battle outcome.
   if(!attempted || !engine.isCombatOver()){
    attempted=true;
    engine.endCombat(0f,"WIN".equals(outcome)?FleetSide.PLAYER:FleetSide.ENEMY);
   }
   submitted=true;
  }
  return true;
 }
 boolean maintain(CombatEngineAPI engine){return engineRef.get()==engine&&!battle.isEmpty()&&request(engine,battle,outcome);}
 void clear(){engineRef.clear();battle="";outcome="";submitted=attempted=false;}
}
