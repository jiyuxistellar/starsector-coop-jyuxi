package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin.DerelictShipData;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.*;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

class AcademyGateDerelictTest {
    private final SectorAPI oldSector = Global.getSector();
    private final SettingsAPI oldSettings = Global.getSettings();
    private final com.fs.starfarer.api.FactoryAPI oldFactory = Global.getFactory();
    private Random oldRandom;
    private float oldChance;

    @BeforeEach
    void setup() throws Exception {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
        var spec = new SalvageEntityGenDataSpec(new JSONObject().put("id", Entities.WRECK).put("stationRole", ""));
        Global.setSettings(proxy(SettingsAPI.class, (method, args) -> "getSpec".equals(method) ? spec : null));
        oldRandom = StarSystemGenerator.random;
        oldChance = GAAtTheGates.SYSTEM_NO_GATE_ENCOUNTER_CHANCE;
        StarSystemGenerator.random = new Random(817L);
        GAAtTheGates.SYSTEM_NO_GATE_ENCOUNTER_CHANCE = 0f;
        CoopGuestSnapshotStore.clear();
    }

    @AfterEach
    void clear() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
        StarSystemGenerator.random = oldRandom;
        GAAtTheGates.SYSTEM_NO_GATE_ENCOUNTER_CHANCE = oldChance;
        CoopGuestSnapshotStore.clear();
    }

    @Test
    void theActualRandomEncounterUsesTheRoomRecoveryPath() throws Exception {
        var world = new World("authority");
        var site = world.rollOriginalEncounter();
        var data = assertInstanceOf(ShipRecoverySpecial.ShipRecoverySpecialData.class, Misc.getSalvageSpecial(site));
        assertEquals("apogee_Balanced", data.ships.get(0).variantId);
        assertEquals(ShipRecoverySpecial.ShipCondition.BATTERED, data.ships.get(0).condition);
        var dialog = proxy(InteractionDialogAPI.class, (method, args) -> "getInteractionTarget".equals(method) ? site : null);
        assertTrue(SharedWreckSalvage.matches(world.sector, dialog, "coopRecoverGateDerelict"));
    }

    @Test
    void bothGuestsSeeTheOriginalWreckButOnlyTheReservedGuestCanRestoreItsApogee() throws Exception {
        var host = new World("host");
        var original = host.rollOriginalEncounter();
        var before = CoopJson.parseObject(json(AcademyGateDerelict.snapshot(host.sector, host.fleet())));
        var key = SharedWreckSalvage.key(host.sector, original);
        assertTrue(AcademyGateDerelict.isKey(key));

        var a = new World("guestA");
        var localA = receive(a, "A", before, key);
        assertNotNull(localA);
        assertSame(localA, receive(a, "A", before, key));
        var b = new World("guestB");
        var localB = receive(b, "B", before, key);
        assertNotNull(localB);
        assertNotEquals(original.getId(), localA.getId());
        assertNotEquals(localA.getId(), localB.getId());
        assertEquals(key, SharedWreckSalvage.key(b.sector, localB));
        for (var replica : List.of(localA, localB)) {
            assertTrue(AcademyGateDerelict.available(replica));
            assertEquals(original.getCircularOrbitAngle(), replica.getCircularOrbitAngle());
            assertEquals(Misc.getSalvageSeed(original), Misc.getSalvageSeed(replica));
            var originalShip = ((ShipRecoverySpecial.ShipRecoverySpecialData) Misc.getSalvageSpecial(original)).ships.get(0);
            var copy = ((ShipRecoverySpecial.ShipRecoverySpecialData) Misc.getSalvageSpecial(replica)).ships.get(0);
            assertEquals(originalShip.shipName, copy.shipName);
            assertEquals(originalShip.condition, copy.condition);
            assertEquals(originalShip.variantId, copy.variantId);
            assertEquals(originalShip.pruneWeapons, copy.pruneWeapons);
            assertEquals(originalShip.addDmods, copy.addDmods);
        }

        Global.setSector(host.sector);
        var attemptA = attempt(key);
        var attemptB = attempt(key);
        var fleetA = host.fleet();
        var fleetB = host.fleet();
        assertEquals("GRANTED", SharedWreckSalvage.arbitrate(host.sector, "A", fleetA, attemptA, "CLAIM", 1));
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(host.sector, "B", fleetB, attemptB, "CLAIM", 2));
        assertEquals("AUTHORIZED", SharedWreckSalvage.arbitrate(host.sector, "A", fleetA, attemptA, "BEGIN", 3));
        var wanted = AcademyGateDerelict.memberId(key);
        publish("B", wanted, "apogee");
        publish("A", wanted, "hammerhead");
        assertEquals("WAIT", SharedWreckSalvage.arbitrate(host.sector, "A", fleetA, attemptA, "DONE", 4));
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(host.sector, "B", fleetB, attemptB, "DONE", 4));

        publish("A", wanted, "apogee_d");
        assertTrue(CoopGuestSnapshotStore.writeInto(host.save));
        CoopGuestSnapshotStore.clear();
        SharedWreckSalvage.reconcileAuthority(host.sector, "H", 5);
        assertEquals("A", SharedWreckSalvage.operation(host.sector, key).get("actor"));
        assertEquals("DONE", SharedWreckSalvage.operation(host.sector, key).get("state"));
        assertTrue(original.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertEquals("DONE", SharedWreckSalvage.arbitrate(host.sector, "A", fleetA, attemptA, "DONE", 6));
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(host.sector, "B", fleetB, attempt(key), "CLAIM", 6));
        var closed = CoopJson.parseObject(json(AcademyGateDerelict.snapshot(host.sector, fleetB)));
        assertSame(localB, receive(b, "B", closed, key));
        assertTrue(localB.hasTag(Tags.FADING_OUT_AND_EXPIRING));
        assertSame(localB, receive(b, "B", before, key));
        assertEquals(1, b.wrecks.size());
        var rejoin = new World("guestA-restored");
        assertNull(receive(rejoin, "A", closed, key));
        assertNull(receive(rejoin, "A", before, key));
        var restored = CoopGuestSnapshotStore.archived(host.save, "A", false);
        assertEquals(List.of(wanted), restored.getShips().stream().map(CoopGuestSnapshot.Ship::getFleetMemberId).toList());
        assertEquals("apogee_d", restored.getShips().get(0).getHullId());
    }

    private static SectorEntityToken receive(World world, String actor, Map<String,Object> body, String key) {
        Global.setSector(world.sector);
        AcademyGateDerelict.receive(world.sector, actor, body);
        return AcademyGateDerelict.resolve(world.sector, key);
    }

    private static SharedWreckSalvage.Attempt attempt(String key) {
        return new SharedWreckSalvage.Attempt(key, UUID.randomUUID().toString(), AcademyGateDerelict.RECOVER);
    }

    private static void publish(String actor, String member, String hull) {
        var snapshot = new CoopGuestSnapshot();
        snapshot.setPlayerId(actor);
        snapshot.setSessionId("room");
        snapshot.setShips(List.of(new CoopGuestSnapshot.Ship(member, hull, "apogee_Balanced", "Recovered Apogee", "",
                0f, .4f, "", "", "")));
        CoopGuestSnapshotStore.publish(actor, CoopGuestSnapshot.decodeBody(snapshot.encodeBody()));
    }

    static final class World {
        final Map<String,Object> save = new HashMap<>();
        final MemoryAPI global = memory(new HashMap<>());
        final MemoryAPI systemMemory = memory(new HashMap<>());
        final List<SectorEntityToken> wrecks = new ArrayList<>();
        final String label;
        final StarSystemAPI system = proxy(StarSystemAPI.class, this::querySystem);
        final MemoryAPI gateMemory = memory(new HashMap<>());
        final GateEntityPlugin gatePlugin = new GateEntityPlugin() {
            @Override public boolean isActive() { return false; }
        };
        final SectorEntityToken gate = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getId" -> "survey-gate";
            case "getLocation" -> new Vector2f();
            case "getMemoryWithoutUpdate" -> gateMemory;
            case "getContainingLocation" -> system;
            case "getCustomPlugin" -> gatePlugin;
            case "isAlive" -> true;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getFaction" -> faction();
            case "getEntityById" -> gate.getId().equals(args[0]) ? gate
                    : wrecks.stream().filter(wreck -> wreck.getId().equals(args[0])).findFirst().orElse(null);
            case "getStarSystem" -> "survey-system".equals(args[0]) ? system : null;
            case "getEconomy" -> proxy(EconomyAPI.class, (name, params) -> "getMarkets".equals(name) ? List.of() : null);
            default -> null;
        });

        World(String label) { this.label = label; }

        CampaignFleetAPI fleet() {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
        }

        private FactionAPI faction() {
            return proxy(FactionAPI.class, (name, values) -> "pickRandomShipName".equals(name)
                    ? label + "-native-ship" : null);
        }

        SectorEntityToken rollOriginalEncounter() throws Exception {
            Global.setSector(sector);
            var mission = new GAAtTheGates();
            FourPlayerFieldReviewTest.field(mission, "currentStage", GAAtTheGates.Stage.DO_SCANS);
            NativeContactProductionLifecycleTest.field(GAAtTheGates.class, mission, "scanEncounterVariations",
                    new ArrayList<>(List.of(GAAtTheGates.ScanEncounterVariation.DERELICT)));
            FourPlayerFieldReviewTest.field(mission, "genRandom", new Random(15L));
            global.set("$gaATG_ref", mission);
            mission.reportCurrentLocationChanged(null, system);
            assertEquals(1, wrecks.size());
            return wrecks.get(0);
        }

        private Object querySystem(String method, Object[] args) {
            return switch (method) {
                case "getId" -> "survey-system";
                case "getCustomEntitiesWithTag" -> Tags.GATE.equals(args[0]) ? List.of(gate) : List.copyOf(wrecks);
                case "getEntitiesWithTag", "getCustomEntities" -> List.copyOf(wrecks);
                case "getMemoryWithoutUpdate" -> systemMemory;
                case "addCustomEntity" -> createWreck((DerelictShipData) args[4]);
                default -> null;
            };
        }

        private CustomCampaignEntityAPI createWreck(DerelictShipData data) {
            var wreck = proxy(CustomCampaignEntityAPI.class, new java.util.function.BiFunction<>() {
                final String id = label + "-wreck-" + wrecks.size();
                final MemoryAPI flags = memory(new HashMap<>());
                final Set<String> tags = new HashSet<>(Set.of(Tags.SALVAGEABLE));
                final StatBonus detection = new StatBonus();
                final DerelictShipEntityPlugin plugin = new DerelictShipEntityPlugin() {
                    @Override public DerelictShipData getData() { return data; }
                };
                SectorEntityToken focus;
                float angle, radius, period;

                @Override public Object apply(String method, Object[] args) {
                    return switch (method) {
                        case "getMemoryWithoutUpdate" -> flags;
                        case "getContainingLocation" -> system;
                        case "getId" -> id;
                        case "getCustomEntityType" -> Entities.WRECK;
                        case "getCustomPlugin" -> plugin;
                        case "getOrbitFocus" -> focus;
                        case "getCircularOrbitRadius" -> radius;
                        case "getCircularOrbitAngle" -> angle;
                        case "getCircularOrbitPeriod" -> period;
                        case "getLocation" -> new Vector2f();
                        case "getDetectedRangeMod" -> detection;
                        case "getTags" -> tags;
                        case "hasTag" -> tags.contains((String) args[0]);
                        case "addTag" -> { tags.add((String) args[0]); yield null; }
                        case "isAlive" -> true;
                        case "setCircularOrbit" -> {
                            focus = (SectorEntityToken) args[0];
                            angle = (float) args[1];
                            radius = (float) args[2];
                            period = (float) args[3];
                            yield null;
                        }
                        default -> null;
                    };
                }
            });
            wrecks.add(wreck);
            return wreck;
        }
    }
}
