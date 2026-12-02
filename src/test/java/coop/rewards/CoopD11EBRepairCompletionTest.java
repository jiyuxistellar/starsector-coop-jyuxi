package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.campaign.fleet.FleetMemberStatus;
import java.lang.reflect.Array;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Uses the shipped engine's repair implementation, rather than a mock that always repairs everything. */
class CoopD11EBRepairCompletionTest {
 private static FleetMemberStatus nativeStatus(float... hulls)throws Exception{
  var field=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");field.setAccessible(true);
  var status=(FleetMemberStatus)((sun.misc.Unsafe)field.get(null)).allocateInstance(FleetMemberStatus.class);
  var rowType=Class.forName("com.fs.starfarer.campaign.fleet.FleetMemberStatus$ShipStatus");
  var constructor=rowType.getDeclaredConstructor(FleetMemberStatus.class);constructor.setAccessible(true);
  var rows=Array.newInstance(rowType,hulls.length);for(int i=0;i<hulls.length;i++)Array.set(rows,i,constructor.newInstance(status));
  // Resolve just this field; getDeclaredFields would eagerly link the obfuscated
  // FleetMember type, whose game-only names need the native -noverify VM option.
  java.lang.invoke.MethodHandles.privateLookupIn(FleetMemberStatus.class,java.lang.invoke.MethodHandles.lookup())
   .findVarHandle(FleetMemberStatus.class,"status",rows.getClass()).set(status,rows);
  for(int i=0;i<hulls.length;i++)status.setHullFraction(i,hulls[i]);return status;
 }
 @Test void selectedSurvivingModularShipRestoresZeroHullModulesAndReadinessPreservingNativePermanentLosses()throws Exception{
  try(var r=new Rig()){
   var status=nativeStatus(.6f,0f,0f);status.setDetached(1,true);status.setDetached(2,true);status.setPermaDetached(2,true);
   // This is the exact distinction missed by the former production call.
   status.repairFullyNoNewFighters();assertEquals(0f,status.getHullFraction(1));assertTrue(status.isDetached(1));
   var cr=new AtomicReference<>(.43f);var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){case "getCR","getBaseCR"->cr.get();case "getMaxCR"->.7f;case "setCR"->{cr.set((float)a[0]);yield null;}default->null;});
   var member=api(FleetMemberAPI.class,(m,a)->switch(m){case "getId","getShipName"->"modular-capital";case "getStatus"->status;case "getRepairTracker"->tracker;default->null;});
   r.host.ships.add(member);r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"modular-end");
   var p=CoopD11DWDamagedRepairTest.state(r);r.claim(r.hs.localPlayerId(),p.getString("id"),Set.of(p.getJSONArray("items").getJSONObject(0).getString("id")));
   assertEquals(1f,status.getHullFraction(0));assertEquals(1f,status.getHullFraction(1));assertFalse(status.isDetached(1));
   assertEquals(0f,status.getHullFraction(2));assertTrue(status.isPermaDetached(2));assertTrue(status.isDetached(2));
   assertEquals(.7f,cr.get());assertEquals(List.of(member),r.host.ships);
  }
 }
 @Test void deadParentWithLiveModulesStaysInNativeCasualtyRecoveryInsteadOfSurvivingRepair()throws Exception{
  try(var r=new Rig()){
   var status=nativeStatus(0f,1f);assertTrue(status.getHullFraction()>0);
   r.host.ships.add(api(FleetMemberAPI.class,(m,a)->switch(m){case "getId","getShipName"->"dead-parent";case "getStatus"->status;default->null;}));
   r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"casualty-end");
   assertTrue(((Map<?,?>)r.host.saved.get("coop.sharedRewardPools.v1")).isEmpty());assertEquals(0f,status.getHullFraction(0));
  }
 }
 @TestFactory Collection<DynamicTest> resolvedRecoveryChoiceDoesNotHideTheFollowingOriginalHullRepairPool(){
  var tests=new ArrayList<DynamicTest>();for(boolean guest:List.of(false,true))tests.add(DynamicTest.dynamicTest(guest?"guest":"host",()->{try(var r=new Rig()){
   var recovered=ship();r.host.snapshot.add(recovered);var damaged=new CoopD11DWDamagedRepairTest.Damaged("surviving-original");r.host.ships.add(damaged.member);
   if(guest){r.guest.ships.add(damaged.member);r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),m.getId()));}
   var players=Set.of(r.hs.localPlayerId(),r.gs.localPlayerId());r.h.captureShips(List.of(recovered),r.host.ships::addAll,players);
   r.h.captureDamagedFleetRepairs(players,"separate-repair-end");
   if(guest){Global.setSector(r.guest.sector);for(var message:new ArrayList<>(r.hn.sent))r.g.handle(message);}
   var rewards=guest?r.g:r.h;var ui=new CoopD11BUPassDialogTest.Ui(guest?r.guest.sector:r.host.sector);ui.use();rewards.tick();
   assertTrue(ui.options.containsKey("ship-"+recovered.getId()));ui.pass();
   if(guest){CoopD11BUPassDialogTest.claimToHost(r);CoopD11BUPassDialogTest.stateToGuest(r);}
   // The choice was deliberately declined; the next independent pool must still open.
   ui.use();rewards.tick();assertNotNull(ui.shown);assertTrue(ui.options.keySet().stream().anyMatch(k->k.toString().endsWith(":surviving-original")));
   ui.click("selectAll");ui.click("submit");
   if(guest){CoopD11BUPassDialogTest.claimToHost(r);CoopD11BUPassDialogTest.stateToGuest(r);}
   assertEquals(1,damaged.repairs.get());assertFalse(r.host.ships.contains(recovered));
  }}));return tests;
 }
 @TestFactory Collection<DynamicTest> everyRepairRowAndDecisionRemainsReachableOnHostAndGuestWithTwoToFourPlayers(){
  var tests=new ArrayList<DynamicTest>();for(int count=2;count<=4;count++)for(boolean guest:List.of(false,true)){
   int participants=count;tests.add(DynamicTest.dynamicTest("players="+count+" owner="+(guest?"guest":"host"),()->{
    try(var r=new Rig()){
     String owner=guest?r.gs.localPlayerId():r.hs.localPlayerId();var players=new LinkedHashSet<>(List.of(r.hs.localPlayerId(),r.gs.localPlayerId()));
     for(int i=2;i<participants;i++)players.add("guest-"+i);
     var damaged=new ArrayList<CoopD11DWDamagedRepairTest.Damaged>();
     for(int i=0;i<19;i++){var actual=new CoopD11DWDamagedRepairTest.Damaged("repair-"+i);damaged.add(actual);r.host.ships.add(actual.member);if(guest)r.guest.ships.add(actual.member);}
     if(guest)r.h.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(owner,m.getId()));
     r.h.captureDamagedFleetRepairs(players,"paged-end");var pool=CoopD11DWDamagedRepairTest.state(r);String poolId=pool.getString("id");
     if(guest)CoopD11BUPassDialogTest.stateToGuest(r);
     var world=guest?r.guest:r.host;var ui=new CoopD11BUPassDialogTest.Ui(world.sector);ui.use();var rewards=guest?r.g:r.h;rewards.tick();assertNotNull(ui.shown);
     var found=new LinkedHashSet<String>();int pages=0;
     do{
      assertTrue(ui.options.size()<=10,"ship rows must leave room for all controls on compact native panels");
      assertTrue(ui.options.containsKey("selectAll"));assertTrue(ui.options.containsKey("clearAll"));assertTrue(ui.options.containsKey("submit"));assertTrue(ui.options.containsKey("abandon"));
      for(Object key:ui.options.keySet())if(key.toString().startsWith("repair:"))found.add(key.toString());
      assertTrue(++pages<20,"pagination must terminate");if(!ui.options.containsKey("next"))break;ui.click("next");
     }while(true);
     assertEquals(19,found.size());assertTrue(pages>1);assertTrue(ui.options.containsKey("prev"));
     ui.click("selectAll");ui.click("submit");
     if(guest){CoopD11BUPassDialogTest.claimToHost(r);CoopD11BUPassDialogTest.stateToGuest(r);}
     for(var d:damaged){assertEquals(1,d.repairs.get());assertEquals(1f,d.hp.get());assertEquals(.7f,d.cr.get());}
     Global.setSector(r.host.sector);var finalState=new coop.rewards.CoopRewardJson.ObjectValue(((Map<?,?>)r.host.saved.get("coop.sharedRewardPools.v1")).get(poolId).toString());
     assertEquals(19,finalState.getJSONObject("claims").getJSONArray(owner).length());
    }
   }));
  }return tests;
 }
}
