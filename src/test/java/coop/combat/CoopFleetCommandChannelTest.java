package coop.combat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoopFleetCommandChannelTest {
    @Test void requestAndResultRoundTripEscapedIdentityFields() {
        CoopFleetCommand.Request request = new CoopFleetCommand.Request(
                "session|one", "battle\ntwo", "guest\\name", 9, 3,
                CoopFleetCommand.Action.ENGAGE_TARGET, "ally|ship", "enemy\rship");
        assertEquals(request, CoopFleetCommand.Request.decodeBody(request.encodeBody()));
        CoopFleetCommand.Result result = new CoopFleetCommand.Result("session|one", "battle\ntwo",
                "guest\\name", 9, 4, CoopFleetCommand.Code.APPLIED, "revision|4\naccepted");
        assertEquals(result, CoopFleetCommand.Result.decodeBody(result.encodeBody()));
    }

    @Test void rejectsInvalidGlobalTargetAndBounds() {
        assertThrows(IllegalArgumentException.class, () -> new CoopFleetCommand.Request("s", "b", "p", 1, 0,
                CoopFleetCommand.Action.FULL_ASSAULT, "ship", ""));
        assertThrows(IllegalArgumentException.class, () -> new CoopFleetCommand.Request("s", "b", "p", 0, 0,
                CoopFleetCommand.Action.FULL_RETREAT, "", ""));
        assertThrows(IllegalArgumentException.class, () -> CoopFleetCommand.Request.decodeBody("x".repeat(9000)));
    }

    @Test void channelAppliesRevisionCompareAndSetAndCachesExactlyOnceResult() {
        CoopFleetCommandChannel channel = new CoopFleetCommandChannel();
        channel.reset("s", "b");
        CoopFleetCommand.Request first = request(1, 0);
        assertNull(channel.admit(first, "guest", "s", "b"));
        assertEquals(1, channel.pendingCount());
        CoopFleetCommand.Request duplicate = request(1, 0);
        assertNotNull(channel.admit(duplicate, "guest", "s", "b"));
        CoopFleetCommand.Request polled = channel.poll();
        assertEquals(first, polled);
        CoopFleetCommand.Result result = channel.complete(polled, CoopFleetCommand.Code.APPLIED, "ok");
        assertEquals(1, result.revision());
        assertEquals(result, channel.cached("guest", 1));
        assertEquals(result, channel.admit(first, "guest", "s", "b"));

        CoopFleetCommand.Request stale = request(2, 0);
        CoopFleetCommand.Result rejected = channel.admit(stale, "guest", "s", "b");
        assertEquals(CoopFleetCommand.Code.STALE_REVISION, rejected.code());
        assertEquals(1, rejected.revision());
        assertEquals(0, channel.pendingCount());
    }

    @Test void rejectsPeerIdentityBattleAndOutOfOrderSequence() {
        CoopFleetCommandChannel channel = new CoopFleetCommandChannel();
        channel.reset("s", "b");
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, channel.admit(request(1, 0), "other", "s", "b").code());
        assertEquals(CoopFleetCommand.Code.WRONG_BATTLE, channel.admit(request(1, 0), "guest", "s", "elsewhere").code());
        assertNull(channel.admit(request(2, 0), "guest", "s", "b"));
        channel.complete(channel.poll(), CoopFleetCommand.Code.ENGINE_REJECTED, "engine rejected");
        assertEquals(CoopFleetCommand.Code.OUT_OF_ORDER, channel.admit(request(1, 0), "guest", "s", "b").code());
    }

    private static CoopFleetCommand.Request request(long sequence, long revision) {
        return new CoopFleetCommand.Request("s", "b", "guest", sequence, revision,
                CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
    }
    @Test
    void queuedCommandIsRevalidatedWhenAnEarlierCommandAdvancesTheRevision() {
        CoopFleetCommandChannel channel = new CoopFleetCommandChannel();
        channel.reset("s", "b");
        CoopFleetCommand.Request first = new CoopFleetCommand.Request("s", "b", "guest", 1, 0,
                CoopFleetCommand.Action.FULL_ASSAULT, "", "");
        CoopFleetCommand.Request second = new CoopFleetCommand.Request("s", "b", "guest", 2, 0,
                CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        assertNull(channel.admit(first, "guest", "s", "b"));
        assertNull(channel.admit(second, "guest", "s", "b"));
        CoopFleetCommand.Request dequeuedFirst = channel.poll();
        assertTrue(channel.isCurrentRevision(dequeuedFirst));
        channel.complete(dequeuedFirst, CoopFleetCommand.Code.APPLIED, "ok");
        CoopFleetCommand.Request dequeuedSecond = channel.poll();
        assertFalse(channel.isCurrentRevision(dequeuedSecond), "queued CAS must be checked again at apply time");
        CoopFleetCommand.Result stale = channel.complete(dequeuedSecond,
                CoopFleetCommand.Code.STALE_REVISION, "revision advanced");
        assertEquals(CoopFleetCommand.Code.STALE_REVISION, stale.code());
        assertEquals(1L, channel.revision(), "rejected stale command cannot advance revision");
    }

}
