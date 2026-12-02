package coop.combat;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
class CoopD11BAWeaponsTest {
 @Test void latestFiringStateDoesNotWaitForDelayedProjectileFrame(){var f=new CoopD11AWWeaponsTest.Rig();f.local=false;var p=f.presentation();p.offer(CoopD11AWWeaponsTest.frame(1,false,false),1000);p.offerWeapons(CoopD11AWWeaponsTest.frame(2,false,true),1016);p.advance(1016);assertTrue(f.force);p.cleanup();}
 @Test void olderDisplayFrameCannotResurrectReleasedWeapon(){var f=new CoopD11AWWeaponsTest.Rig();f.local=false;var p=f.presentation();p.offerWeapons(CoopD11AWWeaponsTest.frame(3,false,false),1032);p.offer(CoopD11AWWeaponsTest.frame(2,false,true),1016);p.advance(1032);assertFalse(f.force);p.cleanup();}
 @Test void threeNativeBeamsRetainThreeDistinctPaths(){
  var f=new CoopD11AWWeaponsTest.Rig();var starts=new ArrayList<Vector2f>();var ends=new ArrayList<Vector2f>();var beams=new ArrayList<BeamAPI>();
  for(int i=0;i<3;i++){var from=new Vector2f(1,i*10);var to=new Vector2f(100,i*10);starts.add(from);ends.add(to);beams.add(api(BeamAPI.class,(m,a)->switch(m){case "getFrom"->from;case "getTo"->to;default->null;}));}
  var weapon=(WeaponAPI)Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),new Class[]{WeaponAPI.class},(p,m,a)->switch(m.getName()){case "getBeams"->beams;case "isBeam"->true;default->m.invoke(f.weapon,a);});
  var ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->m.getName().equals("getAllWeapons")?List.of(weapon):m.invoke(f.ship,a));
  var p=new CoopCombatNativePresentation(f.engine,id->ship);p.nativeWeapons(s->true,s->false,()->0);
  var remote=new CoopCombatAuthorityFrame.BeamState(9,9,999,999,5,0xffffffff,1,CoopD11AWWeaponsTest.ID,"WS0001");
  p.offer(CoopD11UNativePresentationTest.frame(1,List.of(CoopD11AWWeaponsTest.ownedShip()),List.of(CoopD11AWWeaponsTest.state(true,10,0)),List.of(),List.of(remote)),1000);p.advance(1000);
  for(int i=0;i<3;i++){assertEquals(i*10,starts.get(i).y);assertEquals(i*10,ends.get(i).y);}p.cleanup();
 }
 @Test void sourceSlotIndexAvoidsScanningUnrelatedShipsShots(){
  var f=new CoopD11AWWeaponsTest.Rig();var n=new CoopCombatNativeWeapons(f.engine,s->true,s->false,()->0);
  for(int i=0;i<600;i++)f.shot(api(ShipAPI.class,(m,a)->null),f.weapon,new Vector2f(20,30));var expected=f.nativeShot();n.observe(1000);
  assertSame(expected,n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,1016).object());assertTrue(n.statistics().contains("claimCandidatesChecked=1 "),n.statistics());
  System.out.println("BA_SIMULATION lookupCandidates=1 oldFullScanCandidates=601 unrelatedSources=600");n.cleanup();
 }
 @Test void shotIndexRebuildDropsExpiredUnclaimedCandidates(){var f=new CoopD11AWWeaponsTest.Rig();var n=f.registry();f.nativeShot();n.observe(1000);n.observe(2100);n.observe(3000);assertNull(n.claim(CoopD11UNativePresentationTest.bullet(),f.ship,3010).object());n.cleanup();}
 @Test void freshAndReleasedBurstFlagsBothRemainRepresentable(){var weapon=CoopD11AQRegressionTest.weapon(3,false,true);assertTrue(CoopCombatWeaponBits.active(weapon));assertFalse(CoopCombatWeaponBits.active(api(WeaponAPI.class,(m,a)->null)));}
}
