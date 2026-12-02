package coop.launcher;

import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import javax.swing.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Headless Swing lifecycle/rendering tests, not Windows or live multiplayer acceptance. */
class CoopStartupAnimationTest {
    private final List<CoopStartupAnimation> animations = new ArrayList<>();
    private static final BufferedImage PIXEL = pixel();
    private static BufferedImage pixel(){var image=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);image.setRGB(0,0,0xffffffff);return image;}
    private record Fixture(JRootPane root, CoopStartupAnimation.Avatar avatar, Component previous,
                           CoopStartupAnimation animation, JButton action) {}
    private static void edt(Runnable task) throws Exception { SwingUtilities.invokeAndWait(task); }
    private Fixture fixture(boolean skip, CoopStartupAnimation.ArtworkLoader loader, java.util.function.LongSupplier clock) throws Exception {
        AtomicReference<Fixture> result = new AtomicReference<>();
        edt(() -> {
            JRootPane root = new JRootPane();
            root.setSize(1000, 650);
            JPanel content = new JPanel(null);
            var avatar = CoopStartupAnimation.avatar();
            avatar.setBounds(30, 22, 38, 38);
            content.add(avatar);
            JButton action = new JButton("原有联机操作");
            content.add(action);
            root.setContentPane(content);
            root.doLayout();
            Component previous = root.getGlassPane();
            var animation = CoopStartupAnimation.install(root, avatar, skip, loader, clock);
            animation.setSize(1000, 650);
            animation.doLayout();
            animations.add(animation);
            result.set(new Fixture(root, avatar, previous, animation, action));
        });
        return result.get();
    }
    private Fixture fixture() throws Exception { return fixture(false, () -> PIXEL, System::nanoTime); }
    private static void until(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (System.nanoTime() < end) {
            AtomicBoolean done = new AtomicBoolean();
            edt(() -> done.set(condition.getAsBoolean()));
            if (done.get()) return;
            Thread.sleep(10); // Test driver only; never the EDT or production animation.
        }
        fail("Swing callback did not complete");
    }
    @AfterEach void cleanup() throws Exception { edt(() -> animations.forEach(CoopStartupAnimation::close)); }

    @Test void suppliedPortraitLoadsLocallyIntoTransparentRoundedSquare() throws Exception {
        var image = CoopStartupAnimation.loadTile(CoopStartupAnimation.RESOURCE);
        assertEquals(320, image.getWidth()); assertEquals(320, image.getHeight());
        assertEquals(0, image.getRGB(0, 0) >>> 24);
        assertEquals(255, image.getRGB(160, 160) >>> 24);
    }
    @Test void missingResourceIsAnExplicitRecoverableFailure() {
        assertThrows(IOException.class, () -> CoopStartupAnimation.loadTile("/does-not-exist.jpg"));
    }
    @Test void originalThemeFontCoversAllChineseAnimationCopy() throws Exception {
        edt(()->{CoopTheme.install();Font font=UIManager.getFont("Label.font");
            assertEquals(-1,font.canDisplayUpTo(CoopStartupAnimation.TITLE+String.join("",CoopStartupAnimation.MESSAGES)));});
    }
    @Test void eachOfSevenMessagesFinishesBeforeItsReplacement() {
        int[] times = {1301, 2201, 3201, 4201, 5201, 6201, 6951};
        for (int i=0;i<times.length;i++) assertEquals(CoopStartupAnimation.MESSAGES[i], CoopStartupAnimation.caption(times[i]).text());
    }
    @Test void typewriterStartsEarlyAndFinalMessageHoldsDuringHandoff() {
        assertEquals("", CoopStartupAnimation.caption(0).text());
        assertTrue(CoopStartupAnimation.caption(900).text().length()>0);
        assertTrue(CoopStartupAnimation.caption(900).text().length()<CoopStartupAnimation.MESSAGES[0].length());
        assertEquals("启动准备完成。", CoopStartupAnimation.caption(7999).text());
        assertFalse(CoopStartupAnimation.caption(7999).cursor());
    }
    @Test void installingOverlayDoesNotReplaceOriginalContentOrControls() throws Exception {
        var f=fixture();
        edt(()->{ assertSame(f.animation(), f.root().getGlassPane()); assertSame(f.root().getContentPane(),f.action().getParent()); assertTrue(f.action().isEnabled()); });
    }
    @Test void naturalEightSecondCompletionStopsTimerAndRestoresPreviousGlass() throws Exception {
        AtomicLong now=new AtomicLong(1_000_000_000L);
        var f=fixture(false,()->PIXEL,now::get);
        edt(()->{f.animation().begin();assertTrue(f.animation().timerRunning());assertTrue(f.animation().keyHookInstalled());
            now.addAndGet(7_999_000_000L);f.animation().tick();assertFalse(f.animation().isFinished());
            now.addAndGet(1_000_000L);f.animation().tick();assertTrue(f.animation().isFinished());
            assertFalse(f.animation().timerRunning());assertFalse(f.animation().keyHookInstalled());assertSame(f.previous(),f.root().getGlassPane());});
    }
    @Test void animationHasNoVisibleSkipControlAndEscapeReturnsOriginalUi() throws Exception {
        var f=fixture();AtomicInteger calls=new AtomicInteger();
        edt(()->{f.action().addActionListener(e->calls.incrementAndGet());f.animation().begin();
            assertEquals(0,f.animation().getComponentCount());
            f.animation().dispatchKey(new KeyEvent(f.action(),KeyEvent.KEY_PRESSED,0,0,KeyEvent.VK_ESCAPE,(char)27));assertTrue(f.animation().isFinished());
            assertSame(f.previous(),f.root().getGlassPane());assertEquals(0,calls.get());f.action().doClick();assertEquals(1,calls.get());});
    }
    @Test void escapeSkipsButOrdinaryKeysCannotReachUnderlyingForm() throws Exception {
        var f=fixture();
        edt(()->{f.animation().begin();assertTrue(f.animation().dispatchKey(new KeyEvent(f.action(),KeyEvent.KEY_PRESSED,0,0,KeyEvent.VK_ENTER,'\n')));
            assertFalse(f.animation().isFinished());assertTrue(f.animation().dispatchKey(new KeyEvent(f.action(),KeyEvent.KEY_PRESSED,0,0,KeyEvent.VK_ESCAPE,(char)27)));
            assertTrue(f.animation().isFinished());assertFalse(f.animation().keyHookInstalled());});
    }
    @Test void repairOrOtherOwnedDialogKeyboardEventsAreNotIntercepted() throws Exception {
        var f=fixture();
        edt(()->{JRootPane other=new JRootPane();JButton button=new JButton();other.getContentPane().add(button);
            assertFalse(f.animation().dispatchKey(new KeyEvent(button,KeyEvent.KEY_PRESSED,0,0,KeyEvent.VK_ENTER,'\n')));});
    }
    @Test void optOutKeepsOriginalGlassAndStillLoadsHeaderArtwork() throws Exception {
        var f=fixture(true,()->PIXEL,System::nanoTime);
        edt(()->{assertSame(f.previous(),f.root().getGlassPane());assertTrue(f.animation().isFinished());assertFalse(f.animation().timerRunning());});
        until(()->{BufferedImage im=new BufferedImage(38,38,BufferedImage.TYPE_INT_ARGB);var g=im.createGraphics();f.avatar().paint(g);g.dispose();return (im.getRGB(19,19)>>>24)>0;});
    }
    @Test void failedAsynchronousArtworkRestoresOriginalUi() throws Exception {
        var f=fixture(false,()->{throw new IOException("simulated resource failure");},System::nanoTime);
        until(f.animation()::isFinished);
        edt(()->{assertSame(f.previous(),f.root().getGlassPane());assertFalse(f.animation().timerRunning());assertFalse(f.avatar().isVisible());});
    }
    @Test void decodingRunsOutsideEdtAndDoesNotHoldQueuedUiWork() throws Exception {
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);AtomicBoolean wasEdt=new AtomicBoolean();
        var f=fixture(false,()->{wasEdt.set(SwingUtilities.isEventDispatchThread());entered.countDown();try{release.await(2,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}return PIXEL;},System::nanoTime);
        assertTrue(entered.await(2,TimeUnit.SECONDS));
        AtomicBoolean uiAlive=new AtomicBoolean();edt(()->uiAlive.set(true));assertTrue(uiAlive.get());assertFalse(wasEdt.get());release.countDown();
    }
    @Test void shutdownCancelsPendingArtworkAndCannotReviveOverlay() throws Exception {
        CountDownLatch entered=new CountDownLatch(1), cancelled=new CountDownLatch(1);
        var f=fixture(false,()->{entered.countDown();try{Thread.sleep(5000);}catch(InterruptedException ex){cancelled.countDown();}return PIXEL;},System::nanoTime);
        assertTrue(entered.await(2,TimeUnit.SECONDS));edt(()->{f.animation().begin();f.animation().close();f.animation().close();});
        assertTrue(cancelled.await(2,TimeUnit.SECONDS));edt(()->{assertSame(f.previous(),f.root().getGlassPane());assertFalse(f.animation().timerRunning());assertFalse(f.animation().keyHookInstalled());});
    }
    @Test void clockOrPlaybackFailureOpensOriginalUiRatherThanTrappingIt() throws Exception {
        var f=fixture(false,()->PIXEL,()->{throw new IllegalStateException("simulated clock failure");});
        edt(()->{f.animation().begin();assertTrue(f.animation().isFinished());assertSame(f.previous(),f.root().getGlassPane());assertFalse(f.animation().timerRunning());});
    }
    @Test void componentRemovalStopsTimerAndGlobalKeyHook() throws Exception {
        var f=fixture();edt(()->{f.animation().begin();f.animation().removeNotify();assertTrue(f.animation().isFinished());assertFalse(f.animation().timerRunning());assertFalse(f.animation().keyHookInstalled());});
    }
    @Test void targetUsesActualHeaderBoundsRatherThanFixedScreenCoordinates() throws Exception {
        var f=fixture();edt(()->{assertEquals(new Rectangle(30,22,38,38),f.animation().destination());f.avatar().setBounds(61,37,57,57);assertEquals(new Rectangle(61,37,57,57),f.animation().destination());});
    }
    @Test void finalRenderedTileLandsExactlyAtDestinationAndBackgroundBecomesTransparent() throws Exception {
        var tile=CoopStartupAnimation.loadTile(CoopStartupAnimation.RESOURCE);
        Rectangle target=new Rectangle(30,22,38,38);
        BufferedImage image=new BufferedImage(1000,650,BufferedImage.TYPE_INT_ARGB);var g=image.createGraphics();
        CoopStartupAnimation.render(g,1000,650,8000,target,tile,null);g.dispose();
        assertEquals(0,image.getRGB(500,300)>>>24);assertEquals(255,image.getRGB(49,41)>>>24);
        for(int y=0;y<650;y++)for(int x=0;x<1000;x++)if(!target.contains(x,y))assertEquals(0,image.getRGB(x,y)>>>24,"outside destination");
    }
}
