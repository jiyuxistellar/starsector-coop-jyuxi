package coop.combat;

import coop.net.CoopMessages;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.combat.CoopD11APRegressionTest.*;

/** Real sender/assembler/receiver paths; synthetic budget clocks make bounds deterministic. */
class CoopCombatSyncClientBurstTest {
    record Row(String body,int chunk,long serial,long at){}
    static List<Row> rows(CoopCombatEntityStream.Sender source,int count) {
        var result=new ArrayList<Row>();
        for(int tick=1;result.size()<count;tick++)for(var packet:source.encode(fixture(tick),Map.of(),1000+tick*100L)) {
            var d=CoopMessages.parseDatagram(packet);
            for(var part:d.sections())result.add(new Row(part.body(),part.chunk(),part.epoch(),1000+tick*100L));
        }
        return result.subList(0,count);
    }
    static void accept(CoopCombatSyncClient c,Row row){c.accept(row.body(),row.chunk(),row.serial(),row.at());}
    static CoopCombatSyncClient.Publication drain(CoopCombatSyncClient c) {
        CoopCombatSyncClient.Publication last=null;
        for(int i=0;i<12;i++){var next=c.poll();if(next!=null)last=next;}
        return last;
    }
    @Test void exhaustedBudgetPausesBeforePollingThenCatchesUpInOrder() {
        var stream=rows(sender(),400);
        var reference=receiver();
        var clock=new AtomicLong();
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->clock.getAndAdd(7_000_000L))) {
            int next=0;
            while(!c.backpressured() && next<stream.size())accept(c,stream.get(next++));
            assertEquals(96,next);
            assertFalse(c.holding());
            assertNull(c.poll());
            assertTrue(c.backpressured());
            clock.set(0L);
        }
        var stalled=new java.util.concurrent.atomic.AtomicBoolean(true);
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->stalled.get()?clock.getAndAdd(7_000_000L):0L)) {
            int next=0;
            for(int pump=0;pump<32 && next<stream.size();pump++) {
                while(!c.backpressured() && next<stream.size()){
                    var row=stream.get(next++);
                    accept(c,row);
                    reference.accept("host",row.body(),row.chunk(),row.serial(),row.at());
                }
                if(pump==0)assertTrue(c.backpressured());
                stalled.set(false);
                if(next<stream.size())c.poll();
            }
            assertEquals(stream.size(),next);
            assertEquals(reference.appliedTick(),drain(c).sourceTick());
            assertFalse(c.holding(),c.failure());
            assertTrue(c.statistics().contains("syncQueueOverflows=0"));
        }
    }
    @Test void fullNetworkPumpBurstFitsWithoutChangingRawQueueBounds() {
        var stream=rows(sender(),256);var reference=receiver();
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->0L)) {
            for(var row:stream){accept(c,row);reference.accept("host",row.body(),row.chunk(),row.serial(),row.at());}
            assertFalse(c.holding(),c.failure());
            var latest=drain(c);assertNotNull(latest);
            assertEquals(reference.appliedTick(),latest.sourceTick());
            assertTrue(c.statistics().contains("syncAssistedWork=128"),c.statistics());
            assertTrue(c.statistics().contains("syncStateQueuePeak=128"),c.statistics());
            assertTrue(c.statistics().contains("syncQueueOverflows=0"),c.statistics());
        }
    }
    @Test void assistanceBudgetRenewsAcrossPollsAndNeverLosesNewerState() {
        var stream=rows(sender(),1024);var reference=receiver();
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->0L)) {
            for(int start=0;start<stream.size();start+=256){
                for(var row:stream.subList(start,start+256)){accept(c,row);reference.accept("host",row.body(),row.chunk(),row.serial(),row.at());}
                var latest=drain(c);assertFalse(c.holding(),c.failure());assertNotNull(latest);
                assertEquals(reference.appliedTick(),latest.sourceTick());
            }
            assertTrue(c.statistics().contains("syncAssistedWork=512"),c.statistics());
        }
    }
    @Test void timeBudgetExhaustionStillRequestsRecoveryWithinOriginalCap() {
        var nano=new AtomicLong();
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->nano.addAndGet(10_000_000L))) {
            for(var row:rows(sender(),256))accept(c,row);
            assertTrue(c.holding());assertTrue(c.failure().contains("bounded"));
            assertTrue(c.statistics().contains("syncStateQueuePeak=128"),c.statistics());
            assertTrue(c.statistics().contains("syncQueueOverflows=1"),c.statistics());
            assertTrue(c.statistics().contains("syncAssistedWork=0"),c.statistics());
        }
    }
    @Test void reorderedDefinitionsAndDuplicatesRetainProductionDependencies() {
        var source=sender();var stream=new ArrayList<>(rows(source,16));
        // Both receivers see the identical packet order, including repeated fragments.
        Collections.reverse(stream);var cycle=new ArrayList<>(stream);while(stream.size()<256)stream.addAll(cycle);var reference=receiver();
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->0L)) {
            for(var row:stream){accept(c,row);reference.accept("host",row.body(),row.chunk(),row.serial(),row.at());}
            assertFalse(c.holding(),c.failure());var latest=drain(c);assertNotNull(latest);
            assertEquals(reference.flush(20000).entities(),latest.frame().entities());
            assertTrue(reference.dependenciesComplete());assertTrue(latest.requests().isEmpty());
        }
    }
    static void control(CoopCombatSyncClient c,String epoch,String action,CoopCombatSyncJson body,long now) {
        body.put("action",action).put("battleId","b").put("epoch",epoch).put("lease","lease").put("target","p");
        c.control(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",1,now,body.toString(),"host"),now);
    }
    @Test void baselineCommitConsumedByAssistanceIsPublishedAndAcknowledged() {
        var source=sender();var f=fixture(7);var cursor=new CoopCombatEntityStream.Sender.Cursor();
        var baseline=source.baseline(cursor,List.of(new CoopCombatEncodeWorker.Input(f,Map.of(),1700)),1700);
        var packed=CoopCombatBaselineTransfer.pack(baseline.batches());var sent=new ArrayList<CoopCombatSyncJson>();
        try(var c=new CoopCombatSyncClient("s","b","host","p","lease",sent::add,false,()->0L)) {
            // Fill states first, then put complete baseline controls ahead of them.
            for(var row:rows(source,64))accept(c,row);
            control(c,source.epoch,"HELLO",new CoopCombatSyncJson().put("version",1),1700);
            control(c,source.epoch,"BEGIN",new CoopCombatSyncJson().put("base",1).put("token","token").put("tick",baseline.tick()).put("cutEvent",0).put("serialFloor",baseline.serial()).put("entities",baseline.entities()).put("parts",packed.parts().size()).put("bytes",packed.bytes()).put("sha256",packed.sha256()),1700);
            for(int n=0;n<packed.parts().size();n++)control(c,source.epoch,"PART",new CoopCombatSyncJson().put("base",1).put("token","token").put("index",n).put("data",packed.parts().get(n)),1700);
            control(c,source.epoch,"COMMIT",new CoopCombatSyncJson().put("base",1).put("token","token"),1700);
            accept(c,rows(sender(),1).get(0));
            var latest=drain(c);assertNotNull(latest,c.failure());assertTrue(latest.baseline());assertFalse(c.holding());
            c.applied(latest,0,1800);assertTrue(sent.stream().anyMatch(m->m.getString("action").equals("ACK")&&m.getLong("base")==1));
        }
    }
    @Test void closedDecoderDoesNotAssistOrPublish() {
        var c=new CoopCombatSyncClient("s","b","host","p","lease",m->{},false,()->0L);c.close();
        for(var row:rows(sender(),256))accept(c,row);
        assertNull(c.poll());assertTrue(c.statistics().contains("syncDecodeAssists=0"));
    }
}
