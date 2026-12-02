package coop.combat;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DVMoteTest {
 @Test void orbitingSystemMoteTurningAcrossItsAuthorityHeadingIsNotDestroyedAndRespawned(){
  var source=api(ShipAPI.class,(m,a)->switch(m){case "getAllWeapons"->List.of();case "getLocation","getVelocity"->new Vector2f();default->null;});var spec=api(WeaponSpecAPI.class,(m,a)->m.equals("getWeaponId")?"motelauncher":null);
  var at=new Vector2f(20,30);var velocity=new Vector2f(100,0);var missile=api(MissileAPI.class,(m,a)->switch(m){case "getSource"->source;case "getWeaponSpec"->spec;case "getProjectileSpecId"->"mote";case "getLocation"->at;case "getVelocity"->velocity;default->null;});int[] spawned={0},removed={0};
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getMissiles"->List.of(missile);case "getProjectiles","getShips"->List.of();case "isEntityInPlay"->a[0]==missile;case "spawnProjectile"->{spawned[0]++;yield missile;}case "removeEntity"->{removed[0]++;yield null;}default->null;});
  var state=new CoopCombatAuthorityFrame.EntityState("mote","",CoopSharedCombatFrame.EntityKind.MISSILE,CoopSharedCombatFrame.Side.FRIENDLY,"mote","",20,30,-100,0,180,0,1,0,0,true).withOrigin("source","","motelauncher");
  var p=new CoopCombatNativePresentation(engine,id->source);p.nativeWeapons(s->true,s->false,()->0);p.offer(CoopD11UNativePresentationTest.frame(1,List.of(state),List.of(),List.of(),List.of()),1000);p.advance(1000);assertEquals(0,spawned[0]);assertEquals(0,removed[0]);assertTrue(p.statistics().contains("missileDirectionRebuilds=0"));
 }
}
