package coop.combat;

import coop.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static coop.combat.CoopCombatEntityStream.*;
import static coop.combat.CoopD11APRegressionTest.*;

class CoopCombatEfficiency281Test {
    static CoopCombatAuthorityFrame events(long tick,List<HitEvent> hits,List<Removal> deaths){
        return new CoopCombatAuthorityFrame("s","b","host",tick,tick*100,List.of(),List.of(),hits,List.of(),deaths,List.of(),1000+tick*100);
    }
    static HitEvent hit(long tick,int n){return new HitEvent("hit-"+tick+"-"+n,tick,"source",fixture(1).entities().get(0).entityId(),"",1,0,false,false);}
    static void hit(Receiver receiver,long tick,int n,boolean show){receiver.reliable(events(tick,List.of(hit(tick,n)),List.of()),1000+tick*100,show);}
    static Receiver loaded(){var receiver=receiver();var f=fixture(1);deliver(receiver,sender().encode(f,Map.of(f.entities().get(0).entityId(),nativeState()),1100),1100);return receiver;}

    @Test void ordinaryReliableBurstRetainsEveryHitAndSidecarWithOneRetirementPass(){
        var receiver=loaded();var before=receiver.flush(1100);var motion=receiver.motionSamples();var loadouts=receiver.completeLoadouts();var runtime=receiver.nativeStates();
        var expected=new ArrayList<HitEvent>();for(int n=0;n<64;n++){expected.add(hit(1,n));hit(receiver,1,n,true);}
        var after=receiver.flush(1100);assertEquals(expected,after.hitEvents());assertEquals(before.entities(),after.entities());assertEquals(before.shipStates(),after.shipStates());assertEquals(before.weapons(),after.weapons());
        assertEquals(motion,receiver.motionSamples());assertEquals(loadouts,receiver.completeLoadouts());assertEquals(runtime,receiver.nativeStates());assertTrue(after.authorityTick()>before.authorityTick());assertEquals(1,receiver.retirementPasses);
        var next=fixture(2);raw(receiver,next,dynamic(next,1,1,1));hit(receiver,2,0,true);assertEquals(2,receiver.retirementPasses);assertEquals(next.entities(),receiver.flush(1200).entities());
    }
    @Test void midBurstRemovalAndHiddenTerminalAlwaysRetireBeforeLaterOrdinaryHits(){
        var receiver=loaded();var missile=CoopD11ANRegressionTest.missile().withPropulsion(new MissileVisual(1,false,false,1));
        var missileFrame=new CoopCombatAuthorityFrame("s","b","host",1,100,List.of(missile),List.of(),List.of());var profile=profile(missileFrame,1);
        raw(receiver,fixture(1),profileRecord(99,profile),dynamicRecord(99,profile,null,missile,null,List.of(),null));hit(receiver,1,0,true);
        var terminal=new HitEvent("missile-impact:terminal",2,"source",missile.entityId(),missile.entityId(),0,0,false,true,true,10,20);
        receiver.reliable(events(2,List.of(terminal),List.of()),1200,false);hit(receiver,2,1,true);
        assertTrue(receiver.flush(1200).entities().stream().noneMatch(e->e.entityId().equals(missile.entityId())));assertEquals(2,receiver.retirementPasses);
        var death=new Removal(fixture(1).entities().get(0).entityId(),2,true);receiver.reliable(events(2,List.of(),List.of(death)),1200,false);hit(receiver,2,2,true);
        var after=receiver.flush(1200);assertTrue(after.entities().isEmpty());assertFalse(after.hitEvents().contains(terminal));assertEquals(List.of(death),receiver.deaths());assertEquals(3,receiver.retirementPasses);
        raw(receiver,fixture(3),dynamic(fixture(3),1,1,1),profileRecord(99,profile),dynamicRecord(99,profile,null,missile,null,List.of(),null));hit(receiver,3,0,true);assertTrue(receiver.flush(1300).entities().isEmpty());assertEquals(4,receiver.retirementPasses);
    }
    @Test void lateProfileWithoutArmorAndExplicitMissingRequestKeepOriginalRetirementSemantics(){
        var receiver=receiver();String id=fixture(1).entities().get(0).entityId();var death=new Removal(id,2,true);
        receiver.reliable(events(2,List.of(),List.of(death)),1200,false);
        var next=fixture(3);raw(receiver,next,dynamic(next,9,1,1));raw(receiver,next,profileRecord(9,profile(next,1)));
        assertFalse(receiver.dependenciesComplete());assertEquals("9",receiver.requests(1300));hit(receiver,3,0,true);
        assertTrue(receiver.dependenciesComplete());assertEquals("",receiver.requests(1600));assertTrue(receiver.flush(1600).entities().isEmpty());assertTrue(receiver.baselineComplete(1));
        long passes=receiver.retirementPasses;receiver.requestEntity(id);assertEquals("9",receiver.requests(1850));hit(receiver,3,1,true);
        assertEquals(passes+1,receiver.retirementPasses);assertEquals("",receiver.requests(2100));assertTrue(receiver.dependenciesComplete());assertTrue(receiver.flush(2100).entities().isEmpty());
    }
    @Test void inheritedTombstonesInvalidateAnAlreadyScannedReceiverWithOldOrNewShortIds(){
        for(int key:new int[]{1,9}){
            var old=loaded();var death=new Removal(fixture(1).entities().get(0).entityId(),2,true);old.reliable(events(2,List.of(),List.of(death)),1200,false);
            var staged=receiver();var f=fixture(3);raw(staged,f,profileRecord(key,profile(f,1)),armorRecord(key,armor(f,1)),dynamic(f,key,1,1));hit(staged,3,0,true);assertEquals(1,staged.retirementPasses);
            staged.inheritTombstones(old);hit(staged,3,1,false);assertEquals(2,staged.retirementPasses);assertTrue(staged.flush(1300).entities().isEmpty());assertTrue(staged.baselineComplete(1));assertEquals(List.of(death),staged.deaths());
        }
    }
    @Test void rejectedSemanticTransactionDoesNotInvalidateOrPublishItsRolledBackState(){
        for(boolean alreadyScanned:new boolean[]{false,true}){
        var receiver=loaded();if(alreadyScanned)hit(receiver,1,0,true);receiver.flush(1100);long passes=receiver.retirementPasses;
        var other=CoopD11ANRegressionTest.missile();var foreign=new CoopCombatAuthorityFrame("s","b","host",2,200,List.of(other),List.of(),List.of());
        assertThrows(IllegalArgumentException.class,()->raw(receiver,fixture(2),dynamic(fixture(2),1,1,1),profileRecord(1,profile(foreign,2))));
        assertEquals(1,receiver.appliedTick());assertNull(receiver.flush(1200));hit(receiver,2,0,true);assertEquals(passes+(alreadyScanned?0:1),receiver.retirementPasses);assertEquals(fixture(1).entities(),receiver.flush(1200).entities());
        }
    }
    @Test void foreignReliableScopeCannotConsumePendingRetirementWork(){
        var receiver=loaded();var foreign=new CoopCombatAuthorityFrame("wrong","b","host",1,100,List.of(),List.of(),List.of());
        assertThrows(IllegalArgumentException.class,()->receiver.reliable(foreign,1100,true));assertEquals(0,receiver.retirementPasses);
        hit(receiver,1,0,true);assertEquals(1,receiver.retirementPasses);assertEquals(List.of(hit(1,0)),receiver.flush(1100).hitEvents());
    }
    @Test void ordinaryDuplicateAndHiddenBurstsRetainHistoryBoundAndStillPublish(){
        var receiver=loaded();for(int n=0;n<300;n++){hit(receiver,1,n,true);hit(receiver,1,n,true);}for(int n=300;n<330;n++)hit(receiver,1,n,false);
        var visible=receiver.flush(1100);assertEquals(256,visible.hitEvents().size());assertEquals(hit(1,44),visible.hitEvents().get(0));assertEquals(hit(1,299),visible.hitEvents().get(255));assertEquals(1,receiver.retirementPasses);
        receiver.reliable(events(2,List.of(),List.of()),1200,false);var signal=receiver.flush(1200);assertNotNull(signal);assertTrue(signal.authorityTick()>visible.authorityTick());assertEquals(visible.hitEvents(),signal.hitEvents());assertEquals(1,receiver.retirementPasses);
    }

    static final class RecoveryRig implements AutoCloseable {
        final CoopCombatEntityStream.Sender source=sender();final List<CoopCombatSyncJson> controls=new ArrayList<>();final CoopCombatSyncServer server;
        long now=100000,sequence;boolean failPreparation;CoopCombatAuthorityFrame current=CoopD11DYSyncTest.frame(1);
        RecoveryRig(){server=new CoopCombatSyncServer("s","b","host",source,new CoopCombatSyncServer.Port(){
            public void control(String target,CoopCombatSyncJson data){controls.add(data);}
            public boolean datagram(String target,String packet){return true;}
            public CoopNetService.PeerPressure pressure(String target){return new CoopNetService.PeerPressure(0,0,0,0,0,0);}
            public List<CoopCombatEncodeWorker.Input> recovery(long at){if(failPreparation)throw new IllegalStateException("fixture preparation failure");return List.of(new CoopCombatEncodeWorker.Input(current,Map.of(),at));}
        });var leases=new LinkedHashMap<String,String>();leases.put("p0","lease0");leases.put("p1","lease1");server.recipients(leases,now);server.capture(current,now);source.encode(current,Map.of(),now);}
        CoopCombatSyncJson envelope(String action,String player){return new CoopCombatSyncJson().put("action",action).put("battleId","b").put("epoch",server.epoch).put("lease",player.equals("p0")?"lease0":"lease1").put("target","host");}
        void message(String player,CoopCombatSyncJson data){server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++sequence,now,data.toString(),player),now);}
        void request(String player,String reason){var data=envelope("REQUEST",player);if(reason!=null)data.put("reason",reason);message(player,data);}
        void commit(String player){server.tick(++now);server.tick(++now);var state=server.state(player);message(player,envelope("ACK",player).put("token",state.recoveryToken).put("base",state.baselineVersion));}
        public void close(){server.close();}
    }
    @Test void openingRecoveryCauseSurvivesTimeoutAndRetryThenChangesAfterSuccessfulAck(){
        try(var rig=new RecoveryRig()){
            rig.request("p0","reliable event gap");var state=rig.server.state("p0");long opened=state.recoveryTriggerAt;
            rig.request("p0","duplicate in-flight");assertEquals("reliable event gap",state.recoveryTrigger);assertEquals(1,state.baselineAttempts);
            rig.server.tick(++rig.now);rig.server.tick(++rig.now);rig.now+=12001;rig.server.tick(rig.now);
            assertEquals("baseline commit timeout under congestion",state.failure);assertEquals("reliable event gap",state.recoveryTrigger);
            rig.request("p0","baseline transfer timeout");assertEquals(2,state.baselineAttempts);assertEquals(opened,state.recoveryTriggerAt);assertEquals("reliable event gap",state.recoveryTrigger);
            rig.commit("p0");assertEquals(0,state.baselineAttempts);assertEquals("",state.failure);assertEquals("reliable event gap",state.recoveryTrigger);
            rig.now+=2001;rig.request("p0","reliable system state dependency pending");assertEquals("reliable system state dependency pending",state.recoveryTrigger);assertEquals(rig.now,state.recoveryTriggerAt);
        }
    }
    @Test void rejectedAndRateLimitedRequestsCannotCreateOrOverwriteDiagnosticEpisode(){
        try(var rig=new RecoveryRig()){
            rig.message("intruder",rig.envelope("REQUEST","p0").put("reason","foreign sender"));
            rig.message("p0",rig.envelope("REQUEST","p0").put("lease","old").put("reason","old lease"));
            rig.message("p0",rig.envelope("REQUEST","p0").put("epoch","old").put("reason","old epoch"));assertEquals("",rig.server.state("p0").recoveryTrigger);
            rig.request("p0","p0 opening");rig.commit("p0");rig.request("p0","too soon");assertEquals("p0 opening",rig.server.state("p0").recoveryTrigger);assertEquals(1,rig.server.state("p0").baselineRecoveries);
            rig.request("p1","p1 opening");assertEquals("p1 opening",rig.server.state("p1").recoveryTrigger);assertEquals("p0 opening",rig.server.state("p0").recoveryTrigger);
        }
    }
    @Test void diagnosticReasonIsOptionalBoundedAndSingleLineEvenAfterBlankPrefix(){
        for(Object reason:Arrays.asList(null,17,true,new CoopCombatSyncJson().put("nested","not a reason"),"\r\n\t", " ".repeat(100_000)+"late reason", "\u200e".repeat(160)+"late reason", "gap\r\nqueue\u0000"+"x".repeat(400))){
            try(var rig=new RecoveryRig()){
                var request=rig.envelope("REQUEST","p0");if(reason!=null)request.put("reason",reason);rig.message("p0",request);var state=rig.server.state("p0");assertEquals(CoopCombatPeerSyncState.Mode.RECOVERING,state.mode);assertFalse(state.recoveryTrigger.isBlank());assertTrue(state.recoveryTrigger.length()<=160);
                assertFalse(state.recoveryTrigger.chars().anyMatch(c->Character.isISOControl(c)||c=='\n'||c=='\r'||Character.getType(c)==Character.FORMAT));
                if(!(reason instanceof String))assertEquals("client requested baseline; reason unavailable",state.recoveryTrigger);
            }
        }
    }
    @Test void preparationFailureAndRetryBudgetResetRetainOriginalCauseWithoutChangingRetryPolicy(){
        try(var rig=new RecoveryRig()){
            rig.failPreparation=true;rig.request("p0","initial missing state");var state=rig.server.state("p0");long opened=state.recoveryTriggerAt;
            assertTrue(state.failure.startsWith("baseline preparation:"));rig.now+=31000;rig.request("p0","later timeout");
            assertEquals(1,state.baselineAttempts,"existing 30-second budget reset remains");assertEquals(opened,state.recoveryTriggerAt);assertEquals("initial missing state",state.recoveryTrigger);
            for(int n=0;n<3;n++){rig.now+=2001;rig.request("p0","retry");}assertEquals(CoopCombatPeerSyncState.Mode.HELD,state.mode);assertEquals("baseline retry limit",state.failure);assertEquals(4,state.baselineAttempts);assertEquals("initial missing state",state.recoveryTrigger);
        }
    }
    @Test void automaticRecoveryRecordsTheActualServerOpeningCause(){
        try(var rig=new RecoveryRig()){
            rig.now+=3001;rig.server.tick(rig.now);assertEquals("no applied authority progress",rig.server.state("p0").recoveryTrigger);assertEquals(CoopCombatPeerSyncState.Mode.RECOVERING,rig.server.state("p0").mode);
        }
    }
    @Test void sendQueueOverflowCauseIsNotMislabeledAsMeasuredSimulationLag(){
        try(var rig=new RecoveryRig()){
            rig.server.normal(new CoopCombatEncodeWorker.Output(rig.current,Collections.nCopies(513,"packet"),0,"",null),rig.now);
            var state=rig.server.state("p0");assertEquals(2000,state.lag);assertEquals("bounded recipient send queue: full baseline required",state.failure);
            rig.server.tick(rig.now);assertEquals(CoopCombatPeerSyncState.Mode.RECOVERING,state.mode);assertEquals("bounded recipient send queue: full baseline required",state.recoveryTrigger);
        }
    }
}
