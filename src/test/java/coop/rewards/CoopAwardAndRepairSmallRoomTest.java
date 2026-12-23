package coop.rewards;

import java.util.*;
import org.junit.jupiter.api.*;

class CoopAwardAndRepairSmallRoomTest {
    @TestFactory List<DynamicTest> independentWalletsAndRepairChoices() {
        var result=new ArrayList<DynamicTest>();
        for (int count:List.of(2,3)) for (int roster=1;roster<(1<<count);roster++) {
            int mask=roster;
            for(int i=0;i<count;i++) if ((mask&(1<<i))!=0) {
                int owner=i;
                result.add(DynamicTest.dynamicTest(count+"p/award/"+mask+"/initiator="+i,
                        ()->CoopD11BSFourPlayerRewardsMatrixTest.run(mask,owner,count)));
            }
            for(int chosen=0;chosen<(1<<count);chosen++) if ((chosen&~mask)==0) {
                int repairs=chosen;
                result.add(DynamicTest.dynamicTest(count+"p/repair/"+mask+"/chosen="+chosen,
                        ()->CoopD11DBRepairMatrixTest.run(mask,repairs,count)));
            }
        }
        return result;
    }
}
