package coop.rewards;

import java.util.*;
import coop.combat.CoopBattleIdentity;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopD11BKExperienceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopDistributionProofTest {
    private String round(Game p) {return CoopBattleIdentity.createId(p.host.session.sessionId(),p.a.id(),8);}
    private Set<String> all(Game p){return Set.of(p.a.id(),p.b.id());}
    private String admit(Game p,boolean active) {
        p.host.use();
        var id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),all(p),round(p));
        p.host.rewards.sealBattleParticipants(id,all(p));
        var ships=new TreeMap<>(Map.of(p.a.id(),"own"));
        if (active) ships.put(p.b.id(),"late");
        p.host.rewards.freezeParticipation(id,round(p),ships);
        p.host.rewards.freezeParticipation(id,round(p),ships);
        p.host.rewards.commitBattleSettlement(id);
        assertThrows(IllegalArgumentException.class,()->p.host.rewards.freezeParticipation(id,round(p),Map.of(p.b.id(),"wrong")));
        p.deliver(p.host,p.a);p.deliver(p.host,p.b);
        return id;
    }
    @Test void absentPilotHasNoAllocationOrTopUpThroughReplayAndReload() {
        try (var p=new Game(3)) {
            String id=admit(p,false);
            p.xp(p.b).xp=77;
            p.gain(p.a,"diag14",id,all(p),20400);
            p.cargo(id,all(p));
            p.deliverAll();
            assertEquals(Set.of(p.a.id()),CoopRewardCampaignLedger.strings(p.pool().getJSONArray("players")));
            assertEquals(20,p.a.world.cargoItems.get("supplies"));
            assertTrue(p.b.world.cargoItems.isEmpty());
            var old=state(p.host).put("players",new ArrayValue(all(p)));
            var wrong=new ObjectValue(p.pool().toString()).put("players",new ArrayValue(all(p)));
            wrong.getJSONArray("awards").getJSONObject(0).put("winner",p.b.id());
            for(int i=0;i<4;i++){
                p.b.use();p.b.rewards=new CoopSharedRewardService(p.b.net,p.b.session);
                p.b.rewards.setLossReady(x->true);
                p.b.rewards.handle(message(p.host,old));
                p.b.rewards.handle(message(p.host,new ObjectValue().put("action","STATE").put("pool",wrong)));
                p.b.rewards.tick();
                assertEquals(77,p.xp(p.b).xp);assertTrue(p.b.world.cargoItems.isEmpty());
            }
            assertEquals(20400,p.xp(p.a).xp);
        }
    }
    @Test void deployedThenOfflineReturnsWithExactlyOneCredit() {
        try(var p=new Game(3)) {
            String id=admit(p,true);
            p.gain(p.a,"diag10",id,all(p),14400);
            p.deliver(p.a,p.host);
            var resend=state(p.host);
            for(int i=0;i<4;i++){
                p.b.use();p.b.rewards=new CoopSharedRewardService(p.b.net,p.b.session);
                p.b.rewards.handle(message(p.host,resend));
                p.b.rewards.tick();
            }
            assertEquals(14400,p.xp(p.b).xp);assertEquals(1,p.xp(p.b).adds);
        }
    }
    @Test void d12FourOriginalPoolShapesRestoreAndReplayWithoutChoosingForTheActors(){
        var seats=Set.of("A","B");int count=0;
        var pools=List.of(List.of("repair:A:74d5","repair:A:74d7","repair:A:74d9","repair:B:749a"),
                List.of("credits"),List.of("ship-7708","ship-7703","ship-7706","ship-7716","ship-771c"),
                List.of("cargo-0","cargo-1","cargo-2","cargo-3","cargo-4","cargo-5","cargo-6","cargo-7"));
        int[] quantity={33,66,6,96,1,1,1,1};
        for(var rows:pools){
            var items=new ArrayValue();
            for(String id:rows){
                var item=new ObjectValue().put("id",id);
                if(id.startsWith("repair:"))item.put("fixedOwner",id.split(":")[1]).put("recoveryChoice",true);
                if(id.startsWith("cargo-"))item.put("quantity",quantity[Integer.parseInt(id.substring(6))]);
                if(id.equals("credits"))item.put("quantity",1478);
                items.put(item);
            }
            var pool=new ObjectValue().put("items",items).put("claims",new ObjectValue());
            for(String seat:List.of("B","A")){
                var choices=CoopRewardPoolSettlement.itemIds(CoopRewardPoolSettlement.selectable(pool,seat));
                assertFalse(choices.stream().anyMatch(x->x.startsWith("repair:")&&!x.startsWith("repair:"+seat+":")));
                var model=CoopRewardPoolSettlement.resume(seats,new ObjectValue(pool.toString()));
                assertFalse(model.ready());
                assertTrue(model.submit(seat,choices));assertFalse(model.submit(seat,choices));
                pool.getJSONObject("claims").put(seat,new ArrayValue(choices));
            }
            var model=CoopRewardPoolSettlement.resume(seats,new ObjectValue(pool.toString()));
            var index=new java.util.concurrent.atomic.AtomicInteger();
            var awards=CoopRewardPoolSettlement.awards(pool,model,n->index.incrementAndGet()%n);
            assertEquals(rows.size(),awards.length());count+=awards.length();
            for(int i=0;i<awards.length();i++){
                var row=awards.getJSONObject(i);String id=row.getString("item");
                if(id.startsWith("repair:"))assertEquals(id.split(":")[1],row.getString("winner"));
                else assertTrue(seats.contains(row.getString("winner")));
            }
            for(int repeat=0;repeat<4;repeat++)assertEquals(awards.toString(),CoopRewardPoolSettlement.awards(pool,model,
                    n->{throw new AssertionError("reroll");}).toString());
        }
        assertEquals(18,count);
        System.out.println("D12 synthetic choices B before A: 4 owner repairs + 1478 + 5 ships + 8 stacks; no reroll x4");
    }

    @Test void earlyEscrowAwaitsTheAuthoritativeSealAndDoesNotPayTheUndeployedSeat(){
        try(var p=new Game(3)){
            p.host.use();
            var id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),all(p),round(p));
            p.host.rewards.sealBattleParticipants(id,all(p));
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            p.cargo(id,all(p));
            assertTrue(p.a.net.queue.isEmpty(),"no early OFFER");
            p.host.use();
            p.host.rewards.freezeParticipation(id,round(p),Map.of(p.a.id(),"own"));
            p.host.rewards.commitBattleSettlement(id);
            p.deliver(p.host,p.a);
            assertFalse(p.a.net.queue.isEmpty());
            var old=p.a.net.queue.get(0).message();
            p.deliverAll();
            p.host.use();p.host.rewards.handle(old);p.deliverAll();
            assertEquals(20,p.a.world.cargoItems.get("supplies"));
            assertEquals(Set.of(p.a.id()),CoopRewardCampaignLedger.strings(p.pool().getJSONArray("players")));
            assertTrue(p.b.world.cargoItems.isEmpty());
        }
    }

    @Test void producingWithoutDeploymentClosesOnlyTheExactDraftAndPaysOnlyB(){
        try(var p=new Game(3)){
            p.host.use();
            var id=p.host.rewards.authorizeSharedBattle("npc",p.a.id(),all(p),round(p));
            p.host.rewards.sealBattleParticipants(id,all(p));
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            p.cargo(id,all(p));
            p.host.use();
            p.host.rewards.freezeParticipation(id,round(p),Map.of(p.b.id(),"b-fighter"));
            p.host.rewards.commitBattleSettlement(id);
            p.deliver(p.host,p.a);p.deliver(p.host,p.b);
            var old=p.a.net.queue.get(0).message();
            p.deliver(p.a,p.host);p.deliver(p.host,p.b);
            // Lose contact after admission. A draft must not be retired by stale or foreign inventory.
            p.host.net.queue.clear();
            var altered=new ObjectValue(p.pool().toString());
            altered.getJSONArray("items").getJSONObject(0).put("quantity",21);
            p.a.use();p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);
            p.a.rewards.handle(message(p.host,new ObjectValue().put("action","STATE").put("pool",altered)));
            assertTrue(p.a.rewards.awaitingAuthorityValidation());
            for(int i=0;i<3;i++){p.host.use();p.host.rewards.handle(old);p.deliverAll();}
            p.a.use();assertTrue(p.a.rewards.pendingPools().isEmpty());
            assertFalse(p.a.rewards.awaitingAuthorityValidation());
            assertTrue(p.a.world.cargoItems.isEmpty());
            assertEquals(20,p.b.world.cargoItems.get("supplies"));
            assertEquals(Set.of(p.b.id()),CoopRewardCampaignLedger.strings(p.pool().getJSONArray("players")));
        }
    }
    @Test void receiptSubsetOrWrongGenerationCannotClearAnOutstandingAssetReport(){
        try(var p=new Game(3)){
            String id=admit(p,false);
            p.cargo(id,all(p));p.deliverAll();
            p.a.use();p.a.rewards.tick();
            assertTrue(p.a.rewards.awaitingAuthorityValidation());
            var wrong=new ObjectValue().put("action","ASSET_ACK").put("receipts",new ArrayValue()).put("revision","999");
            p.a.rewards.handle(message(p.host,wrong));
            assertTrue(p.a.rewards.awaitingAuthorityValidation());
            p.a.rewards.handle(message(p.host,wrong.put("revision","1")));
            assertTrue(p.a.rewards.awaitingAuthorityValidation());
            p.deliver(p.a,p.host);p.deliver(p.host,p.a);
            assertFalse(p.a.rewards.awaitingAuthorityValidation());
            assertEquals(20,p.a.world.cargoItems.get("supplies"));
        }
    }
}
