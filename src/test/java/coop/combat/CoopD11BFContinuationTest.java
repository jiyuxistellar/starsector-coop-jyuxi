package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BFContinuationTest {
 static class Menu implements InteractionDialogPlugin {
  final Object context;int calls;Menu(Object c){context=c;}
  public Object getContext(){return context;}public void init(InteractionDialogAPI d){}public void advance(float a){}public void optionSelected(String s,Object o){calls++;}public void optionMousedOver(String s,Object o){}public void backFromEngagement(EngagementResultAPI r){}public Map<String,MemoryAPI> getMemoryMap(){return Map.of();}
 }
 static class UI {
  Set<Object> options=new LinkedHashSet<>(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));int restored;
  BattleAPI battle=api(BattleAPI.class,(m,a)->null);
  Menu menu=new Menu(api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null));
  CoopFleetInteractionDialogWrapper wrapper=new CoopFleetInteractionDialogWrapper(menu,null);
  OptionPanelAPI panel=api(OptionPanelAPI.class,(m,a)->switch(m){case "hasOption"->options.contains(a[0]);case "removeOption"->{options.remove(a[0]);yield null;}case "getSavedOptionList"->new ArrayList<>(options);case "clearOptions"->{options.clear();yield null;}case "addOption"->{options.add(a[1]);yield null;}case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);restored++;yield null;}default->null;});
  InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->wrapper;case "getOptionPanel"->panel;default->null;});
 }
 static CoopMessages.Message choice(CoopDelegatedBattleCoordinatorTest.Rig r,String sender,String token,String option){return new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,r.h.session.sessionId(),10,10,new org.json.JSONObject(Map.of("action","SELECT","token",token,"choices",option)).toString(),sender);}
 @Test void guestInitiatorChoosesOnceAndHostCannotClickHeldMenu(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new UI();var c=new CoopEncounterContinuation(r.h.net,r.h.session);ui.wrapper.attachExisting(ui.dialog);
  c.offer(ui.dialog,r.a.id());assertTrue(c.blocks(ui.dialog));assertFalse(ui.options.contains(OptionId.PURSUE));
  var sent=r.h.net.wire.get(0);assertEquals(r.a.id(),sent.to());assertEquals(CoopMessages.Type.ENCOUNTER_CONTINUATION,sent.m().type());
  String token=CoopMessages.payload(sent.m()).requiredString("token");var select=choice(r,r.a.id(),token,"LET_THEM_GO");
  c.handle(select);assertEquals(1,ui.menu.calls);assertEquals(1,ui.restored);assertFalse(c.blocks(ui.dialog));c.handle(select);assertEquals(1,ui.menu.calls);
 }}
 @Test void wrongPlayerTokenAndUnofferedChoiceCannotAdvanceEncounter(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(3)){
  var ui=new UI();var c=new CoopEncounterContinuation(r.h.net,r.h.session);ui.wrapper.attachExisting(ui.dialog);c.offer(ui.dialog,r.a.id());String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");
  c.handle(choice(r,r.b.id(),token,"LET_THEM_GO"));c.handle(choice(r,r.a.id(),"old","LET_THEM_GO"));c.handle(choice(r,r.a.id(),token,"RECOVERY_SELECT"));assertEquals(0,ui.menu.calls);assertTrue(c.blocks(ui.dialog));
 }}
 @Test void hostInitiatedBattleStaysLocalAndNoPursuitMenuSendsNothing(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new UI();var c=new CoopEncounterContinuation(r.h.net,r.h.session);c.offer(ui.dialog,r.h.id());assertTrue(r.h.net.wire.isEmpty());ui.options.clear();c.offer(ui.dialog,r.a.id());assertTrue(r.h.net.wire.isEmpty());
 }}
 @Test void messageUsesControlRouteAndIsNotCrossConnectionReplay(){assertFalse(CoopMessages.isReliableOneShot(CoopMessages.Type.ENCOUNTER_CONTINUATION));}
 @Test void guestReceivesAndSelectsMenuThroughTheActualDialogCallback(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new UI();ui.wrapper.attachExisting(ui.dialog);var host=new CoopEncounterContinuation(r.h.net,r.h.session);host.offer(ui.dialog,r.a.id());
  var guest=new CoopEncounterContinuation(r.a.net,r.a.session);guest.handle(r.h.net.wire.get(0).m());
  InteractionDialogPlugin[] prompt={null};var text=api(TextPanelAPI.class,(m,a)->null);
  var guestPanel=api(OptionPanelAPI.class,(m,a)->null);var d=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getOptionPanel"->guestPanel;case "getTextPanel"->text;case "getPlugin"->prompt[0];default->null;});
  var campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "showInteractionDialog"->{prompt[0]=(InteractionDialogPlugin)a[0];prompt[0].init(d);yield true;}case "getCurrentInteractionDialog"->prompt[0]==null?null:d;default->null;});
  guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null));assertNotNull(prompt[0]);prompt[0].optionSelected("放他们离开",OptionId.LET_THEM_GO);
  assertEquals(1,r.a.net.wire.size());host.handle(r.a.net.wire.get(0).m());assertEquals(1,ui.menu.calls);
 }}
 @Test void pursuitRetainsTheInitiatorForTheNextRound(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig(2)){
  var ui=new UI();ui.wrapper.attachExisting(ui.dialog);String[] owner={""};var c=new CoopEncounterContinuation(r.h.net,r.h.session,id->owner[0]=id);c.offer(ui.dialog,r.a.id());String token=CoopMessages.payload(r.h.net.wire.get(0).m()).requiredString("token");c.handle(choice(r,r.a.id(),token,"PURSUE"));assertEquals(r.a.id(),owner[0]);assertEquals(1,ui.menu.calls);
 }}
}
