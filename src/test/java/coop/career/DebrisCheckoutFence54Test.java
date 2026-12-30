package coop.career;

import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import static coop.save.CoopGuestSnapshotStore.*;
import static coop.career.DebrisMarketRecoveryTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Verified B16 guest order alongside a real controller transaction in the test sector. */
class DebrisCheckoutFence54Test {
    final DebrisMarketRecoveryTest d=new DebrisMarketRecoveryTest();
    @BeforeEach void open()throws Exception { d.open(); }
    @AfterEach void close(){ d.close(); }

    @ParameterizedTest @ValueSource(strings={"WRITING","STOCK","ACCEPT","REFUND"})
    void missingMarketReceiptCannotAuthorizeTheNextWrite(String stage)throws Exception {
        d.trade();d.pull();
        boolean refund="REFUND".equals(stage);
        if(refund)d.port.stock().put("supplies",1f);
        var lost=new DebrisWriteFence54Test.Lost<String>("\"stage\":\""+stage+"\"");
        d.f.host.put(HOST,lost);
        var answers=d.port.deliver(d.f.host,d.request());
        assertTrue(lost.lost);
        assertTrue(answers.isEmpty());
        assertEquals(refund?1f:"WRITING".equals(stage)?5f:3f,d.port.stock().get("supplies"));
        if("STOCK".equals(stage)){
            for(int i=0;i<2;i++)assertEquals("REVIEW",body(d.deliver(d.request())).get("state"));
            assertTrue(CoopDebrisCargo.localHold(d.save));
            assertEquals(1000f,d.f.archived("A").getCredits());
            assertEquals(3f,d.port.stock().get("supplies"));
            return;
        }
        var answer=d.deliver(d.request());
        d.port.finish(d.f.a.sector,answer);
        d.port.finish(d.f.a.sector,answer);
        d.verify(!refund);
    }

    @ParameterizedTest @CsvSource({"coop.guestSnapshots.lastComplete.v1,false",PERSISTENT_MAP_KEY+",false",PERSISTENT_KEY+",false",
            "coop.guestSnapshots.debrisUploads.v1,false","coop.guestSnapshots.debrisConfirmed.v1,false",
            "coop.guestSnapshots.lastComplete.v1,true",PERSISTENT_MAP_KEY+",true",PERSISTENT_KEY+",true",
            "coop.guestSnapshots.debrisUploads.v1,true","coop.guestSnapshots.debrisConfirmed.v1,true"})
    void noSecondSaleAfterAnInterruptedHostImage(String slot,boolean after)throws Exception {
        d.trade();d.pull();
        var prior=d.f.archived("A");
        var b=d.f.archived("B");
        var host=new LinkedHashMap<String,Object>(d.f.host){
            boolean lost;
            @Override public Object put(String key,Object value){
                if(!lost && key.equals(slot)){
                    lost=true;
                    if(after){
                        super.put(key,value);
                        throw new IllegalStateException("B16 fault after publishing "+key);
                    }
                    return get(key);
                }
                return super.put(key,value);
            }
        };
        d.f.host=host;
        var answers=d.port.deliver(host,d.request());
        assertTrue(host.lost);
        assertEquals(3f,d.port.stock().get("supplies"));
        assertEquals(13f,d.port.stock().get("ore"));
        assertTrue(answers.isEmpty() || "REVIEW".equals(body(answers.get(0)).get("state")));
        assertSame(prior,d.f.archived("A"));
        assertSame(prior,archived(host,"A",false));
        assertSame(prior,host.get(PERSISTENT_KEY));
        assertSame(b,d.f.archived("B"));
        var answer=d.deliver(d.request());
        assertEquals("ACCEPT",body(answer).get("state"));
        var posted=d.f.archived("A");
        assertSame(posted,host.get(PERSISTENT_KEY));
        assertSame(posted,archived(host,"A",false));
        assertTrue(CoopDebrisFence.confirmedImage(host,posted));
        assertEquals(920f,posted.getCredits());
        assertSame(b,d.f.archived("B"));
        d.port.finish(d.f.a.sector,answer);
        d.port.finish(d.f.a.sector,answer);
        d.verify(true);
    }

    @ParameterizedTest @ValueSource(strings={"coop.guestSnapshots.lastComplete.v1",
            "coop.guestSnapshots.debrisUploads.v1","coop.guestSnapshots.debrisConfirmed.v1"})
    void ordinaryUploadRequiresBothReceiptsBeforeReleasingTheHold(String slot)throws Exception {
        d.pull();
        var a=d.f.a.capture(30000);
        var host=new LinkedHashMap<String,Object>(d.f.host){
            boolean lost;
            @Override public Object put(String key,Object value){
                if(!lost && key.equals(slot)){lost=true;return get(key);}
                return super.put(key,value);
            }
        };
        assertFalse(rememberComplete(host,a));
        assertTrue(host.lost);
        assertTrue(CoopDebrisFence.busy(host,"A"));
        assertFalse(CoopDebrisFence.confirmedImage(host,a));
        assertTrue(rememberComplete(host,a));
        assertFalse(CoopDebrisFence.busy(host,"A"));
        assertTrue(CoopDebrisFence.confirmedImage(host,a));
        assertEquals(1,d.f.rolls.get());
    }
}
