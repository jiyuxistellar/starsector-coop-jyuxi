package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.impl.campaign.events.nearby.DistressCallNormalAssignmentAI;
import com.fs.starfarer.api.impl.campaign.events.nearby.DistressCallPirateAmbushTrapAssignmentAI;
import com.fs.starfarer.api.impl.campaign.events.nearby.NearbyEventsEvent;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.misc.DistressCallIntel;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.campaign.rules.Memory;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopNearbyDistressTest {
    private static final String ACTIVE = "$distress";
    private static final String EVENT = "$ne_eventRef";
    private final SectorAPI prevSector = Global.getSector();
    private final SettingsAPI prevSettings = Global.getSettings();

    @BeforeEach void setUp() {
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
            case "getFloat" -> "distressCallFuelCost".equals(args[0]) ? 150f : 3f;
            case "getColor" -> Color.WHITE;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        Global.setSector(prevSector);
        Global.setSettings(prevSettings);
    }

    @Test void twoGuestsSeeSameQuoteAndOnlyTheRescuerPaysAndReceivesNativeRate() {
        var world = new Region();
        var a = new Fleet("A", world.system);
        var b = new Fleet("B", world.system);
        var tanker = new Fleet("tanker", world.system);
        var room = new World(world, new HashMap<>(), a);
        tanker.state.set(EVENT, new NearbyEventsEvent());
        tanker.state.set(ACTIVE, true);
        assertTrue(stockQuote(tanker));
        assertEquals(10f, tanker.state.getFloat("$distressFuel"));
        assertEquals(1500f, tanker.state.getFloat("$distressCredits"));

        var copyA = new Fleet("a-mirror", world.system);
        var copyB = new Fleet("b-mirror", world.system);
        String state = CoopNearbyDistress.snapshot(tanker.fleet);
        var packet = CoopMessages.npcFleetSet("room", 1, 1, 1, "", Map.of(), Map.of("tanker", state));
        assertEquals(Map.of("tanker", state), CoopMessages.decodePayload(packet).get("nearbyDistress"));
        for (var mirror : List.of(copyA, copyB)) {
            mirror.state.set(CoopMirrorTags.NPC_MIRROR_TAG, "tanker");
            CoopNearbyDistress.project(mirror.fleet, "tanker", state);
            assertTrue(stockQuote(mirror));
            assertEquals(1500f, mirror.state.getFloat("$distressCredits"));
        }

        assertFalse(room.rescue.request("B", b.fleet, request("dstrDeny")).startsWith("正在"));
        assertTrue(room.ledger.pending("B").isEmpty());
        assertTrue(tanker.state.getBoolean(ACTIVE));
        var choice = CoopNearbyDistress.outgoing(copyA.dialog, a.fleet, "dstrSell");
        assertEquals("tanker", choice.get("fleet"));
        assertTrue(room.rescue.request("A", a.fleet, choice).startsWith("正在"));
        assertFalse(room.rescue.request("B", b.fleet, request("dstrSell")).startsWith("正在"));
        assertTrue(CoopNearbyDistress.reserved(tanker.fleet));
        assertTrue(tanker.state.getBoolean(ACTIVE));
        assertEquals(1, room.ledger.pending("A").size());
        assertTrue(room.ledger.pending("B").isEmpty());

        var aWorld = new World(world, new HashMap<>(), a);
        settle(room, aWorld, "A");
        // Reconstruct the host coordination after the carried proof has crossed the save boundary.
        var resumed = new World(world, new HashMap<>(room.save), a);
        resumed.rescue.advance();
        assertFalse(tanker.state.getBoolean(ACTIVE));
        assertFalse(CoopNearbyDistress.reserved(tanker.fleet));
        var nativeAI = new DistressCallNormalAssignmentAI(tanker.fleet, world.system, world.point);
        nativeAI.advance(0f);
        assertTrue(tanker.state.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
        assertEquals(1, resumed.ledger.pending("A").size());
        settle(resumed, aWorld, "A");
        resumed.sectorIsCurrent();
        resumed.rescue.advance();
        assertEquals(15f, a.fuel);
        assertEquals(3500f, a.wallet.get());
        assertEquals(25f, b.fuel);
        assertEquals(2000f, b.wallet.get());
        assertFalse(resumed.rescue.request("B", b.fleet, request("dstrSell")).startsWith("正在"));
        CoopNearbyDistress.project(copyA.fleet, "tanker", null);
        CoopNearbyDistress.project(copyB.fleet, "tanker", null);
        assertFalse(copyA.state.getBoolean(ACTIVE));
        assertFalse(copyB.state.getBoolean(ACTIVE));
    }

    @Test void failedFuelDebitLeavesTheCallOpenAndExpiredTankerRefundsOnlyOriginalFuel() {
        var world = new Region();
        var a = new Fleet("A", world.system);
        var b = new Fleet("B", world.system);
        var tanker = new Fleet("tanker", world.system);
        var room = new World(world, new HashMap<>(), a);
        tanker.state.set(EVENT, new NearbyEventsEvent());
        tanker.state.set(ACTIVE, true);
        assertTrue(room.rescue.request("A", a.fleet, request("dstrSell")).startsWith("正在"));
        a.fuel = 3;
        var aWorld = new World(world, new HashMap<>(), a);
        settle(room, aWorld, "A");
        room.sectorIsCurrent();
        room.rescue.advance();
        assertFalse(CoopNearbyDistress.reserved(tanker.fleet));
        assertTrue(tanker.state.getBoolean(ACTIVE));
        assertEquals(3f, a.fuel);
        assertTrue(room.rescue.request("B", b.fleet, request("dstrSell")).startsWith("正在"));
        var bWorld = new World(world, new HashMap<>(), b);
        settle(room, bWorld, "B");
        assertEquals(15f, b.fuel);
        tanker.state.unset(ACTIVE);
        room.sectorIsCurrent();
        room.rescue.advance();
        settle(room, bWorld, "B");
        assertEquals(25f, b.fuel);
        assertEquals(2000f, b.wallet.get());
        assertEquals(2000f, a.wallet.get());
    }

    @Test void theTwoGuestsReadOneActualSignalAndNativeAmbushAndCoercionDoNotPay() {
        var region = new Region();
        var a = new Fleet("A", region.system);
        var b = new Fleet("B", region.system);
        var room = new World(region, new HashMap<>(), a);
        var event = new NativeRoutes();
        event.normalAndAmbush(region.system);
        var routes = RouteManager.getInstance().getRoutesForSource("dcd_" + event.getId());
        assertTrue(routes.size() >= 2 && routes.size() <= 4);
        assertEquals(NearbyEventsEvent.DistressEventType.NORMAL, ((NearbyEventsEvent.NESpawnData) routes.get(0).getCustom()).type);
        for (var route : routes.subList(1, routes.size())) {
            var payload = (NearbyEventsEvent.NESpawnData) route.getCustom();
            assertEquals(NearbyEventsEvent.DistressEventType.PIRATE_AMBUSH, payload.type);
            assertSame(region.point, payload.jumpPoint);
            assertSame(region.system, payload.location);
        }
        var signal = new DistressCallIntel(region.system);
        signal.setPlayerVisibleTimestamp(400L);
        room.intel.add(signal);
        var bulletin = CoopNearbyDistress.signals(room.sector, a.fleet);
        assertEquals(Map.of(CoopNearbyDistress.SIGNALS, Map.of("region", 400L)), bulletin);
        var viewA = new World(region, new HashMap<>(), a);
        CoopNearbyDistress.applySignals(viewA.sector, bulletin);
        CoopNearbyDistress.applySignals(viewA.sector, bulletin);
        assertEquals(1, viewA.intel.size());
        var viewB = new World(region, new HashMap<>(), b);
        CoopNearbyDistress.applySignals(viewB.sector, bulletin);
        assertEquals(1, viewB.intel.size());

        var pirate = new Fleet("pirate", region.system);
        new DistressCallPirateAmbushTrapAssignmentAI(pirate.fleet, region.system, region.point);
        assertEquals(List.of(FleetAssignment.ORBIT_AGGRESSIVE), pirate.assignments);
        assertNull(CoopNearbyDistress.snapshot(pirate.fleet));
        var coercive = new Fleet("tanker", region.system);
        coercive.state.set(EVENT, new NearbyEventsEvent());
        coercive.state.set(ACTIVE, true);
        coercive.state.set("$distressTurnHostile", true);
        room.sectorIsCurrent();
        assertTrue(room.rescue.request("B", b.fleet, request("dstrDefiant")).contains("敌对"));
        assertTrue(coercive.state.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
        assertFalse(coercive.state.getBoolean(ACTIVE));
        assertTrue(room.ledger.pending("A").isEmpty());
        assertTrue(room.ledger.pending("B").isEmpty());
        assertEquals(2000f, b.wallet.get());
    }

    private static boolean stockQuote(Fleet fleet) {
        return ((NearbyEventsEvent) fleet.state.get(EVENT)).callEvent("native", fleet.dialog,
                List.of(new Misc.Token("initDistress", Misc.TokenType.LITERAL)), Map.of("entity", fleet.state));
    }

    private static Map<String, Object> request(String option) {
        return Map.of("fleet", "tanker", "fuel", 10, "crew", 0, "option", option);
    }

    private static void settle(World authority, World owner, String id) {
        owner.sectorIsCurrent();
        for (var effect : authority.ledger.pending(id)) {
            String ticket = (String) authority.ledger.transport(effect).get("assetAuthority");
            String result = owner.ledger.applyHosted(id, effect, ticket, owner.player.fleet);
            if (!"APPLIED".equals(result)) authority.ledger.acknowledge(id, effect.id(), result);
            else {
                assertEquals("APPLIED", owner.ledger.applyHosted(id, effect, ticket, owner.player.fleet));
                var proof = CareerAssetCheckpoint.validate(CareerAssetCheckpoint.portable(owner.sector, id), id);
                assertEquals(1, authority.ledger.acceptCheckpoint(id, proof));
            }
        }
    }

    private static final class NativeRoutes extends NearbyEventsEvent {
        void normalAndAmbush(StarSystemAPI system) {
            generateDistressCallNormal(system);
            generateDistressCallAmbush(system);
        }
    }

    private static final class Region {
        final StarSystemAPI system;
        final JumpPointAPI point;
        final List<CampaignFleetAPI> fleets = new ArrayList<>();

        Region() {
            StarSystemAPI[] slot = new StarSystemAPI[1];
            var center = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getStarSystem", "getContainingLocation" -> slot[0];
                default -> null;
            });
            point = proxy(JumpPointAPI.class, (method, args) -> switch (method) {
                case "getLocation" -> new Vector2f(150f, 0f);
                case "getContainingLocation", "getStarSystem" -> slot[0];
                default -> null;
            });
            system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getLocation" -> new Vector2f();
                case "getId" -> "region";
                case "getNameWithLowercaseType" -> "research system";
                case "getCenter", "createToken" -> center;
                case "getFleets" -> fleets;
                case "getJumpPoints" -> List.of(point);
                default -> null;
            });
            slot[0] = system;
        }
    }

    private static final class World {
        final Map<String, Object> save;
        final Fleet player;
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final CareerTransfers ledger;
        final CoopNearbyDistress rescue;
        final SectorAPI sector;

        World(Region region, Map<String, Object> save, Fleet player) {
            this.save = save;
            this.player = player;
            var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "convertToDays" -> args[0];
                case "getTimestamp" -> 400L;
                default -> null;
            });
            var manager = proxy(IntelManagerAPI.class, (method, args) -> switch (method) {
                case "getIntel" -> intel;
                case "addIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                default -> null;
            });
            var hyper = proxy(LocationAPI.class, (method, args) ->
                    "createToken".equals(method) ? region.point : null);
            var sectorMemory = memory(new HashMap<>());
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> sectorMemory;
                case "getPlayerFleet" -> player.fleet;
                case "getPersistentData" -> save;
                case "getAllLocations" -> List.of(region.system);
                case "getHyperspace" -> hyper;
                case "getIntelManager" -> manager;
                case "getClock" -> clock;
                default -> null;
            });
            sectorIsCurrent();
            ledger = new CareerTransfers(save, player.id);
            rescue = new CoopNearbyDistress(sector, ledger);
        }

        void sectorIsCurrent() {
            Global.setSector(sector);
        }
    }

    private static final class Fleet {
        final String id;
        float fuel = 25f;
        float crew;
        final MutableValue wallet = new MutableValue(2000f);
        final MemoryAPI state = new Memory();
        final List<FleetAssignment> assignments = new ArrayList<>();
        final CampaignFleetAPI fleet;
        final InteractionDialogAPI dialog;

        Fleet(String id, StarSystemAPI system) {
            this.id = id;
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "independent";
                case "getColor" -> Color.WHITE;
                default -> null;
            });
            var logistics = proxy(FleetLogisticsAPI.class, (method, args) -> null);
            var fleetData = proxy(FleetDataAPI.class, (method, args) -> switch (method) {
                case "getMembersListCopy" -> List.of();
                case "getMinCrew" -> 30f;
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                case "getFuel" -> fuel;
                case "getCrew" -> (int) crew;
                case "getFreeCrewSpace" -> 40 - (int) crew;
                case "getCredits" -> wallet;
                case "getCommodityQuantity" -> Commodities.FUEL.equals(args[0]) ? fuel : crew;
                case "removeCommodity", "addCommodity" -> {
                    float change = ((Number) args[1]).floatValue() * ("addCommodity".equals(method) ? 1 : -1);
                    if (Commodities.FUEL.equals(args[0])) fuel += change;
                    else crew += change;
                    yield null;
                }
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "isAlive" -> true;
                case "getFaction" -> faction;
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getMemoryWithoutUpdate" -> state;
                case "getCargo" -> cargo;
                case "getLogistics" -> logistics;
                case "getFleetData" -> fleetData;
                case "addAssignment" -> { assignments.add((FleetAssignment) args[0]); yield null; }
                default -> null;
            });
            system.getFleets().add(fleet);
            var text = proxy(TextPanelAPI.class, (method, args) -> null);
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> fleet;
                case "getTextPanel" -> text;
                default -> null;
            });
        }
    }
}
