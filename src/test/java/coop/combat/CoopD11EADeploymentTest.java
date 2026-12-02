package coop.combat;
import org.junit.jupiter.api.Test;
import com.fs.starfarer.api.combat.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.lwjgl.util.vector.Vector2f;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11EADeploymentTest {
 @Test void sharedHudUsesAuthorityLedgerInsteadOfLocalUnconfirmedNativeCost(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var scene=new CoopD11DTRuntimeTest.Scene(List.of(r.h,r.a));scene.local(r.a);var hud=new AtomicReference<String>();
  var own=scene.roster.stream().filter(m->scene.memberOwners.get(m).equals(r.a.id())).findFirst().orElseThrow();scene.manager.spawnFleetMember(own,new Vector2f(),270,0);
  var engine=api(CombatEngineAPI.class,(m,a)->switch(m){case "getFleetManager"->scene.manager;case "getShips"->scene.ships;case "isEntityInPlay"->true;case "maintainStatusForPlayerShip"->{hud.set((String)a[3]);yield null;}default->null;});
  var runtime=new CoopSharedDeploymentRuntime(r.a.net,r.a.session);runtime.tick(engine,"b",false,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,100);
  runtime.pool.charge(new CoopBattleEntityId(r.h.id(),"authority-hull").wireKey(),75);
  runtime.tick(engine,"b",false,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,201);assertEquals(525,runtime.pool.remaining());assertEquals("剩余 525.0 / 600",hud.get());
  runtime.tick(engine,"b",false,r.h.id(),Set.of(r.h.id(),r.a.id()),scene::key,scene::resolve,1201);assertEquals("剩余 525.0 / 600",hud.get());
 }}
}
