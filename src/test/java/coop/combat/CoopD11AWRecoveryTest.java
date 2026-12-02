package coop.combat;
import org.junit.jupiter.api.Test;
import com.fs.starfarer.api.combat.*;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11AWRecoveryTest {
 @Test void nativeWeaponSwitchDoesNotDisableExistingMovementOrAuthorityHealth(){String key="coop.combat.nativeWeapons",old=System.getProperty(key);try{System.setProperty(key,"false");var r=new CoopD11AVRuntimeTest.Rig();var p=r.replica("host");p.offer(CoopD11AERuntimeTest.frame(7,0),1000);p.localFireMask(1);p.advance(1000);r.blocked.clear();p.advance(1016);assertTrue(r.blocked.contains(ShipCommand.FIRE));assertFalse(r.blocked.contains(ShipCommand.ACCELERATE));assertEquals(CollisionClass.NONE,r.f.collision);assertEquals(123f,r.f.writes.get("setHitpoints"));p.cleanup();}finally{if(old==null)System.clearProperty(key);else System.setProperty(key,old);}}
 @Test void unexpectedLocalHulkRequestsAuthorityRebuildRatherThanDeclaringTheShipDead(){var r=new CoopD11AVRuntimeTest.Rig();boolean[] hulk={false};int[] acks={0};var ship=(ShipAPI)Proxy.newProxyInstance(ShipAPI.class.getClassLoader(),new Class[]{ShipAPI.class},(p,m,a)->m.getName().equals("isHulk")?hulk[0]:m.invoke(r.ship,a));var engine=(CombatEngineAPI)Proxy.newProxyInstance(CombatEngineAPI.class.getClassLoader(),new Class[]{CombatEngineAPI.class},(p,m,a)->switch(m.getName()){case "getShips"->List.of(ship);case "getPlayerShip"->ship;case "isEntityInPlay"->a[0]==ship;default->m.invoke(r.engine,a);});var p=new CoopCombatEngineReplica(engine,"host",removal->acks[0]++);var frame=CoopD11AERuntimeTest.frame(7,0);p.offer(frame,1000);p.advance(1000);hulk[0]=true;assertFalse(p.present(ship));assertTrue(p.missingEntityIds().contains(frame.entities().get(0).entityId()));assertEquals(0,acks[0]);assertEquals(123f,r.f.writes.get("setHitpoints"));hulk[0]=false;p.cleanup();}
}
