package coop.combat;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
/** Reproduces the return ordering where a real native pursuit menu exists but local-active lags. */
class CoopD11DTPursuitReturnTest {
 @TestFactory Collection<DynamicTest> nativePostbattleMenuIsObservedDespiteLaggingTacticalFlag(){var tests=new ArrayList<DynamicTest>();for(int p=2;p<=4;p++)for(int i=0;i<p-1;i++)for(boolean station:List.of(false,true)){int n=p,owner=i;tests.add(DynamicTest.dynamicTest("players="+p+" initiator="+i+" station="+station,()->{
  var settings=new CoopD11CSStationInitialTest();settings.setup();try(var r=new Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");var bridge=CoopD11BQPursuitTest.fresh(r.h,r);var guest=List.of(r.a,r.b,r.c).get(owner);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
   set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),guest.id(),true));set(bridge,"sharedEncounterInitiator",guest.id());set(bridge,"localBattleActive",true);
   ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add(station?"guard":"npc");((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(api(BattleAPI.class,(m,a)->null));
   var ui=new CoopD11DFNativePursuitTest.UI(r,station,true);set(bridge,"localBattleId",id);bridge.onSharedGuestSettlement(ui.dialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));bridge.ensureGuestEncounterWrapped(ui.sector);assertTrue(r.h.net.wire.isEmpty(),"old generic wrapper scan is intentionally still gated during active combat");
   bridge.observeReturnedPursuit(ui.sector);assertEquals(guest.id(),r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).findFirst().orElseThrow().to());
   assertEquals(Set.of("coop.awaitInitiator"),ui.options);bridge.observeReturnedPursuit(ui.sector);assertEquals(1,r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).count());
  }finally{settings.reset();}
 }));}return tests;}
}
