package coop.combat;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.fleet.CoopFleetMirrorRegistry;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopNpcFleetMotion;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSnapshot;
import coop.fleet.CoopNpcMirror;
import coop.net.CoopMessages;
import coop.net.CoopMessages.BattleTransitionAction;
import coop.net.CoopNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

/** Real invitation and native option handlers with campaign API doubles. */
class CoopBattleEntryPreparation136Test {
    private static final String TARGET = "a861b";
    private static final String OTHER = "unrelated-patrol";
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();

    @BeforeEach
    void startSettings() {
        settings.setup();
        SettingsAPI original = Global.getSettings();
        Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                new Class<?>[]{SettingsAPI.class}, (proxy, method, args) -> method.getName().equals("getCurrentState")
                ? GameState.CAMPAIGN : method.invoke(original, args)));
    }

    @AfterEach
    void stopSettings() {
        settings.reset();
    }

    @Test
    void protectedPatrolRequiresTheRosterReceiptFromEachAcceptedPeer() {
        try (var r = new Rig(3)) {
            var transition = new CoopBattleTransition(r.h.session.sessionId(), "st1.round", "round",
                    r.h.id(), Set.of(r.a.id(), r.b.id()), 1);
            var prep = new CoopBattleEntryPreparation(transition, r.h.net);
            String scene = "owner-verified patrol round";
            for (var guest : List.of(r.a, r.b)) {
                assertTrue(prep.sendRoster(guest.id(), 2, 1, () -> CoopNpcFleetSetSnapshot.create(List.of()), TARGET, scene));
                assertFalse(prep.confirmGuest(guest.id(), 3, ""));
                assertFalse(prep.confirmGuest(guest.id(), 3, coop.handshake.CoopChecksum.sha256Text("old round")));
            }
            String receipt = coop.handshake.CoopChecksum.sha256Text(scene);
            assertFalse(prep.confirmGuest("nonparticipant", 3, receipt));
            assertTrue(prep.confirmGuest(r.a.id(), 3, receipt));
            assertFalse(prep.confirmGuest(r.a.id(), 3, receipt));
            assertFalse(prep.allGuestsReady());
            assertTrue(prep.confirmGuest(r.b.id(), 3, receipt));
            assertTrue(prep.allGuestsReady());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void missingNilIsRestoredAndAllAcceptedGuestsMustOpenTheirNativeEncounter(int players) throws Exception {
        try (var fight = new Fight(players)) {
            for (var guest : fight.guests) {
                guest.join(fight.host.offered(guest.end));
                guest.drive();
                assertNull(guest.world.menu, "Nil was absent until its targeted roster arrived");
                fight.deliverReply(guest, BattleTransitionAction.ACCEPT);
            }
            assertEquals(CoopBattleTransition.Phase.ACCEPTED, fight.host.model().phase());
            fight.assertNativeHeld();

            for (int i = 0; i < fight.guests.size(); i++) {
                Guest guest = fight.guests.get(i);
                var preparation = fight.entryTo(guest.end, "PREPARE");
                var roster = CoopNpcFleetSetSnapshot.decode(CoopMessages.payload(preparation).requiredString("set"));
                assertEquals(List.of(TARGET), roster.fleets().stream().map(CoopNpcFleetSnapshot::coopFleetId).toList());
                guest.use();
                guest.screen.bridge.handle(new CoopMessages.Message(preparation.type(), preparation.sessionId(),
                        preparation.seq(), preparation.sentAtMillis(), preparation.payloadJson(), "wrong-host"));
                assertFalse(guest.mirrors.fleetIds().contains(TARGET), "foreign roster never reaches the mirror registry");
                guest.screen.bridge.handle(preparation);
                guest.screen.bridge.handle(preparation);
                assertEquals(Set.of(OTHER, TARGET), Set.copyOf(guest.mirrors.fleetIds()));
                assertEquals(1, guest.targetApplied, "one targeted upsert; unrelated mirrors survive");
                assertEquals(0, entryCount(guest.end, "READY"), "a received roster is insufficient for readiness");
                fight.assertNativeHeld();
                guest.drive();
                assertNotNull(guest.world.menu);
                assertEquals(1, entryCount(guest.end, "READY"));
                assertTrue(guest.world.menu.selected.isEmpty());
                fight.host.use();
                fight.host.bridge.handle(entryFrom(guest.end, "READY"));
                if (i < fight.guests.size() - 1) fight.assertNativeHeld();
            }

            assertEquals(CoopBattleTransition.Phase.STARTING, fight.host.model().phase());
            fight.host.use();
            fight.stage.wrapper.advance(.016f);
            fight.stage.wrapper.advance(.016f);
            assertEquals(List.of(OptionId.ENGAGE), fight.stage.menu.selected);
            for (var guest : fight.guests) {
                var start = fight.actionTo(guest.end, BattleTransitionAction.START);
                guest.use();
                guest.screen.bridge.handle(start);
                guest.screen.bridge.handle(start);
                guest.screen.current().getPlugin().advance(.016f);
                guest.screen.current().getPlugin().advance(.016f);
                assertEquals(List.of(OptionId.ENGAGE), guest.world.menu.selected);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void oversizedBattlePreparationTraversesTcpAndReleasesNativeEngage(int players) throws Exception {
        try (var fight = new Fight(players); var tcp = new BattleTcp(fight)) {
            tcp.connect(fight.room.h.session.sessionId());
            fight.host.bridge.setBattleEntryFleetSync(fleet -> oversizedSnapshot(fleet.getId()),
                    (set, time) -> false, () -> 100);
            for (var guest : fight.guests) {
                String id = guest.end.id();
                guest.join(tcp.toGuest(id, fight.host.offered(guest.end)));
                guest.drive();
                assertNull(guest.world.menu);
                var accept = guest.end.net.wire.stream().map(Wire::m)
                        .filter(message -> isAction(message, BattleTransitionAction.ACCEPT)).findFirst().orElseThrow();
                fight.host.use();
                fight.host.bridge.handle(tcp.toHost(id, accept));
            }
            fight.assertNativeHeld();
            int maximumBytes = 0;
            for (int seat = 0; seat < fight.guests.size(); seat++) {
                Guest guest = fight.guests.get(seat);
                String id = guest.end.id();
                var preparation = fight.entryTo(guest.end, "PREPARE");
                int bytes = (CoopMessages.encode(preparation) + '\n').getBytes(StandardCharsets.UTF_8).length;
                assertTrue(bytes > 1024 * 1024 && bytes < 8 * 1024 * 1024, "the real PREPARE requires fragmentation");
                maximumBytes = Math.max(maximumBytes, bytes);
                var decoded = tcp.toGuest(id, preparation);
                guest.use();
                guest.screen.bridge.handle(decoded);
                assertEquals(Set.of(OTHER, TARGET), Set.copyOf(guest.mirrors.fleetIds()));
                assertEquals(1, guest.targetApplied);
                assertEquals(0, entryCount(guest.end, "READY"));
                fight.assertNativeHeld();
                guest.drive();
                assertNotNull(guest.world.menu);
                assertEquals(1, entryCount(guest.end, "READY"));
                var ready = tcp.toHost(id, entryFrom(guest.end, "READY"));
                fight.host.use();
                fight.host.bridge.handle(ready);
                if (seat < fight.guests.size() - 1) fight.assertNativeHeld();
            }
            assertEquals(CoopBattleTransition.Phase.STARTING, fight.host.model().phase());
            fight.host.use();
            fight.stage.wrapper.advance(.016f);
            fight.stage.wrapper.advance(.016f);
            assertEquals(List.of(OptionId.ENGAGE), fight.stage.menu.selected);
            for (var guest : fight.guests) {
                var start = tcp.toGuest(guest.end.id(), fight.actionTo(guest.end, BattleTransitionAction.START));
                guest.use();
                guest.screen.bridge.handle(start);
                guest.screen.current().getPlugin().advance(.016f);
                guest.screen.current().getPlugin().advance(.016f);
                assertEquals(List.of(OptionId.ENGAGE), guest.world.menu.selected);
            }
            tcp.assertOriginalConnections();
            System.out.printf("TCP_ENTRY_PASS players=%d maxPrepareBytes=%d nativeEngage=%d originalConnections=true%n",
                    players, maximumBytes, players);
        }
    }

    private static CoopNpcFleetSnapshot oversizedSnapshot(String fleetId) {
        var members = new ArrayList<CoopFleetSnapshot.Member>();
        String fittingFixture = "x".repeat(15_000);
        for (int i = 0; i < 84; i++) {
            members.add(new CoopFleetSnapshot.Member(fleetId + '-' + i, "lasher", "lasher_Standard",
                    "舰船" + i, "Officer", .7f, 1f, "", "", "", false, 2, "steady", "", fittingFixture));
        }
        return CoopNpcFleetSnapshot.create(fleetId, "pirates", "旗舰巡逻队", "corvus",
                500, 600, 0, 0, true, null, "", members);
    }

    private static final class BattleTcp implements AutoCloseable {
        private final String hostId;
        private final CoopNetService host;
        private final Map<String, CoopNetService> guests = new LinkedHashMap<>();
        private final Map<String, Long> hostGenerations = new HashMap<>();
        private final Map<String, Long> guestGenerations = new HashMap<>();

        BattleTcp(Fight fight) {
            hostId = fight.room.h.id();
            host = new CoopNetService(fight.guests.size());
            for (Guest guest : fight.guests) guests.put(guest.end.id(), new CoopNetService());
        }

        void connect(String sessionId) throws Exception {
            int port;
            try (var socket = ServerSocketChannel.open()) {
                socket.bind(new InetSocketAddress("127.0.0.1", 0));
                port = ((InetSocketAddress) socket.getLocalAddress()).getPort();
            }
            host.setLocalSenderId(hostId);
            host.startHost(port);
            for (var entry : guests.entrySet()) {
                var peer = entry.getValue();
                peer.setLocalSenderId(entry.getKey());
                peer.connect("127.0.0.1", port);
                toHost(entry.getKey(), CoopMessages.ping(sessionId, peer.nextSeq(), 50));
            }
            host.setExpectedSessionToken(CoopMessages.wireToken(sessionId));
            for (var entry : guests.entrySet()) {
                assertTrue(host.markPeerProven(entry.getKey()));
                entry.getValue().setExpectedSessionToken(CoopMessages.wireToken(sessionId));
                hostGenerations.put(entry.getKey(), host.peerConnectionGeneration(entry.getKey()));
                guestGenerations.put(entry.getKey(), entry.getValue().connectionGeneration());
            }
        }

        CoopMessages.Message toGuest(String id, CoopMessages.Message message) throws Exception {
            assertTrue(host.sendToPeerIfConnected(id, message), "targeted guest has a live socket");
            return await(guests.get(id), message.withSenderId(hostId));
        }

        CoopMessages.Message toHost(String id, CoopMessages.Message message) throws Exception {
            guests.get(id).send(message);
            return await(host, message.withSenderId(id));
        }

        private CoopMessages.Message await(CoopNetService receiver, CoopMessages.Message expected) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (System.nanoTime() < deadline) {
                host.beginFrame();
                host.flushOutbound();
                for (var peer : guests.values()) {
                    peer.beginFrame();
                    peer.flushOutbound();
                }
                for (CoopMessages.Message actual; (actual = receiver.pollInbound()) != null; ) {
                    if (actual.equals(expected)) return actual;
                }
                Thread.sleep(5);
            }
            throw new AssertionError("TCP didn't deliver " + expected.type() + " sequence " + expected.seq());
        }

        void assertOriginalConnections() {
            for (var peer : guests.entrySet()) {
                String id = peer.getKey();
                assertTrue(host.isPeerConnected(id));
                assertTrue(peer.getValue().isConnected());
                assertEquals(hostGenerations.get(id).longValue(), host.peerConnectionGeneration(id));
                assertEquals(guestGenerations.get(id).longValue(), peer.getValue().connectionGeneration());
            }
        }

        @Override public void close() {
            guests.values().forEach(CoopNetService::shutdown);
            host.shutdown();
        }
    }

    @Test
    void timeoutLeavesEveryoneInCampaignAndNeverTakesTheHostNativeEngage() throws Exception {
        try (var fight = new Fight(3)) {
            for (var guest : fight.guests) {
                guest.join(fight.host.offered(guest.end));
                fight.deliverReply(guest, BattleTransitionAction.ACCEPT);
            }
            Guest ready = fight.guests.get(0);
            ready.use();
            ready.screen.bridge.handle(fight.entryTo(ready.end, "PREPARE"));
            ready.drive();
            fight.host.use();
            fight.host.bridge.handle(entryFrom(ready.end, "READY"));
            Guest stalled = fight.guests.get(1);
            fight.assertNativeHeld();
            long deadline = fight.room.now.addAndGet(CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS);
            call(fight.host.bridge, "expirePendingPreEngageIfNeeded", new Class<?>[]{long.class}, deadline);
            assertEquals(CoopBattleTransition.Phase.ABORTED, fight.host.model().phase());
            assertTrue(fight.host.model().abortReason().contains(stalled.end.id()));
            assertTrue(fight.stage.menu.selected.isEmpty());
            assertNull(fight.host.current.get());
            for (Guest guest : fight.guests) {
                guest.use();
                guest.screen.bridge.handle(fight.actionTo(guest.end, BattleTransitionAction.ABORT));
                assertNull(guest.screen.current());
                assertNull(get(guest.screen.bridge, "pendingEngage"));
                assertEquals(CoopBattleTransition.Phase.ABORTED, guest.model().phase());
            }
            assertFalse(fight.room.saved.containsKey("coop.sharedRewardPools.v1"));
        }
    }

    @Test
    void missingOrClosedPreparedDialogBlocksEvenAnAuthenticatedStart() throws Exception {
        try (var fight = new Fight(2)) {
            Guest guest = fight.guests.get(0);
            guest.join(fight.host.offered(guest.end));
            fight.deliverReply(guest, BattleTransitionAction.ACCEPT);
            guest.use();
            guest.screen.bridge.handle(fight.entryTo(guest.end, "PREPARE"));
            guest.drive();
            fight.host.use();
            fight.host.bridge.handle(entryFrom(guest.end, "READY"));
            var start = fight.actionTo(guest.end, BattleTransitionAction.START);
            guest.use();
            guest.screen.current().dismiss();
            guest.screen.bridge.handle(start);
            assertEquals(CoopBattleTransition.Phase.ABORTED, guest.model().phase());
            assertTrue(guest.world.menu.selected.isEmpty());
            fight.deliverReply(guest, BattleTransitionAction.ABORT);
            assertEquals(CoopBattleTransition.Phase.ABORTED, fight.host.model().phase());
        }
    }

    @Test
    void readyFromAReplacedConnectionCannotReleaseTheHost() throws Exception {
        try (var fight = new Fight(3)) {
            for (var guest : fight.guests) {
                guest.join(fight.host.offered(guest.end));
                fight.deliverReply(guest, BattleTransitionAction.ACCEPT);
                guest.use();
                guest.screen.bridge.handle(fight.entryTo(guest.end, "PREPARE"));
                guest.drive();
            }
            Guest first = fight.guests.get(0);
            Guest second = fight.guests.get(1);
            fight.host.use();
            fight.host.bridge.handle(entryFrom(first.end, "READY"));
            fight.hostNet.generations.put(first.end.id(), 2L);
            fight.host.bridge.handle(entryFrom(second.end, "READY"));
            fight.assertNativeHeld();
            call(fight.host.bridge, "expirePendingPreEngageIfNeeded", new Class<?>[]{long.class}, fight.room.now.get());
            assertEquals(CoopBattleTransition.Phase.ABORTED, fight.host.model().phase());
            assertTrue(fight.host.model().abortReason().contains(first.end.id()));
        }
    }

    @ParameterizedTest @ValueSource(ints={2,3})
    void pursuitHoldSurvivesShortOutageButDoesNotSpendAgain(int players) throws Exception {
        try (var fight = new Fight(players)) {
            Guest g=fight.guests.get(0);
            g.join(fight.host.offered(g.end));
            set(g.screen.bridge,"inheritedPursuitEntry",g.model().transitionId());
            fight.deliverReply(g,BattleTransitionAction.ACCEPT);
            g.use();
            g.screen.bridge.handle(fight.entryTo(g.end,"PREPARE"));
            g.drive();
            assertEquals(1,entryCount(g.end,"READY"));
            g.end.net.online=false;
            g.drive();
            assertEquals(CoopBattleTransition.Phase.ACCEPTED,g.model().phase());
            fight.room.now.addAndGet(players==2?1643:4710);
            g.end.net.online=true;
            call(g.screen.bridge,"resumePursuitEntry",new Class<?>[]{});
            assertEquals(2,entryCount(g.end,"READY"));
            assertTrue(g.world.menu.selected.isEmpty());
            assertEquals(1,g.targetApplied);
            g.screen.current().dismiss();
            g.drive();
            assertEquals(CoopBattleTransition.Phase.ABORTED,g.model().phase());
        }
    }

    @Test void resumedReadyNeedsOriginalDeadlineRosterAndNewLink() throws Exception {
        try (var f=new Fight(3)) {
            for (Guest g:f.guests) {
                g.join(f.host.offered(g.end));
                f.deliverReply(g,BattleTransitionAction.ACCEPT);
                g.use();
                g.screen.bridge.handle(f.entryTo(g.end,"PREPARE"));
                g.drive();
            }
            f.host.use();
            var p=(CoopBattleEntryPreparation)get(f.host.bridge,"battleEntryPreparation");
            String a=f.room.a.id(),b=f.room.b.id();
            String old=f.entryTo(f.room.a,"PREPARE").payloadJson();
            assertTrue(p.confirmGuest(a,2030,""));
            f.hostNet.generations.put(a,2L);
            assertFalse(p.confirmGuest(a,2040,""));
            assertEquals(a,p.unavailableGuest(2040));
            assertEquals("",p.unavailableGuest(2040,true));
            assertTrue(p.confirmGuest(b,2050,""));
            assertFalse(p.allGuestsReady());
            assertTrue(p.resumeGuest(a,6750));
            assertEquals(old,f.entryTo(f.room.a,"PREPARE").payloadJson());
            assertFalse(p.allGuestsReady());
            assertFalse(p.confirmGuest(a,6800,"forged"));
            assertTrue(p.confirmGuest(a,6810,""));
            assertTrue(p.allGuestsReady());
            assertFalse(p.resumeGuest(a,6811));
            f.hostNet.generations.put(a,3L);
            long deadline=2000+CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS;
            assertFalse(p.resumeGuest(a,deadline));
            assertEquals(a,p.unavailableGuest(deadline,true));
        }
    }

    private static final class HostNet extends Net {
        final Map<String, Long> generations = new HashMap<>();

        HostNet(Net original) {
            super(original.role, original.id);
            connected.addAll(original.connected);
        }

        @Override public long peerConnectionGeneration(String id) { return generations.getOrDefault(id, 1L); }
    }

    private static final class Fight implements AutoCloseable {
        final Rig room;
        final CoopFreshPursuitInvitation297Test.Host host;
        final HostNet hostNet;
        final CoopFreshPursuitInvitation297Test.Stage stage;
        final List<Guest> guests = new ArrayList<>();

        Fight(int size) {
            room = new Rig(size);
            room.now.set(2000);
            hostNet = new HostNet(room.h.net);
            room.h.net = hostNet;
            host = new CoopFreshPursuitInvitation297Test.Host(room, size);
            host.bridge.setBattleEntryFleetSync(fleet -> snapshot(fleet.getId()), (set, time) -> false, () -> 100);
            stage = host.stage(TARGET);
            stage.page.show(OptionId.ENGAGE, OptionId.LEAVE);
            stage.wrapper.optionSelected("交战", OptionId.ENGAGE);
            for (var end : host.all.subList(1, size)) guests.add(new Guest(room, end));
        }

        void deliverReply(Guest guest, BattleTransitionAction action) {
            host.use();
            host.bridge.handle(guest.end.net.wire.stream().map(Wire::m)
                    .filter(message -> isAction(message, action)).reduce((a, b) -> b).orElseThrow());
        }

        CoopMessages.Message entryTo(End guest, String action) {
            return room.h.net.wire.stream().filter(w -> w.to().equals(guest.id())).map(Wire::m)
                    .filter(m -> isEntry(m, action)).reduce((a, b) -> b).orElseThrow();
        }

        CoopMessages.Message actionTo(End guest, BattleTransitionAction action) {
            return room.h.net.wire.stream().filter(w -> w.to().isBlank() || w.to().equals(guest.id())).map(Wire::m)
                    .filter(m -> isAction(m, action)).reduce((a, b) -> b).orElseThrow();
        }

        void assertNativeHeld() {
            host.use();
            stage.wrapper.advance(.016f);
            assertTrue(stage.menu.selected.isEmpty());
            assertEquals(0, CoopInvitationConsent294Test.actions(room.h, BattleTransitionAction.START));
        }

        @Override public void close() {
            guests.forEach(Guest::close);
            host.close();
            room.close();
        }
    }

    private static final class Guest implements AutoCloseable {
        final End end;
        final Rig room;
        final CoopInvitationConsent294Test.Screen screen;
        final CoopSameFactionConsecutive120Test.GuestWorld world;
        final SectorAPI sector;
        final CoopFleetMirrorRegistry mirrors;
        int targetApplied;

        Guest(Rig room, End end) {
            this.end = end;
            this.room = room;
            screen = new CoopInvitationConsent294Test.Screen(end, room, false);
            world = new CoopSameFactionConsecutive120Test.GuestWorld(screen, TARGET,
                    api(FactionAPI.class, (method, args) -> method.equals("getId") ? "pirates" : null));
            mirrors = new CoopFleetMirrorRegistry(() -> new CoopNpcMirror() {
                @Override public void applySnapshot(CoopNpcFleetSnapshot snapshot, double seconds) {
                    if (snapshot.coopFleetId().equals(TARGET)) targetApplied++;
                }
                @Override public void applyMotion(CoopNpcFleetMotion motion, double seconds) {}
                @Override public void dispose() {}
            }, room.now::get);
            mirrors.applySet(CoopNpcFleetSetSnapshot.create(List.of(snapshot(OTHER))), 0);
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (proxy, method, args) -> method.getName().equals("getAllLocations")
                            && !mirrors.fleetIds().contains(TARGET) ? List.of() : method.invoke(world.sector, args));
            screen.bridge.setBattleEntryFleetSync(fleet -> null, (set, time) -> {
                mirrors.upsertForBattle(set, time / 1000d);
                return true;
            }, () -> 100);
        }

        void use() { Global.setSector(sector); }

        void join(CoopMessages.Message offer) throws Exception {
            use();
            screen.bridge.handle(offer);
            call(screen.bridge, "driveJoinConsent", new Class<?>[]{SectorAPI.class}, sector);
            screen.prompts.get(0).optionSelected("加入战斗", CoopBattleJoinDialog.JOIN);
            // The engine save is external to the bridge fixture. Its completion only clears the pending request.
            ((CoopPreBattleAutosave) get(screen.bridge, "autosave")).cancel();
        }

        void drive() throws Exception {
            use();
            var types = new Class<?>[]{SectorAPI.class, long.class};
            call(screen.bridge, "drivePendingEngage", types, sector, room.now.get());
            call(screen.bridge, "driveBattleEntryReady", types, sector, room.now.get());
        }

        CoopBattleTransition model() throws Exception {
            return (CoopBattleTransition) get(screen.bridge, "sharedBattleTransition");
        }

        @Override public void close() { screen.close(); }
    }

    private static CoopNpcFleetSnapshot snapshot(String id) {
        return CoopNpcFleetSnapshot.create(id, "pirates", id.equals(TARGET) ? "Nil" : "巡逻队", "corvus",
                500, 600, 0, 0, true, null, "", List.of(new CoopFleetSnapshot.Member(id + "-ship",
                        "lasher", "lasher_Standard", "Ship", "", .7f, 1f)));
    }

    private static boolean isAction(CoopMessages.Message message, BattleTransitionAction action) {
        return message.type() == CoopMessages.Type.BATTLE_TRANSITION
                && CoopMessages.parseBattleTransition(message).action() == action;
    }

    private static boolean isEntry(CoopMessages.Message message, String action) {
        return message.type() == CoopMessages.Type.BATTLE_ENTRY
                && CoopMessages.payload(message).requiredString("action").equals(action);
    }

    private static long entryCount(End end, String action) {
        return end.net.wire.stream().map(Wire::m).filter(m -> isEntry(m, action)).count();
    }

    private static CoopMessages.Message entryFrom(End end, String action) {
        return end.net.wire.stream().map(Wire::m).filter(m -> isEntry(m, action)).findFirst().orElseThrow();
    }
}
