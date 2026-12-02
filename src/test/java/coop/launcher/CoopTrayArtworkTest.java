package coop.launcher;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopTrayArtworkTest {
 @Test void suppliedArtworkIsPackagedAndReadableAtTrayAndWindowResolution() throws Exception {
  var image=CoopTray.artwork();assertEquals(256,image.getWidth());assertEquals(256,image.getHeight());
  assertNotNull(CoopTray.class.getResource("/coop/launcher/coop-launcher.ico"));
 }
}
