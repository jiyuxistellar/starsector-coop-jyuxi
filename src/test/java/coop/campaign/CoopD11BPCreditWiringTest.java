package coop.campaign;
import coop.net.*;
import coop.session.*;
import coop.testing.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BPCreditWiringTest {
 static class Service extends RecordingNetService {
  final String id;final List<String> targets=new ArrayList<>();
  Service(String id,CoopConnectionRole role){super(role);this.id=id;}
  @Override public boolean isPeerConnected(String id){return Set.of("host-player","guest-player","guest-b").contains(id);}
  @Override public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){assertTrue(isPeerConnected(to));targets.add(to);sent.add(m.withSenderId(id));return true;}
  @Override public void send(CoopMessages.Message m){fail("targeted payment must never broadcast");}
  CoopMessages.Message take(){assertFalse(sent.isEmpty());return sent.remove(0);}
 }
 @AfterEach void cleanup(){CoopCreditTransfer.uninstall();}
 @Test void actualReplicatorRoutesGuestToGuestThroughHostWithoutCreditingHost(){
  var hs=TestSessions.activeHostSession();hs.hostAcceptGuest(new CoopPlayerInfo("guest-b","另一位客机"),3);hs.hostAcceptHandshakeForPeer("guest-b");
  var bs=new CoopSessionState(()->"guest-b");bs.startGuest("另一位客机");bs.guestAcceptLobby("lobby-a",new CoopPlayerInfo("host-player","Host"));bs.guestAcceptHandshake("session-a");bs.recordSeedLock(TestSessions.SEED,"seed-a","fingerprint-a");
  var hostWire=new Service("host-player",CoopConnectionRole.HOST);var aWire=new Service("guest-player",CoopConnectionRole.GUEST);var bWire=new Service("guest-b",CoopConnectionRole.GUEST);
  var host=new CoopCampaignReplicator(hostWire,hs,()->1000);var a=new CoopCampaignReplicator(aWire,TestSessions.activeGuestSession(),()->1000);var b=new CoopCampaignReplicator(bWire,bs,()->1000);
  var hostWallet=new FakeCreditEngine(10000);var aWallet=new FakeCreditEngine(10000);var bWallet=new FakeCreditEngine(10000);
  host.replaceCreditTransferEngineForTest(hostWallet);a.replaceCreditTransferEngineForTest(aWallet);b.replaceCreditTransferEngineForTest(bWallet);
  assertFalse(host.creditTransfer().directed().recipients().stream().anyMatch(p->p.playerId().equals("guest-b")),"a peer still checking its world must not receive a transfer");
  hs.peerRegistry().recordSeedLock("guest-b",TestSessions.SEED,"seed-a","fingerprint-a");
  var roster=List.of(new CoopMessages.LobbyPlayer("host-player","Host","READY",true,-1,""),new CoopMessages.LobbyPlayer("guest-player","A","READY",true,-1,""),new CoopMessages.LobbyPlayer("guest-b","B","READY",true,-1,""));a.updateCreditRoster(roster);b.updateCreditRoster(roster);
  assertEquals(2,a.creditTransfer().directed().recipients().size());
  assertEquals(CoopCreditTransfer.Result.SENT,a.creditTransfer().directed().send("guest-b",700));assertEquals(List.of("host-player"),aWire.targets);
  host.handle(aWire.take());assertEquals(List.of("guest-b"),hostWire.targets);assertEquals(10000,hostWallet.credits);
  b.handle(hostWire.take());host.handle(bWire.take());a.handle(hostWire.take());
  assertEquals(9300,aWallet.credits);assertEquals(10700,bWallet.credits);assertEquals(10000,hostWallet.credits);assertEquals(0,a.creditTransfer().directed().pendingCount());
 }
 @Test void oldGrantParserCannotMistakeADirectedRequestForAnIncomingPayment(){
  var e=new CoopDirectedCreditTransfer.Envelope("ledger","a","b",700,"REQUEST");var wire=CoopDirectedCreditTransfer.message("s",1,1000,e);
  assertThrows(IllegalArgumentException.class,()->CoopMessages.parseCreditsGrant(wire));assertEquals(700,CoopDirectedCreditTransfer.Envelope.parse(wire.payloadJson()).amount());
 }
}
