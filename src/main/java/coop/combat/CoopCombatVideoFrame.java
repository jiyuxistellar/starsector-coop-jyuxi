package coop.combat;

import coop.campaign.CoopDelimited;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;

/** Bounded low-rate JPEG preview frame. Video is an optional spectator fallback, never combat authority. */
public record CoopCombatVideoFrame(String sessionId, String battleId, String playerId, long sequence,
                                   long capturedAtMillis, int width, int height, String jpegBase64) {
    public static final int VERSION = 1;
    public static final int MAX_WIDTH = 960;
    public static final int MAX_HEIGHT = 540;
    public static final int MAX_JPEG_BYTES = 90_000;
    public static final int MAX_BODY_CHARS = 130_000;

    public CoopCombatVideoFrame {
        if (blank(sessionId) || blank(battleId) || blank(playerId) || sessionId.length() > 160
                || battleId.length() > 160 || playerId.length() > 160 || sequence < 1 || capturedAtMillis < 0
                || width < 1 || width > MAX_WIDTH || height < 1 || height > MAX_HEIGHT
                || jpegBase64 == null || jpegBase64.isBlank() || jpegBase64.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("invalid combat video frame bounds");
        }
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(jpegBase64); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("invalid video base64", ex); }
        if (bytes.length == 0 || bytes.length > MAX_JPEG_BYTES) throw new IllegalArgumentException("JPEG payload out of bounds");
    }

    public byte[] jpegBytes() { return Base64.getDecoder().decode(jpegBase64); }

    public String encodeBody() {
        return String.join("|", Integer.toString(VERSION), CoopDelimited.field(sessionId),
                CoopDelimited.field(battleId), CoopDelimited.field(playerId), Long.toString(sequence),
                Long.toString(capturedAtMillis), Integer.toString(width), Integer.toString(height), jpegBase64);
    }

    public static CoopCombatVideoFrame decodeBody(String body) {
        if (body == null || body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("video body too large");
        List<String> f = CoopDelimited.split(body);
        if (f.size() != 9 || parseInt(f.get(0)) != VERSION) throw new IllegalArgumentException("unsupported video frame");
        return new CoopCombatVideoFrame(f.get(1), f.get(2), f.get(3), parseLong(f.get(4)),
                parseLong(f.get(5)), parseInt(f.get(6)), parseInt(f.get(7)), f.get(8));
    }

    public BufferedImage decodeImage() throws IOException {
        byte[] jpeg = jpegBytes();
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(jpeg))) {
            if (stream == null) throw new IOException("video image stream unavailable");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("unsupported video image format");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int actualWidth = reader.getWidth(0);
                int actualHeight = reader.getHeight(0);
                // Check dimensions before decode, so a tiny malicious JPEG cannot trigger a huge allocation.
                if (actualWidth != width || actualHeight != height || actualWidth < 1 || actualHeight < 1
                        || actualWidth > MAX_WIDTH || actualHeight > MAX_HEIGHT) {
                    throw new IOException("video image dimensions do not match envelope");
                }
                BufferedImage image = reader.read(0);
                if (image == null) throw new IOException("video image decoder returned no image");
                return image;
            } finally { reader.dispose(); }
        }
    }

    private static boolean blank(String value) { return value == null || value.isBlank() || value.indexOf('\0') >= 0; }
    private static long parseLong(String value) {
        try { long v = Long.parseLong(value); if (v < 0) throw new IllegalArgumentException("negative video value"); return v; }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("invalid video number", ex); }
    }
    private static int parseInt(String value) {
        try { return Integer.parseInt(value); } catch (NumberFormatException ex) { throw new IllegalArgumentException("invalid video integer", ex); }
    }
}
