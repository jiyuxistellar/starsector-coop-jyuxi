package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CQContinuationTest {
 static CoopMessages.Message control(CoopDelegatedBattleCoordinatorTest.Rig r,String action,String token){return new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,r.h.session.sessionId(),20,20,new JSONObject(Map.of("action",action,"token",token,"choices",CoopCombatEngineReplica.pack(List.of("LET_THEM_GO")))).toString(),r.h.id());}
 @Test void cancelledOfferCannotReopenFromALateDuplicate(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var c=new CoopEncounterContinuation(r.a.net,r.a.session);c.handle(control(r,"OFFER","old"));c.handle(control(r,"CANCEL","old"));c.handle(control(r,"OFFER","old"));int[] shown={0};var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("showInteractionDialog")){shown[0]++;return true;}return null;});c.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));assertEquals(0,shown[0]);
 }}
 @Test void cancelBeforeOfferAlsoSealsTheToken(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var c=new CoopEncounterContinuation(r.a.net,r.a.session);c.handle(control(r,"CANCEL","old"));c.handle(control(r,"OFFER","old"));int[] shown={0};var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("showInteractionDialog")){shown[0]++;return true;}return null;});c.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));assertEquals(0,shown[0]);
 }}
 @Test void selectingAnOfferDoesNotReopenItWhileTheHostReplyIsInFlight(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var c=new CoopEncounterContinuation(r.a.net,r.a.session);c.handle(control(r,"OFFER","old"));var menu=new CoopD11BFContinuationTest.UI();InteractionDialogPlugin[] prompt={null};int[] shown={0};var text=api(TextPanelAPI.class,(m,a)->null);var d=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?prompt[0]:m.equals("getOptionPanel")?menu.panel:m.equals("getTextPanel")?text:null);
  var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("getCurrentInteractionDialog"))return prompt[0]!=null?d:null;if(m.equals("showInteractionDialog")){shown[0]++;prompt[0]=(InteractionDialogPlugin)a[0];prompt[0].init(d);return true;}return null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);c.tick(sector);prompt[0].optionSelected("离开",OptionId.LET_THEM_GO);c.handle(control(r,"OFFER","old"));c.tick(sector);assertEquals(1,shown[0]);assertEquals(1,r.a.net.wire.size());
 }}

 @Test void selectedChoiceIsRetriedWithoutReopeningAndCancelStopsRetries()throws Exception{try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var c=new CoopEncounterContinuation(r.a.net,r.a.session);c.handle(control(r,"OFFER","old"));var menu=new CoopD11BFContinuationTest.UI();InteractionDialogPlugin[] prompt={null};int[] shown={0};var d=api(InteractionDialogAPI.class,(m,a)->m.equals("getPlugin")?prompt[0]:m.equals("getOptionPanel")?menu.panel:m.equals("getTextPanel")?api(TextPanelAPI.class,(n,b)->null):null);
  var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("getCurrentInteractionDialog"))return prompt[0]!=null?d:null;if(m.equals("showInteractionDialog")){shown[0]++;prompt[0]=(InteractionDialogPlugin)a[0];prompt[0].init(d);return true;}return null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);c.tick(sector);prompt[0].optionSelected("离开",OptionId.LET_THEM_GO);
  var next=CoopEncounterContinuation.class.getDeclaredField("nextSelectionAt");next.setAccessible(true);next.setLong(c,Long.MIN_VALUE);c.tick(sector);assertEquals(2,r.a.net.wire.size());assertEquals(1,shown[0]);
  c.handle(control(r,"CANCEL","old"));next.setLong(c,Long.MIN_VALUE);c.tick(sector);assertEquals(2,r.a.net.wire.size());
 }}
 @Test void cancellingAnOldTokenDoesNotCloseTheNewPursuitDecision(){try(var r=new CoopDelegatedBattleCoordinatorTest.Rig()){
  var c=new CoopEncounterContinuation(r.a.net,r.a.session);c.handle(control(r,"OFFER","old"));c.handle(control(r,"OFFER","new"));c.handle(control(r,"CANCEL","old"));c.handle(control(r,"OFFER","old"));int[] shown={0};var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("showInteractionDialog")){shown[0]++;return true;}return null;});c.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null));assertEquals(1,shown[0]);
 }}
}
