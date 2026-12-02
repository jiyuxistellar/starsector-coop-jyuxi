package coop.career;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CareerBoardPagesTest {
    private final CareerBoardPages.Publisher host = new CareerBoardPages.Publisher();

    private static List<CareerBoard.Card> cards(String owner, int count) {
        return IntStream.range(0, count).mapToObj(n -> CareerBoard.Card.of("id-" + n, 2, "学院", "", owner, "", "已接取", "v", List.of())).toList();
    }
    private static Map<String, Object> request(int cursor, String version) { return Map.of("cursor", cursor, "view", version); }

    @Test void laterPagesUseTheOwnersFrozenViewAndAnUnknownVersionRestartsAtPageZero() {
        var a = cards("A", 11);
        var b = cards("B", 11);
        var firstA = host.reply("A", request(0, ""), () -> a);
        var firstB = host.reply("B", request(0, ""), () -> b);
        assertNotEquals(firstA.get("view"), firstB.get("view"));
        var tail = host.reply("A", request(10, (String)firstA.get("view")), () -> fail("next page rescanned the mission board"));
        assertEquals(List.of(a.get(10).wire()), tail.get("rows"));
        var restarted = host.reply("B", request(10, (String)firstA.get("view")), () -> b);
        assertEquals(firstB, restarted);
        assertNull(host.reply("B", request(0, (String)firstB.get("view")), () -> b));
    }

    @Test void malformedFirstPageLeavesThePreviousPartialViewAvailableToFinish() {
        var guest = new CareerBoardPages.Receiver();
        var rows = cards("A", 11);
        var first = host.reply("A", guest.nextRequest(), () -> rows);
        assertEquals(CareerBoardPages.Status.MORE, guest.accept(first).status());
        var tailRequest = guest.nextRequest();
        var broken = Map.<String,Object>of("cursor", 0, "view", "other", "total", 1, "rows", List.of("damaged"));
        assertThrows(IllegalArgumentException.class, () -> guest.accept(broken));
        assertEquals(tailRequest, guest.nextRequest());
        assertEquals(rows, guest.accept(host.reply("A", tailRequest, () -> rows)).cards());
        guest.invalidate();
        assertEquals(request(0, ""), guest.nextRequest());
    }

    @Test void emptyBoardIsACompleteSnapshot() {
        var guest = new CareerBoardPages.Receiver();
        var page = host.reply("A", guest.nextRequest(), List::of);
        var result = guest.accept(page);
        assertEquals(CareerBoardPages.Status.COMPLETE, result.status());
        assertTrue(result.cards().isEmpty());
        assertTrue(guest.hasCompleteVersion());
        assertNull(host.reply("A", guest.nextRequest(), List::of));
    }
}
