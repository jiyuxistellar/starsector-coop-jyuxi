package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DVPursuitTest {
 @TestFactory Collection<DynamicTest> returnedBattleWithoutLiveTargetIdsKeepsTheExactSharedBattleInitiator(){
  var tests=new ArrayList<DynamicTest>();for(int n=2;n<=4;n++)for(int i=0;i<n-1;i++){int owner=i;tests.add(DynamicTest.dynamicTest("players="+n+" initiator="+i,()->{
   var previous=Global.getSector();var settings=new CoopD11CSStationInitialTest();settings.setup();try(var r=new Rig()){
    r.h.session.recordSeedLock(123,"seed","fp");var guest=List.of(r.a,r.b,r.c).get(owner);var bridge=CoopD11BQPursuitTest.fresh(r.h,r);String id=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),id,r.h.id(),guest.id(),true));set(bridge,"sharedEncounterInitiator",guest.id());
    var ui=new CoopD11DFNativePursuitTest.UI(r,true,true);((Deque<BattleAPI>)get(bridge,"sharedCampaignBattles")).add(ui.battle);bridge.observeReturnedPursuit(ui.sector);assertTrue(r.h.net.wire.stream().anyMatch(w->w.to().equals(guest.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION));
   }finally{settings.reset();Global.setSector(previous);}
  }));}return tests;
 }
 @Test void authenticatedOfferCanAttachToItsKnownReturnedEncounterDespiteDifferentMirrorTarget(){
  var previous=Global.getSector();var settings=new CoopD11CSStationInitialTest();settings.setup();try(var r=new Rig()){
   r.h.session.recordSeedLock(123,"seed","fp");var bridge=CoopD11BQPursuitTest.fresh(r.h,r);var ui=new CoopD11DFNativePursuitTest.UI(r,false,true);bridge.retainNativeEncounterWrapper(ui.dialog);var cont=new CoopEncounterContinuation(r.a.net,r.a.session,id->{},d->d==ui.dialog);
   var payload=new org.json.JSONObject(Map.of("action","OFFER","token","pursuit-copy","target","different-host-target","choices",CoopCombatEngineReplica.pack(List.of("PURSUE","LET_THEM_GO"))));cont.handle(new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,r.a.session.sessionId(),1,1000,payload.toString()).withSenderId(r.h.id()));
   var campaign=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?ui.dialog:m.equals("isShowingDialog")?true:null);var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null);cont.tick(sector);assertTrue(ui.options.stream().anyMatch(o->o.toString().contains("pursuit-copy:PURSUE")));
  }finally{settings.reset();Global.setSector(previous);}
 }
}
