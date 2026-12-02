package coop.compat;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.json.JSONObject;
import coop.rewards.CoopSharedRewardService;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DZRecoveryTest {
 @BeforeAll static void init()throws Exception{CoopD11BDRecoveryTest.initialize();}
 @TestFactory Collection<DynamicTest> terminalPursuitCollectsApprovedFriendlyChoicesWithoutOpeningNativePicker(){
  var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++)for(int owner=0;owner<n;owner++){int count=n,who=owner;tests.add(DynamicTest.dynamicTest("participants="+n+" owner="+owner,()->{try(var w=new CoopD11BDRecoveryTest.World()){
   var names=List.of(w.session.localPlayerId(),"g","g2","g3");var players=new LinkedHashSet<>(names.subList(0,count));
   var hull=w.ship("friendly-"+who,false,false);var enemy=w.ship("enemy",false,false);var normal=new ArrayList<FleetMemberAPI>(List.of(hull,enemy));
   CoopD11DLFreeRecoveryTest.lists(w.menu,normal,new ArrayList<>());w.rewards.setRecoveryOwner(m->m==hull?new CoopSharedRewardService.RecoveryOwner(names.get(who),"original-"+who):null);
   assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,players,OptionId.CONTINUE_LOOT));assertTrue(w.owned.isEmpty());assertEquals(List.of(enemy),coop.presence.CoopRecoveryAccess.initializedCandidates(w.menu));
   var pool=new JSONObject(((Map<?,?>)w.saved.get("coop.sharedRewardPools.v1")).values().iterator().next().toString());var row=pool.getJSONArray("items").getJSONObject(0);
   assertEquals(names.get(who),row.getString("fixedOwner"));assertEquals("original-"+who,row.getString("memberId"));assertTrue(row.getBoolean("recoveryChoice"));
   assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,players,OptionId.CONTINUE_LOOT));assertEquals(1,w.pools());
  }}));}return tests;
 }
}
