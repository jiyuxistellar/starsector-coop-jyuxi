package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.characters.AdminData;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.events.OfficerManagerEvent;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import com.fs.starfarer.campaign.rules.Memory;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;

import static coop.testing.ProxyDefaults.defaultValue;
import static coop.testing.TestSessions.activeHostSession;
import static coop.testing.TestSessions.sequencedIds;
import static org.junit.jupiter.api.Assertions.*;

class CoopMarketOfficerRefreshTest {
    private static final String MARKET = "officer-market";

    @AfterEach
    void clearGlobals() {
        Global.setFactory(null);
        Global.setSector(null);
        Global.setSettings(null);
    }

    @Test
    void guestFirstDockUsesTheHostNativeRollAndCooldown() {
        var host = new World(CoopConnectionRole.HOST, "host");
        var guest = new World(CoopConnectionRole.GUEST, "guest");
        guest.manager.reportPlayerOpenedMarket(guest.market);
        assertEquals(List.of("guest-1"), guest.hireableIds());
        assertTrue(host.hireableIds().isEmpty());

        dock(host, guest);
        assertEquals(List.of("host-1"), guest.hireableIds());
        assertEquals(host.hireableIds(), guest.hireableIds());
        var candidate = guest.manager.getOfficer("host-1");
        assertSame(guest.manager, candidate.person.getMemoryWithoutUpdate().get("$ome_eventRef"));
        assertTrue(candidate.timeRemaining >= 60f && candidate.timeRemaining < 120f);

        host.use();
        host.manager.reportPlayerOpenedMarket(host.market);
        host.answerDock();
        host.advanceDays(29);
        assertEquals(List.of("host-1"), stock(host.answerDock()).stream()
                .map(CoopMarketSync.StockItem::itemId).toList());
        assertEquals(1, host.generated);

        host.advanceDays(32);
        assertTrue(stock(host.answerDock()).stream().anyMatch(item -> item.itemId().equals("host-2")));
    }

    @Test
    void nativeBanAndEmptyRollAreRespectedAndTradeOnlyRequestsDoNotRoll() {
        var host = new World(CoopConnectionRole.HOST, "host");
        host.request(Submarkets.SUBMARKET_OPEN);
        assertEquals(0, host.generated);
        host.noOfficers = true;
        assertTrue(stock(host.answerDock()).isEmpty());
        host.noOfficers = false;
        host.officerChance = 0f;
        assertTrue(stock(host.answerDock()).isEmpty());
        host.officerChance = 1f;
        assertTrue(stock(host.answerDock()).isEmpty(), "An empty roll also spends the native cooldown");
        host.advanceDays(61);
        assertEquals(List.of("host-1"), stock(host.answerDock()).stream()
                .map(CoopMarketSync.StockItem::itemId).toList());
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void localExpiryDoesNotDeleteTheHostCandidate(int seats) {
        var host = new World(CoopConnectionRole.HOST, "host");
        host.manager.addAvailable(host.listing("expiring"));
        var guests = new ArrayList<World>();
        for (int seat = 1; seat < seats; seat++) {
            var guest = new World(CoopConnectionRole.GUEST, "guest-" + seat);
            dock(host, guest);
            assertNotNull(guest.manager.getOfficer("expiring"));
            guests.add(guest);
        }

        var first = guests.get(0);
        first.use();
        first.manager.getOfficer("expiring").timeRemaining = 0.1f;
        first.advanceDays(4);
        assertNull(first.manager.getOfficer("expiring"));
        first.replicator.onPlayerClosedMarket(first.market);

        host.use();
        for (var claim : first.claims()) host.replicator.handle(claim.withSenderId(first.playerId));
        assertNotNull(host.manager.getOfficer("expiring"), "An expiry on a guest must not spend the host listing");
        assertTrue(first.claims().isEmpty());
        for (var guest : guests.subList(1, guests.size())) {
            guest.use();
            guest.replicator.onPlayerClosedMarket(guest.market);
            assertNotNull(guest.manager.getOfficer("expiring"));
            assertTrue(guest.claims().isEmpty());
        }
    }

    @Test
    void onlyActualLocalOfficerMercenaryAndAdminHiresAreReportedOnce() {
        var host = new World(CoopConnectionRole.HOST, "host");
        host.manager.addAvailable(host.listing("officer"));
        var mercenary = host.listing("mercenary");
        Misc.setMercenary(mercenary.person, true);
        host.manager.addAvailable(mercenary);
        host.manager.addAvailableAdmin(host.listing("admin"));
        host.manager.addAvailable(host.listing("remote"));
        var guest = new World(CoopConnectionRole.GUEST, "guest");
        dock(host, guest);

        guest.recruitOfficer("officer");
        guest.recruitOfficer("mercenary");
        var admin = guest.manager.getAdmin("admin");
        guest.manager.removeAvailable(admin);
        guest.admins.add(new AdminData(admin.person));
        host.use();
        host.manager.removeAvailable(host.manager.getOfficer("remote"));
        guest.use();
        guest.replicator.handle(CoopMessages.marketTxn("session-a", 77L, 5000L, MARKET,
                Submarkets.SUBMARKET_OPEN, "OFFICER", "remote", 1, 0f, "other-guest")
                .withSenderId("host-player"));
        guest.replicator.onPlayerClosedMarket(guest.market);
        guest.replicator.onPlayerClosedMarket(guest.market);

        assertEquals(List.of("OFFICER:officer", "MERC:mercenary", "ADMIN:admin"), guest.claims().stream()
                .map(CoopMessages::payload)
                .map(payload -> payload.requiredString("kind") + ":" + payload.requiredString("itemId")).toList());
        host.use();
        for (var claim : guest.claims()) host.replicator.handle(claim.withSenderId(guest.playerId));
        assertEquals(List.of("host-1"), host.hireableIds());
        assertTrue(host.officers.isEmpty() && host.admins.isEmpty());
    }

    private static void dock(World host, World guest) {
        guest.use();
        guest.replicator.onPlayerOpenedMarket(guest.market, false);
        var request = guest.net.lastOfType(CoopMessages.Type.MARKET_OPEN);
        host.use();
        host.replicator.handle(request.withSenderId(guest.playerId));
        var snapshot = host.net.lastOfType(CoopMessages.Type.MARKET_SNAPSHOT);
        guest.use();
        guest.replicator.handle(snapshot.withSenderId("host-player"));
    }

    private static List<CoopMarketSync.StockItem> stock(CoopMessages.Message snapshot) {
        return CoopMarketSync.decodeStock(CoopMessages.requiredPayloadString(snapshot, "stock"));
    }

    /** Real RC8 roll, timeout, prune and registration. The character factory and market provide test data. */
    private static final class World {
        final List<PersonAPI> directoryPeople = new ArrayList<>();
        final List<OfficerDataAPI> officers = new ArrayList<>();
        final List<AdminData> admins = new ArrayList<>();
        final SectorAPI sector;
        final MarketAPI market;
        final OfficerManagerEvent manager;
        final RecordingNetService net;
        final CoopCampaignReplicator replicator;
        final String playerId;
        final FactoryAPI factory = api(FactoryAPI.class, (method, args) ->
                method.equals("createPerson") ? person("") : null);
        float officerChance = 1f;
        boolean noOfficers;
        int generated;

        World(CoopConnectionRole role, String idPrefix) {
            var portraits = new WeightedRandomPicker<String>();
            portraits.add("portrait");
            var faction = api(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "independent";
                case "getPortraits" -> portraits;
                default -> null;
            });
            var dynamic = api(DynamicStatsAPI.class, (method, args) -> {
                if (!method.equals("getMod")) return null;
                var stat = new StatBonus();
                if ("officer_prob".equals(args[0])) stat.modifyFlat("chance", officerChance);
                return stat;
            });
            var stats = api(MutableMarketStatsAPI.class, (method, args) -> method.equals("getDynamic") ? dynamic : null);
            var commDirectory = api(CommDirectoryAPI.class, (method, args) -> switch (method) {
                case "getEntriesCopy" -> directoryPeople.stream().map(person -> api(CommDirectoryEntryAPI.class,
                        (name, unused) -> switch (name) {
                            case "getType" -> CommDirectoryEntryAPI.EntryType.PERSON;
                            case "getEntryData" -> person;
                            default -> null;
                        })).toList();
                case "addPerson" -> { directoryPeople.add((PersonAPI) args[0]); yield "added"; }
                case "removePerson" -> { directoryPeople.remove(args[0]); yield null; }
                default -> null;
            });
            var cargo = api(CargoAPI.class, (method, args) -> method.equals("getStacksCopy") ? List.of() : null);
            var submarket = api(SubmarketAPI.class, (method, args) -> switch (method) {
                case "getCargo", "getCargoNullOk" -> cargo;
                default -> null;
            });
            market = api(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> MARKET;
                case "getCommDirectory" -> commDirectory;
                case "getFaction" -> faction;
                case "isInEconomy" -> true;
                case "hasTag" -> noOfficers && "market_no_officer_spawn".equals(args[0]);
                case "getStats" -> stats;
                case "hasSubmarket" -> Submarkets.SUBMARKET_OPEN.equals(args[0]);
                case "getSubmarket" -> Submarkets.SUBMARKET_OPEN.equals(args[0]) ? submarket : null;
                default -> null;
            });
            var economy = api(EconomyAPI.class, (method, args) -> method.equals("getMarket")
                    && MARKET.equals(args[0]) ? market : null);
            var clock = api(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "getCycle" -> 206;
                case "getMonth" -> 3;
                case "convertToDays" -> args[0];
                default -> null;
            });
            var data = api(FleetDataAPI.class, (method, args) -> method.equals("getOfficersCopy") ? List.copyOf(officers) : null);
            var fleet = api(CampaignFleetAPI.class, (method, args) -> method.equals("getFleetData") ? data : null);
            var character = api(CharacterDataAPI.class, (method, args) -> method.equals("getAdmins") ? admins : null);
            var player = person(idPrefix + "-player");
            var listeners = ApiProxies.listenerManager(new ArrayList<>());
            var scripts = new ArrayList<OfficerManagerEvent>();
            sector = api(SectorAPI.class, (method, args) -> switch (method) {
                case "getEconomy" -> economy;
                case "getScripts" -> scripts;
                case "getClock" -> clock;
                case "getPlayerPerson" -> player;
                case "getPlayerFleet" -> fleet;
                case "getCharacterData" -> character;
                case "getListenerManager" -> listeners;
                default -> null;
            });
            use();
            manager = new OfficerManagerEvent() {
                @Override
                protected AvailableOfficer createOfficer(boolean mercenary, MarketAPI market, Random random) {
                    return listing(idPrefix + "-" + ++generated);
                }
            };
            scripts.add(manager);
            net = new RecordingNetService(role);
            var session = role == CoopConnectionRole.HOST ? activeHostSession() : guestSession(idPrefix + "-player");
            playerId = session.localPlayerId();
            replicator = new CoopCampaignReplicator(net, session, () -> 5000L);
        }

        void use() {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setSector(sector);
            Global.setFactory(factory);
        }

        OfficerManagerEvent.AvailableOfficer listing(String id) {
            var listing = new OfficerManagerEvent.AvailableOfficer(person(id), MARKET, 1000, 500);
            listing.timeRemaining = 90f;
            return listing;
        }

        void recruitOfficer(String id) {
            var listing = manager.getOfficer(id);
            manager.removeAvailable(listing);
            officers.add(api(OfficerDataAPI.class, (method, args) -> method.equals("getPerson") ? listing.person : null));
        }

        void advanceDays(int days) {
            for (int day = 0; day < days; day++) manager.advance(1f);
        }

        List<String> hireableIds() {
            return directoryPeople.stream().map(PersonAPI::getId).toList();
        }

        List<CoopMessages.Message> claims() {
            return net.sent.stream().filter(message -> message.type() == CoopMessages.Type.MARKET_TXN).toList();
        }

        void request(String submarket) {
            replicator.handle(CoopMessages.marketOpen("session-a", 5L, 5000L, MARKET, submarket,
                    "guest-player").withSenderId("guest-player"));
        }

        CoopMessages.Message answerDock() {
            request(CoopMessages.SUBMARKET_ALL);
            return net.lastOfType(CoopMessages.Type.MARKET_SNAPSHOT);
        }
    }

    private static CoopSessionState guestSession(String playerId) {
        var session = new CoopSessionState(sequencedIds(playerId));
        session.startGuest(playerId);
        session.guestAcceptLobby("lobby-a", new CoopPlayerInfo("host-player", "Host"));
        session.guestAcceptHandshake("session-a");
        session.recordSeedLock(123L, "seed-a", "fingerprint-a");
        return session;
    }

    private static PersonAPI person(String id) {
        var fields = new HashMap<String, Object>();
        fields.put("Id", id);
        fields.put("Name", new FullName("Test", "Officer", FullName.Gender.MALE));
        var memory = new Memory();
        return api(PersonAPI.class, (method, args) -> {
            if (method.equals("getMemoryWithoutUpdate")) return memory;
            if (method.equals("getGender")) return FullName.Gender.MALE;
            if (method.startsWith("get")) return fields.get(method.substring(3));
            if (method.startsWith("set")) fields.put(method.substring(3), args[0]);
            return null;
        });
    }

    private static <T> T api(Class<T> type, BiFunction<String, Object[], Object> fn) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "toString" -> type.getSimpleName();
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> {
                        Object result = fn.apply(method.getName(), args);
                        yield result == null ? defaultValue(method.getReturnType()) : result;
                    }
                }));
    }
}
