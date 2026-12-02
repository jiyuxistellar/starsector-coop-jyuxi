package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;
/** Ordinary encounter wrapper and transition simulation; no native scene rendering. */
class CoopD11CWOrdinaryJoinTest {
 @TestFactory Stream<DynamicTest> threeAndFourPlayerOrdinaryEncountersPreserveEveryGuestInitiator(){
  var cases=new ArrayList<DynamicTest>();
  for(int size:new int[]{3,4})for(int who=0;who<size-1;who++)for(int mask=0;mask<(1<<(size-2));mask++){
   int count=size,initiator=who,choices=mask;
   cases.add(DynamicTest.dynamicTest("players="+size+" initiator="+who+" others="+mask,()->run(count,initiator,choices)));
  }
  return cases.stream();
 }
 void run(int size,int who,int mask)throws Exception{try(var r=new Rig()){
  if(size==3)r.h.session.peerRegistry().remove(r.c.id());
  r.h.session.recordSeedLock(123,"seed","fp");var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
  var battle=api(BattleAPI.class,(m,a)->m.equals("isInvolved")?true:null);
  var player=api(CampaignFleetAPI.class,(m,a)->m.equals("isHostileTo")?true:null);
  var target=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"npc";case "getName"->"enemy";case "getBattle"->battle;case "isHostileTo"->true;default->null;});
  Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?player:m.equals("getPersistentData")?r.saved:null));
  var menu=new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null));
  var options=new LinkedHashSet<Object>(List.of(OptionId.ENGAGE,OptionId.LEAVE));
  var panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "getSavedOptionList"->new ArrayList<>(options);case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);yield null;}default->null;});
  var plugin=new AtomicReference<InteractionDialogPlugin>();
  var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->target;case "getOptionPanel"->panel;default->null;});
  var wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,menu);plugin.set(wrapper);wrapper.attachExisting(dialog);
  var guests=List.of(r.a,r.b,r.c).subList(0,size-1);var origin=guests.get(who);
  set(bridge,"initialInitiatorTarget","npc");set(bridge,"pendingEncounterInitiator",origin.id());
  var method=CoopBattleBridge.class.getDeclaredMethod("continuation");method.setAccessible(true);var c=(CoopEncounterContinuation)method.invoke(bridge);
  assertTrue(c.startAcceptedInitial(dialog,origin.id()));assertEquals(0,menu.calls);
  assertFalse(r.h.net.wire.stream().anyMatch(w->w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION));
  var t=(CoopBattleTransition)get(bridge,"sharedBattleTransition");assertNotNull(t);assertEquals(size-1,t.participantPlayerIds().size());
  int bit=0;var accepted=new LinkedHashSet<String>();accepted.add(origin.id());
  for(var guest:guests){boolean join=guest==origin;
   if(!join)join=(mask&(1<<bit++))!=0;
   var action=join?CoopMessages.BattleTransitionAction.ACCEPT:CoopMessages.BattleTransitionAction.ABORT;
   if(join)accepted.add(guest.id());
   bridge.handle(CoopMessages.battleTransition(r.h.session.sessionId(),guest.net.nextSeq(),1,t.transitionId(),t.battleId(),action,join?"explicit test consent":"participant declined battle invitation","enemy","Corvus","npc").withSenderId(guest.id()));
  }
  assertEquals(CoopBattleTransition.Phase.STARTING,t.phase());assertEquals(accepted,t.participantPlayerIds());
  wrapper.advance(.01f);wrapper.advance(.01f);assertEquals(1,menu.calls);
  assertEquals(origin.id(),((Map<?,?>)get(bridge,"encounterInitiators")).get(battle));
  assertFalse(c.startAcceptedInitial(dialog,origin.id()));assertEquals(1,menu.calls);
 }}
}
