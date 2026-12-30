package coop.career;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DebrisTransmitter33Test {
    private final com.fs.starfarer.api.SettingsAPI original=com.fs.starfarer.api.Global.getSettings();
    @org.junit.jupiter.api.BeforeEach void setup(){ com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings()); }
    @org.junit.jupiter.api.AfterEach void cleanup(){ com.fs.starfarer.api.Global.setSettings(original); }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"no-intent","replace","changed-key","fault-after-activation"})
    void signalLedgerMustRetainIntentAndNeverClobberAnotherOutcome(String cut) {
        var rows=new LinkedHashMap<String,String>(){
            public String put(String key,String value) {
                if(cut.equals("no-intent")&&value.equals("DISPATCHING"))return null;
                return super.put(key,value);
            }
        };
        var body=Map.<String,Object>of("place","test","field","1270","seal","original");
        String key=DebrisTransmitter.key(body);
        var calls=new AtomicInteger();
        if(cut.equals("changed-key"))rows.put(key,coop.compat.CoopNexCommandLedger.json(Map.of("place","test","field","1271","seal","original","owner","A","result","SIGNAL")));
        assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatch(rows,key,body,"A",true,()->{
            calls.incrementAndGet();
            if(cut.equals("replace"))rows.put(key,"other");
            if(cut.equals("fault-after-activation"))throw new IllegalStateException("lost after effect");
        }));
        assertEquals(Set.of("replace","fault-after-activation").contains(cut)?1:0,calls.get());
        if(cut.equals("replace"))assertEquals("other",rows.get(key));
        if(cut.equals("fault-after-activation")){
            assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatch(rows,key,body,"B",true,calls::incrementAndGet));
            assertEquals(1,calls.get());
        }
    }

    @Test void v2052NativeSeedAndOneAuthorityDispatchAcrossRetries() {
        long seed=-359216493168868283L;
        var h=new LinkedHashMap<String,String>();
        var body=Map.<String,Object>of("place","test","field","1270","seal","same");
        var id=DebrisTransmitter.key(body);
        var n=new AtomicInteger();
        var independent=new Random(seed);for(int i=0;i<50;i++)independent.nextLong();
        assertTrue(independent.nextFloat()<.5f);
        assertTrue(DebrisTransmitter.triggered(seed,.5f));assertFalse(DebrisTransmitter.triggered(seed,0f));
        var record=DebrisTransmitter.dispatch(h,id,body,"A",true,n::incrementAndGet);
        assertEquals(record,DebrisTransmitter.dispatch(new TreeMap<>(h),id,body,"B",true,n::incrementAndGet));
        assertEquals(1,n.get());
        var split=new LinkedHashMap<String,String>();
        assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatch(split,id,body,"A",true,()->{throw new IllegalStateException();}));
        assertThrows(IllegalStateException.class,()->DebrisTransmitter.dispatch(split,id,body,"A",true,n::incrementAndGet));
        assertEquals(1,n.get());
    }
}
