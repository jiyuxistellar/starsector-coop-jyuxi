package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import coop.net.*;
import coop.session.CoopPlayerInfo;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopD11CFMultiReturnTest.invoke;
import static org.junit.jupiter.api.Assertions.*;

/** Real bridge handlers with one host and three native API substitutes; not GPU/game acceptance. */
class CoopCombatDisconnectedReturnTest {
    static final class HostNet extends Net {
        boolean linkUp = true;
        HostNet(String id) { super(CoopConnectionRole.HOST, id); }
        public int peerCapacity() { return 3; }
        public boolean isConnected() { return linkUp; }
        public boolean sendToPeerIfConnected(String to, CoopMessages.Message message) {
            if (!linkUp || !connected.contains(to)) return false;
            wire.add(new Wire(to, message.withSenderId(id)));
            return true;
        }
        public void flushOutbound() { }
    }

    static final class NativeHost {
        boolean paused;
        int frames, winner;
        final CombatEngineAPI engine = api(CombatEngineAPI.class, (name, args) -> switch (name) {
            case "isInCampaign" -> true;
            case "isPaused" -> paused;
            case "setPaused" -> { paused = (boolean) args[0]; yield null; }
            case "isCombatOver" -> frames >= 5;
            case "getWinningSideId" -> winner;
            default -> null;
        });
        void nativeFrame() { if (!paused) frames++; }
    }

    static final class FourPlayer implements AutoCloseable {
        final SettingsAPI oldSettings = Global.getSettings();
        final Rig room = new Rig();
        final List<End> guests = List.of(room.a, room.b, room.c);
        final HostNet net = new HostNet(room.h.id());
        final CoopBattleBridge host;
        final Map<String, CoopBattleBridge> clients = new LinkedHashMap<>();
        final Map<String, CoopD11CFReturnExitTest.Engine> engines = new LinkedHashMap<>();
        final NativeHost nativeHost = new NativeHost();
        final String battle, transition;

        FourPlayer() throws Exception {
            Global.setSettings(api(SettingsAPI.class, (name, args) ->
                    name.equals("getCurrentState") ? GameState.CAMPAIGN : null));
            room.h.session.recordSeedLock(123, "seed", "fp");
            net.connected.addAll(guests.stream().map(End::id).toList());
            room.h.net = net;
            battle = CoopBattleIdentity.createId(room.h.session.sessionId(), room.h.id(), 10);
            transition = "st1." + battle;
            host = make(room.h, guests.stream().map(End::id).toList(), null);
            for (End guest : guests) {
                var engine = new CoopD11CFReturnExitTest.Engine();
                engines.put(guest.id(), engine);
                clients.put(guest.id(), make(guest, List.of(guest.id()), engine.api));
            }
            net.wire.clear();
        }

        CoopBattleBridge make(End end, Collection<String> players, CombatEngineAPI engine) throws Exception {
            var bridge = new CoopBattleBridge(end.net, end.session, room.now::get, new CoopSharedPauseCoordinator());
            var model = new CoopBattleTransition(room.h.session.sessionId(), transition, battle,
                    room.h.id(), players, 1);
            model.apply(CoopBattleTransition.Action.OFFER, room.h.id(), "", 1);
            for (String id : players) model.apply(CoopBattleTransition.Action.ACCEPT, id, "", 1);
            model.apply(CoopBattleTransition.Action.START, room.h.id(), "", 1);
            for (String id : players) model.apply(CoopBattleTransition.Action.SCENE_READY, id, "", 1);
            set(bridge, "sharedBattleTransition", model);
            set(bridge, "localBattleActive", true);
            set(bridge, "sawCombatFrame", true);
            set(bridge, "localBattleSharesTransition", true);
            set(bridge, "localBattleId", end == room.h ? battle
                    : CoopBattleIdentity.createId(end.session.sessionId(), end.id(), 20));
            set(bridge, "localBattleLocationName", "Corvus");
            set(bridge, "sharedTransitionLocationName", "Corvus");
            ((Collection<String>) get(bridge, "localBattleNpcFleetIds")).add("npc");
            ((Collection<String>) get(bridge, "sharedTransitionNpcFleetIds")).add("npc");
            if (end == room.h) {
                set(bridge, "fleetCommandEngine", nativeHost.engine);
                set(bridge, "combatAuthorityCaptureBattleId", battle);
                assertEquals(true, invoke(bridge, "applyTransitionAction",
                        new Class<?>[]{CoopBattleTransition.Action.class, String.class, String.class, long.class, String.class},
                        CoopBattleTransition.Action.COMMIT, room.h.id(), "", 1L, "native test scene committed"));
            } else {
                set(bridge, "authorityReplicaEngine", engine);
                set(bridge, "authorityEngineReplicaBattle", battle);
                // Exercise authenticated COMMIT reception, including retained original-scene proof.
                bridge.handle(control(CoopMessages.BattleTransitionAction.COMMIT, ""));
                assertEquals(CoopBattleTransition.Phase.ACTIVE, model.phase());
            }
            return bridge;
        }

        CoopMessages.Message control(CoopMessages.BattleTransitionAction action, String reason) {
            return CoopMessages.battleTransition(room.h.session.sessionId(), 100, room.now.get(),
                    transition, battle, action, reason, "enemy", "Corvus", "npc").withSenderId(room.h.id());
        }
        CoopBattleTransition model(CoopBattleBridge bridge) throws Exception {
            return (CoopBattleTransition) get(bridge, "sharedBattleTransition");
        }
        void disconnect(End guest, boolean inGrace) {
            net.connected.remove(guest.id());
            if (inGrace) room.h.session.peerRegistry().markReconnecting(guest.id());
            else room.h.session.peerRegistry().markDisconnected(guest.id());
        }
        void resume(End guest) {
            // Pump generation/authentication is separately tested. This is its accepted-session edge.
            net.linkUp = true;
            net.connected.add(guest.id());
            assertTrue(room.h.session.peerRegistry().register(new CoopPlayerInfo(guest.id(), "G")));
            host.replayConfirmedReturn(guest.id());
        }
        List<Wire> controlsTo(End guest) {
            var messages = net.wire.stream().filter(w -> w.to().equals(guest.id())
                    && w.m().type() == CoopMessages.Type.BATTLE_TRANSITION).toList();
            net.wire.removeAll(messages);
            return messages;
        }
        void receive(End guest, List<Wire> messages) {
            for (var wire : messages) clients.get(guest.id()).handle(wire.m());
        }
        void ready(End guest) throws Exception {
            invoke(clients.get(guest.id()), "endLocalBattle", new Class<?>[]{String.class}, "WIN");
            var replies = guest.net.wire.stream()
                    .filter(w -> w.m().type() == CoopMessages.Type.BATTLE_TRANSITION).toList();
            guest.net.wire.removeAll(replies);
            assertFalse(replies.isEmpty(), "a returned native scene must confirm RETURN_READY");
            for (var wire : replies) host.handle(wire.m());
        }
        CoopCombatParticipantJournal recordParticipantShips() throws Exception {
            var journal = (CoopCombatParticipantJournal) get(host, "participantJournal");
            for (End guest : guests) {
                var ship = api(ShipAPI.class, (name, args) -> switch (name) {
                    case "getHitpoints", "getMaxHitpoints" -> 100f;
                    case "getCurrentCR" -> .6f;
                    default -> null;
                });
                journal.observe(List.of(ship), ignored -> new CoopBattleEntityId(guest.id(), "member").wireKey());
            }
            return journal;
        }
        public void close() {
            host.close();
            clients.values().forEach(CoopBattleBridge::close);
            room.close();
            Global.setSettings(oldSettings);
        }
    }

    @TestFactory Stream<DynamicTest> withdrawnGuestResumesBeforeNativeHostFinishes() {
        return IntStream.range(0, 3).mapToObj(index -> DynamicTest.dynamicTest("resumed guest " + index, () -> {
            try (var f = new FourPlayer()) {
                End resumed = f.guests.get(index);
                var peer = f.room.h.session.peerRegistry().find(resumed.id()).orElseThrow();
                f.host.observeDelegatedDrop(f.room.h.session.sessionId(),resumed.id(),peer.peerSessionId(),10L);
                f.disconnect(resumed, false);
                f.room.now.set(9);
                invoke(f.host, "finishExpiredSeats", new Class<?>[]{CombatEngineAPI.class,long.class}, f.nativeHost.engine,9L);
                assertTrue(f.model(f.host).isParticipant(resumed.id()));
                f.room.now.set(10);
                invoke(f.host, "finishExpiredSeats", new Class<?>[]{CombatEngineAPI.class,long.class}, f.nativeHost.engine,10L);
                invoke(f.host, "pruneDisconnectedBattleGuests", new Class<?>[]{long.class}, 10L);
                assertFalse(f.model(f.host).isParticipant(resumed.id()));
                assertEquals(3, f.model(f.host).committedParticipantPlayerIds().size());
                f.net.wire.clear();
                f.resume(resumed);
                assertTrue(f.net.wire.isEmpty(), "there is no terminal result to replay yet");

                invoke(f.host, "endLocalBattle", new Class<?>[]{String.class}, "WIN");
                for (End guest : f.guests) {
                    var begin = f.controlsTo(guest);
                    assertEquals(1, begin.size());
                    assertEquals(CoopMessages.BattleTransitionAction.RETURN_BEGIN,
                            CoopMessages.parseBattleTransition(begin.get(0).m()).action());
                    f.receive(guest, begin);
                    f.receive(guest, begin);
                    assertEquals(1, f.engines.get(guest.id()).ends);
                }
                // Historical READY is accepted without restoring that player's old control/barrier lease.
                f.ready(resumed);
                assertFalse(f.model(f.host).isParticipant(resumed.id()));
                assertNotEquals(CoopBattleTransition.Phase.CLOSED, f.model(f.host).phase());
                for (End guest : f.guests) if (guest != resumed) f.ready(guest);
                assertEquals(CoopBattleTransition.Phase.CLOSED, f.model(f.host).phase());
                for (End guest : f.guests) {
                    f.receive(guest, f.controlsTo(guest));
                    assertEquals(CoopBattleTransition.Phase.CLOSED, f.model(f.clients.get(guest.id())).phase());
                    assertEquals(1, f.engines.get(guest.id()).ends);
                }
            }
        }));
    }

    @Test void allThreeOfflineNativeHostContinuesSealsFinalJournalAndResumedGuestsExitOnce() throws Exception {
        try (var f = new FourPlayer()) {
            var journal = f.recordParticipantShips();
            for (End guest : f.guests) {
                f.disconnect(guest, true);
            }
            f.net.linkUp = false;
            for (int frame = 0; frame < 8; frame++) {
                f.room.now.addAndGet(33);
                f.nativeHost.nativeFrame();
                f.host.onCombatFrame(f.nativeHost.engine, f.room.now.get());
                assertFalse(f.nativeHost.paused, "all offline guests must not freeze the host's native combat");
            }
            assertTrue(f.nativeHost.frames >= 5);
            assertEquals(CoopBattleTransition.Phase.RETURN_READY, f.model(f.host).phase());
            assertTrue(f.model(f.host).participantPlayerIds().isEmpty());
            assertEquals(3, journal.finish().size(), "disconnect must retain actual authority ship records");
            invoke(f.host, "endLocalBattle", new Class<?>[]{String.class}, "WIN");
            assertEquals(CoopBattleTransition.Phase.CLOSED, f.model(f.host).phase());
            var results = f.net.wire.stream().filter(w -> w.m().type() == CoopMessages.Type.ALLY_BATTLE_RESULT).toList();
            assertEquals(3, results.size(), "final journals are reliably queued even with zero live recipients");
            assertEquals(3, results.stream().map(w -> CoopMessages.parseAllyBattleResult(w.m()).ledgerId()).distinct().count());
            invoke(f.host, "endLocalBattle", new Class<?>[]{String.class}, "WIN");
            assertEquals(3, f.net.wire.stream().filter(w -> w.m().type() == CoopMessages.Type.ALLY_BATTLE_RESULT).count());
            f.net.wire.clear();

            for (End guest : f.guests) {
                f.resume(guest);
                var begin = f.controlsTo(guest);
                assertEquals(1, begin.size());
                for (int replay = 0; replay < 10; replay++) f.receive(guest, begin);
                assertEquals(1, f.engines.get(guest.id()).ends);
                assertFalse(f.engines.get(guest.id()).paused);
                f.ready(guest);
                var commit = f.controlsTo(guest);
                assertEquals(1, commit.size());
                f.receive(guest, commit);
                f.receive(guest, commit);
                assertEquals(CoopBattleTransition.Phase.CLOSED, f.model(f.clients.get(guest.id())).phase());
                assertEquals(1, f.engines.get(guest.id()).ends);
            }
            assertTrue(f.net.wire.isEmpty(), "terminal replay creates no second loss ledger or reward event");
        }
    }

    @Test void expiredOriginalSessionStillLetsNativeHostFinishAndSealOnlyLocalJournalOnce() throws Exception {
        try (var f = new FourPlayer()) {
            var state = new AtomicReference<>(GameState.COMBAT);
            Global.setSettings(api(SettingsAPI.class, (name, args) ->
                    name.equals("getCurrentState") ? state.get() : null));
            var journal = f.recordParticipantShips();
            String oldSession = f.room.h.session.sessionId();
            for (End guest : f.guests) f.disconnect(guest, true);
            f.net.linkUp = false;
            for (int frame = 0; frame < 2; frame++) {
                f.room.now.addAndGet(33);
                f.nativeHost.nativeFrame();
                f.host.onCombatFrame(f.nativeHost.engine, f.room.now.get());
            }
            f.room.now.set(60_100);
            assertTrue(f.room.h.session.onChannelDisconnected()); // the pump's actual grace-end lifecycle
            assertNull(f.room.h.session.sessionId());
            assertFalse(f.room.h.session.handshakeValidated());
            // A newly attached but unproven physical socket is not an active replacement session.
            f.net.linkUp = true;
            for (int frame = 0; frame < 8; frame++) {
                f.room.now.addAndGet(33);
                f.nativeHost.nativeFrame();
                f.host.onCombatFrame(f.nativeHost.engine, f.room.now.get());
                f.host.tickCampaign(Global.getSector(), false, f.room.now.get());
                assertFalse(f.nativeHost.paused);
                assertEquals(3, journal.finish().size(), "grace expiry cannot erase the running native scene journal");
            }
            assertEquals(CoopBattleTransition.Phase.RETURN_READY, f.model(f.host).phase());
            state.set(GameState.CAMPAIGN);
            f.host.tickCampaign(Global.getSector(), false, f.room.now.addAndGet(33));
            assertFalse((boolean) get(f.host, "localBattleActive"));
            var receipts = (Map<?, ?>) get(get(f.host, "returnJournal"), "entries");
            assertEquals(1, receipts.size());
            Object receipt = receipts.get(f.battle);
            assertNotNull(receipt);
            assertEquals(oldSession, component(receipt, "session"));
            assertEquals(true, component(receipt, "closed"));
            assertEquals(true, component(receipt, "journalSealed"));
            assertEquals(3, ((List<?>) component(receipt, "results")).size());
            assertTrue(journal.finish().isEmpty());
            f.host.tickCampaign(Global.getSector(), false, f.room.now.addAndGet(33));
            assertSame(receipt, receipts.get(f.battle), "native final journal is sealed once");
            f.host.replayConfirmedReturn(f.room.a.id());
            assertTrue(f.net.wire.isEmpty(), "expired session cleanup cannot send old ledgers/returns/rewards to a new socket");
        }
    }

    @Test void oldAuthoritySceneProofCannotTransferToANewEngineOrAuthenticatedSession() throws Exception {
        for (boolean replaceSession : List.of(false, true)) try (var f = new FourPlayer()) {
            f.recordParticipantShips();
            for (End guest : f.guests) f.disconnect(guest, true);
            f.net.linkUp = false;
            String oldSession = f.room.h.session.sessionId();
            assertTrue(f.room.h.session.onChannelDisconnected());
            CombatEngineAPI current = f.nativeHost.engine;
            if (replaceSession) {
                f.room.h.session.hostAcceptGuest(new CoopPlayerInfo(f.room.a.id(), "new guest"), 3);
                f.room.h.session.hostAcceptHandshakeForPeer(f.room.a.id());
                f.room.h.session.recordSeedLock(123, "seed", "fp");
                assertNotEquals(oldSession, f.room.h.session.sessionId());
                f.net.linkUp = true;
                f.net.connected.add(f.room.a.id());
            } else {
                var unrelated = new NativeHost();
                unrelated.frames = 10;
                current = unrelated.engine;
            }
            f.nativeHost.frames = 10;
            f.host.onCombatFrame(current, 61_000);
            invoke(f.host, "endLocalBattle", new Class<?>[]{String.class}, "WIN");
            assertTrue(((Map<?, ?>) get(get(f.host, "returnJournal"), "entries")).isEmpty());
            assertTrue(f.net.wire.isEmpty(), "old proof cannot authorize a return/result in another scene or session; newSession="
                    + replaceSession + " wire=" + f.net.wire.stream().map(w -> w.m().type()).toList());
        }
    }

    static Object component(Object record, String name) throws Exception {
        var method = record.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(record);
    }

    @Test void invitedButUncommittedPlayerHasNoTerminalReceiptAndUnprovenRecoveryGetsNoReplay() throws Exception {
        try (var f = new FourPlayer()) {
            var model = new CoopBattleTransition(f.room.h.session.sessionId(), f.transition, f.battle,
                    f.room.h.id(), f.guests.stream().map(End::id).toList(), 1);
            model.apply(CoopBattleTransition.Action.OFFER, f.room.h.id(), "", 1);
            for (End guest : f.guests) model.apply(CoopBattleTransition.Action.ACCEPT, guest.id(), "", 1);
            assertTrue(model.withdrawParticipant(f.room.c.id(), 1));
            model.apply(CoopBattleTransition.Action.START, f.room.h.id(), "", 1);
            for (End guest : List.of(f.room.a, f.room.b)) model.apply(CoopBattleTransition.Action.SCENE_READY, guest.id(), "", 1);
            model.apply(CoopBattleTransition.Action.COMMIT, f.room.h.id(), "", 1);
            set(f.host, "sharedBattleTransition", model);
            invoke(f.host, "endLocalBattle", new Class<?>[]{String.class}, "WIN");
            f.net.wire.clear();
            f.host.replayConfirmedReturn(f.room.c.id());
            f.host.replayConfirmedReturn("stranger");
            f.room.h.session.peerRegistry().markReconnecting(f.room.a.id());
            f.host.replayConfirmedReturn(f.room.a.id());
            assertTrue(f.net.wire.isEmpty());
            f.resume(f.room.a);
            assertEquals(1, f.controlsTo(f.room.a).size());
            f.net.wire.clear();
            f.room.h.session.reset();
            f.host.replayConfirmedReturn(f.room.a.id());
            assertTrue(f.net.wire.isEmpty(), "receipt cannot authenticate a reset or replacement session");
        }
    }

    @Test void authenticatedTerminalCanReleaseOnlyItsExactOriginalEngineAfterSessionReset() throws Exception {
        try (var f = new FourPlayer()) {
            End guest = f.room.a;
            var bridge = f.clients.get(guest.id());
            var originalEngine = f.engines.get(guest.id());
            // Accept the authority result without triggering immediate exit; bind it back before reset.
            set(bridge, "localBattleSharesTransition", false);
            bridge.handle(f.control(CoopMessages.BattleTransitionAction.RETURN_BEGIN, "WIN"));
            set(bridge, "localBattleSharesTransition", true);
            assertEquals(0, originalEngine.ends);
            guest.session.reset();
            var unrelated = new CoopD11CFReturnExitTest.Engine();
            bridge.onCombatFrame(unrelated.api, 10);
            assertEquals(0, unrelated.ends);
            // An unrelated scene caused cleanup; an old proof must not return later and reopen it.
            assertEquals(0, originalEngine.ends);
        }
        try (var f = new FourPlayer()) {
            End guest = f.room.a;
            var bridge = f.clients.get(guest.id());
            var originalEngine = f.engines.get(guest.id());
            set(bridge, "localBattleSharesTransition", false);
            bridge.handle(f.control(CoopMessages.BattleTransitionAction.RETURN_BEGIN, "LOSS"));
            set(bridge, "localBattleSharesTransition", true);
            guest.session.reset();
            for (int replay = 0; replay < 10; replay++) bridge.onCombatFrame(originalEngine.api, 10);
            assertEquals(1, originalEngine.ends);
            assertFalse(originalEngine.paused);
            assertTrue(guest.net.wire.isEmpty(), "local release must not revive session messages or rewards");
        }
    }
}
