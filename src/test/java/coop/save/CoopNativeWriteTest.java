package coop.save;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopNativeWriteTest {
    private final Object owner=new Object();
    private final List<String> events=new ArrayList<>();
    private final CoopSaveCheckpoint cp=new CoopSaveCheckpoint();
    private boolean clear;
    private final CoopSaveCheckpoint.AutosaveTarget target=new CoopSaveCheckpoint.AutosaveTarget(){
        public boolean canAutosaveNow(){return clear;}
        public void autosave(){CoopNativeWrite.run(owner,()->{
            CoopNativeWrite.begin(owner);
            if (events.size()==1) CoopNativeWrite.fail(); // RC8 returns normally
            else CoopNativeWrite.complete(owner);
        });}
    };
    @Test void wx3bRejectedWriteCannotBecomeSavedOnReturnAndCleanRetryOnlyReportsOnce(){
        cp.setResultReporter((id,result,delay)->events.add(id+":"+result));
        assertTrue(cp.acceptBound(1,0));
        assertFalse(cp.tick(target,5000));
        clear=true;
        assertFalse(cp.tick(target,31316));
        assertFalse(cp.acceptBound(1,32000));
        assertTrue(cp.acceptBound(2,32500));
        assertTrue(cp.tick(target,32600));
        assertFalse(cp.tick(target,32601));
        assertFalse(cp.acceptBound(1,32602));
        assertEquals(List.of("1:deferred","1:abandoned","2:saved"),events);
    }
    @Test void missingVetoedForeignAndDoubleCallbacksCannotProveANativeFile(){
        for (Runnable job:List.<Runnable>of(()->{},
             ()->CoopNativeWrite.complete(new Object()),
             ()->{CoopNativeWrite.fail();CoopNativeWrite.complete(owner);},
             ()->{CoopNativeWrite.complete(owner);CoopNativeWrite.complete(owner);},
             ()->{throw new IllegalStateException("disk");})) {
            assertThrows(IllegalStateException.class,()->CoopNativeWrite.run(owner,()->{
                CoopNativeWrite.begin(owner); job.run();
            }));
        }
    }
}
