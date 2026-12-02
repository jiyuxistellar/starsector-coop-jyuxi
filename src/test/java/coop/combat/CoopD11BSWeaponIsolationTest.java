package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BSWeaponIsolationTest {
 @TestFactory Stream<DynamicTest> allSevenGroupsStayIsolatedAcrossThreeGuestPilots(){return IntStream.range(0,7).mapToObj(offset->DynamicTest.dynamicTest("three-pilots group-offset="+offset,()->run(offset)));}
 static void run(int offset){
  var model=new CoopCombatAuthorityModel("s","battle","host",Map.of());model.requirePeerSessionAuthorization();model.requireNamespacedPlayerEntities();model.syncPeerSessionBindings(Map.of("A","a","B","b","C","c"));
  var commands=new HashMap<String,CoopCombatInputCommand>();
  for(int n=0;n<3;n++){String player=List.of("A","B","C").get(n),lease=player.toLowerCase(),entity=new CoopBattleEntityId(player,"same-member").wireKey();int group=(offset+n)%7;
   var input=new CoopCombatInputCommand("s","battle",player,lease,1,1,entity,n==1?-1:1,0,0,1L<<group,n==1?1:0,n==0,n==2,"",true,10+n,20+n).withWeaponControl(127L^(1L<<group),group);
   model.registerControlledEntity(entity,player);assertTrue(model.submitInput(input,player,1).accepted());commands.put(player,input);
  }
  for(String player:List.of("A","B","C")){
   int n=List.of("A","B","C").indexOf(player),group=(offset+n)%7;var seen=new ArrayList<String>();boolean[] automatic=new boolean[7];var groups=new ArrayList<WeaponGroupAPI>();
   for(int k=0;k<7;k++){int slot=k;groups.add(api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->automatic[slot];case "toggleOn"->{automatic[slot]=true;yield null;}case "toggleOff"->{automatic[slot]=false;yield null;}case "getWeaponsCopy"->List.of();default->null;}));}
   var shield=api(ShieldAPI.class,(m,a)->null);var ship=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getLocation","getMouseTarget"->new Vector2f();case "getShield"->shield;case "getWeaponGroupsCopy"->groups;case "giveCommand"->{seen.add(a[0]+":"+a[2]);yield null;}default->null;});
   var pilot=new CoopCombatPilotShipAI(ship,null);var current=model.latestFreshInput(commands.get(player).controlledEntityId(),1,1000);assertEquals(commands.get(player),current);pilot.setInput(current);pilot.advance(.016f);
   assertTrue(seen.contains(ShipCommand.FIRE+":"+group));for(int k=0;k<7;k++){if(k!=group)assertFalse(seen.contains(ShipCommand.FIRE+":"+k));assertEquals(k!=group,automatic[k]);}
   assertEquals(n==1,seen.contains(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK+":0"));assertEquals(n==0,seen.contains(ShipCommand.VENT_FLUX+":0"));assertEquals(n==2,seen.contains(ShipCommand.USE_SYSTEM+":0"));
  }
  var a=commands.get("A");var foreign=new CoopCombatInputCommand("s","battle","A","a",2,2,commands.get("B").controlledEntityId(),1,0,0,127,1,true,true,"");assertFalse(model.submitInput(foreign,"A",2).accepted());assertEquals(a,model.latestInputs().get(a.controlledEntityId()));
  model.syncPeerSessionBindings(Map.of("A","a","C","c"));assertEquals(2,model.latestInputs().size());assertTrue(model.latestInputs().values().stream().noneMatch(v->v.playerId().equals("B")));
 }
}
