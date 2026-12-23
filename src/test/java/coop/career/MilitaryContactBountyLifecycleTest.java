package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.DifficultyChoice;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.Stage;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBountyCreator;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBDerelict;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBDeserter;
import com.fs.starfarer.api.impl.campaign.missions.cb.CBPirate;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator;
import com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.UnderworldCustomBounty;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionWithBarEvent;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.loading.BarEventSpec;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.api.util.MutableValue;
import coop.fleet.CoopGuestMirrorHandle;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Real contact hubs and mission lifecycle with deterministic substitutes for fleet generation. */
class MilitaryContactBountyLifecycleTest {
    @ParameterizedTest
    @EnumSource(DifficultyChoice.class)
    void guestsAtDifferentPortsAcceptIndependentNativeTiers(DifficultyChoice tier) {
        try (var world = new World(List.of(new CBPirate(), new CBDeserter(), new CBDerelict()))) {
            var east = world.east.request(tier);
            var west = world.west.request(DifficultyChoice.values()[(tier.ordinal() + 1) % 3]);
            var eastCard = world.prepare(world.east, east);
            var westCard = world.prepare(world.west, west);
            assertNotEquals(eastCard.target(), westCard.target());
            assertTrue(eastCard.target().startsWith("east-"));
            assertTrue(westCard.target().startsWith("west-"));
            assertEquals("原版报价已变化，请刷新", world.offers.select("B", eastCard, "ACCEPT_MCB"));
            world.accept(world.west, west, westCard);
            world.accept(world.east, east, eastCard);
            assertEquals(2, world.intel.stream().filter(BaseCustomBounty.class::isInstance).count());
            assertEquals(Set.of(eastCard.target(), westCard.target()), world.fleets.keySet());
        }
    }

    @Test
    void failedNativeGenerationDoesNotStrandTheContactOrItsPartialFleet() {
        try (var world = new World(List.of(new CBPirate(), new CBDeserter(), new CBDerelict()))) {
            var east = world.east.request(DifficultyChoice.LOW);
            var west = world.west.request(DifficultyChoice.NORMAL);
            var westCard = world.prepare(world.west, west);
            world.interruptNextGeneration = true;
            assertEquals("暂无法核对原版军事赏金", world.offers.prepare("A", world.east.actor, east));
            assertFalse(world.east.personMemory.contains(east.ref()));
            assertTrue(world.fleets.keySet().stream().noneMatch(id -> id.startsWith("east-")));
            assertEquals(westCard, world.offers.cards("B").get(0));
            world.accept(world.east, east, world.prepare(world.east, east));
            world.accept(world.west, west, westCard);
        }
    }

    @Test
    void staleNativeReferenceSurvivesCleanupOfAnOlderPendingOffer() {
        try (var world = new World(List.of(new CBPirate(), new CBDeserter(), new CBDerelict()))) {
            var old = world.east.request(DifficultyChoice.HIGH);
            world.prepare(world.east, old);
            var newer = new MilitaryCustomBounty();
            world.east.personMemory.set(old.ref(), newer);
            world.offers.advance();
            assertSame(newer, world.east.personMemory.get(old.ref()));
            assertTrue(world.offers.cards("A").isEmpty());
            assertTrue(world.fleets.isEmpty());
        }
    }

    static final class World implements AutoCloseable {
        final String missionId;
        final String contactTag;
        final List<CustomBountyCreator> tiers;
        final SectorAPI oldSector = Global.getSector();
        final SettingsAPI oldSettings = Global.getSettings();
        final FactoryAPI oldFactory = Global.getFactory();
        final List<CustomBountyCreator> creators;
        final List<CustomBountyCreator> oldCreators;
        final int oldMinOffers, oldMaxOffers, oldPriorityOffers;
        final Map<String, Object> save = new HashMap<>();
        final Map<String, CampaignFleetAPI> fleets = new HashMap<>();
        final List<Object> intel = new ArrayList<>();
        final List<Object> scripts = new ArrayList<>();
        final MemoryAPI sectorMemory = memory(new HashMap<>());
        final FactionAPI faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "hegemony" : null);
        final RelationshipAPI standing = proxy(RelationshipAPI.class, (method, args) -> null);
        final MutableValue credits = new MutableValue(0);
        final Vector2f hostHyperspace = new Vector2f(500_000, 500_000);
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getCredits" -> credits;
            case "getStacksCopy" -> List.of();
            default -> null;
        });
        final Port east;
        final Port west;
        final SectorAPI sector;
        final CoopMilitaryBountyOffers offers;
        final PortsideBarData bar;
        BaseCustomBounty generated;
        int generatedTiers;
        int serial;
        boolean interruptNextGeneration;

        World(List<CustomBountyCreator> tiers) {
            this("mcb", tiers);
        }

        World(String missionId, List<CustomBountyCreator> tiers) {
            this.missionId = missionId;
            this.tiers = tiers;
            boolean military = "mcb".equals(missionId);
            contactTag = military ? Tags.CONTACT_MILITARY : Tags.CONTACT_UNDERWORLD;
            creators = military ? MilitaryCustomBounty.CREATORS : UnderworldCustomBounty.CREATORS;
            oldCreators = List.copyOf(creators);
            Class<?> missionClass = military ? MilitaryCustomBounty.class : UnderworldCustomBounty.class;
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var spec = spec(missionClass, missionId, contactTag);
            var barSpec = barSpec(missionClass, missionId);
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getAllMissionSpecs" -> List.of(spec);
                case "getMissionSpec" -> spec;
                case "getBarEventSpec" -> barSpec;
                case "getAllBarEventSpecs" -> List.of();
                case "getColor" -> Color.WHITE;
                case "getInt" -> "contactMaxMissionsWithBonus".equals(args[0]) ? 3 : 1;
                case "getFloat" -> switch ((String) args[0]) {
                    case "contactMissionUpdateIntervalDays" -> 20f;
                    case "unitsPerLightYear" -> 2000f;
                    default -> 1f;
                };
                case "getInstanceOfScript" -> {
                    generatedTiers = 0;
                    generated = military ? new MilitaryCustomBounty() : new UnderworldCustomBounty();
                    yield generated;
                }
                default -> null;
            }));
            // The engine initializes these once. Other test sectors may have opened a contact earlier.
            oldMinOffers = BaseMissionHub.MIN_TO_SHOW;
            oldMaxOffers = BaseMissionHub.MAX_TO_SHOW;
            oldPriorityOffers = BaseMissionHub.MAX_TO_SHOW_WITH_BONUS;
            BaseMissionHub.MIN_TO_SHOW = 1;
            BaseMissionHub.MAX_TO_SHOW = 1;
            BaseMissionHub.MAX_TO_SHOW_WITH_BONUS = 1;
            Global.setFactory(proxy(FactoryAPI.class, (method, args) -> switch (method) {
                case "createCargo" -> cargo;
                case "createMemory" -> memory(new HashMap<>());
                default -> null;
            }));
            east = new Port("A", "east");
            west = new Port("B", "west");
            var important = proxy(ImportantPeopleAPI.class, (method, args) -> switch (method) {
                case "resetExcludeFromGetPerson" -> { completeGeneration(); yield null; }
                case "isLastGetPersonResultWasExistingPerson" -> true;
                case "getPerson" -> {
                    if (args.length == 1) yield east.person.getId().equals(args[0]) ? east.person
                            : west.person.getId().equals(args[0]) ? west.person : null;
                    var port = port(((MarketAPI) args[2]).getId());
                    yield proxy(ImportantPeopleAPI.PersonDataAPI.class,
                            (member, ignored) -> member.equals("getPerson") ? port.person : null);
                }
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> method.equals("getMarket") ? port(args[0]).market : null);
            var manager = proxy(IntelManagerAPI.class, (method, args) -> switch (method) {
                case "getIntel" -> intel.stream().filter(((Class<?>) args[0])::isInstance).toList();
                case "hasIntel" -> intel.contains(args[0]);
                case "addIntel" -> { intel.add(args[0]); yield null; }
                default -> null;
            });
            var clock = proxy(CampaignClockAPI.class, (method, args) -> switch (method) {
                case "getTimestamp" -> 314L;
                case "convertToDays" -> args[0];
                default -> null;
            });
            var host = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getLocationInHyperspace" -> hostHyperspace;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getEconomy" -> economy;
                case "getFaction" -> faction;
                case "getImportantPeople" -> important;
                case "getIntelManager" -> manager;
                case "getMemory", "getMemoryWithoutUpdate" -> sectorMemory;
                case "getPersistentData" -> save;
                case "getClock" -> clock;
                case "getEntityById" -> fleets.get(args[0]);
                case "getPlayerFleet" -> host;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add(args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
            new BarEventManager();
            bar = new PortsideBarData();
            east.connect();
            west.connect();
            creators.clear();
            creators.add(new FleetFactory());
            offers = new CoopMilitaryBountyOffers(sector, "host", () -> 1L, (player, market) -> port(market).player.equals(player));
        }

        private static PersonMissionSpec spec(Class<?> mission, String id, String tag) {
            try {
                return new PersonMissionSpec(new JSONObject().put("mission id", id).put("tagsAll", tag)
                        .put("plugin", mission.getName()));
            } catch (Exception badFixture) {
                throw new AssertionError(badFixture);
            }
        }

        private static BarEventSpec barSpec(Class<?> mission, String id) {
            try {
                return new BarEventSpec(new JSONObject().put("bar event id", id).put("plugin", mission.getName()));
            } catch (Exception badFixture) {
                throw new AssertionError(badFixture);
            }
        }

        HubMissionBarEventWrapper newBarEvent() {
            var event = new HubMissionBarEventWrapper(missionId);
            bar.addEvent(event);
            return event;
        }

        private Port port(Object id) { return east.id.equals(id) ? east : west; }

        private void completeGeneration() {
            if (generatedTiers != 3) return;
            generatedTiers = 0;
            try {
                var lookup = MethodHandles.privateLookupIn(BaseCustomBounty.class, MethodHandles.lookup());
                var fields = List.of("creatorLow", "creatorNormal", "creatorHigh");
                for (int i = 0; i < fields.size(); i++)
                    lookup.findSetter(BaseCustomBounty.class, fields.get(i), CustomBountyCreator.class).invoke(generated, tiers.get(i));
            } catch (Throwable failure) {
                throw new AssertionError(failure);
            }
        }

        CareerBoard.Card prepare(Port port, CoopMilitaryBountyOffers.Query request) {
            assertEquals("已核对原版赏金，请在生涯情报中确认", offers.prepare(port.player, port.actor, request));
            var card = offers.cards(port.player).get(0);
            assertEquals(CoopMilitaryBountyOffers.PREFIX + request.id(), card.id());
            assertEquals(port.player, card.owner());
            return card;
        }

        void accept(Port port, CoopMilitaryBountyOffers.Query request, CareerBoard.Card card) {
            var mission = (BaseCustomBounty) port.personMemory.get(request.ref());
            var quote = CoopVanillaRemnantBounty.quote(mission, request.difficulty());
            assertNotNull(quote);
            assertEquals(request.creator(), quote.creator());
            assertEquals(creditAmount(request.difficulty()), quote.credits());
            assertEquals(card.target(), quote.data().fleet.getId());
            assertEquals("已接取原版军事赏金", offers.select(port.player, card, "ACCEPT_MCB"));
            assertEquals(Stage.BOUNTY, mission.getCurrentStage());
            assertSame(mission, port.personMemory.get(request.ref()));
            assertTrue(scripts.contains(mission));
            var bound = CoopGuestMilitaryBounty.contracts(sector, port.player).get(0);
            assertEquals(card.target(), bound.target());
            assertEquals(card.target() + "-flag", bound.flagship());
            assertEquals(quote.credits(), bound.credits());
            assertEquals(0f, credits.get());
        }

        static int creditAmount(DifficultyChoice difficulty) { return 10000 * (difficulty.ordinal() + 1); }

        @Override public void close() {
            CoopGuestMirrorHandle.clearIfSame(east.player, east.actor);
            CoopGuestMirrorHandle.clearIfSame(west.player, west.actor);
            creators.clear();
            creators.addAll(oldCreators);
            BaseMissionHub.MIN_TO_SHOW = oldMinOffers;
            BaseMissionHub.MAX_TO_SHOW = oldMaxOffers;
            BaseMissionHub.MAX_TO_SHOW_WITH_BONUS = oldPriorityOffers;
            Global.setFactory(oldFactory);
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }

        final class Port {
            final String player;
            final String id;
            final StarSystemAPI system;
            final MarketAPI market;
            final PersonAPI person;
            final SectorEntityToken port;
            final CampaignFleetAPI actor;
            final MemoryAPI personMemory = memory(new HashMap<>());
            final MemoryAPI portMemory = memory(new HashMap<>());
            final Vector2f position = new Vector2f(10, 20);
            final Vector2f coordinates = new Vector2f(50, 50);
            final Vector2f fleetCoordinates = new Vector2f(50, 50);
            BaseMissionHub hub;

            Port(String player, String id) {
                this.player = player;
                this.id = id;
                var directory = proxy(CommDirectoryAPI.class, (method, args) -> null);
                system = proxy(StarSystemAPI.class, (method, args) -> method.equals("getName") ? id : null);
                port = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                    case "getMarket" -> market();
                    case "getActivePerson" -> person();
                    case "getMemoryWithoutUpdate" -> portMemory;
                    case "getContainingLocation" -> system;
                    case "getLocation" -> position;
                    case "getLocationInHyperspace" -> coordinates;
                    default -> null;
                });
                market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                    case "getId" -> id;
                    case "isInEconomy" -> true;
                    case "getFaction" -> faction;
                    case "getFactionId" -> faction.getId();
                    case "getName" -> id;
                    case "getCommDirectory" -> directory;
                    case "getPrimaryEntity" -> port;
                    case "getStarSystem" -> system;
                    case "getLocationInHyperspace" -> position;
                    default -> null;
                });
                person = proxy(PersonAPI.class, (method, args) -> switch (method) {
                    case "getId" -> id + "-contact";
                    case "getNameString" -> "Officer " + id;
                    case "getName" -> new FullName("Officer", id, FullName.Gender.MALE);
                    case "getGender" -> FullName.Gender.MALE;
                    case "getFaction" -> faction;
                    case "getMarket" -> { completeGeneration(); yield market; }
                    case "getMemory", "getMemoryWithoutUpdate" -> personMemory;
                    case "getTags" -> Set.of(contactTag);
                    case "getImportance" -> PersonImportance.HIGH;
                    case "getRelToPlayer" -> standing;
                    case "getManOrWoman" -> "man";
                    default -> null;
                });
                actor = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                    case "isAlive" -> true;
                    case "getContainingLocation" -> system;
                    case "getLocation" -> position;
                    case "getLocationInHyperspace" -> fleetCoordinates;
                    default -> null;
                });
            }

            private MarketAPI market() { return market; }
            private PersonAPI person() { return person; }

            void connect() {
                hub = new BaseMissionHub(person);
                BaseMissionHub.set(person, hub);
                var contact = new ContactIntel(person, market);
                contact.setState(ContactIntel.ContactState.NON_PRIORITY);
                intel.add(contact);
                CoopGuestMirrorHandle.publish(player, actor);
            }

            CoopMilitaryBountyOffers.Query request(DifficultyChoice difficulty) {
                var scope = Map.of(MemKeys.LOCAL, personMemory, MemKeys.ENTITY, portMemory);
                hub.updateOfferedMissions(null, scope);
                assertEquals(1, hub.getOfferedMissions().size());
                var request = nativeSelection(difficulty, scope, false);
                hub.doCleanup(null, scope);
                assertFalse(personMemory.contains(request.ref()));
                return request;
            }

            CoopMilitaryBountyOffers.Query barRequest(HubMissionBarEventWrapper event, DifficultyChoice difficulty) {
                assertTrue(event.shouldShowAtMarket(market));
                event.getMission().createAndAbortIfFailed(market, true);
                completeGeneration();
                assertFalse(event.getMission().isMissionCreationAborted());
                portMemory.set("$BarCMD", new BarCMD());
                var scope = Map.of(MemKeys.LOCAL, personMemory, MemKeys.ENTITY, portMemory);
                var request = nativeSelection(difficulty, scope, true);
                event.abortMission();
                portMemory.unset("$BarCMD");
                return request;
            }

            private CoopMilitaryBountyOffers.Query nativeSelection(DifficultyChoice difficulty, Map<String, MemoryAPI> scope, boolean bar) {
                personMemory.set("$missionId", missionId);
                personMemory.set("$" + missionId + "_difficulty", difficulty.name());
                var dialog = proxy(InteractionDialogAPI.class, (method, args) -> method.equals("getInteractionTarget") ? port : null);
                var request = CoopMilitaryBountyOffers.nativeSelection(dialog, scope, bar);
                assertNotNull(request);
                return CoopMilitaryBountyOffers.Query.read(request.wire());
            }
        }

        private final class FleetFactory extends BaseCustomBountyCreator {
            @Override public CustomBountyData createBounty(MarketAPI market, HubMissionWithBarEvent mission,
                                                            int difficulty, Object stage) {
                if (interruptNextGeneration && generatedTiers == 1) {
                    interruptNextGeneration = false;
                    throw new IllegalStateException("interrupted native fleet generation");
                }
                String id = market.getId() + "-" + ++serial;
                var mem = memory(new HashMap<>());
                var tags = new HashSet<String>();
                var listeners = new ArrayList<Object>();
                var commander = proxy(PersonAPI.class, (method, args) -> null);
                var flagship = proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
                    case "getCaptain" -> commander;
                    case "getId" -> id + "-flag";
                    default -> null;
                });
                var fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                    case "getName", "getId" -> id;
                    case "isAlive" -> true;
                    case "getContainingLocation" -> market.getStarSystem();
                    case "getFaction" -> faction;
                    case "getCommander" -> commander;
                    case "getFlagship" -> flagship;
                    case "getMemoryWithoutUpdate", "getMemory" -> mem;
                    case "hasTag" -> tags.contains(args[0]);
                    case "addTag" -> { tags.add((String) args[0]); yield null; }
                    case "removeTag" -> { tags.remove(args[0]); yield null; }
                    case "getEventListeners" -> listeners;
                    case "addEventListener" -> { listeners.add(args[0]); yield null; }
                    default -> null;
                });
                fleets.put(id, fleet);
                var data = new CustomBountyData();
                data.difficulty = difficulty;
                data.system = market.getStarSystem();
                data.market = market;
                data.stage = stage;
                data.custom1 = market;
                data.fleet = fleet;
                data.baseReward = creditAmount(DifficultyChoice.values()[generatedTiers++]);
                data.repPerson = 0;
                data.repFaction = 0;
                BaseHubMission.Abortable remove = (aborted, accepted) -> fleets.remove(id, fleet);
                data.abortWhenOtherVersionAccepted.add(remove);
                mission.getChanges().add(remove);
                return data;
            }
        }
    }
}
