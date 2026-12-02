package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static coop.net.MissionTcpRoom312.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite, distinct 2/3/4-seat TCP scenarios; never an all-player/category or load matrix. */
class CoopMissionCrossRoom312Test {
    SettingsAPI old;
    @BeforeEach void before(){old=Global.getSettings();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(null);Global.setSettings(old);}
    private static void trace(String scenario,MissionTcpRoom312 room){
        var value=new ArrayList<Object>();
        for(var end:room.ends){
            var messages=end.net.received.stream().filter(m->switch(m.type()){
                case MISSION_CLAIM_REQUEST,MISSION_CLAIM_ACCEPT,MISSION_CLAIM_REJECT,MISSION_POOL_SNAPSHOT->true;
                default->false;}).toList();
            // Message.toString retains all six envelope fields, payload and receive order.
            value.add(List.of(end.id(),messages,end.board().pool(),room.claimsBy(end.id())));
        }
        System.out.println("COOP_CROSS_ROOM_OBSERVATION "+scenario+" "+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test void twoSeatsHostClaimWinsAndARepeatNeverTalliesTwice()throws Exception{
        try(var r=new MissionTcpRoom312(2)){
            var guest=r.ends.get(1);
            assertTrue(r.host.replicator().hostClaimMissionLocally(MISSION));
            r.await(()->r.host.id().equals(guest.board().claimHolder(MISSION)),"host acceptance reaches guest pump");
            assertEquals(1,r.claimsBy(r.host.id()));
            assertTrue(r.host.replicator().hostClaimMissionLocally(MISSION));
            r.await(()->guest.claims().size()==2,"duplicate is acknowledged");
            assertEquals(1,r.claimsBy(r.host.id()));
            assertEquals(CoopMessages.payload(guest.claims().get(0)).requiredLong("hostSeq"),
                    CoopMessages.payload(guest.claims().get(1)).requiredLong("hostSeq"));
            r.request(guest,MISSION);r.await(()->guest.claims().size()==3,"late guest receives a reject");
            assertEquals(CoopMessages.Type.MISSION_CLAIM_REJECT,guest.claims().get(2).type());
            assertEquals("already_claimed_by:"+r.host.id(),CoopMessages.payload(guest.claims().get(2)).requiredString("reason"));
            assertEquals(0,r.claimsBy(guest.id()));assertNull(r.host.board().claimHolder("unrelated-offer"));
            trace("two-seat-host",r);
        }
    }
    @Test void threeSeatsSecondaryGuestWinsAndPrivateRepliesDoNotAlterTheOtherSeat()throws Exception{
        try(var r=new MissionTcpRoom312(3)){
            var primary=r.ends.get(1);var secondary=r.ends.get(2);
            r.request(secondary,MISSION);
            r.await(()->secondary.id().equals(secondary.board().claimHolder(MISSION)),"secondary receives accept");
            assertTrue(primary.claims().isEmpty(),"request reply uses this TCP peer, never a broadcast");
            assertNull(primary.board().claimHolder(MISSION));
            r.request(primary,MISSION);r.await(()->primary.claims().size()==1,"primary loses the race");
            assertEquals(CoopMessages.Type.MISSION_CLAIM_REJECT,primary.claims().get(0).type());
            assertEquals(1,secondary.claims().size());assertEquals(1,r.claimsBy(secondary.id()));
            assertEquals(0,r.claimsBy(primary.id()));assertFalse(r.host.replicator().hostClaimMissionLocally(MISSION));
            r.request(secondary,MISSION);r.await(()->secondary.claims().size()==2,"same player retry still accepted");
            assertEquals(1,r.claimsBy(secondary.id()));assertEquals(0,r.claimsBy(r.host.id()));
            assertNull(primary.board().claimHolder("unrelated-offer"));
            r.publishPool();
            for(var e:r.ends)assertEquals(secondary.id(),e.board().entry(MISSION).acceptedByPlayerId());
            trace("three-seat-secondary",r);
        }
    }
    @Test void fourSeatsArrivalOrderRejectsTwoLosersAndLeavesTheirOtherClaimsIndependent()throws Exception{
        try(var r=new MissionTcpRoom312(4)){
            var first=r.ends.get(3);var loserA=r.ends.get(1);var loserB=r.ends.get(2);
            r.request(first,MISSION);r.await(()->first.id().equals(r.host.board().claimHolder(MISSION)),"third guest arrives first");
            r.request(loserA,MISSION);r.await(()->loserA.claims().size()==1,"first loser gets its ordered reply");
            r.request(loserB,MISSION);
            r.await(()->loserA.claims().size()==1&&loserB.claims().size()==1,"both distinct loser sockets get replies");
            for(var loser:List.of(loserA,loserB)){
                assertEquals(CoopMessages.Type.MISSION_CLAIM_REJECT,loser.claims().get(0).type());
                assertEquals("already_claimed_by:"+first.id(),CoopMessages.payload(loser.claims().get(0)).requiredString("reason"));
                assertEquals(0,r.claimsBy(loser.id()));
            }
            r.request(loserB,"unrelated-offer");
            r.await(()->loserB.id().equals(r.host.board().claimHolder("unrelated-offer")),"a losing seat can claim another task");
            assertEquals(first.id(),r.host.board().claimHolder(MISSION));assertEquals(1,r.claimsBy(first.id()));
            assertEquals(1,r.claimsBy(loserB.id()));assertEquals(0,r.claimsBy(loserA.id()));
            assertEquals(1,first.claims().size());assertEquals(1,loserA.claims().size());
            r.publishPool();
            for(var e:r.ends){assertEquals(first.id(),e.board().entry(MISSION).acceptedByPlayerId());
                assertEquals(loserB.id(),e.board().entry("unrelated-offer").acceptedByPlayerId());}
            trace("four-seat-independent",r);
        }
    }
    @Test void threeSeatsAClaimCannotNameADifferentAuthenticatedPlayer()throws Exception{
        try(var r=new MissionTcpRoom312(3)){
            var victim=r.ends.get(1);var sender=r.ends.get(2);
            sender.net.send(CoopMessages.missionClaimRequest(sender.session.sessionId(),sender.net.nextSeq(),r.now.get(),MISSION,victim.id()));
            r.await(()->r.host.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.MISSION_CLAIM_REQUEST),"actual hostile packet reaches host");
            assertNull(r.host.board().claimHolder(MISSION),"payload player must be bound to actual TCP sender");
            assertEquals(0,r.claimsBy(victim.id()));assertEquals(0,r.claimsBy(sender.id()));assertTrue(victim.claims().isEmpty());
        }
    }
    @Test void fourSeatsWrongCampaignSessionDoesNotClaimOrAffectAnotherSeat()throws Exception{
        try(var r=new MissionTcpRoom312(4)){
            var sender=r.ends.get(3);
            sender.net.send(CoopMessages.missionClaimRequest("foreign-session",sender.net.nextSeq(),r.now.get(),MISSION,sender.id()));
            r.await(()->r.host.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.MISSION_CLAIM_REQUEST),"foreign-session packet is observed");
            assertNull(r.host.board().claimHolder(MISSION),"active campaign is not permission for another session");
            for(var e:r.ends.subList(1,4)){assertEquals(0,r.claimsBy(e.id()));assertTrue(e.claims().isEmpty());}
        }
    }
    @Test void fourSeatsASeedUnlockedGuestCannotClaimWhileOtherGuestsKeepWorking()throws Exception{
        try(var r=new MissionTcpRoom312(4,3)){
            var unready=r.ends.get(3);var ready=r.ends.get(2);
            assertFalse(r.host.session.peerRegistry().find(unready.id()).orElseThrow().seedLocked());
            unready.net.send(CoopMessages.missionClaimRequest(unready.session.sessionId(),unready.net.nextSeq(),r.now.get(),MISSION,unready.id()));
            r.await(()->r.host.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.MISSION_CLAIM_REQUEST),"unready packet reaches actual host ingress");
            assertNull(r.host.board().claimHolder(MISSION),"seed lock is per seat");
            r.request(ready,MISSION);r.await(()->ready.id().equals(ready.board().claimHolder(MISSION)),"ready secondary remains usable");
            assertEquals(1,r.claimsBy(ready.id()));assertEquals(0,r.claimsBy(unready.id()));
        }
    }
    @Test void fourSeatsSecondaryResumeChangesItsLeaseButDoesNotRepeatItsExistingClaim()throws Exception{
        // Reuse the real TCP resume facility, not an invented session-state transition. Its host
        // runs production control dispatch; mission packets additionally run the campaign drain.
        try(var r=new CoopHalfOpenResumeTest.Room(3)){
            String actor="guest-two",other="guest-three";
            var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION),entry("unrelated-offer")));
            var initial=r.guests.get(actor);long oldGeneration=r.generation(actor),otherGeneration=r.generation(other);
            String oldLease=r.lease(actor),otherLease=r.lease(other);
            initial.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            r.await(()->{
                try{CoopCombatReconnectPriorityTest.campaignDrain(r.pump);}
                catch(Exception error){throw new AssertionError(error);}
                return actor.equals(replicator.missionBoard().claimHolder(MISSION));
            });
            var initialReplies=new ArrayList<CoopMessages.Message>();
            r.await(()->{initialReplies.addAll(r.receive(initial));return initialReplies.stream().anyMatch(m->m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT);});
            var first=initialReplies.stream().filter(m->m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT).findFirst().orElseThrow();
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());

            r.now.addAndGet(CoopNetService.HALF_OPEN_REPLACE_MILLIS+1);
            for(String id:CoopHalfOpenResumeTest.IDS)if(!id.equals(actor))r.ping(r.guests.get(id));
            r.step();var replacement=r.candidate(actor);r.request(replacement,actor,oldLease);
            r.await(()->r.generation(actor)!=oldGeneration&&r.host.peerForTest(1).proven());
            assertNotEquals(oldLease,r.lease(actor));assertEquals(otherLease,r.lease(other));assertEquals(otherGeneration,r.generation(other));
            r.receive(replacement); // Consume only the actual resume response, before the business retry.
            replacement.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            var received=new ArrayList<CoopMessages.Message>();
            r.await(()->{
                try{CoopCombatReconnectPriorityTest.campaignDrain(r.pump);}
                catch(Exception error){throw new AssertionError(error);}
                received.addAll(r.receive(replacement));
                return received.stream().anyMatch(m->m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT);
            });
            var repeat=received.stream().filter(m->m.type()==CoopMessages.Type.MISSION_CLAIM_ACCEPT).findFirst().orElseThrow();
            assertEquals(CoopMessages.payload(first).requiredLong("hostSeq"),CoopMessages.payload(repeat).requiredLong("hostSeq"));
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
            r.guests.get(other).send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),"unrelated-offer",other));
            r.await(()->{
                try{CoopCombatReconnectPriorityTest.campaignDrain(r.pump);}
                catch(Exception error){throw new AssertionError(error);}
                return other.equals(replicator.missionBoard().claimHolder("unrelated-offer"));
            });
            assertEquals(actor,replicator.missionBoard().claimHolder(MISSION));
            assertEquals(1,r.pump.sessionStatsForTest().player(other).missionsClaimed());
            assertEquals(otherGeneration,r.generation(other));assertEquals(otherLease,r.lease(other));
        }
    }
    @Test void fourSeatsSecondarysActualQueuedClaimSurvivesItsProvenSocketDrop()throws Exception{
        try(var r=new CoopHalfOpenResumeTest.Room(3)){
            String actor="guest-two";var sender=r.guests.get(actor);var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION)));
            long generation=r.generation(actor);
            sender.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            sender.beginFrame();sender.flushOutbound();sender.shutdown();
            r.await(()->r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
            assertEquals(coop.session.CoopPeerSessionRegistry.Status.RECONNECTING,r.session.peerRegistry().find(actor).orElseThrow().status());
            assertEquals(generation,r.pump.peerReconnectGraceForTest().find(actor).orElseThrow().attachGeneration());
            CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertEquals(actor,replicator.missionBoard().claimHolder(MISSION),"already-framed native claim belongs to the proved old generation");
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
        }
    }
    @Test void twoSeatsPrimarysActualQueuedClaimSurvivesTheDropWithoutTrustingTheNextSocket()throws Exception{
        try(var r=new CoopHalfOpenResumeTest.Room(1)){
            String actor=CoopHalfOpenResumeTest.PRIMARY;var sender=r.guests.get(actor);
            long oldGeneration=r.generation(actor);
            var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION),entry("unrelated-offer")));
            sender.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            sender.beginFrame();sender.flushOutbound();sender.shutdown();
            r.await(()->r.pump.reconnectCoordinatorForTest().hostWaiting());
            CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertEquals(actor,replicator.missionBoard().claimHolder(MISSION));
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
            assertTrue(r.pump.preDropMessagesAppliedForTest()>0,"production grace admitted the old socket's actual frame");
            var replacement=r.candidate(actor);
            replacement.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),"unrelated-offer",actor));
            r.await(()->r.generation(actor)>oldGeneration);
            assertFalse(r.host.peerForTest(0).proven());CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertNull(replicator.missionBoard().claimHolder("unrelated-offer"));
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
            assertTrue(r.pump.reconnectCoordinatorForTest().hostWaiting());
        }
    }
    @Test void fourSeatsAnUnprovenReplacementCannotUseASecondarysOldMissionIdentity()throws Exception{
        try(var r=new CoopHalfOpenResumeTest.Room(3)){
            String actor="guest-two";var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION)));
            long oldGeneration=r.generation(actor);r.guests.get(actor).shutdown();
            r.await(()->r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
            var stranger=r.candidate(actor);
            stranger.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            r.await(()->r.generation(actor)>oldGeneration);
            assertFalse(r.host.peerForTest(1).proven(),"new socket has supplied no lease/password/resume proof");
            CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertNull(replicator.missionBoard().claimHolder(MISSION),"same sender text is not the old connection's proof");
            assertEquals(0,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
            assertTrue(r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
        }
    }
    @Test void fourSeatsASecondaryResumeCannotEraseProofOfItsAlreadyDeferredClaim()throws Exception{
        try(var r=new CoopHalfOpenResumeTest.Room(3)){
            String actor="guest-two";var sender=r.guests.get(actor);var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION)));
            long generation=r.generation(actor);String lease=r.lease(actor);
            sender.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            sender.beginFrame();sender.flushOutbound();sender.shutdown();
            r.await(()->r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
            assertNull(replicator.missionBoard().claimHolder(MISSION),"combat drain retained the actual campaign claim");
            assertEquals(0,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
            var replacement=r.candidate(actor);r.request(replacement,actor,lease);
            r.await(()->r.generation(actor)!=generation&&r.host.peerForTest(1).proven());
            assertFalse(r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));assertNotEquals(lease,r.lease(actor));
            CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertEquals(actor,replicator.missionBoard().claimHolder(MISSION),"resume control priority must not revoke a queued old proof");
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
        }
    }
    @Test void fourSeatsResumeControlCannotEraseProofOfAnOldClaimStillInTheTransportFifo()throws Exception{
        try(var r=new CoopHalfOpenResumeTest.Room(3)){
            String actor="guest-two";var sender=r.guests.get(actor);var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION)));
            long generation=r.generation(actor);String lease=r.lease(actor);
            sender.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            sender.beginFrame();sender.flushOutbound();sender.shutdown();
            // Drive transport only: it frames the old claim and notices FIN, but no Pump path has
            // copied the old receipt into deferredInbound before the replacement's control arrives.
            for(int i=0;i<100&&r.host.isPeerConnected(actor);i++){r.host.beginFrame();r.host.flushOutbound();Thread.sleep(2);}
            assertFalse(r.host.isPeerConnected(actor));assertFalse(r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
            var replacement=r.candidate(actor);r.request(replacement,actor,lease);
            r.await(()->r.generation(actor)!=generation&&r.host.peerForTest(1).proven());
            assertFalse(r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));assertNotEquals(lease,r.lease(actor));
            assertNull(replicator.missionBoard().claimHolder(MISSION));CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertEquals(actor,replicator.missionBoard().claimHolder(MISSION),"proof must be attached when the real socket framed this receipt");
            assertEquals(1,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
        }
    }
    @Test void fourSeatsAClaimReadBeforeThisSocketsSuccessfulResumeNeverBorrowsItsFutureProof()throws Exception{
        try(var r=new CoopHalfOpenResumeTest.Room(3)){
            String actor="guest-two";var replicator=r.pump.campaignReplicatorForBridge();
            replicator.missionBoard().applySnapshot(List.of(entry(MISSION)));
            long generation=r.generation(actor);String lease=r.lease(actor);r.guests.get(actor).shutdown();
            r.await(()->r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
            var replacement=r.candidate(actor);
            replacement.send(CoopMessages.missionClaimRequest(CoopHalfOpenResumeTest.SID,++r.seq,r.now.get(),MISSION,actor));
            // The claim and following valid resume share the new socket. Production control
            // extraction processes resume first, which must not retroactively prove that claim.
            r.request(replacement,actor,lease);
            r.await(()->r.generation(actor)!=generation&&r.host.peerForTest(1).proven());
            assertFalse(r.pump.peerReconnectGraceForTest().active(actor,r.now.get()));
            CoopCombatReconnectPriorityTest.campaignDrain(r.pump);
            assertNull(replicator.missionBoard().claimHolder(MISSION));assertEquals(0,r.pump.sessionStatsForTest().player(actor).missionsClaimed());
        }
    }
}
