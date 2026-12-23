package coop.career;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DebrisTransmitter33Test {
    private final com.fs.starfarer.api.SettingsAPI original=com.fs.starfarer.api.Global.getSettings();
    @org.junit.jupiter.api.BeforeEach void setup(){ com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings()); }
    @org.junit.jupiter.api.AfterEach void cleanup(){ com.fs.starfarer.api.Global.setSettings(original); }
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
