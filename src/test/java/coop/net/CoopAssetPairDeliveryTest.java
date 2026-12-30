package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import coop.combat.CoopAllyLossApplier;
import coop.rewards.CoopAssetPairTrace;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.net.Coop274LossPumpTest.api;
import static coop.rewards.CoopAssetPairTrace.field;
import static org.junit.jupiter.api.Assertions.*;

class CoopAssetPairDeliveryTest {
    @ParameterizedTest @ValueSource(booleans={false,true})
    void actualOwnerDebitAndReusedIdAfterReplayRemainDistinct(boolean trace)throws Exception{
        try(var log=new CoopAssetPairTrace(trace);var r=new Coop274LossPumpTest.Rig()){
            var members=new ArrayList<FleetMemberAPI>();
            members.add(api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"x":null));
            int[] writes={0};
            var data=api(FleetDataAPI.class,(m,a)->switch(m){
                case "getMembersListCopy"->List.copyOf(members);
                case "removeFleetMember"->{writes[0]++;members.remove(a[0]);yield null;}
                default->null;
            });
            var cargo=api(CargoAPI.class,(m,a)->m.equals("getCrew")?188:null);
            var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getCargo"->cargo;case "getFleetData"->data;default->null;
            });
            var old=Global.getSector();
            Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
                case "getPlayerFleet"->fleet;case "getPersistentData"->r.disk;case "getCampaignUI"->old.getCampaignUI();default->null;
            }));
            r.pump.installAllyFleetOpsForTest(()->CoopAllyLossApplier.ops(fleet));
            var packet=r.message("self:771",true);
            r.blocked=true;r.bridge.handle(packet);
            assertEquals(0,writes[0]);assertEquals(0,r.acks());
            r.blocked=false;r.flush();assertEquals(1,writes[0]);assertTrue(members.isEmpty());
            assertEquals(true,r.disk.get(r.receipt("self:771")));
            var replacement=api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"x":null);
            members.add(replacement);
            r.bridge.handle(packet);r.bridge.handle(packet);
            assertEquals(List.of(replacement),members);assertEquals(1,writes[0]);assertEquals(2,r.acks());
            if(!trace){assertTrue(log.lines.isEmpty());return;}
            var before=log.one("stage=OWNER_BEFORE ","present=1","sourceCrew=188");
            var after=log.one("stage=OWNER_AFTER ","present=0","sourceCrew=188");
            var replay=log.one("stage=OWNER_ACK ","present=1");
            for(var key:List.of("op","round","member","owner")){
                assertEquals(field(before,key),field(after,key));
                assertEquals(field(before,key),field(replay,key));
                assertNotEquals("?",field(before,key));
            }
            assertNotEquals(field(before,"ref"),field(replay,"ref"));
        }
    }
}
