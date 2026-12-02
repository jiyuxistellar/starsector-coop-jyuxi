package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import java.util.List;
/** One click on the command map; no string-based native control-enum lookup. */
final class CoopReinforcementButton {
 static final String TEXTURE="graphics/coop/reinforce_button.png";private SpriteAPI sprite;
 static boolean hit(float x,float y,float width){return x>=width-265&&x<=width-35&&y>=124&&y<=170;}
 void capture(CombatEngineAPI engine,List<InputEventAPI> events,Runnable reinforce){
  if(engine==null||engine.getCombatUI()==null||engine.isUIShowingDialog()||events==null)return;
  for(var e:events)if(e!=null&&!e.isConsumed()&&!e.isRepeat()){
   boolean click=engine.getCombatUI().isShowingCommandUI()&&e.isLMBDownEvent()&&hit(e.getX(),e.getY(),Global.getSettings().getScreenWidth());
   if(click){e.consume();reinforce.run();}
  }
 }
 void render(CombatEngineAPI engine){
  if(engine==null||engine.getCombatUI()==null||!engine.getCombatUI().isShowingCommandUI()||engine.isUIShowingDialog())return;
  if(sprite==null){try{Global.getSettings().loadTexture(TEXTURE);sprite=Global.getSettings().getSprite(TEXTURE);}catch(Exception ex){return;}}
  if(sprite!=null){sprite.setSize(240,80);sprite.render(Global.getSettings().getScreenWidth()-270,108);}
 }
}
