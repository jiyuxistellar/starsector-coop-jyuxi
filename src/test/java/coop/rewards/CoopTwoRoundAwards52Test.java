package coop.rewards;

import com.fs.starfarer.api.*;
import coop.rewards.CoopD11BKExperienceTest.Game;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.rewards.CoopCrossRoundRecovery285Test.*;
import static coop.rewards.CoopRoundPayout52Test.*;
import static coop.rewards.CoopRoundCustody033Test.enemy;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopTwoRoundAwards52Test {
    @ParameterizedTest @ValueSource(booleans={false,true})
    void f26OnlyDeployedSeatsReceiveTheTwoSeparateNativeAwards(boolean firstOnly){
        var settings=Global.getSettings();var factory=Global.getFactory();
        try(var p=new Game(3)){
            installShipFactory();
            var service=p.host.rewards;
            var battle=Coop274RecoverySettlementTest.battle();
            var all=Set.of(p.host.id(),p.a.id(),p.b.id());
            var active=Set.of(p.host.id(),p.a.id());
            var awarded=new HashSet<String>();
            for(int i=0;i<2;i++){
                p.host.use();
                String round="phase"+i;
                service.bindRecoveryEncounter(battle,round,all,"",i>0);
                observe(service,battle,round,p.a,"a-"+i);
                boolean deployed=firstOnly&&i==0;
                if(deployed)observe(service,battle,round,p.b,"b-"+i);
                var hull=enemy("captured-"+i);
                service.nativeLosses(battle,List.of(hull));
                service.finishRecoveryRound(battle);
                var roster=service.freezeHostedParticipation(battle,round,true);
                assertEquals(deployed?all:active,roster);
                int amount=i==0?1122:2603;
                p.xp(p.host).xp+=amount;
                service.captureBattleExperience(battle,"native","",roster,amount);
                p.host.world.credits.add(amount);
                service.inNativeEncounter(battle,"",()->{
                    service.captureGeneratedCredits(amount,roster);
                    service.captureCargo(loot(new ArrayList<>(List.of(stack("fuel",amount)))),()->{},roster);
                    service.captureShips(List.of(hull),p.host.world.ships::addAll,roster);
                });
                p.deliverAll();
                var winner=deployed?p.b:p.a;
                for(var pool:pools(p.host)){
                    var id=pool.getString("id");
                    if(!awarded.add(id))continue;
                    assertEquals(roster,players(pool));
                    var items=CoopRewardPoolSettlement.itemIds(pool.getJSONArray("items"));
                    for(var e:p.all){
                        e.use();
                        if(!roster.contains(e.id()))assertThrows(IllegalArgumentException.class,()->e.rewards.submitChoice(id,items));
                        else e.rewards.submitChoice(id,e==winner?items:Set.of());
                    }
                }
                for(var e:p.guests)p.deliver(e,p.host);
                var replay=List.copyOf(p.host.net.queue);
                p.deliverAll();
                for(int retry=0;retry<2;retry++)for(var e:p.guests){
                    e.use();e.rewards=new CoopSharedRewardService(e.net,e.session);
                    for(var w:replay)if(e.id().equals(w.to()))e.rewards.handle(w.message());
                    e.rewards.tick();
                }
                p.deliverAll();
                long total=i==0?1122:3725;
                assertEquals(total,p.xp(p.host).xp);
                assertEquals(0,p.xp(p.host).adds);
                assertEquals(total,p.xp(p.a).xp);
                assertEquals(firstOnly?1122:0,p.xp(p.b).xp,"child XP cannot leak back to the paid opening roster");
                assertEquals(total,p.all.stream().mapToDouble(e->e.world.credits.get()).sum());
                assertEquals(total,p.all.stream().mapToDouble(e->e.world.cargoItems.getOrDefault("fuel",0f)).sum());
                assertEquals(i+1,p.all.stream().mapToInt(e->ids(e).size()).sum());
                assertEquals(firstOnly?1122:0,p.b.world.credits.get());
                assertEquals(firstOnly?1122:0,p.b.world.cargoItems.getOrDefault("fuel",0f).floatValue());
                assertEquals(firstOnly?List.of("captured-0"):List.of(),ids(p.b));
                assertTrue(ids(winner).contains(hull.getId()));
                System.out.println("F26 Bfirst="+firstOnly+" round="+i+" rawXP="+p.xp(p.b).xp+
                        " credits="+p.b.world.credits.get()+" cargo="+p.b.world.cargoItems+" fleet="+ids(p.b));
            }
        }finally{Global.setSettings(settings);Global.setFactory(factory);}
    }

    @Test void f02OutOfOrderReceiptCannotRollBackTheHostsObservedGuestXp(){
        try(var p=new Game(2)){
            var both=Set.of(p.host.id(),p.a.id());
            p.gain(p.host,"one","",both,1122);
            p.deliver(p.host,p.a);
            var stale=messages(p.a,"XP_ACK").get(0);
            p.a.net.queue.clear();
            p.gain(p.host,"one","",both,2603);
            p.deliverAll();
            p.host.use();
            p.host.rewards.handle(stale);
            var rows=(Map<?,?>)p.host.world.saved.get(CoopSharedBattleExperience.JOURNAL);
            assertEquals(1,rows.size());
            var entry=new CoopRewardJson.ObjectValue((String)rows.values().iterator().next());
            assertEquals(3725,p.xp(p.a).xp);
            assertEquals("3725",entry.getJSONObject("acks").getString(p.a.id()));
            assertEquals("3725",entry.getJSONObject("progress").getJSONObject(p.a.id()).getString("xp"));
        }
    }

    @Test void f02DelayedNativeTotalRoundsOnceAndLostFirstAckOnlyResendsTheCredit(){
        try(var p=new Game(3)){
            var service=p.host.rewards;
            var battle=Coop274RecoverySettlementTest.battle();
            var first=Set.of(p.host.id(),p.a.id(),p.b.id());var last=Set.of(p.host.id(),p.a.id());
            var deployed=new coop.combat.HostedPayoutExpiry52(p.host.session,"parent",Set.of(p.a.id(),p.b.id()),1);
            service.bindRecoveryEncounter(battle,"parent",first,"");
            observe(service,battle,"parent",p.a,"a-1");
            for(int i=0;i<3;i++){
                String member="b-"+i;
                service.observeRecoveryParticipant(battle,"parent",deployed.deploy(p.b.id(),member),
                        Coop274RecoverySettlementTest.ship(enemy(member),new boolean[]{false}));
            }
            deployed.expire(p.b.id());
            assertEquals(first,deployed.win(p.a.id()));
            var one=enemy("first");var two=enemy("second");
            service.nativeLosses(battle,List.of(one,two));service.finishRecoveryRound(battle);
            assertEquals(first,service.freezeHostedParticipation(battle,"parent",true));
            p.host.session.peerRegistry().remove(p.b.id());
            var continued=new coop.combat.HostedPayoutExpiry52(p.host.session,"child",Set.of(p.a.id()),61000);
            service.bindRecoveryEncounter(battle,"child",last,"",true);
            observe(service,battle,"child",p.a,"a-2");
            service.nativeLosses(battle,List.of(one,two,enemy("third")));service.finishRecoveryRound(battle);
            assertEquals(last,service.freezeHostedParticipation(battle,"child",true));
            assertEquals(last,continued.win(p.a.id()));
            p.xp(p.host).xp+=701;
            service.captureBattleExperience(battle,"native","",last,701);
            p.host.net.queue.removeIf(w->w.to().equals(p.b.id()));
            p.deliverAll();
            assertEquals(0,p.xp(p.b).xp);
            p.host.use();p.host.session.hostAcceptGuest(new coop.session.CoopPlayerInfo(p.b.id(),"B"),3);
            p.host.session.hostAcceptHandshakeForPeer(p.b.id());
            for(int send=0;send<2;send++){
                p.host.use();p.host.rewards=new CoopSharedRewardService(p.host.net,p.host.session);
                p.host.rewards.tick();
                var packets=messages(p.host,"XP_STATE");
                assertEquals(1,packets.size());assertEquals("467",payload(packets.get(0)).getString("amount"));
                p.deliver(p.host,p.b);
                assertEquals(1,messages(p.b,"XP_ACK").size());
                if(send==0){p.b.net.queue.clear();p.b.rewards=new CoopSharedRewardService(p.b.net,p.b.session);}
                else p.deliver(p.b,p.host);
            }
            var rows=(Map<?,?>)p.host.world.saved.get(CoopSharedBattleExperience.JOURNAL);
            long credited=0;
            for(var raw:rows.values()){
                var grant=new CoopRewardJson.ObjectValue((String)raw);
                var amount=Long.parseLong(grant.getString("amount"));credited+=amount;
                assertEquals(players(grant).contains(p.b.id())?467:234,amount);
                for(String id:players(grant))assertEquals(""+amount,grant.getJSONObject("acks").getString(id));
            }
            assertEquals(701,credited);
            assertEquals(701,p.xp(p.host).xp);assertEquals(0,p.xp(p.host).adds);
            assertEquals(701,p.xp(p.a).xp);assertEquals(467,p.xp(p.b).xp);assertEquals(1,p.xp(p.b).adds);
            System.out.println("F02 native=701 weights=2:1 opening=467 child=234 H=701 A=701 B=467 B writes=1");
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void f41DelegatedEnemyShipRejectsASecondPoolOrAnotherRoundsPermit(boolean wrongRound){
        try(var p=new Game()){
            var players=Set.of(p.a.id(),p.b.id());
            String permit=readyPermit(p,"opening",players);
            var b=Coop274RecoverySettlementTest.battle();
            p.a.use();var s=p.a.rewards;
            s.bindRecoveryEncounter(b,"opening",players,permit);
            var candidate=enemy("6174");
            s.nativeLosses(b,List.of(candidate));s.finishRecoveryRound(b);
            s.inNativeEncounter(b,permit,()->s.captureShips(List.of(candidate),p.a.world.ships::addAll,players));
            var original=messages(p.a,"OFFER").get(0);
            p.host.use();p.host.rewards.handle(original);p.host.rewards.handle(original);
            var body=payload(original);
            var pool=body.getJSONObject("pool").put("id",UUID.randomUUID().toString());
            if(wrongRound)pool.put("permit",readyPermit(p,"child",players));
            p.host.use();
            assertThrows(IllegalArgumentException.class,()->p.host.rewards.handle(CoopD11BKExperienceTest.message(p.a,body)));
            assertEquals(1,pools(p.host).size());
        }
    }
}
