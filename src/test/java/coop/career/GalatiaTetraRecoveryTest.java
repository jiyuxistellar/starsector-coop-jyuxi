package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel.TutorialMissionStage;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialLeashAssignmentAI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.combat.CoopNpcThreatWatcher;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class GalatiaTetraRecoveryTest {
    private final SectorAPI previousSector = Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void setUp() {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        CoopGuestMirrorHandle.clear();
        CoopGuestSnapshotStore.clear();
    }

    @AfterEach void clear() {
        Global.setSettings(previousSettings);
        Global.setSector(previousSector);
        CoopGuestMirrorHandle.clear();
        CoopGuestSnapshotStore.clear();
    }

    @Test void oneOriginalFrigateAndOneOriginalDestroyerCanBeSplitBetweenTheGuests() throws Exception {
        var authority = scene();
        var replica = scene();
        var wolf = wreck(authority, "host-wolf", 200, "wolf_Assault");
        var hammerhead = wreck(authority, "host-hammerhead", 450, "hammerhead_Balanced");
        var localWolf = wreck(replica, "guest-a-wolf", 200, "wolf_Assault");
        var localHammerhead = wreck(replica, "guest-a-hammerhead", 450, "hammerhead_Balanced");
        var similar = wreck(authority, "custom-wolf", 240, "wolf_Assault");
        assertNull(GalatiaTetraRecovery.key(authority.sector, similar));
        assertEquals(SharedWreckSalvage.key(authority.sector, wolf), SharedWreckSalvage.key(replica.sector, localWolf));
        assertEquals(SharedWreckSalvage.key(authority.sector, hammerhead), SharedWreckSalvage.key(replica.sector, localHammerhead));
        assertNotEquals(wolf.getId(), localWolf.getId());
        Global.setSector(authority.sector);
        var fleetA = authority.fleet(0);
        var fleetB = authority.fleet(0);
        CoopGuestMirrorHandle.publish("A", fleetA);
        CoopGuestMirrorHandle.publish("B", fleetB);
        var journal = new CareerTransfers(authority.save, "H");
        var tutorial = new SharedGalatiaTutorial(authority.sector, "H", journal);
        CareerBoard.table(authority.save, "sharedGalatia").put("tetraProof", "1");

        var claimA = attempt(authority, wolf);
        assertEquals("GRANTED", operate(authority, "A", fleetA, claimA, "CLAIM"));
        assertEquals("DENIED", operate(authority, "B", fleetB, attempt(authority, wolf), "CLAIM"));
        assertEquals("AUTHORIZED", operate(authority, "A", fleetA, claimA, "BEGIN"));
        assertEquals("WAIT", operate(authority, "A", fleetA, claimA, "DONE"));
        publish("A", "unrelated-wolf");
        assertEquals("WAIT", operate(authority, "A", fleetA, claimA, "DONE"));
        publish("A", "coop_tetra_200");
        assertEquals("DONE", operate(authority, "A", fleetA, claimA, "DONE"));
        assertEquals(1, GalatiaTetraRecovery.recovered(authority.sector));
        assertTrue(wolf.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertTrue(tutorial.card("A").choices().isEmpty());

        var abandoned = attempt(authority, hammerhead);
        assertEquals("GRANTED", operate(authority, "A", fleetA, abandoned, "CLAIM"));
        assertEquals("AUTHORIZED", operate(authority, "A", fleetA, abandoned, "BEGIN"));
        assertEquals("CANCELLED", operate(authority, "A", fleetA, abandoned, "CANCEL"));
        var claimB = attempt(authority, hammerhead);
        assertEquals("GRANTED", operate(authority, "B", fleetB, claimB, "CLAIM"));
        assertEquals("AUTHORIZED", operate(authority, "B", fleetB, claimB, "BEGIN"));
        publish("B", "coop_tetra_450");
        assertTrue(CoopGuestSnapshotStore.writeInto(authority.save));
        CoopGuestSnapshotStore.clear();
        SharedWreckSalvage.reconcileAuthority(authority.sector, "H", 100);
        assertEquals("DONE", operate(authority, "B", fleetB, claimB, "DONE"));
        assertEquals(2, GalatiaTetraRecovery.recovered(authority.sector));
        assertEquals("DENIED", operate(authority, "A", fleetA, abandoned, "DONE"));

        var restored = new SharedGalatiaTutorial(authority.sector, "H", new CareerTransfers(authority.save, "H"));
        var row = restored.card("B");
        assertEquals(List.of("RECOVERED"), row.choices().stream().map(CareerBoard.Choice::id).toList());
        assertEquals("已提交本人完成的教程步骤", restored.execute("B", row, "RECOVERED"));
        assertNotEquals("已提交本人完成的教程步骤", restored.execute("A", row, "RECOVERED"));
        assertEquals("RECOVERED_SHIPS", authority.flags.get(TutorialMissionIntel.TUT_STAGE));
        Global.setSector(replica.sector);
        new SharedGalatiaTutorial(replica.sector, "H", new CareerTransfers(replica.save, "B"))
                .apply("B", restored.snapshot());
        assertTrue(localWolf.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertTrue(localHammerhead.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertFalse(similar.hasTag(Tags.FADING_OUT_AND_EXPIRING));
    }

    @Test void originalDockyardRepairsAndSuppliesOnlyTheParticipantWhoRequestsThem() throws Exception {
        var authority = scene();
        var first = scene();
        var second = scene();
        var fit = new Fitting(second);
        var untouched = new Fitting(first);
        authority.phase(TutorialMissionStage.RECOVERED_SHIPS);
        CoopGuestMirrorHandle.publish("A", authority.fleet(0));
        CoopGuestMirrorHandle.publish("B", authority.fleet(0));
        var journal = new CareerTransfers(authority.save, "H");
        var tutorial = new SharedGalatiaTutorial(authority.sector, "H", journal);
        Global.setSector(authority.sector);
        assertEquals("已提交本人完成的教程步骤", tutorial.execute("B", tutorial.card("B"), "STABILIZE_ORDER"));
        assertEquals("GO_STABILIZE", authority.flags.get(TutorialMissionIntel.TUT_STAGE));
        var grant = journal.pending("B").get(0);
        assertTrue(journal.pending("A").isEmpty());
        Global.setSector(first.sector);
        assertEquals("REFUSED", new CareerTransfers(first.save, "A").apply("A", grant, untouched.fleet));
        Global.setSector(second.sector);
        assertEquals("APPLIED", new CareerTransfers(second.save, "B").apply("B", grant, fit.fleet));
        assertEquals("APPLIED", new CareerTransfers(second.save, "B").apply("B", grant, fit.fleet));
        assertTrue(fit.unlocked);
        assertEquals(1f, fit.hull);
        assertEquals(.8f, fit.cr, .00001f);
        assertFalse(fit.mothballed);
        assertEquals(1, fit.weapons);
        assertEquals(100, fit.supplies);
        assertEquals(Map.of("broadsword_wing", 1, "piranha_wing", 1), fit.fighters);
        assertFalse(untouched.unlocked);
        assertEquals(.25f, untouched.hull);
        assertEquals(0, untouched.supplies);
    }

    @Test void theOriginalJumpPointGuardHandsOffContactToTheGuestInThatSystem() {
        var fleets = new ArrayList<CampaignFleetAPI>();
        var galatia = proxy(StarSystemAPI.class, (name, args) -> "getFleets".equals(name) ? fleets : null);
        var outside = proxy(StarSystemAPI.class, (name, args) -> "getFleets".equals(name) ? List.of() : null);
        var exactPoint = proxy(SectorEntityToken.class, (name, args) ->
                "getId".equals(name) ? "galatia_jump_point_alpha" : null);
        var faction = proxy(FactionAPI.class, (name, args) -> "getId".equals(name) ? Factions.PIRATES : null);
        var assignments = new ArrayList<SectorEntityToken>();
        var hostile = proxy(CampaignFleetAIAPI.class, (name, args) -> switch (name) {
            case "isHostileTo" -> true;
            case "pickEncounterOption" -> CampaignFleetAIAPI.EncounterOption.ENGAGE;
            default -> null;
        });
        var guard = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId" -> "native-rogue-miner";
            case "getName" -> "Rogue Miner";
            case "getAI" -> hostile;
            case "getFaction" -> faction;
            case "isAlive" -> true;
            case "getFleetPoints" -> 15;
            case "getLocation" -> new Vector2f(30, 0);
            case "getContainingLocation" -> galatia;
            case "addAssignment" -> {
                assertEquals(FleetAssignment.ORBIT_AGGRESSIVE, args[0]);
                assignments.add((SectorEntityToken) args[1]);
                yield null;
            }
            default -> null;
        });
        new TutorialLeashAssignmentAI(guard, galatia, exactPoint);
        assertEquals(List.of(exactPoint), assignments);
        fleets.add(guard);
        CoopGuestMirrorHandle.publish("guest-player", contactFleet(galatia));
        CoopGuestMirrorHandle.publish("away-player", contactFleet(outside));
        var sector = proxy(SectorAPI.class, (name, args) -> null);
        var net = new RecordingNetService(CoopConnectionRole.HOST, 2);
        net.connectedPeerIds.addAll(List.of("guest-player", "away-player"));
        var session = TestSessions.activeHostSession();
        var away = new CoopNpcThreatWatcher(net, session, () -> 100, time -> true);
        away.scopePlayer("away-player");
        away.tick(sector, 1_000, false);
        assertTrue(net.sent.isEmpty());
        var local = new CoopNpcThreatWatcher(net, session, () -> 100, time -> true);
        local.scopePlayer("guest-player");
        local.tick(sector, 1_000, false);
        var wire = net.lastOfType(CoopMessages.Type.ENGAGE_GUEST);
        assertEquals("native-rogue-miner", CoopMessages.payload(wire).requiredString("coopFleetId"));
        assertEquals(List.of(wire), net.strictRoutes.get("guest-player"));
        assertFalse(net.strictRoutes.containsKey("away-player"));
    }

    private static CampaignFleetAPI contactFleet(StarSystemAPI system) {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> system;
            case "getLocation" -> new Vector2f();
            case "isAlive", "isTransponderOn" -> true;
            case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_AND_FACTION_DETAILS;
            default -> null;
        });
    }

    private static SharedGalatiaTutorialTest.World scene() throws Exception {
        var world = new SharedGalatiaTutorialTest.World();
        world.phase(TutorialMissionStage.GO_RECOVER_SHIPS);
        return world;
    }

    private static SectorEntityToken wreck(SharedGalatiaTutorialTest.World world, String id, int radius, String variant) {
        Global.setSector(world.sector);
        var ship = new ShipRecoverySpecial.PerShipData(variant, ShipRecoverySpecial.ShipCondition.BATTERED, 0f);
        var data = new DerelictShipEntityPlugin.DerelictShipData(ship, false);
        var plugin = new DerelictShipEntityPlugin() {
            @Override public DerelictShipData getData() { return data; }
        };
        var tags = new HashSet<>(List.of(Tags.SALVAGEABLE));
        var flags = memory(new HashMap<>());
        var wreck = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getOrbitFocus" -> world.sites.get("tetra");
            case "getCircularOrbitRadius" -> (float) radius;
            case "getContainingLocation" -> world.system;
            case "getCustomEntityType" -> Entities.WRECK;
            case "getCustomPlugin" -> plugin;
            case "getMemoryWithoutUpdate" -> flags;
            case "getLocation" -> new Vector2f();
            case "isAlive" -> true;
            case "hasTag" -> tags.contains(args[0]);
            case "addTag" -> { tags.add((String) args[0]); yield null; }
            default -> null;
        });
        var recovery = new ShipRecoverySpecial.ShipRecoverySpecialData(null);
        recovery.ships.add(ship);
        Misc.setSalvageSpecial(wreck, recovery);
        world.sites.put(id, wreck);
        return wreck;
    }

    private static SharedWreckSalvage.Attempt attempt(SharedGalatiaTutorialTest.World world, SectorEntityToken wreck) {
        return new SharedWreckSalvage.Attempt(SharedWreckSalvage.key(world.sector, wreck),
                UUID.randomUUID().toString(), GalatiaTetraRecovery.RECOVER);
    }

    private static String operate(SharedGalatiaTutorialTest.World world, String actor, CampaignFleetAPI fleet,
                                  SharedWreckSalvage.Attempt attempt, String verb) {
        return SharedWreckSalvage.arbitrate(world.sector, actor, fleet, attempt, verb, 1);
    }

    private static void publish(String player, String member) {
        var ship = new CoopGuestSnapshot.Ship();
        ship.setFleetMemberId(member);
        var snapshot = new CoopGuestSnapshot();
        snapshot.setSessionId("galatia");
        snapshot.setPlayerId(player);
        snapshot.setShips(List.of(ship));
        CoopGuestSnapshotStore.publish(player, CoopGuestSnapshot.decodeBody(snapshot.encodeBody()));
    }

    private static final class Fitting {
        final Map<String, Integer> fighters = new HashMap<>();
        final CampaignFleetAPI fleet;
        boolean unlocked;
        boolean mothballed = true;
        int supplies;
        int weapons;
        float hull = .25f;
        float cr = .30f;

        Fitting(SharedGalatiaTutorialTest.World world) {
            var slot = proxy(WeaponSlotAPI.class, (name, args) -> switch (name) {
                case "getWeaponType" -> WeaponAPI.WeaponType.BALLISTIC;
                case "getSlotSize" -> WeaponAPI.WeaponSize.SMALL;
                default -> null;
            });
            var spec = proxy(ShipHullSpecAPI.class, (name, args) -> "getAllWeaponSlotsCopy".equals(name) ? List.of(slot) : null);
            var variant = proxy(ShipVariantAPI.class, (name, args) -> switch (name) {
                case "hasTag" -> Tags.SHIP_RECOVERABLE.equals(args[0]);
                case "getHullSpec" -> spec;
                default -> null;
            });
            var status = proxy(FleetMemberStatusAPI.class, (name, args) -> {
                if ("repairFully".equals(name)) hull = 1;
                return null;
            });
            var repair = proxy(RepairTrackerAPI.class, (name, args) -> switch (name) {
                case "getMaxCR" -> .8f;
                case "getBaseCR" -> cr;
                case "setMothballed" -> { mothballed = (boolean) args[0]; yield null; }
                case "applyCREvent" -> { cr += ((Number) args[0]).floatValue(); yield null; }
                default -> null;
            });
            var ship = proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getStatus" -> status;
                case "getRepairTracker" -> repair;
                case "getVariant" -> variant;
                default -> null;
            });
            var fleetData = proxy(FleetDataAPI.class, (name, args) -> "getMembersListCopy".equals(name) ? List.of(ship) : null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getContainingLocation" -> world.system;
                case "getLocation" -> new Vector2f();
                case "getFleetData" -> fleetData;
                default -> null;
            });
            world.localFleet = fleet;
            var contents = proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "addSupplies" -> { supplies += ((Number) args[0]).intValue(); yield null; }
                case "addWeapons" -> { weapons += ((Number) args[1]).intValue(); yield null; }
                case "addFighters" -> { fighters.merge((String) args[0], ((Number) args[1]).intValue(), Integer::sum); yield null; }
                default -> null;
            });
            world.storage = new StoragePlugin() {
                @Override public CargoAPI getCargo() { return contents; }
                @Override public void setPlayerPaidToUnlock(boolean allowed) { unlocked = allowed; }
            };
        }
    }
}
