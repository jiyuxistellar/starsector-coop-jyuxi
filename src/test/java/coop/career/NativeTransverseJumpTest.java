package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI;
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotsAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithTriggers;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class NativeTransverseJumpTest {
    @Test
    void realNativePatrolTriggersAndExtractionReserveOnePermanentPatchForTheRescuer() {
        withCampaign(f -> {
            assertTrue(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.bind(f.sector, f.mission, "tj", "H"));
            CoopGuestMirrorHandle.publish("A", f.actor);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertFalse(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            f.capture(0, f.one.fleet);
            assertFalse(NativeTransverseJump.canExtract(f.sector, f.mission, "tj", "A"));
            f.capture(1, f.two.fleet);
            assertFalse(NativeTransverseJump.extract(f.sector, f.mission, "tj", "B", f.entitlements));
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertSame(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaTJ_needToReturn"));
            assertEquals(List.of(f.actor), f.one.assignments);
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty(), "another gaTJ-tagged fleet is not a recorded native spawn");
            assertTrue(f.one.memory.getBoolean(MemFlags.MEMORY_KEY_MAKE_HOSTILE));
            assertFalse(CoopKallichorePatrol.canFollow(f.one.fleet, f.host));
            NativeTransverseJump.advance(f.sector, f.mission, "tj", f.entitlements);
            assertEquals(List.of(f.actor), f.one.assignments);
            assertTrue(f.entitlements.cards("H").isEmpty());
            assertTrue(f.entitlements.cards("B").isEmpty());
            var card = f.entitlements.cards("A").get(0);
            f.entitlements.execute("A", card, "CLAIM");
            var grant = f.transfers.pending("A").get(0);
            assertTrue(f.actor.hasAbility(Abilities.TRANSVERSE_JUMP), "the guest initially has the skill-based version");
            assertTrue(f.characterAbilities.isEmpty());
            assertEquals("WAIT", f.transfers.apply("A", grant, f.actor), "the room host cannot grant it in their own save");
            Global.setSector(f.local(f.actor));
            assertEquals("REFUSED", f.transfers.apply("B", grant, f.actor));
            assertEquals("APPLIED", f.transfers.apply("A", grant, f.actor));
            assertEquals("APPLIED", new CareerTransfers(f.saved, "room").apply("A", grant, f.actor));
            assertEquals(1, f.grants);
            assertEquals(java.util.Set.of(Abilities.TRANSVERSE_JUMP), f.characterAbilities);
        });
    }

    @Test
    void presentSameIdReplacementBlocksStageChangeWhileTheDespawnedStockPatrolDoesNot() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            f.capture(0, f.one.fleet);
            f.capture(1, f.two.fleet);
            var replacement = new Merc("stock1");
            f.fleets.removeIf(fleet -> fleet == f.one.fleet);
            f.fleets.add(replacement.fleet);

            assertFalse(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertSame(GATransverseJump.Stage.GO_TO_OUTPOST, f.mission.getCurrentStage());
            assertFalse(f.global.getBoolean("$gaTJ_needToReturn"));
            assertTrue(f.two.assignments.isEmpty());
            assertTrue(replacement.assignments.isEmpty());
            assertTrue(f.entitlements.cards("A").isEmpty());

            f.fleets.removeIf(fleet -> fleet == replacement.fleet);
            NativeTransverseJump.advance(f.sector, f.mission, "tj", f.entitlements);
            assertSame(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$gaTJ_needToReturn"));
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.one.assignments.isEmpty());
            assertEquals(1, f.entitlements.cards("A").size());
        });
    }

    @Test
    void anOldSaveAuthenticatesItsAlreadySpawnedGuardAndWaitsForTheRemainingStockTrigger() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            f.spawnInOldSave(f.one.fleet);
            f.decoy.memory.set(MemFlags.MEMORY_KEY_LOW_REP_IMPACT + "_gaTJ", true);
            f.decoy.memory.set(MemFlags.MEMORY_KEY_NO_REP_IMPACT + "_gaTJ", true);
            assertTrue(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.bind(f.sector, f.mission, "wrong-id", "A"));
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertFalse(NativeTransverseJump.canExtract(f.sector, f.mission, "tj", "A"));
            f.capture(0, f.two.fleet);
            var recovered = new CareerEntitlements(f.saved, f.transfers, new NativeJanusConclusion(f.sector));
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", recovered));
            assertEquals(List.of(f.actor), f.one.assignments);
            assertEquals(List.of(f.actor), f.two.assignments);
            assertTrue(f.decoy.assignments.isEmpty(), "copied stock flags do not match the actual old mission's change");
            assertEquals(1, recovered.cards("A").size());
            assertTrue(recovered.cards("H").isEmpty());
        });
    }

    @Test
    void stockReceiptsAccountForDespawnedGuardsAndAMissingReceiptKeepsTheStockRoute() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            f.spawnInOldSave(f.one.fleet);
            f.spawnInOldSave(f.two.fleet);
            var lastStockReceipt = f.mission.getChanges().remove(f.mission.getChanges().size() - 1);
            assertFalse(NativeTransverseJump.canBind(f.sector, f.mission));
            assertFalse(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertSame(GATransverseJump.Stage.GO_TO_OUTPOST, f.mission.getCurrentStage());
            f.mission.getChanges().add(lastStockReceipt);
            f.fleets.removeIf(fleet -> fleet == f.one.fleet || fleet == f.two.fleet);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertSame(GATransverseJump.Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertTrue(f.decoy.assignments.isEmpty());
            assertEquals(1, f.entitlements.cards("A").size());
        });
    }

    @Test
    void originalRescuerHandsInThePassengerAndReconcilesNativePaymentExactlyOnce() {
        withCampaign(f -> {
            CoopGuestMirrorHandle.publish("A", f.actor);
            CoopGuestMirrorHandle.publish("B", f.host);
            assertTrue(NativeTransverseJump.bind(f.sector, f.mission, "tj", "A"));
            f.capture(0, f.one.fleet);
            f.capture(1, f.two.fleet);
            assertTrue(NativeTransverseJump.extract(f.sector, f.mission, "tj", "A", f.entitlements));
            assertFalse(f.deliver("A", "ga_market"), "must actually arrive at the Academy");
            f.atAcademy = true;
            assertFalse(f.deliver("A", "port_tse"));
            assertFalse(f.deliver("B", "ga_market"));
            f.interruptSuccessTrigger = true;
            assertThrows(IllegalStateException.class, () -> f.deliver("A", "ga_market"));
            assertSame(GATransverseJump.Stage.COMPLETED, f.mission.getCurrentStage());
            assertTrue(f.global.getBoolean("$asebSayBairdWantsToTalk"));
            assertNull(f.global.get("$gaTJ_ref"), "the actual native completion cleaned up its global reference");
            assertTrue(NativeTransverseJump.deliveryPending(f.sector, "tj"));
            assertEquals(0f, f.hostCredits.get());
            assertTrue(f.reputation.isEmpty());
            var resumed = new CareerTransfers(f.saved, "room");
            NativeTransverseJump.advanceDelivery(f.sector, f.mission, "tj", resumed);
            NativeTransverseJump.advanceDelivery(f.sector, f.mission, "tj", resumed);
            assertFalse(NativeTransverseJump.deliveryPending(f.sector, "tj"));
            assertTrue(resumed.pending("B").isEmpty());
            assertEquals(3, resumed.pending("A").size());

            var guestSave = new HashMap<String, Object>();
            Global.setSector(f.local(f.actor));
            for (var effect : resumed.pending("A")) {
                var guest = new CareerTransfers(guestSave, "guest-A");
                assertEquals("REFUSED", guest.apply("B", effect, f.actor));
                assertEquals("APPLIED", guest.apply("A", effect, f.actor));
                assertEquals("APPLIED", new CareerTransfers(guestSave, "guest-A").apply("A", effect, f.actor));
            }
            assertEquals(63_000f, f.actorCredits.get());
            assertEquals(List.of(new RepGrant(f.officer, RepRewards.HIGH),
                    new RepGrant(Factions.INDEPENDENT, RepRewards.MEDIUM)), f.reputation);
        });
    }

    private static void withCampaign(java.util.function.Consumer<Fixture> body) {
        var priorFactory = Global.getFactory();
        var priorSector = Global.getSector();
        var priorSettings = Global.getSettings();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getFloat" -> 10_000f;
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            body.accept(new Fixture());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setFactory(priorFactory);
            Global.setSector(priorSector);
            Global.setSettings(priorSettings);
        }
    }

    private record RepGrant(Object target, float reward) { }

    private static final class Fixture {
        final Map<String, Object> saved = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI global = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI planetMemory = ApiProxies.memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI officerMemory = ApiProxies.memory(new HashMap<>());
        final MutableValue hostCredits = new MutableValue();
        final MutableValue actorCredits = new MutableValue();
        final List<RepGrant> reputation = new ArrayList<>();
        final FactionAPI independent = proxy(FactionAPI.class, (name, args) -> name.equals("getId") ? Factions.INDEPENDENT : null);
        final LocationAPI academyLocation = proxy(LocationAPI.class, (name, args) -> null);
        final SectorEntityToken academy;
        final PersonAPI officer;
        final HashSet<String> characterAbilities = new HashSet<>();
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final SectorEntityToken first = proxy(SectorEntityToken.class, (name, args) -> null);
        final SectorEntityToken second = proxy(SectorEntityToken.class, (name, args) -> null);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getJumpPoints" -> List.of(first, second);
            case "getFleets" -> fleets;
            default -> null;
        });
        final PlanetAPI planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
            case "getId" -> "stock-planet";
            case "getStarSystem", "getContainingLocation" -> system;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(10, 0);
            case "getMemoryWithoutUpdate" -> planetMemory;
            default -> null;
        });
        final CampaignFleetAPI actor = player(true);
        final CampaignFleetAPI host = player(false);
        final GATransverseJump mission = new GATransverseJump();
        final Merc one = new Merc("stock1");
        final Merc two = new Merc("stock2");
        final Merc decoy = new Merc("other");
        final SectorAPI sector = local(host);
        final CareerTransfers transfers = new CareerTransfers(saved, "room");
        final CareerEntitlements entitlements = new CareerEntitlements(saved, transfers, new NativeJanusConclusion(sector));
        int grants;
        boolean atAcademy;
        boolean interruptSuccessTrigger;

        Fixture() {
            var contact = proxy(CommDirectoryEntryAPI.class, (name, args) -> null);
            var directory = proxy(CommDirectoryAPI.class, (name, args) -> name.equals("getEntryForPerson") ? contact : null);
            var academyFields = new HashMap<String, Object>();
            academyFields.put("getId", "ga_market");
            academyFields.put("getCommDirectory", directory);
            var market = proxy(MarketAPI.class, (name, args) -> academyFields.get(name));
            academy = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getMarket" -> market;
                case "getContainingLocation" -> academyLocation;
                case "getLocation" -> new Vector2f(10, 0);
                default -> null;
            });
            academyFields.put("getPrimaryEntity", academy);
            officer = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> People.SEBESTYEN;
                case "getMarket" -> market;
                case "getFaction" -> independent;
                case "getMemoryWithoutUpdate" -> officerMemory;
                default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId("gaTJ");
            mission.setGlobalReference("$gaTJ_ref");
            mission.setPersonOverride(officer);
            mission.setCreditReward(63_000);
            mission.makeImportant(planet, "$gaTJ_targetPlanet", GATransverseJump.Stage.GO_TO_OUTPOST);
            mission.makeImportant(officer, "$gaTJ_needToReturn", GATransverseJump.Stage.RETURN_TO_ACADEMY);
            mission.connectWithGlobalFlag(GATransverseJump.Stage.GO_TO_OUTPOST, GATransverseJump.Stage.RETURN_TO_ACADEMY, "$gaTJ_needToReturn");
            mission.setStageOnGlobalFlag(GATransverseJump.Stage.COMPLETED, "$gaTJ_completed");
            mission.addSuccessStages(GATransverseJump.Stage.COMPLETED);
            mission.beginStageTrigger(GATransverseJump.Stage.COMPLETED);
            mission.triggerSetGlobalMemoryValuePermanent("$asebSayBairdWantsToTalk", true);
            mission.triggerCustomAction(context -> {
                if (interruptSuccessTrigger) throw new IllegalStateException("interrupted after the native follow-up was written");
            });
            mission.endTrigger();
            mission.setCurrentStage(GATransverseJump.Stage.GO_TO_OUTPOST, null, null);
            for (var jump : List.of(first, second)) {
                mission.beginWithinHyperspaceRangeTrigger(planet, 3f, false, GATransverseJump.Stage.GO_TO_OUTPOST);
                mission.triggerMakeNoRepImpact();
                mission.triggerSpawnFleetAtPickedLocation("$gaTJ_merc", null);
                mission.triggerOrderFleetPatrol(true, jump);
                mission.endTrigger();
            }
            saved.put(NativeCareerMissions.REFERENCES, Map.of("tj", mission));
            fleets.addAll(List.of(one.fleet, two.fleet, decoy.fleet));
        }

        void capture(int i, CampaignFleetAPI fleet) {
            var nativeTrigger = mission.getTriggers().stream()
                    .filter(trigger -> trigger.getStages().contains(GATransverseJump.Stage.GO_TO_OUTPOST)).toList().get(i);
            assertTrue(nativeTrigger.getCondition().conditionsMet());
            var context = new MissionTrigger.TriggerActionContext(mission);
            context.fleet = fleet;
            nativeTrigger.getActions().get(nativeTrigger.getActions().size() - 1).doAction(context);
        }

        void spawnInOldSave(CampaignFleetAPI fleet) {
            var trigger = mission.getTriggers().stream()
                    .filter(row -> row.getStages().contains(GATransverseJump.Stage.GO_TO_OUTPOST)).findFirst().orElseThrow();
            var context = new MissionTrigger.TriggerActionContext(mission);
            context.fleet = fleet;
            for (var action : trigger.getActions()) {
                if (action instanceof HubMissionWithTriggers.SetFleetFlagsWithReasonAction
                        || action instanceof HubMissionWithTriggers.SetFleetFlagAction) action.doAction(context);
            }
            mission.getTriggers().remove(trigger);
        }

        SectorAPI local(CampaignFleetAPI fleet) {
            var manager = proxy(IntelManagerAPI.class, (name, args) -> name.equals("getIntel") ? List.of() : null);
            var people = proxy(ImportantPeopleAPI.class, (name, args) -> name.equals("getPerson") ? officer : null);
            var character = proxy(CharacterDataAPI.class, (name, args) -> switch (name) {
                case "getAbilities" -> characterAbilities;
                case "addAbility" -> { grants++; characterAbilities.add((String) args[0]); yield null; }
                default -> null;
            });
            var slot = proxy(AbilitySlotAPI.class, (name, args) -> name.equals("getAbilityId") ? Abilities.TRANSVERSE_JUMP : null);
            var slots = proxy(AbilitySlotsAPI.class, (name, args) -> name.equals("getCurrSlotsCopy") ? List.of(slot) : null);
            var ui = proxy(PersistentUIDataAPI.class, (name, args) -> name.equals("getAbilitySlotsAPI") ? slots : null);
            return proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> saved;
                case "getMemoryWithoutUpdate" -> global;
                case "getEntityById" -> "stock-planet".equals(args[0]) ? planet
                        : CoopKallichoreAction.ACADEMY.equals(args[0]) ? academy : null;
                case "getPlayerFleet" -> fleet;
                case "getIntelManager" -> manager;
                case "getCharacterData" -> character;
                case "getUIData" -> ui;
                case "getImportantPeople" -> people;
                case "getFaction" -> independent;
                case "adjustPlayerReputation" -> {
                    float amount = ((MissionCompletionRep) ((RepActionEnvelope) args[0]).param).successDelta;
                    reputation.add(new RepGrant(args[1], amount));
                    yield new ReputationAdjustmentResult(amount);
                }
                default -> null;
            });
        }

        CampaignFleetAPI player(boolean ability) {
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? ability ? actorCredits : hostCredits : null);
            var data = proxy(FleetDataAPI.class, (name, args) -> null);
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getContainingLocation" -> atAcademy ? academyLocation : system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(10, 0);
                case "hasAbility" -> ability;
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
        }

        boolean deliver(String owner, String dock) {
            return NativeTransverseJump.deliver(sector, mission, "tj", owner, dock::equals, transfers);
        }
    }

    private static final class Merc {
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>(Map.of("$gaTJ_merc", true)));
        final ArrayList<CampaignFleetAPI> assignments = new ArrayList<>();
        final CampaignFleetAPI fleet;

        Merc(String id) {
            var ai = proxy(CampaignFleetAIAPI.class, (name, args) -> null);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId" -> id;
                case "getMemoryWithoutUpdate" -> memory;
                case "getAI" -> ai;
                case "getFaction" -> proxy(com.fs.starfarer.api.campaign.FactionAPI.class, (key, unused) -> null);
                case "addAssignmentAtStart" -> {
                    assertEquals(FleetAssignment.INTERCEPT, args[0]);
                    assignments.add((CampaignFleetAPI) args[1]);
                    yield null;
                }
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            var value = values.apply(method.getName(), args);
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
