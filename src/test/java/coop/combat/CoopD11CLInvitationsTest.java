package coop.combat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.net.*;
import coop.testing.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopD11AJFirstInputTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CLInvitationsTest {
 @TestFactory Collection<DynamicTest> contactGoesOnlyToItsOwnerForTwoThreeFourPlayers(){
  var tests=new ArrayList<DynamicTest>();for(int count=2;count<=4;count++)for(int target=1;target<count;target++){
   String id="G"+target;int capacity=count-1;
   tests.add(DynamicTest.dynamicTest(count+" players contact "+id,()->{
    var targeted=new ArrayList<String>();var broadcasts=new ArrayList<CoopMessages.Message>();
    var net=new CoopNetService(){public int peerCapacity(){return capacity;}public void send(CoopMessages.Message m){broadcasts.add(m);}public boolean sendToPeerIfConnected(String p,CoopMessages.Message m){targeted.add(p);return true;}};
    var watcher=new CoopNpcThreatWatcher(net,TestSessions.activeHostSession());watcher.scopePlayer(id);
    watcher.fireEngageGuest(new CoopNpcThreatWatcher.FleetView("npc","Raiders","pirates",true,true,false,true,true,true,true,0f,1.5f,155.5f,400f,false,0f,0,Float.NaN),1000);
    assertEquals(List.of(id),targeted);assertTrue(broadcasts.isEmpty());
   }));
  }return tests;
 }
 @Test void programmaticEncounterReplacementKeepsInvitationAlive()throws Exception{
  var old=Global.getSector();var oldSettings=Global.getSettings();Global.setSettings(ApiProxies.whiteSettings());
  try{
   var r=new Rig();var transition=new CoopBattleTransition("session","t","b","host",r.s.localPlayerId(),1);transition.apply(CoopBattleTransition.Action.OFFER,"host","",1);
   set(r.bridge,"sharedBattleTransition",transition);set(r.bridge,"localBattleActive",false);set(r.bridge,"consentTransitionId","t");
   ((List<String>)get(r.bridge,"sharedTransitionNpcFleetIds")).add("npc");set(r.bridge,"engageDialogFleetId","npc");
   var mem=api(MemoryAPI.class,(m,a)->m.equals("contains")?true:m.equals("get")?"npc":null);
   var target=api(CampaignFleetAPI.class,(m,a)->m.equals("getMemoryWithoutUpdate")?mem:null);var showing=new AtomicBoolean(true);
   var plugin=new java.util.concurrent.atomic.AtomicReference<InteractionDialogPlugin>();
   var menu=new CoopD11BFContinuationTest.Menu(api(FleetEncounterContextPlugin.class,(m,a)->null));
   var panel=api(OptionPanelAPI.class,(m,a)->m.equals("hasOption")?Set.of(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,
           com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE).contains(a[0]):null);
   var dialog=api(InteractionDialogAPI.class,(m,a)->{if(m.equals("getPlugin"))return plugin.get();if(m.equals("setPlugin")){plugin.set((InteractionDialogPlugin)a[0]);return null;}
    if(m.equals("getOptionPanel"))return panel;if(m.equals("getInteractionTarget"))return target;if(m.equals("dismiss"))showing.set(false);return null;});
   var wrapped=coop.compat.CoopFleetInteractionCampaignPlugin.wrap(r.bridge,menu);plugin.set(wrapped);wrapped.attachExisting(dialog);
   var ui=api(CampaignUIAPI.class,(m,a)->m.equals("isShowingDialog")?showing.get():m.equals("getCurrentInteractionDialog")?dialog:null);
   var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);Global.setSector(sector);
   var invite=CoopBattleBridge.class.getDeclaredMethod("driveJoinConsent",SectorAPI.class);invite.setAccessible(true);invite.invoke(r.bridge,sector);
   var cleanup=CoopBattleBridge.class.getDeclaredMethod("driveEngageDialog",SectorAPI.class);cleanup.setAccessible(true);cleanup.invoke(r.bridge,sector);
   assertFalse(showing.get());assertEquals("",get(r.bridge,"engageDialogFleetId"));assertEquals(CoopBattleTransition.Phase.OFFERED,transition.phase());
  }finally{Global.setSector(old);Global.setSettings(oldSettings);}
 }
 @Test void controlDrainStillRunsWhileTheSocketIsDisconnected()throws Exception{
  var r=new Rig();var calls=new java.util.concurrent.atomic.AtomicInteger();r.bridge.setCombatInboundDrainer(calls::incrementAndGet);
  var engine=api(com.fs.starfarer.api.combat.CombatEngineAPI.class,(m,a)->m.equals("isInCampaign")?true:null);
  r.bridge.onCombatFrame(engine,100);assertEquals(1,calls.get());
 }
}
