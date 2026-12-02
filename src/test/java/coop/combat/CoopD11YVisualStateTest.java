package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.util.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11YVisualStateTest {
 static CoopCombatAuthorityFrame.VisualState visual(boolean hulk){return new CoopCombatAuthorityFrame.VisualState("damper","ACTIVE",.8f,.7f,.25f,.9f,new Color(100,120,140).getRGB(),Color.CYAN.getRGB(),1.2f,.8f,1.5f,hulk);}
 static CoopCombatAuthorityFrame.ShipState withVisual(CoopCombatAuthorityFrame.ShipState old,boolean hulk){return new CoopCombatAuthorityFrame.ShipState(old.entityId(),old.variantId(),old.hitpoints(),old.currentFlux(),old.hardFlux(),old.combatReadiness(),old.armorWidth(),old.armorHeight(),old.armor(),old.vents(),old.capacitors(),old.hullMods(),old.wings(),true,.9f,visual(hulk));}
 @Test void visualStateRoundTripsAndLegacyV7UsesNeutralDefaults(){
  var old=CoopCombatEngineReplicaTest.frame();var frame=new CoopCombatAuthorityFrame("s","b","host",8,800,old.entities(),old.weapons(),old.hitEvents(),old.shipStates().stream().map(d->withVisual(d,false)).toList(),List.of());
  assertEquals(frame,CoopCombatAuthorityFrame.decodeBody(frame.encodeBody()));
  String legacy=old.encodeBody().replaceFirst("H\\|"+CoopCombatAuthorityFrame.VERSION+"\\|","H|7|");var lines=new ArrayList<String>();
  for(String row:legacy.split("\n"))lines.add(row.startsWith("H|")?row.substring(0,row.lastIndexOf('|')):row.startsWith("E|")?String.join("|",Arrays.copyOf(row.split("\\|",-1),25)):row.startsWith("S|")?String.join("|",Arrays.copyOf(row.split("\\|",-1),16)):row);
  assertEquals(CoopCombatAuthorityFrame.VisualState.neutral(),CoopCombatAuthorityFrame.decodeBody(String.join("\n",lines)).shipStates().get(0).visual());
 }
 @Test void invalidVisualValuesAndStatesAreRejected(){
  assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.VisualState("x","RUN_ARBITRARY_SCRIPT",1,0,1,1,-1,-1,0,0,0,false));
  assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.VisualState("x","ACTIVE",1,0,Float.NaN,1,-1,-1,0,0,0,false));
  assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.VisualState("x","ACTIVE",1,0,1,1,-1,-1,11,0,0,false));
 }
 @Test void renderOutputsApplyWithoutActivatingSystemOrRunningItsScriptAndRestoreOriginals(){
  var writes=new HashMap<String,Object>();var hullColor=new AtomicReference<>(Color.WHITE);var systemCalls=new AtomicInteger();
  SpriteAPI sprite=api(SpriteAPI.class,(m,a)->switch(m){case "getColor"->hullColor.get();case "setColor"->{hullColor.set((Color)a[0]);yield null;}default->null;});
  ColorShifterAPI shifter=api(ColorShifterAPI.class,(m,a)->{if(m.equals("shift"))writes.put("flameColor",a[1]);return null;});
  ShipEngineControllerAPI engine=api(ShipEngineControllerAPI.class,(m,a)->{if(m.equals("getFlameColorShifter"))return shifter;if(m.equals("extendFlame"))writes.put("flame",List.of(a[1],a[2],a[3]));return null;});
  ShipAPI ship=api(ShipAPI.class,(m,a)->switch(m){case "getSpriteAPI"->sprite;case "getEngineController"->engine;case "getExtraAlphaMult","getExtraAlphaMult2"->1f;
   case "setExtraAlphaMult","setExtraAlphaMult2"->{writes.put(m,a[0]);yield null;}
   case "useSystem","giveCommand"->{systemCalls.incrementAndGet();yield null;}default->null;});
  var visuals=new CoopCombatShipVisuals();visuals.apply(ship,withVisual(CoopCombatEngineReplicaTest.frame().shipStates().get(0),false));
  assertEquals(.25f,writes.get("setExtraAlphaMult"));assertEquals(.9f,writes.get("setExtraAlphaMult2"));assertEquals(new Color(100,120,140),hullColor.get());assertEquals(Color.CYAN,writes.get("flameColor"));assertEquals(List.of(1.2f,.8f,1.5f),writes.get("flame"));assertEquals(0,systemCalls.get());
  visuals.cleanup();assertEquals(1f,writes.get("setExtraAlphaMult"));assertEquals(Color.WHITE,hullColor.get());
 }
 @Test void deathAckKeepsHulkUpdatesItsPoseAndCleanupRemovesIt(){
  var f=new CoopCombatEngineReplicaTest.Fixture();f.ships.add(f.ship);var acks=new ArrayList<CoopCombatAuthorityFrame.Removal>();var replica=new CoopCombatEngineReplica(f.engine,"guest",acks::add);
  var base=CoopCombatEngineReplicaTest.frame();replica.offer(base);replica.advance(0);var old=base.entities().get(0);
  var dead=new CoopCombatAuthorityFrame.EntityState(old.entityId(),old.ownerPlayerId(),old.kind(),old.side(),old.specId(),old.displayName(),21,22,1,2,35,3,0,0,false,false,CoopShieldType.NONE,0,0,0,false);
  var removal=new CoopCombatAuthorityFrame.Removal(old.entityId(),8,true);
  var frame=new CoopCombatAuthorityFrame("s","b","host",8,800,List.of(dead),List.of(),List.of(),base.shipStates().stream().map(d->withVisual(d,true)).toList(),List.of(removal));
  replica.offer(frame);replica.advance(10);assertEquals(1,acks.size());assertTrue(f.ships.contains(f.ship));assertEquals(21f,f.location.x);assertEquals(22f,f.location.y);assertFalse(replica.present(f.ship));
  replica.advance(1010);assertTrue(f.ships.contains(f.ship));replica.cleanup();assertFalse(f.ships.contains(f.ship));
 }
 @Test void lateFrameCanBuildAlreadyDestroyedHulkWithoutASecondLiveSpawn(){
  var f=new CoopCombatEngineReplicaTest.Fixture();var settings=com.fs.starfarer.api.Global.getSettings();
  try{com.fs.starfarer.api.Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?f.variant:null));
   var base=CoopCombatEngineReplicaTest.frame();var old=base.entities().get(0);
   var dead=new CoopCombatAuthorityFrame.EntityState(old.entityId(),old.ownerPlayerId(),old.kind(),old.side(),old.specId(),old.displayName(),21,22,1,2,35,3,0,0,false,false,CoopShieldType.NONE,0,0,0,false);
   var frame=new CoopCombatAuthorityFrame("s","b","host",8,800,List.of(dead),List.of(),List.of(),base.shipStates().stream().map(d->withVisual(d,true)).toList(),List.of(new CoopCombatAuthorityFrame.Removal(old.entityId(),8,true)));
   var acks=new ArrayList<CoopCombatAuthorityFrame.Removal>();var replica=new CoopCombatEngineReplica(f.engine,"guest",acks::add);replica.offer(frame);replica.advance(0);replica.advance(100);
   assertEquals(1,f.creates);assertEquals(1,f.ships.size());assertEquals(true,f.writes.get("setHulk"));assertFalse(replica.present(f.ship));assertFalse(acks.isEmpty());
  }finally{com.fs.starfarer.api.Global.setSettings(settings);}
 }
 @Test void retreatRemovalStillRemovesEntityWithoutCreatingAHulk(){var f=new CoopCombatEngineReplicaTest.Fixture();f.ships.add(f.ship);var replica=new CoopCombatEngineReplica(f.engine,"guest",r->{});replica.remove(f.ship,false);assertTrue(f.ships.isEmpty());assertNull(f.writes.get("setHulk"));}
}
