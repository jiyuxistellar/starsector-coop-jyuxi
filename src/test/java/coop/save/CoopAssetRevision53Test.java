package coop.save;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class CoopAssetRevision53Test {
    @ParameterizedTest @EnumSource(CoopAssetRevision.class)
    void anIgnoredWriteCannotAdvertiseANewHeadOrACompletedRestore(CoopAssetRevision ledger) {
        var save=new LinkedHashMap<String,Object>(){
            boolean blocked;
            public Object put(String key,Object value){return blocked?get(key):super.put(key,value);}
            public Object remove(Object key){return blocked?get(key):super.remove(key);}
        };
        var first=ledger.record(save,"A",Map.of("amount","52"),false);
        var changed=Map.of("amount","51");
        save.blocked=true;
        assertThrows(IllegalStateException.class,()->ledger.record(save,"A",changed,false));
        assertEquals(first,ledger.current(save,"A"));
        assertThrows(IllegalStateException.class,()->ledger.install(save,"A",null));
        assertEquals(first,ledger.current(save,"A"));
        save.blocked=false;
        var next=ledger.record(save,"A",changed,false);
        assertTrue(next.follows(first));
        assertEquals(2,next.path().size());
        assertEquals(next,ledger.current(save,"A"));
        save.blocked=true;
        assertThrows(IllegalStateException.class,()->ledger.install(save,"A",first));
        assertEquals(next,ledger.current(save,"A"));
        save.blocked=false;
        ledger.install(save,"A",first);
        assertEquals(first,ledger.current(save,"A"));
        ledger.install(save,"A",null);
        assertNull(ledger.current(save,"A"));
    }
}
