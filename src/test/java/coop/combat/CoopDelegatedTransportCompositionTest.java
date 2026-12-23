package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingMessageTransport;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Delegated authority and routing with a composed port, never a subclassed socket service. */
class CoopDelegatedTransportCompositionTest {
    private static final class Fixture implements AutoCloseable, CoopDelegatedBattleCoordinator.Hooks {
        final SectorAPI previous = Global.getSector();
        final Map<String, Object> saved = new LinkedHashMap<>();
        final CoopSessionState session = new CoopSessionState();
        final RecordingMessageTransport transport = new RecordingMessageTransport(CoopConnectionRole.HOST);
        final AtomicLong now = new AtomicLong(100);
        final CoopDelegatedBattleCoordinator coordinator;
        Set<String> authorized;
        int solo;

        Fixture() {
            var sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                    new Class<?>[]{SectorAPI.class}, (proxy, method, arguments) ->
                            method.getName().equals("getPersistentData") ? saved : null);
            Global.setSector(sector);
            session.startHost("Host");
            session.adoptLocalPlayerId("host");
            for (String player : List.of("authority", "support", "decliner")) {
                session.hostAcceptGuest(new CoopPlayerInfo(player, player), 3);
                session.hostAcceptHandshakeForPeer(player);
                session.peerRegistry().recordSeedLock(player, 123, "MN-123", "fingerprint");
                transport.connectedPeers.add(player);
            }
            coordinator = new CoopDelegatedBattleCoordinator(transport, session, now::get, this);
        }

        String invite() {
            assertTrue(coordinator.offer("npc", "authority", 19, "Enemy", "Corvus"));
            return CoopMessages.payload(transport.directed.get(0).message()).requiredString("battle");
        }

        void decision(String battle, String player, boolean accept) {
            coordinator.handle(new CoopMessages.Message(CoopMessages.Type.DELEGATED_BATTLE,
                    session.sessionId(), 1, now.get(),
                    new JSONObject(Map.of("action", "DECISION", "battle", battle, "accept", accept ? "1" : "0")).toString(), player));
        }

        void active(String battle) {
            decision(battle, "support", true);
            decision(battle, "decliner", false);
            action(battle, "support", CoopMessages.BattleTransitionAction.ACCEPT);
            action(battle, "authority", CoopMessages.BattleTransitionAction.START);
            action(battle, "support", CoopMessages.BattleTransitionAction.SCENE_READY);
            action(battle, "authority", CoopMessages.BattleTransitionAction.COMMIT);
        }

        void action(String battle, String player, CoopMessages.BattleTransitionAction action) {
            assertTrue(coordinator.relayControl(CoopMessages.battleTransition(session.sessionId(), 1,
                    now.get(), "st1." + battle, battle, action, "", "Enemy", "Corvus", "npc").withSenderId(player)));
        }

        @Override public boolean busy() { return false; }
        @Override public String authorize(String target, String producer, Set<String> players, String battle) {
            assertEquals("authority", producer);
            authorized = Set.copyOf(players);
            return "permit";
        }
        @Override public void solo(String target, String player, long request) { solo++; }
        @Override public void activate(CoopDelegatedBattleCoordinator.Binding binding) { fail("room host must stay in campaign"); }
        @Override public void control(CoopMessages.Message message) { fail("room host relays rather than simulates combat"); }
        @Override public void settled(String permit) { fail("invitation is not settlement"); }
        @Override public void fault(String reason) { fail(reason); }
        @Override public void close() { Global.setSector(previous); }
    }

    @Test void invitationUsesDirectedMessagesAndKeepsAuthorityWithInitiator() {
        try (var fixture = new Fixture()) {
            String battle = fixture.invite();
            assertTrue(CoopBattleIdentity.belongsTo(battle, fixture.session.sessionId(), "authority"));
            assertEquals(Set.of("authority", "support", "decliner"), fixture.transport.directed.stream()
                    .map(RecordingMessageTransport.Delivery::recipient).collect(java.util.stream.Collectors.toSet()));
            assertTrue(fixture.transport.roleRouted.isEmpty());
            assertEquals(List.of(2L, 3L, 4L), fixture.transport.directed.stream().map(d -> d.message().seq()).toList());
            assertTrue(fixture.transport.directed.stream().allMatch(d -> d.message().sentAtMillis() == 100));
            fixture.decision(battle, "support", true);
            fixture.decision(battle, "decliner", false);
            assertEquals(Set.of("authority", "support"), fixture.authorized);
            var configs = fixture.transport.directed.stream().filter(d ->
                    CoopMessages.payload(d.message()).requiredString("action").equals("CONFIG")).toList();
            assertEquals(Set.of("authority", "support"), configs.stream().map(RecordingMessageTransport.Delivery::recipient)
                    .collect(java.util.stream.Collectors.toSet()));
            for (var config : configs) {
                var payload = CoopMessages.payload(config.message());
                assertEquals("authority", payload.requiredString("authority"));
                assertEquals(Set.of("authority", "support"), Set.copyOf(CoopCombatEngineReplica.unpack(payload.requiredString("players"))));
            }
        }
    }

    @Test void acceptedSupportDisconnectCancelsTheUnconfiguredSharedSceneWithoutBroadcasting() {
        try (var fixture = new Fixture()) {
            String battle = fixture.invite();
            fixture.decision(battle, "support", true);
            fixture.transport.connectedPeers.remove("support");
            fixture.transport.directed.clear();
            fixture.decision(battle, "decliner", false);
            assertNull(fixture.authorized);
            assertEquals(0, fixture.solo);
            assertTrue(fixture.transport.directed.stream().noneMatch(d -> d.recipient().equals("support")));
            assertTrue(fixture.transport.roleRouted.isEmpty());
            var notice = fixture.transport.directed.stream().filter(d -> "authority".equals(d.recipient())).findFirst().orElseThrow();
            var fault = CoopMessages.payload(notice.message());
            assertEquals("FAULT",fault.requiredString("action"));
            assertEquals(battle,fault.requiredString("battle"));
            assertTrue(fault.requiredString("reason").contains("accepted participant disconnected"));
        }
    }

    @Test void combatInputPreservesAuthenticatedPlayerAndGoesOnlyToDelegatedAuthority() {
        try (var fixture = new Fixture()) {
            String battle = fixture.invite();
            fixture.active(battle);
            var input = new CoopCombatInputCommand(fixture.session.sessionId(), battle, "support",
                    fixture.session.peerRegistry().peerSessionId("support"), 1, 1,
                    new CoopBattleEntityId("support", "ship").wireKey(), 0, 0, 0, 1, -1, false, false, "");
            var datagram = CoopMessages.parseDatagram(CoopMessages.datagram("s", "b",
                    CoopMessages.Type.COMBAT_INPUT, 1, 1, input.encodeBody()));
            assertTrue(fixture.coordinator.relayDatagram("support", datagram));
            assertEquals(1, fixture.transport.datagrams.size());
            var delivered = fixture.transport.datagrams.get(0);
            assertEquals("authority", delivered.recipient());
            var forwarded = CoopMessages.parseDatagram(delivered.payload());
            assertEquals(CoopMessages.wireToken("host"), forwarded.senderId());
            assertEquals(input, CoopCombatInputCommand.decodeBody(forwarded.sections().get(0).body()));
        }
    }

    @Test void nonparticipantCannotMakeThePortRelayInput() {
        try (var fixture = new Fixture()) {
            String battle = fixture.invite();
            fixture.active(battle);
            var input = new CoopCombatInputCommand(fixture.session.sessionId(), battle, "decliner",
                    fixture.session.peerRegistry().peerSessionId("decliner"), 1, 1,
                    new CoopBattleEntityId("decliner", "ship").wireKey(), 0, 0, 0, 1, -1, false, false, "");
            fixture.coordinator.relayDatagram("decliner", CoopMessages.parseDatagram(
                    CoopMessages.datagram("s", "c", CoopMessages.Type.COMBAT_INPUT, 1, 1, input.encodeBody())));
            assertTrue(fixture.transport.datagrams.isEmpty());
        }
    }
}
