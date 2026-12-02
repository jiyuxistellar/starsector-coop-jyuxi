package coop.combat;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.compat.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopStationJoinReentry289Test {
 final CoopD11CSStationInitialTest fixture=new CoopD11CSStationInitialTest();
 @BeforeEach void setup(){fixture.setup();}
 @AfterEach void restore(){fixture.reset();}
 @TestFactory Collection<DynamicTest> acceptedStationJoinPublishesWrapperBeforeRefreshing(){
  var tests=new ArrayList<DynamicTest>();
  for(int count:List.of(3,4))for(int i=1;i<count;i++){
   int n=count,index=i;
   tests.add(DynamicTest.dynamicTest(n+" players initiator "+index,()->{try(var r=new Rig()){
    if(n==3)r.h.session.removePeer(r.c.id());
    var guest=List.of(r.h,r.a,r.b,r.c).get(index);
    var h=new CoopD11CSStationInitialTest.UI(r.h,r,"host-station");h.arm(guest);
    h.plugin.set(h.wrapper.nativeDelegate());
    var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?h.dialog:null);
    Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?r.saved:null));
    set(h.bridge,"acceptedHostEntryDialog",h.dialog);set(h.bridge,"acceptedHostEntryOwner",guest.id());
    set(h.bridge,"acceptedHostEntryTarget","station-market:jangala");set(h.bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);
    assertDoesNotThrow(()->h.bridge.refreshEncounterContinuation(h.dialog));
    assertInstanceOf(CoopStationMarketDialog.class,h.plugin.get());
    var installed=h.plugin.get();
    assertTrue(h.nativeCalls.isEmpty(),"native attack waits for participant START");
    var t=(CoopBattleTransition)get(h.bridge,"sharedBattleTransition");assertNotNull(t);
    assertEquals(guest.id(),get(h.bridge,"pendingEncounterInitiator"));
    for(String p:t.participantPlayerIds())t.apply(CoopBattleTransition.Action.ACCEPT,p,"consent",1);
    t.apply(CoopBattleTransition.Action.START,r.h.id(),"start",1);
    installed.advance(.01f);installed.advance(.01f);
    assertEquals(List.of("mktEngage"),h.nativeCalls);
    assertSame(installed,h.plugin.get());
    h.bridge.refreshEncounterContinuation(h.dialog);
    assertEquals(1,h.nativeCalls.size(),"refresh cannot deploy another native engagement");
   }}));
  }return tests;
 }
}
