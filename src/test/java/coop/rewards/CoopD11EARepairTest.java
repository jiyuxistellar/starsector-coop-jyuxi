package coop.rewards;
import org.junit.jupiter.api.*;
import java.util.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import coop.rewards.CoopRewardJson.ObjectValue;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
class CoopD11EARepairTest {
 @Test void receiptOfExactOriginalLossIsRequiredToRetireRepair(){
  var data=new HashMap<String,Object>();
  var battle=coop.combat.CoopBattleIdentity.createId("s","H",721);
  var scope="round:"+battle;
  String id="shared:"+battle+":A";
  data.put("coop.appliedSharedLoss:"+id,true);
  assertFalse(CoopSharedRewardService.confirmedLoss(data,"A",scope,"H","5b58"));
  data.put("coop.confirmedHullLoss:"+id,coop.net.CoopMessages.allyBattleResult("s",1,1,id,"H",
      new coop.combat.CoopAllyBattleOutcome("A",List.of("5b58","5c16"),List.of())).payloadJson());
  assertTrue(CoopSharedRewardService.confirmedLoss(data,"A",scope,"H","5b58"));
  assertFalse(CoopSharedRewardService.confirmedLoss(data,"A",scope,"B","5b58"));
  assertFalse(CoopSharedRewardService.confirmedLoss(data,"A",scope,"H","5b59"));
  assertFalse(CoopSharedRewardService.confirmedLoss(data,"B",scope,"H","5b58"));
  data.remove("coop.appliedSharedLoss:"+id);
  assertFalse(CoopSharedRewardService.confirmedLoss(data,"A",scope,"H","5b58"));
 }
 @Test void absentOriginalIsNotFalselyMarkedRepairedAndIsRepairedWhenItReturns(){try(var r=new Rig()){
  var damaged=new CoopD11DWDamagedRepairTest.Damaged("returning-main-ship");r.host.ships.add(damaged.member);
  r.h.captureDamagedFleetRepairs(Set.of(r.hs.localPlayerId()),"end");var p=CoopD11DWDamagedRepairTest.state(r);String pool=p.getString("id"),item=p.getJSONArray("items").getJSONObject(0).getString("id");
  r.host.ships.clear();r.claim(r.hs.localPlayerId(),pool,Set.of(item));assertEquals(0,damaged.repairs.get());assertFalse(((Map<?,?>)r.host.saved.get("coop.sharedRewardReceipts.v1")).containsKey(pool+":"+item));
  r.host.ships.add(damaged.member);r.h.tick();assertEquals(1,damaged.repairs.get());assertEquals(1f,damaged.hp.get());r.h.tick();assertEquals(1,damaged.repairs.get());
 }}
 @TestFactory Collection<DynamicTest> combinedFleetMainShipsAreIncludedForTwoToFourParticipants(){var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++){int count=n;tests.add(DynamicTest.dynamicTest("players="+n,()->{try(var r=new Rig()){
  var ships=new ArrayList<FleetMemberAPI>();var owners=new IdentityHashMap<FleetMemberAPI,CoopSharedRewardService.RecoveryOwner>();var players=new LinkedHashSet<String>();
  for(int i=0;i<count;i++){String owner=i==0?r.hs.localPlayerId():i==1?r.gs.localPlayerId():"guest"+i;players.add(owner);var d=new CoopD11DWDamagedRepairTest.Damaged("deployed-"+i);ships.add(d.member);owners.put(d.member,new CoopSharedRewardService.RecoveryOwner(owner,d.member.getId()));}
  var combinedData=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?ships:null);var combined=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?combinedData:null);
  var battle=api(BattleAPI.class,(m,a)->m.equals("getCombinedFor")?combined:null);
  var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")?battle:m.equals("getFleetData")?r.host.fleetData:m.equals("getCargo")?r.host.cargo:null);
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:m.equals("getPersistentData")?r.host.saved:null));r.h.setRecoveryOwner(owners::get);r.h.captureDamagedFleetRepairs(players,"pursuit");
  var pool=CoopD11DWDamagedRepairTest.state(r);assertEquals(count,pool.getJSONArray("items").length());var found=new HashSet<String>();for(int i=0;i<count;i++)found.add(pool.getJSONArray("items").getJSONObject(i).getString("fixedOwner"));assertEquals(players,found);
 }}));}return tests;}
}
