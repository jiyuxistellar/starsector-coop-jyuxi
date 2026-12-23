package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.career.CoopGuestGateTransitTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyProbePatherTest {
    private FactoryAPI priorFactory;
    private SettingsAPI priorSettings;
    private SectorAPI priorSector;
    private Fixture f;

    @BeforeEach void begin() {
        priorFactory = Global.getFactory();
        priorSettings = Global.getSettings();
        priorSector = Global.getSector();
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> name.equals("getFloat") ? 100f : null));
        f = new Fixture();
        Global.setSector(f.sector);
    }

    @AfterEach void finish() {
        CoopGuestMirrorHandle.clear();
        Global.setFactory(priorFactory);
        Global.setSettings(priorSettings);
        Global.setSector(priorSector);
    }

    @Test void theActualPatherTriggerInterceptsOnlyTheExecutorAndRequiresTheOriginalMissionReference() {
        var stock = f.originalTrigger();
        assertTrue(CoopAcademyProbe.supported(f.probe));
        CoopAcademyProbePather.bind(f.probe, "A");
        assertFalse(stock.getCondition().conditionsMet());
        CoopGuestMirrorHandle.publish("B", f.actor);
        assertFalse(stock.getCondition().conditionsMet());
        CoopGuestMirrorHandle.publish("A", f.actor);
        assertTrue(stock.getCondition().conditionsMet());
        var context = new MissionTrigger.TriggerActionContext(f.probe);
        context.fleet = f.pather;
        stock.getActions().stream().filter(action -> action.getClass().getName().endsWith("$PatherIntercept"))
                .findFirst().orElseThrow().doAction(context);
        assertSame(f.actor, f.target);
        assertFalse(CoopKallichorePatrol.canFollow(f.pather, f.host));
        assertTrue(CoopKallichorePatrol.canFollow(f.pather, f.actor));
        stock.getActions().stream().filter(HubMissionWithTriggers.FleetMakeImportantAction.class::isInstance)
                .forEach(action -> action.doAction(context));
        f.probe.getTriggers().remove(stock);
        assertNull(CoopAcademyProbePather.original(f.probe));
        stock.getActions().stream().filter(HubMissionWithTriggers.SetFleetMissionRefAction.class::isInstance)
                .forEach(action -> action.doAction(context));
        assertSame(f.pather, CoopAcademyProbePather.original(f.probe));
        assertEquals(5, CoopAcademyProbePather.choices(f.sector, f.probe, "probe", "A", f.actor).size());
        assertTrue(CoopAcademyProbePather.choices(f.sector, f.probe, "probe", "B", f.actor).isEmpty());
    }

    @Test void aSavedOriginalHostInterceptKeepsItsRemainingTimeWhenAssignedToTheGuest() {
        f.createPather();
        f.patherMemory.unset(CoopAcademyProbePather.OWNER);
        f.intercept = proxy(FleetAssignmentDataAPI.class, (name, args) -> switch (name) {
            case "getTarget" -> f.host;
            case "getAssignment" -> FleetAssignment.INTERCEPT;
            case "getMaxDurationInDays" -> 120f;
            case "getElapsedDays" -> 20f;
            default -> null;
        });
        CoopAcademyProbePather.bind(f.probe, "A");
        assertSame(f.actor, f.target);
        assertEquals(100f, f.remainingIntercept);
        assertTrue(CoopAcademyProbePather.ownerLocked(f.probe));
        assertEquals(List.of(f.host), f.observersProtected);
    }

    @Test void olderTriggerUsesItsOwnTerrainAndActsOnlyForTheAssignedPlayer() throws Exception {
        var stock = f.originalTrigger();
        var location = proxy(LocationAPI.class, (name, args) -> null);
        var terrain = proxy(CampaignTerrainAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "getLocationInHyperspace" -> new Vector2f();
            default -> null;
        });
        NativeContactProductionLifecycleTest.field(GAProbePackage.class, f.probe, "object", terrain);
        stock.setCondition(new com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.AlwaysTrueChecker());
        assertTrue(CoopAcademyProbe.supported(f.probe));
        CoopAcademyProbePather.bind(f.probe, "A");
        for (String seat : List.of("B", "C")) {
            CoopGuestMirrorHandle.publish(seat, f.actor);
            assertFalse(stock.getCondition().conditionsMet());
            CoopGuestMirrorHandle.clear();
        }
        CoopGuestMirrorHandle.publish("A", f.actor);
        assertTrue(stock.getCondition().conditionsMet());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void fiveStockResponsesUseTheActualFleetAndOnlyTheCarriersLocalCargoOrEthos(int index) {
        f.createPather();
        var house = new CareerTransfers(f.saved, "room");
        var options = CoopAcademyProbePather.choices(f.sector, f.probe, "probe", "A", f.actor);
        var choice = options.get(index);
        assertFalse(CoopAcademyProbePather.begin(f.sector, f.probe, "probe", "C", f.actor, choice.id(), house));
        assertTrue(CoopAcademyProbePather.begin(f.sector, f.probe, "probe", "A", f.actor, choice.id(), house));
        if (index >= 3) {
            var effect = house.pending("A").get(0);
            assertTrue(CoopAcademyProbePather.pending(f.sector, "probe"));
            assertFalse(f.patherMemory.getBoolean("$gaProbe_finishedEncounter"));
            assertTrue(house.pending("B").isEmpty());
            house.acknowledge("B", effect.id(), "APPLIED");
            CoopAcademyProbePather.advance(f.sector, f.probe, "probe", house);
            assertFalse(f.patherMemory.getBoolean("$gaProbe_finishedEncounter"));
            var personal = new CareerTransfers(f.guestSaved, "room");
            assertEquals("WAIT", personal.apply("A", effect, f.actor));
            Global.setSector(f.guestSector);
            assertEquals("REFUSED", personal.apply("C", effect, f.actor));
            if (index == 3) {
                f.failFuel = true;
                assertThrows(IllegalStateException.class, () -> personal.apply("A", effect, f.actor));
                f.failFuel = false;
                assertEquals(1, f.shipCargo.get(Commodities.FUEL));
                assertEquals(22, f.shipCargo.get(Commodities.SUPPLIES));
            }
            assertEquals("APPLIED", personal.apply("A", effect, f.actor));
            assertEquals("APPLIED", new CareerTransfers(f.guestSaved, "room").apply("A", effect, f.actor));
            Global.setSector(f.sector);
            house.acknowledge("A", effect.id(), "APPLIED");
            CoopAcademyProbePather.advance(f.sector, f.probe, "probe", new CareerTransfers(f.saved, "room"));
        }
        CoopAcademyProbePather.advance(f.sector, f.probe, "probe", house);
        assertTrue(f.patherMemory.getBoolean("$gaProbe_finishedEncounter"));
        assertFalse(CoopAcademyProbePather.pending(f.sector, "probe"));
        assertFalse(CoopAcademyProbePather.begin(f.sector, f.probe, "probe", "A", f.actor, choice.id(), house));
        assertEquals(index == 3 ? 1 : 51, f.shipCargo.get(Commodities.FUEL));
        assertEquals(index == 3 ? 2 : 22, f.shipCargo.get(Commodities.SUPPLIES));
        assertEquals(index == 3 ? 1f : 0f, f.ethos.getFloat("$ethosHumanitarian"));
        assertEquals(index == 3 ? 1f : 0f, f.ethos.getFloat("$ethosMercy"));
        assertEquals(index == 4 ? 1f : 0f, f.ethos.getFloat("$ethosRuthless"));
        assertEquals(index != 3, f.patherMemory.getBoolean(MemFlags.MEMORY_KEY_NO_JUMP));
        assertEquals(index == 3 ? 1 : 0, f.departures);
        assertEquals(index == 3 ? 0.30f : 0f, f.personRep, 0.0001f);
        assertEquals(index == 3 ? 0.05f : 0f, f.factionRep, 0.0001f);
        assertEquals(index == 4, Misc.flagHasReason(f.patherMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "generic"));
        assertEquals(index == 4, Misc.flagHasReason(f.patherMemory, MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, "generic"));
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 4})
    void earlyExpiryReversesACommittedLocalResponseWhenTheNativePatherHasNotReceivedIt(int response) {
        f.createPather();
        var ledger = new CareerTransfers(f.saved, "room");
        var option = CoopAcademyProbePather.choices(f.sector, f.probe, "probe", "A", f.actor).get(response);
        assertTrue(CoopAcademyProbePather.begin(f.sector, f.probe, "probe", "A", f.actor, option.id(), ledger));
        var debit = ledger.pending("A").get(0);
        Global.setSector(f.guestSector);
        assertEquals("APPLIED", new CareerTransfers(f.guestSaved, "room").apply("A", debit, f.actor));
        if (response == 3) {
            assertEquals(1, f.shipCargo.get(Commodities.FUEL));
            assertEquals(2, f.shipCargo.get(Commodities.SUPPLIES));
            f.shipCargo.put(Commodities.FUEL, 0);
            f.shipCargo.put(Commodities.SUPPLIES, 1);
        }

        Global.setSector(f.sector);
        f.probe.addFailureStages(Stage.FAILED);
        f.probe.setCurrentStage(Stage.FAILED, null, null);
        assertFalse(f.probe.getResult().success);
        ledger.acknowledge("B", debit.id(), "APPLIED");
        CoopAcademyProbePather.advance(f.sector, f.probe, "probe", ledger);
        assertEquals(List.of(debit), ledger.pending("A"));
        ledger.acknowledge("A", debit.id(), "APPLIED");
        CoopAcademyProbePather.advance(f.sector, f.probe, "probe", new CareerTransfers(f.saved, "room"));
        assertEquals(List.of(debit.id() + ".refund"), ledger.pending("A").stream().map(CareerTransfers.Effect::id).toList());
        var refund = ledger.pending("A").get(0);
        assertFalse(f.patherMemory.getBoolean("$gaProbe_finishedEncounter"));
        assertFalse(Misc.flagHasReason(f.patherMemory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "generic"));
        assertEquals(0f, f.personRep);
        assertEquals(0f, f.factionRep);

        Global.setSector(f.guestSector);
        f.fleets.clear();
        assertEquals("REFUSED", new CareerTransfers(f.guestSaved, "room").apply("B", refund, f.actor));
        assertEquals("APPLIED", new CareerTransfers(f.guestSaved, "room").apply("A", refund, f.actor));
        assertEquals("APPLIED", new CareerTransfers(f.guestSaved, "room").apply("A", refund, f.actor));
        assertEquals(response == 3 ? 50 : 51, f.shipCargo.get(Commodities.FUEL));
        assertEquals(response == 3 ? 21 : 22, f.shipCargo.get(Commodities.SUPPLIES));
        assertEquals(0f, f.ethos.getFloat("$ethosHumanitarian"));
        assertEquals(0f, f.ethos.getFloat("$ethosMercy"));
        assertEquals(0f, f.ethos.getFloat("$ethosRuthless"));
        Global.setSector(f.sector);
        ledger.acknowledge("A", refund.id(), "APPLIED");
        CoopAcademyProbePather.advance(f.sector, f.probe, "probe", ledger);
        CoopAcademyProbePather.advance(f.sector, f.probe, "probe", ledger);
        assertFalse(CoopAcademyProbePather.pending(f.sector, "probe"));
        assertTrue(ledger.pending("A").isEmpty());
        assertTrue(ledger.pending("B").isEmpty());
        assertTrue(ledger.pending("H").isEmpty());
    }

    private static final class Probe extends GAProbePackage {
        Probe() {
            setMissionId("gaProbe");
            variation = Variation.IT_BLEW_UP;
            currentStage = Stage.GO_TO_PROBE;
        }
        @Override protected void updateInteractionDataImpl() { set("$gaProbe_variation", variation); }
    }

    private static final class Fixture {
        final Probe probe = new Probe();
        final Map<String, Object> saved = new HashMap<>(), guestSaved = new HashMap<>(), characterFlags = new HashMap<>();
        final Map<String, Integer> shipCargo = new HashMap<>(Map.of(Commodities.FUEL, 51, Commodities.SUPPLIES, 22));
        final MemoryAPI global = ApiProxies.memory(new HashMap<>(Map.of("$gaProbe_ref", probe)));
        final MemoryAPI patherMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaProbe_patherPermanentFlag", true,
                MemFlags.MEMORY_KEY_NO_JUMP, true, CoopMirrorTags.NPC_MIRROR_TAG, "pather")));
        final MemoryAPI ethos = proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "getFloat" -> ((Number) characterFlags.getOrDefault(args[0], 0f)).floatValue();
            case "set" -> { characterFlags.put((String) args[0], args[1]); yield null; }
            default -> null;
        });
        boolean failFuel;
        int departures;
        float personRep, factionRep;
        float remainingIntercept;
        CampaignFleetAPI target;
        FleetAssignmentDataAPI intercept;
        final List<Object> observersProtected = new ArrayList<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? fleets : null);
        final LocationAPI hyper = proxy(LocationAPI.class, (name, args) -> name.equals("createToken")
                ? proxy(SectorEntityToken.class, (key, values) -> null) : null);
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getCommodityQuantity" -> (float) shipCargo.getOrDefault(args[0], 0);
            case "removeCommodity" -> {
                shipCargo.compute((String) args[0], (key, previous) -> previous - Math.round((Float) args[1]));
                if (failFuel && Commodities.FUEL.equals(args[0])) throw new IllegalStateException("interrupted after fuel debit");
                yield null;
            }
            case "addCommodity" -> {
                shipCargo.merge((String) args[0], Math.round((Float) args[1]), Integer::sum);
                yield null;
            }
            default -> null;
        });
        final FactionAPI path = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.LUDDIC_PATH : null);
        final FactionAPI playerFaction = proxy(FactionAPI.class, (name, args) -> name.equals("getRelationship") ? factionRep : null);
        final RelationshipAPI relationship = proxy(RelationshipAPI.class, (name, args) -> name.equals("getRel") ? personRep : null);
        final PersonAPI commander = proxy(PersonAPI.class, (name, args) -> name.equals("getRelToPlayer") ? relationship : null);
        final CampaignFleetAPI host = actor(false);
        final CampaignFleetAPI actor = actor(true);
        final CampaignFleetAIAPI ai = proxy(CampaignFleetAIAPI.class, (name, args) -> {
            if (name.equals("doNotAttack")) observersProtected.add(args[0]);
            return null;
        });
        final CampaignFleetAPI pather = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getId" -> "pather";
            case "getFaction" -> path;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(10f, 0f);
            case "getContainingLocation" -> location;
            case "getMemoryWithoutUpdate" -> patherMemory;
            case "getCommander" -> commander;
            case "getAI" -> ai;
            case "getCurrentAssignment" -> intercept;
            case "addAssignmentAtStart" -> {
                if (args[0] == FleetAssignment.INTERCEPT) {
                    target = (CampaignFleetAPI) args[1];
                    remainingIntercept = (Float) args[2];
                }
                yield null;
            }
            case "clearAssignments" -> { departures++; yield null; }
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getMemoryWithoutUpdate" -> global;
            case "getPersistentData" -> saved;
            case "getPlayerFleet" -> host;
            case "getFaction" -> playerFaction;
            case "getHyperspace" -> hyper;
            case "getIntelManager" -> proxy(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class, (method, values) -> null);
            case "adjustPlayerReputation" -> {
                float delta = ((CustomRepImpact) ((RepActionEnvelope) args[0]).param).delta;
                if (args[1] == commander) personRep += delta;
                else factionRep += delta;
                yield null;
            }
            default -> null;
        });
        final CharacterDataAPI character = proxy(CharacterDataAPI.class, (name, args) -> name.equals("getMemoryWithoutUpdate") ? ethos : null);
        final SectorAPI guestSector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerFleet" -> actor;
            case "getCharacterData" -> character;
            case "getPersistentData" -> guestSaved;
            default -> null;
        });

        Fixture() {
            saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            saved.put(NativeCareerMissions.REFERENCES, Map.of("probe", probe));
            CareerBoard.table(saved, "owners").put("probe", "A");
            fleets.add(pather);
        }

        CampaignFleetAPI actor(boolean hasCargo) {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getCargo" -> hasCargo ? cargo : null;
                default -> null;
            });
        }

        void createPather() {
            CoopGuestMirrorHandle.publish("A", actor);
            patherMemory.set("$gaProbe_ref", probe);
            patherMemory.set(CoopAcademyProbePather.OWNER, "A");
            probe.makeImportant(pather, CoopAcademyProbePather.IMPORTANT, Stage.GO_TO_PROBE);
        }

        MissionTrigger originalTrigger() {
            var terrain = proxy(CampaignTerrainAPI.class, (name, args) -> name.equals("getLocationInHyperspace") ? new Vector2f() : null);
            probe.beginWithinHyperspaceRangeTrigger(terrain, 1f, false, Stage.GO_TO_PROBE);
            probe.triggerCreateFleet(HubMissionWithTriggers.FleetSize.TINY, HubMissionWithTriggers.FleetQuality.VERY_LOW,
                    Factions.LUDDIC_PATH, FleetTypes.PATROL_SMALL, terrain);
            probe.triggerSetFleetMissionRef("$gaProbe_ref");
            probe.triggerOrderFleetInterceptPlayer();
            probe.triggerSpawnFleetAtPickedLocation("$gaProbe_patherPermanentFlag", null);
            probe.triggerFleetMakeImportant(CoopAcademyProbePather.IMPORTANT, Stage.GO_TO_PROBE);
            probe.endTrigger();
            return probe.getTriggers().get(0);
        }
    }
}
