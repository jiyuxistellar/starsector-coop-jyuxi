package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.combat.CoopBattleEntityId;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static coop.rewards.CoopCrossRoundRecovery285Test.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopRoundCustody033Test {
    static FleetMemberAPI enemy(String id) {
        var base=ship();
        return (FleetMemberAPI)java.lang.reflect.Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),
            new Class[]{FleetMemberAPI.class},(p,m,a)->switch(m.getName()){
                case "getId"->id; case "getFleetPointCost"-> 2; case "equals"->p==a[0]; case "hashCode"->System.identityHashCode(p);
                default->m.invoke(base,a);
            });
    }
    @Test void deferredDismissalCannotCrossAChangeOfRoundOrParty() {
        try(var p=new Party(2)){
            p.host.use();var s=p.host.rewards;var battle=Coop274RecoverySettlementTest.battle();
            var first=Set.of(p.host.id(),p.a.id());var next=Set.of(p.host.id());
            s.bindRecoveryEncounter(battle,"opening",first,"");
            s.nativeLosses(battle,List.of(enemy("6155")));s.finishRecoveryRound(battle);
            s.bindRecoveryEncounter(battle,"solo",next,"",true);s.finishRecoveryRound(battle);
            assertNull(s.deferredLootExperience(battle,"field","",Set.of(p.a.id())));
            var callback=s.deferredLootExperience(battle,"field","",next);
            assertNotNull(callback);
            s.bindRecoveryEncounter(battle,"successor",next,"",true);
            assertThrows(IllegalStateException.class,()->callback.accept(93159));
            assertNull(p.host.world.saved.get("coop.sharedBattleXp.v1"));
        }
    }
    @Test void originalSixAndHostPursuit6174CannotSharePoolOrLostLease() {
        var fac=Global.getFactory();var settings=Global.getSettings();
        try(var p=new Party(2)){
            p.host.use();var s=p.host.rewards;var battle=Coop274RecoverySettlementTest.battle();
            var first=Set.of(p.host.id(),p.a.id());var next=Set.of(p.host.id());
            var losses=new ArrayList<FleetMemberAPI>();
            for(String member:List.of("6168","616a","616c","616e","6170","6172"))losses.add(enemy(member));
            s.bindRecoveryEncounter(battle,"round-866",first,"");
            s.observeRecoveryParticipant(battle,"round-866",new CoopBattleEntityId(p.a.id(),"A-ship").wireKey(),
                    Coop274RecoverySettlementTest.ship(ship(),new boolean[]{false}));
            s.finishRecoveryRound(battle);assertEquals(first,s.freezeHostedParticipation(battle,"round-866",true));
            s.nativeLosses(battle,losses); p.host.session.peerRegistry().remove(p.a.id());
            s.bindRecoveryEncounter(battle,"child",next,"",true);losses.add(enemy("6174"));
            s.nativeLosses(battle,losses);s.finishRecoveryRound(battle);
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            Runnable capture=()->s.inNativeEncounter(battle,"",()->s.captureShips(losses,items->{
                calls.incrementAndGet();p.host.world.ships.addAll(items);
            },next));
            capture.run();capture.run();
            assertEquals(1,calls.get());
            assertEquals(2,pools(p.host).size());
            for(var pool:pools(p.host)){
                var items=pool.getJSONArray("items");
                boolean pursuit=items.getJSONObject(0).getString("id").equals("ship-6174");
                assertEquals(pursuit?next:first,players(pool));
                assertEquals(pursuit?1:6,items.length());
            }
            s.captureBattleExperience(battle,"field","",next,700);
            var xp=(Map<?,?>)p.host.world.saved.get("coop.sharedBattleXp.v1");
            assertEquals(2,xp.size());
            for(Object raw:xp.values()){
                var event=new CoopRewardJson.ObjectValue((String)raw);
                assertEquals(players(event).contains(p.a.id())?"600":"100",event.getString("amount"));
            }
        } finally {Global.setFactory(fac);Global.setSettings(settings);}
    }
    @Test void firstRoundOwnerPoolMustExcludeNonDeployerOnLaterRecovery() {
        var fac=Global.getFactory(); var settings=Global.getSettings();
        try(var p=new Party(3)){
            p.host.use();var s=p.host.rewards;var battle=Coop274RecoverySettlementTest.battle();
            var a=ship();var seats=Set.of(p.host.id(),p.a.id(),p.b.id());
            s.bindRecoveryEncounter(battle,"parent",seats,"");
            s.observeRecoveryParticipant(battle,"parent",new CoopBattleEntityId(p.a.id(),a.getId()).wireKey(),
                Coop274RecoverySettlementTest.ship(a,new boolean[]{true}));
            s.finishRecoveryRound(battle);
            assertEquals(Set.of(p.host.id(),p.a.id()),s.freezeHostedParticipation(battle,"parent",true));
            assertTrue(s.parentReturnProof(battle,"different-session","parent").isEmpty());
            var sid=p.host.session.sessionId();
            s.nativeLosses(battle,List.of(enemy("e8ab")));
            var proof=s.parentReturnProof(battle,sid,"parent");
            assertEquals(Set.of(p.a.id(),p.host.id()),Set.copyOf((List<?>)proof.get("earned")));
            assertEquals(List.of("e8ab"),proof.get("casualties"));
            assertEquals(Map.of(p.a.id(),List.of(a.getId())),proof.get("lost"));
            assertEquals("CONFIRMED",proof.get("return"));
            assertTrue(s.parentReturnProof(battle,sid,"child").isEmpty());
            var child=Set.of(p.host.id());
            s.bindRecoveryEncounter(battle,"child",child,"",true);
            s.inNativeEncounter(battle,"",()->s.captureShips(List.of(a),p.host.world.ships::addAll,child));
            assertEquals(Set.of(p.host.id(),p.a.id()),players(p.pool()),"F26 must never reintroduce the unused seat");
        }finally{Global.setFactory(fac);Global.setSettings(settings);}
    }
}
