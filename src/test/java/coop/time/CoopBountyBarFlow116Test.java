package coop.time;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.cb.*;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator.CustomBountyData;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import coop.combat.CoopBattleBridge;
import coop.campaign.CoopMissionBoardSync;
import coop.compat.CoopStationMarketDialog;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import coop.net.MissionTcpRoom312;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static coop.time.CoopBarReturnMemory297Test.*;
import static coop.time.CoopD11CCNativeMarketMemoryTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Native Memory, BarCMD, audited bounty rules, native accept and an authenticated loopback claim. */
class CoopBountyBarFlow116Test {
    @TempDir static Path temporary;
    SettingsAPI oldSettings;
    FactoryAPI oldFactory;
    SectorAPI oldSector;

    @BeforeAll static void startNative() throws Exception {
        CoopCpcNative313Test.nativeFiles = temporary;
        CoopCpcNative313Test.loadMemory();
    }
    @AfterAll static void closeNative() throws Exception { CoopCpcNative313Test.unloadMemory(); }
    @BeforeEach void remember() {
        oldSettings = Global.getSettings();
        oldFactory = Global.getFactory();
        oldSector = Global.getSector();
    }
    @AfterEach void restore() {
        Global.setSettings(oldSettings);
        Global.setFactory(oldFactory);
        Global.setSector(oldSector);
    }

    @TestFactory Collection<DynamicTest> timedBountyDeclineAcceptAndSameMarketReentryAcrossEverySeat() {
        var cases = new ArrayList<DynamicTest>();
        for (int seats : List.of(2, 3, 4)) {
            for (int seat = 0; seat < seats; seat++) {
                int selected = seat;
                cases.add(DynamicTest.dynamicTest(seats + " seats " + "HABC".charAt(seat), () -> run(seats, selected)));
            }
        }
        return cases;
    }

    private static void run(int seats, int seat) throws Exception {
        try (var room = new MissionTcpRoom312(seats)) {
            var end = room.ends.get(seat);
            try (var world = new World(end)) {
                var loopback = new CampaignLoopback(room, world);
                String id = (seats + seat) % 2 == 0 ? "ucb" : "mcb";
                String accepted = id.equals("ucb") ? "mcb" : "ucb";
                world.baseline(room);
                world.enter();
                world.selectTimed(id);
                world.click("contact_declineBarNoContinue");
                assertInstanceOf(BarCMD.class, world.current);
                assertNull(world.person);
                assertFalse(world.entity.contains("$BarCMD"));
                assertEquals(0, world.intel.size());
                world.leaveAndReenter();
                world.poll();
                loopback.step();
                assertEquals(0L, room.claimsBy(end.id()), "a declined offer is not an accepted mission");

                world.selectTimed(accepted);
                world.click("contact_acceptBar");
                assertEquals(1, world.intel.size());
                assertSame(world.intel.get(0), world.scripts.stream().filter(x -> x == world.intel.get(0)).findFirst().orElseThrow());
                assertEquals(BaseCustomBounty.Stage.BOUNTY, world.intel.get(0).getCurrentStage());
                assertEquals(Set.of("barContinue"), world.options);
                assertNull(world.person);
                world.poll();
                loopback.await(() -> end.id().equals(end.board().claimHolder(accepted))
                                && end.id().equals(room.host.board().claimHolder(accepted)),
                        "the actual acceptance reaches authority and the actor");
                if (end != room.host) for (var other : room.ends.subList(1, seats)) {
                    if (other != end) assertTrue(other.claims().isEmpty(), "the guest claim reply is private");
                }
                world.use();
                world.tick();
                world.click("barContinue");
                assertFalse(world.options.contains(accepted + "_startBar"));
                world.leaveAndReenter();
                assertFalse(world.options.contains(accepted + "_startBar"), "second entry cannot recreate the accepted offer");
                world.click("barLeave");
                assertSame(world.station, world.current);
                loopback.publishPool();
                loopback.await(() -> room.ends.stream().allMatch(e -> end.id().equals(e.board().entry(accepted).acceptedByPlayerId())),
                        "the host snapshot carries the same authoritative owner to every seat");
                assertEquals(1L, room.claimsBy(end.id()));
                for (var other : room.ends) if (other != end) assertEquals(0L, room.claimsBy(other.id()));
            }
        }
    }

    /** Only swaps sandbox campaign API boundaries; socket ingress and dispatch remain production. */
    private static final class CampaignLoopback {
        private final MissionTcpRoom312 room;
        private final Map<MissionTcpRoom312.End,SectorAPI> sectors = new LinkedHashMap<>();
        private final Method drain = CoopNetPump.class.getDeclaredMethod("drainInbound");
        CampaignLoopback(MissionTcpRoom312 room, World actor) throws Exception {
            this.room = room;
            drain.setAccessible(true);
            for (var end : room.ends) {
                if (end == actor.end) {
                    sectors.put(end, actor.sector);
                    continue;
                }
                var memory = memory();
                var sector = api(SectorAPI.class, (m, a) -> m.equals("getMemoryWithoutUpdate") ? memory : null);
                sectors.put(end, sector);
                Global.setSector(sector);
                new PortsideBarData();
            }
        }
        void step() throws Exception {
            room.io();
            for (var entry : sectors.entrySet()) {
                Global.setSector(entry.getValue());
                drain.invoke(entry.getKey().pump);
            }
            room.io();
        }
        void await(BooleanSupplier condition, String failure) throws Exception {
            for (int attempt = 0; attempt < 150; attempt++) {
                step();
                if (condition.getAsBoolean()) return;
                Thread.sleep(2);
            }
            assertTrue(condition.getAsBoolean(), failure);
        }
        void publishPool() {
            var host = room.host;
            host.net.send(CoopMessages.missionPoolSnapshot(host.session.sessionId(), host.net.nextSeq(),
                    room.now.get(), "", CoopMissionBoardSync.encodePool(host.board().pool()), 0));
        }
    }

    private static final class Offer extends HubMissionBarEventWrapper {
        private final World world;
        private final String id;
        Offer(World world, String id) { super(id); this.world = world; this.id = id; }
        // Replaces random generator selection only. Prompt/option, decline and accept are inherited.
        @Override public boolean shouldShowAtMarket(MarketAPI market) {
            if (mission != null) abortMission();
            mission = world.create(id);
            mission.setMissionId(id);
            mission.setGenRandom(new Random(5L));
            return true;
        }
    }

    private static final class Underworld extends UnderworldCustomBounty {
        final World world;
        Underworld(World world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.givers.get("ucb");
            creatorLow = creatorNormal = creatorHigh = world.creator;
            dataLow = world.targetData(1000); dataNormal = world.targetData(2000); dataHigh = world.targetData(3000);
            setStartingStage(Stage.BOUNTY);
            return setPersonMissionRef(personOverride, "$ucb_ref");
        }
    }

    private static final class Military extends MilitaryCustomBounty {
        final World world;
        Military(World world) { this.world = world; }
        @Override protected boolean create(MarketAPI market, boolean bar) {
            personOverride = world.givers.get("mcb");
            creatorLow = creatorNormal = creatorHigh = world.creator;
            dataLow = world.targetData(1000); dataNormal = world.targetData(2000); dataHigh = world.targetData(3000);
            setStartingStage(Stage.BOUNTY);
            return setPersonMissionRef(personOverride, "$mcb_ref");
        }
    }

    static final class World implements AutoCloseable {
        final MissionTcpRoom312.End end;
        final MemoryAPI entity = memory(), global = memory(), factionMemory = memory(), marketMemory = memory();
        final Map<String, MemoryAPI> peopleMemory = new LinkedHashMap<>();
        final Map<String, PersonAPI> givers = new LinkedHashMap<>();
        final Set<Object> options = new LinkedHashSet<>();
        final Map<String, Object> saved = new LinkedHashMap<>();
        final List<BaseCustomBounty> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>(), transients = new ArrayList<>();
        final CoopMarketDialogMemory protection = new CoopMarketDialogMemory();
        final CoopCpcNative313Test.RuleTable rows = new CoopCpcNative313Test.RuleTable();
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final CoopStationMarketDialog station;
        final CoopBattleBridge bridge;
        final FactionAPI faction;
        final PersonAPI commander;
        final CustomBountyCreator creator;
        InteractionDialogPlugin current;
        PersonAPI person;
        boolean contactFixture;
        boolean closed;
        boolean confirm;
        Object confirming;
        RulesAPI contactRules;
        boolean directoryOpen;

        World(MissionTcpRoom312.End end) throws Exception {
            this.end = end;
            for (String id : List.of("ucb", "mcb")) addBountyRules(id);
            rows.add("bar_optionSel", "DialogOptionSelected", null, List.of("$option == marketVisitBar"), "BarCMD showOptions");
            rows.add("contactMissionDeclineGenericBarNC", "DialogOptionSelected", null,
                    List.of("$option == contact_declineBarNoContinue"), "BarCMD returnFromEvent false");
            rows.add("marketReturnFromBar", "ReturnFromBar", null, List.of(), "$menuState = main 0", "FireAll PopulateOptions");
            rows.add("marketVisitBarOption", "PopulateOptions", "marketVisitBar", List.of());
            Global.setSettings(api(SettingsAPI.class, (m, a) -> switch (m) {
                case "getAllBarEventSpecs" -> List.of();
                case "getInt" -> 3;
                case "getFloat" -> 1f;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            Global.setFactory(api(FactoryAPI.class, (m, a) -> m.equals("createCargo")
                    ? api(CargoAPI.class, (n, b) -> n.equals("getStacksCopy") ? List.of() : null) : null));
            faction = api(FactionAPI.class, (m, a) -> switch (m) {
                case "getId" -> "neutral";
                case "isNeutralFaction" -> true;
                case "getMemory", "getMemoryWithoutUpdate" -> factionMemory;
                default -> null;
            });
            var market = api(MarketAPI.class, (m, a) -> switch (m) {
                case "getId", "getName" -> "fixture-market";
                case "getMemory", "getMemoryWithoutUpdate" -> marketMemory;
                case "getFaction" -> faction;
                default -> null;
            });
            for (String id : List.of("ucb", "mcb")) {
                var local = memory();
                peopleMemory.put(id, local);
                givers.put(id, api(PersonAPI.class, (m, a) -> switch (m) {
                    case "getId", "getNameString" -> id + "-giver";
                    case "getName" -> new FullName("Bounty", "Giver", FullName.Gender.ANY);
                    case "getManOrWoman" -> "person";
                    case "getMarket" -> market;
                    case "getFaction" -> faction;
                    case "getMemoryWithoutUpdate" -> local;
                    case "getMemory" -> {
                        if (contactFixture) {
                            // Person.getMemory calls the campaign fact updater. Facts are zero duration.
                            local.set("$isPerson", true, 0f);
                            local.set("$id", id.equals("nex_remcb") ? "nex_dissonant" : id + "-giver", 0f);
                            local.set("$isContact", true, 0f);
                        }
                        yield local;
                    }
                    default -> null;
                }));
            }
            commander = api(PersonAPI.class, (m, a) -> switch (m) {
                case "getId", "getNameString" -> "bounty-target";
                case "getHeOrShe", "getHimOrHer", "getHisOrHer" -> "they";
                default -> null;
            });
            creator = api(CustomBountyCreator.class, (m, a) -> m.equals("getId") ? "fixture-bounty" : null);
            var target = api(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId", "getName" -> "fixture-market";
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> entity;
                case "getMemory" -> {
                    if (contactFixture) entity.set("$hasMarket", true, 0f);
                    yield entity;
                }
                case "getActivePerson" -> person;
                case "setActivePerson" -> { person = (PersonAPI) a[0]; yield null; }
                default -> null;
            });
            var panel = api(OptionPanelAPI.class, (m, a) -> switch (m) {
                case "addOption" -> { options.add(a[1]); yield null; }
                case "clearOptions" -> { options.clear(); yield null; }
                case "hasOption" -> options.contains(a[0]);
                case "hasOptions" -> !options.isEmpty();
                case "optionHasConfirmDelegate" -> confirm;
                case "getOptionDataBeingConfirmed" -> confirming;
                case "removeOption" -> { options.remove(a[0]); yield null; }
                default -> null;
            });
            var text = api(TextPanelAPI.class, (m, a) -> m.startsWith("add")
                    ? api(LabelAPI.class, (n, b) -> null) : null);
            var visual = api(VisualPanelAPI.class, (m, a) -> null);
            dialog = api(InteractionDialogAPI.class, (m, a) -> switch (m) {
                case "getPlugin" -> current;
                case "setPlugin" -> { current = (InteractionDialogPlugin) a[0]; yield null; }
                case "getInteractionTarget" -> target;
                case "dismiss" -> { closed = true; yield null; }
                case "showCommDirectoryDialog" -> { directoryOpen = true; yield null; }
                case "makeOptionOpenCore" -> { options.add(a[0]); yield null; }
                case "getOptionPanel" -> panel;
                case "getTextPanel" -> text;
                case "getVisualPanel" -> visual;
                default -> null;
            });
            var ui = api(CampaignUIAPI.class, (m, a) -> switch (m) {
                case "getCurrentInteractionDialog" -> closed ? null : dialog;
                case "isShowingDialog" -> true;
                default -> null;
            });
            var character = api(CharacterDataAPI.class, (m, a) -> m.equals("getMemory") ? global : null);
            var important = api(ImportantPeopleAPI.class, (m, a) -> null);
            var playerCargo = api(CargoAPI.class, (m, a) -> m.equals("getStacksCopy") ? List.of() : null);
            var player = api(CampaignFleetAPI.class, (m, a) -> m.equals("getCargo") ? playerCargo : null);
            var manager = api(IntelManagerAPI.class, (m, a) -> switch (m) {
                case "addIntel" -> { if (a[0] instanceof BaseCustomBounty bounty) intel.add(bounty); yield null; }
                case "hasIntel" -> intel.contains(a[0]);
                case "getIntel" -> List.of();
                default -> null;
            });
            var rules = api(RulesAPI.class, (m, a) -> switch (m) {
                case "getAllMatching" -> {
                    if (contactRules != null) yield contactRules.getAllMatching((String) a[0], (String) a[1],
                            (InteractionDialogAPI) a[2], memoryMap(a[3]));
                    var match = rows.match((String) a[1], (InteractionDialogAPI) a[2], memoryMap(a[3]));
                    yield match == null ? List.of() : List.of(match);
                }
                case "getBestMatching" -> (contactRules == null ? rows.apiBoundary() : contactRules).getBestMatching((String) a[0], (String) a[1],
                        (InteractionDialogAPI) a[2], memoryMap(a[3]));
                case "performTokenReplacement" -> a[1];
                default -> null;
            });
            sector = api(SectorAPI.class, (m, a) -> switch (m) {
                case "getCampaignUI" -> ui;
                case "getMemory", "getMemoryWithoutUpdate" -> global;
                case "getIntelManager" -> manager;
                case "getCharacterData" -> character;
                case "getImportantPeople" -> important;
                case "getPlayerFleet" -> player;
                case "getRules" -> rules;
                case "getClock" -> api(CampaignClockAPI.class, (n, b) -> null);
                case "getPersistentData" -> saved;
                case "getScripts" -> scripts;
                case "hasTransientScript" -> transients.stream().anyMatch(((Class<?>) a[0])::isInstance);
                case "getTransientScripts" -> transients;
                case "addTransientScript" -> { transients.add((EveryFrameScript) a[0]); yield null; }
                case "addScript" -> { scripts.add((EveryFrameScript) a[0]); yield null; }
                default -> null;
            });
            use();
            new PortsideBarData();
            new BarEventManager();
            PortsideBarData.getInstance().getEvents().add(new Offer(this, "ucb"));
            PortsideBarData.getInstance().getEvents().add(new Offer(this, "mcb"));
            var page = new RuleBasedInteractionDialogPluginImpl();
            page.setEmbeddedMode(true);
            page.init(dialog);
            bridge = new CoopBattleBridge(end.net, end.session, () -> 1000L, new CoopSharedPauseCoordinator());
            station = new CoopStationMarketDialog(page, bridge, dialog);
            current = station;
            entity.set("$tradeMode", "OPEN");
            options.add("marketVisitBar");
        }
        @SuppressWarnings("unchecked")
        private static Map<String,MemoryAPI> memoryMap(Object value) { return (Map<String,MemoryAPI>) value; }
        private void addBountyRules(String id) throws Exception {
            String trigger = id.equals("mcb") ? "MCBShowBounty" : "ucbShowBounty";
            rows.add(id + "OfferOptionBar", id + "_optionBar", id + "_startBar", List.of());
            rows.add(id + "OfferTextBar", "DialogOptionSelected", null, List.of("$option == " + id + "_startBar"),
                    "$missionId = " + id, "$option = " + id + "_showOptionsBar 0", "FireBest DialogOptionSelected");
            rows.add(id + "GoBackBarSel", "DialogOptionSelected", id + "_high",
                    List.of("$option == " + id + "_showOptionsBar"), "ShowPersonVisual");
            rows.add(id + "HighSel", "DialogOptionSelected", null, List.of("$option == " + id + "_high"),
                    "$" + id + "_difficulty = HIGH 0", "FireBest " + trigger);
            rows.add(id + "ShowBountyBar", trigger, id + "_showIntelBar", List.of("$" + id + "_barEvent"),
                    "Call $" + id + "_ref showBountyDetail");
            rows.add(id + "ShowBounty", trigger, id + "_showIntel", List.of(), "Call $" + id + "_ref showBountyDetail");
            rows.add(id + "ShowBountyShowShipsBar", "DialogOptionSelected", "contact_declineBarNoContinue",
                    List.of("$option == " + id + "_showIntelBar"), "Call $" + id + "_ref showBountyAssessment",
                    "AddOption 0 contact_acceptBar Accept");
            rows.add(id + "ShowBountyShowShips", "DialogOptionSelected", "contact_decline",
                    List.of("$option == " + id + "_showIntel"), "Call $" + id + "_ref showBountyAssessment");
        }
        BaseCustomBounty create(String id) { return id.equals("ucb") ? new Underworld(this) : new Military(this); }
        CustomBountyData targetData(int reward) {
            MemoryAPI fleetMemory = NativeBountyAcceptFixture.memory(new LinkedHashMap<>());
            var data = new CustomBountyData();
            data.baseReward = reward;
            data.difficulty = reward / 1000;
            data.fleet = api(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getCommander" -> commander;
                case "getFaction" -> faction;
                case "getMemory", "getMemoryWithoutUpdate" -> fleetMemory;
                default -> null;
            });
            return data;
        }
        void use() { Global.setSector(sector); }
        void tick() throws Exception {
            use();
            protection.tick(sector);
            pause(false);
            entity.advance(.016f);
            for (var memory : peopleMemory.values()) memory.advance(.016f);
        }
        void enter() throws Exception {
            use();
            click("marketVisitBar");
            assertInstanceOf(BarCMD.class, current);
            assertTrue(options.contains("barLeave"));
            tick();
        }
        void selectTimed(String id) throws Exception {
            click(id + "_startBar");
            tick();
            click(id + "_high");
            assertEquals(Set.of(id + "_showIntelBar"), options, "bar difficulty must not route to a contact-only Continue");
            tick();
            click(id + "_showIntelBar");
            tick();
        }
        void leaveAndReenter() throws Exception {
            use();
            click("barLeave");
            assertSame(station, current);
            assertNull(person);
            assertEquals(Set.of("marketVisitBar"), options);
            tick();
            enter();
        }
        void click(String option) {
            use();
            assertTrue(options.contains(option), "visible native option " + option + ": " + options);
            current.optionSelected(null, option);
            assertFalse(options.contains(RuleBasedInteractionDialogPluginImpl.FAILSAFE_LEAVE));
        }
        void baseline(MissionTcpRoom312 room) {
            for (var peer : room.ends) peer.board().applySnapshot(List.of(MissionTcpRoom312.entry("ucb"), MissionTcpRoom312.entry("mcb")));
            poll();
        }
        void poll() {
            use();
            end.replicator().tickBarAcceptance();
        }
        @Override public void close() {
            use();
            protection.release();
            bridge.close();
        }
    }
}
