package coop.combat;

import coop.net.CoopMessages;
import coop.net.CoopConnectionRole;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;
import java.util.List;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.field;
import static coop.combat.CoopFleetCommandBridgeRoutingTest.invoke;
import static coop.combat.CoopFleetCommandScopeBridgeTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopFleetCommandExecutionTest {
    @Test void pausedRequestIsAcknowledgedButNeitherExecutedNorCharged() {
        Fixture f = new Fixture(); f.world.paused = true;
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(1, f.channel().pendingCount()); assertTrue(f.world.calls.isEmpty());
        assertEquals(100, f.world.normalPoints.getModifiedInt()); assertEquals(0, f.channel().revision());
        var receipt = CoopMessages.parseFleetCommandResult(f.service.queued.get(0));
        assertEquals(CoopFleetCommand.Code.QUEUED, receipt.code());
        assertEquals(1, receipt.totalCount()); assertFalse(receipt.terminal());
    }
    @Test void repeatedPausedRequestsKeepOneQueueEntryAndResumeExactlyOnce() {
        Fixture f = new Fixture(); f.world.paused = true;
        var req = f.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(GUEST, req); f.apply(); f.receive(GUEST, req); f.apply();
        assertEquals(1, f.channel().pendingCount()); assertEquals(2, f.service.queued.size());
        f.world.paused = false; f.apply(); f.receive(GUEST, req); f.apply();
        assertEquals(1, f.world.mutations.get()); assertEquals(99, f.world.normalPoints.getModifiedInt());
        assertEquals(1, f.channel().revision()); assertEquals(2, f.service.directed.size());
    }
    @Test void disconnectedQueuedPeerDoesNotSpendPointsAfterResume() {
        Fixture f = new Fixture(); f.world.paused = true; f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        f.session.peerRegistry().markDisconnected(GUEST);
        f.world.paused = false; f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.channel().cached(GUEST, 1).code());
        assertEquals(100, f.world.normalPoints.getModifiedInt()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void exhaustedSharedPoolReturnsExplicitFailureAndNoEngineWrite() {
        Fixture f = new Fixture(); f.world.normalPoints.modifyFlat("third_party_cost", -100);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        var result = f.service.lastResult();
        assertEquals(CoopFleetCommand.Code.NO_COMMAND_POINTS, result.code());
        assertEquals(0, result.appliedCount()); assertEquals(1, result.failedCount());
        assertEquals(0, result.revision()); assertTrue(f.world.calls.isEmpty());
    }
    @Test void sharedPoolShortageProducesCountsAndPerMemberFailure() {
        Fixture f = new Fixture(); f.world.add(GUEST, "second", false);
        f.world.normalPoints.modifyFlat("limit", -99);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        var result = f.service.lastResult();
        assertEquals(CoopFleetCommand.Code.PARTIAL_APPLIED, result.code());
        assertEquals(2, result.totalCount()); assertEquals(1, result.appliedCount()); assertEquals(1, result.failedCount());
        assertEquals(1, result.revision()); assertEquals(1, f.world.mutations.get());
        assertEquals(CoopFleetCommand.MemberCode.NO_COMMAND_POINTS, result.members().get(1).code());
    }
    @Test void eachDeploymentUsesItsOwnNativePool() {
        Fixture f = new Fixture(); f.world.add(GUEST, "ally-own", true);
        f.world.normalPoints.modifyFlat("limit", -100);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(CoopFleetCommand.Code.PARTIAL_APPLIED, f.code());
        assertEquals(99, f.world.allyPoints.getModifiedInt()); assertEquals(0, f.world.normalPoints.getModifiedInt());
        assertEquals(List.of("ally:orderSearchAndDestroy:ally-own"), f.world.calls);
    }
    @Test void thirdPartyModifiersAndNativeSpendingArePreserved() {
        Fixture f = new Fixture(); f.world.normalPoints.modifyFlat("direct_orders_given", -4);
        f.world.normalPoints.modifyMult("mod", .5f);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(-4f, f.world.normalPoints.getFlatStatMod("direct_orders_given").value);
        assertEquals(.5f, f.world.normalPoints.getMultStatMod("mod").value);
        assertEquals(-1f, f.world.normalPoints.getFlatStatMod("coop_fleet_commands_spent").value);
    }
    @Test void engineExceptionAfterFirstShipIsReportedWithoutReplayingCompletedWrites() {
        Fixture f = new Fixture(); f.world.add(GUEST, "second", false); f.world.failingMember = "second";
        var req = f.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(GUEST, req); f.apply();
        var result = f.service.lastResult();
        assertEquals(CoopFleetCommand.Code.PARTIAL_APPLIED, result.code());
        assertEquals(1, result.appliedCount()); assertEquals(1, result.failedCount());
        assertEquals(CoopFleetCommand.MemberCode.UNCERTAIN, result.members().get(1).code());
        assertEquals(1, result.revision()); assertEquals(98, f.world.normalPoints.getModifiedInt());
        f.receive(GUEST, req); f.apply();
        assertEquals(result, f.service.lastResult()); assertEquals(2, f.world.mutations.get());
        assertEquals(98, f.world.normalPoints.getModifiedInt());
    }
    @Test void uncertainFirstShipStillAdvancesRevisionAndBlocksOldRevision() {
        Fixture f = new Fixture(); f.world.failingMember = "own";
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(CoopFleetCommand.Code.ENGINE_UNCERTAIN, f.code());
        assertEquals(1, f.service.lastResult().revision());
        var first = f.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(GUEST, new CoopFleetCommand.Request(first.sessionId(), first.battleId(), GUEST, 2, 0, first.action(), "", ""));
        assertEquals(CoopFleetCommand.Code.STALE_REVISION, f.code());
        assertEquals(1, f.world.mutations.get());
    }
    @Test void oneFailingMemberDoesNotHideRemainingMemberResults() {
        Fixture f = new Fixture(); f.world.add(GUEST, "second", false); f.world.failingMember = "own";
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        assertEquals(CoopFleetCommand.Code.PARTIAL_APPLIED, f.code());
        assertEquals(1, f.service.lastResult().appliedCount()); assertEquals(2, f.world.mutations.get());
    }
    @Test void failureDetailsArePrioritizedAndTotalsCoverEntireBatch() {
        Fixture f = new Fixture();
        for (int i = 0; i < 10; i++) f.world.add(GUEST, "z" + i, false);
        f.world.failingMember = "z9"; f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        var result = f.service.lastResult();
        assertEquals(11, result.totalCount()); assertEquals(10, result.appliedCount());
        assertEquals(CoopFleetCommand.MAX_MEMBER_DETAILS, result.members().size());
        assertTrue(result.members().stream().anyMatch(m -> m.code() == CoopFleetCommand.MemberCode.UNCERTAIN));
    }
    @Test void overlargeBatchFailsBeforeQueueOrCharge() {
        Fixture f = new Fixture();
        for (int i = 0; i < 64; i++) f.world.add(GUEST, "z" + i, false);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY);
        assertEquals(CoopFleetCommand.Code.BUSY, f.code()); assertEquals(0, f.channel().pendingCount());
        assertEquals(100, f.world.normalPoints.getModifiedInt());
    }
    @Test void commandPointsAreNotRefundedByBattleBridgeCleanup() {
        Fixture f = new Fixture(); f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        invoke(f.bridge, "resetOptionalCombatFeatures", new Class<?>[]{});
        assertEquals(99, f.world.normalPoints.getModifiedInt());
    }
    @Test void poolRegenerationCanFundNextCommandAtNewRevision() {
        Fixture f = new Fixture(); f.world.normalPoints.modifyFlat("limit", -99);
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        f.world.normalPoints.modifyFlat("native_regeneration", 1);
        var req = f.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(GUEST, new CoopFleetCommand.Request(req.sessionId(), req.battleId(), GUEST, 2, 1, req.action(), "", ""));
        f.apply(); assertEquals(CoopFleetCommand.Code.APPLIED, f.code());
        assertEquals(0, f.world.normalPoints.getModifiedInt()); assertEquals(2, f.channel().revision());
    }
    @Test void queuedGuestReceiptKeepsPendingIntentAcrossLongPause() {
        var service = new CoopFleetCommandBridgeRoutingTest.RoutingService(CoopConnectionRole.GUEST);
        var session = new CoopSessionState(() -> GUEST); session.startGuest("Guest");
        session.guestAcceptLobby("lobby-a", new CoopPlayerInfo(HOST, "Host"));
        session.guestAcceptHandshake("session-a", "lease-a"); session.recordSeedLock(1, "seed", "fingerprint");
        var bridge = new CoopBattleBridge(service, session, () -> 1000L, new CoopSharedPauseCoordinator());
        var req = new CoopFleetCommand.Request("session-a", "battle", GUEST, 1, 0,
                CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        field(bridge, "remoteBattleId", "battle"); field(bridge, "remoteBattleActive", true);
        field(bridge, "pendingFleetCommand", req);
        var receipt = new CoopFleetCommand.Result("session-a", "battle", GUEST, 1, 0,
                CoopFleetCommand.Code.QUEUED, "paused", 1, 0, 0, List.of());
        bridge.handle(CoopMessages.fleetCommandResult("session-a", 1, 1000, receipt).withSenderId(HOST));
        for (int i = 0; i < 12; i++)
            invoke(bridge, "retryPendingFleetCommand", new Class<?>[]{long.class}, 2000L + 1000L * i);
        assertNotNull(field(bridge, "pendingFleetCommand"));
        var finalResult = new CoopFleetCommand.Result("session-a", "battle", GUEST, 1, 1,
                CoopFleetCommand.Code.APPLIED, "ok", 1, 1, 0, List.of());
        bridge.handle(CoopMessages.fleetCommandResult("session-a", 2, 15000, finalResult).withSenderId(HOST));
        assertNull(field(bridge, "pendingFleetCommand"));
        assertEquals(1L, bridge.fleetCommandClientRevision());
    }
    @Test void pauseDuringBatchDoesNotChargeOrInvokeRemainingShips() {
        Fixture f = new Fixture(); f.world.add(GUEST, "second", false); f.world.pauseAfterMutation = true;
        f.queue(CoopFleetCommand.Action.SEARCH_AND_DESTROY); f.apply();
        var result = f.service.lastResult();
        assertEquals(CoopFleetCommand.Code.PARTIAL_APPLIED, result.code());
        assertEquals(1, result.appliedCount()); assertEquals(1, result.failedCount());
        assertEquals(CoopFleetCommand.MemberCode.PAUSED_NOT_EXECUTED, result.members().get(1).code());
        assertEquals(99, f.world.normalPoints.getModifiedInt()); assertEquals(1, f.world.mutations.get());
    }
    @Test void pauseDuringFirstRequestLeavesOtherRequestsQueued() {
        Fixture f = new Fixture(); f.world.pauseAfterMutation = true;
        var req = f.request(CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(GUEST, req);
        f.receive(GUEST, new CoopFleetCommand.Request(req.sessionId(), req.battleId(), GUEST, 2, 0, req.action(), "", ""));
        f.apply(); assertEquals(1, f.channel().pendingCount());
        f.world.paused = false; f.apply();
        assertEquals(CoopFleetCommand.Code.STALE_REVISION, f.code());
        assertEquals(1, f.world.mutations.get()); assertEquals(99, f.world.normalPoints.getModifiedInt());
    }
    @Test void detailedResultRoundTripsEscapedIdentityAndUnicode() {
        var result = new CoopFleetCommand.Result("s|x", "b\ny", "p", 1, 2,
                CoopFleetCommand.Code.PARTIAL_APPLIED, "some failed", 2, 1, 1,
                List.of(new CoopFleetCommand.MemberResult("舰船|\n", CoopFleetCommand.MemberCode.UNCERTAIN, "错误,;\n")));
        assertEquals(result, CoopFleetCommand.Result.decodeBody(result.encodeBody()));
    }
    @Test void maximalUnicodeDetailsStayInsideWireBodyLimit() {
        var members = java.util.stream.IntStream.range(0, 6).mapToObj(i ->
                new CoopFleetCommand.MemberResult("船".repeat(160), CoopFleetCommand.MemberCode.UNCERTAIN, "错".repeat(96))).toList();
        var result = new CoopFleetCommand.Result("s".repeat(160), "b".repeat(160), "p".repeat(160), 1, 1,
                CoopFleetCommand.Code.ENGINE_UNCERTAIN, "r".repeat(256), 6, 0, 6, members);
        assertTrue(result.encodeBody().length() <= CoopFleetCommand.MAX_BODY_CHARS);
        assertEquals(result, CoopFleetCommand.Result.decodeBody(result.encodeBody()));
    }
    @Test void legacyResultIsStillReadable() {
        var result = CoopFleetCommand.Result.decodeBody("1|s|b|p|1|0|ENGINE_REJECTED|no");
        assertEquals(CoopFleetCommand.Code.ENGINE_REJECTED, result.code()); assertEquals(0, result.totalCount());
    }
    @Test void malformedCountsAndQueuedSuccessClaimsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new CoopFleetCommand.Result("s", "b", "p", 1, 0,
                CoopFleetCommand.Code.QUEUED, "", 1, 1, 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> CoopFleetCommand.Result.decodeBody("2|s|b|p|1|0|APPLIED|ok|2|1|0|"));
    }
    @Test void ledgerCompletesPartialResultOnceAndCannotCacheQueuedReceipt() {
        var ledger = new CoopFleetCommandChannel(); ledger.reset("s", "b");
        var req = new CoopFleetCommand.Request("s", "b", "p", 1, 0, CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        ledger.admit(req, "p", "s", "b"); ledger.poll();
        var queued = new CoopFleetCommand.Result("s", "b", "p", 1, 0, CoopFleetCommand.Code.QUEUED, "");
        assertThrows(IllegalArgumentException.class, () -> ledger.complete(req, queued));
        var partial = new CoopFleetCommand.Result("s", "b", "p", 1, 0, CoopFleetCommand.Code.PARTIAL_APPLIED, "", 2, 1, 1, List.of());
        var completed = ledger.complete(req, partial);
        assertEquals(1, completed.revision()); assertEquals(completed, ledger.complete(req, partial));
        assertEquals(1, ledger.revision());
    }
}
