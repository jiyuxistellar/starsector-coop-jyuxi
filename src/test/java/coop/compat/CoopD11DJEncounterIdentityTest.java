package coop.compat;
import com.fs.starfarer.api.campaign.*;
import coop.combat.CoopBattleBridge;
import coop.net.*;
import coop.testing.*;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.lang.reflect.*;
import org.junit.jupiter.api.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DJEncounterIdentityTest {
 static Object field(Object object,String name)throws Exception{var f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}
 static CoopBattleBridge bridge(){return new CoopBattleBridge(new RecordingNetService(CoopConnectionRole.HOST),TestSessions.activeHostSession(),()->1000L,new CoopSharedPauseCoordinator());}
 @Test void nativeSideViewDoesNotHideTheSharedEncounterFromReplicaCleanup()throws Exception{
  var b=bridge();var nativeBattle=api(BattleAPI.class,(m,a)->null);((Deque<BattleAPI>)field(b,"sharedCampaignBattles")).add(nativeBattle);assertTrue(b.ownsSharedCampaignBattle(nativeBattle));assertTrue(b.ownsSharedCampaignBattle(new CoopBattleSideSnapshotView(nativeBattle,List.of(),List.of())));
 }
 @Test void rewardParticipantsRemainVisibleInsideTheNativeSettlementSideView()throws Exception{
  var b=bridge();var nativeBattle=api(BattleAPI.class,(m,a)->null);var players=Set.of("host-player","guest-player");((Map<BattleAPI,Set<String>>)field(b,"rewardParticipants")).put(nativeBattle,players);
  var view=new CoopBattleSideSnapshotView(nativeBattle,List.of(),List.of());var context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?view:null);var plugin=api(InteractionDialogPlugin.class,(m,a)->m.equals("getContext")?context:null);var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?plugin:null);assertEquals(players,b.rewardPlayers(dialog));
 }
 @TestFactory Collection<DynamicTest> hostCannotTakeAnotherInitiatorsNativePursuitButton(){var tests=new ArrayList<DynamicTest>();for(String owner:List.of("host-player","guest-player","third-player"))tests.add(DynamicTest.dynamicTest("initiator="+owner,()->{
  var b=bridge();var options=api(OptionPanelAPI.class,(m,a)->null);var plugin=api(InteractionDialogPlugin.class,(m,a)->null);var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?plugin:m.equals("getOptionPanel")?options:null);
  ((Map<InteractionDialogAPI,String>)field(b,"encounterDialogInitiators")).put(dialog,owner);
  assertEquals(!owner.equals("host-player"),b.blockSharedGuestSettlementOption(dialog,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE));
 }));return tests;}

}
