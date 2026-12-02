package com.fs.starfarer.api.impl.campaign.rulecmd;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.util.Misc;
import java.util.*;
/** New mod rule command, not an override of a game class. */
public final class CoopPerformanceResources extends BaseCommandPlugin {
 @Override public boolean execute(String rule,InteractionDialogAPI dialog,List<Misc.Token> params,Map<String,MemoryAPI> memory){
  var local=memory.get("local");var raw=local==null?null:local.get("$characterData");
  if(!(raw instanceof CharacterCreationData data))return false;
  coop.newgame.CoopPerformanceStartResources.register(data);return true;
 }
}
