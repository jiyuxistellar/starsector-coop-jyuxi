package coop.combat;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class CombatResumeNoticeTest {
    @Test void noAnnouncementUntilActuallyRunningOnceInSameRound() {
        var notice = new CombatResumeNotice();
        assertFalse(notice.observe("r",false,true,4));
        assertFalse(notice.observe("r",true,true,5));
        assertFalse(notice.observe("r",true,true,9));
        assertFalse(notice.observe("r",false,true,9));
        assertFalse(notice.observe("r",false,false,10));
        assertTrue(notice.observe("r",false,true,11));
        assertFalse(notice.observe("r",false,true,12));
        assertFalse(notice.observe("r",true,false,12));
        assertFalse(notice.observe("child",false,true,13));
    }

    @Test void repeatedGapsCannotFloodTheNativeHistoryAtOneRevision() {
        var notice=new CombatResumeNotice();
        int rows=0;
        for (int i=0;i<8;i++) {
            float t=9f+i*.15f;
            assertFalse(notice.observe("parent",true,false,t));
            if (notice.observe("parent",false,true,t+.03f)) rows++;
        }
        assertEquals(1,rows,"D2-08 repeated resume at native revision 4");
        assertFalse(notice.observe("parent",false,true,18),"no delayed stale hint");
        assertFalse(notice.observe("parent",true,false,19));
        assertTrue(notice.observe("parent",false,true,20));
        assertFalse(notice.observe("child",true,false,.5f));
        assertTrue(notice.observe("child",false,true,1));
    }

    @Test void genuineNewAuthoritySignalOutranksRecentMessages() {
        var n=new CombatResumeNotice();
        assertTrue(n.announceWait("r",4,1,true));
        assertFalse(n.announceWait("r",4,1,true));
        assertTrue(n.announceWait("r",4,1,false));
        assertFalse(n.observe("r",true,true,1,4));
        assertTrue(n.observe("r",false,true,1.1f,4));
        assertTrue(n.recent(1.2f));
        assertFalse(n.observe("r",true,false,1.2f,5));
        assertFalse(n.recent(1.2f));
        assertTrue(n.announceWait("r",5,1.2f,true));
        assertTrue(n.observe("r",false,true,1.3f,6));
        assertFalse(n.recent(4));
        assertFalse(n.observe("r",true,true,Float.NaN,6));
        assertFalse(n.observe("r",false,true,5,6));
    }
}
