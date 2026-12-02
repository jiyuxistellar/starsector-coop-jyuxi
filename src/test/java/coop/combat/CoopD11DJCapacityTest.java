package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJCapacityTest {
 @Test void missilesCannotMonopolizeTheWholePageAndLateShotsEventuallyGetSampled(){
  var helper=new CoopD11DACapacityTest();var missiles=new ArrayList<MissileAPI>();var bullets=new ArrayList<DamagingProjectileAPI>();
  for(int i=0;i<400;i++){int n=i;missiles.add(api(MissileAPI.class,(m,a)->m.equals("getProjectileSpecId")?"missile-"+n:m.equals("isFizzling")?true:null));bullets.add(api(DamagingProjectileAPI.class,(m,a)->m.equals("getProjectileSpecId")?"bullet-"+n:null));}
  var capture=new CoopCombatAuthorityCapture();var seen=new HashSet<String>();
  for(int n=1;n<=5;n++){var frame=capture.capture(helper.engine(List.of(helper.ship(1,List.of())),missiles,bullets,List.of()),"s","b","h",n,x->null);assertTrue(frame.entities().size()<=256);assertTrue(frame.entities().stream().anyMatch(e->e.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE));assertTrue(frame.entities().stream().anyMatch(e->e.kind()==CoopSharedCombatFrame.EntityKind.MISSILE));frame.entities().forEach(e->seen.add(e.specId()));}
  assertTrue(seen.contains("missile-399"));assertTrue(seen.contains("bullet-399"));
 }
 @Test void fighterCrowdsCannotExcludeTheMainPlayerHull(){var helper=new CoopD11DACapacityTest();var ships=new ArrayList<ShipAPI>();for(int i=0;i<256;i++){int n=i;ships.add(api(ShipAPI.class,(m,a)->m.equals("getId")||m.equals("getFleetMemberId")?"fighter-"+n:m.equals("isFighter")||m.equals("isAlive")?true:null));}ships.add(helper.ship(999,List.of()));var frame=new CoopCombatAuthorityCapture().capture(helper.engine(ships,List.of(),List.of(),List.of()),"s","b","h",1,x->null);assertTrue(frame.entities().stream().anyMatch(e->CoopBattleEntityId.fromWireKey(e.entityId()).localEntityId().contains("ship-999")));assertEquals(256,frame.entities().size());}
}
