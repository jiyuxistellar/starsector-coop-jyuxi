package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore.Stage;
import com.fs.starfarer.api.util.Misc;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopMirrorTags;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeKallichorePatrolChoiceTest {
    private FactoryAPI oldFactory;
    private SectorAPI oldSector;
    private SettingsAPI oldSettings;
    private Fixture f;

    @BeforeEach
    void setup() {
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
        oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class, (m, a) -> "getColor".equals(m) ? Color.WHITE : null));
        f = new Fixture();
        Global.setSector(f.host);
        f.bind();
    }

    @AfterEach
    void restore() {
        Global.setFactory(oldFactory);
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test
    void marksOnlyTheActualArchiveRunnerAndUsesTheNativeReturnAssignments() {
        assertNull(f.choice("B", f.actorMirror));
        assertNull(f.choice("C", f.actorMirror));
        assertNull(f.choice("A", f.hostFleet));
        var option = f.choice("A", f.actorMirror);
        assertNotNull(option);
        assertTrue(f.begin(option));
        assertFalse(f.begin(option));
        assertTrue(NativeKallichorePatrolChoice.holds(f.host, "native-patrol"));
        assertFalse(NativeKallichorePatrolChoice.holds(f.host, "different-patrol"));
        var cost = f.transfers.pending("A").get(0);
        assertEquals(-1, cost.quantity());
        Global.setSector(f.guest);
        for (String player : List.of("host", "B", "C")) {
            assertEquals("REFUSED", f.transfers.apply(player, cost, f.localFleet));
            f.transfers.acknowledge(player, cost.id(), "APPLIED");
        }
        assertEquals("APPLIED", f.transfers.apply("A", cost, f.localFleet));
        assertEquals("APPLIED", new CareerTransfers(f.save, "room").apply("A", cost, f.localFleet));
        assertEquals(4, f.guestStats.points);
        assertEquals(0f, f.guestStats.fraction);
        assertEquals(9, f.hostStats.points);
        assertFalse(f.guestMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
        Global.setSector(f.host);
        f.advance();
        assertEquals(List.of(), f.assignments);
        assertTrue(Misc.flagHasReason(f.patrolMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaKA"));
        f.transfers.acknowledge("A", cost.id(), "APPLIED");
        f.advance();
        assertTrue(Misc.isFleetReturningToDespawn(f.patrol));
        assertFalse(Misc.flagHasReason(f.patrolMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaKA"));
        assertTrue(Misc.flagHasReason(f.patrolMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "unrelated"));
        assertFalse(Misc.flagHasReason(f.patrolMemory, MemFlags.ENTITY_MISSION_IMPORTANT, "gaKA"));
        assertEquals(List.of(FleetAssignment.GO_TO_LOCATION, FleetAssignment.ORBIT_PASSIVE,
                FleetAssignment.GO_TO_LOCATION_AND_DESPAWN), f.assignments);
        assertEquals(List.of(f.source, f.source, f.source), f.destinations);
        assertFalse(NativeKallichorePatrolChoice.holds(f.host, "native-patrol"));
        assertFalse(f.hostMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
        var flag = f.transfers.pending("A").get(0);
        assertEquals("$gaKAbluffedViaOrcusRao", flag.item());
        Global.setSector(f.guest);
        assertEquals("APPLIED", f.transfers.apply("A", flag, f.localFleet));
        f.transfers.acknowledge("A", flag.id(), "APPLIED");
        Global.setSector(f.host);
        f.advance();
        f.advance();
        assertEquals(3, f.assignments.size());
        assertTrue(f.guestMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
        assertFalse(f.hostMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
        assertTrue(f.transfers.pending("A").isEmpty());
        assertNull(f.choice("A", f.actorMirror));
    }

    @Test
    void confirmedFeeIsRefundedOnceToItsOwnerIfTheRealPatrolDiesBeforeRetreat() {
        assertTrue(f.begin(f.choice("A", f.actorMirror)));
        var cost = f.transfers.pending("A").get(0);
        Global.setSector(f.guest);
        assertEquals("APPLIED", f.transfers.apply("A", cost, f.localFleet));
        f.transfers.acknowledge("A", cost.id(), "APPLIED");
        f.patrolAlive = false;
        Global.setSector(f.host);
        f.advance();
        assertFalse(NativeKallichorePatrolChoice.holds(f.host, "native-patrol"));
        var refund = f.transfers.pending("A").get(0);
        assertEquals("STORY", refund.kind());
        assertEquals(1, refund.quantity());
        Global.setSector(f.guest);
        assertEquals("REFUSED", f.transfers.apply("B", refund, f.localFleet));
        assertEquals("APPLIED", f.transfers.apply("A", refund, f.localFleet));
        assertEquals("APPLIED", f.transfers.apply("A", refund, f.localFleet));
        assertEquals(5, f.guestStats.points);
        assertFalse(f.guestMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
        f.transfers.acknowledge("A", refund.id(), "APPLIED");
        Global.setSector(f.host);
        f.advance();
        assertFalse(NativeKallichorePatrolChoice.pending(f.host, "archive"));
        assertTrue(f.assignments.isEmpty());
    }

    @Test
    void duplicateOrNoCurrentLocalContactNeverChargesAndReleasesTheReservation() {
        assertTrue(f.begin(f.choice("A", f.actorMirror)));
        var cost = f.transfers.pending("A").get(0);
        Global.setSector(f.guest);
        f.displayed = proxy(InteractionDialogAPI.class, (m, a) -> "getInteractionTarget".equals(m) ? f.wrongMirror : null);
        assertEquals("REFUSED", f.transfers.apply("A", cost, f.localFleet));
        f.displayed = null;
        assertEquals("REFUSED", f.transfers.apply("A", cost, f.localFleet));
        f.transfers.acknowledge("A", cost.id(), "REFUSED");
        assertEquals(5, f.guestStats.points);
        assertFalse(f.guestMemory.getBoolean("$gaKAbluffedViaOrcusRao"));
        Global.setSector(f.host);
        f.advance();
        assertFalse(NativeKallichorePatrolChoice.holds(f.host, "native-patrol"));
        assertTrue(f.transfers.pending("A").isEmpty());
        assertNotNull(f.choice("A", f.actorMirror));
    }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final MemoryAPI global = memory(new HashMap<>());
        final MemoryAPI hostMemory = memory(new HashMap<>());
        final MemoryAPI guestMemory = memory(new HashMap<>());
        final MemoryAPI patrolMemory = memory(new HashMap<>());
        final MemoryAPI localPatrolMemory = memory(new HashMap<>());
        final MemoryAPI wrongMirrorMemory = memory(new HashMap<>());
        final List<FleetAssignment> assignments = new ArrayList<>();
        final List<SectorEntityToken> destinations = new ArrayList<>();
        final List<CampaignFleetAPI> currentFleets = new ArrayList<>();
        final LocationAPI location = proxy(LocationAPI.class, (m, a) -> "getFleets".equals(m) ? currentFleets : null);
        final Wallet guestStats = new Wallet(5);
        final Wallet hostStats = new Wallet(9);
        final CargoAPI cargo = proxy(CargoAPI.class, (m, a) -> null);
        final FleetDataAPI data = proxy(FleetDataAPI.class, (m, a) -> null);
        final CampaignFleetAPI actorMirror = actor("actor-mirror", memory(new HashMap<>()), 50f);
        final CampaignFleetAPI hostFleet = actor("host", hostMemory, 15f);
        final CampaignFleetAPI localFleet = actor("guest", guestMemory, 50f);
        final CampaignFleetAPI localPatrol = actor("mirror:1", localPatrolMemory, 0f);
        final CampaignFleetAPI wrongMirror = actor("mirror:2", wrongMirrorMemory, 10f);
        final FleetAssignmentDataAPI intercept = proxy(FleetAssignmentDataAPI.class, (m, a) -> switch (m) {
            case "getAssignment" -> FleetAssignment.INTERCEPT;
            case "getTarget" -> actorMirror;
            default -> null;
        });
        boolean patrolAlive = true;
        final CampaignFleetAPI patrol = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
            case "getId" -> "native-patrol";
            case "isAlive" -> patrolAlive;
            case "getLocation" -> new Vector2f();
            case "getContainingLocation" -> location;
            case "getMemoryWithoutUpdate" -> patrolMemory;
            case "getCurrentAssignment" -> assignments.isEmpty() ? intercept : null;
            case "clearAssignments" -> { assignments.clear(); destinations.clear(); yield null; }
            case "addAssignment" -> { assignments.add((FleetAssignment) a[0]); destinations.add((SectorEntityToken) a[1]); yield null; }
            default -> null;
        });
        final SectorEntityToken source = proxy(SectorEntityToken.class, (m, a) -> null);
        final MarketAPI market = proxy(MarketAPI.class, (m, a) -> switch (m) {
            case "getName" -> "native source";
            case "getPrimaryEntity" -> source;
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class, (m, a) -> "getMarket".equals(m) ? market : null);
        InteractionDialogAPI displayed;
        final CampaignUIAPI guestUI = proxy(CampaignUIAPI.class, (m, a) -> "getCurrentInteractionDialog".equals(m) ? displayed : null);
        final SectorAPI host = sector(hostFleet, hostMemory, hostStats, null);
        final SectorAPI guest = sector(localFleet, guestMemory, guestStats, guestUI);
        final GAKallichore mission = new GAKallichore();
        final CareerTransfers transfers = new CareerTransfers(save, "room");

        void bind() {
            currentFleets.addAll(List.of(localFleet, localPatrol, wrongMirror));
            localPatrolMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "native-patrol");
            wrongMirrorMemory.set(CoopMirrorTags.NPC_MIRROR_TAG, "another-patrol");
            patrolMemory.set("$gaKA_patrol", true);
            patrolMemory.set(CoopKallichorePatrol.OWNER, "A");
            patrolMemory.set(MemFlags.MEMORY_KEY_SOURCE_MARKET, "stock-source");
            Misc.setFlagWithReason(patrolMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "gaKA", true, -1f);
            Misc.setFlagWithReason(patrolMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "unrelated", true, -1f);
            Misc.setFlagWithReason(patrolMemory, MemFlags.ENTITY_MISSION_IMPORTANT, "gaKA", true, -1f);
            global.set("$gaKA_ref", mission);
            mission.makeImportant(patrol, null, Stage.RETURN_TO_ACADEMY);
            mission.setCurrentStage(Stage.RETURN_TO_ACADEMY, null, null);
        }

        String choice(String owner, CampaignFleetAPI fleet) { return NativeKallichorePatrolChoice.choice(host, mission, fleet, owner); }
        boolean begin(String option) { return NativeKallichorePatrolChoice.begin(host, mission, "archive", actorMirror, "A", option, transfers); }
        void advance() { NativeKallichorePatrolChoice.advance(host, mission, "archive", new CareerTransfers(save, "room")); }

        CampaignFleetAPI actor(String id, MemoryAPI memory, float x) {
            return proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getId" -> id;
                case "isAlive", "isVisibleToPlayerFleet" -> true;
                case "getLocation" -> new Vector2f(x, 0f);
                case "getContainingLocation" -> location;
                case "getMemoryWithoutUpdate" -> memory;
                case "getFleetData" -> data;
                case "getCargo" -> cargo;
                default -> null;
            });
        }

        SectorAPI sector(CampaignFleetAPI local, MemoryAPI personal, Wallet wallet, CampaignUIAPI ui) {
            return proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getPlayerMemoryWithoutUpdate" -> personal;
                case "getPlayerFleet" -> local;
                case "getPlayerStats" -> wallet.stats;
                case "getCampaignUI" -> ui;
                case "getEconomy" -> economy;
                default -> null;
            });
        }
    }

    private static final class Wallet {
        int points;
        float fraction = -1f;
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (m, a) -> switch (m) {
            case "isPlayerStats" -> true;
            case "getStoryPoints" -> points;
            case "spendStoryPoints" -> { points -= (Integer) a[0]; fraction = (Float) a[4]; yield null; }
            case "addStoryPoints" -> { points += (Integer) a[0]; yield null; }
            default -> null;
        });
        Wallet(int points) { this.points = points; }
    }

    private static MemoryAPI memory(Map<String, Object> fields) {
        return proxy(MemoryAPI.class, (m, a) -> switch (m) {
            case "set" -> { fields.put((String) a[0], a[1]); yield null; }
            case "unset" -> { fields.remove(a[0]); yield null; }
            case "get", "getString" -> fields.get(a[0]);
            case "contains" -> fields.containsKey(a[0]);
            case "getBoolean" -> Boolean.TRUE.equals(fields.get(a[0]));
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            var result = values.apply(method.getName(), args);
            return result == null ? ProxyDefaults.defaultValue(method.getReturnType()) : result;
        }));
    }
}
