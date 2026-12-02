package coop.combat;
import com.fs.starfarer.api.combat.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11AXMotionTest {
 static CoopCombatAuthorityFrame frame(long tick,float hull,float turret){
  var b=CoopD11AERuntimeTest.frame(tick,0);var e=b.entities().get(0);
  var ship=new CoopCombatAuthorityFrame.EntityState(e.entityId(),e.ownerPlayerId(),e.kind(),e.side(),e.specId(),e.displayName(),0,0,0,0,hull,0,1,0,0,true);
  var w=new CoopCombatAuthorityFrame.WeaponState(e.entityId(),"slot","laser",0,10,false,false,turret);
  return new CoopCombatAuthorityFrame(b.sessionId(),b.battleId(),b.authorityPlayerId(),tick,tick*100,List.of(ship),List.of(w),List.of(),b.shipStates(),List.of());
 }
 @Test void turretFollowsRenderedHullRatherThanOldWorldFacing(){var b=new CoopCombatSnapshotBuffer();var f=frame(7,10,30);b.offer(f,1000);assertEquals(110,b.weaponAngleRelative(f.weapons().get(0),1000,90),.001);}
 @Test void hullRelativeTurretInterpolationDoesNotFightAHullTurn(){var b=new CoopCombatSnapshotBuffer();var f=frame(7,350,10);b.offer(f,1000);var next=frame(8,10,30);b.offer(next,1100);assertEquals(110,b.weaponAngleRelative(next.weapons().get(0),1180,90),.001);}
 @Test void highCadenceHistoryRetainsEnoughSamplesForJitterBuffer(){var b=new CoopCombatSnapshotBuffer();for(int n=1;n<=40;n++)b.offer(frame(n,0,0),n*16);assertEquals(32,b.size());}
 @Test void targetSelectionSkipsAnUnboundDuplicate(){
  var invisible=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getOwner"->1;case "getLocation"->new org.lwjgl.util.vector.Vector2f();default->null;});
  var enemy=api(ShipAPI.class,(m,a)->switch(m){case "isAlive"->true;case "getOwner"->1;case "getLocation"->new org.lwjgl.util.vector.Vector2f(5,0);default->null;});
  ShipAPI[] lock={null};var pilot=api(ShipAPI.class,(m,a)->switch(m){case "getOwner"->0;case "getMouseTarget"->new org.lwjgl.util.vector.Vector2f();case "getShipTarget"->lock[0];case "setShipTarget"->{lock[0]=(ShipAPI)a[0];yield null;}default->null;});
  var engine=api(CombatEngineAPI.class,(m,a)->m.equals("getShips")?List.of(pilot,invisible,enemy):null);
  assertSame(enemy,CoopCombatTargeting.select(engine,pilot,ship->ship!=invisible));
 }
 @Test void redundantDatagramPreservesCurrentAndPreviousAutomaticGroups(){var r=new CoopCombatInputRedundancy();r.encode(CoopD11ASControlTest.input(1,1).withWeaponControl(126,0),1000);var raw=r.encode(CoopD11ASControlTest.input(2,4).withWeaponControl(121,2),1016);var sections=coop.net.CoopMessages.parseDatagram(raw).sections();assertEquals(2,sections.size());assertEquals(126,CoopCombatInputCommand.decodeBody(sections.get(0).body()).autofireGroupMask());assertEquals(121,CoopCombatInputCommand.decodeBody(sections.get(1).body()).autofireGroupMask());}
 @Test void automaticNativeWeaponIsNotSuppressedWhenManualButtonIsReleased(){
  var f=new CoopD11AWWeaponsTest.Rig();var group=api(WeaponGroupAPI.class,(m,a)->switch(m){case "isAutofiring"->true;case "getWeaponsCopy"->List.of(f.weapon);default->null;});
  var ship=api(ShipAPI.class,(m,a)->switch(m){case "getWeaponGroupsCopy"->List.of(group);case "getAllWeapons"->List.of(f.weapon);default->null;});
  var nativeFire=new CoopCombatNativeWeapons(f.engine,s->true,s->true,()->0);nativeFire.drive(ship,f.weapon,CoopD11AWWeaponsTest.state(false,10,0),true,false,1000);assertFalse(f.noFire);assertFalse(f.force,"native autofire AI, not a forced manual salvo, decides whether to shoot");nativeFire.cleanup();
 }
}
