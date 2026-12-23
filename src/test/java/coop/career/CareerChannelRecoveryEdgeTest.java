package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.IntelUIAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import coop.career.fixtures.CareerEngineFixture;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.net.CoopOutboundDiscardListener;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CareerChannelRecoveryEdgeTest {
    private final com.fs.starfarer.api.SettingsAPI oldSettings=com.fs.starfarer.api.Global.getSettings();
    @org.junit.jupiter.api.BeforeEach void settings(){
        com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }
    @org.junit.jupiter.api.AfterEach void restoreSettings(){com.fs.starfarer.api.Global.setSettings(oldSettings);}

    @Test
    void newerCampaignInSameSectorDoesNotReceiveOldPendingAction() {
        var guest = new Guest();
        var oldCard = card("old-room");
        guest.page(List.of(oldCard), 0, List.of(oldCard));
        guest.channel.request(oldCard, oldCard.choices().get(0));
        assertEquals("old-room", guest.net.last("ACT").get("id"));

        guest.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "new-campaign-id");
        guest.session.guestAcceptHandshake("new-session", "new-lease");
        guest.net.writes.clear();
        guest.channel.tick();
        assertTrue(guest.net.has("SYNC"));
        assertFalse(guest.net.has("ACT"), "an old campaign operation reached the replacement room");

        guest.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "first-campaign-id");
        guest.session.guestAcceptHandshake("return-session", "return-lease");
        guest.net.writes.clear();
        guest.channel.tick();
        assertEquals("old-room", guest.net.last("ACT").get("id"));
    }

    @Test
    void rejectedFinalPageDoesNotWedgeThePreviouslyCompleteView() {
        var guest = new Guest();
        var oldCard = card("old");
        guest.page(List.of(oldCard), 0, List.of(oldCard));
        var newView = new ArrayList<CareerBoard.Card>();
        for (int index = 0; index < 11; index++) newView.add(card("new-" + index));
        guest.page(newView, 0, newView.subList(0, 10));
        guest.page(newView, 10, List.of(card("wrong-tail")));
        assertEquals(List.of(oldCard), guest.channel.cards());

        guest.net.writes.clear();
        guest.now += 2_000;
        guest.channel.tick();
        assertEquals(0L, guest.net.last("SYNC").get("cursor"),
                "digest failure should refresh from page zero");
        guest.page(newView, 0, newView.subList(0, 10));
        guest.page(newView, 10, newView.subList(10, 11));
        assertEquals(newView, guest.channel.cards());
    }

    @Test
    void redrawingThePendingIntelDoesNotSubmitAndOldButtonsKeepTheirOriginalRevision() {
        var guest = new Guest();
        var oldCard = card("shared");
        guest.page(List.of(oldCard), 0, List.of(oldCard));
        var intel = CoopCareerIntel.attach(guest.sector, guest.channel);
        var buttons = new HashMap<String, Object>();
        var tooltip = proxy(TooltipMakerAPI.class, (method, args) -> {
            if (method.equals("addButton")) buttons.put((String) args[0], args[1]);
            return null;
        });
        var position = proxy(PositionAPI.class, (method, args) -> null);
        var panel = proxy(CustomPanelAPI.class, (method, args) -> switch (method) {
            case "createUIElement" -> tooltip;
            case "addUIElement" -> position;
            default -> null;
        });
        var ui = proxy(IntelUIAPI.class, (method, args) -> null);
        guest.net.writes.clear();
        String saved = CoopNexCommandLedger.json(guest.save);
        intel.createLargeDescription(panel, 720, 580);
        Object once = buttons.get("Take");
        assertNotNull(once);
        intel.buttonPressConfirmed("filter", ui);
        intel.createLargeDescription(panel, 720, 580);
        assertEquals(once, buttons.get("Take"));
        assertTrue(guest.net.writes.isEmpty());
        assertEquals(saved, CoopNexCommandLedger.json(guest.save));

        var changed = CareerBoard.Card.of(oldCard.id(), 1, "Academy", "new stage", "", "", "Active", "new", oldCard.choices());
        guest.page(List.of(changed), 0, List.of(changed));
        intel.buttonPressConfirmed(once, ui);
        var sent = guest.net.last("ACT");
        assertEquals(oldCard.revision(), sent.get("revision"));
        var host = new CareerBoard(new HashMap<>(), new CareerBoard.Actions() {
            @Override public List<CareerBoard.Card> view(String player) { return List.of(changed); }
            @Override public String execute(String player, CareerBoard.Card card, String option) {
                throw new AssertionError("stale operation reached native code");
            }
        });
        assertEquals("可用操作已变化，请刷新", host.apply("guest", (String) sent.get("request"),
                (String) sent.get("id"), (String) sent.get("revision"), (String) sent.get("choice")));
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> cb) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = cb.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }

    private static CareerBoard.Card card(String id) {
        return CareerBoard.Card.of(id, 1, "Academy", "", "", "", "Active", id,
                List.of(new CareerBoard.Choice("TAKE", "Take")));
    }

    private static final class Guest {
        final CoopSessionState session = new CoopSessionState();
        final Map<String, Object> save = new HashMap<>();
        final SectorAPI sector = CareerEngineFixture.sector(save, new ArrayList<>());
        final RecordingTransport net = new RecordingTransport();
        final CareerChannel channel;
        long now = 10_000;

        Guest() {
            save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "first-campaign-id");
            session.startGuest("Guest");
            session.adoptLocalPlayerId("guest");
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("first-session", "first-lease");
            session.recordSeedLock(1, "seed", "fingerprint");
            session.releaseLobby();
            channel = new CareerChannel(net, session, () -> now, () -> true, () -> sector);
        }

        void page(List<CareerBoard.Card> complete, int start, List<CareerBoard.Card> rows) {
            String version = CareerBoard.hash(CoopNexCommandLedger.json(complete.stream()
                    .map(CareerBoard.Card::wire).toList()));
            var body = Map.of("kind", "PAGE", "lease", session.sessionId() + "|" + session.peerSessionId(),
                    "view", version, "cursor", start, "total", complete.size(),
                    "rows", rows.stream().map(CareerBoard.Card::wire).toList());
            channel.handle(CoopMessages.career(session.sessionId(), net.nextSeq(), now,
                    CoopNexCommandLedger.json(body)).withSenderId("host"));
        }
    }

    static final class RecordingTransport implements CoopMessageTransport {
        final List<Map<String, Object>> writes = new ArrayList<>();
        long seq;

        @Override public CoopConnectionRole role() { return CoopConnectionRole.GUEST; }
        @Override public boolean isConnected() { return true; }
        @Override public boolean isPeerConnected(String id) { return id.equals("host"); }
        @Override public int peerCapacity() { return 1; }
        @Override public long nextSeq() { return ++seq; }
        @Override public void send(CoopMessages.Message message) { throw new AssertionError("nondirected send"); }
        @Override public void sendTo(String id, CoopMessages.Message message) {
            throw new AssertionError("fallback send");
        }
        @Override public boolean sendDatagramToPeerIfConnected(String id, String payload) {
            throw new AssertionError("unexpected UDP");
        }
        @Override public void setOutboundDiscardListener(CoopOutboundDiscardListener callback) { }
        @Override public boolean sendToPeerIfConnected(String id, CoopMessages.Message message) {
            assertEquals("host", id);
            writes.add(CoopJson.parseObject(message.payloadJson()));
            return true;
        }
        boolean has(String kind) {
            return writes.stream().anyMatch(row -> kind.equals(row.get("kind")));
        }
        Map<String, Object> last(String kind) {
            return writes.stream().filter(row -> kind.equals(row.get("kind"))).reduce((a, b) -> b).orElseThrow();
        }
    }
}
