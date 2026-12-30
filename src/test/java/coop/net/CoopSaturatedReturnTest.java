package coop.net;

import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.net.CoopReconnectControlTransportTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaturatedReturnTest {
    @Test void cancelledOverlayAdmitsConnectionControlWithoutExecutingBattleOrTrade() throws Exception {
        try(var r=new Rig(2)) {
            long generation=r.host.peerConnectionGeneration("peer-0");
            var seen=new ArrayList<Long>();
            var q=new CoopInboundSchedule(r.host,x->seen.add(x.message().seq()),x->x);
            q.prepend(CoopMessages.battleEnd("s",101,1,"round","peer-0","WIN").withSenderId("peer-0"),generation);
            q.prepend(ordinary(0,100),generation);
            r.send(0,ordinary(0,102),new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",103,1,"{}","peer-0"),
                    CoopMessages.ping("s",104,2).withSenderId("peer-0"));
            r.send(1,resume(1,105));
            for(int i=0;i<40&&seen.size()<2;i++) {
                r.ingest();var stats=q.drainCombat(true);
                assertTrue(stats.dispatched()<=48 && stats.polled()<=64);
                Thread.sleep(1);
            }
            assertEquals(Set.of(104L,105L),Set.copyOf(seen));
            assertEquals(4,q.drainCombat(true).deferred());
            assertEquals(2,seen.size());
            q.drainCampaign();
            assertEquals(List.of(100L,101L,102L,103L),seen.subList(2,seen.size()));
            q.drainCampaign();
            assertEquals(6,seen.size());
        }
    }

    @Test void battleAndResumeSurviveFullFifoThenEveryTransactionReturnsInOrder() throws Exception {
        try(var r=new Rig(2)) {
            long generation=r.host.peerConnectionGeneration("peer-0");
            var seen=new ArrayList<Long>();
            var q=new CoopInboundSchedule(r.host,x->seen.add(x.message().seq()),x->x);
            for(int t=9309;t>0;t--)q.prepend(ordinary(0,t),generation);
            r.send(0,ordinary(0,9310),CoopMessages.battleEnd("s",10001,1,"battle","peer-0","WIN").withSenderId("peer-0"));
            r.send(1,resume(1,10002),new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"s",10003,1,"{}","peer-1"));
            for(int i=0;i<40&&seen.size()<3;i++){
                r.ingest();
                var stats=q.drainCombat();
                assertEquals(8192,stats.deferred());
                assertTrue(stats.dispatched()<=48&&stats.polled()<=64);
                Thread.sleep(1);
            }
            assertEquals(Set.of(10001L,10002L,10003L),Set.copyOf(seen));
            assertEquals(3,seen.size());
            q.drainTerminalRejectsBeforeDrop();
            assertEquals(8192,q.drainCombat().deferred());
            q.drainCampaign();
            assertEquals(9313,seen.size());
            for(int i=1;i<=9310;i++)assertEquals((long)i,seen.get(i+2));
            System.out.println("D17/D19/D20 H+A+B peak deferred=8192 txns=9310 fifo=exact resume+end+sync=once");
        }
    }
}
