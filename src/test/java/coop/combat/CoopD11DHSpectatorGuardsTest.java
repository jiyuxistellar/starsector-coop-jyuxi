package coop.combat;
import org.junit.jupiter.api.*;
import java.util.stream.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DHSpectatorGuardsTest {
 @TestFactory Stream<DynamicTest> noInferredVictoryForIncompleteOrUnsafeScene(){return IntStream.range(0,7).mapToObj(n->DynamicTest.dynamicTest("guard="+n,()->{
  var scene=new CoopD11DHExistingPathsTest.Scene();var exit=new CoopCombatSpectatorExit();exit.victory(scene.engine,"b",100,scene::remote);
  scene.enemy=false;switch(n){case 0->scene.enemy=true;case 1->scene.reserve=true;case 2->scene.local=true;case 3->scene.friendly=false;case 4->scene.paused=true;case 5->scene.dialog=true;case 6->{exit=new CoopCombatSpectatorExit();}}
  assertFalse(exit.victory(scene.engine,"b",200,scene::remote));assertFalse(exit.victory(scene.engine,"b",5000,scene::remote));assertEquals(0,scene.ends);
 }));}
}
