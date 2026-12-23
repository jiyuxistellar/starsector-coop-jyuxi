package coop.net;
import com.fs.starfarer.api.campaign.*;
import coop.interaction.*;
import coop.session.*;
import coop.testing.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.testing.CoopD11CMFixtures.api;
import static org.junit.jupiter.api.Assertions.*;
/** API simulation of real reject/close/name paths; not a Windows multiplayer acceptance test. */
class CoopD11CPInteractionNameTest {
 static Object call(CoopNetPump p,String method,Class<?>[] types,Object...args)throws Exception{var m=CoopNetPump.class.getDeclaredMethod(method,types);m.setAccessible(true);return m.invoke(p,args);}
 static CoopInteractionGate gate(CoopNetPump p)throws Exception{var f=CoopNetPump.class.getDeclaredField("interactionGate");f.setAccessible(true);return (CoopInteractionGate)f.get(p);}
 static CoopNetPump pump(String local){
  var ids=TestSessions.sequencedIds(local);var s=new CoopSessionState(ids);
  if(local.equals("H")){s=TestSessions.activeHostSession();s.hostAcceptGuest(new CoopPlayerInfo("A","客机甲"),4);s.hostAcceptGuest(new CoopPlayerInfo("B","客机乙"),4);}
  else{s.startGuest(local.equals("A")?"客机甲":"客机乙");s.guestAcceptLobby("lobby-a",new CoopPlayerInfo("H","房主名字"));s.guestAcceptHandshake("session-a");s.recordSeedLock(123,"seed-a","fingerprint-a");s.releaseLobby();s.peerRegistry().register(new CoopPlayerInfo(local.equals("A")?"B":"A",local.equals("A")?"客机乙":"客机甲"));}
  return new CoopNetPump(new RecordingNetService(local.equals("H")?CoopConnectionRole.HOST:CoopConnectionRole.GUEST),s,()->1000L);
 }
 static List<String> rejectAndClose(CoopNetPump p,String holder,String place,boolean acceptFirst)throws Exception{
  if(acceptFirst)gate(p).applyAccepted(new CoopInteractionClaim(place,holder,"空间站",7));
  call(p,"handleInteractionReject",new Class[]{CoopMessages.Message.class},CoopMessages.interactionReject("session-a",10,1000,place,holder==null?"unavailable":"already_claimed_by:"+holder));
  var messages=new ArrayList<String>();var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("addMessage"))messages.add((String)a[0]);return null;});
  call(p,"forceCloseRejectedDialog",new Class[]{CampaignUIAPI.class,InteractionDialogAPI.class,String.class,String.class},ui,null,place,"空间站");return messages;
 }
 @TestFactory Collection<DynamicTest> threePlayersSeeTheActualOtherVisitor(){
  var out=new ArrayList<DynamicTest>();for(String viewer:List.of("H","A","B"))for(String visitor:List.of("H","A","B"))if(!viewer.equals(visitor))out.add(DynamicTest.dynamicTest(viewer+" sees "+visitor,()->{
   var p=pump(viewer);String id=visitor.equals("H")&&viewer.equals("H")?"host-player":visitor;String expected=visitor.equals("H")?"房主名字":visitor.equals("A")?"客机甲":"客机乙";
   if(viewer.equals("H")){var messages=new ArrayList<String>();gate(p).applyAccepted(new CoopInteractionClaim("station",id,"空间站",7));var tracker=CoopNetPump.class.getDeclaredField("rejectTracker");tracker.setAccessible(true);((CoopRejectTracker)tracker.get(p)).onRejected("station");var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("addMessage"))messages.add((String)a[0]);return null;});call(p,"forceCloseRejectedDialog",new Class[]{CampaignUIAPI.class,InteractionDialogAPI.class,String.class,String.class},ui,null,"station","空间站");assertTrue(messages.get(0).startsWith(expected),messages.toString());}
   else assertTrue(rejectAndClose(p,id,"station",true).get(0).startsWith(expected));
  }));return out;
 }
 @Test void rejectionAloneCanNameAnotherGuestWithoutTheAcceptSnapshot()throws Exception{assertTrue(rejectAndClose(pump("B"),"A","station",false).get(0).startsWith("客机甲"));}
 @Test void unknownHolderDoesNotGetLabelledAsTheHost()throws Exception{var text=rejectAndClose(pump("B"),null,"station",false).get(0);assertTrue(text.startsWith("其他玩家"),text);assertFalse(text.contains("房主名字"));}
 @Test void closingAndReopeningDoesNotReuseThePreviousVisitor()throws Exception{var p=pump("B");assertTrue(rejectAndClose(p,"A","station",false).get(0).startsWith("客机甲"));call(p,"forceCloseRejectedDialog",new Class[]{CampaignUIAPI.class,InteractionDialogAPI.class,String.class,String.class},null,null,null,null);assertTrue(rejectAndClose(p,"H","station",false).get(0).startsWith("房主名字"));}

 @Test void anotherGuestNameCanComeFromTheHostLobbyRosterWithoutADirectPeer()throws Exception{
  var p=pump("B");var f=CoopNetPump.class.getDeclaredField("sessionState");f.setAccessible(true);var session=(CoopSessionState)f.get(p);session.peerRegistry().remove("A");
  call(p,"handleLobbyStatus",new Class[]{CoopMessages.Message.class},CoopMessages.lobbyStatus("session-a",7,1000,List.of(new CoopMessages.LobbyPlayer("H","房主名字","READY",true,-1,""),new CoopMessages.LobbyPlayer("A","客机甲新名字","READY",true,-1,""),new CoopMessages.LobbyPlayer("B","客机乙","READY",true,-1,"")),-1,true,"",0));
  assertTrue(rejectAndClose(p,"A","station",false).get(0).startsWith("客机甲新名字"));
  call(p,"resetInteractionState",new Class[]{});assertTrue(rejectAndClose(p,"A","station",false).get(0).startsWith("其他玩家"));
 }
 @Test void sameStationWithANewVisitorPostsANewNamedNotice()throws Exception{
  var p=pump("B");var messages=new ArrayList<String>();var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("addMessage"))messages.add((String)a[0]);return null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);
  gate(p).applyAccepted(new CoopInteractionClaim("station","A","空间站",1));call(p,"applyLocalBlocking",new Class[]{SectorAPI.class},sector);call(p,"applyLocalBlocking",new Class[]{SectorAPI.class},sector);
  gate(p).release("station","A");gate(p).applyAccepted(new CoopInteractionClaim("station","H","空间站",2));call(p,"applyLocalBlocking",new Class[]{SectorAPI.class},sector);
  assertEquals(List.of("客机甲正在与此地点交互：空间站","房主名字正在与此地点交互：空间站"),messages);
 }
 @Test void hostLostRaceAlsoRetainsTheActualVisitorIdentity()throws Exception{
  var p=pump("H");gate(p).applyAccepted(new CoopInteractionClaim("station","B","空间站",1));call(p,"beginLocalInteraction",new Class[]{String.class,String.class,String.class},"station","空间站","");
  var messages=new ArrayList<String>();var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("addMessage"))messages.add((String)a[0]);return null;});call(p,"forceCloseRejectedDialog",new Class[]{CampaignUIAPI.class,InteractionDialogAPI.class,String.class,String.class},ui,null,"station","空间站");assertTrue(messages.get(0).startsWith("客机乙"));assertEquals("B",gate(p).holderOf("station"));
 }
 @Test void fourthPlayerUsesTheirOwnRosterName()throws Exception{
  var p=pump("B");var roster=p.lobbyRosterForTest();roster.replaceAll(List.of(CoopLobbyRoster.mirroredRow("C","客机丙",false,CoopJoinPhase.READY,true,null,"",1000)),1000);
  assertTrue(rejectAndClose(p,"C","station",false).get(0).startsWith("客机丙"));
 }
}
