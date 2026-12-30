package coop.combat;

import coop.net.CoopMessages;
import coop.net.CoopNetService;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;

/** Real sender/server/client paths, with one independently stalled guest among three. */
class CoopCombatRecoveryRegressionTest {
    @Test void inheritedDeathsKeepRecoveryDefinitionsWithoutResurrectingShips() {
        for(boolean freshShortIds:new boolean[]{false,true}) {
            var source=sender();var old=receiver();var frame=CoopD11DYSyncTest.frame(7);
            deliver(old,source.encode(frame,Map.of(),100231),100231);
            var death=new CoopCombatAuthorityFrame.Removal(frame.entities().get(0).entityId(),8,true);
            old.reliable(new CoopCombatAuthorityFrame("s","b","host",8,264,List.of(),List.of(),List.of(),List.of(),List.of(death),List.of(),100264),100264,false);
            if(freshShortIds) {
                source=sender();var e=frame.entities().get(0);
                var unrelated=new CoopCombatAuthorityFrame.EntityState("unrelated","",e.kind(),e.side(),e.specId(),e.displayName(),0,0,0,0,0,0,1,0,false,false,CoopShieldType.NONE,0,0,0,true);
                source.encode(new CoopCombatAuthorityFrame("s","b","host",8,264,List.of(unrelated),List.of(),List.of(),List.of(),List.of(),List.of(),100264),Map.of(),100264);
            }
            var baseline=source.baseline(new CoopCombatEntityStream.Sender.Cursor(),List.of(new CoopCombatEncodeWorker.Input(CoopD11DYSyncTest.frame(9),Map.of(),100297)),100297);
            var staged=receiver();staged.inheritTombstones(old);for(var batch:baseline.batches())staged.acceptRaw(batch,100297);
            assertTrue(staged.baselineComplete(baseline.entities()),"dead roster definition; fresh IDs="+freshShortIds);assertTrue(staged.dependenciesComplete());
            assertTrue(staged.flush(100297).entities().isEmpty(),"recovery must not resurrect an inherited death");
            deliver(staged,source.encode(CoopD11DYSyncTest.frame(10),Map.of(),100330),100330);assertTrue(staged.flush(100330).entities().isEmpty());assertEquals(List.of(death),staged.deaths());
        }
    }

    static final class Rig implements AutoCloseable {
        final Map<String,CoopCombatSyncClient> clients=new LinkedHashMap<>();
        final Map<String,List<String>> actions=new LinkedHashMap<>();
        final Map<String,CoopCombatSyncClient.Publication> publications=new HashMap<>();
        final List<CoopMessages.Message> delayedBaseline=new ArrayList<>();
        final CoopCombatEntityStream.Sender source=sender();final CoopCombatSyncServer server;
        CoopCombatAuthorityFrame current=CoopD11DYSyncTest.frame(1);
        long now=100000,sequence;boolean stallEvents=true,delayBaseline,deadRosterEntry;
        int backlog,peak;
        long oldest;
        Rig(){this(false);}
        Rig(boolean spectator){

            server=new CoopCombatSyncServer("s","b","host",source,new CoopCombatSyncServer.Port() {
                public void control(String id,CoopCombatSyncJson data) {
                    String action=data.getString("action");actions.get(id).add(action);
                    if(id.equals("p2")&&stallEvents&&action.equals("EVENT"))return;
                    var message=new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++sequence,now,data.toString(),"host");
                    if(id.equals("p2")&&delayBaseline&&Set.of("BEGIN","PART","COMMIT").contains(action))delayedBaseline.add(message);else clients.get(id).control(message,now);
                }
                public boolean datagram(String id,String packet) {if(id.equals("p2")&&backlog>0)return false;var datagram=CoopMessages.parseDatagram(packet);for(var row:datagram.sections())clients.get(id).accept(row.body(),row.chunk(),row.epoch(),now);return true;}
                public CoopNetService.PeerPressure pressure(String id){
                    if(id.equals("p2")&&backlog>0){
                        peak=Math.max(peak,backlog);
                        return new CoopNetService.PeerPressure(backlog,backlog*768L,oldest,backlog,backlog*512L,oldest);
                    }
                    return new CoopNetService.PeerPressure(0,0,0,0,0,0);
                }
                public List<CoopCombatEncodeWorker.Input> recovery(long at){return List.of(new CoopCombatEncodeWorker.Input(current,Map.of(),at));}
            });
            var leases=new LinkedHashMap<String,String>();
            for(int n=spectator?1:0;n<3;n++) {String id="p"+n,lease="lease"+n;leases.put(id,lease);actions.put(id,new ArrayList<>());clients.put(id,new CoopCombatSyncClient("s","b","host",id,lease,data->server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",++sequence,now,data.toString(),id),now),false,()->0L));}
            server.recipients(leases,now);
        }
        void step(int tick,int hitCount) {
            now=100000+tick*33L;var frame=CoopD11DYSyncTest.frame(tick);var hits=new ArrayList<CoopCombatAuthorityFrame.HitEvent>();
            for(int n=0;n<hitCount;n++)hits.add(new CoopCombatAuthorityFrame.HitEvent("hit-"+tick+"-"+n,tick,"",frame.entities().get(0).entityId(),"",1,0,false,false));
            var deaths=deadRosterEntry&&tick==2?List.of(new CoopCombatAuthorityFrame.Removal(frame.entities().get(0).entityId(),tick,true)):List.<CoopCombatAuthorityFrame.Removal>of();var entities=frame.entities();
            if(deadRosterEntry&&tick>=2) {var e=entities.get(0);entities=List.of(new CoopCombatAuthorityFrame.EntityState(e.entityId(),e.ownerPlayerId(),e.kind(),e.side(),e.specId(),e.displayName(),e.x(),e.y(),e.velocityX(),e.velocityY(),e.facing(),e.angularVelocity(),0,e.fluxLevel(),e.shieldPresent(),e.shieldActive(),e.shieldType(),e.shieldFacing(),e.shieldRadius(),e.shieldArc(),false,e.sourceEntityId(),e.sourceSlotId(),e.sourceWeaponId(),e.propulsion()));}
            current=new CoopCombatAuthorityFrame("s","b","host",tick,frame.simulationMillis(),entities,frame.weapons(),hits,frame.shipStates(),deaths,List.of(),now);
            server.capture(current,now);server.normal(new CoopCombatEncodeWorker.Output(current,source.encode(current,Map.of(),now),0,"",null),now);server.tick(now);drain();
        }
        void drain() {for(var entry:clients.entrySet()) {var client=entry.getValue();for(int n=0;n<12;n++){var publication=client.poll();if(publication!=null){publications.put(entry.getKey(),publication);client.applied(publication,10,now);}}client.tick(now);}}
        void releaseBaseline() {delayBaseline=false;for(var message:delayedBaseline)clients.get("p2").control(message,now);delayedBaseline.clear();drain();}
        void healthyGuestsRemainNormal(int minimumAppliedTick) {
            for(String id:List.of("p0","p1")) {assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,server.state(id).mode,id);assertTrue(server.state(id).appliedTick>=minimumAppliedTick,id+" applied="+server.state(id).appliedTick);assertFalse(actions.get(id).contains("HELD"),id);assertFalse(actions.get(id).contains("BEGIN"),id);assertFalse(clients.get(id).holding(),clients.get(id).failure());}
        }
        public void close(){clients.values().forEach(CoopCombatSyncClient::close);server.close();}
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void f46ViewerRecoversLastPublishedTickOrStaysHeldUnderLoad(boolean sustained){
        try(var rig=new Rig(true)){
            rig.stallEvents=false;
            for(int t=6560;t<=6599;t++)rig.step(t,0);
            var viewer=rig.server.state("p2");var pilot=rig.server.state("p1");
            long previous=viewer.appliedTick;
            rig.backlog=96;rig.oldest=230;rig.step(6600,0);
            assertEquals(CoopCombatPeerSyncState.Mode.REDUCED,viewer.mode);
            rig.backlog=102;rig.oldest=460;rig.step(6601,0);rig.step(6602,0);
            long cut=rig.now;int last=6602;
            assertEquals(102,rig.peak);assertEquals(previous,viewer.appliedTick);
            if(sustained){
                for(int n=1;n<=1350&&viewer.mode!=CoopCombatPeerSyncState.Mode.HELD;n++){
                    rig.oldest+=33;rig.step(++last,0);
                }
                assertEquals(CoopCombatPeerSyncState.Mode.HELD,viewer.mode,viewer.failure);
                assertFalse(rig.server.readyForInput("p2","lease2"));
                assertEquals(CoopCombatPeerSyncState.Mode.NORMAL,pilot.mode);
                assertTrue(pilot.appliedTick>=last-35);assertEquals(4,viewer.baselineAttempts);
                System.out.println("F46 sustained viewer HELD last="+last+" applied="+viewer.appliedTick+" pilot="+pilot.appliedTick+
                        " depth="+rig.peak+" injectedOldest="+rig.oldest+" heldAfter="+(rig.now-cut)+" reason="+viewer.failure);
                return;
            }
            rig.backlog=0;rig.oldest=0;
            for(int j=0;j<220&&viewer.appliedTick<last;j++){
                rig.now+=33;rig.server.tick(rig.now);rig.drain();
            }
            System.out.println("F46 viewer peak="+rig.peak+" ageAtCut=460 last="+last+" previous="+previous+" applied="+viewer.appliedTick+
                    " decoded="+rig.publications.get("p2").frame().authorityTick()+" elapsed="+(rig.now-cut)+" recoveries="+viewer.baselineRecoveries);
            assertEquals(last,rig.publications.get("p2").frame().authorityTick());
            assertEquals(last,viewer.appliedTick);assertTrue(rig.server.readyForInput("p2","lease2"));
            rig.server.recipients(Map.of("p1","lease1"),rig.now);
            assertNull(rig.server.state("p2"));assertFalse(rig.server.readyForInput("p2","lease2"));
        }
    }
    @Test void journalPressureAutomaticallyRecoversOnlyTheStalledGuest() {
        try(var rig=new Rig()) {
            rig.deadRosterEntry=true;
            for(int tick=1;tick<=42;tick++) {rig.step(tick,256);rig.healthyGuestsRemainNormal(tick<32?1:31);if(rig.server.state("p2").baselineRecoveries>0)rig.stallEvents=false;}
            var guest=rig.server.state("p2");assertTrue(rig.actions.get("p2").contains("HELD"));assertTrue(rig.actions.get("p2").contains("BEGIN"),"HELD must schedule a baseline without reconnecting");assertEquals(1,guest.baselineRecoveries);assertFalse(rig.clients.get("p2").holding(),rig.clients.get("p2").failure());assertTrue(guest.eventAck>256*34L);assertNotEquals(CoopCombatPeerSyncState.Mode.HELD,guest.mode);
            assertTrue(rig.publications.get("p2").frame().entities().isEmpty());assertEquals(1,rig.publications.get("p2").removals().size());rig.healthyGuestsRemainNormal(31);
        }
    }
    @Test void activeBaselineCutReleasesOldJournalPrefixBeforeClientAcknowledges() {
        try(var rig=new Rig()) {
            for(int tick=1;tick<=29;tick++)rig.step(tick,256);assertEquals(0,rig.server.state("p2").eventAck);rig.delayBaseline=true;rig.server.request("p2",rig.now);assertEquals(CoopCombatPeerSyncState.Mode.RECOVERING,rig.server.state("p2").mode);
            for(int tick=30;tick<=36;tick++) {rig.step(tick,256);assertEquals(CoopCombatPeerSyncState.Mode.RECOVERING,rig.server.state("p2").mode);assertFalse(rig.actions.get("p2").contains("HELD"));rig.healthyGuestsRemainNormal(tick<32?1:31);}
            rig.releaseBaseline();rig.stallEvents=false;assertEquals(1,rig.server.state("p2").baselineRecoveries);for(int tick=37;tick<=48;tick++)rig.step(tick,64);assertFalse(rig.clients.get("p2").holding(),rig.clients.get("p2").failure());assertTrue(rig.server.state("p2").eventAck>256*29L);assertFalse(rig.actions.get("p2").contains("HELD"));rig.healthyGuestsRemainNormal(31);
        }
    }
    @Test void newerJournalPressureReplacesAnObsoleteTransferAndRejectsItsAck() {
        try(var rig=new Rig()) {
            rig.step(1,256);rig.delayBaseline=true;rig.server.request("p2",rig.now);String obsoleteToken=rig.server.state("p2").recoveryToken;long obsoleteBase=rig.server.state("p2").baselineVersion;
            for(int tick=2;tick<=36;tick++)rig.step(tick,256);assertTrue(rig.actions.get("p2").contains("HELD"));assertEquals(obsoleteBase,rig.server.state("p2").baselineVersion,"journal replacement also respects the two-second retry spacing");
            // Keep the original burst through tick36; the added cooldown wait uses
            // the original post-burst rate instead of doubling its overload duration.
            for(int tick=37;tick<=66;tick++)rig.step(tick,64);assertTrue(rig.server.state("p2").baselineVersion>obsoleteBase);
            rig.server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",9999,rig.now,new CoopCombatSyncJson().put("action","ACK").put("battleId","b").put("epoch",rig.server.epoch).put("lease","lease2").put("target","host").put("token",obsoleteToken).put("base",obsoleteBase).toString(),"p2"),rig.now);assertEquals(0,rig.server.state("p2").baselineRecoveries);
            rig.releaseBaseline();rig.stallEvents=false;assertEquals(1,rig.server.state("p2").baselineRecoveries);for(int tick=67;tick<=78;tick++)rig.step(tick,64);assertFalse(rig.clients.get("p2").holding(),rig.clients.get("p2").failure());rig.healthyGuestsRemainNormal(60);
        }
    }
    @Test void automaticJournalRecoveryStillHonorsTheExistingRetryBudget() {
        try(var rig=new Rig()) {
            rig.delayBaseline=true;
            // Sustained128/tick stays within healthy EVENT/ACK throughput; only C is stalled.
            for(int tick=1;tick<=300;tick++)rig.step(tick,128);var guest=rig.server.state("p2");assertEquals(CoopCombatPeerSyncState.Mode.HELD,guest.mode);assertEquals("baseline retry limit",guest.failure);assertEquals(4,guest.baselineAttempts);assertEquals(3,rig.actions.get("p2").stream().filter("BEGIN"::equals).count());
            for(int tick=301;tick<=315;tick++)rig.step(tick,128);assertEquals(4,guest.baselineAttempts);assertEquals(3,rig.actions.get("p2").stream().filter("BEGIN"::equals).count());rig.healthyGuestsRemainNormal(280);
        }
    }
}
