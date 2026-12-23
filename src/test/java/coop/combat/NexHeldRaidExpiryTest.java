package coop.combat;

import com.fs.starfarer.api.impl.campaign.intel.raid.ActionStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import exerelin.campaign.intel.raid.NexRaidActionStage;
import exerelin.campaign.intel.raid.RemnantRaidActionStage;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NexHeldRaidExpiryTest {
    @Test void eachSupportedRaidKeepsItsRealElapsedTimeWhileOnlyTheCutoffIsDeferred() throws Exception {
        var elapsed=field("elapsed");
        var deadline=field("maxDays");
        for (var type:List.of(NexRaidActionStage.class,RemnantRaidActionStage.class)) {
            var selected=stage(type);
            var independent=stage(type);
            deadline.set(selected,10f);deadline.set(independent,10f);
            elapsed.set(selected,8f);elapsed.set(independent,8f);
            var actions=new AtomicInteger();
            assertFalse(CoopHeldCrisisRoute.NexRaidExpiry.advance(selected,1f,actions::incrementAndGet));
            assertTrue(CoopHeldCrisisRoute.NexRaidExpiry.advance(selected,3f,()->{
                elapsed.set(selected,11f);
                assertTrue(selected.getElapsed()<selected.getMaxDays());
                assertEquals(10f,independent.getMaxDays());
                assertEquals(8f,independent.getElapsed());
                actions.incrementAndGet();
            }));
            assertEquals(1,actions.get());
            assertEquals(11f,selected.getElapsed());
            assertEquals(10f,selected.getMaxDays());
            assertEquals(1f,selected.getExtraDaysUsed());
        }
    }

    @Test void anAbortedNativeAdvanceCannotLeaveTheTemporaryDeadlineInItsSave() throws Exception {
        var selected=stage(NexRaidActionStage.class);
        field("elapsed").set(selected,12f);
        field("maxDays").set(selected,10f);
        assertThrows(IllegalStateException.class,()->CoopHeldCrisisRoute.NexRaidExpiry.advance(selected,1f,()->{
            throw new IllegalStateException("interrupted native advancement");
        }));
        assertEquals(10f,selected.getMaxDays());
        assertEquals(12f,selected.getElapsed());
    }

    private static VarHandle field(String name) throws ReflectiveOperationException {
        return MethodHandles.privateLookupIn(BaseRaidStage.class,MethodHandles.lookup()).findVarHandle(BaseRaidStage.class,name,float.class);
    }

    private static ActionStage stage(Class<? extends ActionStage> type) throws ReflectiveOperationException {
        // The timer fields belong to the original stage; its constructor would also create live routes.
        var access=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        assertTrue(access.trySetAccessible());
        return (ActionStage)((sun.misc.Unsafe)access.get(null)).allocateInstance(type);
    }
}
