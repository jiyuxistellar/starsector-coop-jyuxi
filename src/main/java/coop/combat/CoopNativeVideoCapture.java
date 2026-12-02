package coop.combat;

import coop.util.CoopLog;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/** Optional native-frame capture. It fails closed if the current GL framebuffer cannot be read. */
public final class CoopNativeVideoCapture implements AutoCloseable {
    private static final long MIN_INTERVAL_MS = 350L; // <= 3 fps, intentionally far below combat-state rate
    private static final int MAX_SOURCE_PIXELS = 2_500_000;
    private static final ExecutorService ENCODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Starsector-Coop-VideoEncoder"); t.setDaemon(true); return t;
    });

    private final AtomicBoolean encoding = new AtomicBoolean();
    private volatile CoopCombatVideoFrame ready;
    private volatile String failure = "";
    private volatile boolean closed;
    private long nextCaptureAt;
    private long sequence;
    private volatile long generation;

    /** Captures the current viewport. Returns true only when a capture was queued for encoding. */
    public boolean capture(String sessionId, String battleId, String playerId, long nowMillis) {
        if (closed || nowMillis < nextCaptureAt || !encoding.compareAndSet(false, true)) return false;
        nextCaptureAt = nowMillis + MIN_INTERVAL_MS;
        try {
            IntBuffer viewport = BufferUtils.createIntBuffer(4);
            GL11.glGetInteger(GL11.GL_VIEWPORT, viewport);
            int x = viewport.get(0), y = viewport.get(1), width = viewport.get(2), height = viewport.get(3);
            if (width < 16 || height < 16 || (long) width * height > MAX_SOURCE_PIXELS) {
                throw new IllegalStateException("unsupported GL viewport " + width + 'x' + height);
            }
            IntBuffer packAlignment = BufferUtils.createIntBuffer(1);
            GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT, packAlignment);
            int oldPackAlignment = packAlignment.get(0);
            ByteBuffer source = BufferUtils.createByteBuffer(width * height * 3);
            try {
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glReadPixels(x, y, width, height, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, source);
            } finally {
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, oldPackAlignment);
            }
            byte[] rgb = new byte[source.remaining()];
            source.get(rgb);
            long seq = ++sequence;
            long captureGeneration = generation;
            ENCODER.execute(() -> {
                try {
                    CoopCombatVideoFrame frame = encode(sessionId, battleId, playerId, seq, nowMillis, width, height, rgb);
                    if (!closed && generation == captureGeneration && frame != null
                            && (ready == null || frame.sequence() > ready.sequence())) ready = frame;
                } catch (Exception | LinkageError ex) {
                    failure = ex.getClass().getSimpleName() + ": " + String.valueOf(ex.getMessage());
                } finally { encoding.set(false); }
            });
            return true;
        } catch (RuntimeException | LinkageError ex) {
            encoding.set(false);
            failure = ex.getClass().getSimpleName() + ": " + String.valueOf(ex.getMessage());
            return false;
        }
    }

    /** Latest encoded frame only; slow TCP queues must never make the observer watch stale combat. */
    public CoopCombatVideoFrame pollEncoded() {
        CoopCombatVideoFrame frame = ready; ready = null; return frame;
    }
    public String failure() { return failure; }
    public boolean isEncoding() { return encoding.get(); }

    /** Re-arms the capture object for a new session after previous-session state was discarded. */
    public void reset() {
        generation++;
        closed = false;
        ready = null;
        failure = "";
        nextCaptureAt = 0L;
        sequence = 0L;
    }

    private static CoopCombatVideoFrame encode(String sessionId, String battleId, String playerId,
                                                long sequence, long now, int width, int height, byte[] rgb) throws Exception {
        double scale = Math.min(1d, Math.min((double) CoopCombatVideoFrame.MAX_WIDTH / width,
                (double) CoopCombatVideoFrame.MAX_HEIGHT / height));
        int outW = Math.max(1, (int) Math.round(width * scale));
        int outH = Math.max(1, (int) Math.round(height * scale));
        BufferedImage image = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
        BufferedImage raw = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int index = 0;
        for (int y = height - 1; y >= 0; y--) {
            for (int x = 0; x < width; x++) {
                int r = rgb[index++] & 255, g = rgb[index++] & 255, b = rgb[index++] & 255;
                raw.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        if (outW != width || outH != height) {
            var g = image.createGraphics();
            try { g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR); g.drawImage(raw, 0, 0, outW, outH, null); }
            finally { g.dispose(); }
        } else image = raw;
        byte[] jpeg = encodeJpeg(image, 0.42f);
        if (jpeg.length > CoopCombatVideoFrame.MAX_JPEG_BYTES) jpeg = encodeJpeg(image, 0.25f);
        if (jpeg.length == 0 || jpeg.length > CoopCombatVideoFrame.MAX_JPEG_BYTES) return null;
        return new CoopCombatVideoFrame(sessionId, battleId, playerId, sequence, Math.max(0, now), outW, outH,
                Base64.getEncoder().encodeToString(jpeg));
    }

    private static byte[] encodeJpeg(BufferedImage image, float quality) throws Exception {
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IllegalStateException("JPEG writer unavailable");
        ImageWriter writer = writers.next();
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); ImageOutputStream stream = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(stream);
            ImageWriteParam params = writer.getDefaultWriteParam();
            if (params.canWriteCompressed()) { params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); params.setCompressionQuality(quality); }
            writer.write(null, new IIOImage(image, null, null), params);
            stream.flush();
            return bytes.toByteArray();
        } finally { writer.dispose(); }
    }

    @Override public void close() { closed = true; generation++; ready = null; }
}
