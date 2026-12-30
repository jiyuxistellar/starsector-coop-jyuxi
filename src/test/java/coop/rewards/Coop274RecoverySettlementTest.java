package coop.rewards;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import coop.combat.CoopBattleEntityId;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;

class Coop274RecoverySettlementTest {
 static BattleAPI battle(){return api(BattleAPI.class,(m,a)->null);}
 static ShipAPI ship(FleetMemberAPI member,boolean[] destroyed){return api(ShipAPI.class,(m,a)->switch(m){case "getFleetMember"->member;case "isHulk"->destroyed[0];case "getHitpoints"->destroyed[0]?0f:100f;case "getMaxHitpoints"->100f;case "getCurrentCR"->.7f;default->null;});}
 static void bind(CoopSharedRewardServiceTest.Rig r,BattleAPI b,String round,FleetMemberAPI member,boolean[] dead){r.h.bindRecoveryEncounter(b,round,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"");r.h.observeRecoveryParticipant(b,round,new CoopBattleEntityId(r.gs.localPlayerId(),member.getId()).wireKey(),ship(member,dead));r.h.finishRecoveryRound(b);}
 static void capture(CoopSharedRewardServiceTest.Rig r,BattleAPI b,FleetMemberAPI ship,java.util.function.Consumer<List<FleetMemberAPI>> callback){r.h.inNativeEncounter(b,"",()->r.h.captureShips(List.of(ship),callback,Set.of(r.hs.localPlayerId(),r.gs.localPlayerId())));}
 @Test void g01LossKeepsSealedCrDistinctFromTheOriginalNativeRetreatReadback(){
  try(var r=new CoopSharedRewardServiceTest.Rig()){
   var source=CoopSharedRewardServiceTest.ship();
   var twin=CoopSharedRewardServiceTest.ship();
   var b=battle();
   var recovery=new CoopEncounterRecovery(r.hs);
   var owner=r.gs.localPlayerId();
   var bound=recovery.bind(b,"G01",Set.of(r.hs.localPlayerId(),owner),"",false);
   recovery.observe(b,"G01",new CoopBattleEntityId(owner,source.getId()).wireKey(),ship(source,new boolean[]{false}));
   var sealed=recovery.finish(bound);
   var side=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
    case "getDeployed" -> List.of(twin);
    case "getRetreated" -> List.of(source);
    default -> null;
   });
   var result=api(EngagementResultAPI.class,(m,a)->switch(m){
    case "getBattle" -> b;
    case "getLoserResult" -> side;
    default -> null;
   });
   String first=recovery.readiness(result).get(0);
   assertTrue(first.contains("owner="+owner+" member="+source.getId()));
   assertTrue(first.contains("deployed=false retreated=true nativeCR=0.2 sealedCR=0.7"));
   source.getRepairTracker().setCR(.13f);
   assertTrue(recovery.readiness(result).get(0).contains("nativeCR=0.13 sealedCR=0.7"));
   assertEquals(.13f,source.getRepairTracker().getCR());
   assertSame(sealed,recovery.finish(bound));
   recovery.close();
   assertTrue(recovery.readiness(result).isEmpty());
  }
 }
 @Test void originalRoundLedgerSurvivesPursuitAndNativeCallbackMutation(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();var b=battle();boolean[] dead={true};bind(r,b,"A",ship,dead);
  r.h.bindRecoveryEncounter(b,"B",Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"");
  capture(r,b,ship,chosen->{dead[0]=false;r.host.ships.addAll(chosen);});var item=r.state().getJSONArray("items").getJSONObject(0);
  assertEquals("A",item.getString("recoveryOrigin"));assertEquals("shared:A:"+r.gs.localPlayerId(),item.getString("requiredLossLedger"));assertEquals("",item.getString("recoveryPermit"));assertEquals(r.gs.localPlayerId(),item.getString("fixedOwner"));
 }}
 @Test void sameShipLostAgainWithEmptyHostPermitGetsNewRecoveryPool(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();var calls=new AtomicInteger();java.util.function.Consumer<List<FleetMemberAPI>> recover=chosen->{calls.incrementAndGet();r.host.ships.addAll(chosen);};
  var b1=battle();bind(r,b1,"A",ship,new boolean[]{true});capture(r,b1,ship,recover);String first=r.state().getString("id");r.claim(r.gs.localPlayerId(),first,Set.of());assertTrue(r.state().getBoolean("resolved"));
  var b2=battle();bind(r,b2,"B",ship,new boolean[]{true});capture(r,b2,ship,recover);String second=r.state().getString("id");assertNotEquals(first,second);assertEquals(2,calls.get());
  capture(r,b2,ship,recover);assertEquals(second,r.state().getString("id"));assertEquals(2,calls.get());
 }}
 @Test void ownerShipWaitsForExactLossThenAppliesOnceAndOldReplayCannotHealNewDamage(){var factory=Global.getFactory();var settings=Global.getSettings();try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();var b=battle();bind(r,b,"A",ship,new boolean[]{true});capture(r,b,ship,r.host.ships::addAll);var p=r.state();r.claim(r.gs.localPlayerId(),p.getString("id"),Set.of("ship-"+ship.getId()));var message=r.hn.sent.get(r.hn.sent.size()-1);
  Global.setSector(r.guest.sector);Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));
  r.g.handle(message);assertTrue(r.guest.ships.isEmpty(),"unwired durable receipt fails closed");var applied=new HashSet<String>();r.g.setLossReady(applied::contains);applied.add("shared:B:"+r.gs.localPlayerId());r.g.handle(message);assertTrue(r.guest.ships.isEmpty());
  applied.add("shared:A:"+r.gs.localPlayerId());r.g.handle(message);assertEquals(1,r.guest.ships.size());ship.getStatus().setHullFraction(.11f);r.g.handle(message);new CoopSharedRewardService(r.gn,r.gs).handle(message);assertEquals(.11f,ship.getStatus().getHullFraction());assertEquals(1,r.guest.ships.size());
 }finally{Global.setFactory(factory);Global.setSettings(settings);}}
 @Test void localAuthorityNativeRecoveryDoesNotWaitForRemoteReceipt(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();r.host.snapshot.add(ship);var b=battle();r.h.bindRecoveryEncounter(b,"local",Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"");capture(r,b,ship,r.host.ships::addAll);var item=r.state().getJSONArray("items").getJSONObject(0);assertEquals("local",item.getString("recoveryOrigin"));assertFalse(item.has("requiredLossLedger"));
 }}
 @Test void nativeRecoveryFailureKeepsCapturingEscrowAndDoesNotRerunCallback(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var ship=CoopSharedRewardServiceTest.ship();var b=battle();bind(r,b,"A",ship,new boolean[]{true});var calls=new AtomicInteger();
  assertThrows(IllegalStateException.class,()->capture(r,b,ship,x->{calls.incrementAndGet();throw new IllegalStateException("native failed");}));
  assertThrows(IllegalStateException.class,()->capture(r,b,ship,x->calls.incrementAndGet()));assertEquals(1,calls.get());assertTrue(r.host.ships.isEmpty());
 }}
 @Test void nonFiniteSurvivorCannotBeFrozenOrQueued(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var b=battle();var member=CoopSharedRewardServiceTest.ship();r.h.bindRecoveryEncounter(b,"A",Set.of(r.hs.localPlayerId(),r.gs.localPlayerId()),"");
  r.h.observeRecoveryParticipant(b,"A",new CoopBattleEntityId(r.gs.localPlayerId(),member.getId()).wireKey(),api(ShipAPI.class,(m,a)->switch(m){case "getFleetMember"->member;case "getHitpoints"->Float.NaN;default->null;}));assertThrows(IllegalStateException.class,()->r.h.finishRecoveryRound(b));assertTrue(r.h.tacticalRecoveryCandidates(b).isEmpty());
 }}
 @Test void newWorldAndChangedParticipantSetDoNotInheritRecovery(){try(var r=new CoopSharedRewardServiceTest.Rig()){
  var b=battle();bind(r,b,"A",CoopSharedRewardServiceTest.ship(),new boolean[]{true});assertThrows(IllegalStateException.class,()->r.h.bindRecoveryEncounter(b,"B",Set.of(r.hs.localPlayerId(),"foreign"),""));Global.setSector(r.guest.sector);assertTrue(r.h.boundRecoveryPlayers(b).isEmpty());assertThrows(IllegalStateException.class,()->r.h.inNativeEncounter(b,"",()->fail("foreign world")));
 }}
 @Test void malformedRecoveryMetadataCannotEnterAuthorizedOffer(){var row=CoopSharedRewardService.ship(CoopSharedRewardServiceTest.ship()).put("fixedOwner","g").put("recoveryChoice",true).put("recoveryOrigin","A").put("recoveryPermit","p").put("requiredLossLedger","shared:B:g");assertThrows(IllegalArgumentException.class,()->CoopRewardCampaignLedger.validateItems(new ArrayValue().put(row)));row.put("requiredLossLedger","shared:A:foreign");assertThrows(IllegalArgumentException.class,()->CoopRewardCampaignLedger.validateItems(new ArrayValue().put(row)));}
}
