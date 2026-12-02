package coop.net;

import coop.combat.CoopCombatVideoFrame;
import coop.combat.CoopFleetCommand;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class CoopD11HMessagesTest {
    @Test void fleetCommandMessagesRoundTripAndAreNotGenericReliableOneShots() {
        var req = new CoopFleetCommand.Request("s", "b", "guest", 4, 2,
                CoopFleetCommand.Action.FULL_ASSAULT, "", "");
        var reqMessage = CoopMessages.decode(CoopMessages.encode(
                CoopMessages.fleetCommandRequest("s", 10, 100, req)).replace("\"senderId\":null", "\"senderId\":\"guest\""));
        assertEquals(req, CoopMessages.parseFleetCommandRequest(reqMessage));
        assertFalse(CoopMessages.isReliableOneShot(reqMessage.type()));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.FLEET_COMMAND_REQUEST));

        var result = new CoopFleetCommand.Result("s", "b", "guest", 4, 3,
                CoopFleetCommand.Code.APPLIED, "revision accepted");
        var resultMessage = CoopMessages.decode(CoopMessages.encode(
                CoopMessages.fleetCommandResult("s", 11, 101, result)));
        assertEquals(result, CoopMessages.parseFleetCommandResult(resultMessage));
        assertFalse(CoopMessages.isReliableOneShot(resultMessage.type()));
    }

    @Test void videoOptInAndLatestWinsFrameRouteAreExplicit() throws Exception {
        var control = CoopMessages.decode(CoopMessages.encode(CoopMessages.combatVideoControl("s", 1, 5, true)));
        assertTrue(CoopMessages.parseCombatVideoControl(control));
        assertFalse(CoopMessages.isReliableOneShot(control.type()));
        assertTrue(CoopNetPump.isCombatInboundType(CoopMessages.Type.COMBAT_VIDEO_FRAME));

        BufferedImage image = new BufferedImage(16, 9, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", out);
        var frame = new CoopCombatVideoFrame("s", "battle", "host", 1, 100, 16, 9,
                Base64.getEncoder().encodeToString(out.toByteArray()));
        var message = CoopMessages.decode(CoopMessages.encode(CoopMessages.combatVideoFrame("s", 2, 101, frame)));
        assertEquals(frame, CoopMessages.parseCombatVideoFrame(message));
        assertEquals("COMBAT_VIDEO_FRAME", CoopNetService.coalesceKey(message));
    }
}
