package coop.rewards;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopIsolatedJournalTest {
    @Test void existingEvidenceIsNeverReplaced() {
        for(String key:List.of(CoopSharedRewardService.ROOT,CoopRewardLossDelivery.IN,
                CoopRewardLossDelivery.OUT,CoopRewardLossDelivery.ACK,CoopRewardLossDelivery.PROOF)) {
            Map<String,Object> data=new HashMap<>();
            for(Object value:new Object[]{null,"old",List.of("original"),12L}) {
                data.put(key,value);
                assertThrows(IllegalStateException.class,()->CoopRewardLossDelivery.journal(data,key));
                assertTrue(data.containsKey(key));
                assertSame(value,data.get(key));
            }
            data.clear();
            var map=CoopRewardLossDelivery.journal(data,key);
            assertSame(map,data.get(key));
            map.put("receipt","original");
            assertSame(map,CoopRewardLossDelivery.journal(data,key));
            assertEquals("original",map.get("receipt"));
        }
    }

    @Test void damagedJournalRowsSurviveReopen() {
        for(Object invalid:new Object[]{null,12L,"",List.of("receipt")}) {
            var rows=new LinkedHashMap<String,Object>();
            rows.put("valid","original");
            rows.put("bad",invalid);
            for(int restart=0;restart<2;restart++){
                var data=new HashMap<String,Object>();
                data.put("q",rows);
                assertThrows(IllegalStateException.class,()->CoopRewardLossDelivery.journal(data,"q"));
                assertSame(rows,data.get("q"));
                assertSame(invalid,rows.get("bad"));
                assertEquals("original",rows.get("valid"));
            }
        }
    }

    @Test void droppedWriteCannotReturnADetachedJournal() {
        Map<String,Object> data=new HashMap<>() {
            @Override public Object putIfAbsent(String key,Object value){return null;}
        };
        assertThrows(IllegalStateException.class,()->CoopRewardLossDelivery.journal(data,"q"));
        assertTrue(data.isEmpty());
    }
}
