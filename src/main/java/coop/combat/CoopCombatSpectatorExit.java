package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.util.function.Function;
/** Authority-only empty-pilot completion; a peer's BATTLE_END is never permission to invent a winner. */
final class CoopCombatSpectatorExit {
 private CombatEngineAPI engine;
 private String battle="";
 private long emptySince=-1;
 private boolean sawEnemy;
 private final CoopCombatReturnExit exit=new CoopCombatReturnExit();
 boolean victory(CombatEngineAPI current,String id,long now,Function<ShipAPI,String> remoteIdentity){
  if(current!=engine||!id.equals(battle)){engine=current;battle=id;emptySince=-1;sawEnemy=false;}
  try{
   var ships=current.getShips();var enemies=current.getFleetManager(1);
   if(ships==null||enemies==null||enemies.getReservesCopy()==null){emptySince=-1;return false;}
   boolean enemyReserve=enemies.getReservesCopy().stream().anyMatch(m->m!=null&&!m.isFighterWing());
   boolean friendly=false,enemy=false,local=false;
   for(var ship:ships){if(ship==null||!ship.isAlive()||ship.isHulk()||ship.isFighter()||ship.isDrone()||ship.isShuttlePod()||!current.isEntityInPlay(ship))continue;
    if(ship.getOwner()==1)enemy=true;
    if(ship.getOwner()==0){friendly=true;String remote=remoteIdentity.apply(ship);if(remote==null||remote.isBlank())local=true;}
   }
   sawEnemy|=enemy||enemyReserve;
   var ui=current.getCombatUI();
   if(local||!friendly||enemy||enemyReserve||!sawEnemy||current.isPaused()||current.isUIShowingDialog()
       ||ui!=null&&(ui.isShowingDeploymentDialog()||ui.isShowingCommandUI())){emptySince=-1;return false;}
   if(emptySince<0){emptySince=now;return false;}
   if(now<emptySince||now-emptySince<1000)return false;
   return exit.request(current,id,"WIN");
  }catch(RuntimeException|LinkageError ex){emptySince=-1;return false;}
 }
 boolean confirmed(CombatEngineAPI current,String id,String result,Function<ShipAPI,String> remoteIdentity){
  try{var ships=current.getShips();if(ships==null)return false;
   for(var ship:ships)if(ship!=null&&ship.getOwner()==0&&ship.isAlive()&&!ship.isHulk()&&!ship.isFighter()&&!ship.isDrone()&&!ship.isShuttlePod()&&current.isEntityInPlay(ship)){
    String remote=remoteIdentity.apply(ship);if(remote==null||remote.isBlank())return false;
   }
   current.setCombatNotOverFor(0f);return exit.request(current,id,result);
  }catch(RuntimeException|LinkageError ex){return false;}
 }
 boolean maintain(CombatEngineAPI current){return current!=null&&exit.maintain(current);}
 boolean defeat(CombatEngineAPI current,String id){return exit.request(current,id,"LOSS");}
 void clear(){engine=null;battle="";emptySince=-1;sawEnemy=false;exit.clear();}
}
