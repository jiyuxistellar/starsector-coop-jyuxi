package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingNetService;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Calls the real bridge handlers and engine application seam; transport records exact recipients. */
class CoopFleetCommandBridgeRoutingTest {
    private static final String SESSION = "session-a";
    private static final String HOST = "host-player";
    private static final String PRIMARY = "guest-one";
    private static final String SECONDARY = "guest-two";
    private static final String BATTLE = CoopBattleIdentity.createId(SESSION, HOST, 20L);

    static class RoutingService extends RecordingNetService {
        final List<String> recipients = new ArrayList<>();
        final List<CoopMessages.Message> directed = new ArrayList<>();
        final List<CoopMessages.Message> queued = new ArrayList<>();
        boolean rejectSend;
        RoutingService(CoopConnectionRole role) { super(role); }
        @Override public boolean sendToPeerIfConnected(String playerId, CoopMessages.Message message) {
            if (rejectSend) return false;
            if (CoopMessages.parseFleetCommandResult(message).code() == CoopFleetCommand.Code.QUEUED) {
                queued.add(message); return true;
            }
            recipients.add(playerId); directed.add(message); return true;
        }
        CoopFleetCommand.Result lastResult() {
            return CoopMessages.parseFleetCommandResult(directed.get(directed.size() - 1));
        }
    }

    static class Fixture {
        final RoutingService service = new RoutingService(CoopConnectionRole.HOST);
        final CoopSessionState session;
        final CoopBattleBridge bridge;
        final AtomicInteger engineMutations = new AtomicInteger();
        final CombatEngineAPI engine;
        Fixture() {
            var ids = new ArrayDeque<>(List.of("lobby-a", HOST, SESSION));
            session = new CoopSessionState(ids::removeFirst);
            session.startHost("Host");
            register(PRIMARY, true, true);
            register(SECONDARY, true, true);
            bridge = new CoopBattleBridge(service, session, () -> 1000L, new CoopSharedPauseCoordinator());
            activate(SECONDARY);
            var world = new CoopFleetCommandScopeBridgeTest.World();
            world.add(SECONDARY, "own", false);
            engine = world.engine;
            world.mutations = engineMutations;
            bridge.setCombatEntityMapper(world::entityId);
            field(bridge, "fleetCommandEngine", engine);
            field(bridge, "fleetCommandEngineBattleId", BATTLE);
        }
        void register(String id, boolean handshake, boolean seed) {
            session.hostAcceptGuest(new CoopPlayerInfo(id, id), 4);
            // A registered socket and an accepted handshake are separate production gates.
            service.connectedPeerIds.add(id);
            if (handshake) session.hostAcceptHandshakeForPeer(id);
            if (seed) {
                session.recordHostSeedLockOfferForPeer(id, 1234L, "seed", "fingerprint");
                assertTrue(session.confirmPeerSeedLock(id));
            }
        }
        void activate(String participant) {
            CoopBattleTransition t = new CoopBattleTransition(SESSION, "st1." + BATTLE, BATTLE, HOST, participant, 1000L);
            t.apply(CoopBattleTransition.Action.OFFER, HOST, "", 1000L);
            t.apply(CoopBattleTransition.Action.ACCEPT, participant, "", 1000L);
            t.apply(CoopBattleTransition.Action.START, HOST, "", 1000L);
            t.apply(CoopBattleTransition.Action.SCENE_READY, participant, "", 1000L);
            t.apply(CoopBattleTransition.Action.COMMIT, HOST, "", 1000L);
            field(bridge, "sharedBattleTransition", t);
            field(bridge, "localBattleActive", true);
            field(bridge, "sawCombatFrame", true);
            field(bridge, "localBattleSharesTransition", true);
        }
        CoopFleetCommandChannel channel() { return (CoopFleetCommandChannel) field(bridge, "fleetCommandChannel"); }
        void receive(String sender, CoopFleetCommand.Request req) {
            bridge.handle(CoopMessages.fleetCommandRequest(SESSION, 1L, 1000L, req).withSenderId(sender));
        }
        void apply() { invoke(bridge, "applyPendingFleetCommands", new Class<?>[]{CombatEngineAPI.class, long.class}, engine, 1000L); }
    }

    @Test void selectedSecondaryParticipantCanCommandAndReceivesOnlyItsOwnResult() {
        Fixture f = new Fixture();
        assertEquals(PRIMARY, f.session.remotePlayerId());
        f.receive(SECONDARY, request(SECONDARY, 1, 0));
        assertEquals(1, f.channel().pendingCount());
        f.apply();
        assertEquals(1, f.engineMutations.get());
        assertEquals(List.of(SECONDARY), f.service.recipients);
        assertEquals(CoopFleetCommand.Code.APPLIED, f.service.lastResult().code());
        assertTrue(f.service.sent.isEmpty(), "private results cannot use broadcast send");
    }
    @Test void primaryLobbyPeerCannotCommandAnotherParticipantsBattle() {
        Fixture f = new Fixture();
        f.receive(PRIMARY, request(PRIMARY, 1, 0)); f.apply();
        assertEquals(0, f.engineMutations.get());
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.service.lastResult().code());
        assertEquals(List.of(PRIMARY), f.service.recipients);
    }
    @Test void forgedBodyCannotReadOtherPlayersCachedResult() {
        Fixture f = new Fixture();
        f.receive(SECONDARY, request(SECONDARY, 1, 0)); f.apply();
        f.activate(PRIMARY);
        f.service.directed.clear(); f.service.recipients.clear();
        f.receive(PRIMARY, request(SECONDARY, 1, 0));
        assertTrue(f.service.directed.isEmpty());
        assertTrue(f.service.sent.isEmpty());
        assertEquals(1, f.engineMutations.get());
    }
    @Test void unknownAndSenderlessRequestsCannotChooseARecipient() {
        Fixture f = new Fixture();
        f.receive("unknown", request("unknown", 1, 0));
        f.receive(null, request(SECONDARY, 2, 0));
        assertEquals(0, f.channel().pendingCount());
        assertTrue(f.service.directed.isEmpty()); assertTrue(f.service.sent.isEmpty());
    }
    @Test void unhandshakenPeerCannotQueueACommand() {
        Fixture f = new Fixture(); f.register("new-peer", false, false); f.activate("new-peer");
        f.receive("new-peer", request("new-peer", 1, 0));
        assertEquals(0, f.channel().pendingCount()); assertTrue(f.service.directed.isEmpty());
    }
    @Test void seedOfferWithoutAckCannotQueueACommand() {
        Fixture f = new Fixture(); f.register("new-peer", true, false); f.activate("new-peer");
        f.session.recordHostSeedLockOfferForPeer("new-peer", 1234L, "seed", "fingerprint");
        f.receive("new-peer", request("new-peer", 1, 0));
        assertEquals(0, f.channel().pendingCount()); assertTrue(f.service.directed.isEmpty());
    }
    @Test void disconnectedPeerCannotQueueACommand() {
        Fixture f = new Fixture(); f.session.peerRegistry().markDisconnected(SECONDARY);
        f.receive(SECONDARY, request(SECONDARY, 1, 0));
        assertEquals(0, f.channel().pendingCount()); assertTrue(f.service.directed.isEmpty());
    }
    @Test void readyPeerInAnotherCampaignCannotQueueACommand() {
        Fixture f = new Fixture();
        f.session.peerRegistry().markHandshakeValidated(SECONDARY, "other-session");
        f.session.peerRegistry().recordSeedLock(SECONDARY, 1234L, "seed", "fingerprint");
        f.receive(SECONDARY, request(SECONDARY, 1, 0));
        assertEquals(0, f.channel().pendingCount()); assertTrue(f.service.directed.isEmpty());
    }
    @Test void differentBattleRequestCannotRetrieveACachedResult() {
        Fixture f = new Fixture(); f.receive(SECONDARY, request(SECONDARY, 1, 0)); f.apply();
        CoopFleetCommand.Request wrong = new CoopFleetCommand.Request(SESSION, "old-battle", SECONDARY, 1, 0,
                CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
        f.receive(SECONDARY, wrong);
        assertEquals(CoopFleetCommand.Code.WRONG_BATTLE, f.service.lastResult().code());
        assertEquals("old-battle", f.service.lastResult().battleId());
        assertEquals(1, f.engineMutations.get()); assertTrue(f.service.sent.isEmpty());
    }
    @Test void pendingAndCompletedRetriesDoNotMutateTheEngineTwice() {
        Fixture f = new Fixture(); var req = request(SECONDARY, 1, 0);
        f.receive(SECONDARY, req); f.receive(SECONDARY, req);
        assertEquals(1, f.channel().pendingCount()); assertTrue(f.service.directed.isEmpty());
        f.apply(); f.receive(SECONDARY, req); f.apply();
        assertEquals(1, f.engineMutations.get());
        assertEquals(List.of(SECONDARY, SECONDARY), f.service.recipients);
        assertEquals(1L, f.service.lastResult().revision());
    }
    @Test void disconnectWhileQueuedRevokesEngineApplicationAndDoesNotBroadcast() {
        Fixture f = new Fixture(); f.receive(SECONDARY, request(SECONDARY, 1, 0));
        f.session.peerRegistry().markDisconnected(SECONDARY); f.apply();
        assertEquals(0, f.engineMutations.get()); assertEquals(0L, f.channel().revision());
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.channel().cached(SECONDARY, 1).code());
        assertTrue(f.service.directed.isEmpty()); assertTrue(f.service.sent.isEmpty());
    }
    @Test void rotatedConnectionLeaseCannotExecuteAnOldQueuedCommand() {
        Fixture f = new Fixture(); f.receive(SECONDARY, request(SECONDARY, 1, 0));
        f.session.hostAcceptHandshakeForPeer(SECONDARY); f.apply();
        assertEquals(0, f.engineMutations.get());
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.channel().cached(SECONDARY, 1).code());
        assertTrue(f.service.directed.isEmpty(), "old connection result must not leak to replacement connection");
        assertTrue(f.service.sent.isEmpty());
    }
    @Test void participantChangedWhileQueuedCannotControlTheEngine() {
        Fixture f = new Fixture(); f.receive(SECONDARY, request(SECONDARY, 1, 0));
        f.activate(PRIMARY); f.apply();
        assertEquals(0, f.engineMutations.get());
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.service.lastResult().code());
        assertEquals(List.of(SECONDARY), f.service.recipients);
    }
    @Test void failedUnicastIsRecoverableThroughRetryWithoutBroadcastFallback() {
        Fixture f = new Fixture(); var req = request(SECONDARY, 1, 0); f.receive(SECONDARY, req);
        f.service.rejectSend = true; f.apply();
        assertEquals(1, f.engineMutations.get()); assertTrue(f.service.sent.isEmpty());
        f.service.rejectSend = false; f.receive(SECONDARY, req);
        assertEquals(List.of(SECONDARY), f.service.recipients);
        assertEquals(CoopFleetCommand.Code.APPLIED, f.service.lastResult().code());
        assertEquals(1, f.engineMutations.get());
    }
    @Test void queuedRevisionConflictStillBlocksTheSecondEngineMutation() {
        Fixture f = new Fixture();
        f.receive(SECONDARY, request(SECONDARY, 1, 0)); f.receive(SECONDARY, request(SECONDARY, 2, 0)); f.apply();
        assertEquals(1, f.engineMutations.get());
        assertEquals(CoopFleetCommand.Code.STALE_REVISION, f.service.lastResult().code());
        assertEquals(List.of(SECONDARY, SECONDARY), f.service.recipients);
    }
    @Test void remoteOwnedEntityCannotBeCommandeeredThroughHostAiCommands() {
        Fixture f = new Fixture();
        var req = new CoopFleetCommand.Request(SESSION, BATTLE, SECONDARY, 1, 0,
                CoopFleetCommand.Action.ENGAGE_TARGET, new CoopBattleEntityId(PRIMARY, "ship").wireKey(),
                new CoopBattleEntityId(HOST, "enemy").wireKey());
        f.receive(SECONDARY, req); f.apply();
        assertEquals(CoopFleetCommand.Code.UNAUTHORIZED, f.service.lastResult().code());
        assertEquals(0, f.engineMutations.get());
    }

    @Test void guestConsumesOnlyTheConnectedHostsOwnDirectedResult() {
        RoutingService service = new RoutingService(CoopConnectionRole.GUEST);
        CoopSessionState session = new CoopSessionState(() -> SECONDARY);
        session.startGuest("Guest");
        session.guestAcceptLobby("lobby-a", new CoopPlayerInfo(HOST, "Host"));
        session.guestAcceptHandshake(SESSION, "lease-a");
        session.recordSeedLock(1234L, "seed", "fingerprint");
        CoopBattleBridge bridge = new CoopBattleBridge(service, session, () -> 1000L, new CoopSharedPauseCoordinator());
        field(bridge, "remoteBattleId", BATTLE);
        field(bridge, "pendingFleetCommand", request(SECONDARY, 1, 0));
        var result = new CoopFleetCommand.Result(SESSION, BATTLE, SECONDARY, 1, 1,
                CoopFleetCommand.Code.APPLIED, "ok");
        bridge.handle(CoopMessages.fleetCommandResult(SESSION, 1, 1000, result).withSenderId(PRIMARY));
        assertNotNull(field(bridge, "pendingFleetCommand"));
        assertNull(field(bridge, "lastFleetCommandResult"));
        service.connected = false;
        bridge.handle(CoopMessages.fleetCommandResult(SESSION, 2, 1000, result).withSenderId(HOST));
        assertNotNull(field(bridge, "pendingFleetCommand"));
        service.connected = true;
        bridge.handle(CoopMessages.fleetCommandResult(SESSION, 3, 1000, result).withSenderId(HOST));
        assertNull(field(bridge, "pendingFleetCommand"));
        assertEquals(result, field(bridge, "lastFleetCommandResult"));
    }

    @Test void guestDoesNotClearPendingCommandForAnotherPlayersResult() {
        RoutingService service = new RoutingService(CoopConnectionRole.GUEST);
        CoopSessionState session = new CoopSessionState(() -> SECONDARY);
        session.startGuest("Guest");
        session.guestAcceptLobby("lobby-a", new CoopPlayerInfo(HOST, "Host"));
        session.guestAcceptHandshake(SESSION, "lease-a");
        session.recordSeedLock(1234L, "seed", "fingerprint");
        CoopBattleBridge bridge = new CoopBattleBridge(service, session, () -> 1000L, new CoopSharedPauseCoordinator());
        field(bridge, "remoteBattleId", BATTLE);
        field(bridge, "pendingFleetCommand", request(SECONDARY, 1, 0));
        var result = new CoopFleetCommand.Result(SESSION, BATTLE, PRIMARY, 1, 1,
                CoopFleetCommand.Code.APPLIED, "ok");
        bridge.handle(CoopMessages.fleetCommandResult(SESSION, 1, 1000, result).withSenderId(HOST));
        assertNotNull(field(bridge, "pendingFleetCommand"));
        assertNull(field(bridge, "lastFleetCommandResult"));
    }

    private static CoopFleetCommand.Request request(String player, long seq, long revision) {
        return new CoopFleetCommand.Request(SESSION, BATTLE, player, seq, revision,
                CoopFleetCommand.Action.SEARCH_AND_DESTROY, "", "");
    }
    private interface Calls { Object call(String name, Object[] args); }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Calls calls) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            Object value = calls.call(m.getName(), a);
            if (value != null || !m.getReturnType().isPrimitive()) return value;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == void.class) return null;
            if (m.getReturnType() == long.class) return 0L;
            if (m.getReturnType() == float.class) return 0f;
            if (m.getReturnType() == double.class) return 0d;
            return 0;
        });
    }
    static Object field(Object target, String name) {
        try { var f = target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target); }
        catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
    }
    static void field(Object target, String name, Object value) {
        try { var f = target.getClass().getDeclaredField(name); f.setAccessible(true); f.set(target, value); }
        catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
    }
    static void invoke(Object target, String name, Class<?>[] types, Object... args) {
        try { var m = target.getClass().getDeclaredMethod(name, types); m.setAccessible(true); m.invoke(target, args); }
        catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
    }
}
