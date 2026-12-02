package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.FleetSide;
import org.lwjgl.input.Keyboard;
import java.util.List;
/** An explicit exit after an engine-confirmed result must not wait for another peer's UI. */
final class CoopCombatTerminalExit {
 private java.lang.ref.WeakReference<CombatEngineAPI> requested=new java.lang.ref.WeakReference<>(null);
 private CoopCombatReturnExit exit=new CoopCombatReturnExit();
 boolean maintain(CombatEngineAPI engine){return engine!=null&&engine==requested.get()&&exit.maintain(engine);}
 void clear(){requested=new java.lang.ref.WeakReference<>(null);exit=new CoopCombatReturnExit();}
 void capture(CombatEngineAPI engine,List<InputEventAPI> events){
  if(engine==null||events==null||engine==requested.get()||!engine.isCombatOver()||engine.isUIShowingDialog())return;
  int winner=engine.getWinningSideId();if(winner!=0&&winner!=1)return;
  var ui=engine.getCombatUI();if(ui!=null&&(ui.isShowingDeploymentDialog()||ui.isShowingCommandUI()))return;
  for(var e:events)if(e!=null&&!e.isConsumed()&&!e.isRepeat()&&e.isKeyDownEvent()&&e.getEventValue()==Keyboard.KEY_ESCAPE){
   exit.request(engine,"authority-exit",winner==0?"WIN":"LOSS");
   requested=new java.lang.ref.WeakReference<>(engine);e.consume();return;
  }
 }
}
