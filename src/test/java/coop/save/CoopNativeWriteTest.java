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
    @Test void expiredCutIsAbandonedEvenWhenTheFirstReturningFrameIsClear(){
        cp.setResultReporter((id,result,delay)->events.add(id+":"+result));
        assertTrue(cp.acceptBound(1,0));
        clear=true;
        assertFalse(cp.tick(target,CoopSaveCheckpoint.SAFETY_CAP_MILLIS));
        assertEquals(List.of("1:abandoned"),events);
        assertFalse(cp.isAutosavePending());
        assertTrue(cp.acceptBound(2,CoopSaveCheckpoint.SAFETY_CAP_MILLIS+1));
        var good=new CoopSaveCheckpoint.AutosaveTarget(){
            public boolean canAutosaveNow(){return true;}
            public void autosave(){CoopNativeWrite.run(owner,()->{CoopNativeWrite.begin(owner);CoopNativeWrite.complete(owner);});}
        };
        assertTrue(cp.tick(good,CoopSaveCheckpoint.SAFETY_CAP_MILLIS+2));
        assertEquals(List.of("1:abandoned","2:saved"),events);
    }
    @Test void deferredCutChecksAssetsBeforeDiskAndFreshRequestCanRetry(){
        cp.setResultReporter((id,result,delay)->events.add(id+":"+result));
        assertTrue(cp.acceptBound(1,0));
        assertFalse(cp.tick(target,5005));
        clear=true;
        var writes=new java.util.concurrent.atomic.AtomicInteger();
        var file=new CoopSaveCheckpoint.AutosaveTarget(){
            public boolean canAutosaveNow(){return true;}
            public void autosave(){writes.incrementAndGet();CoopNativeWrite.run(owner,()->{CoopNativeWrite.begin(owner);CoopNativeWrite.complete(owner);});}
        };
        assertFalse(cp.tick(file,382267,()->{throw new IllegalStateException("changed cargo");}));
        assertEquals(0,writes.get());
        assertFalse(cp.acceptBound(1,382268));
        assertTrue(cp.acceptBound(2,382269));
        assertTrue(cp.tick(file,382270));
        assertEquals(1,writes.get());
        assertEquals(List.of("1:deferred","1:abandoned","2:saved"),events);
    }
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
