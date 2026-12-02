package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DDPursuitTest {
 final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();SectorAPI old;
 @BeforeEach void init(){old=Global.getSector();settings.setup();}@AfterEach void reset(){settings.reset();Global.setSector(old);}
 @TestFactory Stream<DynamicTest> replacementBattleKeepsGuestInitiator(){return IntStream.range(0,6).mapToObj(index->DynamicTest.dynamicTest("station="+(index/3)+" initiator="+(index%3),()->{try(var r=new Rig()){
  End owner=List.of(r.a,r.b,r.c).get(index%3);CoopBattleBridge bridge;
  if(index/3==1){var entry=new CoopD11CSStationInitialTest.UI(r.h,r,"station");CoopD11DCInitiatorStartTest.arm(r,entry,owner);bridge=entry.bridge;}
  else{r.h.session.recordSeedLock(123,"seed","fp");var entry=new CoopD11CXSupportEntryTest.UI(r.h,r,"npc");bridge=entry.bridge;set(bridge,"initialInitiatorTarget","npc");set(bridge,"pendingEncounterInitiator",owner.id());set(bridge,"acceptedHostEntryDialog",entry.dialog);set(bridge,"acceptedHostEntryTarget","npc");set(bridge,"acceptedHostEntryOwner",owner.id());set(bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);CoopD11DCInitiatorStartTest.visible(r,entry.dialog);bridge.refreshEncounterContinuation(entry.dialog);}
  set(bridge,"pendingEncounterInitiator","");var post=new CoopD11BFContinuationTest.UI();post.wrapper.attachExisting(post.dialog);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getBattle")?post.battle:null);var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?post.dialog:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getCampaignUI")?ui:null));
  var remember=CoopBattleBridge.class.getDeclaredMethod("rememberSharedCampaignBattle");remember.setAccessible(true);remember.invoke(bridge);bridge.refreshEncounterContinuation(post.dialog);
  assertTrue(bridge.blockSharedGuestSettlementOption(post.dialog,com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.PURSUE));
  var offer=r.h.net.wire.stream().filter(w->w.to().equals(owner.id())&&w.m().type()==coop.net.CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).reduce((a,b)->b).orElseThrow();String token=coop.net.CoopMessages.payload(offer).requiredString("token");bridge.handle(CoopD11BFContinuationTest.choice(r,owner.id(),token,"PURSUE"));assertEquals(owner.id(),get(bridge,"pendingEncounterInitiator"));assertEquals(1,post.menu.calls);
 }}));}
}
