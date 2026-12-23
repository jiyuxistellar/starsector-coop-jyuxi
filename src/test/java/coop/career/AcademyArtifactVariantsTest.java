package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Stage;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact.Variation;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class AcademyArtifactVariantsTest {
    @ParameterizedTest
    @CsvSource({"BASIC, none", "REMNANTS, dispersed", "REMNANTS, owner", "REMNANTS, teammate", "PIRATES, teammate", "SCAVENGER, teammate"})
    void aNativeOfferProducesOneArtifactAndOneReturnAcrossReloads(Variation variant, String encounter) throws Exception {
        var previousSector = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        Global.setFactory(AcademyMainStoryTest.bairdFactory());
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
        try {
            var f = new Room(variant);
            var quoted = f.authority.cards("A").stream().filter(card -> card.id().startsWith(AcademyResearchOffers.OFFER)).findFirst().orElseThrow();
            var stale = f.authority.cards("B").stream().filter(card -> card.id().equals(quoted.id())).findFirst().orElseThrow();
            f.choose("A", quoted, AcademyResearchOffers.ACCEPT, "已接取");
            assertTrue(f.board().apply("B", "race-offer", stale.id(), stale.revision(), AcademyResearchOffers.ACCEPT).contains("变化"));
            assertEquals(Stage.GO_TO_DERELCIT, f.mission.getCurrentStage());
            f.id = NativeCareerMissions.savedIdentity(f.sector, f.mission);
            assertNotNull(f.id);
            f.reload();

            String holder = "A";
            if (variant == Variation.REMNANTS) {
                var oldA = f.card("A");
                f.choose("A", oldA, "RELEASE", "已处理");
                f.reload();
                var race = f.card("C");
                f.choose("B", f.card("B"), "TAKE", "已处理");
                assertTrue(f.board().apply("C", "race-transfer", race.id(), race.revision(), "TAKE").contains("变化"));
                holder = "B";
            }
            f.positions.put(holder, f.wreckPosition);
            f.locations.put(holder, f.system);
            f.locations.put("C", f.system);
            f.positions.put("C", f.wreckPosition);
            f.reload();
            f.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H");
            assertTrue(new CoopAcademyArtifactPickup().execute("wreck", null, List.of(), Map.of()));
            if (variant == Variation.BASIC || variant == Variation.REMNANTS) {
                var choice = CoopAcademyArtifactPickup.CHOICE;
                assertTrue(f.board().apply("C", "off-roster", f.id, f.card(holder).revision(), choice).contains("变化"));
                if (variant == Variation.REMNANTS) {
                    var threat = f.defender(new Vector2f(2_000, 0));
                    f.systemFleets.add(threat);
                    var offered = f.card(holder);
                    threat.getLocation().set(f.wreckPosition);
                    assertTrue(f.board().apply(holder, "near-threat", offered.id(), offered.revision(), choice).contains("敌情"));
                    if ("dispersed".equals(encounter)) {
                        threat.getMemoryWithoutUpdate().set(MemFlags.MEMORY_KEY_RECENTLY_DEFEATED_BY_PLAYER, true);
                    } else {
                        String victor = "owner".equals(encounter) ? holder : "C";
                        f.settleVictory("remnant-after-return", victor, Set.of(victor), threat.getId());
                        f.reload();
                        assertTrue(f.board().apply(holder, "still-near", offered.id(), offered.revision(), choice).contains("敌情"));
                        f.systemFleets.remove(threat);
                    }
                    f.reload();
                }
                f.choose(holder, f.card(holder), choice, "任务物件");
            } else {
                String action = variant == Variation.PIRATES ? CoopAcademyArtifactPickup.TAKE_CREW : CoopAcademyArtifactPickup.FOLLOW_LEAD;
                f.choose(holder, f.card(holder), action, "已调查");
                var branch = variant == Variation.PIRATES ? Stage.GET_IT_FROM_PIRATES : Stage.GET_IT_FROM_SCAVENGER;
                assertEquals(branch, f.mission.getCurrentStage());
                if (variant == Variation.SCAVENGER) assertSame(f.nearJump, f.chosenJump);
                assertEquals("BEFORE", f.custody().get(f.id).state());
                f.reload();
                assertEquals(1, f.spawned);
                if (variant == Variation.PIRATES) {
                    var bonus = f.transfers.pending("A").stream().filter(e -> Commodities.CREW.equals(e.item())).toList();
                    assertEquals(1, bonus.size());
                    assertEquals(1, bonus.get(0).quantity());
                    assertTrue(f.transfers.pending("B").isEmpty());
                }
                f.settleVictory("won-" + variant, "C", Set.of(holder, "C"), f.originalFleet.getId());
                f.reload();
            }
            assertEquals(Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            assertEquals(holder, f.custody().get(f.id).holder());
            assertFalse(f.card("C").choices().stream().anyMatch(choice -> "RETURN_WIDGET".equals(choice.id())));
            String deliverer = holder;
            if (variant == Variation.PIRATES) {
                f.disconnect("A");
                f.choose("B", f.card("B"), "ESCROW", "交付权已转入");
                assertEquals("B", f.custody().get(f.id).executor());
                f.disconnect("B");
                f.choose("C", f.card("C"), "ESCROW", "交付权已转入");
                assertEquals("C", f.custody().get(f.id).executor());
                deliverer = "C";
            }
            f.locations.put(deliverer, f.academy);
            f.positions.put(deliverer, new Vector2f());
            f.reload();
            var delivery = f.card(deliverer);
            for (String other : List.of("H", "A", "B", "C")) {
                if (!deliverer.equals(other))
                    assertTrue(f.board().apply(other, "wrong-delivery-" + other, delivery.id(), delivery.revision(), "RETURN_WIDGET").contains("变化"));
            }
            assertEquals(Stage.RETURN_TO_ACADEMY, f.mission.getCurrentStage());
            f.choose(deliverer, delivery, "RETURN_WIDGET", "已完成");
            assertEquals(Stage.COMPLETED, f.mission.getCurrentStage());
            assertTrue(f.mission.getResult().success);
            assertEquals(8_000, f.mission.getResult().reward);
            assertEquals(1_200, f.mission.getResult().xp);
            f.reload();
            assertTrue(f.board().apply(deliverer, "repeat", delivery.id(), delivery.revision(), "RETURN_WIDGET").contains("变化"));
            assertEquals("DELIVERED", f.custody().get(f.id).state());
            assertEquals(deliverer, f.custody().get(f.id).executor());
            assertEquals(8_000f, f.hostCredits.get());
            assertEquals(1_200L, f.hostXp);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previousSector);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    private static final class Room {
        final Map<String, Object> save = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final SectorAPI engine = CareerEngineFixture.sector(save, intel);
        final SectorAPI sector;
        final MemoryAPI global = engine.getMemoryWithoutUpdate();
        final Map<String, SectorEntityToken> entities = new HashMap<>();
        final List<SectorEntityToken> jumps = new ArrayList<>();
        final Map<String, Vector2f> positions = new HashMap<>();
        final Map<String, LocationAPI> locations = new HashMap<>();
        final Set<String> connected = new HashSet<>(Set.of("A", "B", "C"));
        final List<CampaignFleetAPI> systemFleets = new ArrayList<>();
        final LocationAPI academy = proxy(LocationAPI.class, (name, args) -> "getFleets".equals(name) ? List.of() : null);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> switch (name) {
            case "getId", "getNameWithNoType", "getNameWithLowercaseTypeShort" -> "wreck-system";
            case "getJumpPoints" -> jumps;
            case "getFleets" -> systemFleets;
            default -> null;
        });
        final Vector2f wreckPosition = new Vector2f(100, 0);
        final MutableValue hostCredits = new MutableValue(0);
        final GADerelictArtifact mission = new GADerelictArtifact();
        final SectorEntityToken nearJump;
        final CampaignFleetAPI originalFleet;
        long hostXp;
        long time = 100;
        int spawned;
        SectorEntityToken chosenJump;
        String id;
        NativeCareerMissions authority;
        CareerTransfers transfers;

        Room(Variation variant) throws Exception {
            for (String actor : List.of("H", "A", "B", "C")) {
                locations.put(actor, academy);
                positions.put(actor, new Vector2f());
                if (!actor.equals("H")) CoopGuestMirrorHandle.publish(actor, ship(actor, null));
            }
            var station = token("station_galatia_academy", academy, new Vector2f());
            var wreck = token("original-derelict", system, wreckPosition);
            nearJump = token("near-guest-jump", system, new Vector2f(135, 0));
            jumps.add(token("other-jump", system, new Vector2f(800, 0)));
            jumps.add(nearJump);
            entities.remove(nearJump.getId());
            var fleetMarker = memory(new HashMap<>());
            originalFleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "original-widget-fleet";
                case "getContainingLocation" -> system;
                case "getLocation" -> wreckPosition;
                case "getMemoryWithoutUpdate" -> fleetMarker;
                case "isAlive" -> true;
                default -> null;
            });
            entities.put(originalFleet.getId(), originalFleet);
            var directory = proxy(CommDirectoryAPI.class, (method, args) -> "getEntryForPerson".equals(method)
                    ? proxy(CommDirectoryEntryAPI.class, (name, values) -> false) : null);
            var site = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "galatia_academy";
                case "getPrimaryEntity" -> station;
                case "getLocationInHyperspace" -> new Vector2f();
                case "getCommDirectory" -> directory;
                default -> null;
            });
            var contactMemory = memory(new HashMap<>());
            var contact = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> People.SEBESTYEN;
                case "getMarket" -> site;
                case "getMemoryWithoutUpdate" -> contactMemory;
                default -> null;
            });
            var hub = new BaseMissionHub(contact);
            hub.getOfferedMissions().add(mission);
            contactMemory.set(BaseMissionHub.KEY, hub);
            var characterMemory = memory(new HashMap<>(Map.of("$metBaird", true)));
            var character = proxy(CharacterDataAPI.class, (method, args) -> method.startsWith("getMemory") ? characterMemory : null);
            var host = ship("H", proxy(CargoAPI.class, (method, args) -> "getCredits".equals(method) ? hostCredits : null));
            var stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> {
                if ("addXP".equals(method)) hostXp += (long) args[0];
                return null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getEntityById" -> entities.get(args[0]);
                case "getPlayerFleet" -> host;
                case "getPlayerStats" -> stats;
                case "getImportantPeople" -> proxy(ImportantPeopleAPI.class, (name, values) -> People.SEBESTYEN.equals(values[0]) ? contact : null);
                case "getCharacterData" -> character;
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> global;
                case "getIntelManager" -> engine.getIntelManager();
                case "getListenerManager" -> engine.getListenerManager();
                default -> null;
            });
            Global.setSector(sector);
            mission.setMissionId("gaDA");
            mission.setName("废船物件回收");
            mission.setPersonOverride(contact);
            mission.setCreator(proxy(HubMissionCreator.class, (name, args) -> "getSpecId".equals(name) ? "gaDA" : null));
            mission.setStartingStage(Stage.GO_TO_DERELCIT);
            mission.setSuccessStage(Stage.COMPLETED);
            mission.setCreditReward(8_000);
            mission.setXPReward(1_200);
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "widget", "a test article");
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "variation", variant);
            NativeContactProductionLifecycleTest.field(GADerelictArtifact.class, mission, "entity", wreck);
            mission.makeImportant(wreck, "$gaDA_entity", Stage.GO_TO_DERELCIT);
            mission.makeImportant(contact, "$gaDA_returnHere", Stage.RETURN_TO_ACADEMY);
            mission.connectWithGlobalFlag(Stage.GO_TO_DERELCIT, Stage.GET_IT_FROM_PIRATES, "$gaDA_piratesTookIt");
            mission.connectWithGlobalFlag(Stage.GO_TO_DERELCIT, Stage.GET_IT_FROM_SCAVENGER, "$gaDA_scavengerTookIt");
            mission.setStageOnGlobalFlag(Stage.RETURN_TO_ACADEMY, "$gaDA_gotWidget");
            mission.connectWithGlobalFlag(Stage.RETURN_TO_ACADEMY, Stage.COMPLETED, "$gaDA_returnedWidget");
            if (variant == Variation.PIRATES || variant == Variation.SCAVENGER) {
                var branch = variant == Variation.PIRATES ? Stage.GET_IT_FROM_PIRATES : Stage.GET_IT_FROM_SCAVENGER;
                mission.beginStageTrigger(branch);
                if (variant == Variation.SCAVENGER) mission.triggerPickLocationAtClosestToPlayerJumpPoint(system);
                mission.triggerCustomAction(context -> {
                    chosenJump = context.jumpPoint;
                    mission.makeImportant(originalFleet, variant == Variation.PIRATES ? "$gaDA_pirate" : "$gaDA_scavenger", branch);
                    spawned++;
                });
                mission.endTrigger();
            }
            global.set("$gaDA_ref", mission);
            reload();
        }

        private SectorEntityToken token(String id, LocationAPI at, Vector2f pos) {
            var flags = memory(new HashMap<>());
            var token = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId", "getName" -> id;
                case "getStarSystem" -> at == system ? system : null;
                case "getContainingLocation" -> at;
                case "getLocation", "getLocationInHyperspace" -> pos;
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                default -> null;
            });
            entities.put(id, token);
            return token;
        }

        private CampaignFleetAPI ship(String id, CargoAPI cargo) {
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> id;
                case "getContainingLocation" -> locations.get(id);
                case "getLocation" -> positions.get(id);
                case "getLogistics" -> proxy(FleetLogisticsAPI.class, (name, values) -> 1f);
                case "getCargo" -> cargo;
                case "isAlive" -> true;
                case "getVisibilityLevelTo" -> SectorEntityToken.VisibilityLevel.COMPOSITION_DETAILS;
                default -> null;
            });
        }

        CampaignFleetAPI defender(Vector2f position) {
            var flags = memory(new HashMap<>());
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "remnant-patrol";
                case "getLocation" -> position;
                case "getContainingLocation" -> system;
                case "getMemoryWithoutUpdate" -> flags;
                case "isHostileTo" -> true;
                case "getAI" -> proxy(CampaignFleetAIAPI.class, (name, values) ->
                        "pickEncounterOption".equals(name) ? CampaignFleetAIAPI.EncounterOption.ENGAGE : null);
                case "getFaction" -> proxy(FactionAPI.class, (name, values) -> null);
                case "getFleetData" -> proxy(FleetDataAPI.class, (name, values) -> "getMembersListCopy".equals(name)
                        ? List.of(HamatsuEscrowTest.ship("enemy", "wolf")) : null);
                default -> null;
            });
        }

        void settleVictory(String round, String victor, Set<String> players, String target) {
            CoopEncounterRounds.seal(save, round, "", victor, victor, players, Set.of(target));
            CoopEncounterRounds.confirmCasualties(save, round, victor, target, 10L, Set.of("lost-stock-member"));
            CoopEncounterRounds.confirmDefeat(save, round, victor, target, 10L);
            assertNotNull(CoopEncounterRounds.settleDefeatReturn(save, round, victor, target));
            assertNotNull(CoopEncounterRounds.settleCasualtyReturn(save, round, victor, target));
        }

        void reload() {
            transfers = new CareerTransfers(save, "room");
            authority = new NativeCareerMissions(sector, "H", connected::contains, () -> time, () -> 10,
                    transfers, new CareerEntitlements(save, transfers, null), (actor, market) -> true);
            authority.scan();
        }

        void disconnect(String actor) {
            connected.remove(actor);
            CoopGuestMirrorHandle.clearIfSame(actor, CoopGuestMirrorHandle.current(actor));
            reload();
            time += 12;
            reload();
        }

        ResearchCustody custody() { return new ResearchCustody(save); }

        CareerBoard.Card card(String actor) {
            return authority.cards(actor).stream().filter(row -> row.id().equals(id)).findFirst().orElseThrow();
        }

        CareerBoard board() {
            return new CareerBoard(save, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String actor) { return authority.cards(actor); }
                @Override public String execute(String actor, CareerBoard.Card row, String action) { return authority.execute(actor, row, action); }
            });
        }

        void choose(String actor, CareerBoard.Card row, String action, String message) {
            String result = board().apply(actor, action + "-" + time, row.id(), row.revision(), action);
            assertTrue(result.contains(message), result + " " + row.choices());
        }
    }
}
