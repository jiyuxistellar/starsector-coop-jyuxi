package coop.rewards;

import coop.combat.CoopBattleIdentity;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static coop.rewards.CoopCrossRoundRecovery285Test.*;
import static coop.rewards.CoopD11DWDamagedRepairTest.Damaged;
import static org.junit.jupiter.api.Assertions.*;

class CoopRepairEvidence24Test {
    @ParameterizedTest @ValueSource(booleans={true,false})
    void separateProvedRepairsWithoutUsingTheOtherOwnersHulls(boolean early){
        try(var p=new CoopD11BKExperienceTest.Game(3)){
            p.host.use();
            var roster=Set.of(p.a.id(),p.b.id());
            String round=CoopBattleIdentity.createId(p.host.session.sessionId(),p.a.id(),11);
            var id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),roster,round);
            p.host.rewards.sealBattleParticipants(id,roster);
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            var first=new ArrayList<Damaged>();var mirrors=new ArrayList<Damaged>();
            for(int i=0;i<3;i++){
                first.add(new Damaged("a"+i));mirrors.add(new Damaged("b"+i));
                p.a.world.ships.add(first.get(i).member);p.a.world.ships.add(mirrors.get(i).member);
            }
            p.a.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(
                    m.getId().startsWith("b")?p.b.id():p.a.id(),m.getId()));
            Runnable draft=()->{
                p.a.use();
                p.a.rewards.inBattle(id,()->p.a.rewards.captureDamagedFleetRepairs(roster,round));
            };
            if(early)draft.run();
            p.host.use();
            p.host.rewards.freezeParticipation(id,round,Map.of(p.a.id(),"a0"));
            p.host.rewards.commitBattleSettlement(id);
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            if(!early)draft.run();
            var offers=messages(p.a,"OFFER");
            assertEquals(1,offers.size());
            var rows=payload(offers.get(0)).getJSONObject("pool").getJSONArray("items");
            assertEquals(3,rows.length());
            Set<String> chosen=new TreeSet<>();
            for(int i=0;i<3;i++){
                assertEquals(p.a.id(),rows.getJSONObject(i).getString("fixedOwner"));
                chosen.add(rows.getJSONObject(i).getString("id"));
            }
            p.deliverAll();
            assertEquals(1,pools(p.host).size());
            p.a.use();p.a.rewards.submitChoice(p.pool().getString("id"),chosen);p.deliverAll();
            for(int i=0;i<4;i++){
                p.host.use();p.host.rewards.handle(offers.get(0));p.deliverAll();
                p.a.use();p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);
                p.a.rewards.tick();p.deliverAll();
            }
            assertEquals(2,pools(p.a).size());
            var held=pools(p.a).stream().filter(x->!x.getBoolean("accepted")).findFirst().orElseThrow();
            assertEquals(id,held.getString("permit"));
            assertEquals(3,held.getJSONArray("items").length());
            assertEquals("OWNER_PROOF",held.getString("repairHold"));
            assertTrue(messages(p.a,"OFFER").isEmpty());
            for(var a:first)assertEquals(1,a.repairs.get());
            for(var b:mirrors)assertEquals(0,b.repairs.get());
            p.a.use();assertTrue(p.a.rewards.awaitingAuthorityValidation());
            assertEquals(1,pools(p.host).size());
            assertTrue(CoopSharedRewardService.heldRepair(p.a.world.saved,p.host.id(),p.a.id()));
            assertFalse(CoopSharedRewardService.heldRepair(p.a.world.saved,p.host.id(),p.b.id()));
            assertFalse(CoopSharedRewardService.heldRepair(p.a.world.saved,"other-host",p.a.id()));
            System.out.println("D06a separate repairs early="+early+" confirmed=3 held=3 replays=4 excess=0");
        }
    }
}
