package coop.net;

import coop.testing.*;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopDeferredCut24Test {
    @ParameterizedTest @ValueSource(strings={"CLAIM","ASSET_ACK","OFFER","STATE","QUERY","LOSS_ACK","LOSS_STATE","WORLD_PREPARE","WORLD_REVIEW","WORLD_RECEIPT"})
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
            if(action.startsWith("WORLD_")){
                net.inbound.clear();
                net.inbound.add(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,session.sessionId(),40,0,inner)
                        .withSenderId("guest-player"));
            }
            if(query)q.drainSave(x->fail());
            else assertTrue(assertThrows(IllegalStateException.class,()->q.drainSave(x->fail())).getMessage().contains(action));
            for(int retry=0;retry<2;retry++){
                if(query)pump.preflightRoomSave(sector);
                else assertTrue(assertThrows(IllegalStateException.class,()->pump.preflightRoomSave(sector)).getMessage().contains(action));
                pump.finishRoomSave(false);assertEquals(prior,data.get(CoopRoomSaveCut.KEY));
            }
            // Only the normal campaign dispatch consumes the pending input, never the retry.
            q.drainCampaign();
            pump.preflightRoomSave(sector);pump.captureRoomSave(sector);pump.finishRoomSave(true);
            assertTrue(CoopRoomSaveCut.intact(data));
            assertNotEquals(prior,data.get(CoopRoomSaveCut.KEY));
            Object next=data.get(CoopRoomSaveCut.KEY);
            pump.preflightRoomSave(sector);pump.captureRoomSave(sector);pump.finishRoomSave(true);
            assertTrue(CoopRoomSaveCut.intact(data));assertNotEquals(next,data.get(CoopRoomSaveCut.KEY));
        }finally{pump.close();}
    }

    @ParameterizedTest @ValueSource(strings={"ASSETS","OFFER","STATE","LOSS_STATE","SYNC","QUERY","deep","malformed"})
    void rewardDisplayLabelsCannotMakeANonQueryReadOnly(String action){
        var net=new RecordingNetService(CoopConnectionRole.HOST);
        var q=new CoopInboundSchedule(net,x->fail("campaign dispatch inside save"),x->x);
        String wire=switch(action){
            case "SYNC" -> "{\"action\":\"SYNC\",\"permits\":[1.5]}";
            case "deep" -> "{\"action\":\"ASSETS\",\"field\":"+"[".repeat(70)+"false"+"]".repeat(70)+"}";
            case "malformed" -> "{\"action\":\"ASSETS\",\"field\":[";
            default -> "{\"inventory\":{\"hp\":0.25,\"armed\":false,\"name\":\"[quote\\\"/]\"},\"action\":\""+action+"\"}";
        };
        String label=switch(action){
            case "ASSETS","OFFER","STATE","LOSS_STATE" -> action;
            default -> "OTHER";
        };
        net.inbound.add(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,"room",41,0,
                "{\"body\":\""+CoopJson.escape(wire)+"\"}").withSenderId("A"));
        String expected="REWARD_POOL/"+label+" #41";
        assertTrue(assertThrows(IllegalStateException.class,()->q.drainSave(x->fail())).getMessage().contains(expected));
        assertTrue(assertThrows(IllegalStateException.class,q::checkDeferredBeforeSave).getMessage().contains(expected));
    }
}
