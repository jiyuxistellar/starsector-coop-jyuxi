package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.combat.CoopBattleBridge;
import coop.net.*;
import coop.session.*;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11CJGuestMarketExitTest {
 @TestFactory Collection<DynamicTest> actualHostAndGuestRolesReturnAndLeaveAfterRewardOverlay(){
  var cases=new ArrayList<DynamicTest>();
  for(int players:List.of(2,3,4))for(int role=0;role<players;role++)for(boolean redrawFails:List.of(false,true)){
   int p=players,r=role;
   cases.add(DynamicTest.dynamicTest(p+" players active role "+r+" redrawFails="+redrawFails,()->{
    var oldSector=Global.getSector();var oldSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    try{
     var host=new CoopSessionState();host.startHost("H");var guests=new ArrayList<CoopSessionState>();
     for(int i=1;i<p;i++){
      var guest=new CoopSessionState();guest.startGuest("G"+i);
      host.hostAcceptGuest(new CoopPlayerInfo(guest.localPlayerId(),"G"+i),3);
      String sid=host.hostAcceptHandshakeForPeer(guest.localPlayerId());
      host.peerRegistry().recordSeedLock(guest.localPlayerId(),123,"seed","fp");
      guest.guestAcceptLobby(host.provisionalLobbyId(),new CoopPlayerInfo(host.localPlayerId(),"H"));
      guest.guestAcceptHandshake(sid,host.peerRegistry().find(guest.localPlayerId()).orElseThrow().peerSessionId());
      guest.recordSeedLock(123,"seed","fp");guests.add(guest);
     }
     host.recordSeedLock(123,"seed","fp");var session=r==0?host:guests.get(r-1);
     assertTrue(session.handshakeValidated());assertNotNull(session.seedLong());
     var net=new CoopNetService(){public CoopConnectionRole role(){return r==0?CoopConnectionRole.HOST:CoopConnectionRole.GUEST;}public boolean isConnected(){return true;}};
     var m=new CoopD11CIMarketBackTest.Menu();m.failedRefresh=redrawFails;
     var ui=api(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")?m.dialog:null);
     Global.setSector(api(SectorAPI.class,(n,a)->n.equals("getCampaignUI")?ui:null));
     var wrapper=new CoopStationMarketDialog(m.raw,new CoopBattleBridge(net,session,()->1000L,new CoopSharedPauseCoordinator()),m.dialog);
     m.current.set(wrapper);wrapper.markBattleReturn();wrapper.beforeRewards();wrapper.resumeAfterRewards();
     wrapper.optionSelected("返回","mktGoBack");assertTrue(m.options.contains("marketLeave"));
     wrapper.optionSelected("离开","marketLeave");assertEquals(1,m.dismissals);assertFalse(m.options.contains("mktGoBack"));
    }finally{Global.setSector(oldSector);Global.setSettings(oldSettings);}
   }));
  }
  return cases;
 }
}
