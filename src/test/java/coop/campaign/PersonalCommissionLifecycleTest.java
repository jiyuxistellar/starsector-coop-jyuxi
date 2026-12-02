package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.career.CareerBoard;
import coop.career.CareerChannel;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PersonalCommissionLifecycleTest {
    private final SectorAPI previousSector = Global.getSector();

    @AfterEach
    void restoreSector() {
        Global.setSector(previousSector);
    }

    @Test
    void guestStartupClearsTheSavedCommissionBeforeTheFirstPersonalPage() {
        var f = new Fixture();
        f.character.put(MemFlags.FCM_FACTION, "hegemony");
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        assertNull(f.faction(), "Fresh guest startup cannot inherit native market permission from a save");

        f.hostBroadcast.applyRemote("hegemony");
        assertNull(f.faction(), "Room-wide host commission does not fill the missing personal page");
    }

    @Test
    void guestStartupToleratesMissingCharacterMemory() {
        var sectorMemory = memory(new HashMap<>());
        var sector = proxy(SectorAPI.class, (method, args) ->
                method.equals("getMemoryWithoutUpdate") ? sectorMemory : null);

        assertDoesNotThrow(() -> CoopStoryChainGate.publish(sector, CoopConnectionRole.GUEST));
    }

    @Test
    void incomingPageCanBindBeforeTheFirstTick() {
        var f = new Fixture();
        f.character.put(MemFlags.FCM_FACTION, "hegemony");

        f.channel.handle(f.page("expired-lease", "host", "tritachyon"));
        assertNull(f.faction(), "Binding directly on receipt still clears saved permission");
        f.channel.handle(f.page("old-lease", "host", "persean"));
        assertEquals("persean", f.faction());
    }

    @Test
    void leaseRebindClearsOldPermissionAndWaitsForTheNewHostPage() {
        var f = new Fixture();
        var old = f.page("old-lease", "host", "tritachyon");
        f.channel.handle(old);
        assertEquals("tritachyon", f.faction());

        f.session.guestAcceptHandshake("campaign", "fresh-lease");
        f.channel.tick();
        assertNull(f.faction(), "A new lease cannot keep the previous page's market permission");

        f.channel.handle(old);
        f.channel.handle(f.page("fresh-lease", "other-guest", "hegemony"));
        assertNull(f.faction(), "Neither an expired lease nor a different sender can restore it");
        f.channel.handle(f.page("fresh-lease", "host", "persean"));
        assertEquals("persean", f.faction());
    }

    @Test
    void delayedHostCommissionCannotOverwriteThePersonalFaction() {
        var f = new Fixture();
        CoopStoryChainGate.publish(f.sector, CoopConnectionRole.GUEST);
        f.channel.handle(f.page("old-lease", "host", "tritachyon"));
        assertEquals("tritachyon", f.faction());

        f.hostBroadcast.applyRemote("hegemony");
        assertEquals("tritachyon", f.faction());
        f.hostBroadcast.applyRemote("");
        assertEquals("tritachyon", f.faction());

        f.channel.handle(f.page("old-lease", "host", ""));
        f.hostBroadcast.applyRemote("hegemony");
        assertNull(f.faction(), "Personal resignation cannot grant host market access");
    }

    private static final class Fixture {
        final Map<String, Object> character = new HashMap<>();
        final Map<String, Object> persistent = new HashMap<>();
        final SectorAPI sector;
        final CoopSessionState session = new CoopSessionState();
        final CareerChannel channel;
        final CoopCommissionSync hostBroadcast = new CoopCommissionSync(CoopCommissionSync.liveEngine());

        Fixture() {
            var characterMemory = memory(character);
            var sectorMemory = memory(new HashMap<>());
            var characterData = proxy(CharacterDataAPI.class, (method, args) -> switch (method) {
                case "getMemory", "getMemoryWithoutUpdate" -> characterMemory;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemory", "getMemoryWithoutUpdate" -> sectorMemory;
                case "getCharacterData" -> characterData;
                case "getPersistentData" -> persistent;
                default -> null;
            });
            Global.setSector(sector);
            session.startGuest("Guest");
            session.adoptLocalPlayerId("guest");
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("campaign", "old-lease");
            var transport = new CoopNetService() {
                @Override public CoopConnectionRole role() { return CoopConnectionRole.GUEST; }
                @Override public boolean isPeerConnected(String id) { return "host".equals(id); }
                @Override public boolean sendToPeerIfConnected(String id, CoopMessages.Message message) {
                    return "host".equals(id);
                }
            };
            channel = new CareerChannel(transport, session, () -> 2_000, () -> true, () -> sector);
        }

        String faction() {
            return (String) character.get(MemFlags.FCM_FACTION);
        }

        CoopMessages.Message page(String lease, String sender, String faction) {
            var card = CareerBoard.Card.of("commission.guest", 7, "委任", "", "guest", faction,
                    faction.isEmpty() ? "可签约" : "已签约", faction, List.of());
            List<Map<String, Object>> rows = List.of(Map.of(
                    "id", card.id(), "group", card.group(), "title", card.title(), "detail", card.detail(),
                    "owner", card.owner(), "target", card.target(), "state", card.state(),
                    "revision", card.revision(), "choices", card.choices()));
            String digest = UUID.nameUUIDFromBytes(CoopNexCommandLedger.json(rows).getBytes(StandardCharsets.UTF_8)).toString();
            String payload = CoopNexCommandLedger.json(Map.of("kind", "PAGE", "lease", "campaign|" + lease,
                    "view", digest, "cursor", 0, "total", rows.size(), "rows", rows));
            return CoopMessages.career("campaign", 1, 2_000, payload).withSenderId(sender);
        }
    }

    private static MemoryAPI memory(Map<String, Object> values) {
        return proxy(MemoryAPI.class, (method, args) -> switch (method) {
            case "set" -> values.put((String) args[0], args[1]);
            case "unset" -> values.remove(args[0]);
            case "get", "getString" -> values.get(args[0]);
            case "contains" -> values.containsKey(args[0]);
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    Object result = handler.apply(method.getName(), args);
                    return result == null ? defaultValue(method.getReturnType()) : result;
                }));
    }
}
