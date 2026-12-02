package coop.combat;
import com.fs.starfarer.api.combat.*;
import coop.util.CoopPerformanceDiagnostics;
import org.junit.jupiter.api.Test;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DACapacityTest{
 long[] counters()throws Exception{var f=CoopPerformanceDiagnostics.class.getDeclaredField("CAPACITY");f.setAccessible(true);return (long[])f.get(null);}
 ShipAPI ship(int id,List<WeaponAPI> weapons){return api(ShipAPI.class,(m,a)->switch(m){case "getId","getFleetMemberId"->"ship-"+id;case "isAlive"->true;case "getAllWeapons"->weapons;default->null;});}
 CombatEngineAPI engine(List<ShipAPI> ships,List<MissileAPI> missiles,List<DamagingProjectileAPI> projectiles,List<BeamAPI> beams){return api(CombatEngineAPI.class,(m,a)->switch(m){case "getShips"->ships;case "getMissiles"->missiles;case "getProjectiles"->projectiles;case "getBeams"->beams;default->null;});}
 @Test void omittedShipsAreCountedAndExistingLimitUnchanged()throws Exception{var ships=new ArrayList<ShipAPI>();for(int i=0;i<260;i++)ships.add(ship(i,List.of()));var c=counters();synchronized(c){long before=c[0];var f=new CoopCombatAuthorityCapture().capture(engine(ships,List.of(),List.of(),List.of()),"s","b","h",1,x->null);assertEquals(256,f.entities().size());assertEquals(before+4,c[0]);}}
 @Test void skippedMissileAlsoInProjectileListIsCountedOnce()throws Exception{var ships=new ArrayList<ShipAPI>();for(int i=0;i<256;i++)ships.add(ship(i,List.of()));var missile=api(MissileAPI.class,(m,a)->m.equals("isFizzling")?true:null);var c=counters();synchronized(c){long a=c[1],b=c[2];new CoopCombatAuthorityCapture().capture(engine(ships,List.of(missile),List.of(missile),List.of()),"s","b","h",1,x->null);assertEquals(a,c[1]);assertEquals(b,c[2]);}}
 @Test void excessWeaponSlotsAreCounted()throws Exception{var weapons=new ArrayList<WeaponAPI>();for(int i=0;i<600;i++){final int n=i;weapons.add(api(WeaponAPI.class,(m,a)->m.equals("getId")?"w-"+n:null));}var c=counters();synchronized(c){long before=c[3];var f=new CoopCombatAuthorityCapture().capture(engine(List.of(ship(1,weapons)),List.of(),List.of(),List.of()),"s","b","h",1,x->null);assertTrue(f.weapons().isEmpty());assertTrue(f.entities().isEmpty());assertEquals(before+600,c[3]);}}
 @Test void excessValidBeamsAreCounted()throws Exception{var beam=api(BeamAPI.class,(m,a)->m.equals("getFrom")||m.equals("getTo")?new Vector2f():null);var c=counters();synchronized(c){long before=c[4];var f=new CoopCombatAuthorityCapture().capture(engine(List.of(),List.of(),List.of(),Collections.nCopies(270,beam)),"s","b","h",1,x->null);assertEquals(256,f.beams().size());assertEquals(before+14,c[4]);}}
 @Test void retainedShortLivedShotOmissionIsCounted()throws Exception{
  var ships=new ArrayList<ShipAPI>();for(int i=0;i<256;i++)ships.add(ship(i,List.of()));
  var capture=new CoopCombatAuthorityCapture();var shot=api(MissileAPI.class,(m,a)->null);
  var shots=CoopCombatAuthorityCapture.class.getDeclaredField("observedShots");shots.setAccessible(true);
  ((Map<DamagingProjectileAPI,CoopCombatAuthorityFrame.EntityState>)shots.get(capture)).put(shot,CoopD11ANRegressionTest.missile());
  var times=CoopCombatAuthorityCapture.class.getDeclaredField("observedShotMillis");times.setAccessible(true);
  ((Map<DamagingProjectileAPI,Long>)times.get(capture)).put(shot,100L);
  var c=counters();synchronized(c){long before=c[1];var frame=capture.capture(engine(ships,List.of(),List.of(),List.of()),"s","b","h",1,x->null,100);
   assertEquals(256,frame.entities().size());assertEquals(before+1,c[1]);}
 }

}
