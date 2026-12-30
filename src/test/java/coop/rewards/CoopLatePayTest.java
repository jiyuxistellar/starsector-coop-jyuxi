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
class CoopLatePayTest {
 @ParameterizedTest @ValueSource(strings={"provedZero","bodyBeforeExpiry","lateAfterUnused","bodyAfterFinish","preFreeze"})
 void award(String mode)throws Exception{
  var settings=Global.getSettings();var factory=Global.getFactory();
  try(var p=new Game(3)){
   installShipFactory();var svc=p.host.rewards;var battle=Coop274RecoverySettlementTest.battle();var round="late";
   var all=Set.of(p.host.id(),p.a.id(),p.b.id());svc.bindRecoveryEncounter(battle,round,all,"");
   observe(svc,battle,round,p.a,"alpha");
   if(mode.equals("preFreeze"))assertThrows(IllegalStateException.class,()->svc.freezeHostedParticipation(battle,round,true));
   if(mode.equals("bodyBeforeExpiry")||mode.equals("preFreeze")){
    observe(svc,battle,round,p.b,"bravo");assertFalse(svc.markUnusedSeat(battle,round,p.b.id()));
   }else if(!mode.equals("bodyAfterFinish"))assertTrue(svc.markUnusedSeat(battle,round,p.b.id()));
   if(mode.equals("lateAfterUnused"))observe(svc,battle,round,p.b,"bravo");
   svc.finishRecoveryRound(battle);
   if(mode.equals("bodyAfterFinish"))observe(svc,battle,round,p.b,"bravo");
   var roster=svc.freezeHostedParticipation(battle,round,true);
   var row=svc.finishRecoveryRound(battle).stream().filter(o->o.ownerPlayerId().equals(p.b.id())).findFirst().orElseThrow();
   int amount=913;p.xp(p.host).xp+=amount;svc.captureBattleExperience(battle,"native","",roster,amount);
   p.host.world.credits.add(amount);
   svc.inNativeEncounter(battle,"",()->{svc.captureGeneratedCredits(amount,roster);svc.captureCargo(loot(new ArrayList<>(List.of(stack("fuel",amount)))),()->{},roster);});
   p.deliverAll();var winner=roster.contains(p.b.id())?p.b:p.a;
   for(var pool:pools(p.host)){
    assertEquals(roster,players(pool));var items=CoopRewardPoolSettlement.itemIds(pool.getJSONArray("items"));var id=pool.getString("id");
    for(var e:p.all){e.use();if(e==winner||roster.contains(e.id()))e.rewards.submitChoice(id,e==winner?items:Set.of());
     else assertThrows(IllegalArgumentException.class,()->e.rewards.submitChoice(id,items));}
   }
   for(var e:p.guests)p.deliver(e,p.host);
   var replay=List.copyOf(p.host.net.queue);p.deliverAll();
   for(var e:p.guests){e.use();for(var msg:replay)if(e.id().equals(msg.to()))e.rewards.handle(msg.message());}
   p.deliverAll();
   long xp=p.xp(p.b).xp;float credits=p.b.world.credits.get(),fuel=p.b.world.cargoItems.getOrDefault("fuel",0f);
   System.out.println("PAY "+mode+" Bsurv="+row.survivors().size()+" Bdead="+row.destroyedMemberIds().size()+" Beligible="+roster.contains(p.b.id())+" Bxp="+xp+" Bcredits="+credits+" Bfuel="+fuel+" Hxp="+p.xp(p.host).xp+" Axp="+p.xp(p.a).xp+" replay="+replay.size());
   assertEquals(amount,p.xp(p.host).xp);assertEquals(0,p.xp(p.host).adds);assertEquals(amount,p.xp(p.a).xp);
   assertEquals(amount,p.all.stream().mapToDouble(e->e.world.credits.get()).sum());
   assertEquals(amount,p.all.stream().mapToDouble(e->e.world.cargoItems.getOrDefault("fuel",0f)).sum());
   int expected=mode.equals("provedZero") || mode.equals("bodyAfterFinish") ? 0 : amount;
   assertEquals(expected>0,roster.contains(p.b.id()));
   assertEquals(expected>0?1:0,row.survivors().size());
   assertEquals(expected,xp);assertEquals(expected,credits);assertEquals(expected,fuel);
  }finally{Global.setSettings(settings);Global.setFactory(factory);}
 }
}
