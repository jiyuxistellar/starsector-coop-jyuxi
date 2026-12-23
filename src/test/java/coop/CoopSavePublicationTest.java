package coop;

import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopSavePublicationTest {
    @Test void cleanupDoesNotLosePrimaryOrSkipLaterRestores() {
        var p=new CoopSavePublication();
        var events=new ArrayList<String>();
        var disk=new IllegalStateException("prepare");
        assertSame(disk,assertThrows(IllegalStateException.class,()->p.prepare(this,ok->{
            events.add("cut/"+ok);throw new IllegalArgumentException("cut");
        },()->{
            p.restoreWith(()->{events.add("market");throw new IllegalStateException("market");});
            p.restoreWith(()->events.add("drive"));
            p.restoreWith(()->events.add("debris"));
            throw disk;
        })));
        assertEquals(List.of("cut/false","market","drive","debris"),events);
        assertEquals(2,disk.getSuppressed().length);
        assertFalse(p.active());
        assertFalse(p.complete(this,true,()->fail("false publication")));
    }
    @Test void exactlyOneNoticeAfterRetryAndNoPublicationOnSectorChange() {
        var p=new CoopSavePublication();
        var seals=new ArrayList<Boolean>();var notices=new AtomicInteger();
        var calls=new AtomicInteger();
        for (int i=0;i<3;i++) {
            p.prepare(this,seals::add,()->{
                p.restoreWith(calls::incrementAndGet);
                assertThrows(IllegalStateException.class,()->p.prepare(this,seals::add,()->fail()));
                assertFalse(p.complete(this,true,notices::incrementAndGet));
            });
            assertEquals(i==2,p.complete(i==1?new Object():this,i!=0,notices::incrementAndGet));
            assertFalse(p.complete(this,true,notices::incrementAndGet));
            assertFalse(p.complete(this,false,notices::incrementAndGet));
        }
        assertEquals(List.of(false,false,true),seals);
        assertEquals(3,calls.get());assertEquals(1,notices.get());
        System.out.println("PUBLICATION prepare=3 failed=1 differentSector=1 successful=1 cleanups=3 notices=1");
    }
    @Test void unconfirmedCutPreventsAnnouncementAndReleaseStillRuns() {
        var p=new CoopSavePublication();var released=new AtomicBoolean();
        p.prepare(this,ok->{throw new IllegalStateException("mismatch");},()->p.restoreWith(()->released.set(true)));
        assertThrows(IllegalStateException.class,()->p.complete(this,true,()->fail("wrong slot")));
        assertTrue(released.get());assertFalse(p.active());
    }
    @Test void notificationExceptionCannotBeReplayed() {
        var p=new CoopSavePublication();
        p.prepare(this,Assertions::assertTrue,()->{});
        assertThrows(IllegalStateException.class,()->p.complete(this,true,()->{throw new IllegalStateException("notice");}));
        assertFalse(p.complete(this,true,()->fail("double")));
    }
}
