package coop.net;

import coop.testing.*;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopDeferredCut24Test {
    @ParameterizedTest @ValueSource(strings={"CLAIM","ASSET_ACK","OFFER","STATE","QUERY"})
    void aSecondCutCannotForgetTheDeferredMutation(String action) throws Exception {
        var session=TestSessions.activeHostSession();
        var net=new RecordingNetService(CoopConnectionRole.HOST);
        var pump=new CoopNetPump(net,session,()->10000L);
        var data=new LinkedHashMap<String,Object>();
        var sector=ApiProxies.proxy(SectorAPI.class,(method,args)->method.equals("getPersistentData")?data:null);
        try {
            pump.preflightRoomSave(sector);pump.captureRoomSave(sector);pump.finishRoomSave(true);
            Object prior=data.get(CoopRoomSaveCut.KEY);assertNotNull(prior);
            var field=CoopNetPump.class.getDeclaredField("inboundSchedule");
            field.setAccessible(true);
            var q=(CoopInboundSchedule)field.get(pump);
            boolean query="QUERY".equals(action);
            String inner=query?"{\"action\":\"SYNC\",\"permits\":[]}":"{\"action\":\""+action+"\"}";
            net.inbound.add(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,session.sessionId(),40,0,
                    "{\"body\":\""+CoopJson.escape(inner)+"\"}").withSenderId("guest-player"));
            if(query)q.drainSave(x->fail());
            else assertThrows(IllegalStateException.class,()->q.drainSave(x->fail()));
            for(int retry=0;retry<2;retry++){
                if(query)pump.preflightRoomSave(sector);
                else assertThrows(IllegalStateException.class,()->pump.preflightRoomSave(sector));
                pump.finishRoomSave(false);assertEquals(prior,data.get(CoopRoomSaveCut.KEY));
            }
            // Only the normal campaign dispatch consumes the pending input, never the retry.
            q.drainCampaign();
            pump.preflightRoomSave(sector);pump.captureRoomSave(sector);pump.finishRoomSave(true);
            assertTrue(CoopRoomSaveCut.intact(data));
        }finally{pump.close();}
    }
}
