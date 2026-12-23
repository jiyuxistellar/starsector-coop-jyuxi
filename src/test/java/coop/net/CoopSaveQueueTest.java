package coop.net;

import coop.testing.RecordingNetService;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaveQueueTest {
    @Test void readOnlyPollWaitsInOrderAndActualUpdatesStillBlock() {
        var net=new RecordingNetService(CoopConnectionRole.HOST);
        var seen=new ArrayList<Long>();
        var q=new CoopInboundSchedule(net,x->seen.add(x.message().seq()),x->x);
        net.inbound.add(new CoopMessages.Message(CoopMessages.Type.FACTION_REL_DELTA,"s",1,0,"{\"diplomacySync\":\"ASK\"}"));
        net.inbound.add(new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"s",2,0,"{}"));
        q.drainSave(x->seen.add(x.message().seq()));
        assertEquals(List.of(2L),seen);
        for(var type:List.of(CoopMessages.Type.FACTION_REL_DELTA,CoopMessages.Type.MARKET_TXN,
                CoopMessages.Type.BATTLE_RESULT,CoopMessages.Type.REWARD_POOL,CoopMessages.Type.SESSION_LEAVE)) {
            net.inbound.add(new CoopMessages.Message(type,"s",3,0,"{\"diplomacySync\":\"LIVE\"}"));
            assertThrows(IllegalStateException.class,()->q.drainSave(x->fail()));
        }
        q.drainCampaign();
        assertEquals(List.of(2L,1L,3L,3L,3L,3L,3L),seen);
    }

    private CoopMessages.Message reward(String body,long seq){
        return new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,"s",seq,0,
                "{\"body\":\"" + CoopJson.escape(body) + "\"}");
    }
    @Test void aReadOnlyPermitQueryStaysQueuedButCannotStarveTheCutReply(){
        var net=new RecordingNetService(CoopConnectionRole.HOST);
        var seen=new ArrayList<Long>();
        var q=new CoopInboundSchedule(net,x->seen.add(x.message().seq()),x->x);
        net.inbound.add(reward("{\"action\":\"SYNC\",\"permits\":[\"p\"]}",1));
        net.inbound.add(new CoopMessages.Message(CoopMessages.Type.SAVE_CUT_REPLY,"s",2,0,"{}"));
        q.drainSave(x->seen.add(x.message().seq()));
        assertEquals(List.of(2L),seen);
        q.drainCampaign();
        assertEquals(List.of(2L,1L),seen);
        for(var payload:List.of("{\"action\":\"SYNC\",\"permits\":[1]}","invalid",
                "{\"action\":\"SYNC\",\"permits\":[],\"pool\":{}}",
                "{\"action\":\"OFFER\"}","{\"action\":\"ACK\"}","{\"action\":\"CLAIM\"}",
                "{\"action\":\"ASSETS\"}","{\"action\":\"STATE\"}","{\"action\":\"PERMIT\"}")){
            net.inbound.add(reward(payload,3));
            assertThrows(IllegalStateException.class,()->q.drainSave(x->fail()));
            q.drainCampaign();
        }
        assertEquals(11,seen.size());
    }
}
