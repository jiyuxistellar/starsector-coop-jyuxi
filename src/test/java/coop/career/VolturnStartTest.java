package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.ANewHope;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.BeginMission;
import com.fs.starfarer.api.util.Misc;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class VolturnStartTest {
    @Test void nativeAsharuOfferProtectsBothFaresAcrossHandoverAndReconnect() {
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        try {
            for (boolean higherFare : new boolean[]{false, true}) {
                var local = new Room();
                Global.setSector(local.sector);
                local.preview(higherFare);
                var offer = VolturnStart.fromDialog(local.sector, local.dialog, local.scopes);
                assertNotNull(offer);
                assertEquals(higherFare, offer.highFare());
                assertEquals(offer, VolturnStart.Passage.read(CoopJson.parseObject(json(offer.wire()))));
                assertNull(VolturnStart.fromDialog(local.sector, local.dialog, Map.of()));
                local.contact.set(null);
                assertNull(VolturnStart.fromDialog(local.sector, local.dialog, local.scopes));
                local.contact.set(local.robed);
                VolturnStart.discardPreview(local.sector);
                assertFalse(local.memory.contains(VolturnInterception.REF));
                assertFalse(local.memory.contains(BeginMission.TEMP_MISSION_KEY));

                var room = new Room();
                Global.setSector(room.sector);
                CoopGuestMirrorHandle.publish("A", room.first);
                CoopGuestMirrorHandle.publish("B", room.second);
                try {
                    var passage = room.passage();
                    assertNull(VolturnStart.accept(room.sector, passage, "A", offer, false));
                    assertNull(VolturnStart.accept(room.sector, passage, "B", offer, true));
                    assertEquals("ACCEPTED", VolturnStart.accept(room.sector, passage, "A", offer, true));
                    var mission = assertInstanceOf(ANewHope.class, room.memory.get(VolturnInterception.REF));
                    assertEquals(ANewHope.Stage.GO_TO_VOLTURN, mission.getCurrentStage());
                    assertEquals(List.of(mission), room.intel);
                    assertEquals(List.of(mission), room.scripts);
                    String id = NativeCareerMissions.savedIdentity(room.sector, mission);
                    assertEquals("A", CareerBoard.table(room.save, "owners").get(id));
                    var firstTrigger = mission.getTriggers().get(0);
                    assertFalse(firstTrigger.getCondition().conditionsMet());
                    assertEquals("TAKEN", VolturnStart.accept(room.sector, passage, "B", offer, true));
                    assertEquals("ACCEPTED", VolturnStart.accept(room.sector, room.passage(), "A", offer, false));

                    var controller = room.controller();
                    controller.scan();
                    assertSame(mission, controller.activeIntel().get(id));
                    var card = CareerBoard.Card.of(id, 4, "伏尔图恩之旅", "乘客已登舰", "A", "volturn", "进行中", "rev", List.of());
                    assertEquals("已处理", controller.execute("A", card, "RELEASE"));
                    room.firstLocation.set(room.volturn);
                    assertFalse(firstTrigger.getCondition().conditionsMet());
                    var reloaded = room.controller();
                    reloaded.scan();
                    assertEquals("已处理", reloaded.execute("H", card, "TAKE"));
                    assertTrue(firstTrigger.getCondition().conditionsMet());
                    assertEquals("已处理", reloaded.execute("H", card, "RELEASE"));
                    assertFalse(firstTrigger.getCondition().conditionsMet());
                    assertEquals("已处理", reloaded.execute("B", card, "TAKE"));
                    assertFalse(firstTrigger.getCondition().conditionsMet());
                    room.secondLocation.set(room.volturn);
                    assertTrue(firstTrigger.getCondition().conditionsMet());
                    room.docked.set(true);
                    CoopGuestMirrorHandle.clearIfSame("B", room.second);
                    assertFalse(firstTrigger.getCondition().conditionsMet());
                    assertNull(room.passage().available(id, mission, "B", "B"));
                    CoopGuestMirrorHandle.publish("B", room.second);
                    assertTrue(firstTrigger.getCondition().conditionsMet());
                    assertNull(room.passage().available(id, mission, "B", "A"));
                    room.inBattle.set(true);
                    assertNull(room.passage().available(id, mission, "B", "B"));
                    room.inBattle.set(false);
                    var delivery = room.passage().available(id, mission, "B", "B");
                    assertNotNull(delivery);
                    if (higherFare) room.memory.set("$anh_handedOverRobedMan", true);
                    reloaded.execute("B", card, delivery.id());
                    assertEquals(ANewHope.Stage.COMPLETED, mission.getCurrentStage());
                    assertTrue(room.memory.getBoolean(higherFare ? "$anh_deliveredKid" : "$anh_deliveredBoth"));
                    var receipts = room.transfers.pending("B");
                    var cold = room.controller();
                    cold.scan();
                    cold.execute("A", card, delivery.id());
                    cold.execute("B", card, delivery.id());
                    assertEquals(receipts, room.transfers.pending("B"));
                    assertEquals(higherFare ? 17_000 : 10_000, room.transfers.pending("B").get(0).quantity());
                    assertEquals(1, room.transfers.pending("B").size());
                    assertTrue(room.transfers.pending("A").isEmpty());
                    assertTrue(room.transfers.pending("H").isEmpty());
                } finally {
                    CoopGuestMirrorHandle.clearIfSame("A", room.first);
                    CoopGuestMirrorHandle.clearIfSame("B", room.second);
                }
            }
        } finally {
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"A", "B"})
    void actualPatrolChoicesAndCostsRemainWithThePassengerHolderWhenTheAuthorityReloads(String holder) {
        String other = "A".equals(holder) ? "B" : "A";
        var oldSector = Global.getSector();
        var oldFactory = Global.getFactory();
        var oldSettings = Global.getSettings();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(ApiProxies.whiteSettings());
        try {
            for (String answer : List.of("MAN", "ALL", "BLUFF", "SEARCH", "REFUSE")) {
                var room = new Room();
                Global.setSector(room.sector);
                CoopGuestMirrorHandle.publish("A", room.first);
                CoopGuestMirrorHandle.publish("B", room.second);
                try {
                    var offer = new VolturnStart.Passage(UUID.randomUUID().toString(), true);
                    assertNull(VolturnStart.accept(room.sector, room.passage(), "B", offer, true));
                    assertEquals("ACCEPTED", VolturnStart.accept(room.sector, room.passage(), "A", offer, true));
                    var mission = assertInstanceOf(ANewHope.class, room.memory.get(VolturnInterception.REF));
                    String id = NativeCareerMissions.savedIdentity(room.sector, mission);
                    if ("B".equals(holder)) {
                        var controller = room.controller();
                        controller.scan();
                        var card = CareerBoard.Card.of(id, 4, "伏尔图恩之旅", "乘客已登舰", "A", "volturn", "进行中", "rev", List.of());
                        assertEquals("已处理", controller.execute("A", card, "RELEASE"));
                        var restored = room.controller();
                        restored.scan();
                        assertEquals("已处理", restored.execute("B", card, "TAKE"));
                    }
                    room.firstLocation.set(room.volturn);
                    room.secondLocation.set(room.volturn);
                    var nativeMemory = ApiProxies.memory(new HashMap<>(Map.of("$ahn_ref", mission, "$anh_diktatPatrol", true)));
                    var flags = (MemoryAPI) Proxy.newProxyInstance(MemoryAPI.class.getClassLoader(), new Class<?>[]{MemoryAPI.class},
                            (object, method, args) -> "getRequired".equals(method.getName()) ? Set.of() : method.invoke(nativeMemory, args));
                    var patrol = room.patrol(flags);
                    room.volturnFleets.add(patrol);
                    var firstTrigger = mission.getTriggers().remove(0);
                    var context = new MissionTrigger.TriggerActionContext(mission);
                    context.fleet = patrol;
                    firstTrigger.getActions().stream().filter(action -> action.getClass().getSimpleName().equals("Follow"))
                            .findFirst().orElseThrow().doAction(context);
                    assertEquals(holder, flags.getString(CoopMissionPursuit.OWNER));
                    assertTrue(room.passage().locked(id));
                    assertFalse(room.passage().release(id, mission, holder));
                    assertTrue(room.passage().fieldChoices(id, mission, other).isEmpty());
                    assertEquals(5, room.passage().fieldChoices(id, mission, holder).size());
                    if (!"REFUSE".equals(answer)) flags.set(Misc.FLEET_RETURNING_TO_DESPAWN, true);
                    String choice = "VOLTURN_PATROL_" + answer;
                    assertEquals("原伏尔图恩巡逻舰或乘客归属已变化",
                            room.passage().execute(id, mission, holder, other, choice).text());
                    room.passage().execute(id, mission, holder, holder, choice);
                    if (List.of("BLUFF", "SEARCH").contains(answer)) {
                        var debit = room.transfers.pending(holder).get(0);
                        assertEquals("BLUFF".equals(answer) ? NativeStoryPointReceipt.KIND : VolturnInterception.SEARCH, debit.kind());
                        room.transfers.acknowledge(other, debit.id(), "APPLIED");
                        var waiting = room.passage();
                        waiting.reconcile(Map.of(id, mission));
                        assertEquals("原伏尔图恩巡逻舰或乘客归属已变化", waiting.execute(id, mission, holder, holder, choice).text());
                        assertEquals(List.of(debit), room.transfers.pending(holder));
                        assertTrue(waiting.locked(id));
                        var crew = "A".equals(holder) ? room.firstCrew : room.secondCrew;
                        var bystander = "A".equals(holder) ? room.secondCrew : room.firstCrew;
                        var bearerFleet = "A".equals(holder) ? room.first : room.second;
                        var otherFleet = "A".equals(holder) ? room.second : room.first;
                        try {
                            assertEquals("REFUSED", bystander.apply(other, debit, otherFleet));
                            assertEquals("APPLIED", crew.apply(holder, debit, bearerFleet));
                            assertEquals("APPLIED", crew.apply(holder, debit, bearerFleet));
                        } finally {
                            Global.setSector(room.sector);
                        }
                        assertEquals("BLUFF".equals(answer) ? 3 : 4, crew.storyPoints);
                        assertEquals("SEARCH".equals(answer) ? 1 : 0, crew.crLoss.size());
                        assertTrue(crew.crLoss.stream().allMatch(loss -> loss < 0));
                        assertEquals(4, bystander.storyPoints);
                        assertTrue(bystander.crLoss.isEmpty());
                        room.transfers.acknowledge(holder, debit.id(), "APPLIED");
                    }
                    var reloaded = room.passage();
                    reloaded.reconcile(Map.of(id, mission));
                    reloaded.reconcile(Map.of(id, mission));
                    assertEquals("ALL".equals(answer), mission.getCurrentStage() == ANewHope.Stage.COMPLETED);
                    assertEquals("MAN".equals(answer), room.memory.getBoolean("$anh_handedOverRobedMan"));
                    assertEquals("ALL".equals(answer), room.memory.getBoolean("$anh_handedOverEveryone"));
                    assertEquals("BLUFF".equals(answer), room.memory.getBoolean("$anh_diktatPatrolBluffed"));
                    assertEquals("REFUSE".equals(answer), room.memory.getBoolean("$anh_diktatPatrolHostile"));
                    assertTrue(reloaded.fieldChoices(id, mission, holder).isEmpty());
                    var settled = room.transfers.pending(holder);
                    assertEquals("原伏尔图恩巡逻舰或乘客归属已变化", reloaded.execute(id, mission, holder, holder, choice).text());
                    assertEquals("原伏尔图恩巡逻舰或乘客归属已变化", reloaded.execute(id, mission, holder, other, choice).text());
                    assertEquals(settled, room.transfers.pending(holder));
                    assertEquals(2, settled.stream().filter(payment -> PersonalStoryStanding.KIND.equals(payment.kind())).count());
                    assertEquals(switch (answer) { case "MAN" -> 8000; case "ALL" -> 15000; default -> 0; },
                            settled.stream().filter(payment -> "CREDITS".equals(payment.kind()))
                                    .mapToInt(CareerTransfers.Effect::quantity).sum());
                    assertTrue(room.transfers.pending(other).isEmpty());
                    assertTrue(room.transfers.pending("H").isEmpty());
                    if ("REFUSE".equals(answer)) {
                        room.patrolAlive.set(false);
                        assertFalse(reloaded.locked(id));
                        room.docked.set(true);
                        var alive = "A".equals(holder) ? room.firstAlive : room.secondAlive;
                        alive.set(false);
                        assertNull(reloaded.available(id, mission, holder, holder));
                        alive.set(true);
                        CoopGuestMirrorHandle.publish(holder, "A".equals(holder) ? room.first : room.second);
                        assertNotNull(reloaded.available(id, mission, holder, holder));
                    }
                } finally {
                    CoopGuestMirrorHandle.clearIfSame("A", room.first);
                    CoopGuestMirrorHandle.clearIfSame("B", room.second);
                }
            }
        } finally {
            Global.setSector(oldSector);
            Global.setFactory(oldFactory);
            Global.setSettings(oldSettings);
        }
    }

    private static final class PassengerCrew {
        int storyPoints = 4;
        final List<Float> crLoss = new ArrayList<>();
        final CareerTransfers localTransfers = new CareerTransfers(new HashMap<>(), "H");
        final RepairTrackerAPI repair = proxy(RepairTrackerAPI.class, (method, args) -> switch (method) {
            case "getBaseCR" -> .7f;
            case "applyCREvent" -> { crLoss.add((Float) args[0]); yield null; }
            default -> null;
        });
        final FleetMemberAPI ship = proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getFleetPointCost" -> 12;
            case "getDeployCost" -> .12f;
            case "getRepairTracker" -> repair;
            default -> null;
        });
        final MutableCharacterStatsAPI stats = proxy(MutableCharacterStatsAPI.class, (method, args) -> switch (method) {
            case "isPlayerStats" -> true;
            case "getStoryPoints" -> storyPoints;
            case "spendStoryPoints" -> { storyPoints -= (Integer) args[0]; yield null; }
            default -> null;
        });

        String apply(String player, CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
            Global.setSector(proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> fleet;
                case "getPlayerStats" -> stats;
                default -> null;
            }));
            return localTransfers.apply(player, effect, fleet);
        }
    }

    private static final class Room {
        final Map<String, Object> save = new HashMap<>(Map.of(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "H"));
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>(Map.of("$daysSinceStart", 50f)));
        final MemoryAPI local = ApiProxies.memory(new HashMap<>(Map.of("$option", VolturnStart.OPTION, "$madeOffer", true)));
        final MemoryAPI player = ApiProxies.memory(new HashMap<>());
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.GLOBAL, memory, MemKeys.LOCAL, local, MemKeys.PLAYER, player);
        final List<Object> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final Map<String, MarketAPI> markets = new HashMap<>();
        final PersonAPI robed = proxy(PersonAPI.class, (method, args) -> "getId".equals(method) ? People.ROBEDMAN : null);
        final AtomicReference<PersonAPI> contact = new AtomicReference<>(robed);
        final AtomicBoolean inBattle = new AtomicBoolean(false);
        final AtomicBoolean docked = new AtomicBoolean(false);
        final AtomicBoolean firstAlive = new AtomicBoolean(true);
        final AtomicBoolean secondAlive = new AtomicBoolean(true);
        final AtomicBoolean patrolAlive = new AtomicBoolean(true);
        final StarSystemAPI asharu = system();
        final List<CampaignFleetAPI> volturnFleets = new ArrayList<>();
        final StarSystemAPI volturn = proxy(StarSystemAPI.class, (method, args) -> "getFleets".equals(method) ? List.copyOf(volturnFleets) : null);
        final StarSystemAPI elsewhere = system();
        final AtomicReference<LocationAPI> firstLocation = new AtomicReference<>(asharu);
        final AtomicReference<LocationAPI> secondLocation = new AtomicReference<>(elsewhere);
        final PassengerCrew firstCrew = new PassengerCrew();
        final PassengerCrew secondCrew = new PassengerCrew();
        final CampaignFleetAPI first = fleet(firstLocation, firstAlive, false, List.of(firstCrew.ship));
        final CampaignFleetAPI second = fleet(secondLocation, secondAlive, true, List.of(secondCrew.ship));
        final CampaignFleetAPI host = fleet(new AtomicReference<>(volturn), new AtomicBoolean(true), false, List.of());
        final CareerTransfers transfers = new CareerTransfers(save, "H");
        final InteractionDialogAPI dialog;
        final SectorAPI sector;

        Room() {
            addMarket("asharu", Factions.INDEPENDENT, asharu);
            addMarket("volturn", Factions.DIKTAT, volturn);
            var rules = (InteractionDialogPlugin) Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class},
                    (object, method, args) -> "getMemoryMap".equals(method.getName()) ? scopes : null);
            var options = proxy(OptionPanelAPI.class, (method, args) -> "hasOption".equals(method) && VolturnStart.OPTION.equals(args[0]));
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getPlugin" -> rules;
                case "getOptionPanel" -> options;
                case "getInteractionTarget" -> markets.get("asharu").getPrimaryEntity();
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> "getMarket".equals(method) ? markets.get(args[0]) : null);
            var data = proxy(ImportantPeopleAPI.PersonDataAPI.class, (method, args) -> "getPerson".equals(method) ? robed : null);
            var roster = proxy(ImportantPeopleAPI.class, (method, args) -> "getPerson".equals(method) ? robed : "getData".equals(method) ? data : null);
            var manager = proxy(IntelManagerAPI.class, (method, args) -> {
                if ("addIntel".equals(method)) intel.add(args[0]);
                return "getIntel".equals(method) ? intel : null;
            });
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> memory;
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> host;
                case "getCurrentLocation" -> volturn;
                case "getIntelManager" -> manager;
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getImportantPeople" -> roster;
                case "getEconomy" -> economy;
                case "getClock" -> proxy(CampaignClockAPI.class, (entry, values) -> "getMonth".equals(entry) ? 2 : null);
                case "getCampaignUI" -> proxy(CampaignUIAPI.class, (entry, values) -> "getCurrentInteractionDialog".equals(entry) ? dialog : null);
                default -> null;
            });
        }

        void preview(boolean high) {
            var original = new ANewHope();
            original.setMissionId("anh");
            original.setGenRandom(new Random(7));
            original.createAndAbortIfFailed(markets.get("asharu"), false);
            assertFalse(original.isMissionCreationAborted());
            memory.set(BeginMission.TEMP_MISSION_KEY, original);
            memory.set("$anh_chargeMore", high);
            local.set("$chargeMoreTerror", high);
        }

        VolturnPassage passage() {
            return new VolturnPassage(sector, "H", transfers, CoopGuestMirrorHandle::current, (actor, place) -> docked.get());
        }

        NativeCareerMissions controller() {
            return new NativeCareerMissions(sector, "H", actor -> true, () -> 100, () -> 5,
                    transfers, new CareerEntitlements(save, transfers, null), (actor, place) -> docked.get());
        }

        private void addMarket(String id, String factionId, StarSystemAPI system) {
            var flags = ApiProxies.memory(new HashMap<>());
            var faction = faction(factionId);
            var planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getId" -> id + "-planet";
                case "getMarket" -> markets.get(id);
                case "getActivePerson" -> contact.get();
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                default -> null;
            });
            markets.put(id, proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "isInEconomy" -> true;
                case "getFaction" -> faction;
                case "getFactionId" -> factionId;
                case "getMemoryWithoutUpdate" -> flags;
                case "getPlanetEntity", "getPrimaryEntity" -> planet;
                case "getStarSystem" -> system;
                default -> null;
            }));
        }

        private CampaignFleetAPI fleet(AtomicReference<LocationAPI> location, AtomicBoolean alive, boolean fights, List<FleetMemberAPI> ships) {
            var hold = proxy(FleetDataAPI.class, (method, args) -> "getMembersListCopy".equals(method) ? ships : null);
            var alliance = faction(Factions.PLAYER);
            var battle = proxy(BattleAPI.class, (method, args) -> null);
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getFaction" -> alliance;
                case "getFleetData" -> hold;
                case "getContainingLocation" -> location.get();
                case "getLocation" -> new Vector2f();
                case "isAlive" -> alive.get();
                case "getBattle" -> fights && inBattle.get() ? battle : null;
                default -> null;
            });
        }

        CampaignFleetAPI patrol(MemoryAPI flags) {
            var diktat = faction(Factions.DIKTAT);
            var officer = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getId" -> "volturn-officer";
                case "getName" -> new FullName("Patrol", "Officer", FullName.Gender.MALE);
                case "getGender" -> FullName.Gender.MALE;
                case "getFaction" -> diktat;
                default -> null;
            });
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getId" -> "volturn-patrol";
                case "getFaction" -> diktat;
                case "getCommander" -> officer;
                case "getMemoryWithoutUpdate" -> flags;
                case "getFleetPoints" -> 45;
                case "getContainingLocation" -> volturn;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> patrolAlive.get();
                default -> null;
            });
        }

        private static StarSystemAPI system() {
            return proxy(StarSystemAPI.class, (method, args) -> "getFleets".equals(method) ? List.of() : null);
        }

        private static FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? id : null);
        }
    }
}
