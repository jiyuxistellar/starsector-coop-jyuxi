package coop.session;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopSameSeat24Test {
    @ParameterizedTest @ValueSource(longs={59999,60000,60001})
    void twoValidRotationsCanConsumeAtMostOneReservation(long now) throws Exception {
        var grace=new CoopPeerReconnectGraceRegistry(60000);
        grace.begin("A","sid","first",0,2);grace.begin("B","sid","other",5000,2);
        var before=grace.snapshot().get("B");
        var both=new CyclicBarrier(2);var threads=Executors.newFixedThreadPool(2);
        try{
            java.util.function.Function<String,Callable<Integer>> claim=next->()->{
                both.await(3,TimeUnit.SECONDS);
                return grace.completeResumeWithRotatedLease("A","sid","first",next,now).isPresent()?1:0;
            };
            var first=threads.submit(claim.apply("next1"));var second=threads.submit(claim.apply("next2"));
            int winners=first.get(4,TimeUnit.SECONDS)+second.get(4,TimeUnit.SECONDS);
            assertEquals(now<60000?1:0,winners);
            assertTrue(grace.completeResumeWithRotatedLease("A","sid","first","late",now+1).isEmpty());
            assertEquals(now<60000?0:1,grace.expire(now).size());
            assertEquals(before,grace.snapshot().get("B"));
            System.out.println("I4 now="+now+" concurrentValidLeases=2 winners="+winners+" B=unchanged");
        }finally{threads.shutdownNow();}
    }
}
