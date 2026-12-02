package coop.time;

import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Calls the real native accept chain from the actual API JAR, never an override. */
class CoopNativeBountyAccept312Test {
    @TestFactory Stream<DynamicTest> realNativeAccept() {
        List<DynamicTest> cases=new ArrayList<>();
        for(String id:List.of("ucb","mcb")) {
            cases.add(DynamicTest.dynamicTest(id+"-missing-difficulty",()->{
                try(var w=new NativeBountyAcceptFixture(id,NativeBountyAcceptFixture.memory(new LinkedHashMap<>()))) {
                    assertEquals(BaseCustomBounty.class,w.bounty.getClass().getMethod("accept",com.fs.starfarer.api.campaign.InteractionDialogAPI.class,Map.class).getDeclaringClass());
                    var error=assertThrows(NullPointerException.class,()->w.bounty.accept(w.dialog,w.memoryMap));
                    assertEquals("Name is null",error.getMessage());
                    assertTrue(Arrays.stream(error.getStackTrace()).anyMatch(e->e.getClassName().equals(BaseCustomBounty.class.getName())&&e.getMethodName().equals("accept")));
                    assertNull(w.bounty.getCurrentStage());assertTrue(w.effects.isEmpty());assertTrue(w.intel.isEmpty());assertTrue(w.scripts.isEmpty());
                }
            }));
            for(var choice:BaseCustomBounty.DifficultyChoice.values())cases.add(DynamicTest.dynamicTest(id+"-"+choice,()->{
                try(var w=new NativeBountyAcceptFixture(id,NativeBountyAcceptFixture.memory(new LinkedHashMap<>()))) {
                    assertEquals(BaseCustomBounty.class,w.bounty.getClass().getMethod("accept",com.fs.starfarer.api.campaign.InteractionDialogAPI.class,Map.class).getDeclaringClass());
                    w.choose(choice);w.bounty.accept(w.dialog,w.memoryMap);
                    assertEquals(BaseCustomBounty.Stage.BOUNTY,w.bounty.getCurrentStage());
                    assertEquals(10000*(choice.ordinal()+1),w.bounty.getCreditsReward());
                    assertSame(w.alternatives.get(choice),w.notifiedData);
                    assertTrue(w.generatorAlternativesReleased());
                    assertEquals(List.of(w.bounty),w.intel);assertEquals(List.of(w.bounty),w.scripts);
                    List<String> expected=new ArrayList<>();
                    for(var other:BaseCustomBounty.DifficultyChoice.values())if(other!=choice)expected.add("abort:"+other+":false");
                    expected.add("creator.accepted:"+choice);expected.add("fleet.listener:"+choice);expected.add("intel.add");expected.add("script.add");
                    assertEquals(expected,w.effects);
                    assertEquals(Boolean.TRUE,w.fleetMemory.get(choice).get("$"+id+"_target"));
                }
            }));
        }
        return cases.stream();
    }
}
