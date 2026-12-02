package coop.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.listeners.CampaignUIRenderingListener;
import com.fs.starfarer.api.combat.ViewportAPI;
import coop.combat.CoopCombatVideoFrame;
import coop.config.CoopOptionsRegistry;
import coop.config.CoopOptionsStore;
import coop.util.CoopLog;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;

/** Local-only optional thumbnail for watching the other client's native battle render. */
public final class CoopVideoSpectatorView implements CampaignUIRenderingListener {
    private static final long MAX_FRAME_AGE_MS = 1800L;
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Starsector-Coop-VideoDecoder"); t.setDaemon(true); return t;
    });
    private static volatile CoopVideoSpectatorView active;
    private static final ConcurrentLinkedQueue<Integer> DEFERRED_TEXTURE_DELETES = new ConcurrentLinkedQueue<>();
    private volatile BufferedImage image;
    private final AtomicReference<PendingFrame> pendingFrame = new AtomicReference<>();
    private final AtomicBoolean decodeScheduled = new AtomicBoolean();
    private volatile String battleId = "";
    private volatile long sequence;
    private volatile long receivedAt;
    private volatile boolean visible;
    private long uploadedSequence;
    private volatile int textureId;
    private long optionRefreshAtMillis;
    private boolean optionEnabled;

    private record PendingFrame(CoopCombatVideoFrame frame, long receivedAtMillis) { }

    private CoopVideoSpectatorView() { }

    public static void install(SectorAPI sector) {
        if (sector == null) return;
        try {
            CoopVideoSpectatorView old = active;
            if (old != null) {
                int oldTexture = old.takeTextureForDeferredDelete();
                if (oldTexture != 0) DEFERRED_TEXTURE_DELETES.offer(oldTexture);
            }
            sector.getListenerManager().removeListenerOfClass(CoopVideoSpectatorView.class);
            CoopVideoSpectatorView view = new CoopVideoSpectatorView();
            active = view;
            sector.getListenerManager().addListener(view, true);
        } catch (Throwable ex) {
            CoopLog.warn(CoopVideoSpectatorView.class, "Optional video view could not be installed", ex);
        }
    }

    public static void showBattle(String id) {
        CoopVideoSpectatorView view = active;
        if (view == null) return;
        String value = id == null ? "" : id;
        if (!value.equals(view.battleId)) view.clearFrame();
        view.battleId = value;
        view.visible = !value.isBlank();
    }

    public static void offer(CoopCombatVideoFrame frame, long receiveAtMillis) {
        CoopVideoSpectatorView view = active;
        if (view == null || frame == null || !view.visible || !view.battleId.equals(frame.battleId())
                || frame.sequence() <= view.sequence) return;
        view.sequence = frame.sequence();
        view.pendingFrame.set(new PendingFrame(frame, receiveAtMillis)); // latest wins while decode is busy
        if (view.decodeScheduled.compareAndSet(false, true)) DECODER.execute(view::drainDecodeQueue);
    }

    public static void clear() {
        CoopVideoSpectatorView view = active;
        if (view != null) { view.visible = false; view.battleId = ""; view.clearFrame(); }
    }

    private void drainDecodeQueue() {
        try {
            while (true) {
                PendingFrame pending = pendingFrame.getAndSet(null);
                if (pending == null) break;
                CoopCombatVideoFrame frame = pending.frame();
                try {
                    BufferedImage decoded = frame.decodeImage();
                    if (active == this && visible && battleId.equals(frame.battleId())
                            && frame.sequence() == sequence) {
                        image = decoded;
                        receivedAt = pending.receivedAtMillis();
                    }
                } catch (Exception | LinkageError ex) {
                    CoopLog.debug(CoopVideoSpectatorView.class, "Discarding invalid optional video frame: " + ex.getMessage());
                }
            }
        } finally {
            decodeScheduled.set(false);
            if (pendingFrame.get() != null && decodeScheduled.compareAndSet(false, true)) {
                DECODER.execute(this::drainDecodeQueue);
            }
        }
    }

    private void clearFrame() { image = null; pendingFrame.set(null); sequence = 0L; receivedAt = 0L; uploadedSequence = -1L; }

    @Override public void renderInUICoordsBelowUI(ViewportAPI viewport) { }
    @Override public void renderInUICoordsAboveUIAndTooltips(ViewportAPI viewport) { }

    @Override public void renderInUICoordsAboveUIBelowTooltips(ViewportAPI viewport) {
        try {
            flushDeferredTextureDeletes();
            if (!visible || !videoOptionEnabled()) return;
            if (System.currentTimeMillis() - receivedAt > MAX_FRAME_AGE_MS) return;
            var sector = Global.getSector();
            if (sector == null || sector.getCampaignUI() == null || sector.getCampaignUI().isHideUI()) return;
            BufferedImage current = image;
            if (current == null) return;
            uploadIfNeeded(current);
            if (textureId == 0) return;
            drawThumbnail(Global.getSettings().getScreenWidth(), Global.getSettings().getScreenHeight());
        } catch (Throwable ex) {
            CoopLog.warn(CoopVideoSpectatorView.class, "Optional video thumbnail draw failed", ex);
            disposeTexture();
        }
    }

    private boolean videoOptionEnabled() {
        long now = System.currentTimeMillis();
        if (now >= optionRefreshAtMillis) {
            try { optionEnabled = CoopOptionsStore.system().bool(CoopOptionsRegistry.VIDEO_FALLBACK_ENABLED); }
            catch (RuntimeException | LinkageError ex) { optionEnabled = false; }
            optionRefreshAtMillis = now + 150L;
        }
        return optionEnabled;
    }

    private void uploadIfNeeded(BufferedImage current) {
        GL11.glPushAttrib(GL11.GL_TEXTURE_BIT | GL11.GL_PIXEL_MODE_BIT);
        try {
            if (textureId == 0) {
                textureId = GL11.glGenTextures();
                if (textureId == 0) return;
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
                uploadedSequence = -1L;
            }
            if (uploadedSequence == sequence) return;
            ByteBuffer pixels = BufferUtils.createByteBuffer(current.getWidth() * current.getHeight() * 3);
            for (int y = current.getHeight() - 1; y >= 0; y--) {
                for (int x = 0; x < current.getWidth(); x++) {
                    int rgb = current.getRGB(x, y);
                    pixels.put((byte) (rgb >>> 16)).put((byte) (rgb >>> 8)).put((byte) rgb);
                }
            }
            pixels.flip();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB, current.getWidth(), current.getHeight(),
                    0, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, pixels);
            uploadedSequence = sequence;
        } finally { GL11.glPopAttrib(); }
    }

    private void drawThumbnail(float screenWidth, float screenHeight) {
        BufferedImage current = image;
        if (current == null || current.getWidth() <= 0 || current.getHeight() <= 0) return;
        float width = Math.min(480f, screenWidth * 0.34f);
        float height = width * (float) current.getHeight() / (float) current.getWidth();
        float maxHeight = Math.max(90f, screenHeight * 0.34f);
        if (height > maxHeight) { float scale = maxHeight / height; height = maxHeight; width *= scale; }
        float x = screenWidth - width - 18f;
        float y = screenHeight - height - 76f;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION); GL11.glPushMatrix(); GL11.glLoadIdentity();
        GL11.glOrtho(0, screenWidth, 0, screenHeight, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW); GL11.glPushMatrix(); GL11.glLoadIdentity();
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST); GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glEnable(GL11.GL_TEXTURE_2D); GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glColor4f(0f, 0f, 0f, 0.85f);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex2f(x - 3, y - 3); GL11.glVertex2f(x + width + 3, y - 3);
            GL11.glVertex2f(x + width + 3, y + height + 3); GL11.glVertex2f(x - 3, y + height + 3);
            GL11.glEnd();
            GL11.glEnable(GL11.GL_TEXTURE_2D); GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
            GL11.glColor4f(1f, 1f, 1f, 1f);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0, 0); GL11.glVertex2f(x, y);
            GL11.glTexCoord2f(1, 0); GL11.glVertex2f(x + width, y);
            GL11.glTexCoord2f(1, 1); GL11.glVertex2f(x + width, y + height);
            GL11.glTexCoord2f(0, 1); GL11.glVertex2f(x, y + height);
            GL11.glEnd();
        } finally {
            GL11.glMatrixMode(GL11.GL_MODELVIEW); GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION); GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW); GL11.glPopAttrib();
        }
    }

    private synchronized int takeTextureForDeferredDelete() {
        int result = textureId;
        textureId = 0;
        return result;
    }

    private void flushDeferredTextureDeletes() {
        Integer id;
        while ((id = DEFERRED_TEXTURE_DELETES.poll()) != null) {
            try { GL11.glDeleteTextures(id); } catch (Throwable ignored) { /* context may be shutting down */ }
        }
    }

    private void disposeTexture() {
        int id = takeTextureForDeferredDelete();
        if (id != 0) {
            try { GL11.glDeleteTextures(id); } catch (Throwable ignored) { }
        }
    }
}
