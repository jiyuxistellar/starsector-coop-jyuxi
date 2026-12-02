package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.net.CoopJson;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.RecordingMessageTransport;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

/** Real saved-request retry behavior using only a composed message port. */
class CoopMessageTransportCompositionTest {
    private static final class Fixture {
        final CoopSessionState session = new CoopSessionState();
        final RecordingMessageTransport transport = new RecordingMessageTransport(CoopConnectionRole.GUEST);
        final Map<String, Object> data = new LinkedHashMap<>();
        final AtomicLong now = new AtomicLong(1234);
        final SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (proxy, method, arguments) ->
                        method.getName().equals("getPersistentData") ? data : null);
        final CoopNexCommandChannel channel;

        Fixture() {
            session.startGuest("Guest");
            session.adoptLocalPlayerId("guest");
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("session", "lease-1");
            session.recordSeedLock(123, "MN-123", "fingerprint");
            data.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "campaign");
            data.put(CoopNexCommandChannel.PENDING, json(Map.of("request-1", "offer-1")));
            transport.connectedPeers.add("host");
            channel = new CoopNexCommandChannel(transport, session, now::get, () -> true,
                    () -> sector, () -> true, (current, saved) -> new CoopNexNativeCommands(() -> current, saved));
        }

        List<RecordingMessageTransport.Delivery> requests() {
            return transport.directed.stream().filter(delivery ->
                    CoopMessages.payload(delivery.message()).requiredString("kind").equals("REQUEST")).toList();
        }
    }

    @Test void savedRequestUsesHostOnlyRoutingAndExistingSequenceLeaseAndClock() {
        var fixture = new Fixture();
        fixture.channel.tick();
        var deliveries = fixture.transport.directed;
        assertEquals(2, deliveries.size(), "event acknowledgement and pending request share the same transport");
        assertTrue(deliveries.stream().allMatch(delivery -> delivery.recipient().equals("host")));
        assertTrue(fixture.transport.roleRouted.isEmpty(), "directed application retries must not broadcast");
        assertEquals(List.of(1L, 2L), deliveries.stream().map(delivery -> delivery.message().seq()).toList());
        var request = fixture.requests().get(0).message();
        assertEquals(CoopMessages.Type.NEX_COMMAND, request.type());
        assertEquals("session", request.sessionId());
        assertEquals(1234, request.sentAtMillis());
        var body = CoopJson.parseObject(CoopMessages.payload(request).requiredString("body"));
        assertEquals("session:lease-1", body.get("lease"));
        assertEquals("request-1", body.get("id"));
        assertEquals("offer-1", body.get("offer"));
    }

    @Test void disconnectedHostDoesNotFallbackToAnotherPeerOrConsumePendingRequest() {
        var fixture = new Fixture();
        fixture.transport.connectedPeers.clear();
        fixture.transport.connectedPeers.add("unrelated-player");
        fixture.channel.tick();
        assertTrue(fixture.transport.directed.isEmpty());
        assertTrue(fixture.transport.roleRouted.isEmpty());
        assertEquals(Map.of("request-1", "offer-1"), CoopJson.parseObject((String) fixture.data.get(CoopNexCommandChannel.PENDING)));
        fixture.transport.connectedPeers.add("host");
        fixture.now.addAndGet(3001);
        fixture.channel.tick();
        assertEquals(1, fixture.requests().size());
        assertEquals("host", fixture.requests().get(0).recipient());
        assertEquals(2, fixture.requests().get(0).message().seq(), "no offline retry allocated a sequence");
    }

    @Test void reconnectRetriesOriginalRequestUnderFreshLeaseWithoutRestampingIdentity() {
        var fixture = new Fixture();
        fixture.channel.tick();
        fixture.session.guestAcceptHandshake("session", "lease-2");
        fixture.now.addAndGet(1);
        fixture.channel.tick();
        var requests = fixture.requests();
        assertEquals(2, requests.size());
        var first = CoopJson.parseObject(CoopMessages.payload(requests.get(0).message()).requiredString("body"));
        var second = CoopJson.parseObject(CoopMessages.payload(requests.get(1).message()).requiredString("body"));
        assertEquals(first.get("id"), second.get("id"));
        assertEquals("session:lease-2", second.get("lease"));
        assertTrue(requests.get(1).message().seq() > requests.get(0).message().seq());
        assertEquals(0, fixture.channel.receipts().size(), "sending a request is not applying an award");
    }

    @Test void newCampaignArchivesPendingRequestsInsteadOfSendingThemIntoAnotherSave() {
        var fixture = new Fixture();
        fixture.channel.tick();
        fixture.transport.directed.clear();
        fixture.data.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "other-campaign");
        fixture.now.addAndGet(3001);
        fixture.channel.tick();
        assertTrue(fixture.requests().isEmpty());
        assertEquals(Map.of(), CoopJson.parseObject((String) fixture.data.get(CoopNexCommandChannel.PENDING)));
        assertTrue(fixture.data.containsKey("coop.nex.archivedPending.v1"));
    }
}
