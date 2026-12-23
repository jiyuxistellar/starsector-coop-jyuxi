package coop.combat;

import coop.net.CoopConnectionRole;
import coop.net.CoopNetPump;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.util.CoopLog;
import org.apache.log4j.Level;
import org.apache.log4j.WriterAppender;
import org.apache.log4j.PatternLayout;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import static org.junit.jupiter.api.Assertions.*;

/** D3-k1 B35129: the native personal slot exists. It must not count as a room cut. */
class CoopPersonalBattleWriteTest {
    private static CoopPreBattleAutosave get(CoopNetPump p) throws ReflectiveOperationException {
        var f=CoopNetPump.class.getDeclaredField("battleBridge");
        var a=CoopBattleBridge.class.getDeclaredField("autosave");
        f.setAccessible(true);
        a.setAccessible(true);
        return (CoopPreBattleAutosave)a.get(f.get(p));
    }

    @Test void nativePersonalSuccessIsNotARefusalOrAHostCut() throws Exception {
        var service=new RecordingNetService(CoopConnectionRole.GUEST);
        try(var pump=new CoopNetPump(service, TestSessions.activeGuestSession(),()->3400L)) {
            var save=get(pump);
            var logger=CoopLog.getLogger(CoopPreBattleAutosave.class);
            var sink=new StringWriter();
            var app=new WriterAppender(new PatternLayout("%m%n"),sink);
            Level before=logger.getLevel();
            logger.addAppender(app);
            try {
                logger.setLevel(Level.INFO);
                boolean written=save.invoke(()->pump.finishRoomSave(true),"D3-k1-B");
                String messages=sink.toString();
                assertTrue(written,messages);
                assertTrue(messages.contains("PERSONAL_WRITTEN"),messages);
                assertFalse(messages.contains("HOST_PUBLISHED") || messages.contains("REFUSED"),messages);
                assertFalse(pump.announcePublication());
                save.request("same guest");
                assertFalse(save.isPending());
            } finally {
                logger.removeAppender(app);
                logger.setLevel(before);
                app.close();
            }
        }
    }

    @Test void refusalMissingLateAndConflictingCallbacksKeepRetryOpen() throws Exception {
        try(var pump=new CoopNetPump(new RecordingNetService(CoopConnectionRole.GUEST),
                TestSessions.activeGuestSession(),()->3500L)) {
            var save=get(pump);
            assertFalse(save.invoke(()->pump.finishRoomSave(false),"veto"));
            pump.finishRoomSave(true);
            assertFalse(save.invoke(()->{},"no receipt"));
            assertFalse(save.invoke(()->{pump.finishRoomSave(false);pump.finishRoomSave(true);},"conflict"));
            assertFalse(save.invoke(()->{pump.finishRoomSave(true);pump.finishRoomSave(false);},"reverse"));
            assertThrows(IllegalStateException.class,()->save.invoke(()->{
                pump.finishRoomSave(true);
                throw new IllegalStateException("io");
            },"io"));
            save.request("retry");
            assertTrue(save.isPending());
            assertFalse(pump.announcePublication());
        }
    }

    @Test void hostWithoutCapturedCutMustNotPublishOrThrottle() throws Exception {
        try(var pump=new CoopNetPump(new RecordingNetService(CoopConnectionRole.HOST),
                TestSessions.activeHostSession(),()->3500L)) {
            var save=get(pump);
            assertFalse(save.invoke(()->pump.finishRoomSave(true),"uninspected"));
            save.request("retry");
            assertTrue(save.isPending());
            assertFalse(pump.announcePublication());
        }
    }

    @Test void personalWriteNeverCoolsDownTheHostAndChangedRoleIsNotAnApproval() throws Exception {
        class Mutable extends RecordingNetService {
            CoopConnectionRole current=CoopConnectionRole.GUEST;
            Mutable(){ super(CoopConnectionRole.GUEST); }
            @Override public CoopConnectionRole role() { return current; }
        }
        var net=new Mutable();
        try(var pump=new CoopNetPump(net,TestSessions.activeGuestSession(),()->5012L)) {
            var save=get(pump);
            assertFalse(save.invoke(()->save.publication(true),"host receipt in personal call"));
            assertFalse(save.invoke(()->{
                pump.finishRoomSave(true);
                net.current=CoopConnectionRole.HOST;
            },"changed role"));
            net.current=CoopConnectionRole.GUEST;
            save.request("still retrying");
            assertTrue(save.isPending());
            save.cancel();
            assertTrue(save.invoke(()->pump.finishRoomSave(true),"guest only"));
            net.current=CoopConnectionRole.HOST;
            save.request("host must run first coordinated cut");
            assertTrue(save.isPending());
            save.cancel();
            net.current=CoopConnectionRole.GUEST;
            save.request("guest again");
            assertFalse(save.isPending());
        }
    }
}
