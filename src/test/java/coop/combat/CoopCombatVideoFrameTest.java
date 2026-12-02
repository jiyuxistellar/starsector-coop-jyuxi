package coop.combat;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatVideoFrameTest {
    @Test void videoFrameCodecAndImageDimensionsRoundTrip() throws Exception {
        BufferedImage source = new BufferedImage(32, 18, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, 0x12abef);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(source, "jpeg", out));
        CoopCombatVideoFrame frame = new CoopCombatVideoFrame("s|1", "b\n2", "host", 3, 900,
                32, 18, Base64.getEncoder().encodeToString(out.toByteArray()));
        CoopCombatVideoFrame decoded = CoopCombatVideoFrame.decodeBody(frame.encodeBody());
        assertEquals(frame, decoded);
        assertEquals(32, decoded.decodeImage().getWidth());
        assertEquals(18, decoded.decodeImage().getHeight());
    }

    @Test void rejectsOversizedOrMismatchedVideoMetadata() {
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatVideoFrame("s", "b", "p", 1, 0,
                961, 540, Base64.getEncoder().encodeToString(new byte[]{1, 2, 3})));
        assertThrows(IllegalArgumentException.class, () -> new CoopCombatVideoFrame("s", "b", "p", 1, 0,
                1, 1, "!"));
        assertThrows(IllegalArgumentException.class, () -> CoopCombatVideoFrame.decodeBody("x".repeat(140_000)));
    }
}
