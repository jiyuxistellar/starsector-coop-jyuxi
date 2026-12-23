package coop.rewards;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopSharedRewardService.announcementTargets;

class CoopPoolAnnouncementTest {
    private static CoopRewardJson.ObjectValue pool(boolean resolved,String acknowledgements) {
        return new CoopRewardJson.ObjectValue("{\"players\":[\"A\",\"B\"],\"resolved\":"+resolved+
                ",\"acks\":[\"H\""+acknowledgements+"]}");
    }
    @Test void complementaryRepairReceiptsFromD3DoNotRegenerateEachOthersAcks(){
        var a=pool(true,",\"A\"");
        var b=pool(true,",\"B\"");
        String sa=a.toString(),sb=b.toString();
        assertEquals(Set.of("B"),announcementTargets(a,"H",true));
        assertEquals(Set.of("A"),announcementTargets(b,"H",true));
        assertEquals(Set.of("A","B"),announcementTargets(a,"H",false));
        assertEquals(sa,a.toString());assertEquals(sb,b.toString());
    }
    @Test void unresolvedFirstAndMissingResultsRemainReachable(){
        assertEquals(Set.of("A","B"),announcementTargets(pool(false,",\"A\""),"H",true));
        assertEquals(Set.of("A","B"),announcementTargets(pool(true,""),"H",true));
        assertEquals(Set.of(),announcementTargets(pool(true,",\"A\",\"B\""),"H",true));
    }
}
