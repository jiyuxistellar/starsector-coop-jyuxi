package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.PerseanLeagueBlockade;
import com.fs.starfarer.api.impl.campaign.intel.inspection.HegemonyInspectionIntel;
import com.fs.starfarer.api.impl.campaign.intel.raid.BaseRaidStage;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import exerelin.campaign.intel.Nex_PunitiveExpeditionIntel;
import exerelin.campaign.intel.hostileactivity.NexHostileActivityEventIntel;
import exerelin.campaign.intel.hostileactivity.PoliceRaidFGI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CrisisInterceptionsTest {
    private SectorAPI previous;
    private SettingsAPI previousSettings;

    @BeforeEach void rememberSector() {
        previous = Global.getSector();
        previousSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
    }
    @AfterEach void restoreSector() {
        Global.setSector(previous);
        Global.setSettings(previousSettings);
    }

    @Test void realInspectionOffersOnlyItsExactVisibleLiveFleetToTheNearbyActor() throws Exception {
        var f = new Fixture();
        var raid = f.addNativeRaid("known", "convoy", 100f);
        var hidden = f.addNativeRaid("unknown", "hidden", 90f);
        hidden.fleet.seen = false;
        var far = new Fleet(f.location, "third-player", "", 1_000f);
        var view = Map.<String, com.fs.starfarer.api.campaign.comm.IntelInfoPlugin>of("raid-a", raid.intel, "raid-b", hidden.intel);
        var owner = CrisisInterceptions.cards(f.sector, f.player.api, "A", view);
        assertEquals(1, owner.size());
        assertEquals("convoy", owner.get(0).target());
        assertEquals("A", owner.get(0).owner());
        assertTrue(CrisisInterceptions.cards(f.sector, far.api, "C", view).isEmpty());

        // Putting a different native spawner under the initially recognized source cannot turn it into this raid.
        var invalid = f.routes.addRoute("known", null, 5L, new RouteManager.OptionalFleetData(), hidden.intel, null);
        field(RouteManager.RouteData.class, invalid, "activeFleet", hidden.fleet.api);
        hidden.fleet.seen = true;
        assertEquals(List.of("convoy"), CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("raid-a", raid.intel))
                .stream().map(CareerBoard.Card::target).toList());
        var oldTarget = raid.intel.getTarget();
        f.markets.put(oldTarget.getId(), hidden.intel.getTarget());
        assertTrue(CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("raid-a", raid.intel)).isEmpty());
        f.markets.put(oldTarget.getId(), oldTarget);
        f.routes.getRoute("known", raid.fleet.api).setCustom(BaseRaidStage.STRAGGLER);
        assertTrue(CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("raid-a", raid.intel)).isEmpty());
        assertEquals(8, NativeCareerMissions.group(PerseanLeagueBlockade.class.getName()));
    }

    @Test void installedNexCrisisTypesAreMirroredAndPoliceContactRequiresItsPlayerTargetFlag() throws Exception {
        assertEquals(8, NativeCareerMissions.group(NexHostileActivityEventIntel.class.getName()));
        assertEquals(8, NativeCareerMissions.group(Nex_PunitiveExpeditionIntel.class.getName()));
        assertEquals(8, NativeCareerMissions.group(PoliceRaidFGI.class.getName()));
        var f = new Fixture();
        var expedition = new PoliceRaidFGI(null);
        var params = new GenericRaidFGI.GenericRaidParams(new Random(4L), true);
        var nativeRaid = new FGRaidAction(params.raidParams, 15f);
        field(GenericRaidFGI.class, expedition, "params", params);
        field(GenericRaidFGI.class, expedition, "raidAction", nativeRaid);
        expedition.addAction(nativeRaid, GenericRaidFGI.PAYLOAD_ACTION);
        var patrol = new Fleet(f.location, "nex-police", "", 90f);
        var passerby = new Fleet(f.location, "other", "", 90f);
        expedition.getFleets().add(patrol.api);
        f.fleets.addAll(List.of(patrol.api, passerby.api));
        var contacts = CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("police", expedition));
        assertEquals(List.of("nex-police"), contacts.stream().map(CareerBoard.Card::target).toList());

        params.playerTargeted = false;
        assertTrue(CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("police", expedition)).isEmpty());
    }

    @Test void authenticatedGuestOpensExactlyOneNativeDialogOnlyAfterLeavingIntel() throws Exception {
        var f = new Fixture();
        var raid = f.addNativeRaid("route", "convoy", 100f);
        var card = CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("raid", raid.intel)).get(0);
        f.fleets.remove(raid.fleet.api);
        var mirror = new Fleet(f.location, "local-id", "convoy", 100f);
        var unrelated = new Fleet(f.location, "convoy", "", 105f);
        f.fleets.addAll(List.of(mirror.api, unrelated.api));
        f.tab = CoreUITabId.INTEL;
        var guest = new Guest(f);
        guest.page(card);
        guest.channel.request(card, card.choices().get(0));
        guest.channel.tick();
        assertTrue(f.contacts.isEmpty());
        assertFalse(guest.outgoing.contains("ACT"));

        f.tab = null;
        guest.now += 2_000;
        guest.channel.tick();
        guest.channel.tick();
        assertEquals(List.of(mirror.api), f.contacts);
        assertFalse(guest.outgoing.contains("ACT"), "opening a contact does not execute a host-side battle option");
    }

    @Test void actionExpiresAfterMoveAwayAndAfterLeaseChangeAndCannotUseAnotherOwnerCard() throws Exception {
        var f = new Fixture();
        var raid = f.addNativeRaid("route", "convoy", 100f);
        var a = CrisisInterceptions.cards(f.sector, f.player.api, "A", Map.of("raid", raid.intel)).get(0);
        var b = CrisisInterceptions.cards(f.sector, f.player.api, "B", Map.of("raid", raid.intel)).get(0);
        f.fleets.remove(raid.fleet.api);
        var mirror = new Fleet(f.location, "local-id", "convoy", 100f);
        f.fleets.add(mirror.api);
        var guest = new Guest(f);
        guest.page(b);
        guest.channel.request(b, b.choices().get(0));
        guest.channel.tick();
        assertTrue(f.contacts.isEmpty());

        guest.page(a);
        guest.channel.request(a, a.choices().get(0));
        mirror.x = 900f;
        guest.channel.tick();
        assertTrue(f.contacts.isEmpty());

        mirror.x = 100f;
        guest.channel.request(a, a.choices().get(0));
        guest.session.guestAcceptHandshake("new-session", "new-lease");
        guest.now += 2_000;
        guest.channel.tick();
        assertTrue(f.contacts.isEmpty());
        assertFalse(guest.outgoing.contains("ACT"));
    }

    private record NativeRaid(HegemonyInspectionIntel intel, Fleet fleet) {}

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, MarketAPI> markets = new LinkedHashMap<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>(), contacts = new ArrayList<>();
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? fleets : null);
        final Fleet player = new Fleet(location, "player", "", 0f);
        final RouteManager routes = new RouteManager();
        CoreUITabId tab;
        final SectorAPI sector;

        Fixture() {
            fleets.add(player.api);
            var manager = proxy(IntelManagerAPI.class, (name, args) -> name.equals("getIntel") ? List.of() : null);
            var economy = proxy(EconomyAPI.class, (name, args) -> name.equals("getMarket") ? markets.get(args[0]) : null);
            var memory = ApiProxies.memory(new HashMap<>(Map.of(RouteManager.KEY, routes)));
            var clock = proxy(CampaignClockAPI.class, (name, args) -> name.equals("getTimestamp") ? 0L : null);
            var ui = proxy(CampaignUIAPI.class, (name, args) -> switch (name) {
                case "getCurrentCoreTab" -> tab;
                case "showInteractionDialog" -> {
                    assertEquals(1, args.length, "only the native one-argument plugin selection path may open the contact");
                    contacts.add((CampaignFleetAPI) args[0]);
                    yield true;
                }
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> player.api;
                case "getIntelManager" -> manager;
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> memory;
                case "getClock" -> clock;
                case "getEconomy" -> economy;
                case "getCampaignUI" -> ui;
                case "getPersistentData" -> saved;
                default -> null;
            });
            Global.setSector(sector);
        }

        NativeRaid addNativeRaid(String source, String fleetId, float x) throws Exception {
            var access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            var inspection = (HegemonyInspectionIntel) ((sun.misc.Unsafe) access.get(null)).allocateInstance(HegemonyInspectionIntel.class);
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId" -> source + "-colony";
                case "isInEconomy", "isPlayerOwned" -> true;
                default -> null;
            });
            markets.put(market.getId(), market);
            field(HegemonyInspectionIntel.class, inspection, "target", market);
            field(RaidIntel.class, inspection, "failStage", -1);
            field(RaidIntel.class, inspection, "sid", source);
            var route = routes.addRoute(source, null, 1L, new RouteManager.OptionalFleetData(), inspection, null);
            var fleet = new Fleet(location, fleetId, "", x);
            fleets.add(fleet.api);
            field(RouteManager.RouteData.class, route, "activeFleet", fleet.api);
            return new NativeRaid(inspection, fleet);
        }
    }

    private static final class Fleet {
        final CampaignFleetAPI api;
        float x;
        boolean seen = true;

        Fleet(LocationAPI location, String id, String localMirrorOf, float x) {
            this.x = x;
            var memory = proxy(MemoryAPI.class, (name, args) -> name.equals("getString") && CoopMirrorTags.NPC_MIRROR_TAG.equals(args[0]) ? localMirrorOf : null);
            api = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "isVisibleToPlayerFleet" -> seen;
                case "isDespawning", "isStationMode", "isInHyperspaceTransition" -> false;
                case "isPlayerFleet" -> id.equals("player");
                case "getVisibilityLevelTo" -> seen ? VisibilityLevel.COMPOSITION_DETAILS : VisibilityLevel.NONE;
                case "getId", "getName" -> id;
                case "getLocation" -> new Vector2f(this.x, 0f);
                case "getRadius" -> 45f;
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
        }
    }

    private static final class Guest {
        final CoopSessionState session = new CoopSessionState();
        final List<String> outgoing = new ArrayList<>();
        final CareerChannel channel;
        long now = 10_000, seq;

        Guest(Fixture f) {
            session.startGuest("A");
            session.adoptLocalPlayerId("A");
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("first-session", "first-lease");
            session.recordSeedLock(1, "seed", "fingerprint");
            var network = proxy(CoopMessageTransport.class, (name, args) -> switch (name) {
                case "role" -> CoopConnectionRole.GUEST;
                case "isConnected", "isPeerConnected" -> true;
                case "sendToPeerIfConnected" -> {
                    outgoing.add((String) CoopJson.parseObject(((CoopMessages.Message) args[1]).payloadJson()).get("kind"));
                    yield true;
                }
                case "nextSeq" -> ++seq;
                default -> null;
            });
            channel = new CareerChannel(network, session, () -> now, () -> true, () -> f.sector);
        }

        void page(CareerBoard.Card card) {
            List<Object> rows = List.of(card.wire());
            var page = Map.of("kind", "PAGE", "lease", session.sessionId() + "|" + session.peerSessionId(),
                    "view", CareerBoard.hash(CoopNexCommandLedger.json(rows)), "cursor", 0, "total", 1, "rows", rows);
            channel.handle(CoopMessages.career(session.sessionId(), ++seq, now,
                    CoopNexCommandLedger.json(page)).withSenderId("host"));
            assertEquals(List.of(card), channel.cards());
        }
    }

    private static void field(Class<?> kind, Object instance, String name, Object value) throws Exception {
        var field = kind.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> implementation) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(instance);
                    case "equals" -> instance == args[0];
                    default -> {
                        Object value = implementation.apply(method.getName(), args);
                        yield value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
                    }
                }));
    }
}
