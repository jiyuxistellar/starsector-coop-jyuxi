package coop.launcher;

import java.awt.GraphicsEnvironment;
import java.awt.event.WindowEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.*;
import javax.swing.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** Real JFrame on a Linux virtual desktop; no start(), fake connection results or game launch. */
class CoopStartupAnimationWindowTest {
    private CoopLauncherApp app;
    private JFrame frame;
    private CoopStartupAnimation animation;
    private final AtomicInteger heartbeat=new AtomicInteger();
    private Timer heartbeatTimer;
    private static Object field(Object instance,String name) {
        try{Field f=instance.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(instance);}
        catch(Exception ex){throw new AssertionError(ex);}
    }
    private void invoke(String name){try{Method m=CoopLauncherApp.class.getDeclaredMethod(name);m.setAccessible(true);m.invoke(app);}catch(Exception ex){throw new AssertionError(ex);}}
    @BeforeEach void openOriginalFrame() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(),"Native window requires a desktop");
        SwingUtilities.invokeAndWait(()->{
            CoopTheme.install();app=new CoopLauncherApp();invoke("buildFrame");frame=(JFrame)field(app,"frame");
            ((JToggleButton)field(app,"hostSegment")).setSelected(true);invoke("onRoleChanged");
            animation=CoopStartupAnimation.install(frame,(CoopStartupAnimation.Avatar)field(app,"startupAvatar"));
            try{Field f=CoopLauncherApp.class.getDeclaredField("startupAnimation");f.setAccessible(true);f.set(app,animation);}catch(Exception ex){throw new AssertionError(ex);}
            frame.setVisible(true);
            heartbeatTimer=new Timer(25,e->heartbeat.incrementAndGet());heartbeatTimer.start();
        });
    }
    @AfterEach void shutdown() throws Exception {if(app!=null)SwingUtilities.invokeAndWait(()->{heartbeatTimer.stop();invoke("shutdown");});}
    @Test void originalWindowRunsEightSecondsWithoutBlockingEdtThenRestoresItsControls() throws Exception {
        long start=System.nanoTime();boolean ended=false;
        while(System.nanoTime()-start<12_000_000_000L){AtomicBoolean done=new AtomicBoolean();SwingUtilities.invokeAndWait(()->done.set(animation.isFinished()));if(done.get()){ended=true;break;}Thread.sleep(25);}
        assertTrue(ended);double seconds=(System.nanoTime()-start)/1e9;
        assertTrue(seconds>=7.6 && seconds<12,"wall-clock animation duration "+seconds);
        assertTrue(heartbeat.get()>40,"EDT heartbeat must keep running while animation paints");
        SwingUtilities.invokeAndWait(()->{
            assertNotSame(animation,frame.getGlassPane());assertFalse(animation.timerRunning());assertFalse(animation.keyHookInstalled());
            JToggleButton guest=(JToggleButton)field(app,"guestSegment");guest.doClick();assertTrue(guest.isSelected());
            JToggleButton host=(JToggleButton)field(app,"hostSegment");host.doClick();assertTrue(host.isSelected());
            assertNotNull(field(app,"settingsDialog"));assertNotNull(field(app,"installDialog"));
            assertNotNull(field(app,"guestInviteField"));assertNotNull(field(app,"launchButton"));
            // A real original settings dialog opens after the animation; close it on its modal loop.
            JDialog settings=(JDialog)field(app,"settingsDialog");
            Timer close=new Timer(150,e->settings.setVisible(false));close.setRepeats(false);close.start();
            ((JButton)field(app,"advancedToggle")).doClick();
            assertFalse(settings.isVisible());
        });
        System.out.printf("SIMULATED_DESKTOP natural_duration_seconds=%.3f edt_heartbeats=%d original_role_controls_and_settings=PASS%n",seconds,heartbeat.get());
    }
    @Test void originalWindowClosePathAlsoDisposesAnimation() throws Exception {
        SwingUtilities.invokeAndWait(()->{frame.dispatchEvent(new WindowEvent(frame,WindowEvent.WINDOW_CLOSING));
            assertFalse(frame.isDisplayable());assertTrue(animation.isFinished());assertFalse(animation.timerRunning());assertFalse(animation.keyHookInstalled());});
    }
}
