package coop.career;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CareerCardCommandsTest {
    @Test void oneOwnerHandlesAChoiceAndAnUnmatchedMissionUsesTheNativeHandler() {
        var calls = new ArrayList<String>();
        var routes = new CareerCardCommands(List.of(
                new CareerCardCommands.Route("order.", (owner, card, choice) -> { calls.add(owner + "/" + choice); return null; }),
                new CareerCardCommands.Route("order.", (owner, card, choice) -> { throw new AssertionError("duplicate order"); })
        ), (owner, card, choice) -> card.id());
        var order = CareerBoard.Card.of("order.a", 6, "生产", "", "", "", "开放", "v", List.of());
        var story = CareerBoard.Card.of("mission.b", 1, "朝圣", "", "", "", "进行中", "v", List.of());
        assertNull(routes.run("guest", order, "PAY/50"));
        assertEquals(List.of("guest/PAY/50"), calls);
        assertEquals("mission.b", routes.run("host", story, "TAKE"));
    }
}
