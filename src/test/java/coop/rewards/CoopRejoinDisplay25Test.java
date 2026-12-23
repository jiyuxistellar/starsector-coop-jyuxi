package coop.rewards;
import coop.combat.CoopBattleIdentity;
import coop.session.CoopPlayerInfo;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopRejoinDisplay25Test {
    @ParameterizedTest @ValueSource(strings={"absent","renamed","legacy","no-labels"})
    void showOwnerAfterExpiryWithoutChangingTheRoll(String mode) {
        try(var p=new CoopD11BKExperienceTest.Game(3)){
            var h=p.host.session;
            h.peerRegistry().register(new CoopPlayerInfo(p.a.id(),"Ajax"));
            h.peerRegistry().register(new CoopPlayerInfo(p.b.id(),"Beacon"));
            var roster=Set.of(p.a.id(),p.b.id());
            var round=CoopBattleIdentity.createId(h.sessionId(),p.a.id(),5667);
            var id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),roster,round);
            p.host.rewards.sealBattleParticipants(id,roster);
            p.host.rewards.freezeParticipation(id,round,Map.of(p.a.id(),"74cd",p.b.id(),"7505"));
            p.host.rewards.commitBattleSettlement(id);
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            assertTrue(h.removePeer(p.b.id()));
            if(mode.equals("renamed"))h.peerRegistry().register(new CoopPlayerInfo(p.b.id(),"Changed"));
            p.cargo(id,roster);p.deliver(p.a,p.host);
            String pool=p.pool().getString("id");
            if(!mode.equals("renamed"))h.peerRegistry().register(new CoopPlayerInfo(p.b.id(),"Changed"));
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            for(var end:p.guests){end.use();end.rewards.submitChoice(pool,Set.of("cargo-0"));p.deliver(end,p.host);}
            assertTrue(p.pool().getBoolean("resolved"));
            String awards=p.pool().getJSONArray("awards").toString();
            if(mode.equals("legacy")||mode.equals("no-labels")){
                if(mode.equals("no-labels"))for(var end:p.guests){
                    @SuppressWarnings("unchecked")
                    var permits=(Map<String,String>)end.world.saved.get(CoopRewardCampaignLedger.PERMITS);
                    var permit=new CoopRewardJson.ObjectValue(permits.get(id));
                    permit.remove("seatNames");permits.put(id,permit.toString());
                }
                // A pre-fix pool has no name for B. It must be readable even after a cold reload.
                for(var w:p.host.net.queue){
                    var body=CoopD11BKExperienceTest.body(w.message());
                    if(!body.getString("action").equals("STATE"))continue;
                    var row=body.getJSONObject("pool");
                    if(!row.getBoolean("resolved"))continue;
                    row.getJSONObject("names").remove(p.b.id());
                    var client=w.to().equals(p.b.id())?p.b:p.a;
                    client.use();client.rewards.handle(CoopD11BKExperienceTest.message(p.host,body));
                }
                p.host.net.queue.clear();
            }else{p.deliver(p.host,p.a);p.deliver(p.host,p.b);}
            for(var end:p.guests){
                end.use();end.rewards=new CoopSharedRewardService(end.net,end.session);
                end.rewards.setLossReady(x->true);
                assertTrue(end.rewards.requestPendingPool(pool));
                var ui=CoopRepairPoolUi280Test.open(end.rewards,end.world);
                String text=String.join(" ",ui.text);
                assertFalse(text.contains("未知玩家"),text);
                if(mode.equals("no-labels")){
                    assertTrue(text.contains(end==p.b?"客机B（本人）":"参战者 "),text);
                }else assertTrue(text.contains("Beacon"),text);
                assertTrue(text.contains("Ajax"),text);
                ui.click("close");p.deliver(end,p.host);
            }
            assertEquals(awards,p.pool().getJSONArray("awards").toString());
            assertEquals(20f,p.a.world.cargoItems.getOrDefault("supplies",0f)+p.b.world.cargoItems.getOrDefault("supplies",0f));
            System.out.println("WX3c "+mode+" A+B labels verified after reload, sealed roll unchanged, supplies=20");
        }
    }
}
