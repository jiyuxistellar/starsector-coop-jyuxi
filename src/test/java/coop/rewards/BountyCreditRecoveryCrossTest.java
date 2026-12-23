package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.api.campaign.*;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class BountyCreditRecoveryCrossTest {
    @TestFactory Stream<DynamicTest> interruptedPrivateGrantsAreAcknowledgedAtMostOnce() {
        return Stream.of(0,1,2).flatMap(index->Stream.of("fresh","confirmed","changed","old","throw-after").map(mode->
                DynamicTest.dynamicTest(index+" / "+mode,()->{
            try(var rig=new CoopD11BGBountyTest.Rig()){
                var seat=List.of(rig.p.a,rig.p.b,rig.p.c).get(index);var journal=new HashMap<String,String>();
                seat.world.saved.put(CoopSharedBountyRewards.RECEIPTS,journal);
                var wallet=new MutableValue("confirmed".equals(mode)?8020f:20f){
                    @Override public void add(float amount){super.add(amount);if("throw-after".equals(mode))throw new IllegalStateException("offline injected after credit");}
                };
                var cargo=ApiProxies.proxy(CargoAPI.class,(n,a)->n.equals("getCredits")?wallet:null);
                var fleet=ApiProxies.proxy(CampaignFleetAPI.class,(n,a)->n.equals("getCargo")?cargo:null);
                var sector=ApiProxies.proxy(SectorAPI.class,(n,a)->switch(n){case "getPersistentData"->seat.world.saved;case "getPlayerFleet"->fleet;default->null;});
                Global.setSector(sector);
                String operation=UUID.randomUUID().toString(),authority=rig.p.host.id(),key=authority+":"+seat.id()+":"+operation;
                var grant=new ObjectValue().put("id",operation).put("authority",authority).put("player",seat.id()).put("amount",8000);
                if(Set.of("confirmed","changed","old").contains(mode)){
                    var prior=new ObjectValue().put("amount",8000).put("state","APPLYING");
                    if(!"old".equals(mode))prior.put("after",Float.toHexString(8020f));
                    journal.put(key,prior.toString());
                }
                var outsider=List.of(rig.p.a,rig.p.b,rig.p.c).get((index+1)%3);
                var m=rig.manager(seat);m.handle("BOUNTY_GRANT",grant,outsider.id());assertTrue(seat.net.queue.isEmpty());
                m.handle("BOUNTY_GRANT",grant,authority);rig.manager(seat).handle("BOUNTY_GRANT",grant,authority);
                boolean accepted=!Set.of("old","changed").contains(mode);
                assertEquals(accepted?8020f:20f,wallet.get());
                assertEquals(accepted?"APPLIED":"APPLYING",new ObjectValue(journal.get(key)).getString("state"));
                assertEquals(accepted?2:0,seat.net.queue.size());assertEquals(1,journal.size());
            }
        })));
    }
}
