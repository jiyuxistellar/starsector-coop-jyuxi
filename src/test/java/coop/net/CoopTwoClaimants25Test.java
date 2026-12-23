package coop.net;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.net.CoopHalfOpenResumeTest.*;
import static coop.net.CoopMessages.Type.*;

/** Two independent loopback sockets know the same retired lease, never two active players. */
class CoopTwoClaimants25Test {
    @BeforeEach void setup(){new CoopHalfOpenResumeTest().settings();}
    @AfterEach void cleanup(){new CoopHalfOpenResumeTest().cleanup();}
    @ParameterizedTest @ValueSource(ints={-1,0,1})
    void sameReservationThroughPump(int delta)throws Exception{
        try(var r=new Room(2)){
            String b=IDS.get(1), leaseB=r.lease(b),old=r.lease(PRIMARY);
            long beforeB=r.generation(b);
            r.session.releaseLobby();
            r.guests.get(PRIMARY).shutdown();
            var grace=r.pump.peerReconnectGraceForTest();
            r.await(()->grace.active(PRIMARY,r.now.get()));
            var window=grace.find(PRIMARY).orElseThrow();
            var one=r.candidate(PRIMARY);var two=r.candidate(PRIMARY);
            r.now.set(window.expiresAtMillis()+delta);
            r.ping(r.guests.get(b));
            // Both requests are already pending when the server first drains the frame.
            r.request(one,PRIMARY,old);r.request(two,PRIMARY,old);
            var m=new ArrayList<CoopMessages.Message>();var n=new ArrayList<CoopMessages.Message>();
            for(int i=0;i<24;i++){r.step();m.addAll(r.receive(one));n.addAll(r.receive(two));Thread.sleep(2);}
            var all=java.util.stream.Stream.concat(m.stream(),n.stream()).toList();
            long success=all.stream().filter(x->x.type()==SESSION_RESUME_ACCEPT).count();
            long refused=all.stream().filter(x->x.type()==SESSION_RESUME_REJECT).count();
            System.out.println("I4 real loopback delta="+delta+" accept="+success+" reject="+refused+" primary="+r.session.peerRegistry().find(PRIMARY).isPresent());
            assertEquals(delta<0?1:0,success);
            // A duplicate may be retired by the successful promotion before dispatch.
            // Never treat silence on a live socket as a refusal.
            int retired=0;
            for(var entry:Map.of(one,m,two,n).entrySet()){
                var replies=entry.getValue().stream().filter(x->x.type()==SESSION_RESUME_ACCEPT||x.type()==SESSION_RESUME_REJECT).toList();
                if(replies.isEmpty()){assertFalse(entry.getKey().isConnected(),"no decision or EOF");retired++;}
                else assertEquals(1,replies.size());
            }
            assertEquals(2,success+refused+retired);
            System.out.println("I4 both outcomes accounted, retired="+retired);
            assertFalse(grace.find(PRIMARY).isPresent());
            assertEquals(beforeB,r.generation(b));assertEquals(leaseB,r.lease(b));
            assertTrue(r.host.isPeerConnectionProven(beforeB,b));
            assertEquals(delta<0,r.session.peerRegistry().find(PRIMARY).isPresent());
            if(delta<0){
                String fresh=r.lease(PRIMARY);long generation=r.generation(PRIMARY);
                assertNotEquals(old,fresh);
                var winner=m.stream().anyMatch(x->x.type()==SESSION_RESUME_ACCEPT)?one:two;
                var denied=winner==one?two:one;
                if(denied.isConnected())r.request(denied,PRIMARY,old);
                long seq=++r.seq;
                r.host.sendTo(PRIMARY,CoopMessages.creditsGrant(SID,seq,r.now.get(),"only-a",7,"isolated"));
                var got=new ArrayList<CoopMessages.Message>();
                r.await(()->{got.addAll(r.receive(winner));return got.stream().anyMatch(x->x.type()==CREDITS_GRANT&&x.seq()==seq);});
                assertEquals(1,got.stream().filter(x->x.type()==CREDITS_GRANT&&x.seq()==seq).count());
                for(var e:List.of(denied,r.guests.get(b)))assertTrue(r.receive(e).stream().noneMatch(x->x.type()==CREDITS_GRANT||x.type()==SESSION_RESUME_ACCEPT));
                assertEquals(generation,r.generation(PRIMARY));assertEquals(fresh,r.lease(PRIMARY));
            }
        }
    }
}
