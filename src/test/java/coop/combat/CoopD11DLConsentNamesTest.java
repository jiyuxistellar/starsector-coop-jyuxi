package coop.combat;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DLConsentNamesTest {
 static class Party {
  CoopSessionState host=new CoopSessionState();List<CoopSessionState> guests=new ArrayList<>();
  Party(int count){host.startHost("远航船长");for(int i=0;i<count-1;i++){
   var g=new CoopSessionState();g.startGuest(i==0?"薄荷糖":"来日明年");host.hostAcceptGuest(new CoopPlayerInfo(g.localPlayerId(),g.localName()),3);String sid=host.hostAcceptHandshakeForPeer(g.localPlayerId());var peer=host.peerRegistry();peer.recordSeedLock(g.localPlayerId(),123,"seed","fp");g.guestAcceptLobby(host.provisionalLobbyId(),new CoopPlayerInfo(host.localPlayerId(),host.localName()));g.guestAcceptHandshake(sid,peer.find(g.localPlayerId()).orElseThrow().peerSessionId());g.recordSeedLock(123,"seed","fp");guests.add(g);
  }host.recordSeedLock(123,"seed","fp");}
 }
 @TestFactory Collection<DynamicTest> twoAndThreePlayerConfirmationsUseTheAuthenticatedNames(){var cases=new ArrayList<DynamicTest>();for(int count:List.of(2,3))cases.add(DynamicTest.dynamicTest(count+" players",()->{
  var p=new Party(count);for(var g:p.guests){assertEquals(g.localName()+"已确认加入战斗",CoopBattlePlayerLabels.confirmed(p.host,g.localPlayerId()));assertEquals("远航船长已确认加入战斗",CoopBattlePlayerLabels.confirmed(g,p.host.localPlayerId()));
   var net=new CoopDelegatedBattleCoordinatorTest.Net(CoopConnectionRole.GUEST,g.localPlayerId());var c=new CoopEncounterContinuation(net,g);var menu=new CoopD11BFContinuationTest.UI();
   var body=new org.json.JSONObject(Map.of("action","OFFER","token","accepted","choices",CoopCombatEngineReplica.pack(List.of("ENGAGE","LEAVE"))));c.handle(new CoopMessages.Message(CoopMessages.Type.ENCOUNTER_CONTINUATION,p.host.sessionId(),1,1,body.toString(),p.host.localPlayerId()));c.presentInitial(menu.dialog);
   // UI fixture retains option IDs; capture text through a second view of the same panel.
   var labels=new ArrayList<String>();var panel=api(OptionPanelAPI.class,(m,a)->{if(m.equals("addOption"))labels.add((String)a[0]);return null;});var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getOptionPanel")?panel:null);c.presentInitial(dialog);assertTrue(labels.stream().anyMatch(s->s.contains("远航船长已确认加入战斗")));assertTrue(labels.stream().noneMatch(s->s.contains("主机已")||s.contains("客机已")));
  }
 }));return cases;}
 @TestFactory Collection<DynamicTest> hostReceivesANamedConfirmationFromEachGuest() {
  var cases=new ArrayList<DynamicTest>();for(int count:List.of(2,3))cases.add(DynamicTest.dynamicTest(count+" players",()->{
   var p=new Party(count);var net=new CoopDelegatedBattleCoordinatorTest.Net(CoopConnectionRole.HOST,p.host.localPlayerId());for(var g:p.guests)net.connected.add(g.localPlayerId());
   var bridge=new CoopBattleBridge(net,p.host,()->1000L,new CoopSharedPauseCoordinator());String id=CoopBattleIdentity.createId(p.host.sessionId(),p.host.localPlayerId(),1);var ids=new LinkedHashSet<String>();for(var g:p.guests)ids.add(g.localPlayerId());var t=new CoopBattleTransition(p.host.sessionId(),"st1."+id,id,p.host.localPlayerId(),ids,1);t.apply(CoopBattleTransition.Action.OFFER,p.host.localPlayerId(),"",1);CoopDelegatedBattleCoordinatorTest.set(bridge,"sharedBattleTransition",t);
   for(var g:p.guests)bridge.handle(CoopMessages.battleTransition(p.host.sessionId(),2,1000,"st1."+id,id,CoopMessages.BattleTransitionAction.ACCEPT,"","enemy","Corvus","npc").withSenderId(g.localPlayerId()));
   var banners=(Queue<String>)CoopDelegatedBattleCoordinatorTest.get(bridge,"pendingBanners");for(var g:p.guests)assertTrue(banners.stream().anyMatch(s->s.contains(g.localName()+"已确认加入战斗")),banners.toString());
  }));return cases;
 }
}
