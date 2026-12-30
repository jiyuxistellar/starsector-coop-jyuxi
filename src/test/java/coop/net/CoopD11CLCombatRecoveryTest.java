package coop.net;
import coop.testing.*;
import org.junit.jupiter.api.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11CLCombatRecoveryTest {
 static void drain(CoopNetPump pump)throws Exception{var m=CoopNetPump.class.getDeclaredMethod("drainCombatInbound");m.setAccessible(true);m.invoke(pump);}
 @Test void guestCanAuthenticateAReplacementSocketWithoutCampaignFrames()throws Exception{
  var service=new RecordingNetService(CoopConnectionRole.GUEST);var now=new AtomicLong(1000);var session=TestSessions.activeGuestSession();
  var pump=new CoopNetPump(service,session,now::get);drain(pump);service.connected=false;now.addAndGet(100);drain(pump);
  assertTrue(pump.reconnectCoordinatorForTest().guestReconnecting());
  service.connected=true;service.connectionGeneration++;now.addAndGet(100);service.sent.clear();drain(pump);
  var request=service.sent.stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_REQUEST).findFirst().orElseThrow();
  assertEquals(session.peerSessionId(),CoopMessages.payload(request).requiredString("peerSessionId"));
  var offer=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeAccept("session-a",88,now.get()),"new-lease").withSenderId("host-player");service.inbound.add(ResumeExchange.phase(offer,"PROPOSE"));drain(pump);
  assertTrue(pump.reconnectCoordinatorForTest().active());service.inbound.add(ResumeExchange.phase(offer,"COMPLETE"));drain(pump);
  assertFalse(pump.reconnectCoordinatorForTest().active());assertEquals("new-lease",session.peerSessionId());
 }
 @Test void leaseSerializationPreservesPasswordProofAndSender(){
  var original=CoopMessages.sessionResumeRequest("s",1,1,"A","proof").withSenderId("A");var message=CoopMessages.withResumePeerLease(original,"lease");
  assertEquals("proof",CoopMessages.parseResumeProof(message));assertEquals("A",message.senderId());assertEquals("lease",CoopMessages.payload(message).requiredString("peerSessionId"));
 }
 @Test void secondaryResumeRotatesOnlyItsLeaseAndRejectsAStaleCredential()throws Exception{
  var service=new RecordingNetService(CoopConnectionRole.HOST);var session=TestSessions.activeHostSession();var now=new AtomicLong(1000);
  session.hostAcceptGuest(new coop.session.CoopPlayerInfo("B","B"),3);session.hostAcceptHandshakeForPeer("B");session.peerRegistry().recordSeedLock("B",123,"seed-a","fingerprint-a");
  session.hostAcceptGuest(new coop.session.CoopPlayerInfo("C","C"),3);session.hostAcceptHandshakeForPeer("C");session.peerRegistry().recordSeedLock("C",123,"seed-a","fingerprint-a");
  var previous=session.peerRegistry().find("B").orElseThrow();String other=session.peerRegistry().peerSessionId("C");
  var pump=new CoopNetPump(service,session,now::get);pump.peerReconnectGraceForTest().begin("B",session.sessionId(),previous.peerSessionId(),now.get(),1);session.peerRegistry().markReconnecting("B");
  service.remoteSenderId="B";var handler=CoopNetPump.class.getDeclaredMethod("dispatchOneInbound",CoopMessages.Message.class,long.class);handler.setAccessible(true);
  var bad=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(session.sessionId(),1,1000,"B"),"stale").withSenderId("B");handler.invoke(pump,bad,service.connectionGeneration());
  assertEquals(0,service.sent.stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT).count());assertEquals(previous.peerSessionId(),session.peerRegistry().peerSessionId("B"));
  service.sent.clear();var good=CoopMessages.withResumePeerLease(CoopMessages.sessionResumeRequest(session.sessionId(),2,1000,"B"),previous.peerSessionId()).withSenderId("B");handler.invoke(pump,good,service.connectionGeneration());
  handler.invoke(pump,ResumeExchange.applied(service.lastOfType(CoopMessages.Type.SESSION_RESUME_ACCEPT),"B",previous.peerSessionId()),service.connectionGeneration());
  var accepted=service.sent.stream().filter(m->m.type()==CoopMessages.Type.SESSION_RESUME_ACCEPT).findFirst().orElseThrow();
  assertNotEquals(previous.peerSessionId(),session.peerRegistry().peerSessionId("B"));assertEquals(other,session.peerRegistry().peerSessionId("C"));
  assertEquals(session.peerRegistry().peerSessionId("B"),CoopMessages.payload(accepted).requiredString("peerSessionId"));assertFalse(pump.peerReconnectGraceForTest().active("B",now.get()));
 }
}
