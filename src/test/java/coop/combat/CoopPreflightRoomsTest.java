package coop.combat;

import com.fs.starfarer.api.Global;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.Stream;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11DFRoomLifecycleMatrixTest.*;
import static coop.combat.CoopD11DFRoomLifecycleMatrixTest.Choice.*;
import static org.junit.jupiter.api.Assertions.*;

/** Drive the existing dialogue and protocol harness with only H+A or H+A+B from construction. */
class CoopPreflightRoomsTest {
    @TestFactory Stream<DynamicTest> campaignRoutes() {
        List<DynamicTest> tests=new ArrayList<>();
        for (int n=2;n<=3;n++) for (boolean station:List.of(false,true)) for (int origin=0;origin<n;origin++) {
            for (int code=0;code<(1<<(2*(n-1)));code++) {
                int v=code;
                List<Choice> choices=new ArrayList<>();
                for (int i=0;i<n;i++) {
                    if (i==origin) choices.add(JOIN);
                    else { choices.add(Choice.values()[v&3]); v>>=2; }
                }
                if (n==2 && choices.get(0)!=JOIN) continue;
                var item=new Case(n,origin,station,choices);
                tests.add(DynamicTest.dynamicTest(item.label(),()->run(item)));
            }
        }
        return tests.stream();
    }
    private void run(Case item) throws Exception {
        var harness=new CoopD11DFRoomLifecycleMatrixTest();
        harness.setup();
        try(var r=new Rig(item.count())) {
            r.h.session.recordSeedLock(123,"seed","fp");
            var seats=new LinkedHashSet<String>();
            for (int i=0;i<item.count();i++) if (item.choices().get(i)==JOIN) seats.add(r.ends.get(i).id());
            if (item.choices().get(0)==JOIN) harness.standard(r,r.ends,item,seats);
            else harness.delegated(r,r.ends,item,seats);
            if (seats.size()>1 && !item.choices().contains(UNANSWERED)) {
                assertTrue(r.saved.containsKey(CoopPursuitOrders.KEY),item.label());
                assertEquals(1,CoopPursuitOrders.orders(r.saved).size());
            }
        } finally {harness.reset();}
    }
}
