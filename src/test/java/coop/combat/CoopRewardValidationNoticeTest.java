package coop.combat;

import coop.rewards.CoopSharedRewardService;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Campaign notice transitions use real reward status, injected campaign time and existing banner queue. */
class CoopRewardValidationNoticeTest {
    @Test void pendingAuthorityNoticeEntersOnceClearsAndResumesWithoutModalOrCompletionLie() throws Exception {
        try(var r=new Rig()) {
            var service=new CoopSharedRewardService(r.a.net,r.a.session);var bridge=CoopD11BQPursuitTest.fresh(r.a,r);set(bridge,"rewards",service);
            Map<String,String> pools=new LinkedHashMap<>();r.saved.put("coop.sharedRewardPools.v1",pools);
            var pool=new JSONObject().put("authority",r.h.id()).put("producer",r.a.id()).put("escrow","READY").put("accepted",false);
            pools.put("pending",pool.toString());
            var banners=(Deque<String>)get(bridge,"pendingBanners");
            bridge.updateRewardValidationNotice(true,0);assertEquals(1,banners.size());assertEquals(true,get(bridge,"rewardValidationWaiting"));
            assertTrue(banners.peek().contains("等待主机校验结算"));
            for(int tick=1;tick<1000;tick++)bridge.updateRewardValidationNotice(true,tick);
            assertEquals(1,banners.size(),"polling and an unchanged pending report must not spam campaign messages");
            pool.put("accepted",true);pools.put("pending",pool.toString());bridge.updateRewardValidationNotice(true,1000);
            assertEquals(false,get(bridge,"rewardValidationWaiting"));assertEquals(1,banners.size(),"clearing is not an extra modal or completion message");
            pool.put("accepted",false);pools.put("pending",pool.toString());bridge.updateRewardValidationNotice(true,2000);assertEquals(2,banners.size());
            bridge.updateRewardValidationNotice(false,2001);assertEquals(false,get(bridge,"rewardValidationWaiting"));assertEquals(2,banners.size(),"disconnect never claims validation completed");
            bridge.updateRewardValidationNotice(true,2002);assertEquals(3,banners.size(),"same campaign pending state remains visible after reconnect");
            pools.clear();bridge.updateRewardValidationNotice(true,3002);assertEquals(false,get(bridge,"rewardValidationWaiting"));
            bridge.close();bridge.updateRewardValidationNotice(true,4002);assertEquals(false,get(bridge,"rewardValidationWaiting"));
        }
    }

    @Test void unparticipatingHostNeverGetsAValidationNoticeForGuestPool() throws Exception {
        try(var r=new Rig()) {
            var service=new CoopSharedRewardService(r.h.net,r.h.session);var bridge=CoopD11BQPursuitTest.fresh(r.h,r);set(bridge,"rewards",service);
            r.saved.put("coop.sharedRewardPools.v1",Map.of("guest",new JSONObject().put("authority",r.h.id()).put("producer",r.a.id()).put("escrow","READY").put("accepted",false).toString()));
            bridge.updateRewardValidationNotice(true,0);assertEquals(false,get(bridge,"rewardValidationWaiting"));assertTrue(((Deque<?>)get(bridge,"pendingBanners")).isEmpty());
        }
    }
}
